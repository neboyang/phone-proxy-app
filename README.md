# Phone Proxy（5G 手机代理 + frpc 穿透，Android MVP）

这个 App 把手机的蜂窝（4G/5G）出口做成一个 **SOCKS5 代理**，再用内置的 **frpc** 映射到你自己的 VPS（新加坡 frps）上。你的设备连 `VPS:远程端口`、走 SOCKS5，最终出口就是这台手机的蜂窝 IP。

```
你的应用 ──SOCKS5──▶ VPS:21080/21081 (frps) ══WSS:443（Caddy 反代）══▶ 手机 frpc
                                                                      │  （frpc 经本机 SOCKS5 出站 → 隧道本身也走蜂窝）
                                                                      └▶ 127.0.0.1:1080 SOCKS5 ─ Network.bindSocket(蜂窝) ─▶ 目标网站
```

> ✅ **v0.2.0 已真机验证**（华为 nova 7 / EMUI，Android 12，2026-11-28）：新加坡 VPS 上经 `127.0.0.1:21080` 走 SOCKS5，出口为手机电信蜂窝 IP，5 次/80 秒稳定不变；错误密码被拒。
> ⚠️ 仍未实测：Shizuku / root 一键换 IP 的完整流程（代码已就绪，`cmd connectivity airplane-mode` 命令本身已用 adb 在该机验证有效）；UDP ASSOCIATE。

## 主页与下载（2026-11-29）

- 公开主页 https://pp.129-153-116-60.sslip.io/ ：下载 App + 加入二维码，无需登录；控制台在 `/admin/`。
- 发布新安装包：`bash server/hub/publish-apk.sh app/build/outputs/apk/release/app-release.apk <版本>`（versionCode 必须递增）。
- 新加坡的旧下载/配置页（pp.134-185-82-182.sslip.io）已删除，`server/site/` 已退役不再使用。

## 应用内更新（v0.4.4+，2026-11-29）

- App 打开时（最多 6 小时一次）和「设置 → 检查更新」查询 `{服务器}/api/public/version`；未加入服务器时查默认服务器 pp.129-153-116-60.sslip.io。
- 有新版本：首页提示条 +「更新」→ App 内下载（走默认网络）→ 校验 SHA-256 → 拉起系统安装；通知栏显示下载进度，完成后点通知安装、失败点通知重试。
- 发布新版本只需 `publish-apk.sh`，已装的 App 会自动发现。
- 控制台「换 IP 记录」：服务器按心跳里出口 IP 的变化自动记录（App 里换的、控制台下发的都算）；控制台每 10 秒自动刷新。

## v0.4.0：多手机节点（2026-11-29）

- **思路**：每台手机扫同一个「加入二维码」→ 自动注册为服务器上的一个节点（自动分配代号 p01/p02…、隧道端口、内部 SOCKS 账号）。不再区分国内/海外。
- **统一入口**：所有人连 `服务器:21080`（SOCKS5/HTTP 同端口），用户名 `账号-代号`、密码为账号密码，即固定走该手机的 IP；账号与可用手机由管理员在后台分配，支持自用与分给他人。
- **服务器端 pp-hub**（`server/hub/`，Go）：设备注册/心跳/远程指令、frps 插件准入（每台手机只能注册自己的通道）、统一入口网关、网页管理后台。接口约定见 `docs/HUB-API.md`。
- **App 端**：扫码加入服务器、隧道参数自动下发、每 30 秒心跳（出口 IP/电量/流量）、执行后台下发的换 IP / 重启 / 停止、被停用时暂停隧道、被删除时自动退出；接入页显示 `你的账号-代号` 用法（不再展示本机内部账号）；手动配置保留为高级选项。
- 修复：标签页与二级页来回切换时滚动位置丢失。

## v0.3.0 更新（2026-11-28）

