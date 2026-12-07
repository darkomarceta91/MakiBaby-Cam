package com.makibaby.sleep.ui.components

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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import com.makibaby.sleep.ui.theme.MidnightBlue
import com.makibaby.sleep.ui.theme.SoftPastelBlue
import com.makibaby.sleep.ui.theme.WarmBeige

@Composable
fun SleepingMoonIllustration(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "moon_float")
    val floatOffset by transition.animateFloat(
        initialValue = -4f,
        targetValue = 4f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 4000, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "offset"
    )

    Canvas(modifier = modifier) {
        val cx = size.width / 2f
        val cy = size.height / 2f + floatOffset

        // Soft pastel cloud backdrop
        drawCircle(
            color = SoftPastelBlue.copy(alpha = 0.25f),
            radius = size.minDimension * 0.42f,
            center = Offset(cx, cy)
        )

        // Crescent moon
        val moonRadius = size.minDimension * 0.28f
        drawCircle(
            color = WarmBeige,
            radius = moonRadius,
            center = Offset(cx - moonRadius * 0.1f, cy)
        )
        drawCircle(
            color = MidnightBlue,
            radius = moonRadius * 0.85f,
            center = Offset(cx + moonRadius * 0.35f, cy - moonRadius * 0.12f)
        )

        // Sleeping closed eye
        val eyePath = Path().apply {
            moveTo(cx - moonRadius * 0.45f, cy + moonRadius * 0.05f)
            quadraticTo(
                cx - moonRadius * 0.30f,
                cy + moonRadius * 0.20f,
                cx - moonRadius * 0.15f,
                cy + moonRadius * 0.05f
            )
        }
        drawPath(
            path = eyePath,
            color = MidnightBlue,
            style = Stroke(width = 4f, cap = StrokeCap.Round)
        )

        // Small glowing star
        drawCircle(
            color = Color(0xFFFDE68A),
            radius = size.minDimension * 0.045f,
            center = Offset(cx + moonRadius * 0.72f, cy - moonRadius * 0.45f)
        )
    }
}
