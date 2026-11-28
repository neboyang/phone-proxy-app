package com.nebo.phoneproxy

import android.app.Activity
import android.os.Bundle
import java.io.IOException

/** 关于 / 许可证：展示上游项目的版权声明与许可证全文（assets/licenses/）。 */
class AboutActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val (scroll, col) = Ui.page(this)
        val version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "?"

        col.addView(Ui.title(this, "Phone Proxy $version"))
        col.addView(Ui.text(this, asset("licenses/NOTICE.txt")))

        col.addView(Ui.title(this, "5G Proxy Pro — MIT License"))
        col.addView(Ui.text(this, "https://github.com/tokyoxpa3/5G-Proxy-Pro", sizeSp = 12f))
        col.addView(Ui.text(this, asset("licenses/5G-Proxy-Pro-LICENSE.txt"), mono = true, sizeSp = 11f))

        val frpVersion = asset("frpc/VERSION").trim().ifEmpty { "?" }
        col.addView(Ui.title(this, "frp $frpVersion — Apache License 2.0"))
        col.addView(Ui.text(this, "https://github.com/fatedier/frp  （Copyright fatedier 及 frp 贡献者；本 App 未修改 frpc，原样内置官方 android_arm64 构建）", sizeSp = 12f))
        col.addView(Ui.text(this, asset("licenses/frp-LICENSE.txt"), mono = true, sizeSp = 11f))

        setContentView(scroll)
    }

    private fun asset(path: String): String = try {
        assets.open(path).bufferedReader().use { it.readText() }
    } catch (_: IOException) {
        "（缺少 $path）"
    }
}
