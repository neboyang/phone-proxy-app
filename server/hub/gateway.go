package main

import (
	"bufio"
	"encoding/base64"
	"errors"
	"fmt"
	"io"
	"net"
	"strconv"
	"strings"
	"sync/atomic"
	"time"
)

// 网关：同一端口接受 SOCKS5（只接受用户名/密码认证）与 HTTP 代理（CONNECT + 绝对 URI）。
// 用户名 = 账号-代号（按最后一个 '-' 拆），密码 = 账号密码；按代号把连接转发到该手机的隧道。

const (
	handshakeTimeout = 20 * time.Second
	upstreamTimeout  = 25 * time.Second
	maxGatewayConns  = 4096
)

var gwActive atomic.Int64

type target struct {
	deviceID string
	slug     string
	account  string
	port     int
	socksU   string
	socksP   string
}

var (
	errAuth    = errors.New("用户名或密码错误")
	errDenied  = errors.New("该账号无权使用这台手机")
	errOffline = errors.New("这台手机当前离线")
	errNoDev   = errors.New("没有这个手机代号")
)

// elsewhereErr：手机在别的节点，告诉用户去连哪个入口（HUB-API 10.6）。
type elsewhereErr struct{ msg string }

func (e *elsewhereErr) Error() string { return e.msg }

func newElsewhere(nodeName, gateway string) error {
	return &elsewhereErr{fmt.Sprintf("该手机在%s节点，请连接 %s", nodeName, gateway)}
}

// addTraffic：控制中心直接计入状态；edge 累计增量，定时报给控制中心。
func (h *Hub) addTraffic(deviceID, account string, up, down int64) {
	if h.edge != nil {
		h.edge.addTraffic(deviceID, account, up, down)
		return
	}
	h.store.AddTraffic(deviceID, account, up, down)
}

// resolve 校验凭据并找到目标设备。
func (h *Hub) resolve(user, pass string) (*target, error) {
	i := strings.LastIndex(user, "-")
	if i <= 0 || i == len(user)-1 {
		return nil, errAuth
	}
	acc, slug := user[:i], user[i+1:]
	var t *target
	var err error
	h.store.View(func(s *State) {
		a := s.Accounts[acc]
		if a == nil || !a.Enabled || !eq(a.Password, pass) {
			err = errAuth
			return
		}
		var d *Device
		for _, x := range s.Devices {
			if x.Slug == slug {
				d = x
				break
			}
		}
		if d == nil {
			// edge：本节点没有，但控制中心告知它在别的节点
			if h.edge != nil {
				if o, ok := h.edge.otherBySlug(slug); ok {
					if !a.allows(o.ID) {
						err = errDenied
					} else {
						err = newElsewhere(o.Node, o.Gateway)
					}
					return
				}
			}
			err = errNoDev
			return
		}
		if !a.allows(d.ID) {
			err = errDenied
			return
		}
		if !h.isLocalDevice(d) {
			n, _ := h.cfg.node(d.Node)
			err = newElsewhere(n.Name, fmt.Sprintf("%s:%d", n.GatewayHost, n.GatewayPort))
			return
		}
		if !h.online(d) {
			err = errOffline
			return
		}
		t = &target{deviceID: d.ID, slug: d.Slug, account: acc, port: d.RemotePort, socksU: d.SocksUser, socksP: d.SocksPass}
	})
	return t, err
}

func (h *Hub) serveGateway(l net.Listener) {
	for {
		c, err := l.Accept()
		if err != nil {
			if errors.Is(err, net.ErrClosed) {
				return
			}
			time.Sleep(100 * time.Millisecond)
			continue
		}
		if gwActive.Load() >= maxGatewayConns {
			c.Close()
			continue
		}
		go func() {
			gwActive.Add(1)
			defer gwActive.Add(-1)
			defer c.Close()
			h.handleGatewayConn(c)
		}()
	}
}

