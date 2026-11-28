# BUILD-REPORT — Phone Proxy MVP

- 日期：2026-11-28
- applicationId：`com.nebo.phoneproxy`
- 版本：0.1.0（versionCode 1）
- minSdk 26 / targetSdk 34 / compileSdk 34

## 结论（先看这里）

| 项 | 结果 |
|---|---|
| Debug APK | ✅ **构建成功**：`app/build/outputs/apk/debug/app-debug.apk`（6.7 MB，arm64-v8a，v2+v3 签名校验通过） |
| 构建方式 | ⚠️ **手动构建**（`scripts/manual-build.sh`）。**Gradle 在本机没编过**：fork daemon 时就卡住，150 秒超时退出（exit=124），原因是沙箱拦截 Java 进程的 TCP。详见下文。 |
| frpc 二进制 | ✅ **已内置**官方 frp **v0.72.0 android_arm64**（SHA256 已和官方 checksum 核对），位置是 `app/src/main/jniLibs/arm64-v8a/libfrpc.so` |
| 真机验证 | ❌ **未真机验证**。没在任何手机上安装运行过。 |
| 桌面端测试 | ✅ SOCKS5 引擎的 TCP 部分（JVM 上跑）、生成的 frpc.toml、server/frps.toml（官方 `verify`）、本地 frps↔frpc TLS 隧道全链路，都通过了。⚠️ UDP ASSOCIATE 没测（沙箱禁止 UDP）。 |

---

## 1. 功能清单

| # | 任务书要求 | 状态 | 实现位置 / 说明 |
|---|---|---|---|
| 1 | Kotlin App，minSdk 26，targetSdk 34，自定义 applicationId（不用上游包名） | ✅ | `app/build.gradle`、`AndroidManifest.xml`；包名 `com.nebo.phoneproxy` |
| 2 | 一个 App 两个模块：代理引擎 + frpc 穿透，代码库不混在一起 | ✅ | 引擎：`Socks5Server.kt` + `CellularBinder.kt`；穿透：官方 frpc 二进制 + `FrpcManager.kt` / `FrpcConfig.kt`。frp 源码不进仓库。 |
| 3 | 统一 UI + 前台服务，一个开关同时启停 SOCKS5 和 frpc | ✅ | `MainActivity` 总开关 → `ProxyService`（foregroundServiceType=connectedDevice，带通知和“停止”按钮） |
| 3a | SOCKS5 监听 127.0.0.1:1080，CONNECT + UDP ASSOCIATE，**保留 Network.bindSocket() 蜂窝绑定** | ✅ | 纯 Kotlin 实现，选这条路的理由见 README §1。`CellularBinder`：一直持有 `requestNetwork(TRANSPORT_CELLULAR)`，`newTcpSocket()` / `newUdpSocket()` 里调 `network.bindSocket()`，DNS 用 `network.getAllByName()`。⚠️ UDP ASSOCIATE 只编译通过，没有运行测试。 |
| 3b | frpc 从 assets 复制到私有目录 + chmod +x，ProcessBuilder `-c <frpc.toml>` 拉起 | ✅（有调整） | 主路径改成 **jniLibs/libfrpc.so → nativeLibraryDir**，因为 targetSdk ≥ 29 禁止 exec 私有目录里的文件（W^X），见 docs/research.md §2.2。assets 复制 + chmod +x（再加 linker64 兜底）的代码保留了，作为后备路径，但**没验证**。ProcessBuilder 的参数就是 `-c <filesDir>/frpc/frpc.toml`。 |
| 4 | 配置页持久化：VPS 地址（占位）、frps 端口 443、auth.token（待填）、SOCKS5 用户名密码（空 = 无认证）、远程端口 21081 | ✅ | `SettingsActivity` + `AppConfig`（SharedPreferences）。另外加了可选的 TLS CA / serverName、代理名称、本地端口。21080/21081 的约定写在 README §3。 |
| 5 | 状态页：SOCKS5 存活（端口能连上）、frpc 进程存活、最近断线时间、重连次数 | ✅ | `MainActivity.render()`。每 10 秒探测一次 127.0.0.1 端口；`Process.isAlive` 看进程；解析 frpc 日志判断登录/注册/断线 |
| 6 | 保活与断线重连：前台服务 + 通知；frpc 退出按 5s/15s/30s/60s 退避重启，到上限后提示；网络切换时重建绑定 | ✅ | `FrpcManager.superviseLoop()`：退避 5/15/30/60s，连续失败 10 次就放弃并显示 GAVE_UP，稳定运行 2 分钟后清零。蜂窝 `onAvailable` 换 Network 时新连接改绑新网络；默认网络切换时立即重启 frpc。另有 WakeLock、START_STICKY 恢复、电池优化白名单入口。 |
| 7 | 飞行模式一键换 IP 入口（公开方式，不用隐藏 API，做不到要说实话） | ✅（有限制） | 按钮跳转 `Settings.ACTION_AIRPLANE_MODE_SETTINGS`，状态页显示 `AIRPLANE_MODE_ON` 的当前值。**不能自动切换**（需要 WRITE_SECURE_SETTINGS），README §6 写明了。 |
| 8 | 关于/许可证页，展示 MIT + Apache-2.0 全文，LICENSE 放 `assets/licenses/` | ✅ | `AboutActivity`；`assets/licenses/5G-Proxy-Pro-LICENSE.txt`（上游 v1.8.0 原文）、`frp-LICENSE.txt`（和 release 包里的逐字节一致）、`NOTICE.txt` |
| 9 | `server/frps.toml`：443 + TLS、自签证书路径占位、token 待填、dashboard 关闭、注释“在 VPS 上跑” | ✅ | 用 `transport.tls.force = true`（frps 端**没有** `tls.enable` 这个字段，说明见 research §2.4）。另外加了 `allowPorts`，只放行 21080 和 21081 |
| 10 | `scripts/download-frpc.sh`（官方 release + SHA256 校验） | ✅ | 已实际运行，校验通过并放好了二进制 |
| 11 | 二进制缺失时不闪退，状态页提示 | ✅ | `FrpcManager.start()` 返回 BINARY_MISSING 状态，SOCKS5 照常运行（逻辑写好了，但没在设备上实测） |
| 12 | README.md / docs/research.md / BUILD-REPORT.md / build.log | ✅ | 都在项目根目录（research 在 docs/ 下） |
| 13 | 不写真实 token / 密码 / Key / 个人信息 | ✅ | 全项目 grep 过：敏感字段只有占位 `（待填）`。build.log 里的 `pass:android` 是 Android debug keystore 的公开约定口令，不是机密。 |

