package main

import (
	"encoding/json"
	"fmt"
	"net/http"
	"os"
	"strconv"
	"strings"
	"sync"
	"time"
)

const heartbeatFresh = 90 * time.Second

type Hub struct {
	cfg   *Config
	store *Store

	// 隧道注册情况（frps 插件 NewProxy/CloseProxy 事件），key = deviceID
	tunMu   sync.Mutex
	tunnels map[string]bool

	listenCache   map[int]bool
	listenCacheAt time.Time

	// 控制中心：各远端节点最近一次上报（隧道状态），key = 节点 ID
	edgeMu      sync.Mutex
	edgeReports map[string]edgeReport

	// edge 模式运行时（控制中心为 nil）
	edge *edgeRuntime
}

// nodeParams 按设备所在节点生成下发给手机的 frps / gateway / node 信息（HUB-API 10.3）。
func (h *Hub) nodeParams(d *Device) (frps, gateway, node map[string]any) {
	n, _ := h.cfg.node(d.Node)
	frps = map[string]any{"server": n.FrpsServer, "port": n.FrpsPort, "proto": h.cfg.FrpsProto, "token": n.FrpsToken,
		"tcpMux": h.cfg.tcpMux(), "poolCount": h.cfg.poolCount()}
	gateway = map[string]any{"host": n.GatewayHost, "port": n.GatewayPort}
	node = map[string]any{"id": n.ID, "name": n.Name}
	return
}

// isLocalDevice：设备是否由本进程所在节点服务（edge 上快照里的设备都是本节点的）。
func (h *Hub) isLocalDevice(d *Device) bool {
	if h.cfg.isEdge() {
		return true
	}
	n, _ := h.cfg.node(d.Node)
	return n.Local
}

func writeJSON(w http.ResponseWriter, code int, v any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(code)
	_ = json.NewEncoder(w).Encode(v)
}

func errJSON(w http.ResponseWriter, code int, msg string) { writeJSON(w, code, map[string]string{"error": msg}) }

func readJSON(r *http.Request, v any) error {
	r.Body = http.MaxBytesReader(nil, r.Body, 64*1024)
	return json.NewDecoder(r.Body).Decode(v)
}

/* ---------------- 设备接口 ---------------- */

type enrollReq struct {
	Code       string `json:"code"`
	InstallID  string `json:"installId"`
	Name       string `json:"name"`
	Model      string `json:"model"`
	AppVersion string `json:"appVersion"`
}

func clip(s string, n int) string {
	s = strings.TrimSpace(s)
	if len([]rune(s)) > n {
		return string([]rune(s)[:n])
	}
	return s
}

func (h *Hub) handleEnroll(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		errJSON(w, 405, "方法不允许")
		return
	}
	var req enrollReq
	if err := readJSON(r, &req); err != nil || len(req.InstallID) < 8 || len(req.InstallID) > 64 {
		errJSON(w, 400, "请求格式错误")
		return
	}
	var resp map[string]any
	err := h.store.Update(func(s *State) error {
		if !s.JoinEnabled || !eq(req.Code, s.JoinCode) {
			return errForbidden
		}
		var d *Device
		for _, x := range s.Devices {
			if x.InstallID == req.InstallID {
				d = x
				break
			}
		}
		if d == nil {
			port := h.freePortLocked(s)
			if port == 0 {
				return fmt.Errorf("设备数量已达上限")
			}
			id := "d_" + randAlnum(10)
			d = &Device{
				ID: id, InstallID: req.InstallID, Slug: h.nextSlugLocked(s),
				Name: clip(req.Name, 24), Model: clip(req.Model, 40),
				ProxyName: "dev-" + id, RemotePort: port, Enabled: true, CreatedAt: time.Now(),
			}
			if d.Name == "" {
				d.Name = d.Slug
			}
			s.Devices[id] = d
		}
		key := randToken(32)
		d.KeyHash = hashKey(key)
		d.SocksUser = "u" + randAlnum(8)
		d.SocksPass = randToken(18)
		if req.Model != "" {
			d.Model = clip(req.Model, 40)
		}
		d.Status.AppVersion = clip(req.AppVersion, 16)
		frps, gw, node := h.nodeParams(d)
		resp = map[string]any{
			"deviceId": d.ID, "deviceKey": key, "slug": d.Slug, "name": d.Name,
			"frps": frps, "gateway": gw, "node": node,
			"proxyName": d.ProxyName, "remotePort": d.RemotePort,
			"socksUser": d.SocksUser, "socksPass": d.SocksPass,
		}
		return nil
	})
	switch {
	case err == errForbidden:
		errJSON(w, 403, "加入码无效或已停用")
	case err != nil:
		errJSON(w, 500, err.Error())
	default:
		logf("设备加入：%v (%v)", resp["slug"], resp["deviceId"])
		writeJSON(w, 200, resp)
	}
}

var errForbidden = fmt.Errorf("forbidden")

