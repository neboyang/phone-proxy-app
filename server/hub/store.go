package main

import (
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"sync"
	"time"
)

// Config 是服务器端配置（/etc/pp-hub/config.json），部署脚本生成，不进仓库。
type Config struct {
	HubURL        string `json:"hubUrl"`        // 管理后台/设备接口的公网地址，如 https://pp.129-153-116-60.sslip.io
	AdminListen   string `json:"adminListen"`   // 127.0.0.1:8095
	GatewayListen string `json:"gatewayListen"` // 切换前 127.0.0.1:21090，切换后 0.0.0.0:21080
	GatewayHost   string `json:"gatewayHost"`   // 写进连接串的公网地址，如 129.153.116.60
	GatewayPort   int    `json:"gatewayPort"`   // 写进连接串的公网端口，如 21080
	AdminPassHash string `json:"adminPassHash"` // bcrypt
	FrpsServer    string `json:"frpsServer"`
	FrpsPort      int    `json:"frpsPort"`
	FrpsProto     string `json:"frpsProto"` // tcp
	FrpsToken     string `json:"frpsToken"`
	FrpsPoolCount int    `json:"frpsPoolCount,omitempty"` // 下发给手机的预建工作连接数（tcpMux=false 时生效），缺省 8，须 ≤ frps maxPoolCount
	FrpsTCPMux      *bool `json:"frpsTcpMux,omitempty"`      // 下发给手机的 tcpMux；必须与各节点 frps-phone 一致。缺省 true（兼容旧部署）
	GatewayPipeline *bool `json:"gatewayPipeline,omitempty"` // 网关连手机时 SOCKS5 握手管道化（缺省开），留作对比开关
	Nodes           []Node `json:"nodes,omitempty"`          // 多节点（见 HUB-API 第 10 节）；为空时只有本机一个节点 us

	// edge 模式（地区节点）专用
	Mode       string `json:"mode,omitempty"`       // "" / "control"（控制中心）或 "edge"
	ControlURL string `json:"controlUrl,omitempty"` // edge：控制中心地址，如 https://pp.129-153-116-60.sslip.io
	EdgeID     string `json:"edgeId,omitempty"`     // edge：本节点 ID，如 sg
	EdgeToken  string `json:"edgeToken,omitempty"`  // edge：与控制中心 nodes[].edgeToken 相同
	PortMin       int    `json:"portMin"`
	PortMax       int    `json:"portMax"`
	StateFile     string `json:"stateFile"`
	DownloadDir   string `json:"downloadDir"` // 公开主页的安装包目录，默认 /var/lib/pp-hub/download
}

// Node 是一个可接入手机的节点（frps 隧道 + 统一入口网关）。
type Node struct {
	ID          string `json:"id"`
	Name        string `json:"name"`
	FrpsServer  string `json:"frpsServer"`
	FrpsPort    int    `json:"frpsPort"`
	FrpsToken   string `json:"frpsToken,omitempty"` // 本机节点可省略，沿用 Config.FrpsToken
	GatewayHost string `json:"gatewayHost"`
	GatewayPort int    `json:"gatewayPort"`
	Local       bool   `json:"local,omitempty"`     // 控制中心本机节点
	EdgeToken   string `json:"edgeToken,omitempty"` // 远端节点访问 /api/edge/* 的凭据
}

// nodes 返回节点列表；未配置时由旧字段合成唯一的本机节点 us。
func (c *Config) nodes() []Node {
	if len(c.Nodes) > 0 {
		return c.Nodes
	}
	return []Node{{ID: "us", Name: "美国", FrpsServer: c.FrpsServer, FrpsPort: c.FrpsPort, FrpsToken: c.FrpsToken,
		GatewayHost: c.GatewayHost, GatewayPort: c.GatewayPort, Local: true}}
}

// localNode 控制中心本机节点（设备 node 为空时归属它）。
func (c *Config) localNode() Node {
	ns := c.nodes()
	for _, n := range ns {
		if n.Local {
			return fillLocal(c, n)
		}
	}
	return fillLocal(c, ns[0])
}

func fillLocal(c *Config, n Node) Node {
	if n.FrpsToken == "" {
		n.FrpsToken = c.FrpsToken
	}
	if n.GatewayHost == "" {
		n.GatewayHost = c.GatewayHost
	}
	if n.GatewayPort == 0 {
		n.GatewayPort = c.GatewayPort
	}
	if n.FrpsServer == "" {
		n.FrpsServer = c.FrpsServer
	}
	if n.FrpsPort == 0 {
		n.FrpsPort = c.FrpsPort
	}
	return n
}

