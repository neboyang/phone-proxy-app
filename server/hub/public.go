package main

// 公开主页用的接口（无需登录）：App 下载信息 + 加入二维码；APK 下载；加入接口按来源 IP 限速。

import (
	"encoding/json"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"
)

const apkFile = "phone-proxy.apk"

type apkMeta struct {
	Version   string    `json:"version"`
	Size      int64     `json:"size"`
	SHA256    string    `json:"sha256"`
	UpdatedAt time.Time `json:"updatedAt"`
}

func (h *Hub) downloadDir() string {
	if h.cfg.DownloadDir != "" {
		return h.cfg.DownloadDir
	}
	return "/var/lib/pp-hub/download"
}

func (h *Hub) readAPKMeta() *apkMeta {
	b, err := os.ReadFile(filepath.Join(h.downloadDir(), "apk.json"))
	if err != nil {
		return nil
	}
	var m apkMeta
	if json.Unmarshal(b, &m) != nil || m.Version == "" {
		return nil
	}
	if _, err := os.Stat(filepath.Join(h.downloadDir(), apkFile)); err != nil {
		return nil
	}
	return &m
}

// GET /api/public/home
func (h *Hub) handlePublicHome(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		errJSON(w, 405, "方法不允许")
		return
	}
	var join map[string]any
	h.store.View(func(s *State) {
		if s.JoinEnabled && s.JoinCode != "" {
			link := h.joinLink(s.JoinCode)
			join = map[string]any{"link": link, "qr": qrDataURI(link)}
		}
	})
	resp := map[string]any{"join": join, "gateway": map[string]any{"host": h.cfg.GatewayHost, "port": h.cfg.GatewayPort}}
	if m := h.readAPKMeta(); m != nil {
		resp["apk"] = map[string]any{"version": m.Version, "size": m.Size, "sha256": m.SHA256,
			"updatedAt": m.UpdatedAt, "url": "/download/" + apkFile + "?v=" + m.Version}
	}
	w.Header().Set("Cache-Control", "no-store")
	writeJSON(w, 200, resp)
}

// GET /download/phone-proxy.apk
func (h *Hub) handleDownload(w http.ResponseWriter, r *http.Request) {
	if r.URL.Path != "/download/"+apkFile || (r.Method != http.MethodGet && r.Method != http.MethodHead) {
		http.NotFound(w, r)
		return
	}
	m := h.readAPKMeta()
	if m == nil {
		http.Error(w, "安装包暂未上传", 404)
		return
	}
	// 20MB 安装包在慢速/跨境线路上远超全局 30 秒写超时：本请求单独放开
	_ = http.NewResponseController(w).SetWriteDeadline(time.Time{})
	w.Header().Set("Content-Type", "application/vnd.android.package-archive")
	w.Header().Set("Content-Disposition", `attachment; filename="PhoneProxy-`+m.Version+`.apk"`)
	w.Header().Set("X-Content-Type-Options", "nosniff")
	http.ServeFile(w, r, filepath.Join(h.downloadDir(), apkFile))
}

// 加入码公开展示后，加入接口按来源 IP 限速：每小时最多 enrollLimit 次。
const enrollLimit = 10

type ipLimiter struct {
	mu   sync.Mutex
	hits map[string][]time.Time
}

func (l *ipLimiter) allow(ip string) bool {
	l.mu.Lock()
	defer l.mu.Unlock()
	cut := time.Now().Add(-time.Hour)
	recent := l.hits[ip][:0]
	for _, t := range l.hits[ip] {
		if t.After(cut) {
			recent = append(recent, t)
		}
	}
	if len(recent) >= enrollLimit {
		l.hits[ip] = recent
		return false
	}
	l.hits[ip] = append(recent, time.Now())
	if len(l.hits) > 10000 { // 防止内存无限增长
		l.hits = map[string][]time.Time{}
	}
	return true
}

func limitEnroll(next http.HandlerFunc) http.HandlerFunc {
	l := &ipLimiter{hits: map[string][]time.Time{}}
	return func(w http.ResponseWriter, r *http.Request) {
		if !l.allow(clientIP(r)) {
			errJSON(w, 429, "加入请求过于频繁，请一小时后再试")
			return
		}
		next(w, r)
	}
}

// GET /api/public/version —— App 检查更新用：只返回安装包信息（不含加入码等），下载地址为绝对地址
func (h *Hub) handlePublicVersion(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		errJSON(w, 405, "方法不允许")
		return
	}
	w.Header().Set("Cache-Control", "no-store")
	m := h.readAPKMeta()
	if m == nil {
		errJSON(w, 404, "暂无安装包")
		return
	}
	writeJSON(w, 200, map[string]any{"version": m.Version, "size": m.Size, "sha256": m.SHA256, "updatedAt": m.UpdatedAt,
		"url": strings.TrimRight(h.cfg.HubURL, "/") + "/download/" + apkFile + "?v=" + m.Version})
}
