package com.nebo.phoneproxy

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 查询“蜂窝出口公网 IP”：请求必须走蜂窝 Network（network.openConnection），
 * 否则手机连着 WiFi 时查到的是 WiFi 的出口，和代理的真实出口不是一回事。
 */
object EgressProbe {

    data class Result(val ip: String, val place: String?)

    private val exec = Executors.newSingleThreadExecutor { Thread(it, "egress-probe").apply { isDaemon = true } }
    private val running = AtomicBoolean(false)

    /** 找一个已连上互联网的蜂窝 Network；没有就返回 null（不主动拉起蜂窝，拉起由 CellularBinder 负责）。 */
    fun cellularNetwork(ctx: Context): Network? {
        // 服务运行时以代理实际绑定的网络为准：双卡/多个蜂窝网络时，系统列表里的第一个未必是出口
        CellularBinder.active?.current?.let { return it }
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        return cm.allNetworks.firstOrNull { n ->
            val caps = cm.getNetworkCapabilities(n) ?: return@firstOrNull false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }
    }

    /**
     * 同步查询（在后台线程调用），只取 **IPv4** 出口：蜂窝多为双栈，普通 HTTP 请求会优先走 IPv6，
     * 查到的 v6 地址既不是代理访问 IPv4 网站时的出口，也长到在界面上放不下。
     */
    fun query(network: Network): Result {
        var last: Exception? = null
        try {
            // 国内可直连，带地理位置：{"ret":"ok","data":{"ip":"1.2.3.4","location":["中国","安徽","合肥","","电信"]}}
            val o = JSONObject(getV4(network, "myip.ipip.net", "/json"))
            val d = o.getJSONObject("data")
            val loc = d.optJSONArray("location")
            val parts = (0 until (loc?.length() ?: 0)).map { loc!!.optString(it) }.filter { it.isNotBlank() }.distinct()
            return Result(d.getString("ip"), parts.drop(1).joinToString(" · ").ifBlank { null })
        } catch (e: Exception) {
            last = e
        }
        try {
            // api.ipify.org 本身只有 IPv4 记录
            val ip = get(network, "https://api.ipify.org").trim()
            if (ip.isNotEmpty() && ip.length <= 15) return Result(ip, null)
        } catch (e: Exception) {
            last = e
        }
        throw last ?: IllegalStateException("查询失败")
    }

    /** 强制经 IPv4 发一个 HTTPS GET：自己解析出 A 记录、建 TLS（带 SNI 并校验主机名），再读 HTTP/1.1 响应体。 */
    private fun getV4(network: Network, host: String, path: String): String {
        val addr = network.getAllByName(host).firstOrNull { it is Inet4Address }
            ?: throw IllegalStateException("$host 没有 IPv4 地址")
        val raw = network.socketFactory.createSocket()
        raw.connect(InetSocketAddress(addr, 443), 6000)
        raw.soTimeout = 6000
        val ssl = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(raw, host, 443, true) as SSLSocket
        ssl.use { sock ->
            sock.sslParameters = sock.sslParameters.apply { serverNames = listOf(SNIHostName(host)) }
            sock.startHandshake()
            if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, sock.session)) {
                throw IllegalStateException("$host 证书主机名不匹配")
            }
            sock.outputStream.write(
                "GET $path HTTP/1.1\r\nHost: $host\r\nUser-Agent: curl/8\r\nAccept: */*\r\nConnection: close\r\n\r\n".toByteArray()
            )
            sock.outputStream.flush()
            val bytes = ByteArrayOutputStream().also { sock.inputStream.copyTo(it) }.toByteArray()
            val headerEnd = indexOf(bytes, CRLF2, 0)
            if (headerEnd < 0) throw IllegalStateException("响应不完整")
            val head = String(bytes, 0, headerEnd, Charsets.ISO_8859_1)
            val status = head.lineSequence().first()
            if (!status.contains(" 200")) throw IllegalStateException(status)
            val body = bytes.copyOfRange(headerEnd + CRLF2.size, bytes.size)
            val payload = if (head.contains("transfer-encoding: chunked", ignoreCase = true)) dechunk(body) else body
            return String(payload, Charsets.UTF_8)
        }
    }

    private val CRLF = "\r\n".toByteArray()
    private val CRLF2 = "\r\n\r\n".toByteArray()

    private fun indexOf(b: ByteArray, pat: ByteArray, from: Int): Int {
        outer@ for (i in from..b.size - pat.size) {
            for (j in pat.indices) if (b[i + j] != pat[j]) continue@outer
            return i
        }
        return -1
    }

    /** HTTP/1.1 chunked 解码；块长度按字节计，所以必须在字节上切，不能在解码后的字符串上切。 */
    private fun dechunk(b: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var i = 0
        while (i < b.size) {
            val nl = indexOf(b, CRLF, i)
            if (nl < 0) break
            val size = String(b, i, nl - i, Charsets.ISO_8859_1).substringBefore(';').trim().toIntOrNull(16) ?: break
            if (size == 0) break
            val start = nl + CRLF.size
            out.write(b, start, minOf(size, b.size - start))
            i = start + size + CRLF.size
        }
        return out.toByteArray()
    }

    /** 异步刷新 StatusStore 里的出口 IP；正在查询时忽略重复请求。 */
    fun refresh(ctx: Context, delayMs: Long = 0) {
        if (!running.compareAndSet(false, true)) return
        val app = ctx.applicationContext
        StatusStore.egressProbing = true
        StatusStore.changed()
        exec.execute {
            try {
                if (delayMs > 0) Thread.sleep(delayMs)
                val net = cellularNetwork(app) ?: throw IllegalStateException("没有可用的蜂窝网络")
                val r = query(net)
                val changed = StatusStore.egressIp != null && StatusStore.egressIp != r.ip
                StatusStore.egressIp = r.ip
                StatusStore.egressPlace = r.place
                StatusStore.egressError = null
                StatusStore.egressCheckedAt = System.currentTimeMillis()
                StatusStore.log("ip", "蜂窝出口 IP：${r.ip}${r.place?.let { "（$it）" } ?: ""}${if (changed) "（已变化）" else ""}")
            } catch (e: Exception) {
                StatusStore.egressError = e.message ?: e.javaClass.simpleName
            } finally {
                StatusStore.egressProbing = false
                running.set(false)
                StatusStore.changed()
            }
        }
    }

    private fun get(network: Network, url: String): String {
        val c = network.openConnection(URL(url)) as HttpURLConnection
        c.connectTimeout = 6000
        c.readTimeout = 6000
        c.setRequestProperty("User-Agent", "curl/8")
        try {
            if (c.responseCode != 200) throw IllegalStateException("HTTP ${c.responseCode}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }
}
