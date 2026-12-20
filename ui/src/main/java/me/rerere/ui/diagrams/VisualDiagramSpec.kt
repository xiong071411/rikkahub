package me.rerere.ui.diagrams

import androidx.compose.runtime.Immutable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.abs
import kotlin.math.hypot

private const val MAX_SPEC_LENGTH = 16_384
private const val MAX_ELEMENTS = 128
private const val MAX_POINTS = 64
private const val MAX_VIEW_SIZE = 1_000f
private const val MIN_LABEL_FONT_SIZE = 12f
private const val MAX_LABEL_FONT_SIZE = 32f

@Immutable
data class VisualDiagramPoint(val x: Float, val y: Float)

enum class VisualDiagramColor {
    TEXT,
    MUTED,
    SURFACE,
    PRIMARY,
    SECONDARY,
    TERTIARY,
    ERROR,
    RED,
    BLUE,
    GREEN,
    ORANGE,
}

@Immutable
data class VisualDiagramSpec(
    val title: String?,
    val width: Float,
    val height: Float,
    val elements: List<VisualDiagramElement>,
    val skippedElementCount: Int = 0,
) {
    companion object {
        fun fromJson(source: String): VisualDiagramSpec? = runCatching {
            require(source.length <= MAX_SPEC_LENGTH)
            val root = Json.parseToJsonElement(source) as? JsonObject ?: error("Expected an object")
            require("version" !in root || root.number("version") in listOf(1f, 2f))
            val width = root.number("width") ?: error("Missing width")
            val height = root.number("height") ?: error("Missing height")
            require(width in 20f..MAX_VIEW_SIZE && height in 20f..MAX_VIEW_SIZE)
            val sourceElements = root["elements"] as? JsonArray ?: error("Missing elements")
            require(sourceElements.isNotEmpty() && sourceElements.size <= MAX_ELEMENTS)
            val elements = mutableListOf<VisualDiagramElement>()
            var skippedElementCount = 0
            sourceElements.forEach { element ->
                val group = runCatching {
                    val raw = element as JsonObject
                    expandDiagram(if ("version" in root) raw else legacyElement(raw), width, height)
                }.getOrNull()
                if (group != null) {
                    elements.addAll(group)
                } else {
                    skippedElementCount++
                }
                require(elements.size <= 512)
            }
            require(elements.isNotEmpty())
            VisualDiagramSpec(
                title = root.string("title")?.trim()?.take(120)?.takeIf(String::isNotEmpty),
                width = width,
                height = height,
                elements = elements,
                skippedElementCount = skippedElementCount,
            )
        }.getOrNull()
    }
}

@Immutable
sealed interface VisualDiagramElement {
    data class Segment(
        val from: VisualDiagramPoint,
        val to: VisualDiagramPoint,
        val arrow: Boolean,
        val color: VisualDiagramColor,
        val strokeWidth: Float,
        val dashed: Boolean,
    ) : VisualDiagramElement

    data class Shape(
        val points: List<VisualDiagramPoint>,
        val closed: Boolean,
        val color: VisualDiagramColor,
        val fillColor: VisualDiagramColor?,
        val strokeWidth: Float,
        val dashed: Boolean,
        val label: String? = null,
        val labelColor: VisualDiagramColor = VisualDiagramColor.TEXT,
    ) : VisualDiagramElement

    data class Rectangle(
        val x: Float,
        val y: Float,
        val width: Float,
        val height: Float,
        val color: VisualDiagramColor,
        val fillColor: VisualDiagramColor?,
        val strokeWidth: Float,
        val dashed: Boolean,
        val label: String? = null,
        val labelColor: VisualDiagramColor = VisualDiagramColor.TEXT,
    ) : VisualDiagramElement

    data class Circle(
        val center: VisualDiagramPoint,
        val radius: Float,
        val color: VisualDiagramColor,
        val fillColor: VisualDiagramColor?,
        val strokeWidth: Float,
        val dashed: Boolean,
        val label: String? = null,
        val labelColor: VisualDiagramColor = VisualDiagramColor.TEXT,
    ) : VisualDiagramElement

    data class Label(
        val point: VisualDiagramPoint,
        val text: String,
        val color: VisualDiagramColor,
        val fontSize: Float,
        val alignment: Alignment,
    ) : VisualDiagramElement

    enum class Alignment {
        START,
        CENTER,
        END,
    }
}

