package com.nebo.phoneproxy

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.SystemClock
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.Socket
import java.net.UnknownHostException

/**
 * 蜂窝网络锁定 —— 思路来自 5G Proxy Pro（tokyoxpa3/5G-Proxy-Pro，MIT）
 * 的 network/CellularNetworkManager.kt 与 Socks5ProxyService.createSocketBoundToNetwork()：
 *
 *  - 用 ConnectivityManager.requestNetwork(TRANSPORT_CELLULAR + INTERNET) 申请并**一直持有**
 *    蜂窝网络（上游注释指出：一次性 request 拿到就放掉会让系统收回 PDN，造成 onLost→重建循环）；
 *  - 每条出站 socket 都先 Network.bindSocket()，保证代理流量走蜂窝而不是 WiFi；
 *  - 域名解析用 Network.getAllByName()，在蜂窝网络上解析，不走系统默认网络。
 *
 * 网络切换（换 IP 后系统给出新的 Network、或蜂窝丢失再恢复）时 onAvailable 会带来新的
 * Network 对象，这里直接替换 [current]，之后的新连接自动绑定到新网络（即“重建绑定”）。
 * 本类代码为独立重写，未复制上游源码。
 */
class CellularBinder(context: Context, private val onChange: () -> Unit) : Egress {

    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private var callback: ConnectivityManager.NetworkCallback? = null

    @Volatile var current: Network? = null
        private set

    companion object {
        /** 正在服务的那个实例（出口 IP 查询要用代理实际绑定的同一个蜂窝 Network，而不是系统列表里随便一个）。 */
        @Volatile var active: CellularBinder? = null
        private const val RENEW_MIN_INTERVAL_MS = 5_000L
        private const val RENEW_WAIT_MS = 4_000L
    }
    private var lastRenewAt = 0L

    @Synchronized
    fun start() {
        if (callback != null) return
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val prev = current
                current = network
                StatusStore.cellularNetwork = network.toString()
                StatusStore.cellularError = null
                if (prev != null && prev != network) StatusStore.cellularRebinds++
                StatusStore.cellularLinkGen++
                StatusStore.log("cell", "蜂窝网络可用：$network" + if (prev != null && prev != network) "（替换 $prev，新连接改绑新网络）" else "")
                onChange()
            }

            override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) {
                // 同一个 Network 换了地址（运营商重新分配 IP）也算一次重建：旧连接四元组已失效，
                // 新连接会用新的本地地址；这里只记录，连接级别的失效由各自的读写报错处理。
                if (network == current) {
                    StatusStore.cellularLinkGen++
                    StatusStore.log("cell", "蜂窝链路属性变化：${lp.linkAddresses.joinToString { it.address.hostAddress ?: "?" }}")
                    onChange()
                }
            }

            override fun onLost(network: Network) {
                if (network == current) {
                    current = null
                    StatusStore.cellularNetwork = null
                    StatusStore.cellularError = "蜂窝网络丢失，等待恢复"
                    StatusStore.log("cell", "蜂窝网络丢失：$network")
                    onChange()
                }
            }

            override fun onUnavailable() {
                StatusStore.cellularError = "系统无法提供蜂窝网络（无 SIM / 无信号 / 移动数据关闭？）"
                StatusStore.log("cell", "requestNetwork 返回 unavailable")
                onChange()
            }
        }
        callback = cb
        try {
            cm.requestNetwork(request, cb)
            StatusStore.log("cell", "已申请蜂窝网络（TRANSPORT_CELLULAR）")
        } catch (e: Exception) {
            callback = null
            StatusStore.cellularError = "requestNetwork 失败：${e.message}"
            StatusStore.log("cell", "requestNetwork 失败：$e")
        }
    }

    @Synchronized
    fun stop() {
        callback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        callback = null
        current = null
        StatusStore.cellularNetwork = null
    }

    fun requireNetwork(): Network =
        current ?: throw NoEgressNetworkException()

    /** 在蜂窝网络上解析域名；IP 字面量不会发 DNS 请求。 */
    override fun resolve(host: String): Array<InetAddress> = try {
        requireNetwork().getAllByName(host)
    } catch (e: UnknownHostException) {
        // 网络被系统收回时，DNS 会报“No address associated with hostname”而不是网络错误：先确认是不是网络本身坏了
        if (usable()) throw e
        renewAndWait("DNS 失败且无法绑定")
        requireNetwork().getAllByName(host)
    }

    /**
     * 当前持有的蜂窝 Network 是否还能用：试着把一个 socket 绑上去。
     * EMUI 在连着 WiFi 时会悄悄收回应用对蜂窝网络的使用权（bindSocket 报 EPERM），却不回调 onLost。
     */
    fun usable(): Boolean {
        val n = current ?: return false
        return try {
            Socket().use { n.bindSocket(it) }
            true
        } catch (_: Exception) {
            false
        }
    }

    /** 放弃当前网络请求、重新申请一个蜂窝网络（限频：5 秒内最多一次）。 */
    @Synchronized
    fun renew(reason: String) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastRenewAt < RENEW_MIN_INTERVAL_MS) return
        lastRenewAt = now
        StatusStore.log("cell", "蜂窝网络不可用（$reason），重新申请")
        callback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        callback = null
        current = null
        StatusStore.cellularNetwork = null
        StatusStore.cellularRebinds++
        onChange()
        start()
    }

    /** 重新申请并等新网络就绪（最多 [RENEW_WAIT_MS]），供连接线程在失败后重试一次。 */
    private fun renewAndWait(reason: String) {
        renew(reason)
        val end = SystemClock.elapsedRealtime() + RENEW_WAIT_MS
        while (SystemClock.elapsedRealtime() < end) {
            if (usable()) return
            Thread.sleep(100)
        }
    }

    /** 创建一条已绑定到蜂窝网络的 TCP socket（未连接）。 */
    override fun newTcpSocket(): Socket {
        return try {
            boundTcpSocket()
        } catch (e: Exception) {
            if (e is NoEgressNetworkException) throw e
            renewAndWait("绑定失败：${e.message}")
            boundTcpSocket()
        }
    }

    private fun boundTcpSocket(): Socket {
        val net = requireNetwork()
        val s = Socket()
        try {
            net.bindSocket(s)
        } catch (e: Exception) {
            runCatching { s.close() }
            throw e
        }
        return s
    }

    /** 创建一条已绑定到蜂窝网络的 UDP socket。 */
    override fun newUdpSocket(): DatagramSocket = try {
        boundUdpSocket()
    } catch (e: Exception) {
        if (e is NoEgressNetworkException) throw e
        renewAndWait("UDP 绑定失败：${e.message}")
        boundUdpSocket()
    }

    private fun boundUdpSocket(): DatagramSocket {
        val net = requireNetwork()
        val ds = DatagramSocket()
        try {
            net.bindSocket(ds)
        } catch (e: Exception) {
            runCatching { ds.close() }
            throw e
        }
        return ds
    }

}
