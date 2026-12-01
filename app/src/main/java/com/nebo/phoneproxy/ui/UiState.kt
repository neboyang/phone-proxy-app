package com.nebo.phoneproxy.ui

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.PowerManager
import com.nebo.phoneproxy.AirplaneController
import com.nebo.phoneproxy.AppConfig
import com.nebo.phoneproxy.ConfigLink
import com.nebo.phoneproxy.IpRotator
import com.nebo.phoneproxy.StatusStore
import com.nebo.phoneproxy.helper.HelperClient

enum class BannerKind { HUB_REMOVED, HUB_DISABLED, HUB_ERROR, UPDATE, WIFI_CHURN, NOT_CONFIGURED, NO_AUTH, BATTERY }
data class BannerItem(val kind: BannerKind, val text: String, val action: String)

/** 链路图上的一个节点。 */
enum class NodeKind { CELL, SOCKS, TUNNEL, REMOTE }
data class PipeNode(val kind: NodeKind, val label: String, val level: Level, val detail: String)

/** 换 IP 授权（激活）状态。 */
enum class Activation { HELPER, ROOT, SHIZUKU, NONE }

data class UiState(
    // 服务
    val running: Boolean,
    val healthy: Boolean,
    val headline: String,
    val summary: String,
    val startedAt: Long,
    // 出口
    val egressIp: String?,
    val egressPlace: String?,
    val egressProbing: Boolean,
    val egressHint: String,
    // 流量
    val rateUp: Long,
    val rateDown: Long,
    val totalBytes: Long,
    val conns: Int,
    val reconnects: Int,
    // 链路
    val pipeline: List<PipeNode>,
    val banners: List<BannerItem>,
    // 换 IP
    val rotation: IpRotator.State,
    val rotating: Boolean,
    val activation: Activation,
    val helperOutdated: Boolean,
    val rootPresent: Boolean,
    val shizukuInstalled: Boolean,
    val shizukuRunning: Boolean,
    val adbCommand: String,
    // 配置 / 接入
    val configured: Boolean,
    val profileName: String?,
    val config: AppConfig,
    val clientUri: String?,
    // 后台运行
    val autoStart: Boolean,
    val batteryOk: Boolean,
    val dataAlwaysOn: Boolean?,
    val wifiOn: Boolean,
    val isHuawei: Boolean,
    // 多手机节点（已加入服务器）
    val hub: com.nebo.phoneproxy.hub.HubConfig?,
    val hubEnabled: Boolean,
    val gateway: String?,
    val nodeName: String?,
    val update: com.nebo.phoneproxy.update.UpdateChecker.State,
    // 日志
    val logLines: List<String>,
)

object UiStateBuilder {

    const val K_PROFILE_NAME = "profile_name"

    fun build(ctx: Context): UiState {
        val cfg = AppConfig.load(ctx)
        val prefs = AppConfig.prefs(ctx)
        val running = StatusStore.serviceRunning
        val configured = cfg.frpcMissingFields().isEmpty()
        val cellOk = StatusStore.cellularNetwork != null
        val socksOk = StatusStore.socksListening && StatusStore.socksError == null
        val tunnelUp = StatusStore.tunnelUp

        val headline: String
        val summary: String
        when {
            !running -> { headline = "已停止"; summary = if (configured) "点按开关启动代理" else "先扫码配置服务器，或仅在本机使用" }
            !cellOk -> { headline = "等待蜂窝网络"; summary = StatusStore.cellularError ?: "正在申请移动数据网络" }
            !socksOk -> {
                headline = if (StatusStore.socksError != null) "SOCKS5 异常" else "正在启动"
                summary = StatusStore.socksError ?: "正在检查本机端口"
            }
            !configured -> { headline = "仅本机可用"; summary = "尚未加入服务器，外部设备暂时无法使用" }
            tunnelUp -> { headline = "运行中"; summary = "外部设备可经服务器使用本机网络" }
            else -> { headline = "正在连接"; summary = "隧道正在连接服务器" }
        }

        val egressHint = when {
            StatusStore.egressIp != null -> StatusStore.egressPlace ?: "经蜂窝网络查询"
            !running -> "启动后显示"
            StatusStore.egressProbing -> "查询中…"
            StatusStore.egressError != null -> "查询失败"
            else -> "等待蜂窝网络"
        }

        val wifiOn = runCatching {
            val cm = ctx.getSystemService(ConnectivityManager::class.java)
            cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }.getOrDefault(false)
        val dataAlwaysOn = AirplaneController.mobileDataAlwaysOn(ctx)
        val batteryOk = ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)
        val activation = when (AirplaneController.backend()) {
            AirplaneController.Backend.HELPER -> Activation.HELPER
            AirplaneController.Backend.ROOT -> Activation.ROOT
            AirplaneController.Backend.SHIZUKU -> Activation.SHIZUKU
            AirplaneController.Backend.NONE -> Activation.NONE
        }