// nextSlugLocked 取最小的空闲代号 p01、p02…（删除设备后其代号可被复用，编号保持紧凑）。
func (h *Hub) nextSlugLocked(s *State) string {
	used := map[string]bool{}
	for _, d := range s.Devices {
		used[d.Slug] = true
	}
	for n := 1; ; n++ {
		if slug := fmt.Sprintf("p%02d", n); !used[slug] {
			return slug
		}
	}
}

func (h *Hub) freePortLocked(s *State) int {
	used := map[int]bool{}
	for _, d := range s.Devices {
		used[d.RemotePort] = true
	}
	for p := h.cfg.PortMin; p <= h.cfg.PortMax; p++ {
		if !used[p] {
			return p
		}
	}
	return 0
}

// deviceAuth 校验 X-Device-Id / X-Device-Key；返回设备 ID（空表示失败）。
func (h *Hub) deviceAuth(r *http.Request) string {
	id, key := r.Header.Get("X-Device-Id"), r.Header.Get("X-Device-Key")
	if id == "" || key == "" {
		return ""
	}
	ok := false
	h.store.View(func(s *State) {
		if d := s.Devices[id]; d != nil && eq(d.KeyHash, hashKey(key)) {
			ok = true
		}
	})
	if ok {
		return id
	}
	return ""
}

func (h *Hub) handleHeartbeat(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		errJSON(w, 405, "方法不允许")
		return
	}
	id := h.deviceAuth(r)
	if id == "" {
		errJSON(w, 401, "设备已被移除")
		return
	}
	var st DeviceStatus
	if err := readJSON(r, &st); err != nil {
		errJSON(w, 400, "请求格式错误")
		return
	}
	var resp map[string]any
	_ = h.store.Update(func(s *State) error {
		d := s.Devices[id]
		st.EgressIP, st.EgressPlace, st.AppVersion = clip(st.EgressIP, 45), clip(st.EgressPlace, 40), clip(st.AppVersion, 16)
		// 出口 IP 变化（App 里一键换 IP、控制台下发、或网络重连）都记一条结果，控制台卡片据此显示最新一次
		if st.EgressIP != "" {
			if d.LastIP != "" && d.LastIP != st.EgressIP {
				d.LastResult = &CommandResult{ID: "ipchange", Type: "ipchange", OK: true,
					Message: fmt.Sprintf("已更换：%s → %s", d.LastIP, st.EgressIP), At: time.Now()}
			}
			d.LastIP = st.EgressIP
		}
		d.Status = st
		d.ReportedUp, d.ReportedDn = st.Up, st.Down
		d.LastSeen = time.Now()
		cmds := d.Commands
		if cmds == nil {
			cmds = []Command{}
		}
		d.Commands = nil
		frps, gw, node := h.nodeParams(d)
		resp = map[string]any{"name": d.Name, "slug": d.Slug, "enabled": d.Enabled, "commands": cmds,
			"tcpMux": h.cfg.tcpMux(), "poolCount": h.cfg.poolCount(), "frps": frps, "gateway": gw, "node": node}
		return nil
	})
	writeJSON(w, 200, resp)
}

func (h *Hub) handleCommandResult(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		errJSON(w, 405, "方法不允许")
		return
	}
	id := h.deviceAuth(r)
	if id == "" {
		errJSON(w, 401, "设备已被移除")
		return
	}
	var res CommandResult
	if err := readJSON(r, &res); err != nil {
		errJSON(w, 400, "请求格式错误")
		return
	}
	res.Message, res.At = clip(res.Message, 200), time.Now()
	_ = h.store.Update(func(s *State) error {
		d := s.Devices[id]
		if d.LastResult != nil && d.LastResult.ID == res.ID {
			res.Type = d.LastResult.Type
		}
		d.LastResult = &res
		return nil
	})
	logf("命令结果 %s %s ok=%v %s", id, res.ID, res.OK, res.Message)
	writeJSON(w, 200, map[string]bool{"ok": true})
}

/* ---------------- frps HTTP 插件（v0.72.0 server plugin 协议） ---------------- */

type pluginReq struct {
	Version string          `json:"version"`
	Op      string          `json:"op"`
	Content json.RawMessage `json:"content"`
}

type pluginUser struct {
	User  string            `json:"user"`
	Metas map[string]string `json:"metas"`
	RunID string            `json:"run_id"`
}

func pluginReply(w http.ResponseWriter, reject bool, reason string) {
	if reject {
		writeJSON(w, 200, map[string]any{"reject": true, "reject_reason": reason})
		return
	}
	writeJSON(w, 200, map[string]any{"reject": false, "unchange": true})
}

// 只接受本机直连（frps 在同一台机器上）；带 X-Forwarded-For 说明是经 caddy 从公网来的，拒绝。
func localOnly(r *http.Request) bool {
	if r.Header.Get("X-Forwarded-For") != "" || r.Header.Get("X-Real-IP") != "" {
		return false
	}
	return strings.HasPrefix(r.RemoteAddr, "127.0.0.1:") || strings.HasPrefix(r.RemoteAddr, "[::1]:")
}

