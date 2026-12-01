package com.nebo.phoneproxy.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.nebo.phoneproxy.R

@OptIn(ExperimentalTextApi::class)
private fun noto(weight: Int) = Font(
    R.font.noto_sans_sc,
    weight = FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
)

@OptIn(ExperimentalTextApi::class)
private fun inter(weight: Int) = Font(
    R.font.inter_variable,
    weight = FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
)

/** 全局主字族：思源黑体（Noto Sans SC）可变字体，中文与拉丁都覆盖。 */
val Sans = FontFamily(noto(400), noto(500), noto(600), noto(700))

/** 数字字族：Inter 可变字体 + 等宽数字（tnum），用于 IP、端口、计数，跳动时不抖。 */
val Numeric = FontFamily(inter(400), inter(500), inter(600), inter(700))

/** 日志/配置等需要逐字符对齐的内容。 */
val Mono = FontFamily.Monospace

private const val TNUM = "tnum"

/** 完整 M3 字阶：逐角色设定字重、行高、字距，不留默认值。 */
val AppTypography = Typography(
    displaySmall = TextStyle(fontFamily = Numeric, fontWeight = FontWeight(600), fontSize = 34.sp, lineHeight = 40.sp, letterSpacing = (-0.6).sp, fontFeatureSettings = TNUM),
    headlineMedium = TextStyle(fontFamily = Sans, fontWeight = FontWeight(600), fontSize = 26.sp, lineHeight = 34.sp, letterSpacing = (-0.2).sp),
    headlineSmall = TextStyle(fontFamily = Sans, fontWeight = FontWeight(600), fontSize = 22.sp, lineHeight = 30.sp),
    titleLarge = TextStyle(fontFamily = Sans, fontWeight = FontWeight(600), fontSize = 20.sp, lineHeight = 28.sp),
    titleMedium = TextStyle(fontFamily = Sans, fontWeight = FontWeight(600), fontSize = 16.sp, lineHeight = 24.sp, letterSpacing = 0.1.sp),
    titleSmall = TextStyle(fontFamily = Sans, fontWeight = FontWeight(600), fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.1.sp),
    bodyLarge = TextStyle(fontFamily = Sans, fontWeight = FontWeight(400), fontSize = 16.sp, lineHeight = 24.sp, letterSpacing = 0.1.sp),
    bodyMedium = TextStyle(fontFamily = Sans, fontWeight = FontWeight(400), fontSize = 14.sp, lineHeight = 21.sp, letterSpacing = 0.15.sp),
    bodySmall = TextStyle(fontFamily = Sans, fontWeight = FontWeight(400), fontSize = 12.sp, lineHeight = 18.sp, letterSpacing = 0.2.sp),
    labelLarge = TextStyle(fontFamily = Sans, fontWeight = FontWeight(500), fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.1.sp),
    labelMedium = TextStyle(fontFamily = Sans, fontWeight = FontWeight(500), fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.4.sp),
    labelSmall = TextStyle(fontFamily = Sans, fontWeight = FontWeight(500), fontSize = 11.sp, lineHeight = 16.sp, letterSpacing = 0.5.sp),
)

/** 统计数字（连接数、重连次数）。 */
val StatNumber = TextStyle(fontFamily = Numeric, fontWeight = FontWeight(600), fontSize = 22.sp, lineHeight = 28.sp, fontFeatureSettings = TNUM)

/** 行内数字值（地址、端口）：比正文略紧凑，等宽数字。 */
val InlineNumeric = TextStyle(fontFamily = Numeric, fontWeight = FontWeight(500), fontSize = 14.sp, lineHeight = 20.sp, fontFeatureSettings = TNUM)

/** 日志等宽小字。 */
val LogText = TextStyle(fontFamily = Mono, fontWeight = FontWeight(400), fontSize = 11.sp, lineHeight = 16.sp)
