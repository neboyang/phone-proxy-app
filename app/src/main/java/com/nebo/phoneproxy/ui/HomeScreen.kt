package com.nebo.phoneproxy.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AirplanemodeActive
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.BatteryAlert
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.CellTower
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.nebo.phoneproxy.IpRotator
import com.nebo.phoneproxy.ui.theme.AppTheme
import com.nebo.phoneproxy.ui.theme.Dimens
import com.nebo.phoneproxy.ui.theme.InlineNumeric
import com.nebo.phoneproxy.ui.theme.Spacing

class HomeActions(
    val toggle: (Boolean) -> Unit,
    val refreshIp: () -> Unit,
    val rotate: () -> Unit,
    val openActivation: () -> Unit,
    val manualAirplane: () -> Unit,
    val scan: () -> Unit,
    val openConfig: () -> Unit,
    val battery: () -> Unit,
    val fixWifiChurn: () -> Unit,
    val copy: (String, String) -> Unit,
    val retryHub: () -> Unit = {},
    val update: () -> Unit = {},
)

@Composable
fun HomeScreen(s: UiState, a: HomeActions, contentPadding: PaddingValues, listState: LazyListState = rememberLazyListState()) {
    var confirmRotate by remember { mutableStateOf(false) }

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
        item { HeroCard(s, a) }

        s.banners.forEach { b ->
            item(key = b.kind.name) {
                when (b.kind) {
                    BannerKind.HUB_REMOVED -> Banner(Icons.Rounded.QrCodeScanner, b.text, Level.ERROR, b.action, a.scan)
                    BannerKind.HUB_DISABLED -> Banner(Icons.Rounded.Key, b.text, Level.WARN, b.action, {})
                    BannerKind.UPDATE -> Banner(Icons.Rounded.SystemUpdate, b.text, Level.IDLE, b.action, a.update)
                    BannerKind.HUB_ERROR -> Banner(Icons.Rounded.Wifi, b.text, Level.WARN, b.action, a.retryHub)
                    BannerKind.WIFI_CHURN -> Banner(Icons.Rounded.Wifi, b.text, Level.WARN, b.action, a.fixWifiChurn)
                    BannerKind.NOT_CONFIGURED -> Banner(Icons.Rounded.QrCodeScanner, b.text, Level.IDLE, b.action, a.scan)
                    BannerKind.NO_AUTH -> Banner(Icons.Rounded.Key, b.text, Level.WARN, b.action, a.openConfig)
                    BannerKind.BATTERY -> Banner(Icons.Rounded.BatteryAlert, b.text, Level.IDLE, b.action, a.battery)
                }
            }
        }

        item { RotateCard(s, onRotate = { confirmRotate = true }, onActivate = a.openActivation, onManual = a.manualAirplane) }
        item { PipelineCard(s) }
        item {
            // 三个色块等高（以最高的为准）
            Row(Modifier.height(androidx.compose.foundation.layout.IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                StatTile("活动连接", if (s.running) s.conns.toString() else "—", Modifier.weight(1f).fillMaxHeight())
                StatTile("本次流量", if (s.running) formatBytes(s.totalBytes) else "—", Modifier.weight(1f).fillMaxHeight())
                StatTile("隧道重连", if (s.running) s.reconnects.toString() else "—", Modifier.weight(1f).fillMaxHeight())
            }
        }
    }

    if (confirmRotate) {
        AlertDialog(
            onDismissRequest = { confirmRotate = false },
            icon = { Icon(Icons.Rounded.AirplanemodeActive, null) },
            title = { Text("更换出口 IP？") },
            text = { Text("手机会开关一次飞行模式，移动数据断开约 10–20 秒，正在使用代理的连接都会中断。") },
            confirmButton = { TextButton(onClick = { confirmRotate = false; a.rotate() }) { Text("更换") } },
            dismissButton = { TextButton(onClick = { confirmRotate = false }) { Text("取消") } },
        )
    }
}

/* ---------------- 主卡 ---------------- */

