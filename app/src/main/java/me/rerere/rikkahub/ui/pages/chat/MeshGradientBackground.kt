package me.rerere.rikkahub.ui.pages.chat

import android.os.Process
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import me.rerere.rikkahub.ui.context.LocalPerformanceMode
import me.rerere.rikkahub.ui.theme.LocalDarkMode
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private val DARK_BASE_GRADIENT = arrayOf(
    0.0f to Color(0xFF1B2A45),
    0.22f to Color(0xFF15223A),
    0.45f to Color(0xFF0D1626),
    0.65f to Color(0xFF0A0F18),
    1.0f to Color(0xFF080B12),
)

private val LIGHT_BASE_GRADIENT = arrayOf(
    0.0f to Color(0xFFAFD0F2),
    0.22f to Color(0xFFCBE0F6),
    0.45f to Color(0xFFF1F7FD),
    0.65f to Color(0xFFFFFFFF),
    1.0f to Color(0xFFFFFFFF),
)

private val DARK_BLOB_BLUE_COLORS = listOf(Color(0xFF3E6FB0).copy(alpha = 0.56f), Color.Transparent)
private val DARK_BLOB_TEAL_COLORS = listOf(Color(0xFF2E7D74).copy(alpha = 0.44f), Color.Transparent)
private val DARK_BLOB_LIGHT_BLUE_COLORS = listOf(Color(0xFF4A6E96).copy(alpha = 0.48f), Color.Transparent)
private val DARK_BLOB_WARM_COLORS = listOf(Color(0xFF7C5F9E).copy(alpha = 0.32f), Color.Transparent)

private val LIGHT_BLOB_BLUE_COLORS = listOf(Color(0xFF9EC5F0).copy(alpha = 0.72f), Color.Transparent)
private val LIGHT_BLOB_TEAL_COLORS = listOf(Color(0xFFA8E6E0).copy(alpha = 0.56f), Color.Transparent)
private val LIGHT_BLOB_LIGHT_BLUE_COLORS = listOf(Color(0xFFB6D7F2).copy(alpha = 0.62f), Color.Transparent)
private val LIGHT_BLOB_WARM_COLORS = listOf(Color(0xFFFFC8D2).copy(alpha = 0.42f), Color.Transparent)

/**
 * Gemini 风格动态渐变背景。
 *
 * 原理:
 *  1. 底层一个线性渐变(顶部偏蓝、底部偏白)。
 *  2. 上面叠几个 radialGradient 光斑(中心有色 → 边缘透明),天生就是柔的。
 *  3. 64 位设备沿正弦/余弦轨迹缓慢漂移，且通过 drawBehind 延后到 Draw 阶段并复用配色数组；
 *     32 位手表设备降级为静态极光缓存绘制，避免 4 路 60fps 无限动画持续唤醒渲染管线。
 */
