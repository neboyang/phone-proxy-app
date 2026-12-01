package com.nebo.phoneproxy

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import com.nebo.phoneproxy.helper.HelperClient
import com.nebo.phoneproxy.hub.HubClient
import com.nebo.phoneproxy.hub.HubConfig
import com.nebo.phoneproxy.ui.JoinSheet
import com.nebo.phoneproxy.ui.AboutScreen
import com.nebo.phoneproxy.ui.ActivationActions
import com.nebo.phoneproxy.ui.ActivationSheet
import com.nebo.phoneproxy.ui.ConfigFormScreen
import com.nebo.phoneproxy.ui.ConnectScreen
import com.nebo.phoneproxy.ui.HomeActions
import com.nebo.phoneproxy.ui.HomeScreen
import com.nebo.phoneproxy.ui.ImportSheet
import com.nebo.phoneproxy.ui.License
import com.nebo.phoneproxy.ui.LogsScreen
import com.nebo.phoneproxy.ui.ScanScreen
import com.nebo.phoneproxy.ui.SettingsActions
import com.nebo.phoneproxy.ui.SettingsTab
import com.nebo.phoneproxy.ui.UiState
import com.nebo.phoneproxy.ui.UiStateBuilder
import com.nebo.phoneproxy.ui.theme.PhoneProxyTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.io.IOException

/** 单 Activity：底部三个标签（概览 / 接入 / 设置）+ 二级页（扫码、手动配置、日志、关于）。 */
class MainActivity : ComponentActivity() {