func (h *Hub) handleGatewayConn(c net.Conn) {
	_ = c.SetDeadline(time.Now().Add(handshakeTimeout))
	br := bufio.NewReader(c)
	first, err := br.Peek(1)
	if err != nil {
		return
	}
	if first[0] == 5 {
		h.handleSocks(c, br)
	} else {
		h.handleHTTP(c, br)
	}
}

/* ---------------- SOCKS5 ---------------- */

func (h *Hub) handleSocks(c net.Conn, br *bufio.Reader) {
	hdr := make([]byte, 2)
	if _, err := io.ReadFull(br, hdr); err != nil {
		return
	}
	methods := make([]byte, int(hdr[1]))
	if _, err := io.ReadFull(br, methods); err != nil {
		return
	}
	if !containsByte(methods, 2) {
		_, _ = c.Write([]byte{5, 0xff}) // 只接受用户名/密码
		return
	}
	_, _ = c.Write([]byte{5, 2})
	// RFC 1929
	v := make([]byte, 2)
	if _, err := io.ReadFull(br, v); err != nil || v[0] != 1 {
		return
	}
	u := make([]byte, int(v[1]))
	if _, err := io.ReadFull(br, u); err != nil {
		return
	}
	pl := make([]byte, 1)
	if _, err := io.ReadFull(br, pl); err != nil {
		return
	}
	p := make([]byte, int(pl[0]))
	if _, err := io.ReadFull(br, p); err != nil {
		return
	}
	t, err := h.resolve(string(u), string(p))
	if err == errAuth {
		_, _ = c.Write([]byte{1, 1})
		logf("网关 SOCKS5 认证失败：%q 来自 %s", string(u), c.RemoteAddr())
		return
	}
	_, _ = c.Write([]byte{1, 0}) // 认证通过；无权限/离线在请求阶段用 REP 码告知
	// 请求
	req := make([]byte, 4)
	if _, err := io.ReadFull(br, req); err != nil || req[0] != 5 {
		return
	}
	if req[1] != 1 { // 只支持 CONNECT
		socksReply(c, 7)
		return
	}
	host, port, err := readSocksAddr(br, req[3])
	if err != nil {
		socksReply(c, 8)
		return
	}
	if t == nil {
		code := byte(3) // 网络不可达：设备离线
		var ee *elsewhereErr
		if err2 := errOr(err); err2 == errDenied || err2 == errNoDev || errors.As(err, &ee) {
			code = 2 // 规则不允许（含：手机在别的节点）
		}
		socksReply(c, code)
		logf("网关拒绝 %q：%v", string(u), err)
		return
	}
	up, err := h.dialDevice(t, host, port)
	if err != nil {
		socksReply(c, 4)
		logf("网关上游失败 %s -> %s:%d：%v", t.slug, host, port, err)
		return
	}
	defer up.Close()
	socksReply(c, 0)
	_ = c.SetDeadline(time.Time{})
	h.relay(c, br, up, t)
}

func errOr(err error) error { return err }

func socksReply(c net.Conn, rep byte) {
	_, _ = c.Write([]byte{5, rep, 0, 1, 0, 0, 0, 0, 0, 0})
}

func containsByte(b []byte, x byte) bool {
	for _, v := range b {
		if v == x {
			return true
		}
	}
	return false
}

func readSocksAddr(r io.Reader, atyp byte) (string, int, error) {
	var host string
	switch atyp {
	case 1:
		b := make([]byte, 4)
		if _, err := io.ReadFull(r, b); err != nil {
			return "", 0, err
		}
		host = net.IP(b).String()
	case 3:
		l := make([]byte, 1)
		if _, err := io.ReadFull(r, l); err != nil {
			return "", 0, err
		}
		b := make([]byte, int(l[0]))
		if _, err := io.ReadFull(r, b); err != nil {
			return "", 0, err
		}
		host = string(b)
	case 4:
		b := make([]byte, 16)
		if _, err := io.ReadFull(r, b); err != nil {
			return "", 0, err
		}
		host = net.IP(b).String()
	default:
		return "", 0, fmt.Errorf("不支持的地址类型")
	}
	pb := make([]byte, 2)
	if _, err := io.ReadFull(r, pb); err != nil {
		return "", 0, err
	}
	return host, int(pb[0])<<8 | int(pb[1]), nil
}