@Composable
fun MeshGradientBackground(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit = {},
) {
    val dark = LocalDarkMode.current
    val baseGradient = if (dark) DARK_BASE_GRADIENT else LIGHT_BASE_GRADIENT
    val blueColors = if (dark) DARK_BLOB_BLUE_COLORS else LIGHT_BLOB_BLUE_COLORS
    val tealColors = if (dark) DARK_BLOB_TEAL_COLORS else LIGHT_BLOB_TEAL_COLORS
    val lightBlueColors = if (dark) DARK_BLOB_LIGHT_BLUE_COLORS else LIGHT_BLOB_LIGHT_BLUE_COLORS
    val warmColors = if (dark) DARK_BLOB_WARM_COLORS else LIGHT_BLOB_WARM_COLORS

    val animateAurora = !LocalPerformanceMode.current && Process.is64Bit()
    if (!animateAurora) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .drawWithCache {
                    val w = size.width
                    val h = size.height
                    val r = maxOf(w, h)
                    val bgBrush = Brush.verticalGradient(colorStops = baseGradient)
                    val c1 = Offset(w * 0.48f, h * 0.16f)
                    val r1 = r * 0.36f
                    val b1 = Brush.radialGradient(colors = blueColors, center = c1, radius = r1)
                    val c2 = Offset(w * 0.24f, h * 0.28f)
                    val r2 = r * 0.28f
                    val b2 = Brush.radialGradient(colors = tealColors, center = c2, radius = r2)
                    val c3 = Offset(w * 0.78f, h * 0.18f)
                    val r3 = r * 0.30f
                    val b3 = Brush.radialGradient(colors = lightBlueColors, center = c3, radius = r3)
                    val c4 = Offset(w * 0.56f, h * 0.34f)
                    val r4 = r * 0.26f
                    val b4 = Brush.radialGradient(colors = warmColors, center = c4, radius = r4)
                    onDrawBehind {
                        drawRect(bgBrush)
                        drawCircle(brush = b1, radius = r1, center = c1)
                        drawCircle(brush = b2, radius = r2, center = c2)
                        drawCircle(brush = b3, radius = r3, center = c3)
                        drawCircle(brush = b4, radius = r4, center = c4)
                    }
                },
            content = content,
        )
        return
    }

    val transition = rememberInfiniteTransition(label = "aurora")

    @Composable
    fun phase(durationMillis: Int, loops: Int, label: String): State<Float> = transition.animateFloat(
        initialValue = 0f,
        targetValue = (2 * PI * loops).toFloat(),
        animationSpec = infiniteRepeatable(tween(durationMillis * loops, easing = LinearEasing)),
        label = label,
    )
    // 保留 State 引用并在 drawBehind 内读取，彻底避免组合阶段每帧重跑
    val p1State = phase(5_500, loops = 20, "p1")
    val p2State = phase(7_000, loops = 1, "p2")
    val p3State = phase(8_500, loops = 10, "p3")
    val p4State = phase(6_200, loops = 10, "p4")

    val bgBrush = remember(dark) { Brush.verticalGradient(colorStops = baseGradient) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .drawBehind {
                drawRect(bgBrush)
                val w = size.width
                val h = size.height
                val r = maxOf(w, h)
                val p1 = p1State.value
                val p2 = p2State.value
                val p3 = p3State.value
                val p4 = p4State.value

                drawBlob(
                    center = Offset(
                        w * 0.48f + sin(p1) * w * 0.38f,
                        h * 0.08f + cos(p1 * 1.15f) * h * 0.18f,
                    ),
                    radius = r * 0.36f,
                    colors = blueColors,
                )
                drawBlob(
                    center = Offset(
                        w * 0.18f + sin(p2 + PI.toFloat() * 0.55f) * w * 0.30f,
                        h * 0.24f + cos(p2) * h * 0.20f,
                    ),
                    radius = r * 0.28f,
                    colors = tealColors,
                )
                drawBlob(
                    center = Offset(
                        w * 0.82f + sin(p3 + PI.toFloat() * 0.9f) * w * -0.34f,
                        h * 0.12f + cos(p3 * 0.9f) * h * 0.18f,
                    ),
                    radius = r * 0.30f,
                    colors = lightBlueColors,
                )
                drawBlob(
                    center = Offset(
                        w * 0.58f + sin(p4 + PI.toFloat() * 1.25f) * w * 0.28f,
                        h * 0.34f + cos(p4 * 1.1f) * h * 0.16f,
                    ),
                    radius = r * 0.26f,
                    colors = warmColors,
                )
            },
        content = content,
    )
}

/** 画一个柔光斑:中心有色,向外渐隐到透明。 */
private fun DrawScope.drawBlob(
    center: Offset,
    radius: Float,
    colors: List<Color>,
) {
    drawCircle(
        brush = Brush.radialGradient(
            colors = colors,
            center = center,
            radius = radius,
        ),
        radius = radius,
        center = center,
    )
}
