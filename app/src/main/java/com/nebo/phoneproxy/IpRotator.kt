package com.nebo.phoneproxy

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 一键换 IP：开飞行模式 → 等蜂窝断开 → 关飞行模式 → 等蜂窝重新注册 → 经蜂窝查询新出口 IP。
 *
 * 安全约束：只要开过飞行模式，无论后续哪一步失败，都会尝试把它关掉，
 * 不能让一台远程代理手机卡在飞行模式里（那样只能有人到现场处理）。
 */
object IpRotator {

    enum class Step(val label: String) {
        AIRPLANE_ON("开启飞行模式"),
        WAIT_DETACH("等待蜂窝断开"),
        AIRPLANE_OFF("关闭飞行模式"),
        WAIT_ATTACH("等待蜂窝重新注册"),
        PROBE("查询新出口 IP"),
    }

    sealed class State {
        object Idle : State()
        data class Running(val step: Step) : State()
        data class Done(val oldIp: String?, val newIp: String, val tookMs: Long) : State() {
            val changed: Boolean get() = oldIp != null && oldIp != newIp
        }
        data class Failed(val message: String) : State()
    }

    private val busy = AtomicBoolean(false)

    val isBusy: Boolean get() = busy.get()

    fun rotate(ctx: Context) {
        if (!busy.compareAndSet(false, true)) return
        val app = ctx.applicationContext
        Thread({ runRotation(app) }, "ip-rotator").apply { isDaemon = true }.start()
    }

    private fun set(s: State) {
        StatusStore.rotation = s
        StatusStore.changed()
    }

    private fun runRotation(ctx: Context) {
        val t0 = System.currentTimeMillis()
        var airplaneTouched = false
        // 换 IP 期间自己持有一个蜂窝网络请求：手机连着 WiFi 且代理服务没开时，系统可能不拉起蜂窝，
        // 那样“等蜂窝恢复/查新 IP”就无从判断。结束后释放，不影响服务自己的请求。
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val hold = object : ConnectivityManager.NetworkCallback() {}
        runCatching {
            cm.requestNetwork(
                NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build(),
                hold,
            )
        }
        try {
            waitUntil(5_000) { EgressProbe.cellularNetwork(ctx) != null }
            val oldIp = StatusStore.egressIp ?: EgressProbe.cellularNetwork(ctx)?.let {
                runCatching { EgressProbe.query(it).ip }.getOrNull()
            }
            StatusStore.log("air", "开始换 IP（当前 ${oldIp ?: "未知"}）")

            set(State.Running(Step.AIRPLANE_ON))
            airplaneTouched = true
            AirplaneController.setAirplane(ctx, true)

            set(State.Running(Step.WAIT_DETACH))
            waitUntil(8_000) { EgressProbe.cellularNetwork(ctx) == null }
            // 给基站侧释放旧的数据会话留一点时间，太快恢复容易拿回同一个 IP
            Thread.sleep(2_500)

            set(State.Running(Step.AIRPLANE_OFF))
            retry(3) { AirplaneController.setAirplane(ctx, false) }
            airplaneTouched = false

            set(State.Running(Step.WAIT_ATTACH))
            if (!waitUntil(45_000) { EgressProbe.cellularNetwork(ctx) != null }) {
                throw IllegalStateException("45 秒内蜂窝网络没有恢复，请检查信号或移动数据开关")
            }
            Thread.sleep(1_500)

            set(State.Running(Step.PROBE))
            val r = retry(4, pauseMs = 2_000) {
                val net = EgressProbe.cellularNetwork(ctx) ?: throw IllegalStateException("蜂窝网络又断开了")
                EgressProbe.query(net)
            }
            StatusStore.egressIp = r.ip
            StatusStore.egressPlace = r.place
            StatusStore.egressError = null
            StatusStore.egressCheckedAt = System.currentTimeMillis()
            val done = State.Done(oldIp, r.ip, System.currentTimeMillis() - t0)
            StatusStore.log("air", if (done.changed) "换 IP 完成：$oldIp → ${r.ip}" else "已重新拨号，但 IP 未变化（${r.ip}），可再试一次")
            set(done)
            // 立刻向服务器补发心跳，控制台几秒内就能看到新 IP（不必等 30 秒周期）
            com.nebo.phoneproxy.hub.HubHeartbeat.instance?.nudge()
        } catch (e: Exception) {
            val msg = e.message ?: e.javaClass.simpleName
            StatusStore.log("air", "换 IP 失败：$msg")
            if (airplaneTouched) {
                // 兜底：哪怕前面失败，也要把飞行模式关掉
                runCatching { retry(3) { AirplaneController.setAirplane(ctx, false) } }
                    .onFailure { StatusStore.log("air", "⚠ 无法自动关闭飞行模式：${it.message}，请手动关闭") }
            }
            set(State.Failed(msg))
        } finally {
            runCatching { cm.unregisterNetworkCallback(hold) }
            busy.set(false)
        }
    }

    private fun waitUntil(timeoutMs: Long, cond: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (cond()) return true
            Thread.sleep(300)
        }
        return cond()
    }

    private fun <T> retry(times: Int, pauseMs: Long = 1_000, block: () -> T): T {
        var last: Exception? = null
        repeat(times) { i ->
            try {
                return block()
            } catch (e: Exception) {
                last = e
                if (i < times - 1) Thread.sleep(pauseMs)
            }
        }
        throw last!!
    }
}
