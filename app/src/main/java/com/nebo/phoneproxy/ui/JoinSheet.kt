package com.nebo.phoneproxy.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.nebo.phoneproxy.hub.HubClient
import com.nebo.phoneproxy.ui.theme.Dimens
import com.nebo.phoneproxy.ui.theme.InlineNumeric
import com.nebo.phoneproxy.ui.theme.Spacing

/** 扫到“加入二维码”后的确认：可改本机名称；点“加入”后联网注册，期间显示进度与错误。 */
@Composable
fun JoinSheet(
    join: HubClient.Join,
    defaultName: String,
    alreadyJoinedHost: String?,
    busy: Boolean,
    error: String?,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var name by remember { mutableStateOf(defaultName) }
    val host = join.hub.removePrefix("https://").substringBefore('/')
    ModalBottomSheet(onDismissRequest = { if (!busy) onDismiss() }, sheetState = sheet, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(horizontal = Spacing.xl).navigationBarsPadding().padding(bottom = Spacing.lg)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconBadge(Icons.Rounded.Hub)
                Spacer(Modifier.width(Spacing.md))
                Column {
                    Text("加入服务器", style = MaterialTheme.typography.titleLarge)
                    Text(host, style = InlineNumeric, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.height(Spacing.lg))
            Text(
                "加入后，本机的移动数据 IP 会成为这台服务器上的一个代理节点。服务器会自动分配隧道参数和本机代号，管理员可以在后台把它分配给不同的账号使用。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (alreadyJoinedHost != null) {
                Spacer(Modifier.height(Spacing.sm))
                Text(
                    if (alreadyJoinedHost == host) "本机已加入该服务器，重新加入会保留原来的代号。" else "本机当前已加入 $alreadyJoinedHost，加入新服务器后将不再连接原服务器。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Spacer(Modifier.height(Spacing.lg))
            FormField(name, { name = it.take(24) }, "本机名称", supporting = "在管理后台里显示，方便区分多台手机")
            if (error != null) {
                Spacer(Modifier.height(Spacing.sm))
                Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer) {
                    Text(error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth().padding(Spacing.md))
                }
            }
            Spacer(Modifier.height(Spacing.xl))
            Button(
                onClick = { onConfirm(name.trim().ifEmpty { defaultName }) },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().height(Dimens.touchMin),
            ) {
                if (busy) {
                    CircularProgressIndicator(Modifier.size(Dimens.iconSmall), strokeWidth = Spacing.xxs, color = MaterialTheme.colorScheme.onPrimary)
                    Spacer(Modifier.width(Spacing.sm))
                    Text("正在加入…")
                } else Text("加入")
            }
            TextButton(onClick = onDismiss, enabled = !busy, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("取消") }
        }
    }
}
