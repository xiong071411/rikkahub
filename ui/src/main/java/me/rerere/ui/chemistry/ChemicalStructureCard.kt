package me.rerere.ui.chemistry

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import me.rerere.ui.diagrams.VisualDiagramCanvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.material3.FilterChip
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.rerere.ui.diagrams.DiagramCardFrame
import me.rerere.ui.diagrams.LocalDiagramIsZoomed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

private const val MAX_INLINE_MOLECULE_HEIGHT_DP = 250f
private const val MAX_INLINE_LARGE_MOLECULE_HEIGHT_DP = 280f
private const val MAX_INLINE_DISPLAY_SCALE = 1.0f
private const val MAX_TINY_MOLECULE_DISPLAY_SCALE = 1.18f
private const val TINY_MOLECULE_EXTENT_DP = 100f
private const val MAX_INLINE_REACTION_HEIGHT_DP = 164f
private const val MAX_INLINE_REACTION_SCALE = 0.9f
private const val MAX_FULLSCREEN_REACTION_HEIGHT_DP = 320f
private const val MAX_FULLSCREEN_REACTION_SCALE = 1.6f
private const val MIN_STROKE_PX = 1.15f

/** Builds molecule coordinates away from the UI thread and falls back to source when parsing fails. */
@Composable
fun ChemicalStructureBlock(
    spec: ChemicalStructureSpec,
    modifier: Modifier = Modifier,
    fallback: @Composable () -> Unit,
) {
    androidx.compose.runtime.key(spec) {
        ChemicalStructureContent(spec, modifier, fallback)
    }
}

