package me.rerere.ui.chemistry

import androidx.compose.ui.geometry.Offset
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

// 局部映射常见于 C[CH:1]=[O:2]。未映射的甲基不能与醛基占用相同编号。
internal fun ChemicalMoleculeDiagram.atomIds(): List<Int> {
    val used = atoms.mapNotNull { it.mapId.takeIf { n -> n > 0 } }.toMutableSet()
    var next = 1
    return atoms.map {
        if (it.mapId > 0) it.mapId else {
            while (next in used) next++
            used.add(next)
            next++
            next - 1
        }
    }
}

internal data class DetailArea(val x: Float, val y: Float, val width: Float, val height: Float)
internal data class MarkedStructure(
    val diagram: ChemicalMoleculeDiagram,
    val detail: DetailArea? = null,
)

private fun ChemicalDrawPrimitive.shift(dx: Float, dy: Float): ChemicalDrawPrimitive = when (this) {
    is ChemicalDrawPrimitive.Text -> copy(x = x + dx, y = y + dy)
    is ChemicalDrawPrimitive.Circle -> copy(x = x + dx, y = y + dy)
    is ChemicalDrawPrimitive.Line -> copy(x1 = x1 + dx, y1 = y1 + dy, x2 = x2 + dx, y2 = y2 + dy)
    is ChemicalDrawPrimitive.Polygon -> copy(points = points.map { it + Offset(dx, dy) })
}

// 先完成坐标生成、旋转与氢展开，再绑定标注。外侧文字独占一行，避免压住键和原子。
internal fun ChemicalMoleculeDiagram.annotated(notes: List<ChemicalAnnotation>): MarkedStructure {
    if (notes.isEmpty()) return MarkedStructure(this)
    val byId = atoms.filter { it.mapId > 0 }.associateBy { it.mapId }
    val valid = notes.mapNotNull { note ->
        val group = note.atoms.mapNotNull(byId::get)
        if (group.isEmpty() || group.size != note.atoms.size) null else note to group
    }
    if (valid.isEmpty()) return MarkedStructure(this)
    val labelWidth = valid.maxOf { it.first.text.length } * 17f + 24f
    val dx = (labelWidth - width).coerceAtLeast(0f) / 2f
    val rows = valid.count { it.first.text.isNotEmpty() || it.first.type == "arrow" }
    val dy = 30f * ((rows + 1) / 2)
    val ink = primitives.mapTo(mutableListOf()) { it.shift(dx, dy) }
    val shifted = atoms.map { it.copy(x = it.x + dx, y = it.y + dy) }
    var detail: DetailArea? = null
    var row = 0
    for ((note, group) in valid) {
        val color = when (note.color) {
            "orange" -> 0xFFC65912.toInt()
            "red" -> 0xFFD23D48.toInt()
            "green" -> 0xFF008566.toInt()
            else -> 0xFF2084CD.toInt()
        }
        val left = group.minOf { it.x } + dx - 23f
        val right = group.maxOf { it.x } + dx + 23f
        val top = group.minOf { it.y } + dy - 19f
        val bottom = group.maxOf { it.y } + dy + 19f
        val center = Offset((left + right) / 2f, (top + bottom) / 2f)
        fun stroke(a: Offset, b: Offset, width: Float = 2.3f) {
            ink.add(ChemicalDrawPrimitive.Line(a.x, a.y, b.x, b.y, color, width, note.dashed))
        }
        when (note.type) {
            "circle" -> {
                val points = (0..40).map {
                    val t = it * PI / 20
                    center + Offset(cos(t).toFloat() * (right - left) * .52f, sin(t).toFloat() * (bottom - top) * .52f)
                }
                for (i in 0 until 40) {
                    if (!note.dashed || i % 4 < 2) stroke(points[i], points[i + 1])
                }
            }
            "zoom", "box" -> {
                stroke(Offset(left, top), Offset(right, top))
                stroke(Offset(right, top), Offset(right, bottom))
                stroke(Offset(right, bottom), Offset(left, bottom))
                stroke(Offset(left, bottom), Offset(left, top))
                if (note.type == "zoom" && detail == null) {
                    detail = DetailArea(left - 11f, top - 11f, right - left + 22f, bottom - top + 22f)
                }
            }
            "bond" -> {
                // 只着色真实存在的键，不把模型给出的非相邻原子连成新键。
                for (edge in bonds) {
                    val a = shifted[edge.start]
                    val b = shifted[edge.end]
                    if (a.mapId !in note.atoms || b.mapId !in note.atoms) continue
                    val p = Offset(a.x, a.y)
                    val q = Offset(b.x, b.y)
                    val d = (q - p) / (q - p).getDistance().coerceAtLeast(1f)
                    val n = Offset(-d.y, d.x)
                    repeat(edge.order) { j ->
                        val delta = n * ((j - (edge.order - 1) / 2f) * 5f)
                        stroke(p + d * 22f + delta, q - d * 22f + delta, 3.2f)
                    }
                }
            }
        }
        if (note.text.isNotEmpty() || note.type == "arrow") {
            val above = row % 2 == 0
            val distance = 15f + row / 2 * 30f
            val y = if (above) dy - distance else height + dy + distance
            val margin = note.text.length * 8.5f + 5f
            val x = center.x.coerceIn(margin, width + 2 * dx - margin)
            val end = Offset(center.x, if (above) top else bottom)
            val start = Offset(x, y + (if (above) 10f else -10f))
            if (note.text.isNotEmpty()) {
                ink.add(ChemicalDrawPrimitive.Text(x, y, note.text, color, 16f))
            }
            row++
            if (note.type == "arrow" || note.type == "text") {
                stroke(start, end, 1.7f)
                if (note.type == "arrow") {
                    val u = (end - start) / (end - start).getDistance().coerceAtLeast(1f)
                    val n = Offset(-u.y, u.x) * 4f
                    ink.add(ChemicalDrawPrimitive.Polygon(listOf(end, end - u * 10f + n, end - u * 10f - n), color))
                }
            }
        }
    }
    return MarkedStructure(
        copy(atoms = shifted, primitives = ink, width = width + dx * 2, height = height + dy * 2),
        detail,
    )
}

internal fun MarkedStructure.detailDiagram(): ChemicalMoleculeDiagram? {
    val area = detail ?: return null
    return diagram.copy(
        width = area.width,
        height = area.height,
        primitives = diagram.primitives.map { it.shift(-area.x, -area.y) },
    )
}
