# Phone Proxy Hub —— 多手机节点：接口约定（服务器 ⇄ App）

> 本文是服务器端（pp-hub，Go）与 App 端（Kotlin）并行开发的**唯一约定**。改动任何字段必须先改本文。

## 1. 总体

```
客户端 ──「账号-手机代号」+账号密码──▶ pp-hub 网关 0.0.0.0:21080（SOCKS5 + HTTP 同端口）
                                          │ 查账号 → 查权限 → 查设备在线
                                          ▼
                              127.0.0.1:<设备隧道端口>（frps-phone 只绑回环，不对公网开放）
                                          │ frp 隧道（frpc 在手机上，TLS 直连 US:7100）
                                          ▼
                                手机本机 SOCKS5 127.0.0.1:1080 ──▶ 手机蜂窝出口
```

- 服务器：Oracle 美国 129.153.116.60。frps-phone（已存在，`/etc/frp-phone/frps.toml`，端口 7100）。
- pp-hub：单个 Go 程序，systemd 服务 `pp-hub`，状态存 `/var/lib/pp-hub/state.json`（原子写）。
- 管理后台：`https://pp.129-153-116-60.sslip.io/`（经该机现有的共享 frps vhost + 独立 caddy 暴露，仿 sa-portal 的做法）。

## 2. 名字规则

- 账号名：`[a-z0-9_]{2,20}`，**不含 `-`**。
- 手机代号（slug）：`[a-z0-9]{1,12}`，全局唯一；默认按加入顺序 `p01`、`p02`…，管理员可改。
- 网关用户名：`<账号>-<代号>`，按**最后一个 `-`** 拆分。密码 = 账号密码。

## 3. 加入二维码

```
pproxy://join?d=<base64url 无填充(UTF-8 JSON)>
JSON: {"v":2,"hub":"https://pp.129-153-116-60.sslip.io","code":"<加入码>"}
```
加入码由管理员在后台生成，可重复使用（同一个码给多台手机扫），可设置停用/重新生成。

## 4. 设备接口（App 调用，HTTPS，JSON，UTF-8）

### 4.1 加入
`POST {hub}/api/device/enroll`
```json
请求 {"code":"加入码","installId":"App 安装时生成的随机 UUID","name":"默认机型名","model":"HUAWEI JEF-AN20","appVersion":"0.4.0"}
200  {"deviceId":"d_8f3a…","deviceKey":"随机 32 字节 base64url","slug":"p01","name":"…",
      "frps":{"server":"129.153.116.60","port":7100,"proto":"tcp","token":"frps 全局 token"},
      "proxyName":"dev-d_8f3a…","remotePort":31001,
      "socksUser":"设备本机 SOCKS 用户名","socksPass":"设备本机 SOCKS 密码"}
403  {"error":"加入码无效或已停用"}
```
- 同一 `installId` 重复加入：返回同一台设备（deviceId、slug、remotePort 不变），**重新生成 deviceKey 与 socks 密码**。
- remotePort 从 31000–31999 分配，不复用已删除设备的端口直到其释放。

### 4.2 心跳（每 30 秒；首次在服务启动后立即发）
`POST {hub}/api/device/heartbeat`，请求头 `X-Device-Id`、`X-Device-Key`
```json
请求 {"running":true,"tunnelUp":true,"egressIp":"114.102.229.226","egressPlace":"安徽 · 电信",
      "battery":87,"charging":true,"conns":3,"up":123456,"down":7890123,
      "appVersion":"0.4.0","rotateCapable":true}
200  {"name":"…","slug":"p01","enabled":true,
      "commands":[{"id":"c_1","type":"rotate"}]}       // type: rotate | restart | stop
401  {"error":"设备已被移除"}                            // App 清除加入信息、停止服务、提示用户
```
- `up/down` 为手机端统计的累计字节（服务重启归零，服务器按差值累加）。
- `enabled=false`：App 停止隧道并在界面提示"已被管理员停用"，继续心跳等待恢复。
- 命令下发一次即从队列移除。

