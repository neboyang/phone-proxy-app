package com.nebo.phoneproxy.helper

import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * 内置特权助手（原理同 Shizuku）：由 adb 或 root 用 `app_process` 以 **shell 身份（uid 2000）** 启动，
 * 常驻后台，替 App 执行少数几条需要系统权限的固定命令（切换飞行模式等）。
 *
 * 运行环境：app_process 直接加载本 APK 的 dex，没有 Context/Looper，只能用纯 JVM + 少量 framework 类。
 *
 * 安全边界：
 *  - 只监听 127.0.0.1；
 *  - 每个请求必须带启动时传入的随机 token；
 *  - 通过 /proc/net/tcp 反查对端 uid，必须等于 App 自己的 uid（其他 App 即使拿到 token 也会被拒）；
 *  - 只接受白名单命令，参数全部在本类写死，不执行任意 shell。
 */
object HelperMain {

    const val PORT = 38521
    const val PROCESS_NAME = "phoneproxy_helper"

    private var expectedUid = -1
    private var token = ""
    private var version = 0
    private var script = ""
    private val log = File("/data/local/tmp/phoneproxy_helper.log")

    @JvmStatic
    fun main(args: Array<String>) {
        val a = args.toList()
        fun arg(name: String) = a.indexOf(name).takeIf { it >= 0 }?.let { a.getOrNull(it + 1) }
        expectedUid = arg("--uid")?.toIntOrNull() ?: -1
        token = arg("--token") ?: ""
        version = arg("--version")?.toIntOrNull() ?: 0
        script = arg("--script") ?: ""
        if (expectedUid < 0 || token.length < 16) {
            System.err.println("bad arguments")
            exitProcess(2)
        }
        log("start uid=${android.os.Process.myUid()} pid=${android.os.Process.myPid()} v=$version")

        val server = try {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), PORT), 8)
            }
        } catch (e: Exception) {
            log("bind failed: $e")
            exitProcess(3)
        }
        while (true) {
            val c = try { server.accept() } catch (e: Exception) { log("accept: $e"); continue }
            Thread { serve(c) }.apply { isDaemon = true }.start()
        }
    }

    private fun serve(c: Socket) {
        c.use { sock ->
            sock.soTimeout = 20_000
            val out = sock.getOutputStream()
            fun reply(s: String) { out.write((s + "\n").toByteArray()); out.flush() }
            val line = sock.getInputStream().bufferedReader().readLine()?.trim() ?: return
            val parts = line.split(' ')
            if (parts.size < 2 || parts[0] != token) { reply("ERR auth"); return }
            val peerUid = peerUid(sock.port)
            if (peerUid != expectedUid) { log("reject uid=$peerUid"); reply("ERR uid"); return }
            val r = when (parts[1]) {
                "PING" -> "OK $version ${android.os.Process.myPid()}"
                "AIRPLANE" -> when (parts.getOrNull(2)) {
                    "1" -> airplane(true)
                    "0" -> airplane(false)
                    else -> "ERR arg"
                }
                "DATA_ALWAYS_ON" -> exec("settings put global mobile_data_always_on 1")
                "RESTART" -> restart()
                "EXIT" -> { reply("OK"); log("exit by request"); exitProcess(0) }
                else -> "ERR unknown"
            }
            reply(r)
        }
    }

    /** Android 11+ 的 cmd；旧系统退回“写设置 + 发广播”（shell 身份可以发这个受保护广播）。 */
    private fun airplane(on: Boolean): String {
        val r = exec("cmd connectivity airplane-mode ${if (on) "enable" else "disable"}")
        if (r.startsWith("OK")) return r
        return exec(
            "settings put global airplane_mode_on ${if (on) 1 else 0} && " +
                "am broadcast -a android.intent.action.AIRPLANE_MODE --ez state $on"
        )
    }

    /** App 升级后用新 APK 重新拉起自己：启动脚本会先结束旧进程再启动新进程。 */
    private fun restart(): String {
        if (script.isEmpty() || !File(script).exists()) return "ERR no script"
        ProcessBuilder("sh", "-c", "setsid sh '$script' >/dev/null 2>&1 < /dev/null &").start()
        return "OK"
    }

    private fun exec(cmd: String): String {
        return try {
            val p = ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start()
            val text = p.inputStream.bufferedReader().readText().trim()
            if (!p.waitFor(15, TimeUnit.SECONDS)) { p.destroyForcibly(); return "ERR timeout" }
            val bad = text.contains("Exception") || text.contains("Unknown command", true) || text.contains("Error", true)
            if (p.exitValue() == 0 && !bad) "OK" else "ERR ${p.exitValue()} ${text.take(160).replace('\n', ' ')}"
        } catch (e: Exception) {
            "ERR $e"
        }
    }

    /** 根据对端的源端口在 /proc/net/tcp(6) 里找到这条连接，取出发起方的 uid。 */
    private fun peerUid(peerPort: Int): Int {
        val want = "%04X".format(peerPort)
        val self = "%04X".format(PORT)
        for (f in listOf("/proc/net/tcp6", "/proc/net/tcp")) {
            runCatching {
                File(f).readLines().drop(1).forEach { l ->
                    val c = l.trim().split(Regex("\\s+"))
                    if (c.size > 7 && c[1].endsWith(":$want") && c[2].endsWith(":$self")) return c[7].toInt()
                }
            }
        }
        return -1
    }

    private fun log(msg: String) {
        runCatching {
            if (log.length() > 64 * 1024) log.writeText("")
            log.appendText("${System.currentTimeMillis()} $msg\n")
        }
    }
}
