package me.rerere.ui.chemistry

// 这里始终从原始分子图计算，教学视图额外画出的 H 不能再次计入分子式。
internal fun ChemicalMoleculeDiagram.molecularFormula(): String {
    val counts = linkedMapOf<String, Int>()
    fun add(element: String, count: Int) {
        if (count > 0) counts[element] = (counts[element] ?: 0) + count
    }
    for (atom in atoms) {
        val key = if (atom.isotope == 0) atom.symbol else "[${atom.isotope}${atom.symbol}]"
        add(key, 1)
        add("H", atom.hydrogens)
    }
    val charge = atoms.sumOf { it.charge }
    val elements = counts.keys
    val prefix = when {
        "C" in elements -> listOf("C", "H")
        elements == setOf("O", "H") && charge == -1 -> listOf("O", "H")
        elements == setOf("N", "H") -> listOf("N", "H")
        elements == setOf("O", "H") || (elements.size == 2 && elements.any { it in listOf("F", "Cl", "Br", "I", "S") }) -> listOf("H")
        "H" in elements && elements.any { it in listOf("Na", "Li", "K", "Ca", "Mg", "Ba") } -> elements.filter { it != "O" && it != "H" } + listOf("O", "H")
        "H" in elements && "O" in elements -> listOf("H") + elements.filter { it != "O" }
        else -> emptyList()
    }
    return (prefix.filter { it in elements } + (if ("C" in elements) elements.sorted() else elements)).distinct().joinToString("") { key ->
        val n = counts.getValue(key)
        key + if (n == 1) "" else subscriptNumber(n)
    } + if (charge == 0) "" else superscriptCharge(charge)
}

private val methyleneRun = Regex("(?:CH₂){3,}")

// 保留键级和支链连接点。环闭合、立体构型、同位素等无法可靠线性化时回退到逐碳图。
internal fun ChemicalMoleculeDiagram.structuralFormula(): String? {
    if (atoms.none { it.symbol == "C" }) return molecularFormula()
    if (atoms.size == 3 && atoms.count { it.symbol == "O" } == 2 && bonds.size == 2 && bonds.all { it.order == 2 }) return "O=C=O"
    if (bonds.size != atoms.size - 1 || bonds.any { it.stereo != ChemicalBondStereo.NONE } ||
        atoms.any { it.charge != 0 || it.isotope != 0 || it.symbol == "H" }) return null
    val links = Array(atoms.size) { mutableListOf<Pair<Int, Int>>() }
    for (bond in bonds) {
        links[bond.start].add(bond.end to bond.order)
        links[bond.end].add(bond.start to bond.order)
    }
    // 同一中心上的多个甲基写在一起，保留取代基的实际连接位置。
    for (i in atoms.indices) {
        val methyl = links[i].count { atoms[it.first].shortLabel == "CH₃" }
        if (methyl >= 2 && links[i].size == atoms.size - 1 && atoms[i].symbol == "C" &&
            links[i].all { it.second == 1 } && links[i].size - methyl <= 1) {
            val other = links[i].firstOrNull { atoms[it.first].shortLabel != "CH₃" }
            if (other != null) return "(CH₃)" + subscriptNumber(methyl) + atoms[i].shortLabel + atoms[other.first].shortLabel
        }
    }
    val root = atoms.indices.filter { atoms[it].symbol == "C" }.minByOrNull { links[it].size } ?: return null
    val seen = mutableSetOf<Int>()
    fun walk(i: Int, parent: Int): String {
        if (!seen.add(i)) return ""
        val atom = atoms[i]
        val children = links[i].filter { it.first != parent }.toMutableList()
        val carbonyl = children.firstOrNull { (j, order) ->
            atom.symbol == "C" && order == 2 && atoms[j].symbol == "O" && links[j].size == 1
        }
        if (carbonyl != null) {
            children.remove(carbonyl)
            seen.add(carbonyl.first)
        }
        val head = if (carbonyl == null) atom.shortLabel else when (atom.hydrogens) {
            2 -> "HCHO"
            1 -> if (parent < 0 && children.isNotEmpty()) "HCO" else "CHO"
            else -> "CO"
        }
        val branches = children.map { (j, order) ->
            val prefix = when (order) { 2 -> "="; 3 -> "≡"; else -> "" }
            prefix + walk(j, i)
        }
        val trunk = branches.indices.maxByOrNull { branches[it].length } ?: return head
        return head + branches.filterIndexed { j, _ -> j != trunk }.groupingBy { it }.eachCount()
            .entries.joinToString("") { (s, n) -> "($s)" + if (n > 1) subscriptNumber(n) else "" } + branches[trunk]
    }
    val result = walk(root, -1)
    if (seen.size != atoms.size) return null
    return methyleneRun.replace(result) { "(CH₂)" + subscriptNumber(it.value.length / 3) }
}

internal fun ChemicalMoleculeDiagram.effectiveMode(
    molecule: ChemicalMoleculeSpec,
    requested: String,
    reaction: Boolean,
    numbered: Boolean,
): String {
    val choice = if (requested == "auto") molecule.display else requested
    if (choice != "auto") return choice
    val ring = bonds.size >= atoms.size
    if (numbered || molecule.highlight.isNotEmpty() || molecule.annotations.isNotEmpty()) {
        return if (ring) "skeletal" else "condensed"
    }
    if (!reaction) return "auto"
    if (atoms.none { it.symbol == "C" }) return "formula"
    return if (ring) "skeletal" else "structural"
}

internal fun ChemicalMoleculeDiagram.formulaText(mode: String): String? = when (mode) {
    "formula" -> molecularFormula()
    "structural" -> structuralFormula()
    else -> null
}
