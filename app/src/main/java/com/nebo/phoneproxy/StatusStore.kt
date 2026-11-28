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
    @Volatile var socksListening = false
    @Volatile var socksError: String? = null
    @Volatile var socksActiveConns = 0

    @Volatile var cellularNetwork: String? = null
    @Volatile var cellularError: String? = null
    @Volatile var cellularRebinds = 0

    @Volatile var frpcState = FrpcState.STOPPED
    @Volatile var frpcDetail: String? = null
    @Volatile var frpcAlive = false
    @Volatile var frpcBinaryPath: String? = null
    @Volatile var lastDisconnectAt: Long = 0
    @Volatile var reconnectCount = 0

    private const val LOG_LINES = 200
    private val log = ArrayDeque<String>()
    private val listeners = CopyOnWriteArraySet<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    private val timeFmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)

    fun log(tag: String, msg: String) {
        android.util.Log.i("PhoneProxy/$tag", msg)
        val line = "${timeFmt.format(Date())} [$tag] $msg"
        synchronized(log) {
            log.addLast(line)
            while (log.size > LOG_LINES) log.removeFirst()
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
    }

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }

    fun changed() {
        main.post { listeners.forEach { it() } }
    }
}