@Composable
private fun ChemicalStructureContent(
    spec: ChemicalStructureSpec,
    modifier: Modifier,
    fallback: @Composable () -> Unit,
) {
    val result = produceState<ChemicalDiagramResult>(ChemicalDiagramResult.Loading, spec) {
        value = withContext(Dispatchers.Default) {
            try {
                ChemicalDiagramResult.Ready(
                    reactants = spec.reactants.map(::buildChemicalMoleculeDiagram),
                    products = spec.products.map(::buildChemicalMoleculeDiagram),
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ChemicalDiagramResult.Invalid
            }
        }
    }.value

    when (result) {
        ChemicalDiagramResult.Loading -> Box(
            modifier = modifier
                .fillMaxWidth()
                .height(148.dp),
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
        }

        ChemicalDiagramResult.Invalid -> fallback()
        is ChemicalDiagramResult.Ready -> {
            var mode by remember(spec) { mutableStateOf("auto") }
            var overrides by remember(spec) { mutableStateOf(emptyMap<Int, String>()) }
            var expanded by remember(spec) { mutableStateOf(emptySet<Int>()) }
            var numbered by remember(spec) { mutableStateOf<Boolean?>(null) }
            var stats by remember(spec) { mutableStateOf(false) }
            var showNotes by remember(spec) { mutableStateOf(true) }
            val reaction = spec.type == ChemicalStructureType.REACTION
            val entries = remember(spec) { spec.reactants + spec.products }
            val source = remember(result) { result.reactants + result.products }
            val hasNotes = spec.overlay != null || entries.any {
                it.annotations.isNotEmpty() || it.highlight.isNotEmpty() || it.overlay != null || it.label != null || it.numbered
            }
            val modelNumbering = spec.numbered || entries.any { it.numbered }
            // 生成氢坐标和绘制标注在后台完成，切换时保留上一帧，避免聊天列表高度闪动。
            val views by produceState<List<ParticipantView>>(
                emptyList(), source, spec, mode, overrides, expanded, numbered, showNotes,
            ) {
                val selected = mode
                val local = overrides
                val opened = expanded
                val ids = numbered
                val notes = showNotes
                value = withContext(Dispatchers.Default) {
                    source.mapIndexed { i, diagram ->
                        val item = entries[i]
                        val requested = local[i] ?: selected
                        val target = if (reaction && i !in local && requested == "auto" && item.display == "auto") spec.display else requested
                        val number = ids ?: (notes && (item.numbered || spec.numbered))
                        val resolved = diagram.effectiveMode(item, target, reaction, number)
                        val formula = if (resolved == "structural" && ('/' in item.smiles || '\\' in item.smiles)) {
                            null
                        } else diagram.formulaText(resolved)
                        val show = notes && resolved != "original"
                        val drawing = if (formula == null) {
                            val view = diagram.teachingView(
                                resolved, opened, number, if (show) item.highlight else emptySet(), item.rotation,
                            )
                            if (show) view.annotated(item.annotations) else MarkedStructure(view.copy(label = null))
                        } else MarkedStructure(diagram)
                        ParticipantView(item, drawing.diagram, formula, resolved, drawing.detailDiagram())
                    }
                }
            }
            Column(modifier) {
                if (spec.type != ChemicalStructureType.POLYMER) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        displayModes.forEach { (key, title) ->
                            FilterChip(selected = mode == key, onClick = {
                                mode = key
                                expanded = emptySet()
                                overrides = emptyMap()
                            }, label = { Text(title) })
                        }
                        if (hasNotes) {
                            FilterChip(selected = showNotes, onClick = { showNotes = !showNotes }, label = { Text("显示标注") })
                        }
                        FilterChip(
                            selected = numbered ?: modelNumbering,
                            onClick = { numbered = !(numbered ?: modelNumbering) },
                            label = { Text("编号") },
                        )
                        FilterChip(selected = stats, onClick = { stats = !stats }, label = { Text("统计") })
                    }
                }
                if (views.isEmpty()) {
                    Spacer(Modifier.height(148.dp))
                } else {
                    ChemicalStructureCard(
                        spec, views, showNotes,
                        onMode = { i, next ->
                            overrides = if (next == null) overrides - i else overrides + (i to next)
                        },
                        onAtom = if (spec.type == ChemicalStructureType.MOLECULE && views.first().mode != "original") {
                            { index ->
                                if (index < source.first().atoms.size) {
                                    expanded = if (index in expanded) expanded - index else expanded + index
                                }
                            }
                        } else null,
                    )
                    if (showNotes) {
                        views.forEach { item ->
                            item.detail?.let { detail ->
                                Text(
                                    item.spec.annotations.firstOrNull { it.type == "zoom" }?.text?.ifBlank { "局部放大" } ?: "局部放大",
                                    style = MaterialTheme.typography.labelMedium,
                                )
                                MoleculeDiagramCanvas(detail, null, Modifier.fillMaxWidth().height(156.dp).clipToBounds())
                            }
                        }
                    }
                }
                if (stats) source.forEach { Text(it.atomSummary(), style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}

private val displayModes = listOf(
    "auto" to "教学", "structural" to "结构简式", "formula" to "分子式",
    "expanded" to "全展开", "condensed" to "逐碳", "skeletal" to "键线式", "original" to "原图",
)

private data class ParticipantView(
    val spec: ChemicalMoleculeSpec,
    val diagram: ChemicalMoleculeDiagram,
    val formula: String?,
    val mode: String,
    val detail: ChemicalMoleculeDiagram?,
)

private sealed interface ChemicalDiagramResult {
    data object Loading : ChemicalDiagramResult
    data object Invalid : ChemicalDiagramResult
    data class Ready(
        val reactants: List<ChemicalMoleculeDiagram>,
        val products: List<ChemicalMoleculeDiagram>,
    ) : ChemicalDiagramResult
}

@Composable
private fun ChemicalStructureCard(
    spec: ChemicalStructureSpec,
    views: List<ParticipantView>,
    showNotes: Boolean,
    onMode: (Int, String?) -> Unit,
    onAtom: ((Int) -> Unit)?,
) {
    DiagramCardFrame(title = spec.name) { contentModifier, isFullScreen ->
        val isZoomed = isFullScreen && LocalDiagramIsZoomed.current
        BoxWithConstraints(contentModifier, contentAlignment = Alignment.Center) {
            val availableWidth = maxWidth.value
            val availableHeight = maxHeight.value
            val surface = MaterialTheme.colorScheme.surfaceContainerLow
            if (spec.type != ChemicalStructureType.REACTION) {
                val item = views.single()
                val diagram = item.diagram
                val formula = item.formula
                if (formula != null) {
                    Text(
                        text = formula,
                        modifier = Modifier.horizontalScroll(rememberScrollState(), enabled = !isZoomed).padding(vertical = 18.dp),
                        style = MaterialTheme.typography.titleLarge,
                        fontSize = if (isFullScreen) 34.sp else 22.sp,
                        softWrap = false,
                    )
                } else {
                    val scale = minOf(
                        availableWidth / diagram.width,
                        (if (diagram.atoms.size >= 36) MAX_INLINE_LARGE_MOLECULE_HEIGHT_DP else MAX_INLINE_MOLECULE_HEIGHT_DP) / diagram.height,
                        if (max(diagram.width, diagram.height) < TINY_MOLECULE_EXTENT_DP) MAX_TINY_MOLECULE_DISPLAY_SCALE
                        else MAX_INLINE_DISPLAY_SCALE,
                    ).coerceAtLeast(.01f)
                    Box(contentAlignment = Alignment.Center) {
                        MoleculeItem(
                            diagram = diagram,
                            modifier = if (isFullScreen) Modifier.fillMaxSize() else Modifier,
                            fillAvailableSpace = isFullScreen,
                            width = diagram.width * scale,
                            height = diagram.height * scale,
                            repeatLabel = spec.repeatLabel,
                            onAtom = onAtom,
                        )
                        if (showNotes && item.mode != "original") item.spec.overlay?.let {
                            VisualDiagramCanvas(it, surface, Modifier.matchParentSize())
                        }
                    }
                }
            } else {
                val limit = if (isFullScreen) min(availableHeight * .72f, MAX_FULLSCREEN_REACTION_HEIGHT_DP)
                    else MAX_INLINE_REACTION_HEIGHT_DP
                val cap = if (isFullScreen) MAX_FULLSCREEN_REACTION_SCALE else MAX_INLINE_REACTION_SCALE
                // 同一式子共用字号与运算符比例。限定复杂图的尺寸，不把小分子拉满整块屏幕。
                val unit = if (isFullScreen) 26f else if (availableWidth < 280f) 17f else 19f
                Box(
                    Modifier.horizontalScroll(rememberScrollState(), enabled = !isZoomed).widthIn(min = availableWidth.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        views.forEachIndexed { i, view ->
                            when (i) {
                                0 -> Unit
                                spec.reactants.size -> ReactionArrow(spec, unit)
                                else -> ReactionPlus(unit)
                            }
                            ReactionParticipant(
                                view, unit, availableWidth, limit, cap, showNotes,
                                onMode = { onMode(i, it) },
                            )
                        }
                    }
                    if (showNotes) spec.overlay?.let { VisualDiagramCanvas(it, surface, Modifier.matchParentSize()) }
                }
            }
        }
    }
}

@Composable
private fun ReactionParticipant(
    view: ParticipantView,
    unit: Float,
    availableWidth: Float,
    limit: Float,
    cap: Float,
    showNotes: Boolean,
    onMode: (String?) -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val molecule = view.spec
    val diagram = view.diagram
    val scale = reactionItemScale(diagram, availableWidth, limit, cap)
    val font = TextStyle(fontSize = unit.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.sp)
    val caption = molecule.label?.takeIf { showNotes }
    Box {
        Column(
            Modifier.clickable(onClickLabel = "切换该物质的显示方式") { menu = true }.padding(horizontal = 2.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // 标签上下留同高空间，使短式、分子结构和运算符始终共用一条中心线。
            if (caption != null) Spacer(Modifier.height(unit.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (molecule.coefficient != 1) Text(molecule.coefficient.toString(), style = font)
                Box(contentAlignment = Alignment.Center) {
                    if (view.formula != null) {
                        Text(view.formula, style = font, softWrap = false, modifier = Modifier.padding(vertical = 10.dp))
                    } else {
                        MoleculeDiagramCanvas(
                            diagram, null, Modifier.width((diagram.width * scale).dp).height((diagram.height * scale).dp),
                        )
                    }
                    if (showNotes && view.mode != "original") molecule.overlay?.let {
                        VisualDiagramCanvas(it, MaterialTheme.colorScheme.surfaceContainerLow, Modifier.matchParentSize())
                    }
                }
                molecule.state?.let {
                    Text(if (it == "↓" || it == "↑") it else "($it)", style = font)
                }
            }
            if (caption != null) {
                Text(caption, modifier = Modifier.height(unit.dp), style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("跟随整图") }, onClick = { menu = false; onMode(null) })
            displayModes.forEach { (key, label) ->
                DropdownMenuItem(
                    text = { Text(if (view.mode == key) "✓ $label" else label) },
                    onClick = { menu = false; onMode(key) },
                )
            }
        }
    }
}

private fun reactionItemScale(
    diagram: ChemicalMoleculeDiagram,
    availableWidth: Float,
    maxHeight: Float,
    maxScale: Float,
): Float {
    val widthCap = (availableWidth * 0.75f).coerceAtLeast(150f)
    return minOf(
        widthCap / diagram.width,
        maxHeight / diagram.height,
        maxScale,
    ).coerceAtLeast(0.01f)
}

@Composable
private fun MoleculeItem(
    diagram: ChemicalMoleculeDiagram,
    modifier: Modifier = Modifier,
    width: Float = diagram.width,
    height: Float = diagram.height,
    fillAvailableSpace: Boolean = false,
    repeatLabel: String? = null,
    onAtom: ((Int) -> Unit)? = null,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        val canvasModifier = if (fillAvailableSpace) {
            Modifier
                .fillMaxWidth()
                .weight(1f)
        } else {
            Modifier
                .width(width.dp)
                .height(height.dp)
        }
        val clickable = if (onAtom == null) canvasModifier else canvasModifier.pointerInput(diagram, onAtom) {
            detectTapGestures { hit ->
                val scale = min(size.width / diagram.width, size.height / diagram.height)
                val x = (hit.x - size.width / 2f) / scale + diagram.width / 2f
                val y = (hit.y - size.height / 2f) / scale + diagram.height / 2f
                fun distance(i: Int) = hypot(x - diagram.atoms[i].x, y - diagram.atoms[i].y)
                diagram.atoms.indices.minByOrNull(::distance)?.takeIf { distance(it) < 25f }?.let(onAtom)
            }
        }
        MoleculeDiagramCanvas(diagram, repeatLabel, clickable)
        diagram.label?.let { label ->
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
            )
        }
    }
}

@Composable
private fun ReactionPlus(unit: Float) {
    val color = MaterialTheme.colorScheme.onSurface
    Canvas(Modifier.size((unit * 1.52f).dp)) {
        val arm = size.width * .265f
        val width = size.width * .073f
        drawLine(color, center - Offset(arm, 0f), center + Offset(arm, 0f), width, StrokeCap.Round)
        drawLine(color, center - Offset(0f, arm), center + Offset(0f, arm), width, StrokeCap.Round)
    }
}

@Composable
private fun ReactionArrow(spec: ChemicalStructureSpec, unit: Float) {
    val color = MaterialTheme.colorScheme.onSurface
    val text = MaterialTheme.typography.labelMedium.copy(fontSize = (unit * .68f).sp, lineHeight = (unit * .86f).sp)
    // 两行同时测量，在最长条件下方居中画箭头，不以条件长度改变方程式中线。
    Layout(
        modifier = Modifier.padding(horizontal = 6.dp),
        content = {
            Text(spec.conditions.orEmpty(), style = text, textAlign = TextAlign.Center)
            Text(spec.below.orEmpty(), style = text, textAlign = TextAlign.Center)
            Spacer(Modifier.drawWithCache {
                val middle = size.height / 2f
                val head = size.height * .49f
                val thickness = size.height * .115f
                val equilibrium = spec.arrow == "equilibrium"
                val path = Path()
                fun tip(x: Float, y: Float, direction: Float) {
                    path.moveTo(x, y)
                    path.lineTo(x - direction * head, y - head * .45f)
                    path.lineTo(x - direction * head, y + head * .45f)
                    path.close()
                }
                val gap = size.height * .155f
                if (equilibrium) {
                    tip(size.width, middle - gap, 1f)
                    tip(0f, middle + gap, -1f)
                } else if (spec.arrow == "reverse") tip(0f, middle, -1f)
                else if (spec.arrow != "equals") tip(size.width, middle, 1f)
                onDrawBehind {
                    if (equilibrium || spec.arrow == "equals") {
                        val short = if (equilibrium) head * .8f else 0f
                        drawLine(color, Offset(0f, middle - gap), Offset(size.width - short, middle - gap), thickness)
                        drawLine(color, Offset(short, middle + gap), Offset(size.width, middle + gap), thickness)
                    } else {
                        val reverse = spec.arrow == "reverse"
                        drawLine(color, Offset(if (reverse) head * .8f else 0f, middle),
                            Offset(if (reverse) size.width else size.width - head * .8f, middle), thickness)
                    }
                    drawPath(path, color)
                }
            })
        },
    ) { children, constraints ->
        val maxLabel = (unit * 8f).dp.roundToPx()
        val above = children[0].measure(Constraints(maxWidth = maxLabel))
        val below = children[1].measure(Constraints(maxWidth = maxLabel))
        val length = maxOf((unit * 3.15f).dp.roundToPx(), above.width, below.width)
        val arrow = children[2].measure(Constraints.fixed(length, unit.dp.roundToPx()))
        val pad = maxOf(above.height, below.height)
        val height = min(constraints.maxHeight, pad * 2 + arrow.height)
        layout(length, height) {
            val top = (height - arrow.height) / 2
            above.placeRelative((length - above.width) / 2, top - above.height)
            arrow.placeRelative(0, top)
            below.placeRelative((length - below.width) / 2, top + arrow.height)
        }
    }
}

@Composable
private fun MoleculeDiagramCanvas(diagram: ChemicalMoleculeDiagram, repeatLabel: String?, modifier: Modifier) {
    val fallbackBounds = remember(diagram) {
        if (diagram.primitives.isNotEmpty() || diagram.atoms.isEmpty()) {
            null
        } else {
            val minX = diagram.atoms.minOf { it.x }
            val maxX = diagram.atoms.maxOf { it.x }
            val minY = diagram.atoms.minOf { it.y }
            val maxY = diagram.atoms.maxOf { it.y }
            DiagramBounds(minX, maxX, minY, maxY)
        }
    }
    val textMeasurer = rememberTextMeasurer(cacheSize = 32)
    val labelColor = MaterialTheme.colorScheme.onSurface
    val bondColor = MaterialTheme.colorScheme.onSurface
    val backgroundColor = MaterialTheme.colorScheme.surfaceContainerLow
    // 不继承 bodyMedium 自带的固定 lineHeight 与 letterSpacing，确保原子符号居中对齐且不被行高撑歪
    val atomBaseStyle = remember(labelColor) {
        TextStyle(
            color = labelColor,
            fontWeight = FontWeight.Normal,
            lineHeight = TextUnit.Unspecified,
            letterSpacing = 0.sp,
        )
    }

    Canvas(modifier = modifier) {
        if (diagram.primitives.isNotEmpty()) {
            val scale = min(size.width / diagram.width, size.height / diagram.height)
            if (!scale.isFinite() || scale <= 0f) return@Canvas
            val offsetX = (size.width - diagram.width * scale) / 2f
            val offsetY = (size.height - diagram.height * scale) / 2f
            fun point(x: Float, y: Float) = Offset(offsetX + x * scale, offsetY + y * scale)
            diagram.primitives.forEach { primitive ->
                when (primitive) {
                    is ChemicalDrawPrimitive.Line -> {
                        val color = resolveChemicalColor(primitive.color, labelColor)
                        drawLine(
                            color = color,
                            start = point(primitive.x1, primitive.y1),
                            end = point(primitive.x2, primitive.y2),
                            strokeWidth = (primitive.width * scale).coerceAtLeast(MIN_STROKE_PX),
                            cap = StrokeCap.Round,
                            pathEffect = if (primitive.dashed) {
                                PathEffect.dashPathEffect(
                                    floatArrayOf(maxOf(4f * scale, 3f), maxOf(3f * scale, 2.5f)),
                                )
                            } else {
                                null
                            },
                        )
                    }

                    is ChemicalDrawPrimitive.Polygon -> {
                        val path = Path().apply {
                            primitive.points.forEachIndexed { index, value ->
                                val mapped = point(value.x, value.y)
                                if (index == 0) moveTo(mapped.x, mapped.y) else lineTo(mapped.x, mapped.y)
                            }
                            close()
                        }
                        val color = resolveChemicalColor(primitive.color, labelColor)
                        drawPath(path, color)
                    }

                    is ChemicalDrawPrimitive.Circle -> {
                        val color = resolveChemicalColor(primitive.color, labelColor)
                        drawCircle(color, primitive.diameter * scale / 2f, point(primitive.x, primitive.y))
                    }

                    is ChemicalDrawPrimitive.Text -> {
                        val color = resolveChemicalColor(primitive.color, labelColor)
                        // primitive.size * scale 已是画布像素尺寸，必须经 toSp() 转换，避免 Compose 二次乘以 density * fontScale
                        val scaledFontSize = (primitive.size * scale).coerceAtLeast(6f).toSp()
                        val layout = textMeasurer.measure(
                            primitive.text,
                            style = atomBaseStyle.copy(color = color, fontSize = scaledFontSize),
                            maxLines = 1,
                        )
                        val textPoint = point(primitive.x, primitive.y)
                        drawText(
                            layout,
                            topLeft = Offset(
                                textPoint.x - layout.size.width / 2f,
                                textPoint.y - layout.size.height / 2f,
                            ),
                        )
                    }
                }
            }
            diagram.repeatBounds?.let { bounds ->
                val leftAtom = if (bounds.leftAtom.x <= bounds.rightAtom.x) bounds.leftAtom else bounds.rightAtom
                val rightAtom = if (bounds.leftAtom.x <= bounds.rightAtom.x) bounds.rightAtom else bounds.leftAtom
                val left = leftAtom.x - 22f
                val right = rightAtom.x + 22f
                val top = bounds.top - 4f
                val bottom = bounds.bottom + 4f
                val leftBracket = Path().apply {
                    val start = point(left + 7f, top)
                    val topLeft = point(left, top)
                    val bottomLeft = point(left, bottom)
                    val bottomEnd = point(left + 7f, bottom)
                    moveTo(start.x, start.y)
                    lineTo(topLeft.x, topLeft.y)
                    lineTo(bottomLeft.x, bottomLeft.y)
                    lineTo(bottomEnd.x, bottomEnd.y)
                }
                val rightBracket = Path().apply {
                    val start = point(right - 7f, top)
                    val topRight = point(right, top)
                    val bottomRight = point(right, bottom)
                    val bottomEnd = point(right - 7f, bottom)
                    moveTo(start.x, start.y)
                    lineTo(topRight.x, topRight.y)
                    lineTo(bottomRight.x, bottomRight.y)
                    lineTo(bottomEnd.x, bottomEnd.y)
                }
                val bracketStroke = Stroke(
                    width = (1.8f * scale).coerceAtLeast(MIN_STROKE_PX),
                    cap = StrokeCap.Round,
                )
                val continuationWidth = (1.6f * scale).coerceAtLeast(MIN_STROKE_PX)
                drawLine(labelColor, point(leftAtom.x, leftAtom.y), point(left, leftAtom.y), continuationWidth)
                drawLine(labelColor, point(rightAtom.x, rightAtom.y), point(right, rightAtom.y), continuationWidth)
                drawPath(leftBracket, labelColor, style = bracketStroke)
                drawPath(rightBracket, labelColor, style = bracketStroke)
                val label = repeatLabel ?: "n"
                val labelFontSize = (13f * scale).coerceAtLeast(8f).toSp()
                val layout = textMeasurer.measure(
                    label,
                    style = atomBaseStyle.copy(fontSize = labelFontSize),
                    maxLines = 1,
                )
                val labelPoint = point(right + 4f, bottom - 2f)
                drawText(layout, topLeft = Offset(labelPoint.x, labelPoint.y - layout.size.height))
            }
            return@Canvas
        }
        val bounds = fallbackBounds ?: return@Canvas
        val margin = 18.dp.toPx()
        val rangeX = bounds.width.coerceAtLeast(0.15f)
        val rangeY = bounds.height.coerceAtLeast(0.15f)
        val scale = min(
            (size.width - margin * 2f) / rangeX,
            (size.height - margin * 2f) / rangeY,
        ).coerceAtLeast(0.1f)
        val drawingWidth = rangeX * scale
        val drawingHeight = rangeY * scale
        val left = (size.width - drawingWidth) / 2f
        val top = (size.height - drawingHeight) / 2f
        val points = diagram.atoms.map { atom ->
            Offset(
                x = left + (atom.x - bounds.minX) * scale,
                y = top + (bounds.maxY - atom.y) * scale,
            )
        }

        diagram.bonds.forEach { bond ->
            val start = points[bond.start]
            val end = points[bond.end]
            val dx = end.x - start.x
            val dy = end.y - start.y
            val length = hypot(dx.toDouble(), dy.toDouble()).toFloat().coerceAtLeast(1f)
            val normal = Offset(-dy / length, dx / length)
            if (bond.order == 1 && bond.stereo != ChemicalBondStereo.NONE) {
                val halfWidth = 5.dp.toPx()
                when (bond.stereo) {
                    ChemicalBondStereo.UP -> {
                        val wedge = Path().apply {
                            moveTo(start.x, start.y)
                            lineTo(end.x + normal.x * halfWidth, end.y + normal.y * halfWidth)
                            lineTo(end.x - normal.x * halfWidth, end.y - normal.y * halfWidth)
                            close()
                        }
                        drawPath(wedge, bondColor)
                    }

                    ChemicalBondStereo.DOWN, ChemicalBondStereo.UNKNOWN -> {
                        val tickCount = 5
                        for (tick in 1..tickCount) {
                            val fraction = tick / (tickCount + 1f)
                            val center = start + Offset(dx * fraction, dy * fraction)
                            val tickWidth = halfWidth * fraction
                            drawLine(
                                color = bondColor,
                                start = center - normal * tickWidth,
                                end = center + normal * tickWidth,
                                strokeWidth = 1.4.dp.toPx(),
                                cap = StrokeCap.Round,
                            )
                        }
                    }

                    ChemicalBondStereo.NONE -> Unit
                }
                return@forEach
            }
            val lineCount = bond.order.coerceIn(1, 3)
            val gap = if (lineCount == 1) 0f else 4.dp.toPx()
            repeat(lineCount) { lineIndex ->
                val offset = (lineIndex - (lineCount - 1) / 2f) * gap
                val shift = normal * offset
                drawLine(
                    color = bondColor,
                    start = start + shift,
                    end = end + shift,
                    strokeWidth = 1.7.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }
        }

        diagram.atoms.forEachIndexed { index, atom ->
            val label = atom.label ?: return@forEachIndexed
            val measured = textMeasurer.measure(
                label,
                style = atomBaseStyle.copy(fontSize = 14.sp),
                maxLines = 1,
            )
            val point = points[index]
            val padding = 2.dp.toPx()
            val labelSize = Size(measured.size.width + padding * 2f, measured.size.height + padding * 2f)
            val labelTopLeft = Offset(point.x - labelSize.width / 2f, point.y - labelSize.height / 2f)
            drawRoundRect(
                color = backgroundColor,
                topLeft = labelTopLeft,
                size = labelSize,
                cornerRadius = CornerRadius(3.dp.toPx()),
            )
            drawText(
                textLayoutResult = measured,
                topLeft = labelTopLeft + Offset(padding, padding),
            )
        }
    }
}

private fun resolveChemicalColor(primitiveColor: Int, fallbackColor: Color): Color =
    if ((primitiveColor and 0x00FFFFFF) == 0) fallbackColor else Color(primitiveColor)

private data class DiagramBounds(
    val minX: Float,
    val maxX: Float,
    val minY: Float,
    val maxY: Float,
) {
    val width: Float get() = maxX - minX
    val height: Float get() = maxY - minY
}