---

## 2. 编译结果原文

完整日志见 `build.log`（135 行），以下是摘录。

### 2.1 Gradle（失败）

```
===== [1] Gradle 尝试：gradle 8.7 (本机 ~/tools/gradle-8.7) assembleDebug --no-daemon --offline，超时 150s =====
Welcome to Gradle 8.7!
...
To honour the JVM settings for this build a single-use Daemon process will be forked. ...
exit=124
```

失败原因：

- 本机沙箱会拦截 Java 进程的 TCP。实测 Java `connect()` 到 127.0.0.1 任意端口（连端口 1）都显示“成功”但收不到数据，Gradle 客户端因此连不上 fork 出来的 daemon，一直挂着；
- `~/.gradle/gradle.properties` 配的代理 127.0.0.1:18080 当前没有进程在监听；
- `~/.gradle/caches` 里也没有 AGP 插件，就算不卡在 daemon，`--offline` 也解析不到 `com.android.application`。

先用 `gradle wrapper` 在空项目里生成 wrapper，同样卡住，所以 `gradlew`、`gradle-wrapper.jar` 是从 gradle/gradle 仓库 v8.7.0 tag 直接下载的官方文件。

### 2.2 手动构建（成功）

工具链：`openjdk 17.0.21`、`kotlinc-jvm 1.9.24`、build-tools 35.0.0、platform android-34。

```
== [1/7] aapt2 compile
== [2/7] aapt2 link（AGP 会从 namespace 注入 package，这里手动注入）
== [3/7] javac R.java
== [4/7] kotlinc
== [5/7] d8
== [6/7] 打包 dex + jniLibs
   已打入 lib/arm64-v8a/libfrpc.so
== [7/7] zipalign + apksigner
BUILD OK: app/build/outputs/apk/debug/app-debug.apk (6.7M)
manual-build exit=0
```

kotlinc 和 d8 没有任何 warning 或 error。

产物检查（aapt2 / apksigner）：

```
package: name='com.nebo.phoneproxy' versionCode='1' versionName='0.1.0' ... compileSdkVersion='34'
native-code: 'arm64-v8a'
extractNativeLibs=true
foregroundServiceType=0x00000010 (connectedDevice)
  2343040  classes.dex
 17367336  lib/arm64-v8a/libfrpc.so
Verifies
Verified using v2 scheme (APK Signature Scheme v2): true
Verified using v3 scheme (APK Signature Scheme v3): true
```

APK 的 SHA256 每次构建都不同（zip 里的时间戳会变），以 build.log 里那次为准。

---

## 3. 额外做的验证（桌面端，非真机）

测试脚本都在 /tmp 下，不属于交付物。

### 3.1 SOCKS5 引擎（`Socks5Server.kt` 原样编译到桌面 JVM，出站换成普通 socket）

