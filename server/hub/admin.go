package main

import (
	"encoding/base64"
	"fmt"
	"net"
	"net/http"
	"net/url"
	"strings"
	"sync"
	"time"

	qrcode "github.com/skip2/go-qrcode"
	"golang.org/x/crypto/bcrypt"
)

const sessionTTL = 12 * time.Hour

type session struct {
	csrf    string
	expires time.Time
}

type Admin struct {
	h        *Hub
	mu       sync.Mutex
	sessions map[string]*session
	fails    map[string][]time.Time // 按来源 IP 记录失败时间
}

func clientIP(r *http.Request) string {
	// 经 caddy 转发时取 X-Real-IP（caddy 配置里设置），否则取直连地址
	if ip := r.Header.Get("X-Real-IP"); ip != "" {
		return ip
	}
	host, _, _ := net.SplitHostPort(r.RemoteAddr)
	return host
}

func (a *Admin) session(r *http.Request) *session {
	c, err := r.Cookie("pphub_sess")
	if err != nil {
		return nil
	}
	a.mu.Lock()
	defer a.mu.Unlock()
	s := a.sessions[c.Value]
	if s == nil || time.Now().After(s.expires) {
		delete(a.sessions, c.Value)
		return nil
	}
	return s
}

// auth 包装需要登录的接口：校验会话；非 GET 请求还要校验 X-CSRF-Token。
func (a *Admin) auth(fn func(w http.ResponseWriter, r *http.Request)) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		s := a.session(r)
		if s == nil {
			errJSON(w, 401, "请先登录")
			return
		}
		if r.Method != http.MethodGet && !eq(r.Header.Get("X-CSRF-Token"), s.csrf) {
			errJSON(w, 403, "CSRF 校验失败，请刷新页面")
			return
		}
		fn(w, r)
	}
}

func (a *Admin) handleLogin(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		errJSON(w, 405, "方法不允许")
		return
	}
	ip := clientIP(r)
	a.mu.Lock()
	recent := a.fails[ip][:0]
	for _, t := range a.fails[ip] {
		if time.Since(t) < 10*time.Minute {
			recent = append(recent, t)
		}
	}
	a.fails[ip] = recent
	locked := len(recent) >= 5
	a.mu.Unlock()
	if locked {
		errJSON(w, 429, "失败次数过多，请 10 分钟后再试")
		return
	}
	var req struct {
		Password string `json:"password"`
	}
	if err := readJSON(r, &req); err != nil {
		errJSON(w, 400, "请求格式错误")
		return
	}
	if bcrypt.CompareHashAndPassword([]byte(a.h.cfg.AdminPassHash), []byte(req.Password)) != nil {
		a.mu.Lock()
		a.fails[ip] = append(a.fails[ip], time.Now())
		a.mu.Unlock()
		time.Sleep(600 * time.Millisecond)
		logf("后台登录失败，来自 %s", ip)
		errJSON(w, 401, "密码错误")
		return
	}
	token, csrf := randToken(32), randToken(24)
	a.mu.Lock()
	a.sessions[token] = &session{csrf: csrf, expires: time.Now().Add(sessionTTL)}
	delete(a.fails, ip)
	a.mu.Unlock()
	http.SetCookie(w, &http.Cookie{Name: "pphub_sess", Value: token, Path: "/", HttpOnly: true,
		Secure: strings.HasPrefix(a.h.cfg.HubURL, "https"), SameSite: http.SameSiteStrictMode, MaxAge: int(sessionTTL.Seconds())})
	writeJSON(w, 200, map[string]string{"csrf": csrf})
}

func (a *Admin) handleSessionInfo(w http.ResponseWriter, r *http.Request) {
	s := a.session(r)
	if s == nil {
		errJSON(w, 401, "请先登录")
		return
	}
	writeJSON(w, 200, map[string]string{"csrf": s.csrf})
}

func (a *Admin) handleLogout(w http.ResponseWriter, r *http.Request) {
	if c, err := r.Cookie("pphub_sess"); err == nil {
		a.mu.Lock()
		delete(a.sessions, c.Value)
		a.mu.Unlock()
	}
	http.SetCookie(w, &http.Cookie{Name: "pphub_sess", Value: "", Path: "/", MaxAge: -1})
	writeJSON(w, 200, map[string]bool{"ok": true})
}

/* ---------------- 数据视图 ---------------- */

