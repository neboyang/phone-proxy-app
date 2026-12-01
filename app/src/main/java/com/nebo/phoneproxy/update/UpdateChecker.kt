package com.nebo.phoneproxy.update

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.nebo.phoneproxy.BuildConfig
import com.nebo.phoneproxy.StatusStore
import com.nebo.phoneproxy.hub.HubConfig
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * 新版本检测：查询服务器 /api/public/version（已加入服务器时查所加入的那台，否则查默认服务器），
 * 版本号比本机新时在首页提示；用户点“更新”后在 App 内下载、校验 SHA-256、拉起系统安装界面。
 * 下载走默认网络（WLAN 优先），不占用蜂窝流量。
 */
object UpdateChecker {

    data class Release(val version: String, val size: Long, val sha256: String, val url: String)

    sealed interface State {
        data object Idle : State
        data object Checking : State
        data object UpToDate : State
        data class Available(val release: Release) : State
        data class Downloading(val release: Release, val percent: Int) : State
        data class ReadyToInstall(val release: Release, val file: File) : State
        data class Failed(val message: String, val release: Release?) : State
    }

    const val DEFAULT_HUB = "https://pp.129-153-116-60.sslip.io"
    private const val PREFS = "update"
    private const val K_LAST = "last_check"
    private const val AUTO_INTERVAL_MS = 6 * 3600_000L

    @Volatile var state: State = State.Idle
        private set

    private fun set(s: State) { state = s; StatusStore.changed() }

    private fun hub(ctx: Context) = HubConfig.load(ctx)?.hubUrl ?: DEFAULT_HUB

    /** App 打开时调用：距上次检查超过 6 小时才查（后台线程）。 */
    fun autoCheck(ctx: Context) {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (System.currentTimeMillis() - p.getLong(K_LAST, 0) < AUTO_INTERVAL_MS) return
        check(ctx, manual = false)
    }

    /** 立即检查（后台线程）。manual=false 时失败不打扰用户（保持原状态）。 */
    fun check(ctx: Context, manual: Boolean) {
        val app = ctx.applicationContext
        if (state is State.Checking || state is State.Downloading) return
        val before = state
        if (manual) set(State.Checking)
        Thread {
            try {
                val r = fetch(hub(app))
                app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(K_LAST, System.currentTimeMillis()).apply()
                if (isNewer(r.version, BuildConfig.VERSION_NAME)) {
                    // 已下载好同一版本就直接给“安装”
                    val f = apkFile(app, r.version)
                    set(if (f.exists() && sha256(f) == r.sha256.lowercase()) State.ReadyToInstall(r, f) else State.Available(r))
                    StatusStore.log("update", "发现新版本 ${r.version}（当前 ${BuildConfig.VERSION_NAME}）")
                } else set(State.UpToDate)
            } catch (e: Exception) {
                if (manual) set(State.Failed("检查失败：${e.message ?: e.javaClass.simpleName}", null)) else set(before)
            }
        }.apply { isDaemon = true }.start()
    }

    private const val SEGMENTS = 4
    private const val SEG_RETRIES = 10

    /**
     * 多线程 + 断点续传下载（后台线程），校验通过后自动拉起安装。
     * 安装包按大小均分为 SEGMENTS 段，各段用 Range 请求并行下载到各自的 .partN 文件；
     * 某段连接中断就从已下载的长度续传（每段最多重试 SEG_RETRIES 次，间隔递增）。
     * 失败时保留分段文件，下次点“更新”接着下；合并后整体校验 SHA-256，不一致则全部丢弃。
     */
    fun download(ctx: Context, r: Release) {
        val app = ctx.applicationContext
        if (state is State.Downloading) return
        set(State.Downloading(r, 0))
        Thread {
            val out = apkFile(app, r.version)
            val dir = out.parentFile!!
            try {
                // 清掉其他版本的安装包和分段
                dir.listFiles()?.forEach { if (!it.name.startsWith(out.name)) it.delete() }
                val total = r.size.takeIf { it > 0 } ?: throw IOException("服务器未提供安装包大小")
                val parts = (0 until SEGMENTS).map { i ->
                    val start = total * i / SEGMENTS
                    val end = total * (i + 1) / SEGMENTS - 1   // 含
                    Triple(File(dir, "${out.name}.part$i"), start, end)
                }
                // 分段文件比该段还长说明是坏数据（例如服务器换了包），删掉重下
                parts.forEach { (f, s0, e0) -> if (f.length() > e0 - s0 + 1) f.delete() }
                val resumed = parts.sumOf { it.first.length() }
                if (resumed > 0) StatusStore.log("update", "续传新版本 ${r.version}：已有 ${resumed * 100 / total}%")

                val errors = java.util.concurrent.ConcurrentLinkedQueue<String>()
                val workers = parts.mapIndexed { i, (f, s0, e0) ->
                    Thread({ runCatching { fetchSegment(r.url, f, s0, e0) }.onFailure { errors.add("第${i + 1}段：${it.message}") } }, "update-seg$i")
                        .apply { isDaemon = true; start() }
                }
                // 汇总进度（分段文件长度之和），刷新界面与通知栏
                var lastPct = -1
                while (workers.any { it.isAlive }) {
                    val done = parts.sumOf { it.first.length() }
                    val pct = (done * 100 / total).toInt().coerceIn(0, 100)
                    if (pct != lastPct) { lastPct = pct; set(State.Downloading(r, pct)) }
                    UpdateNotifier.progress(app, r.version, pct, done, total)
                    workers.first { it.isAlive }.join(500)
                }
                if (errors.isNotEmpty()) throw IOException(errors.first())

                // 合并 + 整体校验
                val tmp = File(dir, "${out.name}.tmp")
                val md = MessageDigest.getInstance("SHA-256")
                tmp.outputStream().use { o ->
                    val buf = ByteArray(64 * 1024)
                    parts.forEach { (f, _, _) ->
                        f.inputStream().use { inp -> while (true) { val n = inp.read(buf); if (n < 0) break; o.write(buf, 0, n); md.update(buf, 0, n) } }
                    }
                }
                val got = md.digest().joinToString("") { "%02x".format(it) }
                parts.forEach { it.first.delete() }
                if (got != r.sha256.lowercase()) { tmp.delete(); throw IOException("安装包校验失败，已清除，请重试") }
                out.delete()
                if (!tmp.renameTo(out)) throw IOException("保存安装包失败")
                StatusStore.log("update", "新版本 ${r.version} 已下载并校验")
                set(State.ReadyToInstall(r, out))
                UpdateNotifier.ready(app, r.version)
                install(app, out)
            } catch (e: Exception) {
                StatusStore.log("update", "下载新版本失败：${e.message}")
                set(State.Failed("下载失败：${e.message ?: e.javaClass.simpleName}", r))
                UpdateNotifier.failed(app, e.message ?: e.javaClass.simpleName)
            }
        }.apply { isDaemon = true }.start()
    }

