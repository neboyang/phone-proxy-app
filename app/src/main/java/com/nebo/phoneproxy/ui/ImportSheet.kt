package com.nebo.phoneproxy.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.nebo.phoneproxy.AppConfig
import com.nebo.phoneproxy.ConfigLink
import com.nebo.phoneproxy.ui.theme.Dimens
import com.nebo.phoneproxy.ui.theme.InlineNumeric
import com.nebo.phoneproxy.ui.theme.Spacing

/** 扫码/链接导入前的确认：展示将要写入的关键信息（密钥打码），确认后写入并按需重启服务。 */
@Composable
fun ImportSheet(item: ConfigLink.Imported, serviceRunning: Boolean, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val c = item.config
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(horizontal = Spacing.xl).navigationBarsPadding().padding(bottom = Spacing.lg)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconBadge(Icons.Rounded.Dns)
                Spacer(Modifier.width(Spacing.md))
                Column {
                    Text("导入配置", style = MaterialTheme.typography.titleLarge)
                    Text(item.name, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.height(Spacing.lg))
            Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.fillMaxWidth().padding(Spacing.lg), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    Kv("服务器", "${c.serverAddr}:${c.serverPort}")
                    Kv("传输方式", if (c.transportProtocol == AppConfig.PROTO_WSS) "WSS（443 反代）" else "TLS 直连")
                    Kv("远程入口端口", c.remotePort.toString())
                    Kv("SOCKS5 认证", if (c.socksAuthEnabled) "${c.socksUser} / ••••••" else "无")
                    Kv("token", "••••••" + c.authToken.takeLast(4))
                }
            }
            Spacer(Modifier.height(Spacing.md))
            Text(
                if (serviceRunning) "导入后会自动重启代理服务使配置生效。" else "导入后打开代理开关即可使用。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(Spacing.xl))
            Button(onClick = onConfirm, modifier = Modifier.fillMaxWidth().height(Dimens.touchMin)) { Text("导入并应用") }
            TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("取消") }
        }
    }
}

@Composable
private fun Kv(k: String, v: String) {
    Row {
        Text(k, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(0.42f))
        Text(v, style = InlineNumeric, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(0.58f))
    }
}
