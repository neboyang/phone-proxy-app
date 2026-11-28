# 调研结论（2026-11-28 核实）

以下都是这次在线核实过的（GitHub API、官方 release 资产、v0.72.0 / v1.8.0 tag 下的源码），没有凭记忆写。没查到或没核实的，统一列在文末“未查到 / 未核实清单”。

---

## 1. 5G Proxy Pro（tokyoxpa3/5G-Proxy-Pro）

| 项 | 结论 | 来源 |
|---|---|---|
| 最新稳定版 | **v1.8.0**，2026-11-12 发布，非 prerelease（之前是 v1.7.7 / v1.7.6 / v1.7.4 …） | GitHub API `repos/tokyoxpa3/5G-Proxy-Pro/releases` |
| 许可证 | **MIT**，`Copyright (c) 2026 tokyoxpa3` | [LICENSE@v1.8.0](https://github.com/tokyoxpa3/5G-Proxy-Pro/blob/v1.8.0/LICENSE) |
| 包名 | `com.tokyoxpa3.androidproxy`（本项目不使用，改为 `com.nebo.phoneproxy`） | app/src/main/java 目录结构 |
| minSdk / targetSdk | 26 / 34；NDK 26.3.11579264；abiFilters arm64-v8a、armeabi-v7a | [app/build.gradle@v1.8.0](https://github.com/tokyoxpa3/5G-Proxy-Pro/blob/v1.8.0/app/build.gradle) |

### 1.1 源码结构（v1.8.0）

```
app/CMakeLists.txt                      # 编译 libandroidproxy.so
app/src/main/cpp/
  jni_bridge.c                          # JNI 入口：RegisterNatives 注册方法表（gMethods，约第 270 行），
                                        # 反调 Java 的 createSocketFromNative / resolveHostFromNative / notifySocketClosed
  simple-socks5.c (~140KB)              # epoll SOCKS5 引擎主体（TCP CONNECT / UDP ASSOCIATE / 自定义 0x04 UDP-in-TCP）
  socks5_protocol.[ch]                  # 纯协议解析（可在主机上单测）
  conn_state / conn_forward / udp_conn / udp_dns / ghost_purge .[ch]
app/src/main/java/com/tokyoxpa3/androidproxy/
  NativeEngine.kt                       # System.loadLibrary("androidproxy")；external fun startSocks5Server(port, bindAddrs) /
                                        # stopSocks5Server / setSocks5Auth / isSocks5ServerRunning / getSocks5Stats …
  Socks5ProxyService.kt (~87KB)         # 前台服务：锁 5G、启动 C 引擎、健康检查、createSocketBoundToNetwork()
  network/CellularNetworkManager.kt     # requestNetwork() 申请 / 持有 / 释放蜂窝网络
  network/HotspotManager.kt 等          # 热点 IP、公网 IP、VPN 检测等
  DebugActivity.kt                      # 主界面 + 自检
```

### 1.2 关键实现位置

- **SOCKS5 引擎入口**：`NativeEngine.startSocks5Server(port, bindAddrs)` → JNI `native_start_socks5_server`（jni_bridge.c 约第 190 行）→ simple-socks5.c。
- **蜂窝绑定**：
  - `network/CellularNetworkManager.kt`：用 `NetworkRequest.Builder().addTransportType(TRANSPORT_CELLULAR).addCapability(NET_CAPABILITY_INTERNET)` 调 `ConnectivityManager.requestNetwork()`（`requestCellularNetwork()` 第 50 行起；`startMonitoring()` 第 134 行起持续持有请求）。上游注释（约第 200 行）特别说明：要用 requestNetwork **一直持有**，不能拿到就放掉——否则系统会收回 PDN，造成 onLost→重建循环（作者实测 5 分钟重建 16 次）。
  - `Socks5ProxyService.createSocketBoundToNetwork()`（约第 1398 行）：C 引擎每接受一条连接，就通过 JNI 回调这个函数，创建 socket 并 `network.bindSocket(...)`（TCP 和 UDP 都绑），再把 fd 交回 C 层。所以代理流量一定走蜂窝，不受 WiFi 影响。
  - 启动前探测（约第 1177–1188 行）：先试一次 `network.bindSocket(probe)`，**绑成功才启动**；VPN 共存时只要本 App 被排除在 VPN 外就能用。
  - DNS：在蜂窝网络上解析（`resolveWithCache`），不用系统 getaddrinfo。
- **启动 / 停止与前台服务**：`Socks5ProxyService` 声明 `foregroundServiceType="connectedDevice"`，权限有 `FOREGROUND_SERVICE_CONNECTED_DEVICE`、`CHANGE_NETWORK_STATE`、`POST_NOTIFICATIONS`、`WAKE_LOCK`、`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`、`RECEIVE_BOOT_COMPLETED`；Action 为 `START_PROXY` / `STOP_PROXY`（约第 270 行）；API 29+ 用三参数 `startForeground(..., FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)`（约第 500 行）；**不用 START_STICKY**（约第 449 行注释：避免系统用 null intent 重启）；原生引擎每 10 秒做一次健康检查，失败就重启。
- **默认监听端口与认证**：默认端口 **1080**（`EXTRA_PORT` 缺省 1080）。认证是可选的 RFC 1929 用户名/密码：**两项都填才启用**，任一项为空就是无认证（开放代理）；运行中改认证对新连接立即生效。
- **监听地址**：只绑局域网接口（WiFi / 热点 / USB 共享）加本机回环（给健康检查用），**不在蜂窝接口上监听**（`collectLanBindAddresses()`，约第 580 行）。

### 1.3 本项目怎么复用的

- **没有复用 C/JNI 引擎**。本机没有 Android NDK（`~/Android/Sdk` 下没有 ndk/ 目录），沙箱也拦 Java 出站，Gradle/CMake 链路走不通。所以按任务书的备选方案，用纯 Kotlin 重写了 SOCKS5（CONNECT + UDP ASSOCIATE 基础版 + RFC 1929）。
- **保留了**上游的核心设计，Kotlin 独立实现，没有复制源码：
  - `requestNetwork(TRANSPORT_CELLULAR)` 一直持有；
  - 每条出站 socket 都 `Network.bindSocket()`；
  - DNS 用 `Network.getAllByName()` 在蜂窝上解析；
  - “用户名和密码都填才启用认证”的规则；
  - 默认端口 1080；
  - connectedDevice 前台服务。
- 和上游的区别：本项目只监听 **127.0.0.1**，对外暴露交给 frpc；上游是监听局域网接口。
- 上游 LICENSE 原文放在 `app/src/main/assets/licenses/5G-Proxy-Pro-LICENSE.txt`，App 的“关于/许可证”页会展示。

---

## 2. frp（fatedier/frp）

| 项 | 结论 | 来源 |
|---|---|---|
| 最新稳定版 | **v0.72.0**，2026-11-04 发布 | GitHub API `repos/fatedier/frp/releases/latest` |
| 许可证 | Apache-2.0（release 包里附 LICENSE，与仓库里的一致，已逐字节 cmp 比对） | [LICENSE](https://github.com/fatedier/frp/blob/v0.72.0/LICENSE) |

### 2.1 Android arm64 二进制怎么拿

**官方 release 有 Android 专用包**：`frp_0.72.0_android_arm64.tar.gz`（13,655,047 字节）。

- 下载地址：<https://github.com/fatedier/frp/releases/download/v0.72.0/frp_0.72.0_android_arm64.tar.gz>
- 官方 SHA256（`frp_sha256_checksums.txt`）：`096ef4ab7c89ce8893713eaad644fa1b6462ac97d2ae97b5a47890e0780ba3d4`，本地下载后校验一致。
- 包里有：`frpc`、`frps`、`frpc.toml`、`frps.toml`、`LICENSE`。
- `file frpc`：`ELF 64-bit LSB pie executable, ARM aarch64, dynamically linked, interpreter /system/bin/linker64`。这是真正的 Android 可执行文件，用 bionic 链接器加载，DNS 也走 Android 的解析器。
- 解出来的 frpc 有 17,367,336 字节，SHA256 `91903d357130ea6da101c056d1795c7b6d5a832baa8bee4be63d396859e20d62`。

**linux_arm64 包**（`frp_0.72.0_linux_arm64.tar.gz`，官方 SHA256 `02180b857480302fd934e9ddbd50fe2f73229f99062f88756abc6de9df5e95cf`，已校验）里的 frpc 是 `statically linked` 的 Go 静态二进制。它在 Android 上一般也能跑。风险是：Go 纯静态程序在 Android 上找不到 `/etc/resolv.conf`，域名解析会退回默认值，可能失败或绕过系统 DNS（Private DNS 等）。既然有官方 android 包，**本项目用 android_arm64**，不用 linux_arm64。

### 2.2 Android 上执行二进制的限制

targetSdk ≥ 29（Android 10）开始，SELinux 禁止 `execve` 应用私有数据目录（filesDir/cacheDir）里的文件（W^X），就算已经 chmod +x 也会 `Permission denied`。社区通行做法是把可执行文件改名成 `lib*.so` 放进 `jniLibs/<abi>/`，并保证安装时被解压（`extractNativeLibs=true` / `useLegacyPackaging = true`），然后从 `applicationInfo.nativeLibraryDir` 执行。参考：

- <https://www.androidbugfix.com/2022/01/android-can-execute-process-for-android.html>
- <https://u1f383.github.io/android/2025/06/15/run-native-binary-on-android.html>（说该方法在 Android 16 仍可用）

本项目的 targetSdk 是 34，所以**主路径用 `jniLibs/arm64-v8a/libfrpc.so`**。任务书写的“assets 复制 + chmod +x”保留为兜底：直接 exec 失败后再试 `/system/bin/linker64 <file>`，这一步**没在真机上验证过**。

### 2.3 frpc.toml / frps.toml 格式（v0.52 起 TOML，以 v0.72.0 示例为准）

来源：

- [conf/frpc_full_example.toml@v0.72.0](https://github.com/fatedier/frp/blob/v0.72.0/conf/frpc_full_example.toml)
- [conf/frps_full_example.toml@v0.72.0](https://github.com/fatedier/frp/blob/v0.72.0/conf/frps_full_example.toml)

frpc 端：

```toml
serverAddr = "x.x.x.x"
serverPort = 7000
loginFailExit = true          # 本项目设为 false，让 frpc 自己重试登录
auth.method = "token"
auth.token = "..."
transport.protocol = "tcp"    # tcp / kcp / quic / websocket / wss
transport.tls.enable = true   # v0.50.0 起默认 true
# transport.tls.certFile / keyFile      客户端证书（双向 TLS）
# transport.tls.trustedCaFile = "ca.crt"  配了才校验服务端证书
# transport.tls.serverName = "example.com"
# transport.tls.useSystemCa = false
# transport.tls.disableCustomTLSFirstByte = true  （v0.50.0 起默认 true，首字节就是标准 TLS ClientHello）
# transport.heartbeatInterval = 30 / heartbeatTimeout = 90（文档注释给的默认值是 10 / 90）
[[proxies]]
name = "ssh"
type = "tcp"
localIP = "127.0.0.1"
localPort = 22
remotePort = 6001
```

frps 端：

```toml
bindAddr = "0.0.0.0"
bindPort = 7000
auth.method = "token"
auth.token = "..."
transport.tls.force = false     # 设为 true 表示只接受 TLS 连接
# transport.tls.certFile = "server.crt"
# transport.tls.keyFile = "server.key"
# transport.tls.trustedCaFile = "ca.crt"   # 要求客户端证书时用
webServer.port = 7500           # 不设就不启用 dashboard
allowPorts = [ { start = 2000, end = 3000 }, { single = 3001 } ]
```

### 2.4 443 + TLS 的正确字段（结论）

- **frpc**：`serverPort = 443`，`transport.tls.enable = true`。要校验自签证书就加 `transport.tls.trustedCaFile` 和 `transport.tls.serverName`（证书要带对应的 SAN）。
- **frps**：`bindPort = 443`，`transport.tls.force = true`（只收 TLS），再加 `transport.tls.certFile` / `transport.tls.keyFile`。
  - **注意：frps 没有 `transport.tls.enable` 这个字段**。任务书里写的 `transport.tls.enable = true` 是 frpc 端的字段；服务端对应的是 `tls.force`。`server/frps.toml` 按官方字段写的，注释里也说明了。
- `disableCustomTLSFirstByte` 默认 true，所以 frpc→frps 的首包就是标准 TLS ClientHello，外观上接近普通 HTTPS。
- **本机验证**：用官方 linux_amd64 v0.72.0 的 `frpc verify` / `frps verify` 校验了 App 生成的 frpc.toml 和 `server/frps.toml`，都报 `syntax is ok`。另外在本机回环上跑了一遍 frps(TLS force + 自签证书) ↔ frpc(trustedCaFile + serverName)，结果见 BUILD-REPORT.md：登录成功、隧道转发正确，错误 token、错误 CA、不在 allowPorts 里的端口都按预期被拒。

---

## 3. 未查到 / 未核实清单

- **frp 官方 android_arm64 包的构建方式**（CGO、NDK 版本等）：没去翻 release workflow，只按 `file` 输出确认了它是 linker64 加载的 PIE。
- **assets + `/system/bin/linker64` 兜底在 targetSdk 34 上能不能用**：没有真机，没验证。主路径 jniLibs 是社区广泛使用的做法，但本项目也**没有在真机上验证**。
- **GFW / 运营商对 frp-over-TLS:443 长连接的识别情况**：没有公开的权威资料，只能按经验给建议（README 已写风险）。
- **frpc 在 Android 后台被杀进程的行为**：子进程跟随 App 进程组，各家 ROM 的后台策略不一样，需要真机观察。
- **5G Proxy Pro 原生引擎在 Android 14+ 上的具体兼容细节**：只读了源码结构和关键路径，没有编译运行（本机无 NDK）。