/* ---------------- HTTP 代理 ---------------- */

func (h *Hub) handleHTTP(c net.Conn, br *bufio.Reader) {
	line, err := readLine(br)
	if err != nil {
		return
	}
	parts := strings.SplitN(line, " ", 3)
	if len(parts) != 3 {
		httpErr(c, 400, "Bad Request", "")
		return
	}
	method, uri, ver := parts[0], parts[1], parts[2]
	var headers []string
	var auth string
	for {
		l, err := readLine(br)
		if err != nil {
			return
		}
		if l == "" {
			break
		}
		if len(headers) > 100 {
			httpErr(c, 431, "Request Header Fields Too Large", "")
			return
		}
		k := strings.ToLower(strings.TrimSpace(strings.SplitN(l, ":", 2)[0]))
		if k == "proxy-authorization" {
			auth = strings.TrimSpace(l[strings.Index(l, ":")+1:])
			continue
		}
		if k == "proxy-connection" || k == "connection" {
			continue
		}
		headers = append(headers, l)
	}
	user, pass, ok := parseBasic(auth)
	if !ok {
		httpErr(c, 407, "Proxy Authentication Required", "请填写代理用户名（账号-手机代号）和密码")
		return
	}
	t, err := h.resolve(user, pass)
	var ee *elsewhereErr
	if errors.As(err, &ee) {
		httpErr(c, 503, "Service Unavailable", ee.msg)
		return
	}
	switch err {
	case nil:
	case errAuth:
		logf("网关 HTTP 认证失败：%q 来自 %s", user, c.RemoteAddr())
		httpErr(c, 407, "Proxy Authentication Required", err.Error())
		return
	case errOffline:
		httpErr(c, 503, "Service Unavailable", err.Error())
		return
	default:
		httpErr(c, 403, "Forbidden", err.Error())
		return
	}

	if strings.EqualFold(method, "CONNECT") {
		host, port := splitHostPort(uri, 443)
		up, err := h.dialDevice(t, host, port)
		if err != nil {
			httpErr(c, 502, "Bad Gateway", "手机出站失败："+err.Error())
			return
		}
		defer up.Close()
		_, _ = io.WriteString(c, "HTTP/1.1 200 Connection Established\r\n\r\n")
		_ = c.SetDeadline(time.Time{})
		h.relay(c, br, up, t)
		return
	}
	if !strings.HasPrefix(strings.ToLower(uri), "http://") {
		httpErr(c, 400, "Bad Request", "只支持代理请求（绝对 URI）")
		return
	}
	rest := uri[7:]
	authority, path := rest, "/"
	if i := strings.Index(rest, "/"); i >= 0 {
		authority, path = rest[:i], rest[i:]
	}
	host, port := splitHostPort(authority, 80)
	up, err := h.dialDevice(t, host, port)
	if err != nil {
		httpErr(c, 502, "Bad Gateway", "手机出站失败："+err.Error())
		return
	}
	defer up.Close()
	var sb strings.Builder
	sb.WriteString(method + " " + path + " " + ver + "\r\n")
	for _, l := range headers {
		sb.WriteString(l + "\r\n")
	}
	sb.WriteString("Connection: close\r\n\r\n")
	if _, err := io.WriteString(up, sb.String()); err != nil {
		httpErr(c, 502, "Bad Gateway", "")
		return
	}
	_ = c.SetDeadline(time.Time{})
	h.relay(c, br, up, t)
}

func readLine(br *bufio.Reader) (string, error) {
	l, err := br.ReadString('\n')
	if err != nil {
		return "", err
	}
	if len(l) > 16*1024 {
		return "", fmt.Errorf("行过长")
	}
	return strings.TrimRight(l, "\r\n"), nil
}