private fun parseElement(element: JsonElement, width: Float, height: Float): VisualDiagramElement {
    val obj = element as? JsonObject ?: error("Diagram element must be an object")
    val color = obj.color("color", VisualDiagramColor.TEXT)
    val strokeWidth = obj.number("strokeWidth") ?: 2f
    require(strokeWidth in 0.5f..8f)
    val dashed = obj.boolean("dashed") ?: false
    return when (obj.string("type")) {
        "line", "arrow" -> VisualDiagramElement.Segment(
            from = obj.point("from", width, height),
            to = obj.point("to", width, height),
            arrow = obj.string("type") == "arrow",
            color = color,
            strokeWidth = strokeWidth,
            dashed = dashed,
        )

        "polyline", "polygon" -> {
            val points = obj["points"] as? JsonArray ?: error("Missing points")
            require(points.size in 2..MAX_POINTS)
            val closed = obj.string("type") == "polygon" || obj.boolean("closed") == true
            require(!closed || points.size >= 3)
            VisualDiagramElement.Shape(
                points = points.map { it.point(width, height) },
                closed = closed,
                color = color,
                fillColor = obj.fillColorOrNull("fill"),
                strokeWidth = strokeWidth,
                dashed = dashed,
                label = obj.optionalLabel(),
                labelColor = obj.color("labelColor", VisualDiagramColor.TEXT),
            )
        }

        "rect" -> {
            val rectWidth = obj.number("width") ?: error("Missing width")
            val rectHeight = obj.number("height") ?: error("Missing height")
            require(rectWidth > 0f && rectHeight > 0f)
            val (x, y) = if (obj["center"] != null) {
                val center = obj.point("center", width, height)
                (center.x - rectWidth / 2f) to (center.y - rectHeight / 2f)
            } else {
                (obj.number("x") ?: error("Missing x")) to (obj.number("y") ?: error("Missing y"))
            }
            requirePoint(x, y, width, height)
            requirePoint(x + rectWidth, y + rectHeight, width, height)
            VisualDiagramElement.Rectangle(
                x = x,
                y = y,
                width = rectWidth,
                height = rectHeight,
                color = color,
                fillColor = obj.fillColorOrNull("fill"),
                strokeWidth = strokeWidth,
                dashed = dashed,
                label = obj.optionalLabel(),
                labelColor = obj.color("labelColor", VisualDiagramColor.TEXT),
            )
        }

        "circle" -> {
            val center = obj.point("center", width, height)
            val radius = obj.number("radius") ?: error("Missing radius")
            makeCircle(
                center = center,
                radius = radius,
                width = width,
                height = height,
                color = color,
                fillColor = obj.fillColorOrNull("fill"),
                strokeWidth = strokeWidth,
                dashed = dashed,
                label = obj.optionalLabel(),
                labelColor = obj.color("labelColor", VisualDiagramColor.TEXT),
            )
        }

        "incircle", "circumcircle" -> {
            val vertices = obj["triangle"] as? JsonArray ?: error("Missing triangle")
            require(vertices.size == 3)
            val (center, radius) = triangleCircle(
                type = obj.string("type") ?: error("Missing circle type"),
                vertices = vertices.map { it.point(width, height) },
            )
            makeCircle(
                center = center,
                radius = radius,
                width = width,
                height = height,
                color = color,
                fillColor = obj.fillColorOrNull("fill"),
                strokeWidth = strokeWidth,
                dashed = dashed,
                label = obj.optionalLabel(),
                labelColor = obj.color("labelColor", VisualDiagramColor.TEXT),
            )
        }

        "text" -> {
            val point = obj.point("at", width, height)
            val text = obj.string("text")?.takeIf(String::isNotBlank) ?: error("Missing text")
            require(text.length <= 160)
            val fontSize = obj.number("fontSize") ?: 14f
            require(fontSize > 0f)
            VisualDiagramElement.Label(
                point = point,
                text = text,
                color = color,
                fontSize = fontSize.coerceIn(MIN_LABEL_FONT_SIZE, MAX_LABEL_FONT_SIZE),
                alignment = when (obj.string("align")) {
                    null, "center" -> VisualDiagramElement.Alignment.CENTER
                    "start" -> VisualDiagramElement.Alignment.START
                    "end" -> VisualDiagramElement.Alignment.END
                    else -> error("Unknown text alignment")
                },
            )
        }

        else -> error("Unknown diagram element")
    }
}

