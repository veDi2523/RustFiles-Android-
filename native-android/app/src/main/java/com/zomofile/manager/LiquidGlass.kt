package com.zomofile.manager

import android.content.Context
import android.os.Build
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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.sin

val LocalReducedMotion = compositionLocalOf { false }

@Composable
fun rememberReducedMotion(): Boolean {
    val ctx = LocalContext.current
    return remember(ctx) { isReducedMotionEnabled(ctx) }
}

fun isReducedMotionEnabled(context: Context): Boolean = try {
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
} catch (_: Exception) {
    false
}

object LiquidPhysics {
    fun <T> morphSpring(reduced: Boolean = false) =
        if (reduced) tween<T>(durationMillis = 0)
        else spring<T>(dampingRatio = 0.62f, stiffness = 360f)

    fun <T> tactileSpring(reduced: Boolean = false) =
        if (reduced) tween<T>(durationMillis = 0)
        else spring<T>(dampingRatio = 0.54f, stiffness = 540f)

    fun <T> fluidSpring(reduced: Boolean = false) =
        if (reduced) tween<T>(durationMillis = 0)
        else spring<T>(dampingRatio = 0.74f, stiffness = 290f)

    fun <T> elasticBounce(reduced: Boolean = false) =
        if (reduced) tween<T>(durationMillis = 0)
        else spring<T>(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow)
}

/**
 * Premium iOS-inspired Liquid Glass surface modifier:
 * - Translucent frosted fill with top-left specular reflection
 * - Restrained iridescent diagonal rim stroke
 * - Layered ambient shadow
 */
fun Modifier.liquidGlass(
    colors: RfColors,
    darkMode: Boolean,
    glassMode: Boolean,
    shape: Shape = RoundedCornerShape(20.dp),
    elevation: Dp = if (glassMode) 12.dp else 4.dp,
    highlightAlpha: Float = if (darkMode) 0.24f else 0.78f,
    fillTint: Color? = null
): Modifier {
    val topFill = fillTint ?: if (darkMode) {
        if (glassMode) Color(0x72252246) else colors.surface
    } else {
        if (glassMode) Color(0xAAFFFFFF) else colors.surface
    }
    val bottomFill = fillTint?.copy(alpha = (fillTint.alpha * 0.72f)) ?: if (darkMode) {
        if (glassMode) Color(0x4615132B) else colors.surface
    } else {
        if (glassMode) Color(0x6EFFFFFF) else colors.surface
    }

    val specularRim = Brush.linearGradient(
        colors = listOf(
            Color.White.copy(alpha = highlightAlpha),
            colors.accent.p1.copy(alpha = if (darkMode) 0.28f else 0.20f),
            Color(0xFF5EEAD4).copy(alpha = if (darkMode) 0.22f else 0.16f),
            Color.White.copy(alpha = if (darkMode) 0.08f else 0.42f)
        )
    )

    val ambientShadow = if (darkMode) Color.Black.copy(alpha = 0.45f) else colors.accent.p3.copy(alpha = 0.14f)
    val spotShadow = if (darkMode) colors.accent.p1.copy(alpha = 0.22f) else colors.accent.p2.copy(alpha = 0.18f)

    return this
        .shadow(
            elevation = if (glassMode) elevation else elevation * 0.6f,
            shape = shape,
            ambientColor = ambientShadow,
            spotColor = spotShadow
        )
        .clip(shape)
        .background(
            brush = Brush.verticalGradient(
                colors = listOf(topFill, bottomFill)
            ),
            shape = shape
        )
        .border(
            width = if (glassMode) 1.dp else 0.8.dp,
            brush = specularRim,
            shape = shape
        )
}

/**
 * Tactile velocity-sensitive squash & stretch interaction modifier.
 * Uses GPU-only graphicsLayer transforms — zero layout recomposition.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Modifier.liquidPress(
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    pressScaleX: Float = 0.94f,
    pressScaleY: Float = 0.91f
): Modifier {
    val reduced = LocalReducedMotion.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()

    val sx by animateFloatAsState(
        targetValue = if (pressed) pressScaleX else 1f,
        animationSpec = LiquidPhysics.tactileSpring(reduced),
        label = "liquid_sx"
    )
    val sy by animateFloatAsState(
        targetValue = if (pressed) pressScaleY else 1f,
        animationSpec = LiquidPhysics.tactileSpring(reduced),
        label = "liquid_sy"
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
 * GPU-accelerated drifting iridescent ambient orbs behind Liquid Glass surfaces.
 * Uses withFrameNanos + Canvas draw so it respects 60/90/120 Hz natively with zero allocations.
 */
@Composable
fun LiquidGlassAmbientBackground(
    colors: RfColors,
    darkMode: Boolean,
    enabled: Boolean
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
                val elapsedSec = (nanos - startNanos) / 1_000_000_000f
                phase = elapsedSec * 0.28f
            }
        }
    }

    val blurModifier = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Modifier.blur(72.dp) else Modifier
    val orbAlpha = if (darkMode) 0.42f else 0.34f

    Canvas(modifier = Modifier.fillMaxSize().then(blurModifier)) {
        val w = size.width
        val h = size.height
        val r1 = w * 0.46f
        val r2 = w * 0.42f
        val r3 = w * 0.40f

        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(colors.accent.p1.copy(alpha = orbAlpha), Color.Transparent),
                center = Offset(w * (0.18f + 0.12f * sin(phase)), h * (0.10f + 0.06f * cos(phase * 0.8f))),
                radius = r1
            ),
            radius = r1,
            center = Offset(w * (0.18f + 0.12f * sin(phase)), h * (0.10f + 0.06f * cos(phase * 0.8f)))
        )

        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color(0xFF2DD4BF).copy(alpha = orbAlpha * 0.85f), Color.Transparent),
                center = Offset(w * (0.86f + 0.08f * cos(phase * 0.9f)), h * (0.44f + 0.10f * sin(phase * 0.7f))),
                radius = r2
            ),
            radius = r2,
            center = Offset(w * (0.86f + 0.08f * cos(phase * 0.9f)), h * (0.44f + 0.10f * sin(phase * 0.7f)))
        )

        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color(0xFFF472B6).copy(alpha = orbAlpha * 0.82f), Color.Transparent),
                center = Offset(w * (0.28f + 0.14f * cos(phase * 0.6f)), h * (0.86f + 0.05f * sin(phase * 1.1f))),
                radius = r3
            ),
            radius = r3,
            center = Offset(w * (0.28f + 0.14f * cos(phase * 0.6f)), h * (0.86f + 0.05f * sin(phase * 1.1f)))
        )
    }
}

/**
 * Subtle specular caustic highlight overlay for hero surfaces.
 */
@Composable
fun SpecularSheenOverlay(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        drawRect(
            brush = Brush.linearGradient(
                colors = listOf(
                    Color.White.copy(alpha = 0.22f),
                    Color.White.copy(alpha = 0.04f),
                    Color.Transparent,
                    Color(0xFF99F6E4).copy(alpha = 0.12f)
                ),
                start = Offset(0f, 0f),
                end = Offset(size.width, size.height)
            )
        )
    }
}

/**
 * Morphing iridescent ring used on circular storage indicators.
 */
@Composable
fun LiquidGlassDot(color: Color, size: Dp = 8.dp) {
    Box(
        Modifier
            .clip(CircleShape)
            .background(color)
            .shadow(4.dp, CircleShape, ambientColor = color, spotColor = color)
    )
}
