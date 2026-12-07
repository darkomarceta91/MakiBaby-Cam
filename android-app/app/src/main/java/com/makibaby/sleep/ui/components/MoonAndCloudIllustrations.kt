package com.makibaby.sleep.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import com.makibaby.sleep.ui.theme.MakiTheme
import com.makibaby.sleep.ui.theme.MidnightBlue
import com.makibaby.sleep.ui.theme.PureWhite
import com.makibaby.sleep.ui.theme.SoftPastelBlue
import com.makibaby.sleep.ui.theme.StarlightGold
import com.makibaby.sleep.ui.theme.WarmBeige
import com.makibaby.sleep.ui.theme.WarmCloudHighlight

/**
 * Full-bleed atmospheric sky backdrop rendered behind the Welcome hero and status bar.
 * Adapts automatically between starry midnight navy (Dark Mode) and pastel sky clouds (Light Mode).
 */
@Composable
fun HeroSkyBackdrop(
    isDark: Boolean,
    modifier: Modifier = Modifier
) {
    val colors = MakiTheme.colors
    val transition = rememberInfiniteTransition(label = "sky_ambient")
    val twinkle by transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2800, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "twinkle"
    )
    val drift by transition.animateFloat(
        initialValue = -8f,
        targetValue = 8f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 7000, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "cloud_drift"
    )

    Canvas(modifier = modifier) {
        drawRect(brush = colors.heroBackgroundBrush)

        if (isDark) {
            // Soft moonlight halo
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        SoftPastelBlue.copy(alpha = 0.22f),
                        SoftPastelBlue.copy(alpha = 0.06f),
                        Color.Transparent
                    ),
                    center = Offset(size.width * 0.5f, size.height * 0.40f),
                    radius = size.width * 0.52f
                ),
                radius = size.width * 0.52f,
                center = Offset(size.width * 0.5f, size.height * 0.40f)
            )

            // Subtle twinkling stars
            val stars = listOf(
                Triple(0.14f, 0.22f, 3.2f),
                Triple(0.24f, 0.36f, 2.2f),
                Triple(0.32f, 0.16f, 2.6f),
                Triple(0.68f, 0.19f, 3.0f),
                Triple(0.79f, 0.30f, 2.3f),
                Triple(0.87f, 0.22f, 3.4f),
                Triple(0.18f, 0.54f, 2.0f),
                Triple(0.82f, 0.50f, 2.4f),
                Triple(0.58f, 0.14f, 1.9f),
                Triple(0.41f, 0.25f, 1.8f)
            )
            stars.forEachIndexed { idx, (fx, fy, radius) ->
                val phase = if (idx % 2 == 0) twinkle else (1.45f - twinkle)
                drawCircle(
                    color = (if (idx % 3 == 0) StarlightGold else SoftPastelBlue).copy(alpha = (0.55f * phase).coerceIn(0.2f, 0.9f)),
                    radius = radius * density,
                    center = Offset(size.width * fx, size.height * fy)
                )
            }

            // Translucent night cloud ribbons at lower edge of hero
            drawCloudShape(
                center = Offset(size.width * 0.18f + drift, size.height * 0.84f),
                scale = size.width * 0.28f,
                color = Color(0xFF192E59).copy(alpha = 0.45f)
            )
            drawCloudShape(
                center = Offset(size.width * 0.84f - drift * 0.7f, size.height * 0.80f),
                scale = size.width * 0.26f,
                color = Color(0xFF192E59).copy(alpha = 0.38f)
            )
        } else {
            // Warm gentle daylight glow behind illustration
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        WarmCloudHighlight.copy(alpha = 0.85f),
                        PureWhite.copy(alpha = 0.35f),
                        Color.Transparent
                    ),
                    center = Offset(size.width * 0.5f, size.height * 0.38f),
                    radius = size.width * 0.50f
                ),
                radius = size.width * 0.50f,
                center = Offset(size.width * 0.5f, size.height * 0.38f)
            )

            // Soft pastel daytime clouds
            drawCloudShape(
                center = Offset(size.width * 0.16f + drift, size.height * 0.30f),
                scale = size.width * 0.24f,
                color = PureWhite.copy(alpha = 0.60f)
            )
            drawCloudShape(
                center = Offset(size.width * 0.85f - drift, size.height * 0.28f),
                scale = size.width * 0.25f,
                color = PureWhite.copy(alpha = 0.62f)
            )
            drawCloudShape(
                center = Offset(size.width * 0.26f - drift * 0.6f, size.height * 0.84f),
                scale = size.width * 0.30f,
                color = PureWhite.copy(alpha = 0.55f)
            )
            drawCloudShape(
                center = Offset(size.width * 0.76f + drift * 0.6f, size.height * 0.86f),
                scale = size.width * 0.28f,
                color = PureWhite.copy(alpha = 0.55f)
            )
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawCloudShape(
    center: Offset,
    scale: Float,
    color: Color
) {
    drawRoundRect(
        color = color,
        topLeft = Offset(center.x - scale * 0.65f, center.y - scale * 0.14f),
        size = Size(scale * 1.3f, scale * 0.38f),
        cornerRadius = CornerRadius(scale * 0.2f, scale * 0.2f)
    )
    drawCircle(color = color, radius = scale * 0.24f, center = Offset(center.x - scale * 0.25f, center.y - scale * 0.12f))
    drawCircle(color = color, radius = scale * 0.30f, center = Offset(center.x + scale * 0.04f, center.y - scale * 0.20f))
    drawCircle(color = color, radius = scale * 0.21f, center = Offset(center.x + scale * 0.32f, center.y - scale * 0.10f))
}