- **扫码配置**：服务器配置页（`https://pp.<你的域名>/config/`，basicauth 保护）生成 `pproxy://config?d=<base64url(JSON)>` 二维码；App 用 CameraX + ZXing 扫码（不依赖 Google 服务），也支持从相册识别、粘贴链接、系统相机打开链接直接导入。
- **内置换 IP 助手（不再需要另装 Shizuku）**：原理与 Shizuku 相同——Android 只允许 shell/root 切换飞行模式，所以由 adb 或 root 用 `app_process` 把 App 内的 `helper.HelperMain` 以 shell 身份启动常驻；App 经 `127.0.0.1:38521` 发送白名单命令，每个请求带随机 token，助手还会通过 `/proc/net/tcp` 校验调用方 uid。
  - 激活：电脑执行 `adb shell sh /sdcard/Android/data/com.nebo.phoneproxy/files/start.sh`（**每次开机后一次**）；已 root 的手机开机自动激活；已装 Shizuku 也可用。
  - 实测：华为 EMUI（Android 12）**没有可用的「无线调试」**（打开 adb_wifi_enabled 后 adbd 不开 TLS 端口），所以无 root 时只能用电脑激活。
  - App 升级后助手会用新 APK 自行重启，不必再接电脑。
- **接入页**：远程入口、账号（可复制/显隐）、`socks5://` 二维码（Shadowrocket/v2rayNG/NekoBox 可扫），以及浏览器、Clash、iPhone、安卓、curl、Python 的使用说明。
- **开机自启 / 后台运行**：BOOT_COMPLETED 与 App 升级后自动恢复；JobScheduler 每 15 分钟守护一次；设置页提供电池优化、华为「应用启动管理」、「始终开启移动数据」检查与入口。
  - ⚠️ 华为/荣耀必须在「应用启动管理」把本应用改为手动并打开自启动，否则系统会拦截开机/升级广播（实测日志 `shouldPreventSendBroadcast`）。
- **界面重做**：底部三栏（概览 / 接入 / 设置）；品牌渐变主卡 + 运行光环 + 实时上下行速率；四节点链路图；出口 IP 自动缩放保证 15 位 IPv4 一行完整显示；新图标（含 Android 13 单色图标）；通知栏统一样式（状态标题、出口 IP、各环节、运行计时、「换 IP」「停止」按钮、换 IP 进度条、隧道失败单独提醒）。
- **同一端口同时支持 SOCKS5 与 HTTP 代理**（按首字节区分）：iPhone/Mac 系统「Wi‑Fi → 配置代理」只支持 HTTP 代理，现在可直接用；认证用 Basic，账号同 SOCKS5，无认证返回 407。实测本机与公网（美国服务器→新加坡→手机）均通过。
- **日志落盘**：`/sdcard/Android/data/com.nebo.phoneproxy/files/logs/phoneproxy.log`（512KB 轮转），`adb pull` 即可排查。
- **竖屏锁定**；修复：经链接导入后旋转屏幕会反复弹出导入框（确认即重启服务、断开所有连接）。
- **无线调试激活未做**：Android 11+ 原生系统有「无线调试」，但本项目唯一的测试机（华为 EMUI，Android 12）实测打开后 adbd 不开 TLS 端口，即不可用；且无线调试要求连着 WLAN、重启后同样要重新激活。无法在真机验证的路径暂不发布，等有支持的测试机再加（方案：内置 adb 配对客户端，经配对码 + mDNS 连接本机 adbd，再拉起同一个助手）。
- **排障结论（2026-11-28 晚）**：家庭网络的路由器开着代理（fake-ip，域名解析成 198.18.x.x），家里 Wi‑Fi 下的设备访问新加坡入口要先过路由器代理链，且晚高峰中国↔新加坡线路严重拥塞，因此 iPhone 在家里 Wi‑Fi 上会失败；同一时间从美国服务器经公网入口测试 6/6 成功。处理：路由器对 `*.sslip.io` / `134.185.82.182` 设直连；长期建议换香港或 CN2 线路的服务器。
- **正式签名**：release 用本机 `release.keystore` 签名（`keystore.properties` 与密钥均不进仓库）。从 debug 版升级需卸载重装一次，重装后扫码即可恢复配置。