### 4.3 命令结果
`POST {hub}/api/device/command-result`，同样带两个请求头
```json
{"id":"c_1","ok":true,"message":"已更换：1.2.3.4 → 5.6.7.8"}
```

## 5. frpc 配置（App 在"已加入"模式下生成）

```toml
serverAddr = "<frps.server>"
serverPort = <frps.port>
auth.method = "token"
auth.token = "<frps.token>"
metadatas.device_id = "<deviceId>"
metadatas.device_key = "<deviceKey>"
transport.protocol = "tcp"          # proto=tcp → frp 自带 TLS 直连
transport.tls.enable = true
transport.proxyURL = "socks5://<socksUser>:<socksPass>@127.0.0.1:1080"   # 隧道走蜂窝（沿用 v0.3）
transport.poolCount = 5
[[proxies]]
name = "<proxyName>"
type = "tcp"
localIP = "127.0.0.1"
localPort = 1080
remotePort = <remotePort>
```

## 6. frps-phone 与 pp-hub 的配合（服务器内部）

- frps-phone：`proxyBindAddr = "127.0.0.1"`，`allowPorts = [{start=31000,end=31999}]`，
  `httpPlugins` 指向 `http://127.0.0.1:8095/frps-plugin`，ops = `Login`、`NewProxy`、`CloseProxy`（若版本支持，否则只用前两个 + 心跳判断在线）。
- Login：校验 `metas.device_id/device_key` 有效且设备未停用，否则拒绝。
- NewProxy：proxy_name 必须等于该设备的 `proxyName`，remote_port 必须等于分配的端口，否则拒绝。
- 网关判断“在线”：隧道已注册（NewProxy 成功且未 Close）**且**最近 90 秒内有心跳。

## 7. 网关行为

- 同一端口：首字节 `0x05` → SOCKS5（只接受用户名/密码认证）；否则按 HTTP 代理（CONNECT + 绝对 URI，`Proxy-Authorization: Basic`，无/错凭据 407）。
- 校验：账号存在且启用 → 账号有该设备权限（`devices` 含该 deviceId 或 `"*"`）→ 设备启用且在线。
- 失败：SOCKS5 认证失败回 `01 01`；设备离线/无权限：SOCKS5 回 REP `0x02`（规则禁止）或 `0x03`（网络不可达）；HTTP 回 403/503 并带中文原因。
- 上游：连 `127.0.0.1:<remotePort>`，以设备 socks 账号做 SOCKS5 握手，CONNECT 原样传域名（远程解析）。
- 统计：每个账号、每台设备的上/下行字节与当前连接数（内存 + 每分钟落盘）。

## 8. 公开主页（无需登录）

- `GET /`：主页 = 下载 App + 加入二维码 + 使用说明；`/admin/` 为控制台（需登录）。
- `GET /api/public/home`：`{apk:{version,size,sha256,updatedAt,url}|null, join:{link,qr}|null, gateway:{host,port}}`；加入码停用时 join 为 null。
- `GET /download/phone-proxy.apk`：安装包（单独放开写超时）。发布：`bash server/hub/publish-apk.sh <apk> <版本>`，文件在 `/var/lib/pp-hub/download/`。
- 加入码公开后，`/api/device/enroll` 按来源 IP 限速 10 次/小时（超限 429）。

## 9. 管理后台（仅管理员，路径 /admin/）

- 登录：管理员密码（见本机 `local.secrets` 的 `HUB_ADMIN_PASS`），Cookie 会话，HTTPS。
- 设备：列表（代号、名称、在线、出口 IP/地区、电量、最后心跳、流量、当前连接）；操作：换 IP、重启、改名/改代号、停用/启用、删除。
- 账号：新建/编辑/停用/删除、重置密码、分配可用设备（全部或勾选）、备注；显示该账号可用的每台手机的连接信息（`socks5://账号-代号:密码@129.153.116.60:21080`、HTTP 代理写法、二维码），一键复制，方便分发给别人。
- 加入：显示加入二维码与链接，可停用/重新生成加入码。
- 视觉与 App 统一（品牌色 #1E5AA8 的 M3 方案、深浅色、手机宽度可用），不依赖外部 CDN。

