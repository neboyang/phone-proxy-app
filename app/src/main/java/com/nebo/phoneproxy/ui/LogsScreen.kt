package com.nebo.phoneproxy.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.nebo.phoneproxy.ui.theme.LogText
import com.nebo.phoneproxy.ui.theme.Spacing

private val FILTERS = listOf(
    "全部" to null,
    "隧道" to setOf("frpc"),
    "蜂窝" to setOf("cell", "net", "ip"),
    "代理" to setOf("socks"),
    "换 IP" to setOf("air", "helper"),
    "服务" to setOf("svc"),
)

/** 运行日志：按类别筛选，新日志自动滚到底部，可一键复制。 */
@Composable
fun LogsScreen(lines: List<String>, onCopy: (String) -> Unit, onBack: () -> Unit) {
    var filter by rememberSaveable { mutableStateOf(0) }
    val tags = FILTERS[filter].second
    val shown = if (tags == null) lines else lines.filter { l -> tags.any { l.contains("[$it]") } }
    val list = rememberLazyListState()
    LaunchedEffect(shown.size) { if (shown.isNotEmpty()) list.scrollToItem(shown.lastIndex) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("运行日志", style = MaterialTheme.typography.titleLarge) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回") } },
                actions = { IconButton(onClick = { onCopy(shown.joinToString("\n")) }) { Icon(Icons.Rounded.ContentCopy, contentDescription = "复制日志") } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
        containerColor = MaterialTheme.colorScheme.surface,
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = Spacing.gutter),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                items(FILTERS.size) { i ->
                    FilterChip(selected = filter == i, onClick = { filter = i }, label = { Text(FILTERS[i].first) })
                }
            }
            LazyColumn(
                state = list,
                contentPadding = PaddingValues(horizontal = Spacing.gutter, vertical = Spacing.md),
                verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                modifier = Modifier.fillMaxSize(),
            ) {
                if (shown.isEmpty()) item { Text("暂无日志", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                items(shown) { l -> Text(l, style = LogText, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
    }
}