---

## 1. 功能

- 一个总开关，同时启停两件事：
  1. **SOCKS5**：监听 `127.0.0.1:1080`，支持 CONNECT、UDP ASSOCIATE（基础版），可选用户名/密码认证；
  2. **frpc 子进程**：自动生成 `frpc.toml`，用 `ProcessBuilder` 拉起。
- **蜂窝绑定**：申请并一直持有 `TRANSPORT_CELLULAR` 网络，每条出站连接都 `Network.bindSocket()`，域名在蜂窝网络上解析。手机连着 WiFi 也不影响，代理流量照样走蜂窝。
- **前台服务 + 通知**，可在通知栏一键停止。服务持有 WakeLock；页面上有“忽略电池优化”入口。
- **断线重连**：
  - frpc 跟 frps 断开时，frpc 自己会重连（`loginFailExit = false`）；
  - frpc 进程退出时，App 按 **5s → 15s → 30s → 60s（之后都是 60s）** 退避重启；连续失败 10 次就放弃，状态页会提示；进程稳定运行超过 2 分钟，失败计数清零；
  - 默认网络切换（WiFi ↔ 蜂窝）时立刻重启 frpc；蜂窝网络换了新的 Network 对象（比如换 IP）时，新连接自动绑定到新网络。
- **状态页**：SOCKS5 端口能不能连上（每 10 秒检测一次，挂了会自动重启监听）、frpc 进程是否存活、frpc 是否已登录 frps、最近一次断线时间、重连次数、蜂窝绑定状态、最近日志。
- **飞行模式换 IP 入口**：跳到系统设置，由你手动开关（限制见第 6 节）。
- **关于 / 许可证页**：展示 5G Proxy Pro（MIT）和 frp（Apache-2.0）的版权声明与许可证全文。

### SOCKS5 引擎走的路线

任务书给了两条路：直接复用 5G Proxy Pro 的原生 C epoll 引擎（JNI），或者用纯 Kotlin 实现。**本项目选了纯 Kotlin**，原因有三个：

1. 编译上游 C 引擎需要 NDK + CMake，开发机上没有 NDK，Gradle 也因为沙箱联不了网；
2. 纯 Kotlin 版只依赖 Android 框架 API，离线也能构建，代码量小，好审计；
3. 个人代理的并发规模，用“每连接一个线程”的模型足够（默认上限 512 条连接）。

**5G Proxy Pro 的核心设计都保留了**：一直持有 `requestNetwork(TRANSPORT_CELLULAR)`、每条 socket 都 `Network.bindSocket()`、在蜂窝上做 DNS 解析、“用户名和密码都填才启用认证”。没有实现上游的 UDP-in-TCP 扩展命令（0x04）。以后要换成上游的 C 引擎，只需要替换 `Socks5Server`，出站接口 `Egress` 保持不变。

---

## 2. 编译

需要 JDK 17、Android SDK（platform 34）、Gradle 8.7+。界面从 v0.2.0 起是 Jetpack Compose + Material 3，依赖 AndroidX / Shizuku API，**必须联网用 Gradle 构建**。

```bash
echo "sdk.dir=/path/to/android-sdk" > local.properties   # Windows 用正斜杠：D:/android-sdk
gradle assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk
```

国内网络下官方 Maven 很慢，可以用一个不进仓库的 init 脚本走阿里云镜像：`gradle -I aliyun-init.gradle assembleDebug`（脚本内容：在 `beforeSettings` 里给 pluginManagement 和 dependencyResolutionManagement 加 `maven.aliyun.com/repository/{google,public,gradle-plugin}`）。

