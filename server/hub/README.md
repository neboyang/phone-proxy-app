# pp-hub —— 多手机节点服务端

一台服务器接入任意多台装了 Phone Proxy App 的手机，所有人从**同一个入口**用不同用户名选择手机出口。
接口约定见 `../../docs/HUB-API.md`（服务器与 App 的唯一约定）。

```
客户端 ─「账号-代号」+账号密码─▶ pp-hub 网关 0.0.0.0:21080（SOCKS5 + HTTP）
                                   └▶ 127.0.0.1:310xx（frps-phone 回环端口）═frp 隧道═▶ 手机 SOCKS5 ─▶ 手机蜂窝出口
```

## 部署位置（Oracle 美国 129.153.116.60）

| 组件 | 说明 |
|---|---|
| `pp-hub.service` | `/opt/pp-hub/pp-hub`，配置 `/etc/pp-hub/config.json`（640），状态 `/var/lib/pp-hub/state.json`（600，原子写） |
| `pp-hub-frpc.service` | 连该机**现有共享 frps(7000)**，注册 `pp.129-153-116-60.sslip.io` 的 http/https 路由（与 sa-portal 同法） |
| `pp-hub-caddy.service` | 本机 18082/18445，proxy_protocol + Let's Encrypt，反代到 127.0.0.1:8095；公网访问 `/frps-plugin` 一律 404 |
| `frps-phone.service` | 手机隧道（7100，TLS）。**切换后**才开启插件模式与回环绑定（见 cutover.sh） |

- 管理后台：<https://pp.129-153-116-60.sslip.io/>，管理员密码见本机 `local.secrets` 的 `HUB_ADMIN_PASS`（服务器只存 bcrypt）。
- 不改动该机已有的 frps(/opt/frp)、sa-portal-*、openai-clash-web-frpc、sing-box、tor。

## 脚本

| 脚本 | 作用 |
|---|---|
| `deploy.sh` | 交叉编译 → 上传（sha256 校验）→ 安装/更新三个服务 → 验证（后台 200、未登录 401、插件路径 404、sa.fesola.com 200）。可重复执行；保留 config.json 里的网关监听等字段 |
| `selftest.sh` | 起独立测试 frps（127.0.0.1:7200）+ 模拟设备（`cmd/simdev`），跑 25 项检查（含负向），结束清空测试数据。不影响生产 |
| `cutover.sh` | **正式切换**：frps-phone 改插件模式 + 回环 + 31000–31999，网关接管 0.0.0.0:21080。`--rollback` 恢复最近备份 |

## 安全要点

- 设备：每台独立 deviceKey（服务器存 sha256）；frps 插件校验 Login 的 `metadatas.device_id/device_key`，NewProxy 只允许该设备分配的代理名与端口。
- 隧道端口只在回环监听，外部只能经网关进入；网关校验账号、权限、设备在线。
- 后台：HttpOnly + Secure + SameSite=Strict 会话，写操作校验 `X-CSRF-Token`，同一 IP 10 分钟内失败 5 次锁定。
- 账号密码以明文存于状态文件（600）——管理员需要在后台查看并分发连接串；设备上游 SOCKS 密码同理。

## 在线判断

设备启用 + 最近 90 秒有心跳 + frps 在其回环端口上监听（读 `/proc/net/tcp`，pp-hub 重启也不丢状态）。

## 多节点（2026-11-30，约定见 docs/HUB-API.md 第 10 节）

- **控制中心**＝美国 pp-hub（账号、设备、控制台、心跳、命令都在这里）；`/etc/pp-hub/config.json` 的 `nodes` 列出全部节点（us 本机 + sg 远端，sg 带 `frpsToken`、`edgeToken`）。
- **新加坡节点 sg**（134.185.82.182）：同一个 pp-hub 二进制以 edge 模式运行（`/etc/pp-hub/config.json` 里 `"mode":"edge"`），本机 frps-phone（7100，tcpMux=false、maxPoolCount=20，插件 → 127.0.0.1:8095），网关 0.0.0.0:21080。每 10 秒从控制中心同步本节点设备与全部账号（缓存 `/var/lib/pp-hub/edge-cache.json`，控制中心不可达时照常服务），每 15 秒上报隧道状态与流量增量。插件因凭据不符拒绝登录时立即补一次同步（手机刚重新加入、密钥已换时 3 秒内恢复）。
- **切换手机节点**：控制台「编辑」选节点。手机（App ≥ 0.6.0）下次心跳拿到新节点的 frps 参数后自动重连；旧版 App 不跟随，会被原节点拒绝登录——先升级再切。使用者要改连新节点入口，账号连接串会自动显示新地址；连错入口会收到「该手机在××节点，请连接 host:port」。
- **部署**：控制中心仍用 `bash deploy.sh`；新加坡节点用 `bash deploy-edge.sh`（密钥 SG_FRPS_TOKEN / SG_EDGE_TOKEN 来自 local.secrets；frps 配置未变时不重启隧道服务）。
- **注意**：新加坡 SSH 常被公网扫描挤占，`pkill -f <路径>` 不要和该路径写在同一条远程命令里（会杀掉执行命令的 shell 本身），用 `pkill -f '[/]tmp/xxx'` 或放进经标准输入送达的脚本。