@Composable
private fun HeroCard(s: UiState, a: HomeActions) {
    val on = s.running
    val fg = if (on) AppTheme.heroOn else MaterialTheme.colorScheme.onSurface
    val muted = if (on) AppTheme.heroOnMuted else MaterialTheme.colorScheme.onSurfaceVariant
    val bg = if (on) Brush.linearGradient(AppTheme.heroGradient) else
        Brush.linearGradient(listOf(MaterialTheme.colorScheme.surfaceContainer, MaterialTheme.colorScheme.surfaceContainer))
    val arcColor = if (on) AppTheme.heroOn else MaterialTheme.colorScheme.outlineVariant

    Box(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.extraLarge).background(bg)) {
        // 停止时只留一点纹理，避免灰底上装饰抢眼
        SignalArcs(arcColor, if (on) 1f else 0.6f, Modifier.matchParentSize())
        Column(Modifier.padding(Spacing.card)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PulseDot(
                            color = when {
                                !on -> MaterialTheme.colorScheme.outline
                                s.healthy -> AppTheme.status.successContainer
                                else -> AppTheme.status.warningContainer
                            },
                            pulsing = on && s.healthy,
                        )
                        Spacer(Modifier.width(Spacing.sm))
                        Text(
                            if (on && s.startedAt > 0) "已运行 ${formatDuration(System.currentTimeMillis() - s.startedAt)}" else "代理服务",
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                            color = muted,
                        )
                    }
                    Spacer(Modifier.height(Spacing.xs))
                    Text(s.headline, style = MaterialTheme.typography.headlineMedium, color = fg)
                    Text(s.summary, style = MaterialTheme.typography.bodySmall, color = muted)
                }
                Spacer(Modifier.width(Spacing.sm))
                PowerButton(on, a.toggle)
            }

            Spacer(Modifier.height(Spacing.md))

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("蜂窝出口 IP", style = MaterialTheme.typography.labelMedium, color = muted, modifier = Modifier.weight(1f))
                if (s.egressProbing) {
                    Box(Modifier.size(Dimens.touchMin - Spacing.md), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(Dimens.iconSmall - Spacing.xxs), color = fg, strokeWidth = Spacing.xxs)
                    }
                } else if (on) {
                    IconButton(onClick = a.refreshIp, modifier = Modifier.size(Dimens.touchMin - Spacing.md)) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "刷新出口 IP", tint = muted, modifier = Modifier.size(Dimens.iconSmall))
                    }
                } else {
                    Spacer(Modifier.height(Dimens.touchMin - Spacing.md))
                }
            }
            val ip = s.egressIp
            if (ip != null) {
                // IP 独占整行宽度，放不下就逐级缩小字号，保证 15 位 IPv4 也能一行完整显示
                FitText(
                    ip,
                    style = MaterialTheme.typography.displaySmall,
                    color = fg,
                    modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "复制 IP") { a.copy(ip, " IP") },
                )
            } else {
                Text("—", style = MaterialTheme.typography.displaySmall, color = muted)
            }
            Text(s.egressHint, style = MaterialTheme.typography.bodySmall, color = muted)

            if (on) {
                Spacer(Modifier.height(Spacing.lg))
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xl)) {
                    RateChip(Icons.Rounded.ArrowUpward, "上行", s.rateUp, fg, muted)
                    RateChip(Icons.Rounded.ArrowDownward, "下行", s.rateDown, fg, muted)
                }
            }
        }
    }
}

/** 主卡右上角的装饰信号弧（与启动图标同一图形语言），低透明度不抢内容。 */
@Composable
private fun SignalArcs(color: Color, strength: Float, modifier: Modifier) {
    Canvas(modifier) {
        val c = Offset(size.width - 20.dp.toPx(), 20.dp.toPx())
        listOf(64.dp to 0.07f, 108.dp to 0.05f, 152.dp to 0.035f).forEach { (r, alpha) ->
            val rp = r.toPx()
            drawArc(
                color = color.copy(alpha = alpha * strength),
                startAngle = 90f, sweepAngle = 90f, useCenter = false,
                topLeft = Offset(c.x - rp, c.y - rp), size = Size(rp * 2, rp * 2),
                style = Stroke(width = 12.dp.toPx(), cap = StrokeCap.Round),
            )
        }
    }
}

