package me.rerere.ui.chemistry

import androidx.compose.ui.geometry.Offset
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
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

private fun estimateAnnotationHalfWidth(text: String): Float {
    var width = 0f
    for (ch in text) {
        width += if (ch.code > 0x7F) 16f else 9.5f
    }
    return width / 2f + 6f
}

private data class PlacedNote(
    val note: ChemicalAnnotation,
    val left: Float,
    val right: Float,
    val top: Float,
    val bottom: Float,
    val center: Offset,
    val bondMid: Offset?,
    val color: Int,
    val above: Boolean,
    val lane: Int,
    val textX: Float,
    val textY: Float,
    val halfW: Float,
)

private fun MutableList<MutableList<Pair<Float, Float>>>.laneConflicts(lane: Int, start: Float, end: Float): Boolean {
    val entries = getOrNull(lane) ?: return false
    return entries.any { (l, r) -> start < r && end > l }
}

private fun MutableList<MutableList<Pair<Float, Float>>>.findBestLane(
    centerX: Float,
    halfW: Float,
    maxLane: Int = Int.MAX_VALUE,
): Pair<Int, Float>? {
    val shifts = floatArrayOf(0f, -24f, 24f, -48f, 48f)
    var lane = 0
    while (lane <= maxLane) {
        for (shift in shifts) {
            val x = centerX + shift
            if (!laneConflicts(lane, x - halfW, x + halfW)) {
                while (size <= lane) add(mutableListOf())
                this[lane].add((x - halfW) to (x + halfW))
                return lane to x
            }
        }
        lane++
    }
    return null
}

/**
 * 先完成坐标生成、旋转与氢展开，再绑定标注：
 * 1. 按目标原子群相对分子中线的位置就近选上方或下方，不再奇偶交替把下半部原子扔到顶部；
 * 2. 同侧按真实文字宽度做 X 轴防撞，水平错开的标注共享贴近分子的第一层，减少悬空距离；
 * 3. 上下边界各自按实际占用的标注层数独立扩展，避免底部多出空白把物质名称顶远；
 * 4. circle / box / bond / zoom 若文字在外侧，补画轻细虚线引线直指目标框边或键中点。
 */
