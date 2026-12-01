package com.nebo.phoneproxy

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.provider.Settings
import com.nebo.phoneproxy.helper.HelperClient
import rikka.shizuku.Shizuku
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 在 App 内直接切换飞行模式。
 *
 * 背景：切换飞行模式需要 NETWORK_AIRPLANE_MODE / NETWORK_SETTINGS（signature 级权限），普通 App
 * 拿不到；只写 Settings.Global.AIRPLANE_MODE_ON 不会真正关掉射频（已在 EMUI/Android 12 真机验证）。
 * 所以只能借一个有权限的身份执行 `cmd connectivity airplane-mode enable|disable`：
 *  1. Shizuku（免 root，shell 身份）——优先；
 *  2. root（su）。
 * 两者都没有时 [backend] 为 NONE，界面引导用户授权或退回到跳转系统设置。
 */
object AirplaneController {

    /** HELPER：内置特权助手（推荐，原理同 Shizuku，无需另装 App）；ROOT：有 su，首次使用时用 root 拉起助手。 */
    enum class Backend { HELPER, SHIZUKU, ROOT, NONE }

    const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
    private const val REQ_SHIZUKU = 4201

    @Volatile private var shell: IShellService? = null
    @Volatile private var bindLatch: CountDownLatch? = null

    private val permissionListener = Shizuku.OnRequestPermissionResultListener { code, _ ->
        if (code == REQ_SHIZUKU) StatusStore.changed()
    }
    private val binderListener = Shizuku.OnBinderReceivedListener { StatusStore.changed() }
    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        shell = null
        StatusStore.changed()
    }

    @Volatile private var inited = false

    /** 幂等：Activity 重建时重复调用不会重复注册监听。 */
    @Synchronized
    fun init() {
        if (inited) return
        inited = true
        Shizuku.addRequestPermissionResultListener(permissionListener)
        Shizuku.addBinderReceivedListenerSticky(binderListener)
        Shizuku.addBinderDeadListener(binderDeadListener)
    }

    fun shizukuInstalled(ctx: Context): Boolean = try {
        ctx.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0); true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    fun shizukuRunning(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    fun shizukuGranted(): Boolean = shizukuRunning() && !Shizuku.isPreV11() &&
        runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)

    fun requestShizukuPermission() {
        if (shizukuRunning() && !shizukuGranted()) runCatching { Shizuku.requestPermission(REQ_SHIZUKU) }
    }

    /** 只看 su 是否存在（被动检测，不触发 root 授权弹窗）；真正能否拿到 root 在执行时才知道。 */
    fun rootPresent(): Boolean =
        listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su", "/debug_ramdisk/su")
            .any { File(it).exists() }

    fun backend(): Backend = when {
        HelperClient.state == HelperClient.State.RUNNING || HelperClient.state == HelperClient.State.OUTDATED -> Backend.HELPER
        shizukuGranted() -> Backend.SHIZUKU
        rootPresent() -> Backend.ROOT
        else -> Backend.NONE
    }

    fun isAirplaneOn(ctx: Context): Boolean =
        Settings.Global.getInt(ctx.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1

    /**
     * 切换飞行模式（阻塞，必须在后台线程调用）。失败抛异常，消息可直接展示给用户。
     * 先用 Android 11+ 的 `cmd connectivity airplane-mode`，不支持时退回到
     * “写设置 + 发系统广播”（shell/root 身份下都可以发这个受保护广播）。
     */
    fun setAirplane(ctx: Context, on: Boolean) {
        val b = ensureHelper(ctx)
        if (b == Backend.NONE) throw IllegalStateException("尚未激活换 IP 功能（见 设置 → 换 IP 授权）")
        if (b == Backend.HELPER) {
            HelperClient.require(ctx, "AIRPLANE ${if (on) 1 else 0}")
            StatusStore.log("air", "飞行模式已${if (on) "开启" else "关闭"}（内置助手）")
            return
        }
        val primary = "cmd connectivity airplane-mode ${if (on) "enable" else "disable"}"
        val fallback = "settings put global airplane_mode_on ${if (on) 1 else 0} && " +
            "am broadcast -a android.intent.action.AIRPLANE_MODE --ez state $on"
        var (code, out) = run(ctx, b, primary)
        if (code != 0 || out.contains("Unknown", ignoreCase = true) || out.contains("Error", ignoreCase = true)) {
            StatusStore.log("air", "cmd 方式失败（$code ${out.take(80)}），改用设置+广播")
            val r = run(ctx, b, fallback)
            code = r.first; out = r.second
        }
        if (code != 0) throw IllegalStateException("${if (on) "开启" else "关闭"}飞行模式失败：${out.take(120).ifBlank { "退出码 $code" }}")
        StatusStore.log("air", "飞行模式已${if (on) "开启" else "关闭"}（${b.name.lowercase()}）")
    }

    /**
     * 打开开发者选项里的「始终开启移动数据网络」。关闭时 EMUI 在连着 WiFi 的情况下会每隔几十秒收回
     * 应用对蜂窝网络的使用权，代理只能不停重新申请，出口 IP 随之频繁变化（真机实测）。阻塞调用。
     */
    fun enableMobileDataAlwaysOn(ctx: Context) {
        val b = ensureHelper(ctx)
        if (b == Backend.NONE) throw IllegalStateException("尚未激活（见 设置 → 换 IP 授权）")
        if (b == Backend.HELPER) {
            HelperClient.require(ctx, "DATA_ALWAYS_ON")
            StatusStore.log("cell", "已开启「始终开启移动数据网络」")
            return
        }
        val (code, out) = run(ctx, b, "settings put global $KEY_MOBILE_DATA_ALWAYS_ON 1")
        if (code != 0) throw IllegalStateException("设置失败：${out.take(120).ifBlank { "退出码 $code" }}")
        StatusStore.log("cell", "已开启「始终开启移动数据网络」")
    }

    /** 读取该开关；读不到（个别 ROM 限制读取隐藏设置）时返回 null。 */
    fun mobileDataAlwaysOn(ctx: Context): Boolean? =
        runCatching { Settings.Global.getInt(ctx.contentResolver, KEY_MOBILE_DATA_ALWAYS_ON) == 1 }.getOrNull()

    private const val KEY_MOBILE_DATA_ALWAYS_ON = "mobile_data_always_on"

    /** 有 root 而助手没跑时，先用 root 拉起助手，之后统一走助手。阻塞调用。 */
    private fun ensureHelper(ctx: Context): Backend {
        val b = backend()
        if (b == Backend.ROOT && HelperClient.startWithRoot(ctx)) return Backend.HELPER
        return b
    }

    private fun run(ctx: Context, b: Backend, cmd: String): Pair<Int, String> {
        val raw = when (b) {
            Backend.SHIZUKU -> shellService(ctx).exec(cmd)
            Backend.ROOT -> ShellService.runShell(cmd, "su", "-c")
            Backend.HELPER, Backend.NONE -> "1\n未授权"
        }
        val code = raw.substringBefore('\n').trim().toIntOrNull() ?: 1
        return code to raw.substringAfter('\n', "").trim()
    }

    /** 绑定（或复用）运行在 shell 身份进程里的 [ShellService]。 */
    private fun shellService(ctx: Context): IShellService {
        shell?.let { if (it.asBinder().pingBinder()) return it }
        val latch = CountDownLatch(1)
        bindLatch = latch
        val args = Shizuku.UserServiceArgs(ComponentName(ctx.packageName, ShellService::class.java.name))
            .daemon(false)
            .processNameSuffix("shell")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
        Shizuku.bindUserService(args, connection)
        if (!latch.await(8, TimeUnit.SECONDS)) throw IllegalStateException("Shizuku 服务启动超时")
        return shell ?: throw IllegalStateException("Shizuku 服务不可用")
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if (binder != null && binder.pingBinder()) shell = IShellService.Stub.asInterface(binder)
            bindLatch?.countDown()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            shell = null
        }
    }
}