> `scripts/manual-build.sh`（离线 aapt2/kotlinc/d8 手动构建）只适用于 v0.1 的纯框架 UI，**v0.2.0 起已不可用**，保留仅供参考。

### frpc 二进制放在哪里

- `scripts/download-frpc.sh [版本]` 从 `github.com/fatedier/frp` 官方 release 下载 `frp_<ver>_android_arm64.tar.gz`，并用官方 `frp_sha256_checksums.txt` 校验。
- 解出来的 frpc 放到 **`app/src/main/jniLibs/arm64-v8a/libfrpc.so`**。
- **为什么不按原计划放 assets？** Android 10+（targetSdk ≥ 29）禁止执行 App 私有目录里的文件（W^X）。就算从 assets 复制出来再 chmod +x，也会报 `Permission denied`。只有随 APK 安装、被系统解压到 `nativeLibraryDir` 的文件才能执行，所以 manifest 里设了 `extractNativeLibs=true`，Gradle 里设了 `useLegacyPackaging = true`。
- assets 路线保留为兜底：`scripts/download-frpc.sh --also-assets` 会额外放一份到 `assets/frpc/frpc`。App 会复制出来 chmod +x，直接执行失败后再试 `/system/bin/linker64`。这条兜底**没验证过**，而且会让 APK 变大。
- 两处都没有 frpc 时，状态页显示“frpc 二进制缺失”，SOCKS5 照常运行，App 不会闪退。
- 官方只提供 arm64 的 Android 包，所以 APK 只面向 **arm64-v8a** 手机。

---

## 3. 配置（App 内“配置”页）

| 字段 | 默认值 | 说明 |
|---|---|---|
| VPS 地址 | 空（提示：`（待填：VPS 域名，如 sg-proxy.example.com）`） | frps 所在 VPS 的域名或 IP |
| frps 端口 | `443` | 和 `server/frps.toml` 里的 `bindPort` 一致 |
| auth.token | 空（`（待填）`） | 和 frps 的 `auth.token` 完全一致。**不填就不会启动 frpc** |
| TLS serverName | 空 | 可选，填证书 SAN 里的域名 |
| TLS 信任 CA（PEM） | 空 | 可选。填了 frpc 才校验 frps 证书，能防中间人，**建议填** |
| 远程端口 | `21081` | frps 上对外开放的 SOCKS5 端口 |
| 代理名称 | `phone-socks5-<远程端口>` | 同一个 frps 上必须唯一 |
| 本地 SOCKS5 端口 | `1080` | 只绑 127.0.0.1 |
| SOCKS5 用户名 / 密码 | 空 = 无认证 | **两项都填才启用**。远程端口在公网上能访问到，**强烈建议设置** |

**远程端口约定**：**国内手机用 21080，海外手机用 21081**。两台手机可以连同一个 frps，各用各的端口；`server/frps.toml` 的 `allowPorts` 只放行这两个端口。

保存后，SOCKS5 认证改动对新连接立即生效；其他改动要**关掉总开关再打开**才生效。

所有配置都存在本机 SharedPreferences 里。仓库和 APK 里不含任何真实地址、token 或密码。

---

## 4. 服务端（新加坡 VPS）

示例配置在 **`server/frps.toml`**：

- `bindPort = 443`，`transport.tls.force = true`（只接受 TLS），`certFile` / `keyFile` 路径要自己改；
- `auth.token = "（待填）"`；
- 不启用 dashboard；
- `allowPorts` 只放行 21080 和 21081。

**frps 跑在 VPS 上，不要跑在手机上。** 本仓库只提供示例，没有替你部署，也没有连接过你的服务器。

自签证书的简要做法（在 VPS 上执行；域名换成你自己的）：

```bash
openssl req -x509 -newkey rsa:2048 -nodes -days 3650 \
  -keyout /etc/frp/server.key -out /etc/frp/server.crt \
  -subj "/CN=sg-proxy.example.com" -addext "subjectAltName=DNS:sg-proxy.example.com"
```

