package me.rerere.rikkahub.ui.components.ui

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isUnspecified
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.painter.Painter
import kotlin.math.max

/**
 * 全屏图片预览的缩放、平移与 90° 旋转状态（纯 Kotlin 状态，便于在 JVM 单元测试中回归边界条件）。
 */
@Immutable
internal data class ImagePreviewTransformState(
    val scale: Float = MIN_SCALE,
    val offset: Offset = Offset.Zero,
    val rotationDegrees: Int = 0,
) {
    val isZoomed: Boolean get() = scale > 1.01f

    fun transform(
        centroid: Offset,
        pan: Offset,
        zoomChange: Float,
        viewport: Size,
    ): ImagePreviewTransformState {
        val nextScale = (scale * zoomChange).coerceIn(MIN_SCALE, MAX_SCALE)
        if (nextScale <= 1.001f) {
            return copy(scale = MIN_SCALE, offset = Offset.Zero)
        }
        val factor = nextScale / scale
        val centeredCentroid = centroid - Offset(viewport.width / 2f, viewport.height / 2f)
        val nextOffset = centeredCentroid + pan - (centeredCentroid - offset) * factor
        return copy(scale = nextScale, offset = nextOffset.clamp(nextScale, viewport))
    }

    fun zoomBy(zoomFactor: Float, viewport: Size): ImagePreviewTransformState {
        val nextScale = (scale * zoomFactor).coerceIn(MIN_SCALE, MAX_SCALE)
        if (nextScale <= 1.001f) {
            return copy(scale = MIN_SCALE, offset = Offset.Zero)
        }
        val nextOffset = (offset * (nextScale / scale)).clamp(nextScale, viewport)
        return copy(scale = nextScale, offset = nextOffset)
    }

    fun doubleTap(point: Offset, viewport: Size): ImagePreviewTransformState {
        if (isZoomed) return resetZoom()
        val nextScale = DOUBLE_TAP_SCALE
        val centeredPoint = point - Offset(viewport.width / 2f, viewport.height / 2f)
        val nextOffset = centeredPoint - (centeredPoint - offset) * (nextScale / scale)
        return copy(scale = nextScale, offset = nextOffset.clamp(nextScale, viewport))
    }

    fun rotateClockwise(): ImagePreviewTransformState = copy(
        scale = MIN_SCALE,
        offset = Offset.Zero,
        rotationDegrees = normalizeRotation(rotationDegrees + 90),
    )

    fun rotateCounterClockwise(): ImagePreviewTransformState = copy(
        scale = MIN_SCALE,
        offset = Offset.Zero,
        rotationDegrees = normalizeRotation(rotationDegrees + 270),
    )

    fun resetZoom(): ImagePreviewTransformState = copy(
        scale = MIN_SCALE,
        offset = Offset.Zero,
    )

    private fun Offset.clamp(targetScale: Float, viewport: Size): Offset {
        val maxX = max(0f, viewport.width * (targetScale - 1f) / 2f)
        val maxY = max(0f, viewport.height * (targetScale - 1f) / 2f)
        return Offset(x.coerceIn(-maxX, maxX), y.coerceIn(-maxY, maxY))
    }

    companion object {
        const val MIN_SCALE = 1f
        const val MAX_SCALE = 8f
        const val DOUBLE_TAP_SCALE = 2.5f
        const val ZOOM_STEP = 1.5f

        fun normalizeRotation(degrees: Int): Int = ((degrees % 360) + 360) % 360
    }
}

/**
 * 在绘制阶段按 90° 倍数旋转 Painter，避免复制旋转后的 Bitmap（对 32 位低内存手表尤为重要）。
 */
internal class RotatedPainter(
    private val delegate: Painter,
    rotationDegrees: Int,
) : Painter() {
    private val normalizedDegrees = ImagePreviewTransformState.normalizeRotation(rotationDegrees)
    private val swapsAxes = normalizedDegrees == 90 || normalizedDegrees == 270
    private var alpha: Float = 1f
    private var colorFilter: ColorFilter? = null

    override val intrinsicSize: Size
        get() {
            val base = delegate.intrinsicSize
            if (base.isUnspecified) return Size.Unspecified
            return if (swapsAxes) Size(base.height, base.width) else base
        }

    override fun applyAlpha(alpha: Float): Boolean {
        this.alpha = alpha
        return true
    }

    override fun applyColorFilter(colorFilter: ColorFilter?): Boolean {
        this.colorFilter = colorFilter
        return true
    }

    override fun DrawScope.onDraw() {
        if (normalizedDegrees == 0) {
            with(delegate) { draw(size = size, alpha = alpha, colorFilter = colorFilter) }
            return
        }
        rotate(degrees = normalizedDegrees.toFloat(), pivot = center) {
            if (swapsAxes) {
                translate(
                    left = (size.width - size.height) / 2f,
                    top = (size.height - size.width) / 2f,
                ) {
                    with(delegate) {
                        draw(
                            size = Size(width = size.height, height = size.width),
                            alpha = alpha,
                            colorFilter = colorFilter,
                        )
                    }
                }
            } else {
                with(delegate) { draw(size = size, alpha = alpha, colorFilter = colorFilter) }
            }
        }
    }
}
