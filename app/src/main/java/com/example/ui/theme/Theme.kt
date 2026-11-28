package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection

val LocalAccentTheme = staticCompositionLocalOf { AccentThemePreset.PURPLE_PINK }

@Composable
fun PlanYarTheme(
    accentPreset: AccentThemePreset = AccentThemePreset.PURPLE_PINK,
    content: @Composable () -> Unit
) {
    val colorScheme = darkColorScheme(
        primary = accentPreset.primary,
        onPrimary = TextPrimary,
        primaryContainer = accentPreset.pillBg,
        onPrimaryContainer = accentPreset.primary,
        secondary = accentPreset.secondary,
        onSecondary = TextPrimary,
        background = DarkBackground,
        onBackground = TextPrimary,
        surface = DarkSurface,
        onSurface = TextPrimary,
        surfaceVariant = DarkSurfaceElevated,
        onSurfaceVariant = TextSecondary,
        outline = DarkDivider,
        error = DangerRed,
        onError = TextPrimary
    )

    CompositionLocalProvider(
        LocalLayoutDirection provides LayoutDirection.Rtl,
        LocalAccentTheme provides accentPreset
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = AppTypography,
            content = content
        )
    }
}