// node 按 ID 找节点；空 ID 或找不到时返回本机节点（第二个返回值表示是否真的找到）。
func (c *Config) node(id string) (Node, bool) {
	if id == "" {
		return c.localNode(), true
	}
	for _, n := range c.nodes() {
		if n.ID == id {
			if n.Local {
				return fillLocal(c, n), true
			}
			return n, true
		}
	}
	return c.localNode(), false
}

func (c *Config) isEdge() bool { return c.Mode == "edge" }

// tcpMux 下发给手机的隧道多路复用设置（缺省 true）。
func (c *Config) tcpMux() bool { return c.FrpsTCPMux == nil || *c.FrpsTCPMux }

// poolCount 下发给手机的预建工作连接数（1..20，缺省 8）。
func (c *Config) poolCount() int {
	if c.FrpsPoolCount <= 0 {
		return 8
	}
	if c.FrpsPoolCount > 20 {
		return 20
	}
	return c.FrpsPoolCount
}

func loadConfig(path string) (*Config, error) {
	b, err := os.ReadFile(path)
	if err != nil {
		return nil, err
	}
	c := &Config{AdminListen: "127.0.0.1:8095", GatewayListen: "127.0.0.1:21090", GatewayPort: 21080,
		FrpsProto: "tcp", PortMin: 31000, PortMax: 31999, StateFile: "/var/lib/pp-hub/state.json"}
	if err := json.Unmarshal(b, c); err != nil {
		return nil, err
	}
	if c.isEdge() {
		if c.ControlURL == "" || c.EdgeID == "" || c.EdgeToken == "" {
			return nil, fmt.Errorf("edge 配置缺少 controlUrl / edgeId / edgeToken")
		}
		return c, nil
	}
	if c.FrpsToken == "" || c.AdminPassHash == "" || c.HubURL == "" {
		return nil, fmt.Errorf("配置缺少 frpsToken / adminPassHash / hubUrl")
	}
	return c, nil
}

// DeviceStatus 是手机心跳上报的最新状态。
type DeviceStatus struct {
	Running       bool   `json:"running"`
	TunnelUp      bool   `json:"tunnelUp"`
	EgressIP      string `json:"egressIp"`
	EgressPlace   string `json:"egressPlace"`
	Battery       int    `json:"battery"`
	Charging      bool   `json:"charging"`
	Conns         int    `json:"conns"`
	Up            int64  `json:"up"`
	Down          int64  `json:"down"`
	AppVersion    string `json:"appVersion"`
	RotateCapable bool   `json:"rotateCapable"`
}

type Command struct {
	ID   string    `json:"id"`
	Type string    `json:"type"` // rotate | restart | stop
	At   time.Time `json:"at"`
}

type CommandResult struct {
	ID      string    `json:"id"`
	Type    string    `json:"type"`
	OK      bool      `json:"ok"`
	Message string    `json:"message"`
	At      time.Time `json:"at"`
}

type Device struct {
	ID         string         `json:"id"`
	KeyHash    string         `json:"keyHash"` // sha256(deviceKey)，不存明文
	InstallID  string         `json:"installId"`
	Slug       string         `json:"slug"`
	Name       string         `json:"name"`
	Model      string         `json:"model"`
	ProxyName  string         `json:"proxyName"`
	RemotePort int            `json:"remotePort"`
	SocksUser  string         `json:"socksUser"`
	SocksPass  string         `json:"socksPass"` // 网关连设备上游要用，只能存明文（文件权限 600）
	Enabled    bool           `json:"enabled"`
	CreatedAt  time.Time      `json:"createdAt"`
	LastSeen   time.Time      `json:"lastSeen"`
	Status     DeviceStatus   `json:"status"`
	ReportedUp int64          `json:"reportedUp"` // 上次心跳的累计值，用于算差值
	ReportedDn int64          `json:"reportedDown"`
	TotalUp    int64          `json:"totalUp"` // 网关统计的经本设备的用户流量
	TotalDown  int64          `json:"totalDown"`
	Commands   []Command      `json:"commands"`
	LastResult *CommandResult `json:"lastResult,omitempty"`
	LastIP     string         `json:"lastIp,omitempty"` // 最近一次非空出口 IP，用于识别 IP 变化（换 IP 过程中可能短暂上报空值）
	Node       string         `json:"node,omitempty"`   // 所在节点 ID；空 = 控制中心本机节点
}

type Account struct {
	Name      string    `json:"name"`
	Password  string    `json:"password"` // 管理员要把连接串分发给别人，需能显示，故存明文（文件 600）
	Note      string    `json:"note"`
	Enabled   bool      `json:"enabled"`
	Devices   []string  `json:"devices"` // ["*"] 或设备 ID 列表
	CreatedAt time.Time `json:"createdAt"`
	TotalUp   int64     `json:"totalUp"`
	TotalDown int64     `json:"totalDown"`
}

