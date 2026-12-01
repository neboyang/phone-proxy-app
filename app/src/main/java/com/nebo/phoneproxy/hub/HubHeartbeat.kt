package com.nebo.phoneproxy.hub

import android.content.Context
import com.nebo.phoneproxy.AirplaneController
import com.nebo.phoneproxy.IpRotator
import com.nebo.phoneproxy.ProxyService
import com.nebo.phoneproxy.StatusStore
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * 服务运行期间每 30 秒向服务器心跳一次，并执行服务器下发的命令（rotate / restart / stop）。
 * 停用（enabled=false）时暂停隧道但继续心跳；被删除（401）时退出服务器并停止服务。
 */
class HubHeartbeat(
    private val ctx: Context,
    private val onEnabledChanged: (Boolean) -> Unit,
    private val onRestart: () -> Unit,
    private val onTunnelConfigChanged: () -> Unit = {},
) {
    private val exec = Executors.newSingleThreadScheduledExecutor { Thread(it, "hub-heartbeat").apply { isDaemon = true } }
    private var task: ScheduledFuture<*>? = null
    @Volatile private var lastErrorLoggedAt = 0L

    fun start() {
        instance = this
        if (task != null) return
        task = exec.scheduleWithFixedDelay({ runCatching { beat() } }, 0, INTERVAL_S, TimeUnit.SECONDS)
    }

    fun stop() {
        if (instance === this) instance = null
        task?.cancel(false)
        task = null
        exec.shutdownNow()
    }

    /** 立刻补发一次（例如换 IP 完成后让后台尽快看到新 IP）。 */
    fun nudge() {
        runCatching { exec.execute { runCatching { beat() } } }
    }

    private fun beat() {
        val hub = HubConfig.load(ctx) ?: return
        val b = try {
            HubClient.heartbeat(ctx, hub, AirplaneController.backend() != AirplaneController.Backend.NONE)
        } catch (e: HubClient.HubException) {
            if (e.httpCode == 401) {
                HubClient.leave(ctx, removedByAdmin = true)
                ProxyService.stop(ctx)
                StatusStore.changed()
                return
            }
            logThrottled("心跳失败：${e.message}")
            return
        } catch (e: Exception) {
            logThrottled("心跳失败：${e.javaClass.simpleName} ${e.message ?: ""}")
            return
        }
        StatusStore.hubLastBeatAt = System.currentTimeMillis()
        StatusStore.hubError = null
        if (b.slug != hub.slug || b.name != hub.name) HubConfig.updateNames(ctx, b.slug, b.name)

        // 服务器改了隧道参数（如 tcpMux）：保存并只重连隧道
        var tunnelChanged = false
        if (b.tcpMux != null && b.tcpMux != hub.tcpMux) {
            HubConfig.setTcpMux(ctx, b.tcpMux)
            StatusStore.log("hub", "服务器调整隧道参数：${if (b.tcpMux) "多路复用" else "每个请求单独连接"}")
            tunnelChanged = true
        }
        if (b.poolCount != null && b.poolCount != hub.poolCount) {
            HubConfig.setPoolCount(ctx, b.poolCount)
            StatusStore.log("hub", "服务器调整预建连接数：${hub.poolCount} → ${b.poolCount}")
            tunnelChanged = true
        }
        // 服务器把本机分配到了另一个节点（或节点参数变了）：改写隧道终点
        b.frps?.let { f ->
            val c = com.nebo.phoneproxy.AppConfig.load(ctx)
            if (c.serverAddr.trim() != f.server || c.serverPort != f.port || c.authToken != f.token || c.transportProtocol != f.proto) {
                com.nebo.phoneproxy.AppConfig.save(ctx, c.copy(serverAddr = f.server, serverPort = f.port, authToken = f.token, transportProtocol = f.proto, tlsServerName = "", tlsCaPem = ""))
                StatusStore.log("hub", "切换到${b.nodeName?.let { "「$it」" } ?: "新"}节点：${f.server}:${f.port}")
                tunnelChanged = true
            }
        }
        b.gateway?.let { if (it != HubConfig.gateway(ctx)) HubConfig.setGateway(ctx, it) }
        b.nodeName?.let { if (it != HubConfig.nodeName(ctx)) HubConfig.setNodeName(ctx, it) }
        if (tunnelChanged) {
            StatusStore.log("hub", "重新连接隧道以应用新参数")
            onTunnelConfigChanged()
        }
        val wasEnabled = HubConfig.isEnabled(ctx)
        if (b.enabled != wasEnabled) {
            HubConfig.setEnabled(ctx, b.enabled)
            StatusStore.log("hub", if (b.enabled) "管理员已恢复本机，重新连接隧道" else "本机已被管理员停用，暂停隧道")
            onEnabledChanged(b.enabled)
        }
        StatusStore.changed()
        b.commands.forEach { run(hub, it) }
    }

    private fun run(hub: HubConfig, c: HubClient.Command) {
        StatusStore.log("hub", "收到服务器指令：${c.type}")
        when (c.type) {
            "rotate" -> {
                if (AirplaneController.backend() == AirplaneController.Backend.NONE) {
                    HubClient.commandResult(hub, c.id, false, "本机未激活换 IP")
                    return
                }
                IpRotator.rotate(ctx)
                // 等换 IP 结束再回报结果（最多 120 秒）
                val end = System.currentTimeMillis() + 120_000
                Thread.sleep(1_000)
                while (IpRotator.isBusy && System.currentTimeMillis() < end) Thread.sleep(1_000)
                when (val r = StatusStore.rotation) {
                    is IpRotator.State.Done -> HubClient.commandResult(hub, c.id, true, "已更换：${r.oldIp ?: "?"} → ${r.newIp}")
                    is IpRotator.State.Failed -> HubClient.commandResult(hub, c.id, false, r.message)
                    else -> HubClient.commandResult(hub, c.id, false, "换 IP 超时")
                }
                beat()
            }
            "restart" -> {
                HubClient.commandResult(hub, c.id, true, "正在重启代理服务")
                onRestart()
            }
            "stop" -> {
                HubClient.commandResult(hub, c.id, true, "已停止代理服务")
                ProxyService.stop(ctx)
            }
            else -> HubClient.commandResult(hub, c.id, false, "不支持的指令：${c.type}")
        }
    }

    private fun logThrottled(msg: String) {
        StatusStore.hubError = msg
        val now = System.currentTimeMillis()
        if (now - lastErrorLoggedAt > 5 * 60_000) {
            lastErrorLoggedAt = now
            StatusStore.log("hub", msg)
        }
        StatusStore.changed()
    }

    companion object {
        private const val INTERVAL_S = 30L
        /** 当前运行中的心跳（服务未运行或未加入服务器时为 null）。 */
        @Volatile var instance: HubHeartbeat? = null
    }
}
