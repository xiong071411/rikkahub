package me.rerere.ui.diagrams

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Alert02
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val MIN_READABLE_TEXT_CONTRAST = 4.5f
private val POINT_MARKER_MAX_RADIUS = 8.dp
private val EMBEDDED_LABEL_FONT_SIZES = floatArrayOf(13f, 11.5f, 10f)

@Composable
fun VisualDiagramCard(
    spec: VisualDiagramSpec,
    modifier: Modifier = Modifier,
) {
    DiagramCardFrame(title = spec.title, modifier = modifier) { contentModifier, isFullScreen ->
        val canvasSurface = if (isFullScreen) {
            MaterialTheme.colorScheme.surface
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        }
        if (isFullScreen) {
            if (spec.skippedElementCount > 0) {
                Column(
                    modifier = contentModifier,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    VisualDiagramCanvas(spec, canvasSurface, Modifier.fillMaxWidth().weight(1f))
                    VisualDiagramPartialWarning(
                        skippedCount = spec.skippedElementCount,
                        modifier = Modifier.padding(horizontal = 8.dp),
                    )
                }
            } else {
                VisualDiagramCanvas(spec, canvasSurface, contentModifier)
            }
        } else {
            Column(
                modifier = contentModifier,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val diagramHeight = (maxWidth * (spec.height / spec.width)).coerceIn(160.dp, 360.dp)
                    VisualDiagramCanvas(spec, canvasSurface, Modifier.fillMaxWidth().height(diagramHeight))
                }
                if (spec.skippedElementCount > 0) {
                    VisualDiagramPartialWarning(skippedCount = spec.skippedElementCount)
                }
            }
        }
    }
}

@Composable
private fun VisualDiagramPartialWarning(
    skippedCount: Int,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = HugeIcons.Alert02,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = MaterialTheme.colorScheme.onErrorContainer,
            )
            Text(
                text = "有 $skippedCount 个图形元素未能正确绘制，请结合文字核对",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
        }
    }
}

internal fun resolveDiagramStrokeColor(
    value: VisualDiagramColor,
    colors: ColorScheme,
    isDark: Boolean,
): Color = when (value) {
    VisualDiagramColor.TEXT -> colors.onSurface
    VisualDiagramColor.MUTED -> colors.onSurfaceVariant
    VisualDiagramColor.SURFACE -> colors.outline
    VisualDiagramColor.PRIMARY -> colors.primary
    VisualDiagramColor.SECONDARY -> colors.secondary
    VisualDiagramColor.TERTIARY -> colors.tertiary
    VisualDiagramColor.ERROR, VisualDiagramColor.RED -> colors.error
    VisualDiagramColor.BLUE -> if (isDark) Color(0xFF64B5F6) else Color(0xFF1565C0)
    VisualDiagramColor.GREEN -> if (isDark) Color(0xFF81C784) else Color(0xFF2E7D32)
    VisualDiagramColor.ORANGE -> if (isDark) Color(0xFFFFB74D) else Color(0xFFEF6C00)
    VisualDiagramColor.NONE -> Color.Transparent
}

/**
 * 大面积图形（矩形、多边形、大圆）的填充色与描边前景色解耦：
 * 始终合成为不透明的柔和浅容器色，既能遮住背后贯穿的导线，又能让框内文字在任意主题（含樱花/Claude/暗黑）保持高对比度。
 */
internal fun resolveDiagramFillColor(
    value: VisualDiagramColor,
    colors: ColorScheme,
    canvasSurface: Color,
): Color {
    val isDark = canvasSurface.luminance() < 0.5f
    val accentAlpha = if (isDark) 0.24f else 0.14f
    val softAlpha = if (isDark) 0.22f else 0.13f
    return when (value) {
        VisualDiagramColor.SURFACE, VisualDiagramColor.NONE -> canvasSurface
        VisualDiagramColor.TEXT -> colors.surfaceContainerHighest
        VisualDiagramColor.MUTED -> colors.surfaceContainerHigh
        VisualDiagramColor.PRIMARY -> colors.primary.copy(alpha = accentAlpha).compositeOver(canvasSurface)
        VisualDiagramColor.SECONDARY -> colors.secondary.copy(alpha = softAlpha).compositeOver(canvasSurface)
        VisualDiagramColor.TERTIARY -> colors.tertiary.copy(alpha = accentAlpha).compositeOver(canvasSurface)
        VisualDiagramColor.ERROR, VisualDiagramColor.RED ->
            colors.error.copy(alpha = softAlpha).compositeOver(canvasSurface)
        VisualDiagramColor.BLUE, VisualDiagramColor.GREEN, VisualDiagramColor.ORANGE ->
            resolveDiagramStrokeColor(value, colors, isDark).copy(alpha = accentAlpha).compositeOver(canvasSurface)
    }
}

