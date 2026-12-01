package com.nebo.phoneproxy.update

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.nebo.phoneproxy.MainActivity
import com.nebo.phoneproxy.R

/** 应用内更新的通知栏提示：下载进度条 → 下载完成（点击安装）/ 下载失败（点击重试）。 */
object UpdateNotifier {
    private const val CHANNEL_ID = "update"
    private const val NOTIFY_ID = 7301
    const val ACTION_UPDATE = "com.nebo.phoneproxy.action.UPDATE"

    private fun nm(ctx: Context) = ctx.getSystemService(NotificationManager::class.java)

    private fun ensureChannel(ctx: Context) {
        val nm = nm(ctx)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "应用更新", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "下载新版本的进度与结果"
                    setShowBadge(false)
                }
            )
        }
    }

    /** 点通知回到 App 并执行“更新”动作（下载完成→安装；失败→重试）。 */
    private fun openAction(ctx: Context): PendingIntent {
        val i = Intent(ctx, MainActivity::class.java).setAction(ACTION_UPDATE)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(ctx, NOTIFY_ID, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun base(ctx: Context, title: String): Notification.Builder {
        ensureChannel(ctx)
        return Notification.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_proxy)
            .setContentTitle(title)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAction(ctx))
    }

    fun progress(ctx: Context, version: String, percent: Int, done: Long, total: Long) {
        val text = if (total > 0) "%.1f / %.1f MB".format(done / 1048576f, total / 1048576f) else "正在下载…"
        val n = base(ctx, "正在下载新版本 $version")
            .setContentText(text)
            .setSubText("$percent%")
            .setProgress(100, percent, total <= 0)
            .setOngoing(true)
            .build()
        runCatching { nm(ctx).notify(NOTIFY_ID, n) }
    }

    fun ready(ctx: Context, version: String) {
        val n = base(ctx, "新版本 $version 已下载")
            .setContentText("已校验，点击安装")
            .setAutoCancel(true)
            .build()
        runCatching { nm(ctx).notify(NOTIFY_ID, n) }
    }

    fun failed(ctx: Context, message: String) {
        val n = base(ctx, "新版本下载失败")
            .setContentText("$message · 点击重试")
            .setAutoCancel(true)
            .build()
        runCatching { nm(ctx).notify(NOTIFY_ID, n) }
    }

    fun cancel(ctx: Context) = runCatching { nm(ctx).cancel(NOTIFY_ID) }
}