type deviceView struct {
	ID         string         `json:"id"`
	Slug       string         `json:"slug"`
	Name       string         `json:"name"`
	Model      string         `json:"model"`
	Enabled    bool           `json:"enabled"`
	Online     bool           `json:"online"`
	Tunnel     bool           `json:"tunnel"`
	LastSeen   *time.Time     `json:"lastSeen"`
	CreatedAt  time.Time      `json:"createdAt"`
	RemotePort int            `json:"remotePort"`
	Status     DeviceStatus   `json:"status"`
	TotalUp    int64          `json:"totalUp"`
	TotalDown  int64          `json:"totalDown"`
	Pending    []Command      `json:"pending"`
	LastResult *CommandResult `json:"lastResult"`
	Node       string         `json:"node"`
	NodeName   string         `json:"nodeName"`
}

type accountView struct {
	Name      string    `json:"name"`
	Password  string    `json:"password"`
	Note      string    `json:"note"`
	Enabled   bool      `json:"enabled"`
	Devices   []string  `json:"devices"`
	CreatedAt time.Time `json:"createdAt"`
	TotalUp   int64     `json:"totalUp"`
	TotalDown int64     `json:"totalDown"`
}

func qrDataURI(s string) string {
	png, err := qrcode.Encode(s, qrcode.Medium, 320)
	if err != nil {
		return ""
	}
	return "data:image/png;base64," + base64.StdEncoding.EncodeToString(png)
}

func (h *Hub) joinLink(code string) string {
	payload := fmt.Sprintf(`{"v":2,"hub":%q,"code":%q}`, h.cfg.HubURL, code)
	return "pproxy://join?d=" + base64.RawURLEncoding.EncodeToString([]byte(payload))
}

func (a *Admin) handleState(w http.ResponseWriter, r *http.Request) {
	var devs []deviceView
	var accs []accountView
	var join map[string]any
	a.h.store.View(func(s *State) {
		for _, d := range sortedDevices(s) {
			n, _ := a.h.cfg.node(d.Node)
			v := deviceView{ID: d.ID, Slug: d.Slug, Name: d.Name, Model: d.Model, Enabled: d.Enabled,
				Online: a.h.online(d), Tunnel: a.h.tunnelUp(d), CreatedAt: d.CreatedAt,
				RemotePort: d.RemotePort, Status: d.Status, TotalUp: d.TotalUp, TotalDown: d.TotalDown,
				Pending: d.Commands, LastResult: d.LastResult, Node: n.ID, NodeName: n.Name}
			if !d.LastSeen.IsZero() {
				t := d.LastSeen
				v.LastSeen = &t
			}
			devs = append(devs, v)
		}
		for _, x := range sortedAccounts(s) {
			accs = append(accs, accountView{x.Name, x.Password, x.Note, x.Enabled, x.Devices, x.CreatedAt, x.TotalUp, x.TotalDown})
		}
		link := a.h.joinLink(s.JoinCode)
		join = map[string]any{"enabled": s.JoinEnabled, "link": link, "qr": qrDataURI(link)}
	})
	if devs == nil {
		devs = []deviceView{}
	}
	if accs == nil {
		accs = []accountView{}
	}
	nodes := []map[string]any{}
	for _, n := range a.h.cfg.nodes() {
		if n.Local {
			n = fillLocal(a.h.cfg, n)
		}
		nv := map[string]any{"id": n.ID, "name": n.Name, "gateway": fmt.Sprintf("%s:%d", n.GatewayHost, n.GatewayPort), "local": n.Local}
		if !n.Local {
			a.h.edgeMu.Lock()
			r, ok := a.h.edgeReports[n.ID]
			a.h.edgeMu.Unlock()
			nv["reporting"] = ok && time.Since(r.At) < edgeReportFresh
			if ok {
				nv["lastReport"] = r.At
			}
		}
		nodes = append(nodes, nv)
	}
	writeJSON(w, 200, map[string]any{
		"devices": devs, "accounts": accs, "join": join, "nodes": nodes,
		"gateway": map[string]any{"host": a.h.cfg.GatewayHost, "port": a.h.cfg.GatewayPort},
		"now":     time.Now(),
	})
}

/* ---------------- 设备操作 ---------------- */

