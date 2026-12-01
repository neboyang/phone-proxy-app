package com.nebo.phoneproxy.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import com.nebo.phoneproxy.R
import com.nebo.phoneproxy.ui.theme.Dimens
import com.nebo.phoneproxy.ui.theme.LogText
import com.nebo.phoneproxy.ui.theme.Spacing

data class License(val title: String, val url: String, val note: String, val text: String)

@Composable
fun AboutScreen(version: String, frpVersion: String, notice: String, licenses: List<License>, onBack: () -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("关于", style = MaterialTheme.typography.titleLarge) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回") } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
        containerColor = MaterialTheme.colorScheme.surface,
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState())
                .padding(horizontal = Spacing.gutter, vertical = Spacing.sm),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = Spacing.sm)) {
                Box(
                    Modifier.size(Dimens.powerButton - Spacing.sm)
                        .background(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.shapes.large),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(painterResource(R.drawable.ic_launcher_foreground), contentDescription = null, Modifier.size(Dimens.powerButton))
                }
                Spacer(Modifier.width(Spacing.lg))
                Column {
                    Text("Phone Proxy", style = MaterialTheme.typography.headlineSmall)
                    Text("版本 $version · 内置 frpc $frpVersion", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Text(
                "把手机的蜂窝网络做成 SOCKS5 代理，并通过 frp 隧道映射到你自己的服务器。",
                style = MaterialTheme.typography.bodyMedium,
            )
            if (notice.isNotBlank()) {
                Text(notice.trim(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            SectionHeader("开源许可")
            licenses.forEach { LicenseCard(it) }
            Spacer(Modifier.height(Spacing.xl))
        }
    }
}

@Composable
private fun LicenseCard(l: License) {
    var open by rememberSaveable(l.title) { mutableStateOf(false) }
    SoftCard {
        Column(Modifier.padding(start = Spacing.card, end = Spacing.sm, top = Spacing.lg, bottom = Spacing.sm)) {
            Text(l.title, style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(Spacing.xxs))
            Text(l.url, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            if (l.note.isNotBlank()) {
                Spacer(Modifier.height(Spacing.xs))
                Text(l.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = { open = !open }) {
                Text(if (open) "收起许可证全文" else "查看许可证全文")
                Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, Modifier.size(Dimens.iconSmall))
            }
            AnimatedVisibility(open) {
                Text(l.text, style = LogText, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(end = Spacing.md, bottom = Spacing.md))
            }
        }
    }
}
