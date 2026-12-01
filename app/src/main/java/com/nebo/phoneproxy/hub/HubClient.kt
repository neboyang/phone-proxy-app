package com.nebo.phoneproxy.hub

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Network
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.util.Base64
import com.nebo.phoneproxy.AppConfig
import com.nebo.phoneproxy.BuildConfig
import com.nebo.phoneproxy.CellularBinder
import com.nebo.phoneproxy.StatusStore
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * 与服务器 pp-hub 通信（协议见 docs/HUB-API.md）：加入、心跳、命令结果。
 * 请求优先经蜂窝网络发出（与隧道同路，避免家里 WiFi/路由器代理的干扰），没有蜂窝时走默认网络。
 */
object HubClient {

    data class Join(val hub: String, val code: String)

    class HubException(message: String, val httpCode: Int = 0) : IOException(message)

    data class Command(val id: String, val type: String)
    /** 服务器下发的隧道终点（设备所在节点的 frps）。 */
    data class Frps(val server: String, val port: Int, val proto: String, val token: String)

    data class Beat(
        val name: String, val slug: String, val enabled: Boolean, val commands: List<Command>,
        val tcpMux: Boolean?, val poolCount: Int?,
        val frps: Frps?, val gateway: String?, val nodeName: String?,
    )

    private fun parseFrps(o: JSONObject?): Frps? {
        o ?: return null
        val server = o.optString("server"); val token = o.optString("token"); val port = o.optInt("port", 0)
        if (server.isBlank() || token.isBlank() || port !in 1..65535) return null
        return Frps(server, port, if (o.optString("proto") == AppConfig.PROTO_WSS) AppConfig.PROTO_WSS else AppConfig.PROTO_TLS, token)
    }

    private fun parseGateway(o: JSONObject?): String? {
        o ?: return null
        val host = o.optString("host"); val port = o.optInt("port", 0)
        return if (host.isNotBlank() && port in 1..65535) "$host:$port" else null
    }

    const val SCHEME_JOIN_HOST = "join"

    fun looksLikeJoin(text: String) = text.trim().startsWith("pproxy://join", ignoreCase = true)

    /** 解析加入二维码：pproxy://join?d=<base64url(JSON {v:2,hub,code})> */
    fun parseJoin(text: String): Join {
        val uri = Uri.parse(text.trim())
        require(uri.scheme.equals("pproxy", true) && uri.host.equals(SCHEME_JOIN_HOST, true)) { "不是加入服务器的二维码" }
        val d = uri.getQueryParameter("d") ?: throw IllegalArgumentException("二维码内容不完整")
        val o = try {
            JSONObject(String(Base64.decode(d, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP), Charsets.UTF_8))
        } catch (_: Exception) {
            throw IllegalArgumentException("二维码内容损坏")
        }
        val v = o.optInt("v", 2)
        require(v == 2) { "二维码版本 $v 不受支持，请升级 App" }
        val hub = o.optString("hub").trimEnd('/')
        val code = o.optString("code")
        require(hub.startsWith("https://") && code.isNotEmpty()) { "二维码缺少服务器地址或加入码" }
        return Join(hub, code)
    }

    /**
     * 加入服务器（阻塞）：成功后写入 HubConfig + AppConfig（隧道参数全部来自服务器）。
     * 失败抛异常，消息可直接展示。
     */
    fun enroll(ctx: Context, join: Join, name: String): HubConfig {
        val body = JSONObject()
            .put("code", join.code)
            .put("installId", HubConfig.installId(ctx))
            .put("name", name)
            .put("model", "${Build.MANUFACTURER} ${Build.MODEL}")
            .put("appVersion", BuildConfig.VERSION_NAME)
        val r = post(join.hub + "/api/device/enroll", body, null)
        val frps = r.getJSONObject("frps")
        val hub = HubConfig(
            hubUrl = join.hub,
            deviceId = r.getString("deviceId"),
            deviceKey = r.getString("deviceKey"),
            slug = r.optString("slug"),
            name = r.optString("name", name),
            proxyName = r.getString("proxyName"),
            tcpMux = frps.optBoolean("tcpMux", true),
            poolCount = frps.optInt("poolCount", 8).coerceIn(1, 20),
        )
        val current = AppConfig.load(ctx)
        AppConfig.save(
            ctx,
            current.copy(
                serverAddr = frps.getString("server"),
                serverPort = frps.getInt("port"),
                transportProtocol = if (frps.optString("proto") == AppConfig.PROTO_WSS) AppConfig.PROTO_WSS else AppConfig.PROTO_TLS,
                authToken = frps.getString("token"),
                tlsServerName = "",
                tlsCaPem = "",
                remotePort = r.getInt("remotePort"),
                proxyName = hub.proxyName,
                socksUser = r.getString("socksUser"),
                socksPass = r.getString("socksPass"),
            )
        )
        HubConfig.save(ctx, hub)
        HubConfig.setGateway(ctx, parseGateway(r.optJSONObject("gateway")) ?: "${frps.getString("server")}:${r.optInt("gatewayPort", DEFAULT_GATEWAY_PORT)}")
        r.optJSONObject("node")?.optString("name")?.takeIf { it.isNotBlank() }?.let { HubConfig.setNodeName(ctx, it) }
        StatusStore.log("hub", "已加入 ${hub.hubHost}，本机代号 ${hub.slug}")
        return hub
    }