然后把 `server.crt` 的内容粘到 App 的“TLS 信任 CA”，`serverName` 填 `sg-proxy.example.com`。VPS 防火墙放行 443/tcp；21080 和 21081 **最好只对你自己设备的来源 IP 开放**。

---

## 5. 真机跑通步骤

1. 在 VPS 上按第 4 节部署 frps：`./frps -c frps.toml`（frps 从 frp 官方 release 下载 linux_amd64 版）。
2. `adb install app/build/outputs/apk/debug/app-debug.apk`。手机必须是 arm64，并插着能上网的 SIM 卡、开着移动数据。
3. 打开 App，允许通知权限（Android 13+）。点“允许后台运行”，加入电池优化白名单；国产 ROM 还要在系统设置里允许自启动 / 后台运行 / 锁定最近任务。
4. 进“配置”页，填 VPS 地址、token、远程端口（海外手机 21081）、SOCKS5 用户名和密码，保存。
5. 回主页打开总开关。状态页应该依次显示：
   - 蜂窝绑定 ✓
   - SOCKS5 端口可连通 ✓
   - frpc 存活 ✓，并显示“已登录 frps，SOCKS5 代理已注册到远程端口”
6. 在电脑上验证（换成你的 VPS 地址和账号）：
   ```bash
   curl --socks5-hostname 用户名:密码@sg-proxy.example.com:21081 https://ifconfig.me
   ```
   返回的 IP 应该是**手机的蜂窝出口 IP**，不是 VPS 的 IP，也不是手机连的 WiFi 的 IP。
7. 在你自己的应用里，代理类型选 **SOCKS5**，地址填 VPS，端口填 21081 或 21080，再填用户名和密码。

---

## 6. 已知限制与风险

- **未真机验证**：没在任何真机上安装运行过。蜂窝绑定、jniLibs 方式执行 frpc、前台服务保活，都需要你自己确认。
- **GFW / 运营商风险**：国内连 VPS 这一段走 **443 + TLS**（frp 默认首包就是标准 TLS），比默认的 7000 端口隐蔽得多，但**不能保证长期不被识别或限速**。长时间大流量的隧道仍可能被盯上；VPS 的 IP 本身如果不干净，可能一开始就慢或者不通。建议用干净的 IP，必要时换 IP；frps 只开必要的端口。
- **UDP**：UDP ASSOCIATE 只对能直接访问手机的客户端有效。frp 的 `tcp` 类型代理不转发 UDP，所以远程经 VPS 使用时**只有 TCP（CONNECT）可用**。QUIC/HTTP3 会自动退回 TCP。
- **frpc 断线重连**：
  - frpc 和 frps 断开时，frpc 内部会自动重连。v0.72.0 的重试间隔是几秒级，由 frp 决定。
  - frpc 进程退出时，App 按 5s/15s/30s/60s 退避重启，连续失败 10 次后放弃，需要你手动关开总开关。
  - 心跳设成 10s 间隔、30s 超时，掉线大约 30 秒内能发现。
