package com.zomofile.manager

import android.provider.Settings
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.sin

val LocalReducedMotion = compositionLocalOf { false }
val LocalFrostOpacity = compositionLocalOf { 0.80f }
val LocalFrostTint = compositionLocalOf { 0.58f }
val LocalAnimSpeed = compositionLocalOf { 1.0f } // 0.5x = snappy, 1.0x = normal, 2.0x = relaxed

@Composable
fun rememberReducedMotion(): Boolean {
    val ctx = LocalContext.current
    return remember(ctx) {
        try {
            Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        } catch (_: Exception) {
            false
        }
    }
}

/**
 * Silky-smooth 90/120 Hz physics curves scaled dynamically by user Animation Speed.
 */
object LiquidPhysics {
    private fun scaleStiffness(base: Float, speed: Float): Float {
        // speed < 1 => faster (higher stiffness), speed > 1 => slower/relaxed (lower stiffness)
        val s = speed.coerceIn(0.4f, 2.5f)
        return base / (s * s)
    }

    fun <T> morphSpring(reduced: Boolean = false, speed: Float = 1f) =
        if (reduced) tween<T>(durationMillis = 0)
        else spring<T>(dampingRatio = 0.82f, stiffness = scaleStiffness(380f, speed))

    fun <T> tactileSpring(reduced: Boolean = false, speed: Float = 1f) =
        if (reduced) tween<T>(durationMillis = 0)
        else spring<T>(dampingRatio = 0.72f, stiffness = scaleStiffness(500f, speed))

    fun <T> fluidSpring(reduced: Boolean = false, speed: Float = 1f) =
        if (reduced) tween<T>(durationMillis = 0)
        else spring<T>(dampingRatio = 0.86f, stiffness = scaleStiffness(300f, speed))

    fun <T> elasticBounce(reduced: Boolean = false, speed: Float = 1f) =
        if (reduced) tween<T>(durationMillis = 0)
        else spring<T>(dampingRatio = 0.76f, stiffness = scaleStiffness(Spring.StiffnessMediumLow, speed))
}

/**
 * Creamy frosted Liquid Glass surface — reads frostOpacity live with optional explicit override.
 */
@Composable
fun Modifier.liquidGlass(
    colors: RfColors,
    darkMode: Boolean,
    glassMode: Boolean,
    shape: Shape = RoundedCornerShape(20.dp),
    highlightAlpha: Float = if (darkMode) 0.24f else 0.90f,
    fillTint: Color? = null,
    frostOverride: Float? = null
): Modifier {
    val frost = (frostOverride ?: LocalFrostOpacity.current).coerceIn(0.35f, 0.98f)
    val topFill = fillTint ?: if (darkMode) {
        if (glassMode) Color(0xFF211E3E).copy(alpha = frost) else colors.surface
    } else {
        if (glassMode) Color(0xFFFFFFFF).copy(alpha = frost) else colors.surface
    }
    val bottomFill = fillTint?.copy(alpha = (fillTint.alpha * 0.84f)) ?: if (darkMode) {
        if (glassMode) Color(0xFF141229).copy(alpha = (frost * 0.88f).coerceIn(0.30f, 0.95f)) else colors.surface
    } else {
        if (glassMode) Color(0xFFF1EFFC).copy(alpha = (frost * 0.90f).coerceIn(0.32f, 0.96f)) else colors.surface
    }

    val specularRim = Brush.linearGradient(
        colors = listOf(
            Color.White.copy(alpha = if (glassMode) highlightAlpha else (if (darkMode) 0.14f else 0.50f)),
            colors.accent.p1.copy(alpha = if (glassMode) (if (darkMode) 0.34f else 0.24f) else 0.10f),
            Color(0xFF5EEAD4).copy(alpha = if (glassMode) (if (darkMode) 0.22f else 0.18f) else 0.06f),
            Color.White.copy(alpha = if (glassMode) (if (darkMode) 0.14f else 0.56f) else 0.08f)
        )
    )

    return this
        .clip(shape)
        .background(brush = Brush.verticalGradient(listOf(topFill, bottomFill)), shape = shape)
        .border(width = if (glassMode) 1.dp else 0.8.dp, brush = specularRim, shape = shape)
}

/**
 * Silky GPU-only tactile press feedback respecting user Animation Speed.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Modifier.liquidPress(
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    pressScaleX: Float = 0.96f,
    pressScaleY: Float = 0.94f
): Modifier {
    val reduced = LocalReducedMotion.current
    val speed = LocalAnimSpeed.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()

    val sx by animateFloatAsState(
        targetValue = if (pressed) pressScaleX else 1f,
        animationSpec = LiquidPhysics.tactileSpring(reduced, speed),
        label = "lp_sx"
    )
    val sy by animateFloatAsState(
        targetValue = if (pressed) pressScaleY else 1f,
        animationSpec = LiquidPhysics.tactileSpring(reduced, speed),
        label = "lp_sy"
    )

    return this
        .graphicsLayer {
            scaleX = sx
            scaleY = sy
        }
        .combinedClickable(
            interactionSource = interaction,
            indication = null,
            onClick = onClick,
            onLongClick = onLongClick
        )
}

/**
 * Ultra-fast 90/120 Hz ambient iridescent orbs (zero full-screen blur overhead).
 */
@Composable
fun LiquidGlassAmbientBackground(
    colors: RfColors,
    darkMode: Boolean,
    enabled: Boolean,
    tintStrength: Float = 0.58f
) {
    if (!enabled) return
    val reduced = LocalReducedMotion.current
    val speed = LocalAnimSpeed.current
    var phase by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(reduced, speed) {
        if (reduced) return@LaunchedEffect
        var startNanos = 0L
        while (true) {
            withFrameNanos { nanos ->
                if (startNanos == 0L) startNanos = nanos
                val rate = 0.22f / speed.coerceIn(0.4f, 2.5f)
                phase = ((nanos - startNanos) / 1_000_000_000f) * rate
            }
        }
    }

    val orbAlpha = (if (darkMode) 0.58f else 0.48f) * tintStrength.coerceIn(0.15f, 1f)

    Canvas(modifier = Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        val c1 = Offset(w * (0.20f + 0.10f * sin(phase)), h * (0.12f + 0.05f * cos(phase * 0.8f)))
        val c2 = Offset(w * (0.85f + 0.07f * cos(phase * 0.9f)), h * (0.45f + 0.08f * sin(phase * 0.7f)))
        val c3 = Offset(w * (0.26f + 0.12f * cos(phase * 0.6f)), h * (0.86f + 0.04f * sin(phase * 1.1f)))
        val r1 = w * 0.82f
        val r2 = w * 0.74f
        val r3 = w * 0.70f

        drawCircle(Brush.radialGradient(listOf(colors.accent.p1.copy(alpha = orbAlpha), Color.Transparent), c1, r1), r1, c1)
        drawCircle(Brush.radialGradient(listOf(Color(0xFF2DD4BF).copy(alpha = orbAlpha * 0.88f), Color.Transparent), c2, r2), r2, c2)
        drawCircle(Brush.radialGradient(listOf(Color(0xFFF472B6).copy(alpha = orbAlpha * 0.84f), Color.Transparent), c3, r3), r3, c3)
    }
}
