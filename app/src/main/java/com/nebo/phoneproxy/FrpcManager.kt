package com.nebo.phoneproxy

import android.content.Context
import android.os.SystemClock
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * frpc 子进程监护。
 *
 * 二进制查找顺序：
 *  1. nativeLibraryDir/libfrpc.so —— 构建时把官方 frp_x_android_arm64 里的 frpc 改名放进
 *     jniLibs/arm64-v8a，系统安装时解压到只读的 nativeLibraryDir。targetSdk ≥ 29 时 SELinux
 *     禁止 exec 应用私有数据目录里的文件（W^X），所以这是唯一可靠的路径；
 *  2. assets/frpc/frpc —— 任务书原定方案：复制到 filesDir/bin 并 chmod +x。在 targetSdk 34 上直接
 *     exec 会被拒（EACCES），因此失败后再尝试经 /system/bin/linker64 加载（未真机验证，仅作兜底）。
 *  都没有时状态显示“frpc 二进制缺失”，SOCKS5 照常运行，不闪退。
 *
 * 断线重连：frpc 自身负责与 frps 的重连（loginFailExit=false）；进程退出时按
 * 5s/15s/30s/60s（之后保持 60s）退避重启，连续失败 [MAX_FAILURES] 次后放弃并在状态页提示。
 * 进程稳定运行超过 [STABLE_MS] 后失败计数清零。
 */
class FrpcManager(private val ctx: Context) {

    private val lock = Object()
    @Volatile private var supervisor: Thread? = null
    @Volatile private var process: Process? = null
    @Volatile private var stopped = true
    @Volatile private var skipBackoffOnce = false

    val isAlive: Boolean get() = process?.isAlive == true

    private data class Binary(val file: File, val viaLinker: Boolean)

    fun start(config: AppConfig) {
        synchronized(lock) {
            if (supervisor != null) return
            stopped = false
            val missing = config.frpcMissingFields()
            if (missing.isNotEmpty()) {
                set(StatusStore.FrpcState.NOT_CONFIGURED, "未配置：${missing.joinToString("、")}（去配置页填写）")
                return
            }
            val bin = locateBinary()
            if (bin == null) {
                set(StatusStore.FrpcState.BINARY_MISSING, "frpc 二进制缺失：请按 README 运行 scripts/download-frpc.sh 后重新打包")
                return
            }
            val t = Thread({ superviseLoop(config, bin) }, "frpc-supervisor")
            t.isDaemon = true
            supervisor = t
            t.start()
        }
    }

    fun stop() {
        val t: Thread?
        synchronized(lock) {
            stopped = true
            t = supervisor
            supervisor = null
        }
        killProcess()
        t?.interrupt()
        StatusStore.frpcAlive = false
        set(StatusStore.FrpcState.STOPPED, null)
    }

    /** 网络切换时调用：立刻重启 frpc，让控制连接走新的默认网络，不计入失败次数。 */
    fun restartNow(reason: String) {
        if (stopped || supervisor == null) return
        StatusStore.log("frpc", "立即重启 frpc：$reason")
        skipBackoffOnce = true
        killProcess()
        supervisor?.interrupt() // 若正处于退避等待中，立刻醒来
    }