- **飞行模式换 IP（应用内一键）**：切换飞行模式需要 `NETWORK_AIRPLANE_MODE`（signature 级），普通 App 拿不到；只写 `Settings.Global.AIRPLANE_MODE_ON` 不会真正关射频（已在真机验证）。所以 App 借有权限的身份执行 `cmd connectivity airplane-mode enable|disable`：**优先 Shizuku（免 root，shell 身份），其次 root**。两者都没有时，主页引导安装/启动/授权 Shizuku，或退回跳转系统设置。流程：开飞行 → 等蜂窝断开 → 停 2.5 秒 → 关飞行 → 等蜂窝恢复 → 经蜂窝查新 IP；**任何一步失败都会尝试把飞行模式关回去**。Shizuku 在手机重启后需要重新启动一次。
- **连着 WiFi 时（EMUI 实测）**：如果开发者选项里「始终开启移动数据网络」是关的，EMUI 会每隔几十秒悄悄收回 App 对蜂窝网络的使用权（`bindSocket` 报 EPERM，且不回调 onLost）。App 会自动重新申请并重试，但每次重新申请运营商都会分配新 IP，出口 IP 约 40 秒变一次。**请打开该开关或关闭 WLAN**；主页会检测并提示，有 Shizuku/root 时可一键开启。
- **frpc 走哪个网络**：frpc 通过 `transport.proxyURL` 经本机 SOCKS5 连接 frps，所以**隧道本身也走蜂窝**，不受 WiFi/家用路由器影响（实测家庭 WiFi 下直连 frps 会卡在 connecting）。
- **安全**：远程端口在 VPS 公网上能访问到，一定要设置 SOCKS5 用户名和密码，并限制来源 IP。SOCKS5 的用户名和密码是明文传输的（协议本身就这样），有条件的话在你的设备和 VPS 之间再套一层加密。
- **后台被杀**：不同 ROM 的后台策略不一样，就算有前台服务也可能被杀。服务是 START_STICKY；如果你上次是开启状态，系统重建服务时会自动恢复。没有做开机自启。
- 只支持 arm64-v8a，minSdk 26（Android 8.0）。

---

## 7. 目录结构

```
app/src/main/java/com/nebo/phoneproxy/
  ProxyService.kt      前台服务：统一启停、健康检查、默认网络切换
  CellularBinder.kt    蜂窝网络申请/持有，Network.bindSocket，蜂窝 DNS
  Socks5Server.kt      纯 Kotlin SOCKS5（CONNECT / UDP ASSOCIATE / RFC 1929），不依赖 Android API
  FrpcManager.kt       定位 frpc，生成配置，子进程监护，退避重启，日志解析
  FrpcConfig.kt        生成 frpc.toml
  AppConfig.kt         配置持久化（SharedPreferences）
  StatusStore.kt       运行状态与日志
  AirplaneController.kt / ShellService.kt / IpRotator.kt   应用内飞行模式（Shizuku / root）与一键换 IP
  EgressProbe.kt       经蜂窝查询出口公网 IPv4（myip.ipip.net，强制 IPv4）
  MainActivity.kt      单 Activity，主页 / 配置 / 关于 三屏
  ui/                  Compose 界面；ui/theme/ 为由种子色 #1E5AA8 生成的 M3 色彩、字阶、间距 token
app/src/main/jniLibs/arm64-v8a/libfrpc.so   官方 frpc v0.72.0 android_arm64（未修改）
app/src/main/assets/licenses/               上游许可证全文与 NOTICE
app/src/main/assets/frpc/                   frpc 版本、SHA256 和说明
server/frps.toml                            VPS 端示例配置（TLS 直连）
server/frps-wss.toml + server/Caddyfile.snippet   推荐：frps 只监听回环，经 Caddy 的 443 走 WSS
server/site/build.py + deploy.sh            生成并部署下载页 / 配置二维码页（读取本机 local.secrets，输出不进仓库）
scripts/download-frpc.sh                    下载并校验官方 frpc
scripts/manual-build.sh                     离线手动构建
docs/research.md                            调研结论
BUILD-REPORT.md / build.log                 构建报告与完整日志
```

## 8. 许可证与致谢

- 5G Proxy Pro © 2026 tokyoxpa3，MIT License：<https://github.com/tokyoxpa3/5G-Proxy-Pro>。本项目参考了它的蜂窝绑定和 SOCKS5 设计，用 Kotlin 独立重写。
- frp © fatedier 及贡献者，Apache License 2.0：<https://github.com/fatedier/frp>。本项目原样内置官方 frpc 二进制，没有修改。
- 两份许可证全文都在 `app/src/main/assets/licenses/`，App 的“关于/许可证”页也能看到。
