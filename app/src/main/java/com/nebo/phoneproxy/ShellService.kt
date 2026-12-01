package com.nebo.phoneproxy

import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Shizuku UserService：由 Shizuku 以 shell 身份（uid 2000）在独立进程中实例化。
 * shell 身份持有 NETWORK_AIRPLANE_MODE 等权限，普通 App 没有（该权限是 signature 级）。
 * 只被 [AirplaneController] 调用，命令都是写死的白名单，不接受外部输入。
 */
class ShellService : IShellService.Stub() {

    override fun destroy() {
        exitProcess(0)
    }

    override fun exec(command: String): String = runShell(command)

    companion object {
        fun runShell(command: String, vararg prefix: String): String {
            val args = if (prefix.isEmpty()) arrayOf("sh", "-c", command) else arrayOf(*prefix, command)
            val p = ProcessBuilder(*args).redirectErrorStream(true).start()
            val out = StringBuilder()
            val reader = Thread {
                runCatching { p.inputStream.bufferedReader().forEachLine { out.appendLine(it) } }
            }.apply { start() }
            if (!p.waitFor(15, TimeUnit.SECONDS)) {
                p.destroyForcibly()
                return "124\n超时"
            }
            reader.join(1000)
            return "${p.exitValue()}\n${out.toString().trim()}"
        }
    }
}
