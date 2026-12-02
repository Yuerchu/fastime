package cn.yuxiaoqiu.yuerchu.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable

object YuerchuTheme {
    val colors: YuerchuColors
        @Composable @ReadOnlyComposable get() = LocalYuerchuColors.current

    val shapes: YuerchuShapes
        @Composable @ReadOnlyComposable get() = LocalYuerchuShapes.current

    val typography: YuerchuTypography
        @Composable @ReadOnlyComposable get() = LocalYuerchuTypography.current

    val motion: YuerchuMotion
        @Composable @ReadOnlyComposable get() = LocalYuerchuMotion.current
}

/**
 * Bridges Yuerchu semantic colors into Material 3's [ColorScheme] so standard
 * inputs, dialogs, and sheets stay visually consistent with Yuerchu components.
 */
fun YuerchuColors.toMaterialColorScheme(): ColorScheme = if (isDark) {
    darkColorScheme(
        primary = ink,
        onPrimary = inkFg,
        primaryContainer = surfaceMuted,
        onPrimaryContainer = text,
        secondary = accent,
        onSecondary = accentFg,
        secondaryContainer = accentSubtle,
        onSecondaryContainer = accentStrong,
        background = background,
        onBackground = text,
        surface = surface,
        onSurface = text,
        surfaceVariant = surfaceMuted,
        onSurfaceVariant = textSecondary,
        surfaceContainerLowest = background,
        surfaceContainerLow = surfaceSunken,
        surfaceContainer = surface,
        surfaceContainerHigh = surfaceMuted,
        surfaceContainerHighest = borderStrong,
        outline = borderControl,
        outlineVariant = border,
        error = danger,
        onError = inkFg,
        errorContainer = dangerBg,
        onErrorContainer = dangerFg,
    )
} else {
    lightColorScheme(
        primary = ink,
        onPrimary = inkFg,
        primaryContainer = surfaceMuted,
        onPrimaryContainer = text,
        secondary = accent,
        onSecondary = accentFg,
        secondaryContainer = accentSubtle,
        onSecondaryContainer = accentStrong,
        background = background,
        onBackground = text,
        surface = surface,
        onSurface = text,
        surfaceVariant = surfaceMuted,
        onSurfaceVariant = textSecondary,
        surfaceContainerLowest = background,
        surfaceContainerLow = surfaceSunken,
        surfaceContainer = surface,
        surfaceContainerHigh = surfaceMuted,
        surfaceContainerHighest = border,
        outline = borderControl,
        outlineVariant = border,
        error = danger,
        onError = inkFg,
        errorContainer = dangerBg,
        onErrorContainer = dangerFg,
    )
}

@Composable
fun YuerchuTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    reducedMotion: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colors = if (darkTheme) YuerchuDarkColors else YuerchuLightColors
    val shapes = YuerchuShapes()
    val typography = YuerchuTypography()
    val motion = if (reducedMotion) YuerchuReducedMotion else YuerchuStandardMotion

    CompositionLocalProvider(
        LocalYuerchuColors provides colors,
        LocalYuerchuShapes provides shapes,
        LocalYuerchuTypography provides typography,
        LocalYuerchuMotion provides motion,
    ) {
        MaterialTheme(colorScheme = colors.toMaterialColorScheme()) {
            CompositionLocalProvider(
                LocalContentColor provides colors.text,
                LocalTextStyle provides typography.body.copy(color = colors.text),
                content = content,
            )
        }
    }
}