internal fun diagramContrastRatio(foreground: Color, background: Color): Float {
    val fgLuminance = foreground.luminance()
    val bgLuminance = background.luminance()
    val lighter = max(fgLuminance, bgLuminance)
    val darker = min(fgLuminance, bgLuminance)
    return (lighter + 0.05f) / (darker + 0.05f)
}

internal fun ensureReadableDiagramTextColor(
    preferred: Color,
    background: Color,
    colors: ColorScheme,
): Color {
    if (diagramContrastRatio(preferred, background) >= MIN_READABLE_TEXT_CONTRAST) {
        return preferred
    }
    val candidates = listOf(colors.onSurface, Color(0xFF1A1A1A), Color(0xFFFFFFFF))
    return candidates.maxBy { diagramContrastRatio(it, background) }
}

private sealed interface FilledRegion {
    val fillColor: Color
    fun contains(point: Offset): Boolean

    data class Box(val rect: Rect, override val fillColor: Color) : FilledRegion {
        override fun contains(point: Offset): Boolean = rect.contains(point)
    }

    data class Disc(val center: Offset, val radius: Float, override val fillColor: Color) : FilledRegion {
        override fun contains(point: Offset): Boolean =
            hypot((point.x - center.x).toDouble(), (point.y - center.y).toDouble()).toFloat() <= radius
    }

    data class Polygon(val points: List<Offset>, override val fillColor: Color) : FilledRegion {
        override fun contains(point: Offset): Boolean = pointInPolygon(point, points)
    }
}

private fun pointInPolygon(point: Offset, polygon: List<Offset>): Boolean {
    if (polygon.size < 3) return false
    var inside = false
    var j = polygon.lastIndex
    for (i in polygon.indices) {
        val pi = polygon[i]
        val pj = polygon[j]
        val intersects = ((pi.y > point.y) != (pj.y > point.y)) &&
            (point.x < (pj.x - pi.x) * (point.y - pi.y) / ((pj.y - pi.y).takeIf { it != 0f } ?: 1e-6f) + pi.x)
        if (intersects) inside = !inside
        j = i
    }
    return inside
}