func parseBasic(v string) (string, string, bool) {
	if len(v) < 6 || !strings.EqualFold(v[:6], "basic ") {
		return "", "", false
	}
	b, err := base64.StdEncoding.DecodeString(strings.TrimSpace(v[6:]))
	if err != nil {
		return "", "", false
	}
	s := string(b)
	i := strings.Index(s, ":")
	if i < 0 {
		return "", "", false
	}
	return s[:i], s[i+1:], true
}

func splitHostPort(s string, def int) (string, int) {
	if strings.HasPrefix(s, "[") {
		if i := strings.Index(s, "]"); i > 0 {
			host := s[1:i]
			if p, err := strconv.Atoi(strings.TrimPrefix(s[i+1:], ":")); err == nil {
				return host, p
			}
			return host, def
		}
	}
	if i := strings.LastIndex(s, ":"); i > 0 && !strings.Contains(s[:i], ":") {
		if p, err := strconv.Atoi(s[i+1:]); err == nil {
			return s[:i], p
		}
	}
	return s, def
}

func httpErr(c net.Conn, code int, status, msg string) {
	body := msg
	extra := ""
	if code == 407 {
		extra = "Proxy-Authenticate: Basic realm=\"Phone Proxy\"\r\n"
	}
	_, _ = fmt.Fprintf(c, "HTTP/1.1 %d %s\r\n%sContent-Type: text/plain; charset=utf-8\r\nContent-Length: %d\r\nConnection: close\r\n\r\n%s",
		code, status, extra, len(body), body)
}

/* ---------------- 上游：经隧道连手机的 SOCKS5 ---------------- */

func (h *Hub) dialDevice(t *target, host string, port int) (net.Conn, error) {
	up, err := net.DialTimeout("tcp", fmt.Sprintf("127.0.0.1:%d", t.port), 10*time.Second)
	if err != nil {
		return nil, fmt.Errorf("隧道不可用")
	}
	_ = up.SetDeadline(time.Now().Add(upstreamTimeout))
	fail := func(e error) (net.Conn, error) { up.Close(); return nil, e }
	if h.cfg.GatewayPipeline != nil && !*h.cfg.GatewayPipeline {
		return h.dialDeviceSequential(up, t, host, port)
	}
	// 问候 + 用户名密码认证 + CONNECT 请求一次发出（管道化），只等一个跨境来回；
	// 手机端 SOCKS 服务按顺序读取，提前到达的字节留在套接字缓冲里，语义不变。
	pkt := []byte{5, 1, 2, 1, byte(len(t.socksU))}
	pkt = append(pkt, t.socksU...)
	pkt = append(pkt, byte(len(t.socksP)))
	pkt = append(pkt, t.socksP...)
	pkt = append(pkt, 5, 1, 0)
	if ip := net.ParseIP(host); ip != nil && ip.To4() != nil {
		pkt = append(pkt, 1)
		pkt = append(pkt, ip.To4()...)
	} else if ip != nil {
		pkt = append(pkt, 4)
		pkt = append(pkt, ip.To16()...)
	} else {
		if len(host) > 255 {
			return fail(fmt.Errorf("域名过长"))
		}
		pkt = append(pkt, 3, byte(len(host)))
		pkt = append(pkt, host...)
	}
	pkt = append(pkt, byte(port>>8), byte(port))
	if _, err := up.Write(pkt); err != nil {
		return fail(err)
	}
	r := bufio.NewReader(up)
	m := make([]byte, 2)
	if _, err := io.ReadFull(r, m); err != nil || m[1] != 2 {
		return fail(fmt.Errorf("手机 SOCKS 协商失败"))
	}
	if _, err := io.ReadFull(r, m); err != nil || m[1] != 0 {
		return fail(fmt.Errorf("手机 SOCKS 认证失败"))
	}
	rep := make([]byte, 4)
	if _, err := io.ReadFull(r, rep); err != nil {
		return fail(fmt.Errorf("手机无响应"))
	}
	if rep[1] != 0 {
		return fail(fmt.Errorf("手机出站失败（代码 %d）", rep[1]))
	}
	if _, _, err := readSocksAddr(r, rep[3]); err != nil {
		return fail(err)
	}
	_ = up.SetDeadline(time.Time{})
	if r.Buffered() > 0 {
		// 极少见：上游在回复后立刻发了数据，包一层把缓冲读完
		return &bufConn{Conn: up, r: r}, nil
	}
	return up, nil
}

