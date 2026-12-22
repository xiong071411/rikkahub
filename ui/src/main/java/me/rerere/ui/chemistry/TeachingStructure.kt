package me.rerere.ui.chemistry

import androidx.compose.ui.geometry.Offset
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

internal fun ChemicalMoleculeDiagram.atomSummary(): String {
    val counts = atoms.groupingBy { it.symbol }.eachCount().toMutableMap()
    counts["H"] = (counts["H"] ?: 0) + atoms.sumOf { it.hydrogens }
    val labels = atoms.filter { it.symbol == "C" }.groupingBy { it.shortLabel }.eachCount()
    return counts.filterValues { it > 0 }.entries.joinToString("  ") { "${it.key} × ${it.value}" } +
        if (labels.isEmpty()) "" else "\n" + labels.entries.joinToString("  ") { "${it.key} × ${it.value}" }
}

// OCL removes ordinary explicit H during layout. Rebuild them from valence after
// layout, keeping labelled isotopes and charged atoms on the original graph.
internal fun ChemicalMoleculeDiagram.teachingView(
    mode: String,
    expanded: Set<Int>,
    numbered: Boolean,
    highlight: Set<Int>,
    rotation: Int,
): ChemicalMoleculeDiagram {
    if (mode == "original") return this
    if (repeatBounds != null) return linearRepeatUnit()
    val skeletal = mode == "skeletal" && atoms.size > 1
    val full = mode == "expanded" || (mode == "auto" && atoms.count { it.symbol != "H" } <= 6)
    val straight = !skeletal && atoms.size <= 6 && bonds.size == atoms.size - 1 && bonds.all {
        abs(it.start - it.end) == 1 && it.stereo == ChemicalBondStereo.NONE
    } && (atoms.size <= 2 || bonds.all { it.order == 1 })
    val length = bonds.map {
        val a = atoms[it.start]
        val b = atoms[it.end]
        Offset(a.x - b.x, a.y - b.y).getDistance()
    }.sorted().let { it.getOrNull(it.size / 2) ?: 1f }.coerceAtLeast(.01f)
    val angle = rotation * .01745329252f
    val points = atoms.mapIndexed { index, atom ->
        val p = if (straight) Offset(index * 88f, 0f) else Offset(atom.x, atom.y) * (88f / length)
        Offset(p.x * cos(angle) - p.y * sin(angle), p.x * sin(angle) + p.y * cos(angle))
    }.toMutableList()
    val edges = bonds.toMutableList()
    val labels = atoms.mapIndexed { i, atom ->
        val open = full.xor(i in expanded)
        when {
            open -> atom.fullLabel
            skeletal && atom.symbol == "C" && atom.fullLabel == "C" && atom.hydrogens < 4 -> ""
            else -> atom.shortLabel
        }
    }.toMutableList()
    atoms.forEachIndexed { i, atom ->
        if (!full.xor(i in expanded)) return@forEachIndexed
        val p = points[i]
        val occupied = bonds.mapNotNull {
            when (i) {
                it.start -> points[it.end] - p
                it.end -> points[it.start] - p
                else -> null
            }
        }.toMutableList()
        // Prefer orthogonal C-H bonds on linear chains. For rings and branches
        // maximize angular separation and distance from neighbouring labels.
        repeat(atom.hydrogens.coerceAtMost(8)) {
            val v = (0 until 24).map {
                val t = it * .261799388f
                Offset(cos(t),sin(t))
            }.maxBy { unit ->
                val gap = occupied.minOfOrNull {
                    (unit - it / it.getDistance().coerceAtLeast(.01f)).getDistance()
                } ?: 2f
                val free = points.minOf { (p + unit * 38f - it).getDistance() }.coerceAtMost(32f)
                val axis = if (straight && minOf(abs(unit.x), abs(unit.y)) < .001f && gap > .5f) 3f else 0f
                gap + free / 15f + axis
            }
            occupied.add(v)
            edges.add(ChemicalDiagramBond(i, points.size, 1, ChemicalBondStereo.NONE))
            points.add(p + v * 38f)
            labels.add("H")
        }
    }
    val origin = Offset(points.minOf { it.x } - 32f, points.minOf { it.y } - 32f)
    val coords = points.map { it - origin }
    val ink = mutableListOf<ChemicalDrawPrimitive>()
    fun segment(a: Offset, b: Offset, dashed: Boolean = false) {
        ink.add(ChemicalDrawPrimitive.Line(a.x, a.y, b.x, b.y, 0, 2f, dashed))
    }
    edges.forEach { edge ->
        val a = coords[edge.start]
        val b = coords[edge.end]
        val d = (b - a) / (b - a).getDistance().coerceAtLeast(.01f)
        val n = Offset(-d.y, d.x)
        fun gap(index: Int) = if (labels[index].isEmpty()) 0f else 11f + abs(d.x) * (labels[index].length - 1) * 5f
        val start = a + d * gap(edge.start)
        val end = b - d * gap(edge.end)
        when (edge.stereo) {
            ChemicalBondStereo.UP -> ink.add(ChemicalDrawPrimitive.Polygon(listOf(start, end + n*5f, end - n*5f), 0))
            ChemicalBondStereo.DOWN -> for (j in 1..7) {
                val c = start + (end - start) * (j/7f)
                segment(c - n*(j*.65f), c + n*(j*.65f))
            }
            else -> repeat(edge.order) { k ->
                val delta = n * ((k - (edge.order-1)/2f) * 5f)
                segment(start + delta, end + delta, edge.stereo == ChemicalBondStereo.UNKNOWN)
            }
        }
    }
    val ids = atomIds()
    val displayAtoms = coords.mapIndexed { i, p ->
        val atom = atoms.getOrNull(i) ?: ChemicalDiagramAtom(0f,0f,"H",symbol = "H")
        val id = ids.getOrNull(i) ?: 0
        val active = i < atoms.size && (id in highlight || i in expanded)
        val accent = 0xFF2084CD.toInt()
        if (labels[i].isNotEmpty()) {
            ink.add(ChemicalDrawPrimitive.Text(p.x, p.y, labels[i], if (active) accent else 0, 19f))
        } else if (active) {
            ink.add(ChemicalDrawPrimitive.Circle(p.x, p.y, 11f, accent))
        }
        if (numbered && i < atoms.size && atom.symbol != "H") {
            ink.add(ChemicalDrawPrimitive.Text(p.x + 11f, p.y - 14f, id.toString(), accent, 12f))
        }
        atom.copy(x = p.x, y = p.y, label = labels[i], mapId = id)
    }
    return copy(atoms = displayAtoms, bonds = edges, primitives = ink,
        width = coords.maxOf { it.x } + 32f, height = coords.maxOf { it.y } + 32f)
}

// Terminal carbons have one external bond each. A finite alkane would add
// two spurious hydrogens. Retain OCL's depiction for non-linear repeat units.
private fun ChemicalMoleculeDiagram.linearRepeatUnit(): ChemicalMoleculeDiagram {
    if (atoms.size < 2 || bonds.size != atoms.size - 1 ||
        atoms.any { it.symbol != "C" || it.fullLabel != "C" } ||
        bonds.any { abs(it.start - it.end) != 1 || it.order != 1 }
    ) return this
    val ink = mutableListOf<ChemicalDrawPrimitive>()
    val lastX = 52f + (atoms.size - 1) * 72f
    atoms.indices.forEach { i ->
        val x = 52f + i * 72f
        ink.add(ChemicalDrawPrimitive.Text(x, 34f, "CH₂", 0, 18f))
        if (i > 0) ink.add(ChemicalDrawPrimitive.Line(x-52f, 34f, x-20f, 34f, 0, 2f, false))
    }
    return copy(primitives = ink, width = lastX + 68f, height = 68f,
        repeatBounds = ChemicalRepeatBounds(14f,54f,Offset(32f,34f),Offset(lastX+20f,34f)))
}
