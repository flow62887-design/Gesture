package com.jarvisvoice.app.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.dp
import com.jarvisvoice.app.ui.theme.JarvisColors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * أورب جارفيس بشكل HUD زي الفيلم: حلقات متداخلة بتلف بسرعات واتجاهات مختلفة،
 * أقواس، وشرطات، مع الفقاعة المتموّجة والمايك في المنتصف.
 *
 * نفس التوقيع القديم: JarvisOrb(rms, active, modifier) — ما فيش حاجة تانية اتغيّرت.
 * [rms] هو مستوى المايك الحي: الحلقات بتتسع وتلف أسرع مع الصوت، وعند الصمت
 * بيفضل تنفّس هادي بس. [active] بيحدد لون نقطة الحالة وسرعة الدوران الأساسية.
 */
@Composable
fun JarvisOrb(
    rms: Float,
    active: Boolean,
    modifier: Modifier = Modifier,
) {
    val level = (rms / 0.08f).coerceIn(0f, 1f)

    val transition = rememberInfiniteTransition(label = "orb")
    // الطور للفقاعة (دورة كل ~2.85 ثانية).
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2850, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "orb-phase",
    )
    val breath by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 4000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "orb-breath",
    )
    // ثلاث دوّارات بسرعات مختلفة (درجات).
    val spinOuter by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 24000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "orb-spin-outer",
    )
    val spinMiddle by transition.animateFloat(
        initialValue = 360f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 14000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "orb-spin-middle",
    )
    val spinInner by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (active) 6000 else 12000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "orb-spin-inner",
    )

    Column(modifier = modifier) {
        Canvas(modifier = Modifier.size(220.dp)) {
            val cx = size.width / 2f
            val cy = size.height / 2f
            val center = Offset(cx, cy)
            val rMax = minOf(cx, cy) - 8.dp.toPx()
            val pulse = 1f + 0.08f * level + 0.025f * sin(breath)
            val r = rMax * pulse

            // التوهج.
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(JarvisColors.GlowNavy, Color.Transparent),
                    center = center,
                    radius = r * 0.7f,
                ),
                radius = r * 0.7f,
                center = center,
            )

            // الحلقة الخارجية الرفيعة.
            drawCircle(
                color = JarvisColors.CyanRing.copy(alpha = 0.55f),
                radius = r,
                center = center,
                style = Stroke(width = 1.dp.toPx()),
            )

            // حلقة الشرطات الخارجية (بتلف ببطء): 60 شرطة، كل خامسة أطول.
            rotate(degrees = spinOuter, pivot = center) {
                val tickColor = JarvisColors.CyanRing.copy(alpha = 0.6f)
                for (i in 0 until 60) {
                    val angle = (i * 2 * PI / 60).toFloat()
                    val inner = if (i % 5 == 0) 0.88f else 0.92f
                    drawLine(
                        color = tickColor,
                        start = Offset(cx + inner * r * cos(angle), cy + inner * r * sin(angle)),
                        end = Offset(cx + 0.96f * r * cos(angle), cy + 0.96f * r * sin(angle)),
                        strokeWidth = 1.dp.toPx(),
                    )
                }
            }

            // الحلقة الوسطى: ثلاثة أقواس سميكة بتلف عكس الاتجاه.
            val midR = r * 0.78f
            rotate(degrees = spinMiddle, pivot = center) {
                for (k in 0 until 3) {
                    drawArc(
                        color = JarvisColors.CyanWave.copy(alpha = 0.55f + 0.4f * level),
                        startAngle = k * 120f + 10f,
                        sweepAngle = 70f,
                        useCenter = false,
                        topLeft = Offset(cx - midR, cy - midR),
                        size = Size(midR * 2, midR * 2),
                        style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round),
                    )
                }
            }

            // الحلقة الداخلية: قوسين رفيعين بيلفوا أسرع مع الصوت، وبيتسعوا معاه.
            val inR = r * (0.64f + 0.04f * level)
            rotate(degrees = spinInner * (1f + level), pivot = center) {
                for (k in 0 until 2) {
                    drawArc(
                        color = JarvisColors.CyanRing.copy(alpha = 0.8f),
                        startAngle = k * 180f + 30f,
                        sweepAngle = 110f,
                        useCenter = false,
                        topLeft = Offset(cx - inR, cy - inR),
                        size = Size(inR * 2, inR * 2),
                        style = Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round),
                    )
                }
            }

            // حلقة نبض تظهر مع الصوت بس.
            if (level > 0.05f) {
                drawCircle(
                    color = JarvisColors.CyanWave.copy(alpha = 0.35f * level),
                    radius = r * (1.04f + 0.05f * level),
                    center = center,
                    style = Stroke(width = 2.dp.toPx()),
                )
            }

            // الفقاعة المتموّجة (نفس معادلة القديم).
            val blobBase = 0.46f * rMax
            val blobPath = Path()
            for (i in 0..72) {
                val angle = (i * 2 * PI / 72).toFloat()
                val radius = blobBase * (
                    1.0 + sin(5.0 * angle + phase) * 0.09 +
                        sin(3.0 * angle - phase * 1.3) * 0.05
                    ).toFloat()
                val x = cx + radius * cos(angle)
                val y = cy + radius * sin(angle)
                if (i == 0) blobPath.moveTo(x, y) else blobPath.lineTo(x, y)
            }
            blobPath.close()
            drawPath(
                path = blobPath,
                color = JarvisColors.CyanWave,
                style = Stroke(width = 2.dp.toPx()),
            )

            // أيقونة المايك في المنتصف.
            val micW = 0.13f * rMax
            val micH = 0.21f * rMax
            val micDy = -0.03f * rMax
            drawRoundRect(
                color = JarvisColors.CyanWave.copy(alpha = 0.9f),
                topLeft = Offset(cx - micW, cy - micH + micDy),
                size = Size(micW * 2, micH * 2),
                cornerRadius = CornerRadius(micW, micW),
            )
            drawArc(
                color = JarvisColors.CyanWave.copy(alpha = 0.9f),
                startAngle = 15f,
                sweepAngle = 150f,
                useCenter = false,
                topLeft = Offset(cx - 0.95f * micW, cy - 0.55f * micH + micDy),
                size = Size(1.9f * micW, 1.17f * micH),
                style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round),
            )

            // نقطة الحالة: خضراء عند النشاط، رمادية عند التوقف.
            drawCircle(
                color = if (active) JarvisColors.OkGreen else JarvisColors.TextSecondary,
                radius = 4.dp.toPx(),
                center = Offset(cx, cy + r * 0.88f),
            )
        }
        WaveformBars(rms = rms, phase = phase, modifier = Modifier.width(220.dp).height(44.dp))
    }
}

/** 24 عمود موجة؛ ارتفاع كل عمود = قاعدة صغيرة + RMS × تموّج حتمي. */
@Composable
private fun WaveformBars(rms: Float, phase: Float, modifier: Modifier = Modifier) {
    val level = (rms / 0.08f).coerceIn(0f, 1f)
    Canvas(modifier = modifier) {
        val barCount = 24
        val gap = 3.dp.toPx()
        val barWidth = (size.width - gap * (barCount - 1)) / barCount
        val centerY = size.height / 2f
        for (i in 0 until barCount) {
            val wave = 0.3f + 0.7f * abs(sin(i * 1.7f + phase * 1.5f))
            val height = size.height * (0.08f + 0.92f * level * wave)
            val x = i * (barWidth + gap)
            drawLine(
                color = JarvisColors.CyanWave.copy(alpha = 0.45f + 0.55f * level),
                start = Offset(x + barWidth / 2f, centerY - height / 2f),
                end = Offset(x + barWidth / 2f, centerY + height / 2f),
                strokeWidth = barWidth,
                cap = StrokeCap.Round,
            )
        }
    }
}
