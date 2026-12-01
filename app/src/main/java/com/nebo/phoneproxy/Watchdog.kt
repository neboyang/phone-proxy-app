package com.nebo.phoneproxy

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context

/**
 * 守护任务：每 15 分钟（系统允许的最短周期）检查一次，用户希望开启但服务已被系统杀掉时把它拉起来。
 * 在电池优化白名单里的 App 可以从后台启动前台服务；不在白名单时启动可能被系统拒绝，只记日志。
 */
class Watchdog : JobService() {

    override fun onStartJob(params: JobParameters?): Boolean {
        val prefs = AppConfig.prefs(this)
        if (prefs.getBoolean(AppConfig.K_WANT_RUNNING, false) && !StatusStore.serviceRunning) {
            StatusStore.log("svc", "守护任务：服务未运行，尝试恢复")
            runCatching { ProxyService.start(this) }
                .onFailure { StatusStore.log("svc", "守护任务恢复失败（未加入电池优化白名单？）：${it.message}") }
        }
        return false
    }

    override fun onStopJob(params: JobParameters?): Boolean = false

    companion object {
        private const val JOB_ID = 4202

        fun schedule(ctx: Context) {
            val js = ctx.getSystemService(JobScheduler::class.java) ?: return
            if (js.getPendingJob(JOB_ID) != null) return
            val job = JobInfo.Builder(JOB_ID, ComponentName(ctx, Watchdog::class.java))
                .setPeriodic(15 * 60 * 1000L)
                .setPersisted(true) // 需要 RECEIVE_BOOT_COMPLETED，开机后仍然有效
                .build()
            runCatching { js.schedule(job) }
        }
    }
}
