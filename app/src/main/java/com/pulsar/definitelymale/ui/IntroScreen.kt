package com.pulsar.definitelymale.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

private val BgVoid = Color(0xFF070A0F)
private val CyanGlow = Color(0xFF00E5FF)
private val GreenGlow = Color(0xFF00E676)
private val FireOrange = Color(0xFFFF6D00)
private val FireGold = Color(0xFFFFD54F)

@Composable
fun IntroScreen(onFinished: () -> Unit) {
    // 0 -> 1 over ~1.4s: vertical unzip
    val unzipProgress = remember { Animatable(0f) }
    // 0 -> 1 over ~1.4s: horizontal fire pass + quote
    val passProgress = remember { Animatable(0f) }
    val quoteAlpha = remember { Animatable(0f) }

    LaunchedEffect(Unit) {
        unzipProgress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 1400, easing = FastOutSlowInEasing)
        )
        quoteAlpha.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 450, easing = LinearOutSlowInEasing)
        )
        passProgress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 1300, easing = FastOutLinearInEasing)
        )
        delay(350)
        onFinished()
    }

    val uz = unzipProgress.value
    val pp = passProgress.value
    val qa = quoteAlpha.value

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(BgVoid)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { onFinished() }
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val cx = w / 2f

            // Stage 1: Vertical split curtains opening left & right as bike climbs
            if (uz < 1f) {
                val zipY = h * (1f - uz)
                val splitOffset = (w / 2f) * (uz * uz * 0.9f)

                // Left & right dark metallic shutters
                drawRect(
                    color = Color(0xFF0D131E),
                    topLeft = Offset(0f, 0f),
                    size = Size((cx - splitOffset).coerceAtLeast(0f), h)
                )
                drawRect(
                    color = Color(0xFF0D131E),
                    topLeft = Offset((cx + splitOffset).coerceAtMost(w), 0f),
                    size = Size((w - (cx + splitOffset)).coerceAtLeast(0f), h)
                )

                // Remaining zipper seam above the bike
                val teethCount = 26
                val stepY = h / teethCount
                for (i in 0..teethCount) {
                    val ty = i * stepY
                    if (ty < zipY) {
                        val toothWidth = if (i % 2 == 0) 10f else 6f
                        drawLine(
                            color = CyanGlow.copy(alpha = 0.7f),
                            start = Offset(cx - toothWidth, ty),
                            end = Offset(cx + toothWidth, ty),
                            strokeWidth = 3f
                        )
                    }
                }

                // Glowing V-unzip trail behind the climbing bike
                drawLine(
                    brush = Brush.verticalGradient(listOf(CyanGlow, GreenGlow)),
                    start = Offset(cx, zipY),
                    end = Offset(cx - splitOffset, h),
                    strokeWidth = 4f
                )
                drawLine(
                    brush = Brush.verticalGradient(listOf(CyanGlow, GreenGlow)),
                    start = Offset(cx, zipY),
                    end = Offset(cx + splitOffset, h),
                    strokeWidth = 4f
                )

                // Stylized front/top climbing bike marker
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(CyanGlow.copy(alpha = 0.9f), Color.Transparent),
                        center = Offset(cx, zipY),
                        radius = 48f
                    ),
                    radius = 48f,
                    center = Offset(cx, zipY)
                )
                drawClimbingArrowBike(cx, zipY)
            }

            // Stage 2: Horizontal fire-trail bike streak across the lower screen
            if (pp > 0f) {
                val trackY = h * 0.74f
                val bikeX = -120f + (w + 260f) * pp
                val trailLength = (w * 0.55f).coerceAtLeast(220f)
                val trailStart = (bikeX - trailLength).coerceAtLeast(0f)

                // Main fire ribbon
                drawRect(
                    brush = Brush.horizontalGradient(
                        colors = listOf(
                            Color.Transparent,
                            FireOrange.copy(alpha = 0.45f),
                            FireGold.copy(alpha = 0.95f)
                        ),
                        startX = trailStart,
                        endX = bikeX
                    ),
                    topLeft = Offset(trailStart, trackY - 7f),
                    size = Size((bikeX - trailStart).coerceAtLeast(0f), 14f)
                )

                // Outer ember streaks
                drawLine(
                    color = FireOrange.copy(alpha = 0.7f),
                    start = Offset((bikeX - trailLength * 0.8f).coerceAtLeast(0f), trackY - 14f),
                    end = Offset(bikeX - 18f, trackY - 10f),
                    strokeWidth = 3f
                )
                drawLine(
                    color = FireGold.copy(alpha = 0.65f),
                    start = Offset((bikeX - trailLength * 0.65f).coerceAtLeast(0f), trackY + 14f),
                    end = Offset(bikeX - 14f, trackY + 10f),
                    strokeWidth = 2.5f
                )

                // Headlight / exhaust glow core
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(FireGold, FireOrange.copy(alpha = 0.5f), Color.Transparent),
                        center = Offset(bikeX, trackY),
                        radius = 44f
                    ),
                    radius = 44f,
                    center = Offset(bikeX, trackY)
                )
                drawSideBikeSilhouette(bikeX, trackY)
            }
        }

        // Center Quote & Title
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 28.dp)
                .alpha(qa),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "PULSAR DEFINITELY MALE",
                color = CyanGlow,
                fontSize = 13.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = 2.sp
            )
            Text(
                text = "\"Four wheels move the body.\nTwo wheels move the soul.\"",
                color = Color.White,
                fontSize = 21.sp,
                fontWeight = FontWeight.Bold,
                fontStyle = FontStyle.Italic,
                textAlign = TextAlign.Center,
                lineHeight = 29.sp
            )
            Text(
                text = "IGNITING COCKPIT...",
                color = GreenGlow.copy(alpha = 0.85f),
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.6.sp
            )
        }

        // Subtle skip hint
        Text(
            text = "TAP TO SKIP",
            color = Color(0xFF8C9BB5).copy(alpha = 0.7f),
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.2.sp,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 26.dp)
        )
    }
}

