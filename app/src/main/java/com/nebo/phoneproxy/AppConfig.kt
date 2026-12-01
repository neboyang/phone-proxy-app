package com.nebo.phoneproxy

import android.content.Context
import android.content.SharedPreferences

/**
 * 用户配置（SharedPreferences 持久化）。
 *
 * 敏感字段（auth.token、SOCKS5 密码）默认值一律为空字符串，只给结构不给值；
 * 未填写时 frpc 不会启动，状态页会提示“未配置”。
 */
data class AppConfig(
    val serverAddr: String,
    val serverPort: Int,
    /** frpc → frps 的传输方式：[PROTO_WSS]（经 443 上的 HTTPS 反代，推荐）或 [PROTO_TLS]（frps 直接监听，frp 自带 TLS）。 */
    val transportProtocol: String,
    val authToken: String,
    val tlsServerName: String,
    val tlsCaPem: String,
    val remotePort: Int,
    val proxyName: String,
    val localSocksPort: Int,
    val socksUser: String,
    val socksPass: String,
) {
    /** 用户名和密码都填了才启用 RFC 1929 认证（与 5G Proxy Pro 的规则一致）。 */
    val socksAuthEnabled: Boolean get() = socksUser.isNotEmpty() && socksPass.isNotEmpty()

    /** frpc 启动所需的最少字段：VPS 地址 + token。 */
    fun frpcMissingFields(): List<String> {
        val missing = mutableListOf<String>()
        if (isPlaceholder(serverAddr)) missing += "VPS 地址"
        if (isPlaceholder(authToken)) missing += "auth.token"
        return missing
    }

    companion object {
        private const val PREFS = "phone_proxy_config"

        const val PLACEHOLDER_SERVER = "（待填：VPS 域名，如 sg-proxy.example.com）"
        const val PLACEHOLDER_TOKEN = "（待填）"

        const val PROTO_WSS = "wss"
        const val PROTO_TLS = "tcp"

        const val DEFAULT_SERVER_PORT = 443
        const val DEFAULT_REMOTE_PORT = 21081
        const val DEFAULT_LOCAL_SOCKS_PORT = 1080

        private const val K_SERVER_ADDR = "server_addr"
        private const val K_SERVER_PORT = "server_port"
        private const val K_PROTOCOL = "transport_protocol"
        private const val K_TOKEN = "auth_token"
        private const val K_TLS_SERVER_NAME = "tls_server_name"
        private const val K_TLS_CA_PEM = "tls_ca_pem"
        private const val K_REMOTE_PORT = "remote_port"
        private const val K_PROXY_NAME = "proxy_name"
        private const val K_LOCAL_PORT = "local_socks_port"
        private const val K_SOCKS_USER = "socks_user"
        private const val K_SOCKS_PASS = "socks_pass"

        const val K_WANT_RUNNING = "want_running"
        /** 开机 / 升级后自动恢复（默认开）。 */
        const val K_AUTO_START = "auto_start"

        fun isPlaceholder(v: String): Boolean = v.isBlank() || v.trim().startsWith("（待填")

        fun prefs(ctx: Context): SharedPreferences =
            ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        fun load(ctx: Context): AppConfig {
            val p = prefs(ctx)
            return AppConfig(
                serverAddr = p.getString(K_SERVER_ADDR, "") ?: "",
                serverPort = p.getInt(K_SERVER_PORT, DEFAULT_SERVER_PORT),
                // 老版本没有这个字段：沿用当时唯一的 TLS 直连，不让升级悄悄改变行为
                transportProtocol = p.getString(K_PROTOCOL, PROTO_TLS)
                    ?.takeIf { it == PROTO_WSS || it == PROTO_TLS } ?: PROTO_TLS,
                authToken = p.getString(K_TOKEN, "") ?: "",
                tlsServerName = p.getString(K_TLS_SERVER_NAME, "") ?: "",
                tlsCaPem = p.getString(K_TLS_CA_PEM, "") ?: "",
                remotePort = p.getInt(K_REMOTE_PORT, DEFAULT_REMOTE_PORT),
                proxyName = p.getString(K_PROXY_NAME, "") ?: "",
                localSocksPort = p.getInt(K_LOCAL_PORT, DEFAULT_LOCAL_SOCKS_PORT),
                socksUser = p.getString(K_SOCKS_USER, "") ?: "",
                socksPass = p.getString(K_SOCKS_PASS, "") ?: "",
            )
        }

        fun save(ctx: Context, c: AppConfig) {
            prefs(ctx).edit()
                .putString(K_SERVER_ADDR, c.serverAddr.trim())
                .putInt(K_SERVER_PORT, c.serverPort)
                .putString(K_PROTOCOL, c.transportProtocol)
                .putString(K_TOKEN, c.authToken)
                .putString(K_TLS_SERVER_NAME, c.tlsServerName.trim())
                .putString(K_TLS_CA_PEM, c.tlsCaPem.trim())
                .putInt(K_REMOTE_PORT, c.remotePort)
                .putString(K_PROXY_NAME, c.proxyName.trim())
                .putInt(K_LOCAL_PORT, c.localSocksPort)
                .putString(K_SOCKS_USER, c.socksUser)
                .putString(K_SOCKS_PASS, c.socksPass)
                .apply()
        }
    }
}
