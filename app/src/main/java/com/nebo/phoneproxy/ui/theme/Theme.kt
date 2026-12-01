package com.nebo.phoneproxy.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.dp

/** 圆角按角色分配：控件 small、列表卡 medium、主卡/底部弹层 large/extraLarge。 */
val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

/** 8dp 节奏；4dp 只用于微调。界面里不出现裸 dp 数字。 */
object Spacing {
    val none = 0.dp
    val xxs = 2.dp
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 24.dp
    val xxl = 32.dp
    /** 全局唯一的左右内容边距。 */
    val gutter = 16.dp
    /** 区块之间。 */
    val section = 24.dp
    /** 卡片内边距。 */
    val card = 20.dp
}

/** 固定尺寸（图标槽、主开关等）。 */
object Dimens {
    val icon = 24.dp
    val iconSmall = 18.dp
    val statusDot = 8.dp
    val touchMin = 48.dp
    val powerButton = 72.dp
    val powerIcon = 32.dp
    val hairline = 1.dp
    val logMaxHeight = 280.dp
    val node = 44.dp
    val qr = 216.dp
    val viewfinder = 248.dp
}

private val LocalStatusColors = staticCompositionLocalOf { LightStatus }

object AppTheme {
    val status: StatusColors
        @Composable @ReadOnlyComposable get() = LocalStatusColors.current
    val heroGradient: List<androidx.compose.ui.graphics.Color> = listOf(BrandGradientStart, BrandGradientEnd)
    val heroOn = HeroOn
    val heroOnMuted = HeroOnMuted
}

/**
 * 不启用动态取色：品牌色是识别度的一部分，且 EMUI/鸿蒙不提供 Material You 动态色。
 */
@Composable
fun PhoneProxyTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalStatusColors provides if (dark) DarkStatus else LightStatus) {
        MaterialTheme(
            colorScheme = if (dark) DarkColors else LightColors,
            typography = AppTypography,
            shapes = AppShapes,
            content = content,
        )
    }
}