@Composable
fun SleepingMoonIllustration(
    isDark: Boolean = MakiTheme.colors.isDark,
    modifier: Modifier = Modifier
) {
    val transition = rememberInfiniteTransition(label = "moon_float")
    val floatOffset by transition.animateFloat(
        initialValue = -5f,
        targetValue = 5f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 3800, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "offset"
    )

    Canvas(modifier = modifier) {
        val cx = size.width / 2f
        val cy = size.height / 2f + floatOffset

        if (isDark) {
            // Soft outer moonlight aura
            drawCircle(
                color = SoftPastelBlue.copy(alpha = 0.16f),
                radius = size.minDimension * 0.44f,
                center = Offset(cx, cy)
            )

            // Crescent moon using Path subtract-style curve
            val moonRadius = size.minDimension * 0.29f
            drawCircle(
                color = WarmBeige,
                radius = moonRadius,
                center = Offset(cx - moonRadius * 0.08f, cy)
            )
            drawCircle(
                color = Color(0xFF0A1632),
                radius = moonRadius * 0.84f,
                center = Offset(cx + moonRadius * 0.38f, cy - moonRadius * 0.14f)
            )

            // Sleeping closed eye
            val eyePath = Path().apply {
                moveTo(cx - moonRadius * 0.45f, cy + moonRadius * 0.06f)
                quadraticTo(
                    cx - moonRadius * 0.29f,
                    cy + moonRadius * 0.21f,
                    cx - moonRadius * 0.14f,
                    cy + moonRadius * 0.06f
                )
            }
            drawPath(
                path = eyePath,
                color = MidnightBlue,
                style = Stroke(width = 4.2f, cap = StrokeCap.Round)
            )

            // Accent star
            drawSparkleStar(
                center = Offset(cx + moonRadius * 0.78f, cy - moonRadius * 0.48f),
                radius = size.minDimension * 0.07f,
                color = StarlightGold
            )
            drawCircle(
                color = SoftPastelBlue,
                radius = size.minDimension * 0.028f,
                center = Offset(cx + moonRadius * 0.92f, cy + moonRadius * 0.18f)
            )
        } else {
            // Pastel day sky emblem: warm sunlit cloud + gentle crescent whisper
            drawCircle(
                color = PureWhite.copy(alpha = 0.72f),
                radius = size.minDimension * 0.44f,
                center = Offset(cx, cy)
            )

            // Warm pastel sun/moon glow behind cloud
            drawCircle(
                color = Color(0xFFFDE1A9),
                radius = size.minDimension * 0.20f,
                center = Offset(cx + size.minDimension * 0.16f, cy - size.minDimension * 0.14f)
            )

            // Fluffy foreground cloud
            val cloudScale = size.minDimension * 0.56f
            drawCloudShape(
                center = Offset(cx - size.minDimension * 0.03f, cy + size.minDimension * 0.08f),
                scale = cloudScale,
                color = PureWhite
            )
            drawCloudShape(
                center = Offset(cx - size.minDimension * 0.03f, cy + size.minDimension * 0.10f),
                scale = cloudScale * 0.94f,
                color = Color(0xFFEAF2FF).copy(alpha = 0.55f)
            )

            // Calm closed sleeping eye on the cloud
            val eyePath = Path().apply {
                moveTo(cx - size.minDimension * 0.10f, cy + size.minDimension * 0.07f)
                quadraticTo(
                    cx - size.minDimension * 0.03f,
                    cy + size.minDimension * 0.13f,
                    cx + size.minDimension * 0.04f,
                    cy + size.minDimension * 0.07f
                )
            }
            drawPath(
                path = eyePath,
                color = MidnightBlue.copy(alpha = 0.75f),
                style = Stroke(width = 3.8f, cap = StrokeCap.Round)
            )

            drawSparkleStar(
                center = Offset(cx - size.minDimension * 0.25f, cy - size.minDimension * 0.18f),
                radius = size.minDimension * 0.055f,
                color = Color(0xFF6B9EF2)
            )
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawSparkleStar(
    center: Offset,
    radius: Float,
    color: Color
) {
    val inner = radius * 0.32f
    val path = Path().apply {
        moveTo(center.x, center.y - radius)
        lineTo(center.x + inner, center.y - inner)
        lineTo(center.x + radius, center.y)
        lineTo(center.x + inner, center.y + inner)
        lineTo(center.x, center.y + radius)
        lineTo(center.x - inner, center.y + inner)
        lineTo(center.x - radius, center.y)
        lineTo(center.x - inner, center.y - inner)
        close()
    }
    drawPath(path = path, color = color)
}