// /api/admin/device/{id}            PATCH {name?, slug?, enabled?} / DELETE
// /api/admin/device/{id}/command    POST {type}
func (a *Admin) handleDevice(w http.ResponseWriter, r *http.Request) {
	rest := strings.TrimPrefix(r.URL.Path, "/api/admin/device/")
	id, sub, _ := strings.Cut(rest, "/")
	switch {
	case sub == "command" && r.Method == http.MethodPost:
		var req struct {
			Type string `json:"type"`
		}
		if err := readJSON(r, &req); err != nil || (req.Type != "rotate" && req.Type != "restart" && req.Type != "stop") {
			errJSON(w, 400, "未知命令")
			return
		}
		err := a.h.store.Update(func(s *State) error {
			d := s.Devices[id]
			if d == nil {
				return errNoDev
			}
			cmd := Command{ID: "c_" + randAlnum(8), Type: req.Type, At: time.Now()}
			d.Commands = append(d.Commands, cmd)
			d.LastResult = &CommandResult{ID: cmd.ID, Type: req.Type, Message: "已下发，等待手机执行（最长 30 秒）", At: time.Now()}
			return nil
		})
		if err != nil {
			errJSON(w, 404, err.Error())
			return
		}
		writeJSON(w, 200, map[string]bool{"ok": true})
	case sub == "" && r.Method == http.MethodPatch:
		var req struct {
			Name    *string `json:"name"`
			Slug    *string `json:"slug"`
			Enabled *bool   `json:"enabled"`
			Node    *string `json:"node"`
		}
		if err := readJSON(r, &req); err != nil {
			errJSON(w, 400, "请求格式错误")
			return
		}
		err := a.h.store.Update(func(s *State) error {
			d := s.Devices[id]
			if d == nil {
				return errNoDev
			}
			if req.Slug != nil {
				slug := strings.ToLower(strings.TrimSpace(*req.Slug))
				if !reSlug.MatchString(slug) {
					return fmt.Errorf("代号只能是 1–12 位小写字母或数字")
				}
				for _, x := range s.Devices {
					if x.ID != id && x.Slug == slug {
						return fmt.Errorf("代号 %s 已被占用", slug)
					}
				}
				d.Slug = slug
			}
			if req.Name != nil {
				d.Name = clip(*req.Name, 24)
			}
			if req.Enabled != nil {
				d.Enabled = *req.Enabled
			}
			if req.Node != nil {
				n, ok := a.h.cfg.node(strings.TrimSpace(*req.Node))
				if !ok {
					return fmt.Errorf("没有这个节点")
				}
				if n.ID != d.Node {
					logf("设备 %s 改到节点 %s", d.Slug, n.ID)
				}
				d.Node = n.ID
			}
			return nil
		})
		if err != nil {
			errJSON(w, 400, err.Error())
			return
		}
		writeJSON(w, 200, map[string]bool{"ok": true})
	case sub == "" && r.Method == http.MethodDelete:
		_ = a.h.store.Update(func(s *State) error {
			delete(s.Devices, id)
			for _, acc := range s.Accounts {
				out := acc.Devices[:0]
				for _, x := range acc.Devices {
					if x != id {
						out = append(out, x)
					}
				}
				acc.Devices = out
			}
			return nil
		})
		writeJSON(w, 200, map[string]bool{"ok": true})
	default:
		errJSON(w, 404, "未知接口")
	}
}

/* ---------------- 账号 ---------------- */

type accountReq struct {
	Name     string   `json:"name"`
	Password *string  `json:"password"`
	Note     *string  `json:"note"`
	Enabled  *bool    `json:"enabled"`
	Devices  []string `json:"devices"`
}

