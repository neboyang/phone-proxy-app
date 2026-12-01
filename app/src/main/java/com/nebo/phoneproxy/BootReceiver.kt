package com.nebo.phoneproxy

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.nebo.phoneproxy.helper.HelperClient

/**
 * 开机 / App 升级后自动恢复：用户上次是开启状态（且没关“开机自启”）就重新拉起代理服务。
 * BOOT_COMPLETED 属于后台启动前台服务的豁免场景。已 root 的手机顺带用 root 拉起换 IP 助手。
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED &&
            action != "android.intent.action.QUICKBOOT_POWERON" && action != "com.htc.intent.action.QUICKBOOT_POWERON"
        ) return
        StatusStore.attach(context)
        val prefs = AppConfig.prefs(context)
        Watchdog.schedule(context)
        if (prefs.getBoolean(AppConfig.K_WANT_RUNNING, false) && prefs.getBoolean(AppConfig.K_AUTO_START, true)) {
            StatusStore.log("svc", if (action == Intent.ACTION_MY_PACKAGE_REPLACED) "App 已升级，自动恢复代理" else "开机自动启动代理")
            runCatching { ProxyService.start(context) }
                .onFailure { StatusStore.log("svc", "自动启动失败：${it.message}") }
        }
        if (action != Intent.ACTION_MY_PACKAGE_REPLACED && AirplaneController.rootPresent()) {
            val pending = goAsync()
            Thread {
                try { HelperClient.startWithRoot(context) } finally { pending.finish() }
            }.start()
        }
    }
}