本机沙箱有两个限制：

- Java 只能连 `::1`（连 127.0.0.1 和本机网卡地址都会被拦截），所以测试目标服务器放在 `[::1]`；
- 整机禁止 UDP。

| 用例 | 结果 |
|---|---|
| CONNECT，IPv6 字面量（ATYP=4） | ✅ `hello-from-target` |
| CONNECT，域名由服务端解析（ATYP=3） | ✅ |
| 认证：正确的用户名密码 | ✅ |
| 认证：错误密码 | ✅ 被拒：`User was rejected by the SOCKS5 server (1 1)` |
| 要求认证但客户端不提供 | ✅ 被拒：`No authentication method was acceptable` |
| 目标端口拒绝连接 | ✅ 返回 REP=5：`Can't complete SOCKS5 connection to ::1. (5)` |
| 20 路并发各下载 1MB | ✅ 20/20 的 SHA256 和源文件一致 |
| 上传 1MB 后半关闭，再回读 | ✅ 数据完整，半关闭语义正确 |
| 解析不存在的域名 | ⚠️ 20 秒超时（沙箱里 Java 的 DNS 被拦了）。设备上走 `Network.getAllByName`，会抛 UnknownHostException 并返回 REP=4，**这一点没实测** |
| UDP ASSOCIATE | ❌ 没测：沙箱里连 Python 发 loopback UDP 都报 `EPERM` |

### 3.2 frp 配置与隧道（官方 frp v0.72.0 linux_amd64，SHA256 已校验）

- App 的 `FrpcConfig.render()` 生成的 frpc.toml（带 CA 和不带 CA 两种）：`frpc verify` → `syntax is ok`。
- 交付的 `server/frps.toml` 原样跑：`frps verify` → `syntax is ok`。
- 本地全链路：frps 用 `server/frps.toml`，只改了端口 17443、测试证书、测试 token；frpc 用 App 生成的配置，`trustedCaFile` + `serverName` 校验自签证书。
  - 链路：curl → frps:21081 → frpc → SOCKS5 → 目标。
  - frpc 日志：`login to server success` → `start proxy success`；curl 拿到 `hello-from-target`；5 路并发 1MB 下载，SHA256 都一致。
  - 错误 token → `token in login doesn't match`；错误 CA → `x509: certificate signed by unknown authority`；端口不在 allowPorts 里 → `start error: port not allowed`。三种情况都按预期被拒。
  - 杀掉 frps 再重启：frpc 自动重新登录。根据实际看到的日志修正了 App 的断线识别：v0.72.0 断线后**不会**打印 “reconnect”，而是重新出现 `try to connect to server...`。

---

## 4. 未完成 / 待用户决定或验证的事项

**需要你自己填的（App 配置页里都是占位）：**

1. **VPS 域名**：App 里默认是空的，提示文字是 `（待填：VPS 域名，如 sg-proxy.example.com）`。
2. **auth.token**：frps.toml 和 App 里要填同一个值。现在都是 `（待填）`。
3. **SOCKS5 用户名和密码**：默认空，也就是无认证。远程端口在公网上能访问到，**强烈建议设置**。
4. **frps 证书**：在 VPS 上生成自签证书，把 `server/frps.toml` 里的证书路径占位换掉；把 CA 的 PEM 粘到 App 里，才会校验服务端身份。
5. **frps 部署**：本任务没有连接或部署你的 VPS。

**需要真机验证的：**

6. 在 arm64 真机上从 `nativeLibraryDir` 执行 `libfrpc.so`。
7. 有 WiFi 时，蜂窝绑定是否真的走蜂窝出口（验证方法：`curl ifconfig.me` 返回的应是蜂窝 IP）。
8. 前台服务在你的 ROM 上能保活多久、START_STICKY 能否恢复。
9. 网络切换和飞行模式开关之后，蜂窝能否自动重建绑定、frpc 能否自动重连。
10. UDP ASSOCIATE。注意：经 frp tcp 隧道远程访问时 UDP 本来就不可用。

**其他：**

11. **Gradle 构建要在能联网的机器上再确认**。Gradle 配置是按标准 AGP 8.5.2 + Kotlin 1.9.24 写的，本机没跑通，不保证一次就能编过。万一编不过，大概率是插件版本或仓库可达性的问题；源码本身已经用手动链路编译通过了。
12. **没做的功能**：
    - 开机自启；
    - 上游的 UDP-in-TCP（0x04）扩展；
    - 原生 C epoll 引擎（以后想换，可以替换 `Socks5Server`，`Egress` 接口不用变）；
    - 流量统计；
    - 自动切换飞行模式（普通 App 做不到）。
