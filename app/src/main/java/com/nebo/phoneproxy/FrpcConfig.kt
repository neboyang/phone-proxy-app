package com.nebo.phoneproxy

/**
 * 生成 frpc.toml（frp v0.52+ 的 TOML 格式，字段以 frp v0.72.0 的 conf/frpc_full_example.toml 为准）。
 *
 * 结构：frpc 通过 TLS 连接 VPS 上的 frps（默认 443），把手机本机 127.0.0.1:<SOCKS5 端口>
 * 以 tcp 代理映射到 frps 的 remotePort（国内手机约定 21080，海外手机 21081）。
 */
object FrpcConfig {

    fun render(c: AppConfig, caFilePath: String?): String = buildString {
        appendLine("# 由 Phone Proxy App 自动生成，每次启动覆盖；请在 App 的配置页修改。")
        appendLine("serverAddr = ${q(c.serverAddr.trim())}")
        appendLine("serverPort = ${c.serverPort}")
        // 登录失败不退出，由 frpc 自己按内部退避重试；进程意外退出再由 App 的监护逻辑重启
        appendLine("loginFailExit = false")
        appendLine()
        appendLine("auth.method = \"token\"")
        appendLine("auth.token = ${q(c.authToken)}")
        appendLine()
        appendLine("transport.protocol = \"tcp\"")
        // v0.50.0 起默认就是 true，这里显式写出：国内 → VPS 这段必须走 443 + TLS
        appendLine("transport.tls.enable = true")
        if (caFilePath != null) {
            // 配了 CA 才校验服务端证书（frps 用自签证书时把自签 CA 填进配置页）
            appendLine("transport.tls.trustedCaFile = ${q(caFilePath)}")
        }
        if (c.tlsServerName.isNotBlank()) {
            appendLine("transport.tls.serverName = ${q(c.tlsServerName.trim())}")
        }
        appendLine("transport.heartbeatInterval = 10")
        appendLine("transport.heartbeatTimeout = 30")
        appendLine()
        appendLine("log.to = \"console\"")
        appendLine("log.level = \"info\"")
        appendLine("log.disablePrintColor = true")
        appendLine()
        appendLine("[[proxies]]")
        appendLine("name = ${q(proxyName(c))}")
        appendLine("type = \"tcp\"")
        appendLine("localIP = \"127.0.0.1\"")
        appendLine("localPort = ${c.localSocksPort}")
        appendLine("remotePort = ${c.remotePort}")
    }

    fun proxyName(c: AppConfig): String =
        c.proxyName.ifBlank { "phone-socks5-${c.remotePort}" }

    /** TOML 基本字符串转义。 */
    fun q(s: String): String {
        val sb = StringBuilder("\"")
        for (ch in s) {
            when {
                ch == '"' -> sb.append("\\\"")
                ch == '\\' -> sb.append("\\\\")
                ch == '\n' -> sb.append("\\n")
                ch == '\r' -> sb.append("\\r")
                ch == '\t' -> sb.append("\\t")
                ch.code < 0x20 || ch.code == 0x7f -> sb.append(String.format("\\u%04x", ch.code))
                else -> sb.append(ch)
            }
        }
        return sb.append('"').toString()
    }

    /** 日志里展示配置时把 token 打码。 */
    fun redact(toml: String): String =
        toml.replace(Regex("(?m)^(auth\\.token = ).*$"), "$1\"******\"")
}
