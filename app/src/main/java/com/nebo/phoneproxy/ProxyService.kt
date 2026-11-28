package com.nebo.phoneproxy

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import java.net.InetSocketAddress
import java.net.Socket

/**
 * 前台服务：一个开关同时管理
 *  (a) SOCKS5 监听 127.0.0.1:<本地端口>，出站全部绑定蜂窝网络；
 *  (b) frpc 子进程，把本地 SOCKS5 映射到 VPS 上的 frps 远程端口。
 */
class ProxyService : Service() {

    private lateinit var worker: Handler
    private lateinit var workerThread: HandlerThread
    private var cellular: CellularBinder? = null
    private var socks: Socks5Server? = null
    private var frpc: FrpcManager? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var defaultNetCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var config: AppConfig? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        workerThread = HandlerThread("proxy-service").apply { start() }
        worker = Handler(workerThread.looper)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            AppConfig.prefs(this).edit().putBoolean(AppConfig.K_WANT_RUNNING, false).apply()
            stopEverything()
            stopForegroundCompat()
            stopSelf()
            return START_NOT_STICKY
        }
        // intent == null：系统在进程被杀后重建服务（START_STICKY），仅当用户上次是开启状态才恢复
        if (intent == null && !AppConfig.prefs(this).getBoolean(AppConfig.K_WANT_RUNNING, false)) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForegroundCompat(buildNotification("正在启动…"))
        if (!StatusStore.serviceRunning) worker.post { startEverything() }
        return START_STICKY
    }

    override fun onDestroy() {
        stopEverything()
        workerThread.quitSafely()
        super.onDestroy()
    }

    private fun startEverything() {
        if (StatusStore.serviceRunning) return
        val cfg = AppConfig.load(this)
        config = cfg
        StatusStore.resetForStart()
        StatusStore.serviceRunning = true
        StatusStore.log("svc", "服务启动")

        wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PhoneProxy::service")
            .apply { setReferenceCounted(false); acquire() }

        val cell = CellularBinder(this) { onStateChanged() }
        cellular = cell
        cell.start()

        startSocks(cfg, cell)

        val f = FrpcManager(this)
        frpc = f
        f.start(cfg)

        watchDefaultNetwork()
        worker.postDelayed(healthCheck, HEALTH_INTERVAL_MS)
        onStateChanged()
    }

    private fun startSocks(cfg: AppConfig, cell: CellularBinder) {
        val s = Socks5Server(
            bindHost = "127.0.0.1",
            port = cfg.localSocksPort,
            egress = cell,
            // 每次握手都读最新配置（SharedPreferences 有内存缓存），改认证对新连接立即生效
            credentials = { AppConfig.load(this).let { if (it.socksAuthEnabled) it.socksUser to it.socksPass else null } },
            logger = { StatusStore.log("socks", it) },
        )
        try {
            s.start()
            socks = s
            StatusStore.socksError = null
        } catch (e: Exception) {
            socks = null
            StatusStore.socksError = "监听 127.0.0.1:${cfg.localSocksPort} 失败：${e.message}"
            StatusStore.log("socks", StatusStore.socksError!!)
        }
    }

    private fun stopEverything() {
        worker.removeCallbacksAndMessages(null)
        defaultNetCallback?.let {
            runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) }
        }
        defaultNetCallback = null
        frpc?.stop(); frpc = null
        socks?.stop(); socks = null
        cellular?.stop(); cellular = null
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        if (StatusStore.serviceRunning) StatusStore.log("svc", "服务已停止")
        StatusStore.serviceRunning = false
        StatusStore.socksListening = false
        StatusStore.socksActiveConns = 0
        StatusStore.changed()
    }

    /**
     * 默认网络（WiFi ↔ 蜂窝）切换时立即重启 frpc：frpc 到 frps 的控制连接走系统默认网络，
     * 旧连接在切换后会变成“死连接”，等心跳超时太慢。SOCKS5 出站的蜂窝绑定由 CellularBinder 处理。
     */
    private fun watchDefaultNetwork() {
        val cm = getSystemService(ConnectivityManager::class.java)
        var last: Network? = null
        var first = true
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                worker.post {
                    val changed = !first && network != last
                    first = false
                    last = network
                    if (changed) {
                        StatusStore.log("net", "默认网络切换为 $network")
                        frpc?.restartNow("默认网络切换")
                    }
                }
            }
        }
        defaultNetCallback = cb
        runCatching { cm.registerDefaultNetworkCallback(cb) }
            .onFailure { StatusStore.log("net", "注册默认网络监听失败：$it") }
    }

    private val healthCheck = object : Runnable {
        override fun run() {
            val cfg = config ?: return
            val listening = probe(cfg.localSocksPort)
            StatusStore.socksListening = listening
            StatusStore.socksActiveConns = socks?.activeConnections ?: 0
            if (!listening && StatusStore.serviceRunning) {
                StatusStore.log("socks", "健康检查：本地端口不可连，重启 SOCKS5 监听")
                socks?.stop()
                cellular?.let { startSocks(cfg, it) }
                StatusStore.socksListening = probe(cfg.localSocksPort)
            }
            onStateChanged()
            worker.postDelayed(this, HEALTH_INTERVAL_MS)
        }
    }

    private fun probe(port: Int): Boolean = try {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 800); true }
    } catch (_: Exception) {
        false
    }

    private fun onStateChanged() {
        StatusStore.changed()
        val socksTxt = if (StatusStore.socksListening || socks?.isRunning == true) "SOCKS5 ✓" else "SOCKS5 ✗"
        val cellTxt = if (cellular?.current != null) "蜂窝 ✓" else "蜂窝 ✗"
        val frpcTxt = when (StatusStore.frpcState) {
            StatusStore.FrpcState.RUNNING -> if (frpc?.isAlive == true) "frpc ✓" else "frpc …"
            StatusStore.FrpcState.NOT_CONFIGURED -> "frpc 未配置"
            StatusStore.FrpcState.BINARY_MISSING -> "frpc 缺失"
            StatusStore.FrpcState.BACKOFF -> "frpc 重连中"
            StatusStore.FrpcState.GAVE_UP -> "frpc 已放弃"
            else -> "frpc …"
        }
        val nm = getSystemService(NotificationManager::class.java)
        if (StatusStore.serviceRunning) nm.notify(NOTIFICATION_ID, buildNotification("$socksTxt · $cellTxt · $frpcTxt"))
    }

    private fun buildNotification(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW)
            )
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, ProxyService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_proxy)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "停止", stop).build())
            .build()
    }

    private fun startForegroundCompat(n: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else {
            startForeground(NOTIFICATION_ID, n)
        }
    }

    private fun stopForegroundCompat() {
        stopForeground(Service.STOP_FOREGROUND_REMOVE)
    }

    companion object {
        const val ACTION_START = "com.nebo.phoneproxy.START"
        const val ACTION_STOP = "com.nebo.phoneproxy.STOP"
        private const val CHANNEL_ID = "proxy"
        private const val NOTIFICATION_ID = 1
        private const val HEALTH_INTERVAL_MS = 10_000L

        fun start(ctx: Context) {
            AppConfig.prefs(ctx).edit().putBoolean(AppConfig.K_WANT_RUNNING, true).apply()
            ctx.startForegroundService(Intent(ctx, ProxyService::class.java).setAction(ACTION_START))
        }

        fun stop(ctx: Context) {
            AppConfig.prefs(ctx).edit().putBoolean(AppConfig.K_WANT_RUNNING, false).apply()
            ctx.startService(Intent(ctx, ProxyService::class.java).setAction(ACTION_STOP))
        }
    }
}