@Composable
private fun PulseDot(color: Color, pulsing: Boolean) {
    val t = rememberInfiniteTransition(label = "pulse")
    val k by t.animateFloat(0f, 1f, infiniteRepeatable(tween(1600, easing = LinearEasing)), label = "k")
    Box(Modifier.size(Dimens.statusDot * 2), contentAlignment = Alignment.Center) {
        if (pulsing) {
            Box(Modifier.size(Dimens.statusDot * 2).scale(0.5f + k).background(color.copy(alpha = (1 - k) * 0.5f), CircleShape))
        }
        Box(Modifier.size(Dimens.statusDot).background(color, CircleShape))
    }
}

@Composable
private fun PowerButton(on: Boolean, onToggle: (Boolean) -> Unit) {
    val bg by animateColorAsState(if (on) AppTheme.heroOn else MaterialTheme.colorScheme.primary, label = "pbg")
    val fg by animateColorAsState(if (on) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.onPrimary, label = "pfg")
    val t = rememberInfiniteTransition(label = "halo")
    val k by t.animateFloat(0f, 1f, infiniteRepeatable(tween(2200, easing = LinearEasing), RepeatMode.Restart), label = "hk")
    Box(Modifier.size(Dimens.powerButton + Spacing.xl), contentAlignment = Alignment.Center) {
        if (on) {
            // 运行中：向外扩散的光环，表达“正在转发”
            Box(
                Modifier.size(Dimens.powerButton).scale(1f + 0.32f * k)
                    .background(AppTheme.heroOn.copy(alpha = 0.28f * (1 - k)), CircleShape)
            )
        }
        Surface(
            onClick = { onToggle(!on) },
            shape = CircleShape,
            color = bg,
            contentColor = fg,
            shadowElevation = if (on) Spacing.sm else Spacing.xxs,
            modifier = Modifier.size(Dimens.powerButton).semantics {
                contentDescription = "代理总开关"
                stateDescription = if (on) "已开启" else "已关闭"
            },
        ) {
            Box(contentAlignment = Alignment.Center) { Icon(Icons.Rounded.PowerSettingsNew, null, Modifier.size(Dimens.powerIcon)) }
        }
    }
}

@Composable
private fun RateChip(icon: ImageVector, label: String, bytesPerSec: Long, fg: Color, muted: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = label, tint = muted, modifier = Modifier.size(Dimens.iconSmall - Spacing.xxs))
        Spacer(Modifier.width(Spacing.xs))
        Text("${formatBytes(bytesPerSec)}/s", style = InlineNumeric, color = fg)
    }
}

/* ---------------- 换 IP ---------------- */

