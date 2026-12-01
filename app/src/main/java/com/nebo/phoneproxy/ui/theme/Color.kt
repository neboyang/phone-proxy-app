package com.nebo.phoneproxy.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

/*
 * M3 色彩方案：由品牌种子色 #1E5AA8 用 material-color-utilities（SchemeFidelity，2021 规范）生成，
 * 不手挑色值。Fidelity 保留品牌饱和度：primaryContainer 就是品牌色本身。
 * 成功/警告两组语义色由同一种子 harmonize 后取 tone 40/100/90/10（暗色 80/20/30/90）。
 */

internal val LightColors = lightColorScheme(
    primary = Color(0xFF004287),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFF1E5AA8),
    onPrimaryContainer = Color(0xFFBED4FF),
    secondary = Color(0xFF4E5F7F),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFC9DAFF),
    onSecondaryContainer = Color(0xFF4E5F7F),
    tertiary = Color(0xFF6E3300),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFF924600),
    onTertiaryContainer = Color(0xFFFFC8A7),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF93000A),
    background = Color(0xFFF9F9FF),
    onBackground = Color(0xFF191C21),
    surface = Color(0xFFF9F9FF),
    onSurface = Color(0xFF191C21),
    surfaceVariant = Color(0xFFDEE2EF),
    onSurfaceVariant = Color(0xFF424751),
    outline = Color(0xFF737782),
    outlineVariant = Color(0xFFC2C6D3),
    inverseSurface = Color(0xFF2E3036),
    inverseOnSurface = Color(0xFFF0F0F7),
    inversePrimary = Color(0xFFAAC7FF),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF3F3FA),
    surfaceContainer = Color(0xFFEDEDF5),
    surfaceContainerHigh = Color(0xFFE7E8EF),
    surfaceContainerHighest = Color(0xFFE1E2E9),
    surfaceDim = Color(0xFFD9D9E1),
    surfaceBright = Color(0xFFF9F9FF),
    scrim = Color(0xFF000000),
)

internal val DarkColors = darkColorScheme(
    primary = Color(0xFFAAC7FF),
    onPrimary = Color(0xFF002F64),
    primaryContainer = Color(0xFF1E5AA8),
    onPrimaryContainer = Color(0xFFBED4FF),
    secondary = Color(0xFFB5C7EC),
    onSecondary = Color(0xFF1F304E),
    secondaryContainer = Color(0xFF364766),
    onSecondaryContainer = Color(0xFFA4B6D9),
    tertiary = Color(0xFFFFB688),
    onTertiary = Color(0xFF512400),
    tertiaryContainer = Color(0xFF924600),
    onTertiaryContainer = Color(0xFFFFC8A7),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF111318),
    onBackground = Color(0xFFE1E2E9),
    surface = Color(0xFF111318),
    onSurface = Color(0xFFE1E2E9),
    surfaceVariant = Color(0xFF424751),
    onSurfaceVariant = Color(0xFFC2C6D3),
    outline = Color(0xFF8C919C),
    outlineVariant = Color(0xFF424751),
    inverseSurface = Color(0xFFE1E2E9),
    inverseOnSurface = Color(0xFF2E3036),
    inversePrimary = Color(0xFF235EAC),
    surfaceContainerLowest = Color(0xFF0C0E13),
    surfaceContainerLow = Color(0xFF191C21),
    surfaceContainer = Color(0xFF1D2025),
    surfaceContainerHigh = Color(0xFF282A2F),
    surfaceContainerHighest = Color(0xFF33353A),
    surfaceDim = Color(0xFF111318),
    surfaceBright = Color(0xFF37393F),
    scrim = Color(0xFF000000),
)

/** M3 没有的语义色：状态“正常 / 需注意”。 */
data class StatusColors(
    val success: Color,
    val onSuccess: Color,
    val successContainer: Color,
    val onSuccessContainer: Color,
    val warning: Color,
    val onWarning: Color,
    val warningContainer: Color,
    val onWarningContainer: Color,
)

internal val LightStatus = StatusColors(
    success = Color(0xFF006D43), onSuccess = Color(0xFFFFFFFF),
    successContainer = Color(0xFF92F7BC), onSuccessContainer = Color(0xFF002111),
    warning = Color(0xFF974806), onWarning = Color(0xFFFFFFFF),
    warningContainer = Color(0xFFFFDBC8), onWarningContainer = Color(0xFF321300),
)

internal val DarkStatus = StatusColors(
    success = Color(0xFF76DAA1), onSuccess = Color(0xFF003920),
    successContainer = Color(0xFF005231), onSuccessContainer = Color(0xFF92F7BC),
    warning = Color(0xFFFFB68A), onWarning = Color(0xFF522300),
    warningContainer = Color(0xFF743400), onWarningContainer = Color(0xFFFFDBC8),
)

/** 主卡品牌渐变：tone≈40 的品牌色 → tone≈27（同色相加深），亮/暗主题共用，保证上面的浅色文字对比度。 */
internal val BrandGradientStart = Color(0xFF2361B3)
internal val BrandGradientEnd = Color(0xFF123B73)
/** 主卡上的文字：主文字 5.6:1、次要文字 4.75:1（按渐变较亮一端核算，均过 WCAG AA）。 */
internal val HeroOn = Color(0xFFF2F5FF)
internal val HeroOnMuted = Color(0xFFD6E3FF)
