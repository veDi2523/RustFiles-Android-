package com.zomofile.manager

import android.provider.Settings
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

val LocalReducedMotion = compositionLocalOf { false }
val LocalAnimSpeed = compositionLocalOf { 1.0f }     // 0.5x = snappy, 2.0x = relaxed
val LocalBounciness = compositionLocalOf { 0.65f }   // 0.0 = smooth/no bounce, 1.0 = super bouncy
val LocalGlassIcons = compositionLocalOf { false }   // false = Minimal vector icons, true = Glass PNG icons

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
 * Dynamic spring physics engine driven by user Animation Speed & Bounciness sliders.
 */
object LiquidPhysics {
    private fun scaleStiffness(base: Float, speed: Float): Float {
        val s = speed.coerceIn(0.4f, 2.5f)
        return base / (s * s)
    }

    private fun dampingFromBounce(bounciness: Float, floor: Float = 0.40f, ceil: Float = 0.96f): Float {
        val b = bounciness.coerceIn(0f, 1f)
        return ceil - (ceil - floor) * b
    }

    fun <T> morphSpring(reduced: Boolean = false, speed: Float = 1f, bounciness: Float = 0.65f) =
        if (reduced) tween<T>(durationMillis = 0)
        else spring<T>(
            dampingRatio = dampingFromBounce(bounciness, floor = 0.42f, ceil = 0.95f),
            stiffness = scaleStiffness(380f, speed)
        )

    fun <T> tactileSpring(reduced: Boolean = false, speed: Float = 1f, bounciness: Float = 0.65f) =
        if (reduced) tween<T>(durationMillis = 0)
        else spring<T>(
            dampingRatio = dampingFromBounce(bounciness, floor = 0.36f, ceil = 0.92f),
            stiffness = scaleStiffness(520f, speed)
        )

    fun <T> elasticBounce(reduced: Boolean = false, speed: Float = 1f, bounciness: Float = 0.65f) =
        if (reduced) tween<T>(durationMillis = 0)
        else spring<T>(
            dampingRatio = dampingFromBounce(bounciness, floor = 0.38f, ceil = 0.92f),
            stiffness = scaleStiffness(300f, speed)
        )
}

/**
 * Crisp elevated card surface; in Camo theme renders ultra-translucent liquid glass
 * with chromatic RGB-split edge refraction and top-left specular highlights.
 */
@Composable
fun Modifier.rfCard(
    colors: RfColors,
    shape: Shape = RoundedCornerShape(20.dp),
    fillTint: Color? = null
): Modifier {
    val fillBrush = if (fillTint != null) {
        Brush.verticalGradient(listOf(fillTint, fillTint.copy(alpha = (fillTint.alpha * 0.85f))))
    } else if (colors.isCamo) {
        // Ultra-clear glass body inspired by CSS rgba(255,255,255,0.01) + subtle readability veil
        Brush.verticalGradient(
            listOf(
                Color(0x28FFFFFF),
                Color(0x12FFFFFF),
                Color(0x1A0B1018)
            )
        )
    } else {
        Brush.verticalGradient(listOf(colors.surface, colors.surface))
    }

    return if (colors.isCamo) {
        this
            .clip(shape)
            .background(fillBrush, shape)
            .drawWithCache {
                val outline = shape.createOutline(size, layoutDirection, this)
                // Inner top-left caustic glow (inset 0 0 12px rgba(255,255,255,0.2))
                val caustic = Brush.radialGradient(
                    colors = listOf(Color(0x36FFFFFF), Color(0x0EFFFFFF), Color.Transparent),
                    center = Offset(size.width * 0.14f, size.height * 0.08f),
                    radius = (maxOf(size.width, size.height) * 0.72f).coerceAtLeast(1f)
                )
                // Outer 1px glass rim (inset 0 0 0 1px rgba(255,255,255,0.15))
                val baseRim = Brush.linearGradient(
                    colors = listOf(
                        Color(0x88FFFFFF),
                        Color(0x30FFFFFF),
                        Color(0x22FFFFFF),
                        Color(0x55FFFFFF)
                    ),
                    start = Offset.Zero,
                    end = Offset(size.width, size.height)
                )
                // Chromatic RGB dispersion split inspired by SVG #lg-filter (144/142/140)
                val chromaRim = Brush.linearGradient(
                    colors = listOf(
                        Color(0x80FFFFFF),
                        Color(0x45FF6B9D),
                        Color(0x4567E8F9),
                        Color(0x40A78BFA),
                        Color(0x66FFFFFF)
                    ),
                    start = Offset(0f, size.height * 0.15f),
                    end = Offset(size.width, size.height * 0.85f)
                )
                // Sharp top-left specular bevel (inset 1.5px 1.5px 0 rgba(255,255,255,0.5))
                val specular = Brush.linearGradient(
                    colors = listOf(
                        Color(0x99FFFFFF),
                        Color(0x28FFFFFF),
                        Color.Transparent,
                        Color(0x26FFFFFF)
                    ),
                    start = Offset.Zero,
                    end = Offset(size.width * 0.9f, size.height * 0.9f)
                )
                onDrawWithContent {
                    drawContent()
                    drawOutline(outline = outline, brush = caustic)
                    drawOutline(outline = outline, brush = chromaRim, style = Stroke(width = 2.0.dp.toPx()))
                    drawOutline(outline = outline, brush = baseRim, style = Stroke(width = 1.0.dp.toPx()))
                    drawOutline(outline = outline, brush = specular, style = Stroke(width = 1.3.dp.toPx()))
                }
            }
    } else {
        val rim = Brush.linearGradient(
            colors = listOf(
                if (colors.isDark) Color.White.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.85f),
                colors.accent.p1.copy(alpha = if (colors.isDark) 0.18f else 0.12f),
                colors.border
            )
        )
        this
            .clip(shape)
            .background(fillBrush, shape)
            .border(width = 0.9.dp, brush = rim, shape = shape)
    }
}

/**
 * Bouncy GPU-only tactile press feedback driven by user Animation Speed & Bounciness.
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
    val speed = LocalAnimSpeed.current
    val bounce = LocalBounciness.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()

    val sx by animateFloatAsState(
        targetValue = if (pressed) pressScaleX else 1f,
        animationSpec = LiquidPhysics.tactileSpring(reduced, speed, bounce),
        label = "lp_sx"
    )
    val sy by animateFloatAsState(
        targetValue = if (pressed) pressScaleY else 1f,
        animationSpec = LiquidPhysics.tactileSpring(reduced, speed, bounce),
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
 * Morphing animated icon that smoothly rotates, scales, and crossfades on state change.
 */
@Composable
fun MorphIcon(
    icon: ImageVector,
    tint: Color,
    modifier: Modifier = Modifier
) {
    val reduced = LocalReducedMotion.current
    val speed = LocalAnimSpeed.current
    val bounce = LocalBounciness.current
    AnimatedContent(
        targetState = icon,
        transitionSpec = {
            (fadeIn(LiquidPhysics.morphSpring(reduced, speed, bounce)) +
                scaleIn(LiquidPhysics.tactileSpring(reduced, speed, bounce), initialScale = 0.45f)) togetherWith
                (fadeOut(tween(if (reduced) 0 else 110)) +
                    scaleOut(tween(if (reduced) 0 else 110), targetScale = 0.45f))
        },
        label = "morph_icon"
    ) { target ->
        Icon(target, contentDescription = null, tint = tint, modifier = modifier)
    }
}
