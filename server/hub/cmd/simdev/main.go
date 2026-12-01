// simdev：在服务器上模拟一台手机节点，用于 pp-hub 自测（不随生产部署）。
// 流程：enroll → 写 frpc.toml → 本地 SOCKS5（带认证）→ 周期心跳。frpc 进程由测试脚本单独拉起。
package main

import (
	"bufio"
	"bytes"
	"encoding/json"
	"flag"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"os"
	"time"
)

func main() {
	hub := flag.String("hub", "http://127.0.0.1:8095", "pp-hub 地址")
	code := flag.String("code", "", "加入码")
	install := flag.String("install", "sim-install-0001", "installId")
	frpsAddr := flag.String("frps", "", "覆盖 frps 地址 host:port（测试实例）")
	socksAddr := flag.String("socks", "127.0.0.1:1090", "本地 SOCKS5 监听")
	out := flag.String("out", "/tmp/simdev", "输出目录")
	keyOverride := flag.String("badkey", "", "写入错误的 device_key（负向测试）")
	proxyOverride := flag.String("badproxy", "", "冒用代理名:端口（负向测试），如 dev-x:31001")
	noHB := flag.Bool("nohb", false, "不发心跳（模拟离线）")
	flag.Parse()

	body, _ := json.Marshal(map[string]string{"code": *code, "installId": *install, "name": "模拟手机", "model": "SimDevice", "appVersion": "sim"})
	resp, err := http.Post(*hub+"/api/device/enroll", "application/json", bytes.NewReader(body))
	if err != nil {
		log.Fatal(err)
	}
	b, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	if resp.StatusCode != 200 {
		log.Fatalf("enroll 失败 %d %s", resp.StatusCode, b)
	}
	var e struct {
		DeviceID, DeviceKey, Slug, ProxyName, SocksUser, SocksPass string
		RemotePort                                                  int
		Frps                                                        struct {
			Server    string
			Port      int
			Token     string
			TCPMux    *bool `json:"tcpMux"`
			PoolCount int   `json:"poolCount"`
		}
	}
	_ = json.Unmarshal(b, &e)
	log.Printf("加入成功：%s 代号 %s 端口 %d", e.DeviceID, e.Slug, e.RemotePort)

	server := fmt.Sprintf("%s:%d", e.Frps.Server, e.Frps.Port)
	if *frpsAddr != "" {
		server = *frpsAddr
	}
	host, port, _ := net.SplitHostPort(server)
	key, pname, rport := e.DeviceKey, e.ProxyName, e.RemotePort
	if *keyOverride != "" {
		key = *keyOverride
	}
	if *proxyOverride != "" {
		fmt.Sscanf(*proxyOverride, "%s", &pname)
		var n string
		var p int
		if _, err := fmt.Sscanf(*proxyOverride, "%[^:]:%d", &n, &p); err == nil {
			pname, rport = n, p
		}
	}
	_, lport, _ := net.SplitHostPort(*socksAddr)
	// 隧道参数跟随服务器下发（tcpMux 两端必须一致，否则登录失败）
	muxLine := ""
	if e.Frps.TCPMux != nil && !*e.Frps.TCPMux {
		pc := e.Frps.PoolCount
		if pc <= 0 {
			pc = 5
		}
		muxLine = fmt.Sprintf("transport.tcpMux = false\ntransport.poolCount = %d\n", pc)
	}
	_ = os.MkdirAll(*out, 0o700)
	toml := fmt.Sprintf(`serverAddr = %q
serverPort = %s
loginFailExit = true
auth.method = "token"
auth.token = %q
metadatas.device_id = %q
metadatas.device_key = %q
transport.protocol = "tcp"
transport.tls.enable = true
%slog.to = "console"
[[proxies]]
name = %q
type = "tcp"
localIP = "127.0.0.1"
localPort = %s
remotePort = %d
`, host, port, e.Frps.Token, e.DeviceID, key, muxLine, pname, lport, rport)
	_ = os.WriteFile(*out+"/frpc.toml", []byte(toml), 0o600)
	_ = os.WriteFile(*out+"/device.json", b, 0o600)
	log.Printf("frpc 配置已写入 %s/frpc.toml", *out)

	go socks5(*socksAddr, e.SocksUser, e.SocksPass)
	for {
		if !*noHB {
			hb, _ := json.Marshal(map[string]any{"running": true, "tunnelUp": true, "egressIp": "129.153.116.60", "egressPlace": "美国 · 模拟", "battery": 77, "conns": 0, "up": 0, "down": 0, "appVersion": "sim", "rotateCapable": false})
			req, _ := http.NewRequest("POST", *hub+"/api/device/heartbeat", bytes.NewReader(hb))
			req.Header.Set("Content-Type", "application/json")
			req.Header.Set("X-Device-Id", e.DeviceID)
			req.Header.Set("X-Device-Key", e.DeviceKey)
			if r, err := http.DefaultClient.Do(req); err == nil {
				rb, _ := io.ReadAll(r.Body)
				r.Body.Close()
				log.Printf("心跳 %d %s", r.StatusCode, bytes.TrimSpace(rb))
			}
		}
		time.Sleep(15 * time.Second)
	}
}

// 最小 SOCKS5（用户名/密码 + CONNECT），直接从本机出站。
func socks5(addr, user, pass string) {
	l, err := net.Listen("tcp", addr)
	if err != nil {
		log.Fatal(err)
	}
	for {
		c, err := l.Accept()
		if err != nil {
			continue
		}
		go func(c net.Conn) {
			defer c.Close()
			r := bufio.NewReader(c)
			h := make([]byte, 2)
			if _, err := io.ReadFull(r, h); err != nil || h[0] != 5 {
				return
			}
			io.ReadFull(r, make([]byte, h[1]))
			c.Write([]byte{5, 2})
			v := make([]byte, 2)
			io.ReadFull(r, v)
			u := make([]byte, v[1])
			io.ReadFull(r, u)
			pl := make([]byte, 1)
			io.ReadFull(r, pl)
			p := make([]byte, pl[0])
			io.ReadFull(r, p)
			if string(u) != user || string(p) != pass {
				c.Write([]byte{1, 1})
				return
			}
			c.Write([]byte{1, 0})
			req := make([]byte, 4)
			io.ReadFull(r, req)
			var host string
			switch req[3] {
			case 1:
				b := make([]byte, 4)
				io.ReadFull(r, b)
				host = net.IP(b).String()
			case 3:
				l := make([]byte, 1)
				io.ReadFull(r, l)
				b := make([]byte, l[0])
				io.ReadFull(r, b)
				host = string(b)
			default:
				return
			}
			pb := make([]byte, 2)
			io.ReadFull(r, pb)
			up, err := net.DialTimeout("tcp", fmt.Sprintf("%s:%d", host, int(pb[0])<<8|int(pb[1])), 10*time.Second)
			if err != nil {
				c.Write([]byte{5, 4, 0, 1, 0, 0, 0, 0, 0, 0})
				return
			}
			defer up.Close()
			c.Write([]byte{5, 0, 0, 1, 0, 0, 0, 0, 0, 0})
			go io.Copy(up, r)
			io.Copy(c, up)
		}(c)
	}
}
