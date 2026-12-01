package com.nebo.phoneproxy.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.nebo.phoneproxy.ui.theme.Dimens
import com.nebo.phoneproxy.ui.theme.LogText
import com.nebo.phoneproxy.ui.theme.Spacing

/** 单行显示、放不下就按 8% 逐级缩小字号（最小 [minSize]），保证内容完整可见而不是被省略号截断。 */
@Composable
fun FitText(
    text: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    minSize: TextUnit = 18.sp,
) {
    // 只以文本和基准字号为 key：style 对象每次重组都会新建，用它做 key 会让缩放不停复位、永远收敛不了
    var size by remember(text, style.fontSize) { mutableStateOf(style.fontSize) }
    var ready by remember(text, style.fontSize) { mutableStateOf(false) }
    Text(
        text,
        style = style.copy(fontSize = size),
        color = color,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Clip,
        onTextLayout = { r ->
            if (r.didOverflowWidth && size.value > minSize.value) size = (size.value * 0.92f).coerceAtLeast(minSize.value).sp
            else ready = true
        },
        // 缩放过程中不绘制，避免出现一帧被截断的大字
        modifier = modifier.drawWithContent { if (ready) drawContent() },
    )
}

/** 圆形图标底：secondaryContainer 底 + 对应前景色。 */
@Composable
fun IconBadge(icon: ImageVector, modifier: Modifier = Modifier) {
    Box(
        modifier.size(Dimens.touchMin - Spacing.sm).background(MaterialTheme.colorScheme.secondaryContainer, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, Modifier.size(Dimens.iconSmall), tint = MaterialTheme.colorScheme.onSecondaryContainer)
    }
}

/** 代码/命令块：等宽、可横向滚动、右侧一键复制。 */
@Composable
fun CodeBlock(code: String, onCopy: () -> Unit, modifier: Modifier = Modifier) {
    Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.Top) {
            Text(
                code,
                style = LogText.copy(fontSize = 12.sp, lineHeight = 18.sp),
                color = MaterialTheme.colorScheme.onSurface,
                softWrap = false,
                modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(Spacing.md),
            )
            IconButton(onClick = onCopy) {
                Icon(Icons.Rounded.ContentCopy, contentDescription = "复制", Modifier.size(Dimens.iconSmall), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** 二维码：始终深色码点 + 浅色底（扫码器要求足够反差），外围留白；暗色模式下也保持白底。 */
@Composable
fun QrImage(content: String, size: Dp = Dimens.qr, modifier: Modifier = Modifier) {
    val bmp = remember(content) { qrBitmap(content) }
    Surface(shape = MaterialTheme.shapes.medium, color = Color(0xFFFDFDFF), modifier = modifier) {
        Image(
            bmp.asImageBitmap(), contentDescription = "二维码",
            filterQuality = FilterQuality.None,
            modifier = Modifier.padding(Spacing.md).size(size),
        )
    }
}

private fun qrBitmap(content: String): Bitmap {
    val hints = mapOf(EncodeHintType.CHARACTER_SET to "UTF-8", EncodeHintType.MARGIN to 0, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M)
    val m = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 0, 0, hints)
    val w = m.width
    val px = IntArray(w * w) { i -> if (m[i % w, i / w]) 0xFF191C21.toInt() else 0xFFFDFDFF.toInt() }
    return Bitmap.createBitmap(px, w, w, Bitmap.Config.ARGB_8888)
}

/** 设置项行：图标 + 标题 + 说明 + 尾部（开关/状态/箭头），整行可点。 */
@Composable
fun SettingRow(
    icon: ImageVector,
    title: String,
    detail: String? = null,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
) {
    Row(
        Modifier.fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .heightIn(min = Dimens.touchMin + Spacing.lg)
            .padding(horizontal = Spacing.card, vertical = Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(Dimens.icon), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(Spacing.lg))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (trailing != null) {
            Spacer(Modifier.width(Spacing.sm))
            trailing()
        }
    }
}

/** 小状态标签：圆点 + 文字。 */
@Composable
fun StatusPill(text: String, level: Level, modifier: Modifier = Modifier) {
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = modifier) {
        Row(Modifier.padding(horizontal = Spacing.md, vertical = Spacing.xs), verticalAlignment = Alignment.CenterVertically) {
            StatusDot(level)
            Spacer(Modifier.width(Spacing.sm))
            Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