    private fun superviseLoop(config: AppConfig, binary: Binary) {
        var failures = 0
        var bin = binary
        while (!stopped) {
            Thread.interrupted() // 清掉 restartNow 留下的中断标记，免得误杀新进程
            val tomlFile = writeConfig(config)
            set(StatusStore.FrpcState.STARTING, "正在连接 ${config.serverAddr}:${config.serverPort}")
            val startedAt = SystemClock.elapsedRealtime()
            val p = try {
                launch(bin, tomlFile)
            } catch (e: IOException) {
                if (!bin.viaLinker && bin.file.startsWith(ctx.filesDir)) {
                    StatusStore.log("frpc", "直接 exec 被拒（$e），改用 /system/bin/linker64 加载")
                    bin = bin.copy(viaLinker = true)
                    continue
                }
                StatusStore.log("frpc", "启动 frpc 失败：$e")
                null
            }
            if (p != null) {
                process = p
                loggedIn = false
                StatusStore.frpcAlive = true
                set(StatusStore.FrpcState.RUNNING, "进程已启动，等待登录 frps")
                StatusStore.log("frpc", "frpc 已启动：${bin.file.name} -c ${tomlFile.name}")
                pipeOutput(p)
                val code = try { p.waitFor() } catch (_: InterruptedException) { killProcess(); -1 }
                process = null
                StatusStore.frpcAlive = false
                if (stopped) break
                StatusStore.lastDisconnectAt = System.currentTimeMillis()
                StatusStore.log("frpc", "frpc 退出，exit=$code")
            } else if (stopped) {
                break
            }

            if (skipBackoffOnce) {
                skipBackoffOnce = false
                StatusStore.reconnectCount++
                continue
            }
            failures = if (SystemClock.elapsedRealtime() - startedAt > STABLE_MS) 1 else failures + 1
            if (failures > MAX_FAILURES) {
                set(StatusStore.FrpcState.GAVE_UP, "连续失败 $MAX_FAILURES 次，已停止重试；检查配置/网络后关开关重开")
                break
            }
            val delay = BACKOFF_MS[minOf(failures - 1, BACKOFF_MS.size - 1)]
            set(StatusStore.FrpcState.BACKOFF, "第 $failures 次失败，${delay / 1000}s 后重启（上限 $MAX_FAILURES 次）")
            try {
                Thread.sleep(delay)
            } catch (_: InterruptedException) {
                if (stopped) break
            }
            skipBackoffOnce = false
            StatusStore.reconnectCount++
        }
        synchronized(lock) { if (supervisor === Thread.currentThread()) supervisor = null }
    }

    private fun launch(bin: Binary, toml: File): Process {
        connectingSince = 0
        val cmd = if (bin.viaLinker) {
            listOf("/system/bin/linker64", bin.file.absolutePath, "-c", toml.absolutePath)
        } else {
            listOf(bin.file.absolutePath, "-c", toml.absolutePath)
        }
        return ProcessBuilder(cmd)
            .directory(ctx.filesDir)
            .redirectErrorStream(true)
            .start()
    }

    private fun pipeOutput(p: Process) {
        Thread({
            try {
                p.inputStream.bufferedReader().forEachLine { line -> onFrpcLine(line) }
            } catch (_: IOException) {
            }
        }, "frpc-output").apply { isDaemon = true }.start()
    }

    /** 本进程是否已成功登录过 frps：登录后再出现 "try to connect to server" 即视为一次断线重连。 */
    @Volatile private var loggedIn = false

    /**
     * 开始“连接服务器”的时间（0 = 不在连接中）。frpc 经本机 SOCKS5 拨号时自身的超时不生效，
     * 实测断线后可能卡在 "try to connect" 好几分钟；ProxyService 据此超时强制重启 frpc。
     */
    @Volatile var connectingSince = 0L
        private set

