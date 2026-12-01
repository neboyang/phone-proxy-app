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
import android.graphics.drawable.Icon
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
    private var hubBeat: com.nebo.phoneproxy.hub.HubHeartbeat? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var defaultNetCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var config: AppConfig? = null
    private var probedLinkGen = -1

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        StatusStore.attach(this)
        workerThread = HandlerThread("proxy-service").apply { start() }
        worker = Handler(workerThread.looper)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_ROTATE) {
            // 通知栏“换 IP”按钮
            if (StatusStore.serviceRunning) IpRotator.rotate(this)
            return START_STICKY
        }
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
        startForegroundCompat(buildNotification())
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
        StatusStore.serviceStartedAt = System.currentTimeMillis()
        StatusStore.log("svc", "服务启动")
        Watchdog.schedule(this)

        wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PhoneProxy::service")
            .apply { setReferenceCounted(false); acquire() }

        val cell = CellularBinder(this) { onStateChanged() }
        cellular = cell
        CellularBinder.active = cell
        cell.start()

        startSocks(cfg, cell)

        val f = FrpcManager(this)
        frpc = f
        val joined = com.nebo.phoneproxy.hub.HubConfig.load(this) != null
        if (joined && !com.nebo.phoneproxy.hub.HubConfig.isEnabled(this)) {
            StatusStore.log("hub", "本机已被管理员停用，暂不连接隧道（恢复后自动连接）")
        } else {
            f.start(cfg)
        }
        if (joined) {
            hubBeat = com.nebo.phoneproxy.hub.HubHeartbeat(
                this,
                onEnabledChanged = { on -> worker.post { if (on) frpc?.start(AppConfig.load(this)) else frpc?.stop() } },
                onRestart = { worker.post { restartAll() } },
                onTunnelConfigChanged = { worker.post { frpc?.stop(); frpc?.start(AppConfig.load(this)) } },
            ).also { it.start() }
        }

        watchDefaultNetwork()
        // 第一次健康检查尽快做，状态页不用干等 10 秒才显示 SOCKS5 正常
        worker.postDelayed(healthCheck, FIRST_HEALTH_DELAY_MS)
        worker.post(trafficSampler)
        onStateChanged()
    }

    /** 远程“重启”指令：整套重启（重新读取配置）。 */
    private fun restartAll() {
        stopEverything()
        startEverything()
    }

    private fun startSocks(cfg: AppConfig, cell: CellularBinder) {
        val s = Socks5Server(
            bindHost = "127.0.0.1",
            port = cfg.localSocksPort,
            egress = cell,
            // 每次握手都读最新配置（SharedPreferences 有内存缓存），改认证对新连接立即生效
            credentials = { AppConfig.load(this).let { if (it.socksAuthEnabled) it.socksUser to it.socksPass else null } },
            logger = { StatusStore.log("socks", it) },
            // frpc 经本代理连 frps 的那条隧道连接不算用户流量
            isInternal = { host, port -> host.equals(cfg.serverAddr.trim(), ignoreCase = true) && port == cfg.serverPort },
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
        hubBeat?.stop(); hubBeat = null
        frpc?.stop(); frpc = null
        socks?.stop(); socks = null
        cellular?.stop(); cellular = null
        CellularBinder.active = null
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        if (StatusStore.serviceRunning) StatusStore.log("svc", "服务已停止")
        StatusStore.serviceRunning = false
        StatusStore.serviceStartedAt = 0
        StatusStore.rateUp = 0
        StatusStore.rateDown = 0
        StatusStore.tunnelUp = false
        StatusStore.socksListening = false
        StatusStore.socksActiveConns = 0
        StatusStore.changed()
    }

    /**
     * 只记录默认网络（WiFi ↔ 蜂窝）切换。v0.1 在这里重启 frpc（当时 frpc 走默认网络）；
     * v0.2 起 frpc 经本机 SOCKS5 走蜂窝，默认网络切换与隧道无关。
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
                        // 不再重启 frpc：frpc 经本机 SOCKS5（出站绑定蜂窝）连 frps，默认网络（WiFi↔蜂窝）切换不影响隧道，
                        // 重启只会制造无谓的断线。蜂窝网络本身变化时 frpc 的连接会断开并自行重连。
                        StatusStore.log("net", "默认网络切换为 $network（隧道走蜂窝，不受影响）")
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
            // 蜂窝网络可能被系统悄悄收回（不回调 onLost）：主动探测，坏了就重新申请，别等用户连接失败
            cellular?.let { c -> if (c.current != null && !c.usable()) c.renew("健康检查：无法绑定") }
            // frpc 卡在“连接服务器”超过 45 秒：强制重启（它经 SOCKS5 拨号时自身超时不生效）
            frpc?.let { f ->
                val since = f.connectingSince
                if (since > 0 && System.currentTimeMillis() - since > FRPC_CONNECT_STUCK_MS) {
                    StatusStore.log("frpc", "连接服务器超过 ${FRPC_CONNECT_STUCK_MS / 1000} 秒仍未成功，重启 frpc")
                    f.restartNow("连接超时")
                }
            }
            // 运营商可能悄悄换地址而不触发任何网络回调：每 5 分钟复查一次出口 IP
            if (cellular?.current != null && System.currentTimeMillis() - StatusStore.egressCheckedAt > EGRESS_RECHECK_MS) {
                EgressProbe.refresh(this@ProxyService)
            }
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
        // 蜂窝网络（或其地址）变了 → 重新查询出口 IP；延迟一下等新链路的 DNS/路由就绪
        val gen = StatusStore.cellularLinkGen
        if (cellular?.current != null && gen != probedLinkGen) {
            probedLinkGen = gen
            EgressProbe.refresh(this, delayMs = 1_500)
        }
        StatusStore.changed()
        updateNotification()
    }

    /** 每秒采样一次用户流量，算出实时速率（界面每秒刷新，通知栏不跟着跳）。 */
    private var lastUp = 0L
    private var lastDown = 0L
    private val trafficSampler = object : Runnable {
        override fun run() {
            val s = socks
            val up = s?.totalUp ?: 0L
            val down = s?.totalDown ?: 0L
            StatusStore.rateUp = (up - lastUp).coerceAtLeast(0)
            StatusStore.rateDown = (down - lastDown).coerceAtLeast(0)
            lastUp = up; lastDown = down
            StatusStore.trafficUp = up
            StatusStore.trafficDown = down
            StatusStore.socksActiveConns = s?.activeConnections ?: 0
            StatusStore.changed()
            updateNotification()
            if (StatusStore.serviceRunning) worker.postDelayed(this, 1_000)
        }
    }

    private var lastNotificationKey = ""
    private var alertedGaveUp = false
    @Volatile private var notificationKey = ""

    /** 内容没变就不重发通知（避免每秒刷新造成的闪烁与耗电）。 */
    private fun updateNotification() {
        if (!StatusStore.serviceRunning) return
        val n = buildNotification()
        if (notificationKey != lastNotificationKey) {
            lastNotificationKey = notificationKey
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, n)
        }
        // 隧道多次重启失败：单独发一条可提醒的通知（只发一次，恢复后重置）
        val gaveUp = StatusStore.frpcState == StatusStore.FrpcState.GAVE_UP
        if (gaveUp && !alertedGaveUp) {
            alertedGaveUp = true
            postAlert("隧道已停止重试", "连续多次连接服务器失败。请检查网络或配置后，在 App 中重新开启代理。")
        } else if (!gaveUp) alertedGaveUp = false
    }

    /**
     * 常驻通知（统一样式）：品牌色强调；标题 = 当前状态；正文 = 出口 IP 与隧道状态；副文本 = 连接数；
     * 展开后列出各环节与远程入口；运行计时；操作“换 IP”“停止”。换 IP 进行中显示步骤进度条。
     */
    private fun buildNotification(): Notification {
        ensureChannels()
        val cfg = config ?: AppConfig.load(this)
        val configured = cfg.frpcMissingFields().isEmpty()
        val cellOk = cellular?.current != null
        val socksOk = StatusStore.socksListening || socks?.isRunning == true
        val tunnelUp = StatusStore.tunnelUp
        val rot = StatusStore.rotation
        val ip = StatusStore.egressIp

        val title: String
        val text: String
        when {
            !StatusStore.serviceRunning -> { title = "正在启动"; text = "正在申请蜂窝网络并启动 SOCKS5" }
            rot is IpRotator.State.Running -> {
                title = "正在更换出口 IP"
                text = "第 ${rot.step.ordinal + 1}/${IpRotator.Step.values().size} 步 · ${rot.step.label}"
            }
            !cellOk -> { title = "等待蜂窝网络"; text = StatusStore.cellularError ?: "正在申请移动数据网络" }
            !configured -> { title = "仅本机可用"; text = listOfNotNull(ip?.let { "出口 $it" }, "隧道未配置").joinToString(" · ") }
            tunnelUp -> { title = "代理运行中"; text = listOfNotNull(ip?.let { "出口 $it" }, "隧道已连接").joinToString(" · ") }
            else -> { title = "隧道连接中"; text = listOfNotNull(ip?.let { "出口 $it" }, "正在连接服务器").joinToString(" · ") }
        }
        fun mark(ok: Boolean) = if (ok) "正常" else "异常"
        val detail = buildString {
            appendLine(text)
            append("蜂窝 ${mark(cellOk)} · SOCKS5 ${mark(socksOk)} · 隧道 ")
            appendLine(if (!configured) "未配置" else if (tunnelUp) "已连接" else "连接中")
            if (configured) append("远程入口 ${cfg.serverAddr.trim()}:${cfg.remotePort}")
        }.trim()
        val conns = StatusStore.socksActiveConns
        val canRotate = StatusStore.serviceRunning && rot !is IpRotator.State.Running &&
            AirplaneController.backend() != AirplaneController.Backend.NONE

        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, ProxyService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        val b = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_proxy)
            .setColor(getColor(R.color.brand))
            .setContentTitle(title)
            .setContentText(text)
            .setSubText(if (conns > 0) "$conns 个连接" else null)
            .setStyle(Notification.BigTextStyle().bigText(detail))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
        if (StatusStore.serviceStartedAt > 0) {
            b.setWhen(StatusStore.serviceStartedAt).setShowWhen(true).setUsesChronometer(true)
        }
        if (rot is IpRotator.State.Running) {
            b.setProgress(IpRotator.Step.values().size, rot.step.ordinal + 1, false)
        }
        if (canRotate) {
            val rotate = PendingIntent.getService(
                this, 2, Intent(this, ProxyService::class.java).setAction(ACTION_ROTATE), PendingIntent.FLAG_IMMUTABLE
            )
            b.addAction(Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_action_rotate), "换 IP", rotate).build())
        }
        b.addAction(Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_action_stop), "停止", stop).build())
        notificationKey = listOf(title, text, detail, conns, canRotate).joinToString("|")
        return b.build()
    }

    private fun ensureChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW).apply {
                    description = "代理运行状态、出口 IP 与快捷操作"
                    setShowBadge(false)
                }
            )
        }
        if (nm.getNotificationChannel(ALERT_CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(ALERT_CHANNEL_ID, getString(R.string.alert_channel_name), NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "隧道停止重试等需要处理的问题"
                }
            )
        }
    }

    private fun postAlert(title: String, text: String) {
        ensureChannels()
        val open = PendingIntent.getActivity(this, 3, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, ALERT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_proxy)
            .setColor(getColor(R.color.brand))
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_ERROR)
            .build()
        getSystemService(NotificationManager::class.java).notify(ALERT_NOTIFICATION_ID, n)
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
        const val ACTION_ROTATE = "com.nebo.phoneproxy.ROTATE"
        private const val ALERT_CHANNEL_ID = "alerts"
        private const val ALERT_NOTIFICATION_ID = 2
        private const val CHANNEL_ID = "proxy"
        private const val NOTIFICATION_ID = 1
        private const val HEALTH_INTERVAL_MS = 10_000L
        private const val FIRST_HEALTH_DELAY_MS = 1_000L
        private const val EGRESS_RECHECK_MS = 5 * 60_000L
        private const val FRPC_CONNECT_STUCK_MS = 45_000L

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
