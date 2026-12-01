package com.nebo.phoneproxy

/**
 * 生成 frpc.toml（frp v0.52+ 的 TOML 格式，字段以 frp v0.72.0 的 conf/frpc_full_example.toml 为准）。
 *
 * 结构：frpc 通过 WSS（443 反代）或 TLS 直连 VPS 上的 frps，把手机本机 127.0.0.1:<SOCKS5 端口>
 * 以 tcp 代理映射到 frps 的 remotePort（国内手机约定 21080，海外手机 21081）。
 */
object FrpcConfig {

    fun render(c: AppConfig, caFilePath: String?, hub: com.nebo.phoneproxy.hub.HubConfig? = null): String = buildString {
        appendLine("# 由 Phone Proxy App 自动生成，每次启动覆盖；请在 App 的配置页修改。")
        appendLine("serverAddr = ${q(c.serverAddr.trim())}")
        appendLine("serverPort = ${c.serverPort}")
        // 登录失败不退出，由 frpc 自己按内部退避重试；进程意外退出再由 App 的监护逻辑重启
        appendLine("loginFailExit = false")
        appendLine()
        appendLine("auth.method = \"token\"")
        appendLine("auth.token = ${q(c.authToken)}")
        if (hub != null) {
            // 多手机节点：服务器的 frps 插件用这两项校验本机身份，并只允许注册分配给本机的通道
            appendLine("metadatas.device_id = ${q(hub.deviceId)}")
            appendLine("metadatas.device_key = ${q(hub.deviceKey)}")
        }
        appendLine()
        if (c.transportProtocol == AppConfig.PROTO_WSS) {
            // WebSocket over TLS 到 VPS 的 443（由 Caddy 等 HTTPS 反代转给只监听 127.0.0.1 的 frps）。
            // 外层 TLS 用系统根证书校验反代的公网证书；不再套 frp 自带的内层 TLS（frps 只在本机回环上收）。
            appendLine("transport.protocol = \"wss\"")
            appendLine("transport.tls.enable = false")
        } else {
            appendLine("transport.protocol = \"tcp\"")
            // v0.50.0 起默认就是 true，这里显式写出：国内 → VPS 这段必须走 TLS
            appendLine("transport.tls.enable = true")
            if (caFilePath != null) {
                // 配了 CA 才校验服务端证书（frps 用自签证书时把自签 CA 填进配置页）
                appendLine("transport.tls.trustedCaFile = ${q(caFilePath)}")
            }
            if (c.tlsServerName.isNotBlank()) {
                appendLine("transport.tls.serverName = ${q(c.tlsServerName.trim())}")
            }
        }
        // frpc 是独立的 Go 进程，默认走系统默认网络（连着 WiFi 时就是 WiFi）。让它经本机 SOCKS5 连 frps：
        // 本机 SOCKS5 的出站全部绑定蜂窝（且会自愈），于是隧道本身也走蜂窝，不受 WiFi/路由器影响。
        appendLine("transport.proxyURL = ${q(localProxyUrl(c))}")
        // 预建 5 条工作连接（frps 默认最多保留 5 条）：高延迟线路上，新用户连接不必再等一次往返去建工作连接
        if (hub != null && !hub.tcpMux) {
            // 每个请求单独一条工作连接（不经 yamux 多路复用）：一条卡住不拖累其他；多预建几条减少新连接等待
            appendLine("transport.tcpMux = false")
            appendLine("transport.poolCount = ${hub.poolCount.coerceIn(1, 20)}")
        } else {
            appendLine("transport.poolCount = 5")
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

    /** socks5://[user:pass@]127.0.0.1:port —— 用户名密码做 URL 百分号编码（Go 的 url.Parse 会解码）。 */
    fun localProxyUrl(c: AppConfig): String {
        val auth = if (c.socksAuthEnabled) "${enc(c.socksUser)}:${enc(c.socksPass)}@" else ""
        return "socks5://${auth}127.0.0.1:${c.localSocksPort}"
    }

    private fun enc(v: String): String =
        java.net.URLEncoder.encode(v, "UTF-8").replace("+", "%20")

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
            .replace(Regex("(socks5://[^:@\"]*:)[^@\"]*@"), "$1******@")
}
