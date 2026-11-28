package com.example.ui.theme

import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

// Core surface palette matched to reference screenshots
val DarkBackground = Color(0xFF141218)
val DarkSurface = Color(0xFF1C1922)
val DarkSurfaceElevated = Color(0xFF231F2B)
val DarkBottomBar = Color(0xFF18161D)
val DarkDivider = Color(0xFF2A2633)
val DarkPillBg = Color(0xFF2C2032)
val DarkSelectedDayBg = Color(0xFF3E2042)

// Text colors
val TextPrimary = Color(0xFFF3F1F6)
val TextSecondary = Color(0xFF9F9AA9)
val TextMuted = Color(0xFF6E6978)

// Accent presets (default is Purple-Pink from screenshots)
enum class AccentThemePreset(
    val key: String,
    val persianName: String,
    val primary: Color,
    val secondary: Color,
    val pillBg: Color,
    val selectedDayBg: Color
) {
    PURPLE_PINK(
        key = "PURPLE_PINK",
        persianName = "بنفش و صورتی (پیش‌فرض)",
        primary = Color(0xFFD067C9),
        secondary = Color(0xFF7B74F2),
        pillBg = Color(0xFF2E1F33),
        selectedDayBg = Color(0xFF432148)
    ),
    VIOLET_BLUE(
        key = "VIOLET_BLUE",
        persianName = "نیلی و آبی کهکشانی",
        primary = Color(0xFF8C7AE6),
        secondary = Color(0xFF48A9FE),
        pillBg = Color(0xFF222338),
        selectedDayBg = Color(0xFF2D2E4E)
    ),
    ROSE_CORAL(
        key = "ROSE_CORAL",
        persianName = "رز و مرجانی",
        primary = Color(0xFFE86A92),
        secondary = Color(0xFFF39C6B),
        pillBg = Color(0xFF341F29),
        selectedDayBg = Color(0xFF4B2435)
    ),
    EMERALD_TEAL(
        key = "EMERALD_TEAL",
        persianName = "زمردی و فیروزه‌ای",
        primary = Color(0xFF38C99E),
        secondary = Color(0xFF4CA2EE),
        pillBg = Color(0xFF1C302B),
        selectedDayBg = Color(0xFF22423A)
    );

    val gradient: Brush
        get() = Brush.linearGradient(colors = listOf(primary, secondary))

    companion object {
        fun fromKey(key: String): AccentThemePreset =
            entries.firstOrNull { it.key == key } ?: PURPLE_PINK
    }
}

val WarningOrange = Color(0xFFE89138)
val DangerRed = Color(0xFFE05D5D)
val SuccessGreen = Color(0xFF49C78A)
