package com.zomofile.manager

import androidx.compose.ui.graphics.Color

data class AccentPalette(val key: String, val p1: Color, val p2: Color, val p3: Color)

val AccentPalettes = listOf(
    AccentPalette("purple", Color(0xFF8C6EFF), Color(0xFF7250F5), Color(0xFF5B38E6)),
    AccentPalette("blue",   Color(0xFF60A5FA), Color(0xFF3B82F6), Color(0xFF2563EB)),
    AccentPalette("green",  Color(0xFF34D399), Color(0xFF10B981), Color(0xFF059669)),
    AccentPalette("pink",   Color(0xFFF472B6), Color(0xFFEC4899), Color(0xFFDB2777)),
    AccentPalette("orange", Color(0xFFFB923C), Color(0xFFF97316), Color(0xFFEA580C)),
    AccentPalette("indigo", Color(0xFF818CF8), Color(0xFF6366F1), Color(0xFF4F46E5))
)

fun accentByKey(key: String): AccentPalette = AccentPalettes.firstOrNull { it.key == key } ?: AccentPalettes.first()

data class RfColors(
    val bg: Color,
    val surface: Color,
    val surface2: Color,
    val text: Color,
    val muted: Color,
    val border: Color,
    val navBg: Color,
    val isDark: Boolean,
    val accent: AccentPalette
)

/**
 * High-contrast, WCAG-readable palettes across all 4 modes:
 * Light, Dark, Light + Frosted Glass, Dark + Frosted Glass.
 */
fun rfColors(dark: Boolean, glass: Boolean, accent: AccentPalette): RfColors = when {
    dark && glass -> RfColors(
        bg = Color(0xFF0A0916),
        surface = Color(0xCC1E1C38),
        surface2 = Color(0xB82B284C),
        text = Color(0xFFF8F7FF),
        muted = Color(0xFFC2BEE3),
        border = Color(0x36FFFFFF),
        navBg = Color(0xCC1B1933),
        isDark = true,
        accent = accent
    )
    dark -> RfColors(
        bg = Color(0xFF0F0E1C),
        surface = Color(0xFF1B1930),
        surface2 = Color(0xFF282546),
        text = Color(0xFFF8F7FF),
        muted = Color(0xFFB4B0D6),
        border = Color(0x28A78BFA),
        navBg = Color(0xF51B1930),
        isDark = true,
        accent = accent
    )
    glass -> RfColors(
        bg = Color(0xFFE6E1FC),
        surface = Color(0xCCFFFFFF),
        surface2 = Color(0xB8ECE9FA),
        text = Color(0xFF121028),
        muted = Color(0xFF4D4972),
        border = Color(0xD8FFFFFF),
        navBg = Color(0xD8FFFFFF),
        isDark = false,
        accent = accent
    )
    else -> RfColors(
        bg = Color(0xFFF5F4FB),
        surface = Color(0xFFFFFFFF),
        surface2 = Color(0xFFECEAF7),
        text = Color(0xFF121028),
        muted = Color(0xFF635F82),
        border = Color(0x187250F5),
        navBg = Color(0xF5FFFFFF),
        isDark = false,
        accent = accent
    )
}

fun <T> bouncySpring() = LiquidPhysics.elasticBounce<T>()
fun <T> snappySpring() = LiquidPhysics.morphSpring<T>()