@Composable
private fun RotateCard(s: UiState, onRotate: () -> Unit, onActivate: () -> Unit, onManual: () -> Unit) {
    SoftCard {
        Column(Modifier.padding(Spacing.card)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconBadge(Icons.Rounded.AirplanemodeActive)
                Spacer(Modifier.width(Spacing.md))
                Column(Modifier.weight(1f)) {
                    Text("更换出口 IP", style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (s.activation == Activation.NONE) "激活后可一键切换飞行模式换 IP" else "自动开关飞行模式，运营商重新分配地址",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            val r = s.rotation
            AnimatedVisibility(r !is IpRotator.State.Idle) {
                Column(Modifier.padding(top = Spacing.lg)) {
                    when (r) {
                        is IpRotator.State.Running -> {
                            val idx = r.step.ordinal + 1
                            val total = IpRotator.Step.values().size
                            LinearProgressIndicator(
                                progress = { idx / total.toFloat() },
                                modifier = Modifier.fillMaxWidth().clip(CircleShape),
                                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            )
                            Spacer(Modifier.height(Spacing.sm))
                            Text("第 $idx/$total 步 · ${r.step.label}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        is IpRotator.State.Done -> Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                            Column(Modifier.fillMaxWidth().padding(Spacing.md)) {
                                // 上下两行而不是横排：两个 15 位 IP 横排在窄屏上必然折行
                                IpLine("原 IP", r.oldIp ?: "未知", MaterialTheme.colorScheme.onSurfaceVariant)
                                IpLine("新 IP", r.newIp, if (r.changed) AppTheme.status.success else MaterialTheme.colorScheme.onSurface)
                                Spacer(Modifier.height(Spacing.xs))
                                Text(
                                    if (r.changed) "已更换 · 用时 ${"%.1f".format(r.tookMs / 1000f)} 秒" else "运营商分配了同一个 IP，可以再试一次",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (r.changed) AppTheme.status.success else AppTheme.status.warning,
                                )
                            }
                        }
                        is IpRotator.State.Failed -> Text(r.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        IpRotator.State.Idle -> Unit
                    }
                }
            }

            Spacer(Modifier.height(Spacing.lg))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (s.activation != Activation.NONE) {
                    FilledTonalButton(onClick = onRotate, enabled = !s.rotating) {
                        Icon(Icons.Rounded.Refresh, null, Modifier.size(Dimens.iconSmall))
                        Spacer(Modifier.width(Spacing.sm))
                        Text(if (s.rotating) "正在更换…" else "一键换 IP")
                    }
                } else {
                    FilledTonalButton(onClick = onActivate) { Text("激活换 IP") }
                    Spacer(Modifier.width(Spacing.sm))
                    TextButton(onClick = onManual) { Text("手动切换") }
                }
            }
        }
    }
}

/* ---------------- 链路图 ---------------- */

@Composable
private fun PipelineCard(s: UiState) {
    SoftCard {
        Column(Modifier.padding(horizontal = Spacing.card, vertical = Spacing.lg)) {
            Text("链路", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(Spacing.lg))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                s.pipeline.forEachIndexed { i, n ->
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.fillMaxWidth().height(Dimens.node), contentAlignment = Alignment.Center) {
                            // 节点之间的连线：相邻两个节点都正常时用成功色
                            val okLeft = i > 0 && s.pipeline[i - 1].level == Level.OK && n.level == Level.OK
                            val okRight = i < s.pipeline.lastIndex && n.level == Level.OK && s.pipeline[i + 1].level == Level.OK
                            val ok = AppTheme.status.success.copy(alpha = 0.55f)
                            val idle = MaterialTheme.colorScheme.outlineVariant
                            Row(Modifier.fillMaxWidth()) {
                                Box(Modifier.weight(1f).height(Spacing.xxs).background(if (i == 0) Color.Transparent else if (okLeft) ok else idle))
                                Box(Modifier.weight(1f).height(Spacing.xxs).background(if (i == s.pipeline.lastIndex) Color.Transparent else if (okRight) ok else idle))
                            }
                            NodeIcon(n)
                        }
                        Spacer(Modifier.height(Spacing.sm))
                        Text(n.label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface, textAlign = TextAlign.Center)
                    }
                }
            }
            // 只把“有问题的节点”的说明拿出来；全部正常时显示隧道去向
            val problem = s.pipeline.firstOrNull { it.level == Level.ERROR || it.level == Level.WARN }
            Spacer(Modifier.height(Spacing.md))
            Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(horizontal = Spacing.md, vertical = Spacing.sm), verticalAlignment = Alignment.CenterVertically) {
                    StatusDot(problem?.level ?: if (s.running) Level.OK else Level.IDLE)
                    Spacer(Modifier.width(Spacing.sm))
                    Text(
                        when {
                            problem != null -> "${problem.label}：${problem.detail}"
                            s.running -> s.pipeline.first { it.kind == NodeKind.TUNNEL }.detail
                            else -> "服务未运行"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun NodeIcon(n: PipeNode) {
    val icon = when (n.kind) {
        NodeKind.CELL -> Icons.Rounded.CellTower
        NodeKind.SOCKS -> Icons.Rounded.Hub
        NodeKind.TUNNEL -> Icons.Rounded.Route
        NodeKind.REMOTE -> Icons.Rounded.Public
    }
    val (bg, fg) = when (n.level) {
        Level.OK -> AppTheme.status.successContainer to AppTheme.status.onSuccessContainer
        Level.WARN -> AppTheme.status.warningContainer to AppTheme.status.onWarningContainer
        Level.ERROR -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
        Level.IDLE -> MaterialTheme.colorScheme.surfaceContainerHighest to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Box(
        Modifier.size(Dimens.node).background(bg, CircleShape).semantics { contentDescription = "${n.label}：${n.detail}" },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, Modifier.size(Dimens.iconSmall + Spacing.xxs), tint = fg) }
}

/** 换 IP 结果的一行：固定宽度的小标签 + 单行 IP（不折行，极端窄屏时省略号截断）。 */
@Composable
private fun IpLine(label: String, ip: String, color: androidx.compose.ui.graphics.Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(48.dp))
        Text(ip, style = InlineNumeric, color = color, maxLines = 1, softWrap = false, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    }
}