type bufConn struct {
	net.Conn
	r *bufio.Reader
}

func (b *bufConn) Read(p []byte) (int, error) { return b.r.Read(p) }

// relay 双向转发并按设备/账号统计流量（每 64KB 或结束时提交一次）。
func (h *Hub) relay(client net.Conn, clientR *bufio.Reader, up net.Conn, t *target) {
	done := make(chan struct{}, 2)
	var upBytes, downBytes atomic.Int64
	flush := func() {
		u, d := upBytes.Swap(0), downBytes.Swap(0)
		if u > 0 || d > 0 {
			h.addTraffic(t.deviceID, t.account, u, d)
		}
	}
	copyCount := func(dst net.Conn, src io.Reader, ctr *atomic.Int64) {
		buf := make([]byte, 32*1024)
		for {
			n, err := src.Read(buf)
			if n > 0 {
				if _, werr := dst.Write(buf[:n]); werr != nil {
					break
				}
				if ctr.Add(int64(n)) > 64*1024 {
					flush()
				}
			}
			if err != nil {
				break
			}
		}
		if tc, ok := dst.(*net.TCPConn); ok {
			_ = tc.CloseWrite()
		}
		done <- struct{}{}
	}
	go copyCount(up, clientR, &upBytes)
	go copyCount(client, up, &downBytes)
	<-done
	// 一侧结束后给另一侧最多 30 秒收尾，避免半关闭连接悬挂
	_ = client.SetDeadline(time.Now().Add(30 * time.Second))
	_ = up.SetDeadline(time.Now().Add(30 * time.Second))
	<-done
	flush()
}

// dialDeviceSequential 旧的逐步握手（三个来回），仅用于 gatewayPipeline=false 时对比。
func (h *Hub) dialDeviceSequential(up net.Conn, t *target, host string, port int) (net.Conn, error) {
	fail := func(e error) (net.Conn, error) { up.Close(); return nil, e }
	if _, err := up.Write([]byte{5, 1, 2}); err != nil {
		return fail(err)
	}
	r := bufio.NewReader(up)
	m := make([]byte, 2)
	if _, err := io.ReadFull(r, m); err != nil || m[1] != 2 {
		return fail(fmt.Errorf("手机 SOCKS 协商失败"))
	}
	a := []byte{1, byte(len(t.socksU))}
	a = append(a, t.socksU...)
	a = append(a, byte(len(t.socksP)))
	a = append(a, t.socksP...)
	if _, err := up.Write(a); err != nil {
		return fail(err)
	}
	if _, err := io.ReadFull(r, m); err != nil || m[1] != 0 {
		return fail(fmt.Errorf("手机 SOCKS 认证失败"))
	}
	req := []byte{5, 1, 0}
	if ip := net.ParseIP(host); ip != nil && ip.To4() != nil {
		req = append(req, 1)
		req = append(req, ip.To4()...)
	} else if ip != nil {
		req = append(req, 4)
		req = append(req, ip.To16()...)
	} else {
		if len(host) > 255 {
			return fail(fmt.Errorf("域名过长"))
		}
		req = append(req, 3, byte(len(host)))
		req = append(req, host...)
	}
	req = append(req, byte(port>>8), byte(port))
	if _, err := up.Write(req); err != nil {
		return fail(err)
	}
	rep := make([]byte, 4)
	if _, err := io.ReadFull(r, rep); err != nil {
		return fail(fmt.Errorf("手机无响应"))
	}
	if rep[1] != 0 {
		return fail(fmt.Errorf("手机出站失败（代码 %d）", rep[1]))
	}
	if _, _, err := readSocksAddr(r, rep[3]); err != nil {
		return fail(err)
	}
	_ = up.SetDeadline(time.Time{})
	if r.Buffered() > 0 {
		return &bufConn{Conn: up, r: r}, nil
	}
	return up, nil
}
