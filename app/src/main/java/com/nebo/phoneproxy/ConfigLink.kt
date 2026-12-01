package com.nebo.phoneproxy

import android.net.Uri
import android.util.Base64
import org.json.JSONObject

/**
 * 扫码配置的链接格式（服务器配置页生成）：
 *   pproxy://config?d=<base64url 无填充（UTF-8 JSON）>
 * JSON：{"v":1,"name":"国内手机","server":"frp.example.com","port":443,"proto":"wss",
 *        "token":"…","remotePort":21080,"socksUser":"…","socksPass":"…"}
 */
object ConfigLink {

    const val SCHEME = "pproxy"

    data class Imported(val name: String, val config: AppConfig)

    fun looksLike(text: String): Boolean = text.trim().startsWith("$SCHEME://", ignoreCase = true)

    /** 解析并与当前配置合并（本机端口、代理名称等链接里没有的字段沿用本地值）。失败抛异常，消息可展示。 */
    fun parse(text: String, current: AppConfig): Imported {
        val uri = Uri.parse(text.trim())
        require(uri.scheme.equals(SCHEME, true) && uri.host.equals("config", true)) { "不是 Phone Proxy 配置二维码" }
        val d = uri.getQueryParameter("d") ?: throw IllegalArgumentException("二维码内容不完整")
        val json = try {
            String(Base64.decode(d, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP), Charsets.UTF_8)
        } catch (_: IllegalArgumentException) {
            throw IllegalArgumentException("二维码内容损坏")
        }
        val o = JSONObject(json)
        val v = o.optInt("v", 1)
        require(v == 1) { "配置版本 $v 过新，请先升级 App" }
        val server = o.optString("server").trim()
        require(server.isNotEmpty()) { "缺少服务器地址" }
        val port = o.optInt("port", AppConfig.DEFAULT_SERVER_PORT)
        val remote = o.optInt("remotePort", AppConfig.DEFAULT_REMOTE_PORT)
        require(port in 1..65535 && remote in 1..65535) { "端口无效" }
        val proto = o.optString("proto", AppConfig.PROTO_WSS).let { if (it == AppConfig.PROTO_TLS) it else AppConfig.PROTO_WSS }
        val token = o.optString("token")
        require(token.isNotEmpty()) { "缺少 token" }
        val cfg = current.copy(
            serverAddr = server,
            serverPort = port,
            transportProtocol = proto,
            authToken = token,
            tlsServerName = o.optString("tlsServerName", current.tlsServerName),
            remotePort = remote,
            socksUser = o.optString("socksUser"),
            socksPass = o.optString("socksPass"),
        )
        return Imported(o.optString("name").ifBlank { server }, cfg)
    }

    /** 给客户端设备用的 SOCKS5 链接（Shadowrocket 等可直接扫码导入）。 */
    fun clientUri(c: AppConfig, label: String = "Phone Proxy"): String {
        val auth = if (c.socksAuthEnabled) "${Uri.encode(c.socksUser)}:${Uri.encode(c.socksPass)}@" else ""
        return "socks5://$auth${c.serverAddr.trim()}:${c.remotePort}#${Uri.encode(label)}"
    }
}