    /** 下载一段 [start, end]（含）到 f，断线从 f 当前长度续传。 */
    private fun fetchSegment(url: String, f: File, start: Long, end: Long) {
        val need = end - start + 1
        var attempt = 0
        while (f.length() < need) {
            val have = f.length()
            try {
                val c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = 15_000
                c.readTimeout = 30_000
                c.setRequestProperty("User-Agent", "PhoneProxy/${BuildConfig.VERSION_NAME}")
                c.setRequestProperty("Range", "bytes=${start + have}-$end")
                try {
                    if (c.responseCode != 206) throw IOException("服务器不支持分段下载（${c.responseCode}）")
                    c.inputStream.use { inp ->
                        java.io.FileOutputStream(f, true).use { o ->
                            val buf = ByteArray(32 * 1024)
                            var left = need - have
                            while (left > 0) {
                                val n = inp.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                                if (n < 0) break
                                o.write(buf, 0, n); left -= n
                            }
                        }
                    }
                } finally {
                    c.disconnect()
                }
                if (f.length() > have) attempt = 0   // 有进展就重置重试计数
                else if (++attempt > SEG_RETRIES) throw IOException("多次重试仍无进展")
            } catch (e: IOException) {
                if (e.message?.startsWith("服务器不支持") == true) throw e
                if (++attempt > SEG_RETRIES) throw IOException("重试 $SEG_RETRIES 次仍失败：${e.message}")
                Thread.sleep(minOf(2_000L * attempt, 15_000L))
            }
        }
    }

    /** 拉起系统安装界面；Android 8+ 未允许“安装未知应用”时先跳到授权页。返回是否已拉起安装界面。 */
    fun install(ctx: Context, file: File): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !ctx.packageManager.canRequestPackageInstalls()) {
            val i = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { ctx.startActivity(i) }
            StatusStore.log("update", "请允许本应用安装未知应用，返回后点「安装」")
            return false
        }
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
        val i = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        return try { ctx.startActivity(i); true } catch (_: ActivityNotFoundException) { false }
    }

    private fun apkFile(ctx: Context, version: String) = File(File(ctx.cacheDir, "updates").apply { mkdirs() }, "PhoneProxy-$version.apk")

    private fun fetch(hub: String): Release {
        val c = URL(hub.trimEnd('/') + "/api/public/version").openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 20_000
        c.setRequestProperty("User-Agent", "PhoneProxy/${BuildConfig.VERSION_NAME}")
        try {
            val code = c.responseCode
            if (code != 200) throw IOException("服务器返回 $code")
            val o = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            val url = o.getString("url")
            require(url.startsWith("https://")) { "下载地址无效" }
            return Release(o.getString("version"), o.optLong("size"), o.getString("sha256"), url)
        } finally {
            c.disconnect()
        }
    }

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { inp -> val b = ByteArray(64 * 1024); while (true) { val n = inp.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** 按“数字.数字.数字”逐段比较；非数字部分忽略。 */
    fun isNewer(remote: String, local: String): Boolean {
        fun parts(v: String) = v.split('.', '-').map { s -> s.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        val a = parts(remote); val b = parts(local)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }
}
