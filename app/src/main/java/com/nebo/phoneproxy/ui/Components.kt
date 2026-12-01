package com.nebo.phoneproxy.ui

import androidx.compose.foundation.background
import androidx.compose.ui.unit.isSpecified
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import com.nebo.phoneproxy.ui.theme.AppTheme
import com.nebo.phoneproxy.ui.theme.Dimens
import com.nebo.phoneproxy.ui.theme.Spacing
import com.nebo.phoneproxy.ui.theme.StatNumber

/** 状态等级 → 颜色。界面上所有“好/坏”都走这里，不在各处写色值。 */
enum class Level { OK, WARN, ERROR, IDLE }

@Composable
fun Level.color(): Color = when (this) {
    Level.OK -> AppTheme.status.success
    Level.WARN -> AppTheme.status.warning
    Level.ERROR -> MaterialTheme.colorScheme.error
    Level.IDLE -> MaterialTheme.colorScheme.outline
}

@Composable
fun StatusDot(level: Level, modifier: Modifier = Modifier) {
    Box(modifier.size(Dimens.statusDot).background(level.color(), CircleShape))
}

/** 区块标题：与内容同一左边距，弱化颜色，靠字重区分层级。 */
@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(
        modifier.fillMaxWidth().padding(top = Spacing.sm, bottom = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        trailing()
    }
}

/** 次级卡片统一样式：填充色 surfaceContainerLow、无阴影（M3 tonal elevation）。 */
@Composable
fun SoftCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) { content() }
}

/** 链路状态行：圆点 + 标题 + 说明 + 可选尾部操作。 */
@Composable
fun StatusRow(
    level: Level,
    title: String,
    detail: String,
    detailStyle: TextStyle = MaterialTheme.typography.bodySmall,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = Dimens.touchMin + Spacing.lg)
            .padding(horizontal = Spacing.card, vertical = Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(level)
        Spacer(Modifier.width(Spacing.lg))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
            Text(detail, style = detailStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (trailing != null) {
            Spacer(Modifier.width(Spacing.sm))
            trailing()
        }
    }
}

@Composable
fun StatTile(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(modifier, shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.md)) {
            // 数字区固定为满字号一行的高度：长数值（如 180.9 MB）自动缩小字号时，色块高度和标签位置不变
            val numberHeight = with(androidx.compose.ui.platform.LocalDensity.current) {
                (if (StatNumber.lineHeight.isSpecified) StatNumber.lineHeight else StatNumber.fontSize * 1.25f).toDp()
            }
            androidx.compose.foundation.layout.Box(
                Modifier.fillMaxWidth().height(numberHeight),
                contentAlignment = androidx.compose.ui.Alignment.BottomStart,
            ) {
                FitText(value, style = StatNumber, color = MaterialTheme.colorScheme.onSurface, minSize = androidx.compose.ui.unit.TextUnit(13f, androidx.compose.ui.unit.TextUnitType.Sp))
            }
            Spacer(Modifier.size(Spacing.xxs))
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** 提示条：图标 + 文案 + 一个文字按钮。颜色按等级取 container 色。 */
@Composable
fun Banner(
    icon: ImageVector,
    text: String,
    level: Level,
    action: String,
    onAction: () -> Unit,
) {
    val (bg, fg) = when (level) {
        Level.ERROR -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
        Level.WARN -> AppTheme.status.warningContainer to AppTheme.status.onWarningContainer
        else -> MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
    }
    Surface(shape = MaterialTheme.shapes.medium, color = bg, contentColor = fg, modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.padding(start = Spacing.lg, end = Spacing.xs, top = Spacing.xs, bottom = Spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, null, Modifier.size(Dimens.iconSmall))
            Spacer(Modifier.width(Spacing.md))
            Text(text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f).padding(vertical = Spacing.sm))
            androidx.compose.material3.TextButton(onClick = onAction) {
                Text(action, color = fg, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

/** 表单输入框：统一样式；secret = 密码类（带显隐切换）。 */
@Composable
fun FormField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    supporting: String? = null,
    error: String? = null,
    number: Boolean = false,
    secret: Boolean = false,
    singleLine: Boolean = true,
    minLines: Int = 1,
    textStyle: TextStyle = MaterialTheme.typography.bodyLarge,
    leadingIcon: ImageVector? = null,
) {
    var reveal by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        placeholder = placeholder?.let { { Text(it, style = textStyle) } },
        supportingText = (error ?: supporting)?.let { { Text(it) } },
        isError = error != null,
        singleLine = singleLine,
        minLines = minLines,
        textStyle = textStyle,
        leadingIcon = leadingIcon?.let { { Icon(it, null) } },
        trailingIcon = if (secret) {
            {
                IconButton(onClick = { reveal = !reveal }) {
                    Icon(
                        if (reveal) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                        contentDescription = if (reveal) "隐藏" else "显示",
                    )
                }
            }
        } else null,
        visualTransformation = if (secret && !reveal) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(
            keyboardType = when {
                number -> KeyboardType.Number
                secret -> KeyboardType.Password
                else -> KeyboardType.Uri
            },
            autoCorrect = false,
        ),
        shape = MaterialTheme.shapes.small,
        modifier = modifier.fillMaxWidth(),
    )
}

