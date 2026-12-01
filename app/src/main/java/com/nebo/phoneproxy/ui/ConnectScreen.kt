package com.nebo.phoneproxy.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.PhoneIphone
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import com.nebo.phoneproxy.ui.theme.Dimens
import com.nebo.phoneproxy.ui.theme.InlineNumeric
import com.nebo.phoneproxy.ui.theme.Spacing

/** “接入”页：告诉用户（和他的其他设备）怎么用这台手机的代理。 */
@Composable
fun ConnectScreen(s: UiState, onScan: () -> Unit, copy: (String, String) -> Unit, contentPadding: PaddingValues, listState: LazyListState = rememberLazyListState()) {
    if (!s.configured) {
        EmptyConnect(onScan, contentPadding)
        return
    }
    val c = s.config
    val hub = s.hub
    // 已加入服务器：所有人都走统一入口，用户名 = 账号-本机代号，密码 = 账号自己的密码
    val gw = s.gateway ?: "${c.serverAddr.trim()}:21080"
    val host = if (hub != null) gw.substringBeforeLast(':') else c.serverAddr.trim()
    val port = if (hub != null) gw.substringAfterLast(':').toIntOrNull() ?: 21080 else c.remotePort
    val user = if (hub != null) "你的账号-${hub.slug}" else c.socksUser
    val pass = if (hub != null) "账号密码" else c.socksPass
    val auth = hub != null || c.socksAuthEnabled
    val cred = if (hub != null) "账号-${hub.slug}:密码@" else if (auth) "$user:$pass@" else ""
    var showQr by rememberSaveable { mutableStateOf(false) }
    var reveal by rememberSaveable { mutableStateOf(false) }

    LazyColumn(
        Modifier.fillMaxSize(),
        state = listState,
        contentPadding = PaddingValues(
            start = Spacing.gutter, end = Spacing.gutter,
            top = contentPadding.calculateTopPadding() + Spacing.xs,
            bottom = contentPadding.calculateBottomPadding() + Spacing.xl,
        ),
        verticalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        item {
            SoftCard {
                Column(Modifier.padding(Spacing.card)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (hub != null) "统一入口${s.nodeName?.let { "（$it）" } ?: ""} · 本机代号 ${hub.slug}" else "远程入口", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                        StatusPill(
                            when { !s.running -> "服务未运行"; s.pipeline.last().level == Level.OK -> "可以使用"; else -> "隧道未连接" },
                            when { !s.running -> Level.IDLE; s.pipeline.last().level == Level.OK -> Level.OK; else -> Level.WARN },
                        )
                    }
                    Spacer(Modifier.height(Spacing.sm))
                    FitText("$host:$port", style = MaterialTheme.typography.headlineSmall.merge(InlineNumeric.copy(fontSize = MaterialTheme.typography.headlineSmall.fontSize)), minSize = 13.sp)
                    Spacer(Modifier.height(Spacing.md))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    InfoRow("协议", "SOCKS5 / HTTP（同一端口）", onCopy = null)
                    InfoRow("地址", host) { copy(host, "地址") }
                    InfoRow("端口", port.toString()) { copy(port.toString(), "端口") }
                    if (hub != null) {
                        InfoRow("用户名", user, onCopy = null)
                        InfoRow("密码", "账号自己的密码", onCopy = null)
                        Spacer(Modifier.height(Spacing.sm))
                        Text(
                            "账号由管理员在后台创建并分配可用手机。用户名写成「账号-${hub.slug}」就固定走本机的 IP；同一个账号换成别的代号，就走别的手机。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else if (auth) {
                        InfoRow("用户名", user) { copy(user, "用户名") }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            InfoRow("密码", if (reveal) pass else "•".repeat(10), Modifier.weight(1f)) { copy(pass, "密码") }
                            IconButton(onClick = { reveal = !reveal }) {
                                Icon(if (reveal) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, contentDescription = if (reveal) "隐藏密码" else "显示密码", Modifier.size(Dimens.iconSmall), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    } else {
                        InfoRow("认证", "未设置密码（不安全）", onCopy = null)
                    }
                    if (hub == null) Spacer(Modifier.height(Spacing.lg))
                    if (hub == null) Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        FilledTonalButton(onClick = { showQr = !showQr }) {
                            Icon(Icons.Rounded.QrCode2, null, Modifier.size(Dimens.iconSmall))
                            Spacer(Modifier.width(Spacing.sm))
                            Text(if (showQr) "收起二维码" else "显示二维码")
                        }
                        OutlinedButton(onClick = { s.clientUri?.let { copy(it, "连接链接") } }) {
                            Icon(Icons.Rounded.ContentCopy, null, Modifier.size(Dimens.iconSmall))
                            Spacer(Modifier.width(Spacing.sm))
                            Text("复制链接")
                        }
                    }
                    AnimatedVisibility(showQr && s.clientUri != null) {
                        Column(Modifier.fillMaxWidth().padding(top = Spacing.lg), horizontalAlignment = Alignment.CenterHorizontally) {
                            QrImage(s.clientUri ?: "")
                            Spacer(Modifier.height(Spacing.sm))
                            Text(
                                "用 Shadowrocket、v2rayNG、NekoBox 等客户端扫码即可添加",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }
        }

        item { SectionHeader("在你的设备上使用") }
        item {
            Guide(Icons.Rounded.Language, "电脑浏览器", "Chrome / Edge 安装 SwitchyOmega（或 ZeroOmega）扩展") {
                Step("新建情景模式 → 代理服务器，协议选 SOCKS5，填写上面的地址和端口。")
                Step("SwitchyOmega 不支持 SOCKS5 密码：浏览器场景建议改用 Clash Verge 等桌面客户端（见下方 Clash 配置），由它连接本代理。")
            }
        }
        item {
            Guide(Icons.Rounded.Computer, "Clash / Mihomo", "Clash Verge、Clash Meta 等桌面与安卓客户端") {
                Step("在配置文件的 proxies 中加入：")
                CodeBlock(
                    "proxies:\n  - name: phone-proxy\n    type: socks5\n    server: $host\n    port: $port" +
                        (if (auth) "\n    username: $user\n    password: $pass" else "") + "\n    udp: false",
                    onCopy = {
                        copy(
                            "  - name: phone-proxy\n    type: socks5\n    server: $host\n    port: $port" +
                                (if (auth) "\n    username: $user\n    password: $pass" else "") + "\n    udp: false",
                            "Clash 配置",
                        )
                    },
                )
            }
        }
        item {
            Guide(Icons.Rounded.PhoneIphone, "iPhone / iPad", "系统 Wi‑Fi 代理（无需装 App），或 Shadowrocket") {
                Step("方式一（系统自带，HTTP 代理）：设置 → 无线局域网 → 点当前 Wi‑Fi 右侧 ⓘ → 配置代理 → 手动。服务器填上面的地址，端口填 $port，打开「鉴定」并填写用户名和密码。")
                Step("注意：系统代理只对这个 Wi‑Fi 生效；iPhone 用移动数据时不走代理。")
                Step("方式二（Shadowrocket）：点上方「显示二维码」，在 Shadowrocket 首页右上角扫码即可添加；或手动添加 Socks5 节点。")
            }
        }
        item {
            Guide(Icons.Rounded.PhoneAndroid, "安卓手机", "v2rayNG / NekoBox / Clash Meta for Android") {
                Step("扫描上方二维码，或手动添加 SOCKS 服务器并填写账号密码。")
            }
        }
        item {
            Guide(Icons.Rounded.Terminal, "命令行", "curl，测试出口 IP") {
                val cmd = "curl --socks5-hostname $cred$host:$port https://myip.ipip.net"
                CodeBlock(cmd, onCopy = { copy(cmd, "命令") })
                Step("返回的 IP 应该是本页「概览」里显示的蜂窝出口 IP。")
            }
        }
        item {
            Guide(Icons.Rounded.Code, "程序中使用", "Python requests 示例（需 pip install requests[socks]）") {
                val py = "proxies = {\"http\": \"socks5h://$cred$host:$port\",\n           \"https\": \"socks5h://$cred$host:$port\"}\nrequests.get(\"https://myip.ipip.net\", proxies=proxies)"
                CodeBlock(py, onCopy = { copy(py, "代码") })
            }
        }

        item { SectionHeader("注意事项") }
        item {
            SoftCard {
                Column(Modifier.padding(Spacing.card), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    Tip("请使用「远程解析 DNS」（socks5h / --socks5-hostname），否则域名会在你的设备本地解析，可能泄露真实位置。")
                    Tip("只支持 TCP。UDP（如 QUIC、部分游戏和语音）不经过本代理，浏览器会自动退回 TCP。")
                    Tip("出口 IP 就是这台手机的移动数据 IP，可在「概览」一键更换。")
                    Tip("账号密码相当于这台手机的上网凭证，请勿外传。")
                }
            }
        }
    }
}

@Composable
private fun EmptyConnect(onScan: () -> Unit, contentPadding: PaddingValues) {
    Box(Modifier.fillMaxSize().padding(contentPadding).padding(Spacing.xl), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                Modifier.size(Dimens.powerButton + Spacing.xl)
                    .then(Modifier),
                contentAlignment = Alignment.Center,
            ) {
                IconBadge(Icons.Rounded.QrCodeScanner, Modifier.size(Dimens.powerButton))
            }
            Spacer(Modifier.height(Spacing.lg))
            Text("还没有配置服务器", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(Spacing.xs))
            Text(
                "打开服务器上的配置页，用本 App 扫描二维码，即可完成全部设置。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(Spacing.xl))
            Button(onClick = onScan) {
                Icon(Icons.Rounded.QrCodeScanner, null, Modifier.size(Dimens.iconSmall))
                Spacer(Modifier.width(Spacing.sm))
                Text("扫码配置")
            }
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String, modifier: Modifier = Modifier, onCopy: (() -> Unit)?) {
    Row(
        modifier.fillMaxWidth()
            .then(if (onCopy != null) Modifier.clickable(onClickLabel = "复制$label", onClick = onCopy) else Modifier)
            .padding(vertical = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(Dimens.powerButton))
        Text(value, style = InlineNumeric, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
        if (onCopy != null) Icon(Icons.Rounded.ContentCopy, null, Modifier.size(Dimens.iconSmall - Spacing.xxs), tint = MaterialTheme.colorScheme.outline)
    }
}

@Composable
private fun Guide(icon: ImageVector, title: String, subtitle: String, content: @Composable () -> Unit) {
    var open by rememberSaveable(title) { mutableStateOf(false) }
    SoftCard {
        Column {
            Row(
                Modifier.fillMaxWidth().clickable { open = !open }.padding(horizontal = Spacing.card, vertical = Spacing.lg),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconBadge(icon)
                Spacer(Modifier.width(Spacing.md))
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleSmall)
                    Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, contentDescription = if (open) "收起" else "展开", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            AnimatedVisibility(open) {
                Column(
                    Modifier.padding(start = Spacing.card, end = Spacing.card, bottom = Spacing.lg),
                    verticalArrangement = Arrangement.spacedBy(Spacing.sm),
                ) { content() }
            }
        }
    }
}

@Composable
private fun Step(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
}

@Composable
private fun Tip(text: String) {
    Row {
        Icon(Icons.Rounded.Info, null, Modifier.padding(top = Spacing.xxs).size(Dimens.iconSmall - Spacing.xxs), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(Spacing.sm))
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
