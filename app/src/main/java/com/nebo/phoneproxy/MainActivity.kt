package com.nebo.phoneproxy

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

/** 主界面：总开关 + 状态页 + 飞行模式换 IP 入口 + 跳转配置 / 关于。 */
class MainActivity : Activity() {

    private lateinit var toggle: Switch
    private lateinit var statusView: TextView
    private lateinit var logView: TextView
    private var updatingToggle = false
    private val listener: () -> Unit = { render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val (scroll, col) = Ui.page(this)

        toggle = Switch(this).apply {
            text = "代理总开关（SOCKS5 + frpc）"
            textSize = 18f
            setPadding(0, Ui.dp(context, 8), 0, Ui.dp(context, 8))
            setOnCheckedChangeListener { _, on -> if (!updatingToggle) onToggle(on) }
        }
        col.addView(toggle)

        col.addView(Ui.title(this, "状态"))
        statusView = Ui.text(this, mono = true, sizeSp = 13f)
        col.addView(statusView)

        col.addView(Ui.title(this, "操作"))
        col.addView(Ui.button(this, "配置（VPS / token / 端口 / SOCKS5 认证）") {
            startActivity(Intent(this, SettingsActivity::class.java))
        })
        col.addView(Ui.button(this, "飞行模式一键换 IP（跳转系统设置）") { openAirplaneMode() })
        col.addView(Ui.button(this, "允许后台运行（忽略电池优化）") { requestIgnoreBatteryOptimizations() })
        col.addView(Ui.button(this, "关于 / 开源许可证") {
            startActivity(Intent(this, AboutActivity::class.java))
        })

        col.addView(Ui.title(this, "最近日志"))
        logView = Ui.text(this, mono = true, sizeSp = 10f)
        col.addView(logView)

        setContentView(scroll)
        maybeRequestNotificationPermission()
    }

    override fun onResume() {
        super.onResume()
        StatusStore.addListener(listener)
        render()
    }

    override fun onPause() {
        StatusStore.removeListener(listener)
        super.onPause()
    }

    private fun onToggle(on: Boolean) {
        if (on) ProxyService.start(this) else ProxyService.stop(this)
    }

    private fun render() {
        updatingToggle = true
        toggle.isChecked = StatusStore.serviceRunning
        updatingToggle = false

        val cfg = AppConfig.load(this)
        val binPresent = FrpcManager.binaryPresent(this)
        val running = StatusStore.serviceRunning
        val sb = StringBuilder()
        sb.appendLine("服务：${if (running) "运行中" else "已停止"}")
        sb.appendLine("SOCKS5 127.0.0.1:${cfg.localSocksPort}：" + when {
            !running -> "未启动"
            StatusStore.socksError != null -> "✗ ${StatusStore.socksError}"
            StatusStore.socksListening -> "✓ 端口可连通（活动连接 ${StatusStore.socksActiveConns}）"
            else -> "… 等待健康检查"
        })
        sb.appendLine("SOCKS5 认证：${if (cfg.socksAuthEnabled) "用户名/密码" else "无（用户名和密码都填才启用）"}")
        sb.appendLine("蜂窝绑定：" + when {
            !running -> "未启动"
            StatusStore.cellularNetwork != null -> "✓ ${StatusStore.cellularNetwork}（重建 ${StatusStore.cellularRebinds} 次）"
            else -> "✗ ${StatusStore.cellularError ?: "等待系统分配蜂窝网络"}"
        })
        sb.appendLine("frpc 二进制：${if (binPresent) "已内置" else "✗ 缺失（见 README：scripts/download-frpc.sh）"}")
        sb.appendLine("frpc 进程：" + when {
            !running -> "未启动"
            StatusStore.frpcAlive -> "✓ 存活（${stateText(StatusStore.frpcState)}）"
            else -> "✗ 未运行（${stateText(StatusStore.frpcState)}）"
        })
        StatusStore.frpcDetail?.let { if (running) sb.appendLine("  └ $it") }
        sb.appendLine("远程映射：${if (AppConfig.isPlaceholder(cfg.serverAddr)) "（VPS 未配置）" else cfg.serverAddr}:${cfg.remotePort} → 本机 SOCKS5")
        sb.appendLine("最近一次断线：${StatusStore.formatTime(StatusStore.lastDisconnectAt)}")
        sb.appendLine("重连次数：${StatusStore.reconnectCount}")
        sb.append("飞行模式：${if (isAirplaneOn()) "开" else "关"}")
        statusView.text = sb.toString()
        logView.text = StatusStore.recentLog().lines().takeLast(40).joinToString("\n")
    }

    private fun stateText(s: StatusStore.FrpcState) = when (s) {
        StatusStore.FrpcState.STOPPED -> "已停止"
        StatusStore.FrpcState.NOT_CONFIGURED -> "✗ 未配置"
        StatusStore.FrpcState.BINARY_MISSING -> "✗ 二进制缺失，未启动"
        StatusStore.FrpcState.STARTING -> "… 启动中"
        StatusStore.FrpcState.RUNNING -> "运行中"
        StatusStore.FrpcState.BACKOFF -> "… 已退出，等待退避重启"
        StatusStore.FrpcState.GAVE_UP -> "✗ 多次重启失败，已停止重试"
    }

    private fun isAirplaneOn(): Boolean =
        Settings.Global.getInt(contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1

    /**
     * 普通应用无法直接切换飞行模式：写 Settings.Global.AIRPLANE_MODE_ON 需要 WRITE_SECURE_SETTINGS
     * （系统/特权权限），且还需发送受保护广播。这里只能跳到系统设置页，由用户手动开→关。
     * 恢复联网后 CellularBinder 会收到新的蜂窝 Network 并自动重建绑定，frpc 随默认网络变化重启。
     */
    private fun openAirplaneMode() {
        Toast.makeText(this, "请打开飞行模式，等几秒再关闭；回到本 App 状态页确认蜂窝重建", Toast.LENGTH_LONG).show()
        val intents = listOf(
            Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS),
            Intent(Settings.ACTION_WIRELESS_SETTINGS),
            Intent(Settings.ACTION_SETTINGS),
        )
        for (i in intents) {
            if (i.resolveActivity(packageManager) != null) {
                startActivity(i)
                return
            }
        }
    }

    private fun requestIgnoreBatteryOptimizations() {
        val pm = getSystemService(PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            Toast.makeText(this, "已在电池优化白名单中；部分国产 ROM 还需在系统设置里允许自启动/后台运行", Toast.LENGTH_LONG).show()
            return
        }
        runCatching {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }.onFailure {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    private fun maybeRequestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }
}