    /** StatusStore 每次变化 +1，驱动重组（服务在别的线程写状态，界面只读快照）。 */
    private val version = mutableIntStateOf(0)
    private val listener: () -> Unit = { version.intValue++ }
    /** 通过 pproxy:// 链接（系统相机/浏览器）打开时带进来的配置文本。 */
    private val pendingLink = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        StatusStore.attach(this)
        AirplaneController.init()
        HelperClient.writeScript(this@MainActivity)
        HelperClient.startProbing(this@MainActivity)
        Watchdog.schedule(this@MainActivity)
        // 用户希望开启而服务不在（被系统杀掉、升级后广播被 ROM 拦截等）：打开 App 即自动恢复
        if (AppConfig.prefs(this).getBoolean(AppConfig.K_WANT_RUNNING, false) && !StatusStore.serviceRunning) {
            StatusStore.log("svc", "打开 App 时发现服务未运行，自动恢复")
            runCatching { ProxyService.start(this) }
        }
        maybeRequestNotificationPermission()
        // 重建（旋转、系统回收后恢复）时不要再处理启动 intent，否则导入框会反复弹出、确认后又重启服务
        if (savedInstanceState == null) handleIntent(intent)
        setContent { PhoneProxyTheme { App() } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(i: Intent?) {
        // 点了“应用更新”通知：下载完成→安装；失败→重试
        if (i?.action == com.nebo.phoneproxy.update.UpdateNotifier.ACTION_UPDATE) {
            i.action = null
            onUpdateAction(manualCheck = false)
        }
        i?.data?.toString()?.takeIf { ConfigLink.looksLike(it) }?.let {
            pendingLink.value = it
            // 消费掉：之后 getIntent() 拿到的不再带链接
            i.data = null
        }
        // 仅调试包：注入一个假出口 IP，用来检查最长 IPv4（15 位）的显示
        if (BuildConfig.DEBUG) i?.getStringExtra("debug_fake_ip")?.let { StatusStore.egressIp = it; StatusStore.changed() }
    }

    /** 更新入口：有新版本→下载；已下载→安装；否则（仅设置页）立即检查。 */
    private fun onUpdateAction(manualCheck: Boolean) {
        when (val u = com.nebo.phoneproxy.update.UpdateChecker.state) {
            is com.nebo.phoneproxy.update.UpdateChecker.State.Available -> com.nebo.phoneproxy.update.UpdateChecker.download(this, u.release)
            is com.nebo.phoneproxy.update.UpdateChecker.State.ReadyToInstall -> com.nebo.phoneproxy.update.UpdateChecker.install(this, u.file)
            is com.nebo.phoneproxy.update.UpdateChecker.State.Failed -> if (u.release != null) com.nebo.phoneproxy.update.UpdateChecker.download(this, u.release) else if (manualCheck) com.nebo.phoneproxy.update.UpdateChecker.check(this, manual = true)
            is com.nebo.phoneproxy.update.UpdateChecker.State.Downloading, is com.nebo.phoneproxy.update.UpdateChecker.State.Checking -> Unit
            else -> if (manualCheck) com.nebo.phoneproxy.update.UpdateChecker.check(this, manual = true)
        }
    }

    override fun onResume() {
        super.onResume()
        StatusStore.addListener(listener)
        version.intValue++
        com.nebo.phoneproxy.update.UpdateChecker.autoCheck(this)
    }

    override fun onPause() {
        StatusStore.removeListener(listener)
        super.onPause()
    }

    private enum class Tab(val title: String) { HOME("概览"), CONNECT("接入"), SETTINGS("设置") }
    private enum class Page { MAIN, SCAN, CONFIG, LOGS, ABOUT }

    @Composable
    private fun App() {
        var tab by rememberSaveable { mutableStateOf(Tab.HOME) }
        var page by rememberSaveable { mutableStateOf(Page.MAIN) }
        var showActivation by rememberSaveable { mutableStateOf(false) }
        var importing by remember { mutableStateOf<ConfigLink.Imported?>(null) }
        var joining by remember { mutableStateOf<HubClient.Join?>(null) }
        var joinBusy by remember { mutableStateOf(false) }
        var joinError by remember { mutableStateOf<String?>(null) }
        var confirmLeave by remember { mutableStateOf(false) }
        // 各标签页的滚动位置放在页面切换动画之外保管：进二级页再返回、切换标签都不丢（屏幕重建也能恢复）
        val homeList = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
        val connectList = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
        val settingsList = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
        val snackbar = remember { SnackbarHostState() }
        val scope = rememberCoroutineScope()
        val clipboard = LocalClipboardManager.current
        @Suppress("UNUSED_VARIABLE") val tick = version.intValue // 订阅状态变化
        val s = UiStateBuilder.build(this@MainActivity)

        val toast: (String) -> Unit = { msg -> scope.launch { snackbar.showSnackbar(msg) } }
        val copy: (String, String) -> Unit = { text, what -> clipboard.setText(AnnotatedString(text)); toast("已复制$what") }
        val tryImport: (String) -> Unit = { text ->
            if (HubClient.looksLikeJoin(text)) {
                runCatching { HubClient.parseJoin(text) }
                    .onSuccess { joining = it; joinError = null }
                    .onFailure { toast(it.message ?: "二维码无法识别") }
            } else if (!ConfigLink.looksLike(text)) toast("这不是 Phone Proxy 的二维码")
            else runCatching { ConfigLink.parse(text, AppConfig.load(this@MainActivity)) }
                .onSuccess { importing = it }
                .onFailure { toast(it.message ?: "配置无法识别") }
        }
        pendingLink.value?.let { link -> pendingLink.value = null; tryImport(link) }

        BackHandler(enabled = page != Page.MAIN) { page = Page.MAIN }
        BackHandler(enabled = page == Page.MAIN && tab != Tab.HOME) { tab = Tab.HOME }

        AnimatedContent(
            targetState = page,
            transitionSpec = {
                val dir = if (targetState != Page.MAIN) 1 else -1
                (slideInHorizontally(tween(280)) { w -> dir * w / 5 } + fadeIn(tween(220)))
                    .togetherWith(slideOutHorizontally(tween(280)) { w -> -dir * w / 5 } + fadeOut(tween(160)))
            },
            label = "page",
        ) { p ->
            when (p) {
                Page.MAIN -> MainScaffold(
                    s, tab, onTab = { tab = it }, snackbar = snackbar,
                    lists = Triple(homeList, connectList, settingsList),
                    onScan = { page = Page.SCAN },
                    home = HomeActions(
                        toggle = { on -> if (on) ProxyService.start(this@MainActivity) else ProxyService.stop(this@MainActivity) },
                        refreshIp = { EgressProbe.refresh(this@MainActivity) },
                        rotate = { IpRotator.rotate(this@MainActivity) },
                        openActivation = { showActivation = true },
                        manualAirplane = ::openAirplaneSettings,
                        scan = { page = Page.SCAN },
                        openConfig = { page = Page.CONFIG },
                        battery = ::requestIgnoreBatteryOptimizations,
                        fixWifiChurn = { fixDataAlwaysOn(s, scope, snackbar) },
                        copy = copy,
                        update = { onUpdateAction(manualCheck = false) },
                        retryHub = {
                            Thread {
                                val hub = HubConfig.load(this@MainActivity) ?: return@Thread
                                runCatching { HubClient.heartbeat(this@MainActivity, hub, AirplaneController.backend() != AirplaneController.Backend.NONE) }
                                    .onSuccess { StatusStore.hubError = null; StatusStore.hubLastBeatAt = System.currentTimeMillis(); toast("已连上服务器") }
                                    .onFailure { StatusStore.hubError = it.message; toast("仍然失败：${it.message}") }
                                StatusStore.changed()
                            }.start()
                        },
                    ),
                    settings = SettingsActions(
                        scan = { page = Page.SCAN },
                        editConfig = { page = Page.CONFIG },
                        openActivation = { showActivation = true },
                        setAutoStart = { on -> AppConfig.prefs(this@MainActivity).edit().putBoolean(AppConfig.K_AUTO_START, on).apply(); version.intValue++ },
                        battery = ::requestIgnoreBatteryOptimizations,
                        huaweiStartup = ::openHuaweiStartupManager,
                        leaveHub = { confirmLeave = true },
                        fixDataAlwaysOn = { fixDataAlwaysOn(s, scope, snackbar) },
                        logs = { page = Page.LOGS },
                        about = { page = Page.ABOUT },
                        checkUpdate = { onUpdateAction(manualCheck = true) },
                    ),
                    copy = copy,
                )

                Page.SCAN -> ScanScreen(
                    onResult = { text -> page = Page.MAIN; tryImport(text) },
                    onBack = { page = Page.MAIN },
                    onError = toast,
                )

                Page.CONFIG -> ConfigFormScreen(
                    initial = AppConfig.load(this@MainActivity),
                    onSave = { cfg ->
                        AppConfig.save(this@MainActivity, cfg)
                        page = Page.MAIN
                        scope.launch {
                            if (StatusStore.serviceRunning) {
                                val r = snackbar.showSnackbar("已保存，重启服务后生效", actionLabel = "立即重启", duration = SnackbarDuration.Long)
                                if (r == SnackbarResult.ActionPerformed) restartService()
                            } else snackbar.showSnackbar("已保存")
                        }
                    },
                    onBack = { page = Page.MAIN },
                    onScan = { page = Page.SCAN },
                )

                Page.LOGS -> LogsScreen(s.logLines, onCopy = { copy(it, "日志") }, onBack = { page = Page.MAIN })

                Page.ABOUT -> AboutScreen(
                    version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "?",
                    frpVersion = asset("frpc/VERSION").trim().ifEmpty { "?" },
                    notice = asset("licenses/NOTICE.txt"),
                    licenses = listOf(
                        License(
                            "frp — Apache License 2.0", "github.com/fatedier/frp",
                            "Copyright fatedier 及 frp 贡献者。本应用原样内置官方 android_arm64 构建，未作修改。",
                            asset("licenses/frp-LICENSE.txt"),
                        ),
                        License(
                            "5G Proxy Pro — MIT License", "github.com/tokyoxpa3/5G-Proxy-Pro",
                            "蜂窝绑定与认证规则的设计参考。", asset("licenses/5G-Proxy-Pro-LICENSE.txt"),
                        ),
                        License(
                            "Shizuku — Apache License 2.0", "github.com/RikkaApps/Shizuku",
                            "内置换 IP 助手参考了 Shizuku 的原理（app_process 以 shell 身份运行）；并可选使用 Shizuku API。",
                            "Licensed under the Apache License, Version 2.0. See https://www.apache.org/licenses/LICENSE-2.0",
                        ),
                        License(
                            "ZXing — Apache License 2.0", "github.com/zxing/zxing",
                            "二维码识别与生成。",
                            "Licensed under the Apache License, Version 2.0. See https://www.apache.org/licenses/LICENSE-2.0",
                        ),
                    ),
                    onBack = { page = Page.MAIN },
                )
            }
        }

        if (showActivation) {
            ActivationSheet(
                s,
                ActivationActions(
                    copyCommand = { copy(s.adbCommand, "命令") },
                    recheck = {
                        Thread {
                            val st = HelperClient.probe(this@MainActivity)
                            scope.launch { snackbar.showSnackbar(if (st == HelperClient.State.RUNNING || st == HelperClient.State.OUTDATED) "已激活，可以一键换 IP 了" else "还没检测到助手，请确认命令输出 OK") }
                        }.start()
                    },
                    rootActivate = {
                        Thread {
                            val ok = HelperClient.startWithRoot(this@MainActivity)
                            scope.launch { snackbar.showSnackbar(if (ok) "已通过 root 激活" else "root 激活失败，请确认已授予 root 权限") }
                        }.start()
                    },
                    shizuku = {
                        if (AirplaneController.shizukuRunning()) AirplaneController.requestShizukuPermission()
                        else packageManager.getLaunchIntentForPackage(AirplaneController.SHIZUKU_PACKAGE)?.let { startActivity(it) }
                    },
                    manual = { showActivation = false; openAirplaneSettings() },
                ),
                onDismiss = { showActivation = false },
            )
        }

        joining?.let { j ->
            JoinSheet(
                join = j,
                defaultName = "${Build.MANUFACTURER} ${Build.MODEL}",
                alreadyJoinedHost = s.hub?.hubHost,
                busy = joinBusy,
                error = joinError,
                onConfirm = { name ->
                    joinBusy = true; joinError = null
                    Thread {
                        val r = runCatching { HubClient.enroll(this@MainActivity, j, name) }
                        runOnUiThread {
                            joinBusy = false
                            r.onSuccess { hub ->
                                joining = null
                                tab = Tab.HOME
                                if (StatusStore.serviceRunning) restartService() else ProxyService.start(this@MainActivity)
                                toast("已加入，本机代号 ${hub.slug}")
                            }.onFailure { joinError = it.message ?: "加入失败" }
                            version.intValue++
                        }
                    }.start()
                },
                onDismiss = { joining = null },
            )
        }

        if (confirmLeave) {
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { confirmLeave = false },
                title = { Text("退出服务器？") },
                text = { Text("退出后本机不再作为代理节点，服务器上的分配记录仍保留；以后重新扫码加入会恢复原来的代号。") },
                confirmButton = {
                    androidx.compose.material3.TextButton(onClick = {
                        confirmLeave = false
                        ProxyService.stop(this@MainActivity)
                        HubClient.leave(this@MainActivity, removedByAdmin = false)
                        version.intValue++
                        toast("已退出服务器")
                    }) { Text("退出") }
                },
                dismissButton = { androidx.compose.material3.TextButton(onClick = { confirmLeave = false }) { Text("取消") } },
            )
        }

        importing?.let { item ->
            ImportSheet(
                item, StatusStore.serviceRunning,
                onConfirm = {
                    AppConfig.save(this@MainActivity, item.config)
                    AppConfig.prefs(this@MainActivity).edit().putString(UiStateBuilder.K_PROFILE_NAME, item.name).apply()
                    importing = null
                    if (StatusStore.serviceRunning) restartService()
                    tab = Tab.HOME
                    toast("已导入「${item.name}」")
                },
                onDismiss = { importing = null },
            )
        }
    }

