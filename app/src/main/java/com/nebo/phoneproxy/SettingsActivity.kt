package com.nebo.phoneproxy

import android.app.Activity
import android.os.Bundle
import android.widget.EditText
import android.widget.Toast

/** 配置页：保存到 SharedPreferences；保存后需重开总开关才对 frpc 生效。 */
class SettingsActivity : Activity() {

    private lateinit var serverAddr: EditText
    private lateinit var serverPort: EditText
    private lateinit var token: EditText
    private lateinit var tlsServerName: EditText
    private lateinit var tlsCa: EditText
    private lateinit var remotePort: EditText
    private lateinit var proxyName: EditText
    private lateinit var localPort: EditText
    private lateinit var socksUser: EditText
    private lateinit var socksPass: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val c = AppConfig.load(this)
        val (scroll, col) = Ui.page(this)

        col.addView(Ui.title(this, "frps（新加坡 VPS）"))
        serverAddr = Ui.field(this, col, "VPS 地址（域名或 IP）", c.serverAddr, hint = AppConfig.PLACEHOLDER_SERVER)
        serverPort = Ui.field(this, col, "frps 端口（默认 443，TLS）", c.serverPort.toString(), number = true)
        token = Ui.field(this, col, "auth.token（与 frps.toml 一致）", c.authToken, hint = AppConfig.PLACEHOLDER_TOKEN, password = true)
        tlsServerName = Ui.field(this, col, "TLS serverName（可选，证书里的域名）", c.tlsServerName, hint = "留空则不设置")
        tlsCa = Ui.field(
            this, col, "TLS 信任 CA（可选，PEM；填了才校验 frps 证书，防中间人）", c.tlsCaPem,
            hint = "-----BEGIN CERTIFICATE-----\n…", multiline = true,
        )

        col.addView(Ui.title(this, "远程映射"))
        remotePort = Ui.field(this, col, "远程端口（约定：国内手机 21080，海外手机 21081）", c.remotePort.toString(), number = true)
        proxyName = Ui.field(this, col, "代理名称（可选，同一 frps 上必须唯一）", c.proxyName, hint = "默认 phone-socks5-<远程端口>")

        col.addView(Ui.title(this, "本机 SOCKS5"))
        localPort = Ui.field(this, col, "本地监听端口（只绑 127.0.0.1，默认 1080）", c.localSocksPort.toString(), number = true)
        socksUser = Ui.field(this, col, "用户名（留空 = 无认证）", c.socksUser)
        socksPass = Ui.field(this, col, "密码（用户名和密码都填才启用认证）", c.socksPass, password = true)
        col.addView(Ui.text(this, "提示：远程端口在 VPS 公网可达，强烈建议设置 SOCKS5 用户名密码，并在 VPS 防火墙限制来源 IP。", sizeSp = 12f))

        col.addView(Ui.button(this, "保存") { save() })
        setContentView(scroll)
    }

    private fun port(e: EditText, name: String): Int? {
        val v = e.text.toString().trim().toIntOrNull()
        if (v == null || v !in 1..65535) {
            Toast.makeText(this, "$name 必须是 1-65535", Toast.LENGTH_SHORT).show()
            return null
        }
        return v
    }

    private fun save() {
        val sp = port(serverPort, "frps 端口") ?: return
        val rp = port(remotePort, "远程端口") ?: return
        val lp = port(localPort, "本地端口") ?: return
        if (lp < 1024) {
            Toast.makeText(this, "本地端口需 ≥ 1024（普通应用不能监听特权端口）", Toast.LENGTH_SHORT).show()
            return
        }
        val pem = tlsCa.text.toString().trim()
        if (pem.isNotEmpty() && !pem.contains("BEGIN CERTIFICATE")) {
            Toast.makeText(this, "CA 不是 PEM 格式", Toast.LENGTH_SHORT).show()
            return
        }
        AppConfig.save(
            this,
            AppConfig(
                serverAddr = serverAddr.text.toString(),
                serverPort = sp,
                authToken = token.text.toString(),
                tlsServerName = tlsServerName.text.toString(),
                tlsCaPem = pem,
                remotePort = rp,
                proxyName = proxyName.text.toString(),
                localSocksPort = lp,
                socksUser = socksUser.text.toString(),
                socksPass = socksPass.text.toString(),
            )
        )
        val msg = if (StatusStore.serviceRunning) "已保存。SOCKS5 认证对新连接立即生效；其他改动请关开关后重开" else "已保存"
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        finish()
    }
}