        val hub = com.nebo.phoneproxy.hub.HubConfig.load(ctx)
        val hubEnabled = com.nebo.phoneproxy.hub.HubConfig.isEnabled(ctx)
        val banners = buildList {
            if (hub == null && com.nebo.phoneproxy.hub.HubConfig.wasRemoved(ctx)) add(BannerItem(BannerKind.HUB_REMOVED, "本机已被管理员从服务器移除。如需继续使用，请重新扫描加入二维码", "扫码"))
            if (hub != null && !hubEnabled) add(BannerItem(BannerKind.HUB_DISABLED, "本机已被管理员停用，隧道已暂停；恢复后会自动重新连接", "知道了"))
            when (val u = com.nebo.phoneproxy.update.UpdateChecker.state) {
                is com.nebo.phoneproxy.update.UpdateChecker.State.Available -> add(BannerItem(BannerKind.UPDATE, "发现新版本 ${u.release.version}（当前 ${com.nebo.phoneproxy.BuildConfig.VERSION_NAME}）", "更新"))
                is com.nebo.phoneproxy.update.UpdateChecker.State.Downloading -> add(BannerItem(BannerKind.UPDATE, "正在下载新版本 ${u.release.version}", "${u.percent}%"))
                is com.nebo.phoneproxy.update.UpdateChecker.State.ReadyToInstall -> add(BannerItem(BannerKind.UPDATE, "新版本 ${u.release.version} 已下载并校验", "安装"))
                is com.nebo.phoneproxy.update.UpdateChecker.State.Failed -> if (u.release != null) add(BannerItem(BannerKind.UPDATE, u.message, "重试"))
                else -> Unit
            }
            if (hub != null && running && StatusStore.hubError != null) add(BannerItem(BannerKind.HUB_ERROR, "与服务器通信失败：${StatusStore.hubError}", "重试"))
            if (wifiOn && dataAlwaysOn != true) add(
                BannerItem(
                    BannerKind.WIFI_CHURN,
                    "已连接 WLAN：系统会反复收回移动数据，出口 IP 将频繁变化。请开启「始终开启移动数据网络」，或关闭 WLAN",
                    if (activation == Activation.HELPER || activation == Activation.ROOT) "一键开启" else "去设置",
                )
            )
            if (!configured && hub == null) add(BannerItem(BannerKind.NOT_CONFIGURED, "尚未加入服务器：扫描服务器主页上的「加入二维码」即可完成设置", "扫码"))
            else if (!cfg.socksAuthEnabled && hub == null) add(BannerItem(BannerKind.NO_AUTH, "SOCKS5 未设置密码，远程入口在公网上任何人都能使用", "设置"))
            if (!batteryOk) add(BannerItem(BannerKind.BATTERY, "系统可能在后台结束代理服务，建议允许后台运行", "允许"))
        }

        val tunnelLevel = when {
            !running -> Level.IDLE
            !configured -> Level.WARN
            tunnelUp -> Level.OK
            StatusStore.frpcState == StatusStore.FrpcState.GAVE_UP || StatusStore.frpcState == StatusStore.FrpcState.BINARY_MISSING -> Level.ERROR
            else -> Level.WARN
        }
        val proto = if (cfg.transportProtocol == AppConfig.PROTO_WSS) "WSS" else "TLS"
        val pipeline = listOf(
            PipeNode(
                NodeKind.CELL, "蜂窝",
                when { !running -> Level.IDLE; cellOk -> Level.OK; else -> Level.ERROR },
                when {
                    !running -> "服务未运行"
                    cellOk -> "出站连接全部绑定移动数据" + if (StatusStore.cellularRebinds > 0) "，已自动重建 ${StatusStore.cellularRebinds} 次" else ""
                    else -> StatusStore.cellularError ?: "等待系统分配移动数据网络"
                },
            ),
            PipeNode(
                NodeKind.SOCKS, "SOCKS5",
                when { !running -> Level.IDLE; StatusStore.socksError != null -> Level.ERROR; socksOk -> Level.OK; else -> Level.WARN },
                "127.0.0.1:${cfg.localSocksPort} · " + (if (cfg.socksAuthEnabled) "密码认证" else "无认证") +
                    (StatusStore.socksError?.let { " · $it" } ?: ""),
            ),
            PipeNode(
                NodeKind.TUNNEL, "隧道", tunnelLevel,
                when {
                    !configured -> "未配置服务器"
                    !running -> "$proto → ${cfg.serverAddr.trim()}"
                    tunnelUp -> "已连接 · $proto 经蜂窝 → ${cfg.serverAddr.trim()}"
                    else -> StatusStore.frpcDetail ?: StatusStore.frpcState.text()
                },
            ),
            PipeNode(
                NodeKind.REMOTE, "远程入口",
                when { !configured -> Level.IDLE; running && tunnelUp -> Level.OK; else -> Level.IDLE },
                when {
                    hub != null -> "统一入口 · 本机代号 ${hub.slug}"
                    configured -> "${cfg.serverAddr.trim()}:${cfg.remotePort}"
                    else -> "配置后可用"
                },
            ),
        )