@Composable
internal fun VisualDiagramCanvas(
    spec: VisualDiagramSpec,
    canvasSurface: Color,
    modifier: Modifier,
) {
    val textMeasurer = rememberTextMeasurer()
    val colors = MaterialTheme.colorScheme
    val isDark = canvasSurface.luminance() < 0.5f

    Canvas(modifier) {
        val scale = min(size.width / spec.width, size.height / spec.height)
        if (!scale.isFinite() || scale <= 0f) return@Canvas
        val offsetX = (size.width - spec.width * scale) / 2f
        val offsetY = (size.height - spec.height * scale) / 2f
        val pointMarkerMaxRadiusPx = POINT_MARKER_MAX_RADIUS.toPx()
        val filledRegions = mutableListOf<FilledRegion>()

        fun map(point: VisualDiagramPoint) = Offset(offsetX + point.x * scale, offsetY + point.y * scale)
        fun strokeColor(value: VisualDiagramColor): Color = resolveDiagramStrokeColor(value, colors, isDark)
        fun fillColor(value: VisualDiagramColor): Color = resolveDiagramFillColor(value, colors, canvasSurface)
        fun stroke(width: Float, dashed: Boolean): Stroke = Stroke(
            width = width.dp.toPx(),
            cap = StrokeCap.Round,
            pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(7.dp.toPx(), 5.dp.toPx())) else null,
        )

        fun drawSegment(
            from: VisualDiagramPoint,
            to: VisualDiagramPoint,
            value: VisualDiagramColor,
            width: Float,
            dashed: Boolean,
            arrow: Boolean,
        ) {
            if (value == VisualDiagramColor.NONE) return
            val start = map(from)
            val end = map(to)
            val paint = strokeColor(value)
            val line = Path().apply {
                moveTo(start.x, start.y)
                lineTo(end.x, end.y)
            }
            drawPath(line, paint, style = stroke(width, dashed))
            if (arrow) {
                val dx = end.x - start.x
                val dy = end.y - start.y
                val length = hypot(dx.toDouble(), dy.toDouble()).toFloat().coerceAtLeast(1f)
                val headLength = min(10.dp.toPx(), length * 0.3f)
                val halfWidth = headLength * 0.42f
                val base = Offset(end.x - dx / length * headLength, end.y - dy / length * headLength)
                val normal = Offset(-dy / length, dx / length)
                val head = Path().apply {
                    moveTo(end.x, end.y)
                    lineTo(base.x + normal.x * halfWidth, base.y + normal.y * halfWidth)
                    lineTo(base.x - normal.x * halfWidth, base.y - normal.y * halfWidth)
                    close()
                }
                drawPath(head, paint)
            }
        }

        val labelBounds = mutableListOf<Rect>()
        spec.elements.sortedBy { if (it is VisualDiagramElement.Label) 1 else 0 }.forEach { element ->
            when (element) {
                is VisualDiagramElement.Segment -> drawSegment(
                    element.from,
                    element.to,
                    element.color,
                    element.strokeWidth,
                    element.dashed,
                    element.arrow,
                )

                is VisualDiagramElement.Shape -> {
                    val mappedPoints = element.points.map(::map)
                    val path = Path().apply {
                        mappedPoints.forEachIndexed { index, point ->
                            if (index == 0) moveTo(point.x, point.y) else lineTo(point.x, point.y)
                        }
                        if (element.closed) close()
                    }
                    val resolvedFill = element.fillColor?.let(::fillColor)
                    if (resolvedFill != null) {
                        drawPath(path, resolvedFill)
                        if (element.closed) {
                            filledRegions += FilledRegion.Polygon(mappedPoints, resolvedFill)
                        }
                    }
                    if (element.color != VisualDiagramColor.NONE) {
                        drawPath(path, strokeColor(element.color), style = stroke(element.strokeWidth, element.dashed))
                    }
                    element.label?.let { labelText ->
                        val minX = mappedPoints.minOf { it.x }
                        val maxX = mappedPoints.maxOf { it.x }
                        val minY = mappedPoints.minOf { it.y }
                        val maxY = mappedPoints.maxOf { it.y }
                        val center = Offset(
                            x = mappedPoints.map { it.x }.average().toFloat(),
                            y = mappedPoints.map { it.y }.average().toFloat(),
                        )
                        drawEmbeddedLabel(
                            textMeasurer = textMeasurer,
                            text = labelText,
                            center = center,
                            maxWidthPx = ((maxX - minX) * 0.85f).coerceAtLeast(24.dp.toPx()),
                            maxHeightPx = ((maxY - minY) * 0.85f).coerceAtLeast(16.dp.toPx()),
                            preferredColor = strokeColor(element.labelColor),
                            background = resolvedFill ?: canvasSurface,
                            colors = colors,
                        )
                    }
                }

                is VisualDiagramElement.Rectangle -> {
                    val topLeft = map(VisualDiagramPoint(element.x, element.y))
                    val rectSize = Size(element.width * scale, element.height * scale)
                    val rect = Rect(topLeft, rectSize)
                    val resolvedFill = element.fillColor?.let(::fillColor)
                    if (resolvedFill != null) {
                        drawRect(resolvedFill, topLeft, rectSize)
                        filledRegions += FilledRegion.Box(rect, resolvedFill)
                    }
                    if (element.color != VisualDiagramColor.NONE) {
                        val outline = Path().apply { addRect(rect) }
                        drawPath(outline, strokeColor(element.color), style = stroke(element.strokeWidth, element.dashed))
                    }
                    element.label?.let { labelText ->
                        drawEmbeddedLabel(
                            textMeasurer = textMeasurer,
                            text = labelText,
                            center = rect.center,
                            maxWidthPx = (rectSize.width - 8.dp.toPx()).coerceAtLeast(24.dp.toPx()),
                            maxHeightPx = (rectSize.height - 4.dp.toPx()).coerceAtLeast(16.dp.toPx()),
                            preferredColor = strokeColor(element.labelColor),
                            background = resolvedFill ?: canvasSurface,
                            colors = colors,
                        )
                    }
                }

                is VisualDiagramElement.Circle -> {
                    val center = map(element.center)
                    val radius = element.radius * scale
                    // 半径较小的无文字圆（电路接线点、质点、交点）保持高饱和实心色；大圆作为区域容器使用浅色填充。
                    val isPointMarker = radius <= pointMarkerMaxRadiusPx && element.label == null
                    val resolvedFill = element.fillColor?.let {
                        if (isPointMarker) strokeColor(it) else fillColor(it)
                    }
                    if (resolvedFill != null) {
                        drawCircle(resolvedFill, radius, center)
                        if (!isPointMarker) {
                            filledRegions += FilledRegion.Disc(center, radius, resolvedFill)
                        }
                    }
                    if (element.color != VisualDiagramColor.NONE) {
                        drawCircle(
                            color = strokeColor(element.color),
                            radius = radius,
                            center = center,
                            style = stroke(element.strokeWidth, element.dashed),
                        )
                    }
                    element.label?.let { labelText ->
                        drawEmbeddedLabel(
                            textMeasurer = textMeasurer,
                            text = labelText,
                            center = center,
                            maxWidthPx = (radius * 1.7f - 6.dp.toPx()).coerceAtLeast(24.dp.toPx()),
                            maxHeightPx = (radius * 1.4f).coerceAtLeast(16.dp.toPx()),
                            preferredColor = strokeColor(element.labelColor),
                            background = resolvedFill ?: canvasSurface,
                            colors = colors,
                        )
                    }
                }

                is VisualDiagramElement.Label -> {
                    val point = map(element.point)
                    val background = filledRegions.lastOrNull { it.contains(point) }?.fillColor ?: canvasSurface
                    val textColor = ensureReadableDiagramTextColor(
                        preferred = strokeColor(element.color),
                        background = background,
                        colors = colors,
                    )
                    val edgeMargin = 4.dp.toPx()
                    val availableWidth = when (element.alignment) {
                        VisualDiagramElement.Alignment.START -> size.width - point.x - edgeMargin
                        VisualDiagramElement.Alignment.CENTER -> size.width - edgeMargin * 2f
                        VisualDiagramElement.Alignment.END -> point.x - edgeMargin
                    }.coerceAtLeast(min(size.width - edgeMargin * 2f, 48.dp.toPx())).coerceAtLeast(1f)
                    val textAlign = when (element.alignment) {
                        VisualDiagramElement.Alignment.START -> TextAlign.Start
                        VisualDiagramElement.Alignment.CENTER -> TextAlign.Center
                        VisualDiagramElement.Alignment.END -> TextAlign.End
                    }
                    val style = TextStyle(
                        color = textColor,
                        fontSize = element.fontSize.sp,
                        textAlign = textAlign,
                        platformStyle = PlatformTextStyle(includeFontPadding = false),
                    )
                    val layout = textMeasurer.measure(
                        text = element.text,
                        style = style,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        constraints = Constraints(maxWidth = availableWidth.roundToInt().coerceAtLeast(1)),
                    )
                    val rawX = when (element.alignment) {
                        VisualDiagramElement.Alignment.START -> point.x
                        VisualDiagramElement.Alignment.CENTER -> point.x - layout.size.width / 2f
                        VisualDiagramElement.Alignment.END -> point.x - layout.size.width
                    }
                    val maxX = (size.width - layout.size.width - edgeMargin).coerceAtLeast(edgeMargin)
                    val maxY = (size.height - layout.size.height - edgeMargin).coerceAtLeast(edgeMargin)
                    val clampedX = rawX.coerceIn(edgeMargin, maxX)
                    val y = point.y - layout.size.height / 2f
                    val rect = sequenceOf(0, -1, 1, -2, 2).map { step ->
                        val top = (y + step * (layout.size.height + 2f)).coerceIn(edgeMargin, maxY)
                        Rect(clampedX, top, clampedX + layout.size.width, top + layout.size.height)
                    }.firstOrNull { candidate -> labelBounds.none { it.overlaps(candidate) } }
                    if (rect != null) labelBounds.add(rect)
                    drawText(layout, topLeft = rect?.topLeft ?: Offset(clampedX, y.coerceIn(edgeMargin, maxY)))
                }
            }
        }
    }
}