internal fun ChemicalMoleculeDiagram.annotated(notes: List<ChemicalAnnotation>): MarkedStructure {
    if (notes.isEmpty()) return MarkedStructure(this)
    val byId = atoms.filter { it.mapId > 0 }.associateBy { it.mapId }
    val valid = notes.mapNotNull { note ->
        val group = note.atoms.mapNotNull(byId::get)
        if (group.isEmpty() || group.size != note.atoms.size) null else note to group
    }
    if (valid.isEmpty()) return MarkedStructure(this)

    val molTop = atoms.minOf { it.y }
    val molBottom = atoms.maxOf { it.y }
    val molMidY = (molTop + molBottom) / 2f
    val firstAboveY = molTop - 32f
    val firstBelowY = molBottom + 32f
    val laneStep = 24f

    val aboveLanes = mutableListOf<MutableList<Pair<Float, Float>>>()
    val belowLanes = mutableListOf<MutableList<Pair<Float, Float>>>()
    val placed = mutableListOf<PlacedNote>()

    for ((note, group) in valid) {
        val color = when (note.color) {
            "orange" -> 0xFFC65912.toInt()
            "red" -> 0xFFD23D48.toInt()
            "green" -> 0xFF008566.toInt()
            else -> 0xFF2084CD.toInt()
        }
        val left = group.minOf { it.x } - 23f
        val right = group.maxOf { it.x } + 23f
        val top = group.minOf { it.y } - 19f
        val bottom = group.maxOf { it.y } + 19f
        val center = Offset((left + right) / 2f, (top + bottom) / 2f)
        val bondMid = if (note.type == "bond") {
            bonds.firstOrNull {
                atoms[it.start].mapId in note.atoms && atoms[it.end].mapId in note.atoms
            }?.let { edge ->
                val a = atoms[edge.start]
                val b = atoms[edge.end]
                Offset((a.x + b.x) / 2f, (a.y + b.y) / 2f)
            }
        } else null

        if (note.text.isEmpty() && note.type != "arrow") {
            placed.add(PlacedNote(note, left, right, top, bottom, center, bondMid, color, true, -1, center.x, center.y, 0f))
            continue
        }

        val halfW = if (note.text.isNotEmpty()) estimateAnnotationHalfWidth(note.text) else 10f
        val preferAbove = when {
            center.y < molMidY - 8f -> true
            center.y > molMidY + 8f -> false
            else -> {
                val aboveCount = aboveLanes.sumOf { it.size }
                val belowCount = belowLanes.sumOf { it.size }
                aboveCount <= belowCount
            }
        }
        val primary = if (preferAbove) aboveLanes else belowLanes
        val secondary = if (preferAbove) belowLanes else aboveLanes

        val primaryLane0 = primary.findBestLane(center.x, halfW, maxLane = 0)
        val (above, lane, textX) = if (primaryLane0 != null) {
            Triple(preferAbove, primaryLane0.first, primaryLane0.second)
        } else if (abs(center.y - molMidY) < 24f) {
            val secondaryLane0 = secondary.findBestLane(center.x, halfW, maxLane = 0)
            if (secondaryLane0 != null) {
                Triple(!preferAbove, secondaryLane0.first, secondaryLane0.second)
            } else {
                val next = requireNotNull(primary.findBestLane(center.x, halfW))
                Triple(preferAbove, next.first, next.second)
            }
        } else {
            val next = requireNotNull(primary.findBestLane(center.x, halfW))
            Triple(preferAbove, next.first, next.second)
        }
        val textY = if (above) firstAboveY - lane * laneStep else firstBelowY + lane * laneStep
        placed.add(PlacedNote(note, left, right, top, bottom, center, bondMid, color, above, lane, textX, textY, halfW))
    }

    var minX = 0f
    var maxX = width
    var minY = 0f
    var maxY = height
    for (p in placed) {
        minX = min(minX, p.left - 4f)
        maxX = max(maxX, p.right + 4f)
        minY = min(minY, p.top - 4f)
        maxY = max(maxY, p.bottom + 4f)
        if (p.lane >= 0) {
            minX = min(minX, p.textX - p.halfW - 4f)
            maxX = max(maxX, p.textX + p.halfW + 4f)
            minY = min(minY, p.textY - 12f)
            maxY = max(maxY, p.textY + 12f)
        }
    }
    val dx = (-minX).coerceAtLeast(0f)
    val dy = (-minY).coerceAtLeast(0f)
    val newWidth = maxX + dx
    val newHeight = maxY + dy

    val ink = primitives.mapTo(mutableListOf()) { it.shift(dx, dy) }
    val shifted = atoms.map { it.copy(x = it.x + dx, y = it.y + dy) }
    var detail: DetailArea? = null

    for (p in placed) {
        val note = p.note
        val left = p.left + dx
        val right = p.right + dx
        val top = p.top + dy
        val bottom = p.bottom + dy
        val center = Offset(p.center.x + dx, p.center.y + dy)
        fun stroke(a: Offset, b: Offset, width: Float = 2.3f, dashed: Boolean = note.dashed) {
            ink.add(ChemicalDrawPrimitive.Line(a.x, a.y, b.x, b.y, p.color, width, dashed))
        }
        when (note.type) {
            "circle" -> {
                val points = (0..40).map {
                    val t = it * PI / 20
                    center + Offset(cos(t).toFloat() * (right - left) * .52f, sin(t).toFloat() * (bottom - top) * .52f)
                }
                for (i in 0 until 40) {
                    if (!note.dashed || i % 4 < 2) stroke(points[i], points[i + 1], dashed = false)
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
                    val startPt = Offset(a.x, a.y)
                    val endPt = Offset(b.x, b.y)
                    val dir = (endPt - startPt) / (endPt - startPt).getDistance().coerceAtLeast(1f)
                    val n = Offset(-dir.y, dir.x)
                    repeat(edge.order) { j ->
                        val delta = n * ((j - (edge.order - 1) / 2f) * 5f)
                        stroke(startPt + dir * 22f + delta, endPt - dir * 22f + delta, 3.2f)
                    }
                }
            }
        }
        if (p.lane >= 0) {
            val tx = p.textX + dx
            val ty = p.textY + dy
            val start = Offset(tx, ty + if (p.above) 9f else -9f)
            val end = p.bondMid?.let { Offset(it.x + dx, it.y + dy) }
                ?: Offset(center.x, if (p.above) top else bottom)
            if (note.text.isNotEmpty()) {
                ink.add(ChemicalDrawPrimitive.Text(tx, ty, note.text, p.color, 16f))
            }
            if (note.type == "arrow" || note.type == "text") {
                stroke(start, end, 1.7f, dashed = note.dashed)
                if (note.type == "arrow") {
                    val u = (end - start) / (end - start).getDistance().coerceAtLeast(1f)
                    val n = Offset(-u.y, u.x) * 4f
                    ink.add(ChemicalDrawPrimitive.Polygon(listOf(end, end - u * 10f + n, end - u * 10f - n), p.color))
                }
            } else if (note.text.isNotEmpty() && (end - start).getDistance() > 8f) {
                // circle / box / bond / zoom 的外侧文字补轻细虚线引线，避免悬空脱节
                stroke(start, end, 1.3f, dashed = true)
            }
        }
    }
    return MarkedStructure(
        copy(atoms = shifted, primitives = ink, width = newWidth, height = newHeight),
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