private fun makeCircle(
    center: VisualDiagramPoint,
    radius: Float,
    width: Float,
    height: Float,
    color: VisualDiagramColor,
    fillColor: VisualDiagramColor?,
    strokeWidth: Float,
    dashed: Boolean,
    label: String? = null,
    labelColor: VisualDiagramColor = VisualDiagramColor.TEXT,
): VisualDiagramElement.Circle {
    require(radius.isFinite() && radius > 0f)
    require(center.x - radius >= 0f && center.x + radius <= width)
    require(center.y - radius >= 0f && center.y + radius <= height)
    return VisualDiagramElement.Circle(
        center = center,
        radius = radius,
        color = color,
        fillColor = fillColor,
        strokeWidth = strokeWidth,
        dashed = dashed,
        label = label,
        labelColor = labelColor,
    )
}

private fun triangleCircle(
    type: String,
    vertices: List<VisualDiagramPoint>,
): Pair<VisualDiagramPoint, Float> {
    val a = vertices[0]
    val b = vertices[1]
    val c = vertices[2]
    val ax = a.x.toDouble()
    val ay = a.y.toDouble()
    val bx = b.x.toDouble()
    val by = b.y.toDouble()
    val cx = c.x.toDouble()
    val cy = c.y.toDouble()
    val twiceArea = abs((bx - ax) * (cy - ay) - (by - ay) * (cx - ax))
    require(twiceArea > 0.0001)

    val sideA = hypot(bx - cx, by - cy)
    val sideB = hypot(cx - ax, cy - ay)
    val sideC = hypot(ax - bx, ay - by)
    val (centerX, centerY, radius) = when (type) {
        "incircle" -> {
            val perimeter = sideA + sideB + sideC
            Triple(
                (sideA * ax + sideB * bx + sideC * cx) / perimeter,
                (sideA * ay + sideB * by + sideC * cy) / perimeter,
                twiceArea / perimeter,
            )
        }

        "circumcircle" -> {
            val determinant = 2.0 * ((bx - ax) * (cy - ay) - (by - ay) * (cx - ax))
            require(abs(determinant) > 0.0001)
            val squareA = ax * ax + ay * ay
            val squareB = bx * bx + by * by
            val squareC = cx * cx + cy * cy
            val centerX = (
                squareA * (by - cy) + squareB * (cy - ay) + squareC * (ay - by)
                ) / determinant
            val centerY = (
                squareA * (cx - bx) + squareB * (ax - cx) + squareC * (bx - ax)
                ) / determinant
            Triple(centerX, centerY, hypot(centerX - ax, centerY - ay))
        }

        else -> error("Unknown triangle circle type")
    }
    require(centerX.isFinite() && centerY.isFinite() && radius.isFinite())
    return VisualDiagramPoint(centerX.toFloat(), centerY.toFloat()) to radius.toFloat()
}

private fun JsonObject.point(key: String, width: Float, height: Float): VisualDiagramPoint =
    (this[key] ?: error("Missing $key")).point(width, height)

private fun JsonElement.point(width: Float, height: Float): VisualDiagramPoint {
    val array = this as? JsonArray ?: error("Point must be an array")
    require(array.size == 2)
    val point = VisualDiagramPoint(
        x = array[0].number() ?: error("Point x must be numeric"),
        y = array[1].number() ?: error("Point y must be numeric"),
    )
    requirePoint(point.x, point.y, width, height)
    return point
}

private fun requirePoint(x: Float, y: Float, width: Float, height: Float) {
    require(x.isFinite() && y.isFinite() && x in 0f..width && y in 0f..height)
}

private fun JsonObject.optionalLabel(): String? =
    string("label")?.trim()?.take(160)?.takeIf(String::isNotEmpty)

private fun JsonObject.color(key: String, default: VisualDiagramColor): VisualDiagramColor {
    val element = this[key] ?: return default
    if (element is JsonNull) return default
    return parseColor((element as? JsonPrimitive)?.contentOrNull ?: error("$key must be a color"))
}

