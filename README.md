# Phone Proxy（5G 手机代理 + frpc 穿透，Android MVP）

这个 App 把手机的蜂窝（4G/5G）出口做成一个 **SOCKS5 代理**，再用内置的 **frpc** 映射到你自己的 VPS（新加坡 frps）上。你的设备连 `VPS:远程端口`、走 SOCKS5，最终出口就是这台手机的蜂窝 IP。

```
你的应用 ──SOCKS5──▶ VPS:21081 (frps) ══frp over TLS:443══▶ 手机 frpc ──▶ 127.0.0.1:1080 SOCKS5
                                                                          └─ Network.bindSocket(蜂窝) ──▶ 目标网站
```

> ⚠️ **未真机验证。** 本仓库只在开发机上完成了编译，以及 SOCKS5 引擎 / frp 配置的桌面端测试（详见 BUILD-REPORT.md）。装到真机上能否跑通，需要你自己验证。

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

### 方式 A：Gradle（推荐，在能联网的机器上）

需要 JDK 17、Android SDK（platform 34）。

```bash
scripts/download-frpc.sh          # 下载官方 frpc 并校验 SHA256（仓库里已经放好 v0.72.0，可以跳过）
./gradlew assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk
```

### 方式 B：离线手动构建（开发机上实际用的就是这个）

```bash
scripts/manual-build.sh
# 依次执行：aapt2 → javac(R) → kotlinc 1.9.24 → d8 → 打入 dex 和 libfrpc.so → zipalign → apksigner
# 产物：app/build/outputs/apk/debug/app-debug.apk（同时在 manual-build/app-debug.apk）
```

可以用环境变量 `JAVA_HOME`、`ANDROID_SDK`、`KOTLIN_HOME` 覆盖工具路径。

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
- **飞行模式换 IP**：普通 App **不能**直接切换飞行模式。写 `Settings.Global.AIRPLANE_MODE_ON` 需要系统级权限 `WRITE_SECURE_SETTINGS`，还得发受保护的广播；本项目也不使用任何需要系统签名的隐藏 API。所以这个按钮只会**跳到系统的飞行模式设置页**，要你手动打开、等几秒、再关闭。恢复联网后，App 会自动拿到新的蜂窝网络并重新绑定。换不换得到新 IP，取决于运营商。
- **frpc 走哪个网络**：frpc 到 frps 的控制连接走系统默认网络（连着 WiFi 时就是 WiFi），只有 SOCKS5 的出站流量强制走蜂窝。这样设计是有意的：出口 IP 由 SOCKS5 决定，隧道走哪条线都不影响出口。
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
  MainActivity.kt / SettingsActivity.kt / AboutActivity.kt / Ui.kt
app/src/main/jniLibs/arm64-v8a/libfrpc.so   官方 frpc v0.72.0 android_arm64（未修改）
app/src/main/assets/licenses/               上游许可证全文与 NOTICE
app/src/main/assets/frpc/                   frpc 版本、SHA256 和说明
server/frps.toml                            VPS 端示例配置
scripts/download-frpc.sh                    下载并校验官方 frpc
scripts/manual-build.sh                     离线手动构建
docs/research.md                            调研结论
BUILD-REPORT.md / build.log                 构建报告与完整日志
```

## 8. 许可证与致谢

- 5G Proxy Pro © 2026 tokyoxpa3，MIT License：<https://github.com/tokyoxpa3/5G-Proxy-Pro>。本项目参考了它的蜂窝绑定和 SOCKS5 设计，用 Kotlin 独立重写。
- frp © fatedier 及贡献者，Apache License 2.0：<https://github.com/fatedier/frp>。本项目原样内置官方 frpc 二进制，没有修改。
- 两份许可证全文都在 `app/src/main/assets/licenses/`，App 的“关于/许可证”页也能看到。
