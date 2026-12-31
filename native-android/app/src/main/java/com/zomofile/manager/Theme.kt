package com.zomofile.manager

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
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
    val accent: AccentPalette
)

fun rfColors(dark: Boolean, glass: Boolean, accent: AccentPalette): RfColors = when {
    dark && glass -> RfColors(
        Color(0xFF0B0A18), Color(0x801E1C38), Color(0x702D2A52),
        Color(0xFFF3F2FF), Color(0xFFA29EC9), Color(0x28FFFFFF), Color(0x9A1A1834), accent
    )
    dark -> RfColors(
        Color(0xFF0F0E1C), Color(0xFF19182D), Color(0xFF242240),
        Color(0xFFF3F2FF), Color(0xFF9894BD), Color(0x24A78BFA), Color(0xF019182D), accent
    )
    glass -> RfColors(
        Color(0xFFEAE5FF), Color(0x99FFFFFF), Color(0x75FFFFFF),
        Color(0xFF1E1B3A), Color(0xFF6D6990), Color(0xB8FFFFFF), Color(0xB8FFFFFF), accent
    )
    else -> RfColors(
        Color(0xFFF5F4FB), Color(0xFFFFFFFF), Color(0xFFEFEDF8),
        Color(0xFF1E1B3A), Color(0xFF8B88A8), Color(0x167250F5), Color(0xF2FFFFFF), accent
    )
}

fun <T> bouncySpring() = spring<T>(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow)
fun <T> snappySpring() = spring<T>(dampingRatio = 0.72f, stiffness = Spring.StiffnessMedium)