private fun DrawScope.drawEmbeddedLabel(
    textMeasurer: TextMeasurer,
    text: String,
    center: Offset,
    maxWidthPx: Float,
    maxHeightPx: Float,
    preferredColor: Color,
    background: Color,
    colors: ColorScheme,
) {
    val textColor = ensureReadableDiagramTextColor(preferredColor, background, colors)
    val constraintWidth = maxWidthPx.roundToInt().coerceAtLeast(1)
    var chosenLayout = textMeasurer.measure(
        text = text,
        style = TextStyle(
            color = textColor,
            fontSize = EMBEDDED_LABEL_FONT_SIZES.last().sp,
            textAlign = TextAlign.Center,
            platformStyle = PlatformTextStyle(includeFontPadding = false),
        ),
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        constraints = Constraints(maxWidth = constraintWidth),
    )
    for (fontSize in EMBEDDED_LABEL_FONT_SIZES) {
        val candidate = textMeasurer.measure(
            text = text,
            style = TextStyle(
                color = textColor,
                fontSize = fontSize.sp,
                textAlign = TextAlign.Center,
                platformStyle = PlatformTextStyle(includeFontPadding = false),
            ),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            constraints = Constraints(maxWidth = constraintWidth),
        )
        chosenLayout = candidate
        if (!candidate.hasVisualOverflow && candidate.size.height <= maxHeightPx) {
            break
        }
    }
    val edgeMargin = 2.dp.toPx()
    val maxX = (size.width - chosenLayout.size.width - edgeMargin).coerceAtLeast(edgeMargin)
    val maxY = (size.height - chosenLayout.size.height - edgeMargin).coerceAtLeast(edgeMargin)
    val topLeft = Offset(
        x = (center.x - chosenLayout.size.width / 2f).coerceIn(edgeMargin, maxX),
        y = (center.y - chosenLayout.size.height / 2f).coerceIn(edgeMargin, maxY),
    )
    drawText(chosenLayout, topLeft = topLeft)
}
