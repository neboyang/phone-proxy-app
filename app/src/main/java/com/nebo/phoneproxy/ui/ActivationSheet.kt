package com.nebo.phoneproxy.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.nebo.phoneproxy.ui.theme.AppTheme
import com.nebo.phoneproxy.ui.theme.Dimens
import com.nebo.phoneproxy.ui.theme.Spacing

class ActivationActions(
    val copyCommand: () -> Unit,
    val recheck: () -> Unit,
    val rootActivate: () -> Unit,
    val shizuku: () -> Unit,
    val manual: () -> Unit,
)

/**
 * 激活一键换 IP。原理（与 Shizuku 相同）：Android 只允许 shell/root 身份切换飞行模式，
 * 所以由 adb 或 root 把 App 内置的小助手以 shell 身份启动起来，App 再请它代为执行。
 */
@Composable
fun ActivationSheet(s: UiState, a: ActivationActions, onDismiss: () -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = Spacing.xl).navigationBarsPadding().padding(bottom = Spacing.lg),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            Text("激活一键换 IP", style = MaterialTheme.typography.titleLarge)
            Text(
                "Android 只允许系统 shell 或 root 身份切换飞行模式。本应用内置了一个小助手：用电脑或 root 把它启动一次，之后就能在手机上一键换 IP，不需要安装其他应用。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (s.activation == Activation.HELPER || s.activation == Activation.SHIZUKU) {
                Surface(shape = MaterialTheme.shapes.medium, color = AppTheme.status.successContainer, contentColor = AppTheme.status.onSuccessContainer) {
                    Row(Modifier.fillMaxWidth().padding(Spacing.lg), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.CheckCircle, null)
                        Spacer(Modifier.width(Spacing.md))
                        Text(
                            if (s.activation == Activation.HELPER) "已激活：内置助手正在运行。手机重启后需要重新激活一次。" else "已激活：通过 Shizuku。",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }

            Method(Icons.Rounded.Computer, "用电脑激活", "推荐 · 每次开机后执行一次") {
                Numbered(1, "手机打开「开发者选项 → USB 调试」，用数据线连接电脑。")
                Numbered(2, "电脑安装 Android 官方 platform-tools，在终端执行：")
                CodeBlock(s.adbCommand, onCopy = a.copyCommand)
                Numbered(3, "看到 OK 后即可拔掉数据线，回到这里点「检测」。")
                FilledTonalButton(onClick = a.recheck) { Text("检测") }
            }

            if (s.rootPresent) {
                Method(Icons.Rounded.AdminPanelSettings, "用 root 激活", "已检测到 root · 开机后自动激活") {
                    Text("授予 root 权限后，助手会自动启动，无需电脑。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FilledTonalButton(onClick = a.rootActivate) { Text("立即激活") }
                }
            }

            if (s.shizukuInstalled) {
                Method(Icons.Rounded.Extension, "使用 Shizuku", if (s.shizukuRunning) "Shizuku 正在运行" else "Shizuku 未启动") {
                    Text("已安装 Shizuku 的用户，也可以直接授权本应用使用。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedButton(onClick = a.shizuku) { Text(if (s.shizukuRunning) "授权" else "打开 Shizuku") }
                }
            }

            TextButton(onClick = a.manual, modifier = Modifier.align(Alignment.End)) { Text("暂不激活，去系统设置手动切换") }
        }
    }
}

@Composable
private fun Method(icon: ImageVector, title: String, subtitle: String, content: @Composable () -> Unit) {
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(Spacing.lg), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconBadge(icon)
                Spacer(Modifier.width(Spacing.md))
                Column {
                    Text(title, style = MaterialTheme.typography.titleSmall)
                    Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.height(Spacing.xs))
            content()
        }
    }
}

@Composable
private fun Numbered(n: Int, text: String) {
    Row {
        Text("$n.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.width(Dimens.iconSmall + Spacing.xs))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}