    /** 退出服务器：清除加入信息和隧道参数（本地 SOCKS 端口等保留）。 */
    fun leave(ctx: Context, removedByAdmin: Boolean) {
        HubConfig.clear(ctx, removedByAdmin)
        val c = AppConfig.load(ctx)
        AppConfig.save(ctx, c.copy(serverAddr = "", authToken = "", proxyName = "", socksUser = "", socksPass = ""))
        StatusStore.log("hub", if (removedByAdmin) "已被管理员从服务器移除" else "已退出服务器")
    }

    /** 心跳（阻塞）。401 → 抛 HubException(httpCode=401)，由调用方执行“被移除”流程。 */
    fun heartbeat(ctx: Context, hub: HubConfig, rotateCapable: Boolean): Beat {
        val body = JSONObject()
            .put("running", StatusStore.serviceRunning)
            .put("tunnelUp", StatusStore.tunnelUp)
            .put("egressIp", StatusStore.egressIp ?: "")
            .put("egressPlace", StatusStore.egressPlace ?: "")
            .put("conns", StatusStore.socksActiveConns)
            .put("up", StatusStore.trafficUp)
            .put("down", StatusStore.trafficDown)
            .put("appVersion", BuildConfig.VERSION_NAME)
            .put("rotateCapable", rotateCapable)
        battery(ctx)?.let { (level, charging) -> body.put("battery", level).put("charging", charging) }
        val r = post(hub.hubUrl + "/api/device/heartbeat", body, hub)
        val cmds = r.optJSONArray("commands")
        val list = (0 until (cmds?.length() ?: 0)).mapNotNull { i ->
            cmds!!.optJSONObject(i)?.let { Command(it.optString("id"), it.optString("type")) }
        }
        return Beat(r.optString("name", hub.name), r.optString("slug", hub.slug), r.optBoolean("enabled", true), list,
            if (r.has("tcpMux")) r.optBoolean("tcpMux", true) else null,
            if (r.has("poolCount")) r.optInt("poolCount", 8).coerceIn(1, 20) else null,
            parseFrps(r.optJSONObject("frps")),
            parseGateway(r.optJSONObject("gateway")),
            r.optJSONObject("node")?.optString("name")?.takeIf { it.isNotBlank() },
        )
    }

    fun commandResult(hub: HubConfig, id: String, ok: Boolean, message: String) {
        runCatching {
            post(hub.hubUrl + "/api/device/command-result", JSONObject().put("id", id).put("ok", ok).put("message", message), hub)
        }
    }

    private fun battery(ctx: Context): Pair<Int, Boolean>? = runCatching {
        val i: Intent = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        if (level < 0) null else (level * 100 / scale.coerceAtLeast(1)) to charging
    }.getOrNull()

    private fun post(url: String, body: JSONObject, hub: HubConfig?): JSONObject {
        val net: Network? = CellularBinder.active?.current
        val c = (net?.openConnection(URL(url)) ?: URL(url).openConnection()) as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 20_000
        c.requestMethod = "POST"
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        c.setRequestProperty("User-Agent", "PhoneProxy/${BuildConfig.VERSION_NAME}")
        if (hub != null) {
            c.setRequestProperty("X-Device-Id", hub.deviceId)
            c.setRequestProperty("X-Device-Key", hub.deviceKey)
        }
        try {
            c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                val msg = runCatching { JSONObject(text).optString("error") }.getOrNull()?.ifBlank { null }
                throw HubException(msg ?: "服务器返回 $code", code)
            }
            return JSONObject(text)
        } finally {
            c.disconnect()
        }
    }

    const val DEFAULT_GATEWAY_PORT = 21080
}