    @Composable
    private fun MainScaffold(
        s: UiState,
        tab: Tab,
        onTab: (Tab) -> Unit,
        snackbar: SnackbarHostState,
        lists: Triple<LazyListState, LazyListState, LazyListState>,
        onScan: () -> Unit,
        home: HomeActions,
        settings: SettingsActions,
        copy: (String, String) -> Unit,
    ) {
        val scroll = TopAppBarDefaults.pinnedScrollBehavior()
        Scaffold(
            modifier = androidx.compose.ui.Modifier.nestedScroll(scroll.nestedScrollConnection),
            topBar = {
                TopAppBar(
                    title = { Text(if (tab == Tab.HOME) "Phone Proxy" else tab.title, style = MaterialTheme.typography.titleLarge) },
                    actions = {
                        IconButton(onClick = onScan) { Icon(Icons.Rounded.QrCodeScanner, contentDescription = "扫码配置") }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ),
                    scrollBehavior = scroll,
                )
            },
            bottomBar = {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                    Tab.values().forEach { t ->
                        val selected = t == tab
                        NavigationBarItem(
                            selected = selected,
                            onClick = { onTab(t) },
                            icon = {
                                Icon(
                                    when (t) {
                                        Tab.HOME -> if (selected) Icons.Rounded.Dashboard else Icons.Outlined.Dashboard
                                        Tab.CONNECT -> if (selected) Icons.Rounded.Hub else Icons.Outlined.Hub
                                        Tab.SETTINGS -> if (selected) Icons.Rounded.Settings else Icons.Outlined.Settings
                                    },
                                    contentDescription = null,
                                )
                            },
                            label = { Text(t.title) },
                            colors = NavigationBarItemDefaults.colors(indicatorColor = MaterialTheme.colorScheme.secondaryContainer),
                        )
                    }
                }
            },
            snackbarHost = { SnackbarHost(snackbar) },
            containerColor = MaterialTheme.colorScheme.surface,
        ) { pad ->
            when (tab) {
                Tab.HOME -> HomeScreen(s, home, pad, lists.first)
                Tab.CONNECT -> ConnectScreen(s, onScan, copy, pad, lists.second)
                Tab.SETTINGS -> SettingsTab(s, settings, pad, lists.third)
            }
        }
    }

    /** 开启「始终开启移动数据」：已激活则一键完成，否则跳开发者选项。 */
    private fun fixDataAlwaysOn(s: UiState, scope: CoroutineScope, snackbar: SnackbarHostState) {
        if (s.activation == com.nebo.phoneproxy.ui.Activation.NONE) {
            runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
                .onFailure { runCatching { startActivity(Intent(Settings.ACTION_SETTINGS)) } }
            return
        }
        Thread {
            val msg = runCatching { AirplaneController.enableMobileDataAlwaysOn(this@MainActivity) }
                .fold({ "已开启「始终开启移动数据网络」" }, { it.message ?: "设置失败" })
            StatusStore.changed()
            scope.launch { snackbar.showSnackbar(msg) }
        }.start()
    }

    private fun restartService() {
        ProxyService.stop(this@MainActivity)
        window.decorView.postDelayed({ ProxyService.start(this@MainActivity) }, 800)
    }

    private fun asset(path: String): String = try {
        assets.open(path).bufferedReader().use { it.readText() }
    } catch (_: IOException) {
        ""
    }

    private fun openAirplaneSettings() {
        listOf(Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS), Intent(Settings.ACTION_WIRELESS_SETTINGS), Intent(Settings.ACTION_SETTINGS))
            .firstOrNull { it.resolveActivity(packageManager) != null }?.let { startActivity(it) }
    }

    /** 华为/荣耀的「应用启动管理」，各版本组件名不同，逐个尝试，最后退回应用详情页。 */
    private fun openHuaweiStartupManager() {
        val candidates = listOf(
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity"),
            ComponentName("com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
        )
        for (c in candidates) {
            if (runCatching { startActivity(Intent().setComponent(c)); true }.getOrDefault(false)) return
        }
        runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
    }

    private fun requestIgnoreBatteryOptimizations() {
        runCatching {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }.onFailure {
            runCatching { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        }
    }

    private fun maybeRequestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }
}
