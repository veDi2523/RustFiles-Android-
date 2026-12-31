package com.zomofile.manager

import android.content.Context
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
val LocalFrostTint = compositionLocalOf { 0.55f }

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
 * Silky-smooth 90/120 Hz physics curves inspired by iOS springs (zero jitter, gentle settle).
 */
object LiquidPhysics {
    fun <T> morphSpring(reduced: Boolean = false) =
        if (reduced) tween<T>(durationMillis = 0)
        else spring<T>(dampingRatio = 0.82f, stiffness = 380f)

    fun <T> tactileSpring(reduced: Boolean = false) =
        if (reduced) tween<T>(durationMillis = 0)
        else spring<T>(dampingRatio = 0.72f, stiffness = 500f)

    fun <T> fluidSpring(reduced: Boolean = false) =
        if (reduced) tween<T>(durationMillis = 0)
        else spring<T>(dampingRatio = 0.86f, stiffness = 300f)

    fun <T> elasticBounce(reduced: Boolean = false) =
        if (reduced) tween<T>(durationMillis = 0)
        else spring<T>(dampingRatio = 0.76f, stiffness = Spring.StiffnessMediumLow)
}

/**
 * Creamy frosted Liquid Glass surface — zero expensive per-row shadow overdraw.
 * Uses user-configurable frostOpacity so cards look truly frosted and text stays crisp.
 */
@Composable
fun Modifier.liquidGlass(
    colors: RfColors,
    darkMode: Boolean,
    glassMode: Boolean,
    shape: Shape = RoundedCornerShape(20.dp),
    highlightAlpha: Float = if (darkMode) 0.24f else 0.88f,
    fillTint: Color? = null
): Modifier {
    val frost = LocalFrostOpacity.current.coerceIn(0.45f, 0.96f)
    val topFill = fillTint ?: if (darkMode) {
        if (glassMode) Color(0xFF1F1D3A).copy(alpha = frost) else colors.surface
    } else {
        if (glassMode) Color(0xFFFFFFFF).copy(alpha = frost) else colors.surface
    }
    val bottomFill = fillTint?.copy(alpha = (fillTint.alpha * 0.82f)) ?: if (darkMode) {
        if (glassMode) Color(0xFF141229).copy(alpha = (frost * 0.90f).coerceIn(0.40f, 0.94f)) else colors.surface
    } else {
        if (glassMode) Color(0xFFF3F1FC).copy(alpha = (frost * 0.92f).coerceIn(0.42f, 0.95f)) else colors.surface
    }

    val specularRim = Brush.linearGradient(
        colors = listOf(
            Color.White.copy(alpha = if (glassMode) highlightAlpha else (if (darkMode) 0.14f else 0.50f)),
            colors.accent.p1.copy(alpha = if (glassMode) (if (darkMode) 0.30f else 0.22f) else 0.10f),
            Color(0xFF5EEAD4).copy(alpha = if (glassMode) (if (darkMode) 0.20f else 0.16f) else 0.06f),
            Color.White.copy(alpha = if (glassMode) (if (darkMode) 0.12f else 0.52f) else 0.08f)
        )
    )

    return this
        .clip(shape)
        .background(brush = Brush.verticalGradient(listOf(topFill, bottomFill)), shape = shape)
        .border(width = if (glassMode) 1.dp else 0.8.dp, brush = specularRim, shape = shape)
}

/**
 * Silky GPU-only tactile press feedback (no layout passes, interruptible).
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
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()

    val sx by animateFloatAsState(
        targetValue = if (pressed) pressScaleX else 1f,
        animationSpec = LiquidPhysics.tactileSpring(reduced),
        label = "lp_sx"
    )
    val sy by animateFloatAsState(
        targetValue = if (pressed) pressScaleY else 1f,
        animationSpec = LiquidPhysics.tactileSpring(reduced),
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
 * Ultra-fast 90/120 Hz ambient iridescent orbs.
 * NO full-screen Modifier.blur() — radial gradients are naturally velvety and cost ~0.1ms per frame!
 */
@Composable
fun LiquidGlassAmbientBackground(
    colors: RfColors,
    darkMode: Boolean,
    enabled: Boolean,
    tintStrength: Float = 0.55f
) {
    if (!enabled) return
    val reduced = LocalReducedMotion.current
    var phase by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(reduced) {
        if (reduced) return@LaunchedEffect
        var startNanos = 0L
        while (true) {
            withFrameNanos { nanos ->
                if (startNanos == 0L) startNanos = nanos
                phase = ((nanos - startNanos) / 1_000_000_000f) * 0.22f
            }
        }
    }

    val orbAlpha = (if (darkMode) 0.52f else 0.44f) * tintStrength.coerceIn(0.2f, 1f)

    Canvas(modifier = Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        val c1 = Offset(w * (0.20f + 0.10f * sin(phase)), h * (0.12f + 0.05f * cos(phase * 0.8f)))
        val c2 = Offset(w * (0.85f + 0.07f * cos(phase * 0.9f)), h * (0.45f + 0.08f * sin(phase * 0.7f)))
        val c3 = Offset(w * (0.26f + 0.12f * cos(phase * 0.6f)), h * (0.86f + 0.04f * sin(phase * 1.1f)))
        val r1 = w * 0.78f
        val r2 = w * 0.72f
        val r3 = w * 0.68f

        drawCircle(Brush.radialGradient(listOf(colors.accent.p1.copy(alpha = orbAlpha), Color.Transparent), c1, r1), r1, c1)
        drawCircle(Brush.radialGradient(listOf(Color(0xFF2DD4BF).copy(alpha = orbAlpha * 0.85f), Color.Transparent), c2, r2), r2, c2)
        drawCircle(Brush.radialGradient(listOf(Color(0xFFF472B6).copy(alpha = orbAlpha * 0.82f), Color.Transparent), c3, r3), r3, c3)
    }
}