func (h *Hub) handlePlugin(w http.ResponseWriter, r *http.Request) {
	if !localOnly(r) {
		http.NotFound(w, r)
		return
	}
	var req pluginReq
	if err := readJSON(r, &req); err != nil {
		pluginReply(w, true, "bad request")
		return
	}
	switch req.Op {
	case "Login":
		var c struct {
			Metas map[string]string `json:"metas"`
		}
		_ = json.Unmarshal(req.Content, &c)
		if id := h.checkDeviceMetas(c.Metas); id == "" {
			logf("拒绝登录：设备凭据无效（device_id=%q）", c.Metas["device_id"])
			if h.edge != nil {
				h.edge.kick()
			}
			pluginReply(w, true, "invalid device credentials")
			return
		}
		pluginReply(w, false, "")
	case "NewProxy":
		var c struct {
			User       pluginUser `json:"user"`
			ProxyName  string     `json:"proxy_name"`
			ProxyType  string     `json:"proxy_type"`
			RemotePort int        `json:"remote_port"`
		}
		_ = json.Unmarshal(req.Content, &c)
		id := h.checkDeviceMetas(c.User.Metas)
		if id == "" {
			pluginReply(w, true, "invalid device credentials")
			return
		}
		var d Device
		h.store.View(func(s *State) { d = *s.Devices[id] })
		// frpc 若设置了 user，代理名会带 "user." 前缀；我们约定不设 user，这里两种都接受
		name := c.ProxyName
		if c.User.User != "" {
			name = strings.TrimPrefix(name, c.User.User+".")
		}
		if c.ProxyType != "tcp" || name != d.ProxyName || c.RemotePort != d.RemotePort {
			logf("拒绝代理：%s 申请 %s/%s:%d，应为 %s:%d", id, c.ProxyType, c.ProxyName, c.RemotePort, d.ProxyName, d.RemotePort)
			pluginReply(w, true, "proxy not allowed for this device")
			return
		}
		h.setTunnel(id, true)
		logf("隧道注册：%s %s -> 127.0.0.1:%d", d.Slug, id, d.RemotePort)
		pluginReply(w, false, "")
	case "CloseProxy":
		var c struct {
			User pluginUser `json:"user"`
		}
		_ = json.Unmarshal(req.Content, &c)
		if id := h.checkDeviceMetas(c.User.Metas); id != "" {
			h.setTunnel(id, false)
			logf("隧道关闭：%s", id)
		}
		pluginReply(w, false, "")
	default:
		pluginReply(w, false, "")
	}
}

// checkDeviceMetas 校验 frpc metadatas 里的 device_id/device_key，且设备启用。
func (h *Hub) checkDeviceMetas(m map[string]string) string {
	id, key := m["device_id"], m["device_key"]
	if id == "" || key == "" {
		return ""
	}
	ok := false
	h.store.View(func(s *State) {
		// 设备必须属于本节点：被分配到其他节点的手机不允许登录这里的 frps（旧 App 不会跟随切换，避免“在这里连着却被当离线”）
		if d := s.Devices[id]; d != nil && d.Enabled && eq(d.KeyHash, hashKey(key)) && h.isLocalDevice(d) {
			ok = true
		}
	})
	if ok {
		return id
	}
	return ""
}

func (h *Hub) setTunnel(id string, up bool) {
	h.tunMu.Lock()
	defer h.tunMu.Unlock()
	if up {
		h.tunnels[id] = true
	} else {
		delete(h.tunnels, id)
	}
}

/* ---------------- 在线判断 ---------------- */

// portListening 读 /proc/net/tcp(6) 看本机是否在监听该端口（frps 为已注册的代理开的回环端口）。
// 比依赖插件事件可靠：pp-hub 重启后不会丢失状态。结果缓存 3 秒。
func (h *Hub) portListening(port int) bool {
	h.tunMu.Lock()
	defer h.tunMu.Unlock()
	if time.Since(h.listenCacheAt) > 3*time.Second {
		h.listenCache = map[int]bool{}
		for _, f := range []string{"/proc/net/tcp", "/proc/net/tcp6"} {
			b, err := os.ReadFile(f)
			if err != nil {
				continue
			}
			for _, line := range strings.Split(string(b), "\n")[1:] {
				fs := strings.Fields(line)
				if len(fs) < 4 || fs[3] != "0A" {
					continue
				}
				i := strings.LastIndex(fs[1], ":")
				if p, err := strconv.ParseInt(fs[1][i+1:], 16, 32); err == nil {
					h.listenCache[int(p)] = true
				}
			}
		}
		h.listenCacheAt = time.Now()
	}
	return h.listenCache[port]
}

// online：设备启用 + 最近 90 秒有心跳 + 隧道在线（本节点看本机端口；远端节点看该节点 45 秒内的上报）。
func (h *Hub) online(d *Device) bool {
	return d.Enabled && time.Since(d.LastSeen) < heartbeatFresh && h.tunnelUp(d)
}

func (h *Hub) tunnelUp(d *Device) bool {
	if h.isLocalDevice(d) {
		return h.portListening(d.RemotePort)
	}
	h.edgeMu.Lock()
	defer h.edgeMu.Unlock()
	r, ok := h.edgeReports[d.Node]
	return ok && time.Since(r.At) < edgeReportFresh && r.Tunnels[d.ID]
}