func (a *Account) allows(deviceID string) bool {
	for _, d := range a.Devices {
		if d == "*" || d == deviceID {
			return true
		}
	}
	return false
}

type State struct {
	JoinCode    string              `json:"joinCode"`
	JoinEnabled bool                `json:"joinEnabled"`
	NextSlug    int                 `json:"nextSlug"`
	Devices     map[string]*Device  `json:"devices"`
	Accounts    map[string]*Account `json:"accounts"`
}

// Store 用一把锁保护全部状态；写盘为原子替换（写临时文件后 rename）。
type Store struct {
	mu    sync.Mutex
	path  string
	s     State
	dirty bool
}

func openStore(path string) (*Store, error) {
	st := &Store{path: path, s: State{Devices: map[string]*Device{}, Accounts: map[string]*Account{}, NextSlug: 1}}
	b, err := os.ReadFile(path)
	if err == nil {
		if err := json.Unmarshal(b, &st.s); err != nil {
			return nil, fmt.Errorf("状态文件损坏：%w", err)
		}
		if st.s.Devices == nil {
			st.s.Devices = map[string]*Device{}
		}
		if st.s.Accounts == nil {
			st.s.Accounts = map[string]*Account{}
		}
	} else if !os.IsNotExist(err) {
		return nil, err
	}
	if st.s.JoinCode == "" {
		st.s.JoinCode = randToken(12)
		st.s.JoinEnabled = true
		st.dirty = true
	}
	return st, st.saveLocked()
}

func (st *Store) saveLocked() error {
	if !st.dirty {
		return nil
	}
	b, err := json.MarshalIndent(st.s, "", "  ")
	if err != nil {
		return err
	}
	if err := os.MkdirAll(filepath.Dir(st.path), 0o700); err != nil {
		return err
	}
	tmp := st.path + ".tmp"
	if err := os.WriteFile(tmp, b, 0o600); err != nil {
		return err
	}
	if err := os.Rename(tmp, st.path); err != nil {
		return err
	}
	st.dirty = false
	return nil
}

// Update 在锁内修改状态并落盘。
func (st *Store) Update(fn func(s *State) error) error {
	st.mu.Lock()
	defer st.mu.Unlock()
	if err := fn(&st.s); err != nil {
		return err
	}
	st.dirty = true
	return st.saveLocked()
}

// View 在锁内只读访问。
func (st *Store) View(fn func(s *State)) {
	st.mu.Lock()
	defer st.mu.Unlock()
	fn(&st.s)
}

// AddTraffic 只改内存，由定时器每分钟落盘一次（流量计数非常频繁）。
func (st *Store) AddTraffic(deviceID, account string, up, down int64) {
	st.mu.Lock()
	defer st.mu.Unlock()
	if d := st.s.Devices[deviceID]; d != nil {
		d.TotalUp += up
		d.TotalDown += down
	}
	if a := st.s.Accounts[account]; a != nil {
		a.TotalUp += up
		a.TotalDown += down
	}
	st.dirty = true
}

func (st *Store) Flush() {
	st.mu.Lock()
	defer st.mu.Unlock()
	_ = st.saveLocked()
}

func randToken(n int) string {
	b := make([]byte, n)
	if _, err := rand.Read(b); err != nil {
		panic(err)
	}
	return base64.RawURLEncoding.EncodeToString(b)
}

// randAlnum 生成小写字母+数字的随机串（用于 ID、用户名，避免 URL/用户名里出现 - _ 等分隔符）。
func randAlnum(n int) string {
	const chars = "abcdefghijkmnpqrstuvwxyz23456789"
	b := make([]byte, n)
	if _, err := rand.Read(b); err != nil {
		panic(err)
	}
	for i := range b {
		b[i] = chars[int(b[i])%len(chars)]
	}
	return string(b)
}

func hashKey(k string) string {
	h := sha256.Sum256([]byte(k))
	return hex.EncodeToString(h[:])
}

func eq(a, b string) bool { return subtle.ConstantTimeCompare([]byte(a), []byte(b)) == 1 }

var (
	reAccount = regexp.MustCompile(`^[a-z0-9_]{2,20}$`)
	reSlug    = regexp.MustCompile(`^[a-z0-9]{1,12}$`)
)

// sortedDevices 按代号排序，便于界面稳定显示。
func sortedDevices(s *State) []*Device {
	out := make([]*Device, 0, len(s.Devices))
	for _, d := range s.Devices {
		out = append(out, d)
	}
	sort.Slice(out, func(i, j int) bool { return out[i].Slug < out[j].Slug })
	return out
}

func sortedAccounts(s *State) []*Account {
	out := make([]*Account, 0, len(s.Accounts))
	for _, a := range s.Accounts {
		out = append(out, a)
	}
	sort.Slice(out, func(i, j int) bool { return out[i].Name < out[j].Name })
	return out
}