// POST /api/admin/account                 新建
// PATCH/DELETE /api/admin/account/{name}
// GET /api/admin/account/{name}/connections
func (a *Admin) handleAccount(w http.ResponseWriter, r *http.Request) {
	rest := strings.TrimPrefix(strings.TrimPrefix(r.URL.Path, "/api/admin/account"), "/")
	name, sub, _ := strings.Cut(rest, "/")
	switch {
	case name == "" && r.Method == http.MethodPost:
		var req accountReq
		if err := readJSON(r, &req); err != nil {
			errJSON(w, 400, "请求格式错误")
			return
		}
		req.Name = strings.ToLower(strings.TrimSpace(req.Name))
		if !reAccount.MatchString(req.Name) {
			errJSON(w, 400, "账号名只能是 2–20 位小写字母、数字或下划线（不能含 -）")
			return
		}
		pw := randToken(12)
		if req.Password != nil && strings.TrimSpace(*req.Password) != "" {
			pw = strings.TrimSpace(*req.Password)
		}
		if len(pw) < 8 {
			errJSON(w, 400, "密码至少 8 位")
			return
		}
		err := a.h.store.Update(func(s *State) error {
			if s.Accounts[req.Name] != nil {
				return fmt.Errorf("账号 %s 已存在", req.Name)
			}
			acc := &Account{Name: req.Name, Password: pw, Enabled: true, Devices: cleanDevices(s, req.Devices), CreatedAt: time.Now()}
			if req.Note != nil {
				acc.Note = clip(*req.Note, 60)
			}
			s.Accounts[req.Name] = acc
			return nil
		})
		if err != nil {
			errJSON(w, 400, err.Error())
			return
		}
		writeJSON(w, 200, map[string]any{"ok": true, "password": pw})
	case name != "" && sub == "" && r.Method == http.MethodPatch:
		var req accountReq
		if err := readJSON(r, &req); err != nil {
			errJSON(w, 400, "请求格式错误")
			return
		}
		err := a.h.store.Update(func(s *State) error {
			acc := s.Accounts[name]
			if acc == nil {
				return fmt.Errorf("账号不存在")
			}
			if req.Password != nil {
				pw := strings.TrimSpace(*req.Password)
				if pw == "" {
					pw = randToken(12)
				}
				if len(pw) < 8 {
					return fmt.Errorf("密码至少 8 位")
				}
				acc.Password = pw
			}
			if req.Note != nil {
				acc.Note = clip(*req.Note, 60)
			}
			if req.Enabled != nil {
				acc.Enabled = *req.Enabled
			}
			if req.Devices != nil {
				acc.Devices = cleanDevices(s, req.Devices)
			}
			return nil
		})
		if err != nil {
			errJSON(w, 400, err.Error())
			return
		}
		writeJSON(w, 200, map[string]bool{"ok": true})
	case name != "" && sub == "" && r.Method == http.MethodDelete:
		_ = a.h.store.Update(func(s *State) error { delete(s.Accounts, name); return nil })
		writeJSON(w, 200, map[string]bool{"ok": true})
	case name != "" && sub == "connections" && r.Method == http.MethodGet:
		type conn struct {
			Slug   string `json:"slug"`
			Name   string `json:"name"`
			Node   string `json:"node"`
			Online bool   `json:"online"`
			User   string `json:"user"`
			Socks  string `json:"socks"`
			HTTP   string `json:"http"`
			QR     string `json:"qr"`
		}
		var out []conn
		var found bool
		a.h.store.View(func(s *State) {
			acc := s.Accounts[name]
			if acc == nil {
				return
			}
			found = true
			for _, d := range sortedDevices(s) {
				if !acc.allows(d.ID) {
					continue
				}
				user := acc.Name + "-" + d.Slug
				n, _ := a.h.cfg.node(d.Node) // 连接串用手机所在节点的入口
				hp := fmt.Sprintf("%s:%d", n.GatewayHost, n.GatewayPort)
				cred := url.QueryEscape(user) + ":" + url.QueryEscape(acc.Password)
				socks := "socks5://" + cred + "@" + hp + "#" + url.PathEscape(d.Name)
				out = append(out, conn{d.Slug, d.Name, n.Name, a.h.online(d), user, socks, "http://" + cred + "@" + hp, qrDataURI(socks)})
			}
		})
		if !found {
			errJSON(w, 404, "账号不存在")
			return
		}
		if out == nil {
			out = []conn{}
		}
		writeJSON(w, 200, out)
	default:
		errJSON(w, 404, "未知接口")
	}
}

func cleanDevices(s *State, in []string) []string {
	out := []string{}
	for _, d := range in {
		if d == "*" {
			return []string{"*"}
		}
		if s.Devices[d] != nil {
			out = append(out, d)
		}
	}
	return out
}

/* ---------------- 加入码 ---------------- */

// POST /api/admin/join  {action: "regenerate" | "enable" | "disable"}
func (a *Admin) handleJoin(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Action string `json:"action"`
	}
	if err := readJSON(r, &req); err != nil {
		errJSON(w, 400, "请求格式错误")
		return
	}
	err := a.h.store.Update(func(s *State) error {
		switch req.Action {
		case "regenerate":
			s.JoinCode = randToken(12)
			s.JoinEnabled = true
		case "enable":
			s.JoinEnabled = true
		case "disable":
			s.JoinEnabled = false
		default:
			return fmt.Errorf("未知操作")
		}
		return nil
	})
	if err != nil {
		errJSON(w, 400, err.Error())
		return
	}
	writeJSON(w, 200, map[string]bool{"ok": true})
}
