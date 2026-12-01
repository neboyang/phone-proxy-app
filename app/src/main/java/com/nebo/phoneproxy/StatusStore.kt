package com.nebo.phoneproxy

import android.os.Handler
import android.os.Looper
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet

/**
 * 进程内的运行状态快照。服务写、界面读；变化时在主线程通知监听者。
 * 不持久化：进程被杀后状态从头开始。
 */
object StatusStore {

    enum class FrpcState { STOPPED, NOT_CONFIGURED, BINARY_MISSING, STARTING, RUNNING, BACKOFF, GAVE_UP }

    @Volatile var serviceRunning = false
    @Volatile var serviceStartedAt = 0L

    /** 用户流量（不含隧道自身）：累计字节与最近 1 秒的速率。 */
    @Volatile var trafficUp = 0L
    @Volatile var trafficDown = 0L
    @Volatile var rateUp = 0L
    @Volatile var rateDown = 0L
    @Volatile var socksListening = false
    @Volatile var socksError: String? = null
    @Volatile var socksActiveConns = 0

    @Volatile var cellularNetwork: String? = null
    @Volatile var cellularError: String? = null
    @Volatile var cellularRebinds = 0
    /** 蜂窝网络或其地址每变化一次加 1；服务据此重新查询出口 IP。 */
    @Volatile var cellularLinkGen = 0

    @Volatile var frpcState = FrpcState.STOPPED
    @Volatile var frpcDetail: String? = null
    @Volatile var frpcAlive = false
    /** 隧道可用：frpc 已登录且远程端口注册成功。 */
    @Volatile var tunnelUp = false
    @Volatile var frpcBinaryPath: String? = null
    @Volatile var lastDisconnectAt: Long = 0
    @Volatile var reconnectCount = 0

    /** 蜂窝出口公网 IP（经蜂窝网络访问 IP 查询服务得到）。 */
    @Volatile var egressIp: String? = null
    @Volatile var egressPlace: String? = null
    @Volatile var egressCheckedAt: Long = 0
    @Volatile var egressProbing = false
    @Volatile var egressError: String? = null

    /** 多手机节点：最近一次心跳成功时间、最近错误。 */
    @Volatile var hubLastBeatAt = 0L
    @Volatile var hubError: String? = null

    /** 一键换 IP 的进度（见 IpRotator）。 */
    @Volatile var rotation: IpRotator.State = IpRotator.State.Idle

    private const val LOG_LINES = 200
    private val log = ArrayDeque<String>()
    private val listeners = CopyOnWriteArraySet<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    private val timeFmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)

    /** 日志文件：App 外部私有目录（adb 可拉取、可导出排查），超过 512KB 轮转一份。 */
    @Volatile private var logFile: java.io.File? = null
    private const val LOG_FILE_MAX = 512 * 1024L

    fun attach(ctx: android.content.Context) {
        if (logFile != null) return
        val dir = java.io.File(ctx.applicationContext.getExternalFilesDir(null) ?: ctx.filesDir, "logs").apply { mkdirs() }
        logFile = java.io.File(dir, "phoneproxy.log")
    }

    fun log(tag: String, msg: String) {
        android.util.Log.i("PhoneProxy/$tag", msg)
        val line = "${timeFmt.format(Date())} [$tag] $msg"
        synchronized(log) {
            log.addLast(line)
            while (log.size > LOG_LINES) log.removeFirst()
            logFile?.let { f ->
                runCatching {
                    if (f.length() > LOG_FILE_MAX) f.renameTo(java.io.File(f.parentFile, "phoneproxy.1.log"))
                    f.appendText(line + "\n")
                }
            }
        }
        changed()
    }

    fun recentLog(): String = synchronized(log) { log.joinToString("\n") }

    fun formatTime(ms: Long): String = if (ms == 0L) "无" else timeFmt.format(Date(ms))

    fun resetForStart() {
        socksError = null
        cellularError = null
        cellularRebinds = 0
        frpcDetail = null
        lastDisconnectAt = 0
        reconnectCount = 0
        egressError = null
    }

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }

    fun changed() {
        main.post { listeners.forEach { it() } }
    }
}
