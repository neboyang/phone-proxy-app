// pp-hub：Phone Proxy 多手机节点服务端。
// 设备接口（加入/心跳/命令结果）+ frps HTTP 插件 + 统一入口网关（SOCKS5/HTTP）+ 管理后台。
// 约定见 docs/HUB-API.md。
package main

import (
	"bytes"
	"embed"
	"flag"
	"io"
	"io/fs"
	"log"
	"net"
	"net/http"
	"os"
	"os/signal"
	"syscall"
	"time"

	"golang.org/x/crypto/bcrypt"
)

//go:embed web/*
var webFS embed.FS

func logf(format string, args ...any) { log.Printf(format, args...) }

func main() {
	cfgPath := flag.String("config", "/etc/pp-hub/config.json", "配置文件")
	modeFlag := flag.String("mode", "", "运行模式：留空按配置（control / edge）")
	hashMode := flag.Bool("hash", false, "从标准输入读密码，输出 bcrypt 哈希后退出（部署用）")
	flag.Parse()
	log.SetFlags(log.LstdFlags)
	if *hashMode {
		pw, _ := io.ReadAll(io.LimitReader(os.Stdin, 1024))
		h, err := bcrypt.GenerateFromPassword(bytes.TrimSpace(pw), 12)
		if err != nil || len(bytes.TrimSpace(pw)) < 8 {
			log.Fatal("密码无效（至少 8 位）")
		}
		os.Stdout.Write(h)
		return
	}

	cfg, err := loadConfig(*cfgPath)
	if err != nil {
		log.Fatalf("读取配置失败：%v", err)
	}
	if *modeFlag != "" {
		cfg.Mode = *modeFlag
	}
	if cfg.isEdge() {
		runEdge(cfg)
		return
	}
	st, err := openStore(cfg.StateFile)
	if err != nil {
		log.Fatalf("打开状态失败：%v", err)
	}
	h := &Hub{cfg: cfg, store: st, tunnels: map[string]bool{}, edgeReports: map[string]edgeReport{}}
	adm := &Admin{h: h, sessions: map[string]*session{}, fails: map[string][]time.Time{}}

	mux := http.NewServeMux()
	// 设备接口（公网可达，经 caddy）
	mux.HandleFunc("/api/device/enroll", limitEnroll(h.handleEnroll))
	// 公开主页（无需登录）：下载 + 加入
	mux.HandleFunc("/api/public/home", h.handlePublicHome)
	mux.HandleFunc("/api/public/version", h.handlePublicVersion)
	mux.HandleFunc("/download/", h.handleDownload)
	mux.HandleFunc("/api/device/heartbeat", h.handleHeartbeat)
	mux.HandleFunc("/api/device/command-result", h.handleCommandResult)
	// frps 插件（仅本机）
	mux.HandleFunc("/frps-plugin", h.handlePlugin)
	// 地区节点（edge）同步与上报
	mux.HandleFunc("/api/edge/sync", h.handleEdgeSync)
	mux.HandleFunc("/api/edge/report", h.handleEdgeReport)
	// 管理后台
	mux.HandleFunc("/api/admin/login", adm.handleLogin)
	mux.HandleFunc("/api/admin/logout", adm.handleLogout)
	mux.HandleFunc("/api/admin/session", adm.handleSessionInfo)
	mux.HandleFunc("/api/admin/state", adm.auth(adm.handleState))
	mux.HandleFunc("/api/admin/device/", adm.auth(adm.handleDevice))
	mux.HandleFunc("/api/admin/account", adm.auth(adm.handleAccount))
	mux.HandleFunc("/api/admin/account/", adm.auth(adm.handleAccount))
	mux.HandleFunc("/api/admin/join", adm.auth(adm.handleJoin))
	sub, _ := fs.Sub(webFS, "web")
	static := http.FileServer(http.FS(sub))
	mux.HandleFunc("/", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("X-Frame-Options", "DENY")
		w.Header().Set("X-Content-Type-Options", "nosniff")
		w.Header().Set("Referrer-Policy", "no-referrer")
		w.Header().Set("Content-Security-Policy", "default-src 'self'; img-src 'self' data:; style-src 'self' 'unsafe-inline'; script-src 'self' 'unsafe-inline'")
		static.ServeHTTP(w, r)
	})

	srv := &http.Server{Addr: cfg.AdminListen, Handler: mux, ReadHeaderTimeout: 10 * time.Second,
		ReadTimeout: 30 * time.Second, WriteTimeout: 30 * time.Second, IdleTimeout: 120 * time.Second}
	go func() {
		logf("管理后台/设备接口监听 %s", cfg.AdminListen)
		if err := srv.ListenAndServe(); err != nil && err != http.ErrServerClosed {
			log.Fatalf("HTTP 服务失败：%v", err)
		}
	}()

	gl, err := net.Listen("tcp", cfg.GatewayListen)
	if err != nil {
		log.Fatalf("网关监听 %s 失败：%v", cfg.GatewayListen, err)
	}
	logf("网关监听 %s（连接串显示为 %s:%d）", cfg.GatewayListen, cfg.GatewayHost, cfg.GatewayPort)
	go h.serveGateway(gl)

	// 流量计数每分钟落盘
	go func() {
		for range time.Tick(time.Minute) {
			st.Flush()
		}
	}()

	sig := make(chan os.Signal, 1)
	signal.Notify(sig, syscall.SIGINT, syscall.SIGTERM)
	<-sig
	logf("退出，保存状态")
	gl.Close()
	st.Flush()
}

// runEdge：地区节点模式。只开本机 frps 插件接口 + 公网网关；设备/账号来自控制中心同步（缓存在 stateFile）。
func runEdge(cfg *Config) {
	if cfg.StateFile == "" || cfg.StateFile == "/var/lib/pp-hub/state.json" {
		cfg.StateFile = "/var/lib/pp-hub/edge-cache.json"
	}
	st, err := openStore(cfg.StateFile)
	if err != nil {
		log.Fatalf("打开节点缓存失败：%v", err)
	}
	h := &Hub{cfg: cfg, store: st, tunnels: map[string]bool{}, edgeReports: map[string]edgeReport{}}
	startEdge(h)

	mux := http.NewServeMux()
	mux.HandleFunc("/frps-plugin", h.handlePlugin)
	mux.HandleFunc("/", func(w http.ResponseWriter, r *http.Request) { http.NotFound(w, r) })
	srv := &http.Server{Addr: cfg.AdminListen, Handler: mux, ReadHeaderTimeout: 10 * time.Second,
		ReadTimeout: 30 * time.Second, WriteTimeout: 30 * time.Second}
	go func() {
		logf("节点 %s：frps 插件接口监听 %s，控制中心 %s", cfg.EdgeID, cfg.AdminListen, cfg.ControlURL)
		if err := srv.ListenAndServe(); err != nil && err != http.ErrServerClosed {
			log.Fatalf("插件接口失败：%v", err)
		}
	}()
	gl, err := net.Listen("tcp", cfg.GatewayListen)
	if err != nil {
		log.Fatalf("网关监听 %s 失败：%v", cfg.GatewayListen, err)
	}
	logf("节点 %s：网关监听 %s", cfg.EdgeID, cfg.GatewayListen)
	go h.serveGateway(gl)

	sig := make(chan os.Signal, 1)
	signal.Notify(sig, syscall.SIGINT, syscall.SIGTERM)
	<-sig
	logf("节点退出")
	gl.Close()
	st.Flush()
}
