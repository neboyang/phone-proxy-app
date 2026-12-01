package com.nebo.phoneproxy.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.AirplanemodeActive
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.RocketLaunch
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.nebo.phoneproxy.AppConfig
import com.nebo.phoneproxy.ui.theme.AppTheme
import com.nebo.phoneproxy.ui.theme.Dimens
import com.nebo.phoneproxy.ui.theme.Spacing

class SettingsActions(
    val scan: () -> Unit,
    val leaveHub: () -> Unit = {},
    val editConfig: () -> Unit,
    val openActivation: () -> Unit,
    val setAutoStart: (Boolean) -> Unit,
    val battery: () -> Unit,
    val huaweiStartup: () -> Unit,
    val fixDataAlwaysOn: () -> Unit,
    val logs: () -> Unit,
    val about: () -> Unit,
    val checkUpdate: () -> Unit = {},
)

@Composable
fun SettingsTab(s: UiState, a: SettingsActions, contentPadding: PaddingValues, listState: LazyListState = rememberLazyListState()) {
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
        // 当前配置
        item {
            SoftCard {
                Column(Modifier.padding(Spacing.card)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconBadge(Icons.Rounded.Dns)
                        Spacer(Modifier.width(Spacing.md))
                        Column(Modifier.weight(1f)) {
                            val hub = s.hub
                            Text(
                                when {
                                    hub != null -> hub.name.ifBlank { "已加入服务器" }
                                    s.configured -> s.profileName ?: "手动配置"
                                    else -> "尚未加入服务器"
                                },
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                when {
                                    hub != null -> "已加入 ${hub.hubHost} · 本机代号 ${hub.slug}" + (s.nodeName?.let { " · 节点 $it" } ?: "") + if (!s.hubEnabled) " · 已被停用" else ""
                                    s.configured -> "${s.config.serverAddr.trim()} · ${if (s.config.transportProtocol == AppConfig.PROTO_WSS) "WSS" else "TLS"} · 端口 ${s.config.remotePort}"
                                    else -> "扫描服务器主页上的「加入二维码」，一步完成设置"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Spacer(Modifier.height(Spacing.lg))
                    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        Button(onClick = a.scan) {
                            Icon(Icons.Rounded.QrCodeScanner, null, Modifier.size(Dimens.iconSmall))
                            Spacer(Modifier.width(Spacing.sm))
                            Text(if (s.hub != null) "重新扫码" else "扫码加入")
                        }
                        if (s.hub != null) {
                            OutlinedButton(onClick = a.leaveHub) { Text("退出服务器") }
                        } else {
                            OutlinedButton(onClick = a.editConfig) {
                                Icon(Icons.Rounded.Edit, null, Modifier.size(Dimens.iconSmall))
                                Spacer(Modifier.width(Spacing.sm))
                                Text("手动配置")
                            }
                        }
                    }
                }
            }
        }

        item { SectionHeader("换 IP") }
        item {
            SoftCard {
                SettingRow(
                    Icons.Rounded.AirplanemodeActive,
                    "一键换 IP 授权",
                    when (s.activation) {
                        Activation.HELPER -> if (s.helperOutdated) "内置助手正在升级" else "已激活 · 内置助手运行中"
                        Activation.ROOT -> "已检测到 root，首次换 IP 时自动激活"
                        Activation.SHIZUKU -> "已激活 · 通过 Shizuku"
                        Activation.NONE -> "未激活，点此查看激活方法"
                    },
                    onClick = a.openActivation,
                    trailing = { StatusDot(if (s.activation == Activation.NONE) Level.IDLE else Level.OK) },
                )
            }
        }

        item { SectionHeader("后台运行") }
        item {
            SoftCard {
                Column {
                    SettingRow(
                        Icons.Rounded.PowerSettingsNew, "开机自动启动",
                        "开机或 App 升级后，自动恢复上次开启的代理",
                        onClick = { a.setAutoStart(!s.autoStart) },
                        trailing = { Switch(checked = s.autoStart, onCheckedChange = a.setAutoStart) },
                    )
                    Divider()
                    SettingRow(
                        Icons.Rounded.BatteryChargingFull, "忽略电池优化",
                        if (s.batteryOk) "已允许，系统不会因省电结束代理" else "未允许，后台可能被系统结束",
                        onClick = if (s.batteryOk) null else a.battery,
                        trailing = { StateText(s.batteryOk, "去允许") },
                    )
                    if (s.isHuawei) {
                        Divider()
                        SettingRow(
                            Icons.Rounded.RocketLaunch, "应用启动管理",
                            "华为/荣耀：把本应用改为「手动管理」并打开自启动、关联启动、后台活动",
                            onClick = a.huaweiStartup,
                        )
                    }
                    Divider()
                    SettingRow(
                        Icons.Rounded.SignalCellularAlt, "始终开启移动数据",
                        when (s.dataAlwaysOn) {
                            true -> "已开启，连着 WLAN 时出口 IP 也保持稳定"
                            false -> "未开启：连着 WLAN 时出口 IP 会频繁变化"
                            null -> "无法读取该开关"
                        },
                        onClick = if (s.dataAlwaysOn == true) null else a.fixDataAlwaysOn,
                        trailing = { StateText(s.dataAlwaysOn == true, if (s.activation == Activation.NONE) "去设置" else "一键开启") },
                    )
                }
            }
        }

        item { SectionHeader("其他") }
        item {
            SoftCard {
                Column {
                    SettingRow(Icons.AutoMirrored.Rounded.ReceiptLong, "运行日志", "${s.logLines.size} 条，排查问题时查看", onClick = a.logs)
                    Divider()
                    SettingRow(
                        Icons.Rounded.SystemUpdate,
                        "检查更新",
                        when (val u = s.update) {
                            is com.nebo.phoneproxy.update.UpdateChecker.State.Checking -> "正在检查…"
                            is com.nebo.phoneproxy.update.UpdateChecker.State.UpToDate -> "当前 ${com.nebo.phoneproxy.BuildConfig.VERSION_NAME}，已是最新版本"
                            is com.nebo.phoneproxy.update.UpdateChecker.State.Available -> "发现新版本 ${u.release.version}，点此下载"
                            is com.nebo.phoneproxy.update.UpdateChecker.State.Downloading -> "正在下载 ${u.release.version} · ${u.percent}%"
                            is com.nebo.phoneproxy.update.UpdateChecker.State.ReadyToInstall -> "新版本 ${u.release.version} 已下载，点此安装"
                            is com.nebo.phoneproxy.update.UpdateChecker.State.Failed -> u.message
                            else -> "当前版本 ${com.nebo.phoneproxy.BuildConfig.VERSION_NAME}"
                        },
                        onClick = a.checkUpdate,
                    )
                    Divider()
                    SettingRow(Icons.Rounded.Info, "关于", "版本、开源许可", onClick = a.about)
                }
            }
        }
    }
}

@Composable
private fun Divider() {
    HorizontalDivider(Modifier.padding(start = Spacing.card + Dimens.icon + Spacing.lg), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
}

@Composable
private fun StateText(ok: Boolean, action: String) {
    if (ok) Text("已完成", style = MaterialTheme.typography.labelLarge, color = AppTheme.status.success)
    else Text(action, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
}
