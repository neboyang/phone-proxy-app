package com.nebo.phoneproxy.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import com.nebo.phoneproxy.AppConfig
import com.nebo.phoneproxy.ui.theme.AppTheme
import com.nebo.phoneproxy.ui.theme.Dimens
import com.nebo.phoneproxy.ui.theme.InlineNumeric
import com.nebo.phoneproxy.ui.theme.LogText
import com.nebo.phoneproxy.ui.theme.Spacing

/** 配置页：分组表单 + 行内校验；底部唯一主按钮“保存”；有未保存修改时返回会确认。 */
@Composable
fun ConfigFormScreen(initial: AppConfig, onSave: (AppConfig) -> Unit, onBack: () -> Unit, onScan: () -> Unit) {
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()

    var addr by rememberSaveable { mutableStateOf(if (AppConfig.isPlaceholder(initial.serverAddr)) "" else initial.serverAddr) }
    var proto by rememberSaveable { mutableStateOf(initial.transportProtocol) }
    var port by rememberSaveable { mutableStateOf(initial.serverPort.toString()) }
    var token by rememberSaveable { mutableStateOf(if (AppConfig.isPlaceholder(initial.authToken)) "" else initial.authToken) }
    var sni by rememberSaveable { mutableStateOf(initial.tlsServerName) }
    var ca by rememberSaveable { mutableStateOf(initial.tlsCaPem) }
    var remoteCustom by rememberSaveable { mutableStateOf(initial.remotePort.toString()) }
    var proxyName by rememberSaveable { mutableStateOf(initial.proxyName) }
    var localPort by rememberSaveable { mutableStateOf(initial.localSocksPort.toString()) }
    var user by rememberSaveable { mutableStateOf(initial.socksUser) }
    var pass by rememberSaveable { mutableStateOf(initial.socksPass) }
    var advanced by rememberSaveable { mutableStateOf(initial.tlsCaPem.isNotBlank() || initial.tlsServerName.isNotBlank()) }
    var showErrors by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }

    fun portOf(v: String) = v.trim().toIntOrNull()?.takeIf { it in 1..65535 }
    val remotePort = portOf(remoteCustom)
    val errPort = if (portOf(port) == null) "端口必须是 1–65535" else null
    val errRemote = if (remotePort == null) "端口必须是 1–65535" else null
    val errLocal = portOf(localPort).let {
        when {
            it == null -> "端口必须是 1–65535"
            it < 1024 -> "需 ≥ 1024（普通应用不能监听特权端口）"
            else -> null
        }
    }
    val errCa = if (ca.isNotBlank() && !ca.contains("BEGIN CERTIFICATE")) "不是 PEM 格式的证书" else null
    val hasErrors = listOf(errPort, errRemote, errLocal, errCa).any { it != null }

    fun build() = AppConfig(
        serverAddr = addr.trim(),
        serverPort = portOf(port) ?: initial.serverPort,
        transportProtocol = proto,
        authToken = token,
        tlsServerName = sni.trim(),
        tlsCaPem = ca.trim(),
        remotePort = remotePort ?: initial.remotePort,
        proxyName = proxyName.trim(),
        localSocksPort = portOf(localPort) ?: initial.localSocksPort,
        socksUser = user,
        socksPass = pass,
    )
    // 与“打开页面时”的值比较（占位符视为空），判断是否有未保存修改
    val baseline = remember(initial) {
        initial.copy(
            serverAddr = if (AppConfig.isPlaceholder(initial.serverAddr)) "" else initial.serverAddr,
            authToken = if (AppConfig.isPlaceholder(initial.authToken)) "" else initial.authToken,
        )
    }
    val dirty = build() != baseline
    val back = { if (dirty) confirmDiscard = true else onBack() }
    BackHandler(onBack = back)

    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            TopAppBar(
                title = { Text("手动配置", style = MaterialTheme.typography.titleLarge) },
                navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回") } },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
                scrollBehavior = scroll,
            )
        },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                Button(
                    onClick = {
                        if (hasErrors) showErrors = true else onSave(build())
                    },
                    modifier = Modifier.fillMaxWidth().navigationBarsPadding().imePadding()
                        .padding(horizontal = Spacing.gutter, vertical = Spacing.md)
                        .height(Dimens.touchMin),
                ) { Text("保存", style = MaterialTheme.typography.labelLarge) }
            }
        },
        containerColor = MaterialTheme.colorScheme.surface,
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState())
                .padding(horizontal = Spacing.gutter, vertical = Spacing.xs),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            // 捷径：扫码比手填可靠
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer) {
                Row(Modifier.fillMaxWidth().padding(start = Spacing.lg, end = Spacing.xs, top = Spacing.xs, bottom = Spacing.xs), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.QrCodeScanner, null, Modifier.size(Dimens.iconSmall))
                    Spacer(Modifier.width(Spacing.md))
                    Column(Modifier.weight(1f).padding(vertical = Spacing.sm)) {
                        Text("推荐扫码加入服务器", style = MaterialTheme.typography.titleSmall)
                        Text("扫码后服务器自动分配全部参数，无需手填", style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = onScan) { Text("扫码", style = MaterialTheme.typography.labelLarge) }
                }
            }

            FormGroup(Icons.Rounded.Dns, "服务器", "frps 所在的 VPS") {
                FormField(addr, { addr = it }, "服务器地址", placeholder = "例如 frp.example.com")
                Text("传输方式", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    val opts = listOf(AppConfig.PROTO_WSS to "WSS · 443 反代", AppConfig.PROTO_TLS to "TLS 直连")
                    opts.forEachIndexed { i, (v, label) ->
                        SegmentedButton(
                            selected = proto == v,
                            onClick = {
                                proto = v
                                if (v == AppConfig.PROTO_WSS) port = "443"
                            },
                            shape = SegmentedButtonDefaults.itemShape(i, opts.size),
                        ) { Text(label) }
                    }
                }
                Text(
                    if (proto == AppConfig.PROTO_WSS) "经服务器上的 HTTPS 反向代理（如 Caddy）转发给 frps，与网站共用 443 端口，流量与普通 HTTPS 无异。"
                    else "frps 直接监听端口，使用 frp 自带 TLS；需要服务器单独开放该端口。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.md), verticalAlignment = Alignment.Top) {
                    FormField(port, { port = it.filter(Char::isDigit) }, "端口", modifier = Modifier.weight(0.36f), number = true, textStyle = InlineNumeric, error = errPort.takeIf { showErrors })
                    FormField(token, { token = it }, "连接令牌", modifier = Modifier.weight(0.64f), secret = true)
                }
                Text("令牌即服务器 frps.toml 中的 auth.token。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

                if (proto == AppConfig.PROTO_TLS) {
                    TextButton(onClick = { advanced = !advanced }, contentPadding = PaddingValues(horizontal = Spacing.none)) {
                        Text("证书校验（可选）")
                        Icon(if (advanced) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, Modifier.size(Dimens.iconSmall))
                    }
                    AnimatedVisibility(advanced) {
                        Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                            FormField(sni, { sni = it }, "TLS serverName", supporting = "证书里的域名；留空则不设置")
                            FormField(
                                ca, { ca = it }, "信任的 CA 证书（PEM）",
                                placeholder = "-----BEGIN CERTIFICATE-----",
                                supporting = "填写后会校验服务器证书，防中间人",
                                error = errCa.takeIf { showErrors },
                                singleLine = false, minLines = 3, textStyle = LogText,
                            )
                        }
                    }
                }
            }

            FormGroup(Icons.Rounded.Public, "远程入口", "高级：不经统一入口、直接开放端口时使用") {
                FormField(remoteCustom, { remoteCustom = it.filter(Char::isDigit) }, "远程端口", number = true, textStyle = InlineNumeric, supporting = "服务器上为本机开放的端口；同一台服务器上每台手机用不同端口", error = errRemote.takeIf { showErrors })
                FormField(proxyName, { proxyName = it }, "代理名称（可选）", placeholder = "phone-socks5-${remotePort ?: "端口"}", supporting = "同一台服务器上必须唯一")
            }

            FormGroup(Icons.Rounded.Hub, "本机 SOCKS5", "只监听 127.0.0.1，由隧道转发出去") {
                FormField(localPort, { localPort = it.filter(Char::isDigit) }, "监听端口", number = true, textStyle = InlineNumeric, error = errLocal.takeIf { showErrors })
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.md), verticalAlignment = Alignment.Top) {
                    FormField(user, { user = it }, "用户名", modifier = Modifier.weight(1f))
                    FormField(pass, { pass = it }, "密码", modifier = Modifier.weight(1f), secret = true)
                }
                val authOn = user.isNotEmpty() && pass.isNotEmpty()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusDot(if (authOn) Level.OK else Level.WARN)
                    Spacer(Modifier.width(Spacing.sm))
                    Text(
                        if (authOn) "已启用用户名 / 密码认证" else "两项都填写才会启用认证；远程入口在公网可达，强烈建议设置",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(Spacing.lg))
        }
    }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("放弃未保存的修改？") },
            confirmButton = { TextButton(onClick = { confirmDiscard = false; onBack() }) { Text("放弃") } },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("继续编辑") } },
        )
    }
}

/** 表单分组：与设置页一致的卡片 + 图标徽标 + 标题/说明。 */
@Composable
private fun FormGroup(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, subtitle: String, content: @Composable () -> Unit) {
    SoftCard {
        Column(Modifier.padding(Spacing.card), verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconBadge(icon)
                Spacer(Modifier.width(Spacing.md))
                Column {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            content()
        }
    }
}
