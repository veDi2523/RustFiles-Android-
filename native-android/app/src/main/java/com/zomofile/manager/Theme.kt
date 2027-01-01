package com.zomofile.manager

import androidx.compose.ui.graphics.Color

enum class AppTheme(val label: String) {
    LIGHT("Light"),
    DARK("Dark"),
    CAMO("Camo")
}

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
    val isCamo: Boolean,
    val accent: AccentPalette
)

/**
 * 3 distinct themes:
 * - LIGHT: Clean bright Material surface + normal vector icons
 * - DARK: Deep indigo surface + normal vector icons
 * - CAMO: Smoky obsidian-slate iridescent aesthetic + custom glass icons
 */
fun rfColors(theme: AppTheme, accent: AccentPalette): RfColors = when (theme) {
    AppTheme.CAMO -> RfColors(
        bg = Color(0xFF070B11),
        surface = Color(0xBA151D28),
        surface2 = Color(0xC81E2836),
        text = Color(0xFFF4F8FC),
        muted = Color(0xFF9FB0C4),
        border = Color(0x389EC5E5),
        navBg = Color(0xD8121923),
        isDark = true,
        isCamo = true,
        accent = accent
    )
    AppTheme.DARK -> RfColors(
        bg = Color(0xFF0F0E1C),
        surface = Color(0xFF1B1930),
        surface2 = Color(0xFF282546),
        text = Color(0xFFF8F7FF),
        muted = Color(0xFFB4B0D6),
        border = Color(0x28A78BFA),
        navBg = Color(0xFF19172E),
        isDark = true,
        isCamo = false,
        accent = accent
    )
    AppTheme.LIGHT -> RfColors(
        bg = Color(0xFFF5F4FB),
        surface = Color(0xFFFFFFFF),
        surface2 = Color(0xFFECEAF7),
        text = Color(0xFF121028),
        muted = Color(0xFF635F82),
        border = Color(0x187250F5),
        navBg = Color(0xFFFFFFFF),
        isDark = false,
        isCamo = false,
        accent = accent
    )
}

fun <T> bouncySpring() = LiquidPhysics.elasticBounce<T>()
fun <T> snappySpring() = LiquidPhysics.morphSpring<T>()