private fun DrawScope.drawClimbingArrowBike(cx: Float, cy: Float) {
    val body = Path().apply {
        moveTo(cx, cy - 30f)
        lineTo(cx + 18f, cy + 8f)
        lineTo(cx + 8f, cy + 16f)
        lineTo(cx + 6f, cy + 32f)
        lineTo(cx - 6f, cy + 32f)
        lineTo(cx - 8f, cy + 16f)
        lineTo(cx - 18f, cy + 8f)
        close()
    }
    drawPath(body, color = Color(0xFF101826))
    drawPath(body, color = CyanGlow, style = Stroke(width = 3f))
    // Twin DRL eyes
    drawCircle(color = GreenGlow, radius = 4f, center = Offset(cx - 6f, cy - 8f))
    drawCircle(color = CyanGlow, radius = 4f, center = Offset(cx + 6f, cy - 8f))
}

private fun DrawScope.drawSideBikeSilhouette(bx: Float, by: Float) {
    // Wheels
    drawCircle(color = Color(0xFF0A0F18), radius = 14f, center = Offset(bx - 22f, by + 6f))
    drawCircle(color = FireGold, radius = 14f, center = Offset(bx - 22f, by + 6f), style = Stroke(width = 2.5f))
    drawCircle(color = Color(0xFF0A0F18), radius = 14f, center = Offset(bx + 24f, by + 6f))
    drawCircle(color = CyanGlow, radius = 14f, center = Offset(bx + 24f, by + 6f), style = Stroke(width = 2.5f))

    // Angular streetfighter body
    val frame = Path().apply {
        moveTo(bx - 26f, by - 4f)
        lineTo(bx - 6f, by - 18f)
        lineTo(bx + 12f, by - 16f)
        lineTo(bx + 28f, by - 6f)
        lineTo(bx + 14f, by + 4f)
        lineTo(bx - 10f, by + 4f)
        close()
    }
    drawPath(frame, color = Color(0xFF121926))
    drawPath(frame, color = CyanGlow, style = Stroke(width = 2.2f))
    // Headlight beam
    drawLine(
        color = Color.White,
        start = Offset(bx + 28f, by - 6f),
        end = Offset(bx + 54f, by - 4f),
        strokeWidth = 3f
    )
}
