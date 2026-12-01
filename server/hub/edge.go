package main

// 多节点（HUB-API 第 10 节）：
//   控制中心：GET /api/edge/sync（下发本节点设备 + 全部账号）、POST /api/edge/report（隧道状态 + 流量增量）。
//   edge 模式：定时同步（失败沿用缓存）、定时上报；frps 插件与网关复用控制中心的同一套代码。

import (
	"bytes"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"
)

const (
	edgeSyncEvery   = 10 * time.Second
	edgeReportEvery = 15 * time.Second
	edgeReportFresh = 45 * time.Second
)

type edgeReport struct {
	At      time.Time
	Tunnels map[string]bool
}

// otherDevice：不在本节点的设备（edge 网关据此给出“请连接某节点”的指引）。
type otherDevice struct {
	ID      string `json:"id"`
	Slug    string `json:"slug"`
	Node    string `json:"node"`    // 节点名
	Gateway string `json:"gateway"` // host:port
}

type syncDevice struct {
	ID         string    `json:"id"`
	KeyHash    string    `json:"keyHash"`
	Slug       string    `json:"slug"`
	ProxyName  string    `json:"proxyName"`
	RemotePort int       `json:"remotePort"`
	SocksUser  string    `json:"socksUser"`
	SocksPass  string    `json:"socksPass"`
	Enabled    bool      `json:"enabled"`
	LastSeen   time.Time `json:"lastSeen"`
}

type syncAccount struct {
	Name     string   `json:"name"`
	Password string   `json:"password"`
	Enabled  bool     `json:"enabled"`
	Devices  []string `json:"devices"`
}

type syncPayload struct {
	Node      Node          `json:"node"`
	TCPMux    bool          `json:"tcpMux"`
	PoolCount int           `json:"poolCount"`
	Devices   []syncDevice  `json:"devices"`
	Accounts  []syncAccount `json:"accounts"`
	Others    []otherDevice `json:"others"`
}

type trafficDelta struct {
	Up   int64 `json:"up"`
	Down int64 `json:"down"`
}

type reportPayload struct {
	Tunnels  map[string]bool         `json:"tunnels"`
	Devices  map[string]trafficDelta `json:"devices"`
	Accounts map[string]trafficDelta `json:"accounts"`
}

/* ---------------- 控制中心侧 ---------------- */

// edgeAuth 校验 X-Edge-Id / X-Edge-Token（常量时间比较），返回远端节点。
func (h *Hub) edgeAuth(r *http.Request) (Node, bool) {
	id, tok := r.Header.Get("X-Edge-Id"), r.Header.Get("X-Edge-Token")
	if id == "" || tok == "" {
		return Node{}, false
	}
	for _, n := range h.cfg.nodes() {
		if n.ID == id && !n.Local && n.EdgeToken != "" && eq(n.EdgeToken, tok) {
			return n, true
		}
	}
	return Node{}, false
}

func (h *Hub) handleEdgeSync(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		errJSON(w, 405, "方法不允许")
		return
	}
	n, ok := h.edgeAuth(r)
	if !ok {
		logf("拒绝节点同步：凭据无效（edge=%q，来自 %s）", r.Header.Get("X-Edge-Id"), clientIP(r))
		errJSON(w, 401, "节点凭据无效")
		return
	}
	p := syncPayload{TCPMux: h.cfg.tcpMux(), PoolCount: h.cfg.poolCount(), Devices: []syncDevice{}, Accounts: []syncAccount{}, Others: []otherDevice{}}
	p.Node = n
	p.Node.EdgeToken, p.Node.FrpsToken = "", ""
	h.store.View(func(s *State) {
		for _, d := range sortedDevices(s) {
			dn, _ := h.cfg.node(d.Node)
			if dn.ID == n.ID {
				p.Devices = append(p.Devices, syncDevice{d.ID, d.KeyHash, d.Slug, d.ProxyName, d.RemotePort, d.SocksUser, d.SocksPass, d.Enabled, d.LastSeen})
			} else {
				p.Others = append(p.Others, otherDevice{d.ID, d.Slug, dn.Name, fmt.Sprintf("%s:%d", dn.GatewayHost, dn.GatewayPort)})
			}
		}
		for _, a := range sortedAccounts(s) {
			p.Accounts = append(p.Accounts, syncAccount{a.Name, a.Password, a.Enabled, append([]string{}, a.Devices...)})
		}
	})
	writeJSON(w, 200, p)
}