## 10. 多节点（控制中心 + 地区节点，2026-11-30）

### 10.1 角色
- **控制中心**：美国 pp-hub（现有）。账号、设备、控制台、主页、心跳、命令全部仍在这里；它自己同时是节点 `us`。
- **地区节点（edge）**：同一个 pp-hub 二进制以 `-mode edge` 运行 + 本机一个 frps-phone。只做两件事：手机隧道准入（frps 插件）和统一入口网关。第一个：新加坡 `sg`（134.185.82.182，TCP 7100 隧道 / TCP 21080 网关，甲骨文与 iptables 已放行）。

### 10.2 控制中心配置新增
```json
"nodes": [
  {"id":"us","name":"美国","frpsServer":"129.153.116.60","frpsPort":7100,"gatewayHost":"129.153.116.60","gatewayPort":21080,"local":true},
  {"id":"sg","name":"新加坡","frpsServer":"134.185.82.182","frpsPort":7100,"frpsToken":"<SG frps token>","gatewayHost":"134.185.82.182","gatewayPort":21080,"edgeToken":"<随机 32 字节>"}
]
```
`local` 节点的 frps token 沿用 `frpsToken`。设备新增字段 `node`（空 = `us`）。远程端口池全局唯一（不分节点）。

### 10.3 设备接口变化（App ≥ 0.6.0 使用；旧 App 忽略新字段）
- enroll 与 heartbeat 响应都带：
  `"frps":{"server","port","proto","token","tcpMux","poolCount"}`（按设备所在节点）、
  `"gateway":{"host","port"}`、`"node":{"id","name"}`。
- App 发现 frps 的 server/port/token/proto 与本地不同 → 保存并只重连隧道（与 tcpMux 变更同一机制）。
- 心跳、命令、换 IP 结果仍只发控制中心。

### 10.4 控制中心 ⇄ 节点接口（HTTPS，经控制中心公网域名；请求头 `X-Edge-Id`、`X-Edge-Token`，常量时间比较，错误 401）
- `GET /api/edge/sync`（节点每 10 秒）→
  `{"node":{...本节点配置},"tcpMux":false,"poolCount":16,
    "devices":[{"id","keyHash","slug","proxyName","remotePort","socksUser","socksPass","enabled","lastSeen"}],   // 仅 node==本节点
    "accounts":[{"name","password","enabled","devices"}]}`
  节点在内存保留最近一次成功快照并写本地缓存文件（600），控制中心短暂不可达时照常服务。
- `POST /api/edge/report`（节点每 15 秒）→
  `{"tunnels":{"<deviceId>":true},"devices":{"<deviceId>":{"up":0,"down":0}},"accounts":{"<name>":{"up":0,"down":0}}}`（流量为本周期增量）。

### 10.5 在线判断
- 本地节点：沿用（启用 + 90 秒内有心跳 + 本机隧道端口在监听）。
- 远端节点：启用 + 90 秒内有心跳 + 该节点 45 秒内上报过且 `tunnels[id]=true`。

### 10.6 网关行为
- 每个节点的网关只服务本节点的设备；`账号-代号` 指向其他节点的手机时：SOCKS5 回 REP 0x02，HTTP 回 503，正文「该手机在<节点名>节点，请连接 <host>:<port>」。
- 控制台账号详情里每台手机的连接串使用它所在节点的 gateway 地址。

### 10.7 控制台
- 手机卡片显示所在节点；「编辑」里可选节点（下拉）。改节点后，手机下次心跳（≤30 秒）自动切换隧道。