    /**
     * 从 frpc 日志里提取关键事件，用于状态页展示。匹配的文本以 frp v0.72.0 实测输出为准：
     *   "try to connect to server..." / "login to server success" / "start proxy success" /
     *   "connect to server error: ..." / "[proxy] start error: port not allowed"
     * v0.72.0 断线时不单独打印“断开”，而是直接重新出现 "try to connect to server..."。
     */
    private fun onFrpcLine(raw: String) {
        val line = raw.trim()
        if (line.isEmpty()) return
        StatusStore.log("frpc", line)
        when {
            line.contains("login to server success", true) -> {
                connectingSince = 0
                loggedIn = true
                set(StatusStore.FrpcState.RUNNING, "已登录 frps")
            }
            line.contains("start proxy success", true) ->
                set(StatusStore.FrpcState.RUNNING, "已登录 frps，SOCKS5 代理已注册到远程端口", tunnelUp = true)
            line.contains("try to connect to server", true) -> {
                if (connectingSince == 0L) connectingSince = System.currentTimeMillis()
                if (loggedIn) {
                    loggedIn = false
                    StatusStore.lastDisconnectAt = System.currentTimeMillis()
                    StatusStore.reconnectCount++
                    set(StatusStore.FrpcState.RUNNING, "与 frps 断开，frpc 正在重连")
                }
            }
            line.contains("connect to server error", true) || line.contains("login to the server failed", true) ->
                set(StatusStore.FrpcState.RUNNING, "连接/登录 frps 失败，frpc 会自动重试：${line.substringAfter("error:", line).trim().take(120)}")
            line.contains("start error", true) ->
                set(StatusStore.FrpcState.RUNNING, "代理注册失败：${line.substringAfter("start error:", "").trim().ifEmpty { "远程端口被占用或不在 allowPorts 内？" }}")
        }
    }

    private fun killProcess() {
        val p = process ?: return
        p.destroy()
        try {
            if (!p.waitFor(2, TimeUnit.SECONDS)) p.destroyForcibly()
        } catch (_: InterruptedException) {
            p.destroyForcibly()
        }
    }

    private fun writeConfig(c: AppConfig): File {
        val dir = File(ctx.filesDir, "frpc").apply { mkdirs() }
        val caFile = File(dir, "ca.crt")
        val caPath = if (c.tlsCaPem.isNotBlank()) {
            caFile.writeText(c.tlsCaPem.trim() + "\n")
            caFile.absolutePath
        } else {
            caFile.delete()
            null
        }
        val toml = File(dir, "frpc.toml")
        toml.writeText(FrpcConfig.render(c, caPath, com.nebo.phoneproxy.hub.HubConfig.load(ctx)))
        // 只允许本 App 读取（包含 token）
        toml.setReadable(false, false); toml.setReadable(true, true)
        return toml
    }

    private fun locateBinary(): Binary? {
        val lib = File(ctx.applicationInfo.nativeLibraryDir, "libfrpc.so")
        if (lib.isFile) {
            StatusStore.frpcBinaryPath = lib.absolutePath
            return Binary(lib, false)
        }
        // 兜底：assets/frpc/frpc → filesDir/bin/frpc
        return try {
            val dst = File(File(ctx.filesDir, "bin").apply { mkdirs() }, "frpc")
            ctx.assets.open("frpc/frpc").use { input ->
                dst.outputStream().use { input.copyTo(it) }
            }
            dst.setExecutable(true, true)
            StatusStore.frpcBinaryPath = dst.absolutePath
            Binary(dst, false)
        } catch (_: IOException) {
            StatusStore.frpcBinaryPath = null
            null
        }
    }

    /** tunnelUp：只有 frps 确认代理注册成功（start proxy success）才为 true，其余任何状态变化都清掉。 */
    private fun set(state: StatusStore.FrpcState, detail: String?, tunnelUp: Boolean = false) {
        StatusStore.tunnelUp = tunnelUp
        StatusStore.frpcState = state
        StatusStore.frpcDetail = detail
        StatusStore.changed()
    }

    companion object {
        private val BACKOFF_MS = longArrayOf(5_000, 15_000, 30_000, 60_000)
        private const val MAX_FAILURES = 10
        private const val STABLE_MS = 120_000L

        /** 供状态页提前判断二进制是否存在（不复制文件）。 */
        fun binaryPresent(ctx: Context): Boolean {
            if (File(ctx.applicationInfo.nativeLibraryDir, "libfrpc.so").isFile) return true
            return try { ctx.assets.open("frpc/frpc").close(); true } catch (_: IOException) { false }
        }
    }
}