func (h *Hub) handleEdgeReport(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		errJSON(w, 405, "方法不允许")
		return
	}
	n, ok := h.edgeAuth(r)
	if !ok {
		logf("拒绝节点上报：凭据无效（edge=%q，来自 %s）", r.Header.Get("X-Edge-Id"), clientIP(r))
		errJSON(w, 401, "节点凭据无效")
		return
	}
	var rp reportPayload
	if err := readJSON(r, &rp); err != nil {
		errJSON(w, 400, "请求格式错误")
		return
	}
	// 只接受属于该节点的设备的隧道状态与流量
	mine := map[string]bool{}
	h.store.View(func(s *State) {
		for id, d := range s.Devices {
			if dn, _ := h.cfg.node(d.Node); dn.ID == n.ID {
				mine[id] = true
			}
		}
	})
	tun := map[string]bool{}
	for id, up := range rp.Tunnels {
		if mine[id] && up {
			tun[id] = true
		}
	}
	h.edgeMu.Lock()
	h.edgeReports[n.ID] = edgeReport{At: time.Now(), Tunnels: tun}
	h.edgeMu.Unlock()
	for id, t := range rp.Devices {
		if mine[id] && t.Up >= 0 && t.Down >= 0 {
			h.store.AddTraffic(id, "", t.Up, t.Down)
		}
	}
	for name, t := range rp.Accounts {
		if t.Up >= 0 && t.Down >= 0 {
			h.store.AddTraffic("", name, t.Up, t.Down)
		}
	}
	writeJSON(w, 200, map[string]bool{"ok": true})
}

/* ---------------- edge 侧 ---------------- */

type edgeRuntime struct {
	h      *Hub
	client *http.Client

	mu        sync.Mutex
	others    []otherDevice
	node      Node
	lastOK    time.Time
	lastErrAt time.Time
	devDelta  map[string]trafficDelta
	accDelta  map[string]trafficDelta

	kickCh   chan struct{}
	lastKick time.Time
}

// kick：插件因凭据不符拒绝登录时调用——可能是手机刚重新加入（密钥已换）而快照还旧，立即补一次同步（最多每 3 秒一次）。
func (e *edgeRuntime) kick() {
	e.mu.Lock()
	if time.Since(e.lastKick) < 3*time.Second {
		e.mu.Unlock()
		return
	}
	e.lastKick = time.Now()
	e.mu.Unlock()
	select {
	case e.kickCh <- struct{}{}:
	default:
	}
}

func (e *edgeRuntime) metaPath() string {
	return filepath.Join(filepath.Dir(e.h.cfg.StateFile), "edge-meta.json")
}

// addTraffic 由网关 relay 调用：edge 上只累计增量，定时报给控制中心。
func (e *edgeRuntime) addTraffic(deviceID, account string, up, down int64) {
	e.mu.Lock()
	defer e.mu.Unlock()
	d := e.devDelta[deviceID]
	d.Up += up
	d.Down += down
	e.devDelta[deviceID] = d
	a := e.accDelta[account]
	a.Up += up
	a.Down += down
	e.accDelta[account] = a
}

func (e *edgeRuntime) otherBySlug(slug string) (otherDevice, bool) {
	e.mu.Lock()
	defer e.mu.Unlock()
	for _, o := range e.others {
		if o.Slug == slug {
			return o, true
		}
	}
	return otherDevice{}, false
}

func (e *edgeRuntime) do(method, path string, body []byte) ([]byte, error) {
	req, err := http.NewRequest(method, strings.TrimRight(e.h.cfg.ControlURL, "/")+path, bytes.NewReader(body))
	if err != nil {
		return nil, err
	}
	req.Header.Set("X-Edge-Id", e.h.cfg.EdgeID)
	req.Header.Set("X-Edge-Token", e.h.cfg.EdgeToken)
	req.Header.Set("User-Agent", "pp-hub-edge/"+e.h.cfg.EdgeID)
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	resp, err := e.client.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	b, _ := io.ReadAll(io.LimitReader(resp.Body, 8<<20))
	if resp.StatusCode != 200 {
		return nil, fmt.Errorf("控制中心返回 %d：%s", resp.StatusCode, strings.TrimSpace(string(b)))
	}
	return b, nil
}

func (e *edgeRuntime) logErr(what string, err error) {
	e.mu.Lock()
	quiet := time.Since(e.lastErrAt) < 5*time.Minute
	if !quiet {
		e.lastErrAt = time.Now()
	}
	e.mu.Unlock()
	if !quiet {
		logf("%s失败（沿用上次数据）：%v", what, err)
	}
}