        return UiState(
            running = running,
            healthy = running && cellOk && socksOk && (tunnelUp || !configured),
            headline = headline,
            summary = summary,
            startedAt = StatusStore.serviceStartedAt,
            egressIp = StatusStore.egressIp,
            egressPlace = StatusStore.egressPlace,
            egressProbing = StatusStore.egressProbing,
            egressHint = egressHint,
            rateUp = if (running) StatusStore.rateUp else 0,
            rateDown = if (running) StatusStore.rateDown else 0,
            totalBytes = StatusStore.trafficUp + StatusStore.trafficDown,
            conns = if (running) StatusStore.socksActiveConns else 0,
            reconnects = StatusStore.reconnectCount,
            pipeline = pipeline,
            banners = banners,
            rotation = StatusStore.rotation,
            rotating = IpRotator.isBusy,
            activation = activation,
            helperOutdated = HelperClient.state == HelperClient.State.OUTDATED,
            rootPresent = AirplaneController.rootPresent(),
            shizukuInstalled = AirplaneController.shizukuInstalled(ctx),
            shizukuRunning = AirplaneController.shizukuRunning(),
            adbCommand = HelperClient.adbCommand(ctx),
            configured = configured,
            profileName = prefs.getString(K_PROFILE_NAME, null),
            config = cfg,
            // 已加入服务器时，本机 SOCKS 账号只给服务器内部用，绝不能展示给用户
            clientUri = if (configured && hub == null) ConfigLink.clientUri(cfg, prefs.getString(K_PROFILE_NAME, null) ?: "Phone Proxy") else null,
            autoStart = prefs.getBoolean(AppConfig.K_AUTO_START, true),
            batteryOk = batteryOk,
            dataAlwaysOn = dataAlwaysOn,
            wifiOn = wifiOn,
            isHuawei = Build.MANUFACTURER.equals("HUAWEI", true) || Build.MANUFACTURER.equals("HONOR", true),
            logLines = StatusStore.recentLog().lines().filter { it.isNotBlank() },
            hub = hub,
            hubEnabled = hubEnabled,
            gateway = com.nebo.phoneproxy.hub.HubConfig.gateway(ctx),
            nodeName = com.nebo.phoneproxy.hub.HubConfig.nodeName(ctx),
            update = com.nebo.phoneproxy.update.UpdateChecker.state,
        )
    }
}

internal fun StatusStore.FrpcState.text(): String = when (this) {
    StatusStore.FrpcState.STOPPED -> "未启动"
    StatusStore.FrpcState.NOT_CONFIGURED -> "未配置服务器"
    StatusStore.FrpcState.BINARY_MISSING -> "frpc 缺失"
    StatusStore.FrpcState.STARTING -> "连接中…"
    StatusStore.FrpcState.RUNNING -> "运行中"
    StatusStore.FrpcState.BACKOFF -> "已断开，等待重连"
    StatusStore.FrpcState.GAVE_UP -> "多次失败，已停止重试"
}

/** 字节数 → 人类可读（1 位小数），用于流量与速率。 */
internal fun formatBytes(b: Long): String = when {
    b < 1024 -> "$b B"
    b < 1024 * 1024 -> "%.1f KB".format(b / 1024.0)
    b < 1024L * 1024 * 1024 -> "%.1f MB".format(b / 1024.0 / 1024)
    else -> "%.2f GB".format(b / 1024.0 / 1024 / 1024)
}

/** 运行时长 → h:mm:ss / m:ss。 */
internal fun formatDuration(ms: Long): String {
    val t = (ms / 1000).coerceAtLeast(0)
    val h = t / 3600; val m = t % 3600 / 60; val s = t % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