private fun JsonObject.fillColorOrNull(key: String): VisualDiagramColor? {
    val element = this[key] ?: return null
    if (element is JsonNull) return null
    val raw = (element as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()?.lowercase()
        ?: error("$key must be a color")
    if (raw.isEmpty() || raw == "none" || raw == "transparent") return null
    return parseColor(raw)
}

private fun parseColor(value: String): VisualDiagramColor = when (value.lowercase()) {
    "text" -> VisualDiagramColor.TEXT
    "muted" -> VisualDiagramColor.MUTED
    "surface", "background" -> VisualDiagramColor.SURFACE
    "primary" -> VisualDiagramColor.PRIMARY
    "secondary" -> VisualDiagramColor.SECONDARY
    "tertiary" -> VisualDiagramColor.TERTIARY
    "error" -> VisualDiagramColor.ERROR
    "red" -> VisualDiagramColor.RED
    "blue" -> VisualDiagramColor.BLUE
    "green" -> VisualDiagramColor.GREEN
    "orange" -> VisualDiagramColor.ORANGE
    else -> error("Unknown diagram color")
}

private fun JsonObject.string(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

private fun JsonObject.number(key: String): Float? = this[key]?.number()

private fun JsonElement.number(): Float? =
    (this as? JsonPrimitive)?.doubleOrNull?.toFloat()?.takeIf(Float::isFinite)

private fun JsonObject.boolean(key: String): Boolean? =
    (this[key] as? JsonPrimitive)?.takeIf { it.content == "true" || it.content == "false" }?.content?.toBoolean()

// Expand semantic shapes into the same bounded drawing primitives as V1. An invalid
// group is discarded atomically so a half-drawn solid cannot suggest wrong geometry.
private typealias Pt = VisualDiagramPoint
private operator fun Pt.plus(b: Pt) = Pt(x + b.x, y + b.y)
private operator fun Pt.minus(b: Pt) = Pt(x - b.x, y - b.y)
private operator fun Pt.times(k: Float) = Pt(x * k, y * k)
private fun Pt.unit(): Pt {
    val len = hypot(x, y)
    require(len > .001f)
    return this * (1f / len)
}

private fun expandDiagram(o: JsonObject, w: Float, h: Float): List<VisualDiagramElement> = buildList {
    val type = o.string("type")
    val color = o.color("color", VisualDiagramColor.TEXT)
    val stroke = o.number("strokeWidth") ?: 2f
    require(stroke in .5f..8f)
    val dashed = o.boolean("dashed") ?: false
    fun point(key: String) = o.point(key, w, h)
    fun positive(key: String) = requireNotNull(o.number(key)).also { require(it in .001f..1000f) }
    fun check(p: Pt) = p.also { require(it.x in -.001f..w + .001f && it.y in -.001f..h + .001f) }
    fun line(a: Pt, b: Pt, hidden: Boolean = dashed, arrow: Boolean = false) {
        add(VisualDiagramElement.Segment(check(a), check(b), arrow, color, stroke, hidden))
    }
    fun label(at: Pt, text: String? = o.optionalLabel()) {
        if (!text.isNullOrBlank()) add(VisualDiagramElement.Label(
            Pt(at.x.coerceIn(0f,w), at.y.coerceIn(0f,h)), text.take(160), color, 14f,
            VisualDiagramElement.Alignment.CENTER,
        ))
    }
    fun path(points: List<Pt>, closed: Boolean = false, hidden: Boolean = dashed) {
        add(VisualDiagramElement.Shape(points.map(::check), closed, color,
            if (closed) o.fillColorOrNull("fill") else null, stroke, hidden))
    }
    fun arc(c: Pt, rx: Float, ry: Float, start: Float = 0f, end: Float = 360f, hidden: Boolean = dashed) {
        require(abs(end - start) in .001f..360.01f)
        path((0..48).map {
            val a = (start + (end - start) * it / 48f) * .01745329252f
            c + Pt(rx * cos(a), ry * sin(a))
        }, abs(end-start) >= 359.99f, hidden)
    }
    when (type) {
        "ellipse", "arc", "cone", "cylinder", "sphere", "pulley" -> {
            val c = point("center")
            val rx = if (type == "sphere" || type == "pulley") positive("radius") else positive("rx")
            val ry = o.number("ry")?.also { require(it > 0f) } ?: rx / 4f
            val r = Pt(rx, 0f)
            when (type) {
                "ellipse" -> arc(c, rx, ry)
                "arc" -> arc(c, rx, ry, o.number("start") ?: 0f, o.number("end") ?: 180f)
                "pulley" -> { arc(c, rx, rx); arc(c, rx / 6, rx / 6) }
                else -> {
                    arc(c, rx, ry, 0f, 180f)
                    arc(c, rx, ry, 180f, 360f, true)
                    if (type == "sphere") {
                        arc(c, rx, rx)
                    } else {
                        val top = if (type == "cone") point("apex") else c - Pt(0f, positive("height"))
                        val delta = if (type == "cone") Pt(0f, 0f) else r
                        line(top - delta, c - r)
                        line(top + delta, c + r)
                        if (type == "cylinder") arc(top, rx, ry)
                        line(top, c, true)
                        label((top + c) * .5f + Pt(5f, 0f), o.string("heightLabel"))
                    }
                    line(c, c + r, true)
                    label(c + Pt(rx / 2, -5f), o.string("radiusLabel"))
                }
            }
            label(c)
        }
        "prism", "pyramid" -> {
            val base = (o["points"] as JsonArray).map { it.point(w,h) }
            require(base.size in 3..24)
            path(base, true)
            if (type == "pyramid") base.forEach { line(it, point("apex")) }
            else {
                val offset = o["offset"] as JsonArray
                val d = Pt(offset[0].number()!!, offset[1].number()!!)
                path(base.map { it + d }, true)
                base.forEach { line(it, it + d) }
            }
        }
        "axes" -> {
            val c = point("center")
            val step = o.number("step") ?: 10f
            require(step >= maxOf(w,h) / 50f)
            line(Pt(0f,c.y), Pt(w,c.y), arrow = true)
            line(Pt(c.x,h), Pt(c.x,0f), arrow = true)
            for (i in -50..50) {
                val x = c.x + i * step
                val y = c.y + i * step
                if (x in 0f..w) line(Pt(x,c.y), Pt(x,maxOf(0f,c.y-1f)))
                if (y in 0f..h) line(Pt(c.x,y), Pt(minOf(w,c.x+1f),y))
            }
        }
        "angle", "rightAngle" -> {
            val c = point("center")
            val r = o.number("radius") ?: 6f
            require(r > 0)
            val a = (point("from") - c).unit() * r
            val b = (point("to") - c).unit() * r
            if (type == "rightAngle") path(listOf(c + a, c + a + b, c + b))
            else {
                val start = atan2(a.y, a.x) * 57.29578f
                val end = atan2(b.y, b.x) * 57.29578f
                arc(c, r, r, start, start + ((end - start + 540f) % 360f - 180f))
            }
            label(c + a + b)
        }
        "curve", "spring", "resistor", "mirror", "lens", "parallel", "equal", "dimension" -> {
            val a = point("from")
            val b = point("to")
            val mid = (a + b) * .5f
            val v = (b - a).unit()
            val n = Pt(-v.y,v.x)
            when (type) {
                "curve" -> {
                    val control = point("control")
                    path((0..32).map {
                        val t = it / 32f
                        a * ((1-t)*(1-t)) + control * (2*t*(1-t)) + b * (t*t)
                    })
                }
                "spring", "resistor" -> path((0..16).map {
                    val p = a + (b-a) * (it / 16f)
                    if (it == 0 || it == 16) p else p + n * (if (it % 2 == 1) -2.5f else 2.5f)
                })
                "parallel" -> path(listOf(mid - v*2f + n*2f, mid + v*2f, mid - v*2f - n*2f))
                "equal" -> line(mid - n*2f, mid + n*2f)
                "dimension", "lens" -> { line(mid, a, arrow = true); line(mid, b, arrow = true) }
                else -> {
                    line(a,b)
                    for (i in 1..9) {
                        val p = a + (b-a) * (i/10f)
                        line(p,p + n*2f + v*2f)
                    }
                }
            }
            label(mid - n*5f)
        }
        else -> {
            val element = parseElement(o,w,h)
            add(element)
            if (element is VisualDiagramElement.Segment) label((element.from + element.to) * .5f - Pt(0f,5f))
        }
    }
}

// Older Web answers used drawing-canvas coordinates and arbitrary hex colors.
// Normalize geometry only in memory and keep theme-safe contrast in both modes.
private fun legacyElement(raw: JsonObject): JsonObject {
    val out = raw.toMutableMap()
    fun alias(key: String, source: String) {
        if (key !in raw) raw[source]?.let { out[key] = it }
    }
    fun pair(key: String, x: String, y: String) {
        if (key !in raw && x in raw && y in raw) out[key] = JsonArray(listOf(raw.getValue(x), raw.getValue(y)))
    }
    when (raw.string("type")) {
        "line", "arrow" -> {
            pair("from", "x1", "y1")
            pair("to", "x2", "y2")
        }
        "rect" -> {
            alias("width", "w")
            alias("height", "h")
        }
        "text" -> pair("at", "x", "y")
    }
    if (raw.string("fill")?.startsWith("#") == true) out["fill"] = JsonPrimitive("surface")
    val stroke = raw.string("stroke") ?: raw.string("color")
    if (stroke?.startsWith("#") == true && stroke.length == 7) {
        val rgb = stroke.drop(1).toIntOrNull(16) ?: 0
        val r = rgb shr 16
        val g = (rgb shr 8) and 255
        val b = rgb and 255
        out["color"] = JsonPrimitive(when {
            maxOf(r,g,b) - minOf(r,g,b) < 48 -> "text"
            b > r && b > g -> "blue"
            g > r && g > b -> "green"
            else -> "orange"
        })
    }
    return JsonObject(out)
}