// syncOnce 拉取快照，替换本地设备/账号（写缓存文件），保存“其他节点设备”列表。
func (e *edgeRuntime) syncOnce() error {
	b, err := e.do("GET", "/api/edge/sync", nil)
	if err != nil {
		return err
	}
	var p syncPayload
	if err := json.Unmarshal(b, &p); err != nil {
		return fmt.Errorf("同步数据无法解析：%w", err)
	}
	if p.Node.ID != e.h.cfg.EdgeID {
		return fmt.Errorf("控制中心返回的节点 %q 与本机 %q 不符", p.Node.ID, e.h.cfg.EdgeID)
	}
	devs := map[string]*Device{}
	for _, d := range p.Devices {
		devs[d.ID] = &Device{ID: d.ID, KeyHash: d.KeyHash, Slug: d.Slug, ProxyName: d.ProxyName, RemotePort: d.RemotePort,
			SocksUser: d.SocksUser, SocksPass: d.SocksPass, Enabled: d.Enabled, LastSeen: d.LastSeen, Node: e.h.cfg.EdgeID}
	}
	accs := map[string]*Account{}
	for _, a := range p.Accounts {
		accs[a.Name] = &Account{Name: a.Name, Password: a.Password, Enabled: a.Enabled, Devices: a.Devices}
	}
	_ = e.h.store.Update(func(s *State) error {
		s.Devices, s.Accounts = devs, accs
		return nil
	})
	if p.Others == nil {
		p.Others = []otherDevice{}
	}
	e.mu.Lock()
	first := e.lastOK.IsZero()
	e.others, e.node, e.lastOK = p.Others, p.Node, time.Now()
	e.mu.Unlock()
	if mb, err := json.Marshal(map[string]any{"others": p.Others, "node": p.Node}); err == nil {
		tmp := e.metaPath() + ".tmp"
		if os.WriteFile(tmp, mb, 0o600) == nil {
			_ = os.Rename(tmp, e.metaPath())
		}
	}
	if first {
		logf("已与控制中心同步：本节点 %d 台手机、%d 个账号", len(devs), len(accs))
	}
	return nil
}

func (e *edgeRuntime) reportOnce() error {
	rp := reportPayload{Tunnels: map[string]bool{}}
	// 先在 store 锁内取端口，再逐个查监听（portListening 有自己的锁，避免锁嵌套）
	ports := map[string]int{}
	e.h.store.View(func(s *State) {
		for id, d := range s.Devices {
			ports[id] = d.RemotePort
		}
	})
	for id, p := range ports {
		rp.Tunnels[id] = e.h.portListening(p)
	}
	e.mu.Lock()
	rp.Devices, rp.Accounts = e.devDelta, e.accDelta
	e.devDelta, e.accDelta = map[string]trafficDelta{}, map[string]trafficDelta{}
	e.mu.Unlock()
	b, _ := json.Marshal(rp)
	if _, err := e.do("POST", "/api/edge/report", b); err != nil {
		// 失败：把增量加回去，下次再报
		e.mu.Lock()
		for k, v := range rp.Devices {
			d := e.devDelta[k]
			d.Up += v.Up
			d.Down += v.Down
			e.devDelta[k] = d
		}
		for k, v := range rp.Accounts {
			a := e.accDelta[k]
			a.Up += v.Up
			a.Down += v.Down
			e.accDelta[k] = a
		}
		e.mu.Unlock()
		return err
	}
	return nil
}

// startEdge 加载缓存的“其他节点设备”，启动同步与上报循环（循环本身吃掉异常，永不退出）。
func startEdge(h *Hub) {
	e := &edgeRuntime{h: h, client: &http.Client{Timeout: 15 * time.Second},
		devDelta: map[string]trafficDelta{}, accDelta: map[string]trafficDelta{}, kickCh: make(chan struct{}, 1)}
	h.edge = e
	if b, err := os.ReadFile(e.metaPath()); err == nil {
		var m struct {
			Others []otherDevice `json:"others"`
			Node   Node          `json:"node"`
		}
		if json.Unmarshal(b, &m) == nil {
			e.others, e.node = m.Others, m.Node
		}
	}
	loop := func(every time.Duration, what string, fn func() error, kick <-chan struct{}) {
		for {
			func() {
				defer func() {
					if r := recover(); r != nil {
						logf("%s异常：%v", what, r)
					}
				}()
				if err := fn(); err != nil {
					e.logErr(what, err)
				}
			}()
			select {
			case <-time.After(every):
			case <-kick:
			}
		}
	}
	go loop(edgeSyncEvery, "与控制中心同步", e.syncOnce, e.kickCh)
	go loop(edgeReportEvery, "向控制中心上报", e.reportOnce, nil)
}
