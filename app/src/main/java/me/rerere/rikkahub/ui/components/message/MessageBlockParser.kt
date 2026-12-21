package me.rerere.rikkahub.ui.components.message

import kotlin.math.min

/**
 * 长消息解析出的单个逻辑消息块。
 *
 * - 对外（标题头、消息地图、侧边跳转按钮、断点续读）始终以逻辑块为单位；
 * - 对内（Compose LazyColumn 渲染）当单个逻辑块过长（例如 8000+ 字压轴大题）时，
 *   会通过 [renderSlices] 进一步透明拆分为多个懒加载切片，保证小屏/手表首屏流畅度。
 */
data class ParsedMessageBlock(
    val index: Int,
    val title: String,
    /** 本块完整 Markdown 原文（不含显式注释标记行），用于单块复制与全文检索 */
    val rawContent: String,
    /** 用于 LazyColumn 分片懒加载渲染的 Markdown 切片；流式刚产出标题行时可能为空列表 */
    val renderSlices: List<String>,
    /** 用于消息地图展示的紧凑单行摘要 */
    val previewText: String,
    /** 是否由显式 `<!-- block: ... -->` 标记产生 */
    val explicit: Boolean,
)

data class MessageBlockParseResult(
    val blocks: List<ParsedMessageBlock>,
    val usesExplicitMarkers: Boolean,
) {
    /** 是否应走拍平分块渲染路径 */
    val shouldFlatten: Boolean
        get() = when {
            blocks.isEmpty() -> false
            usesExplicitMarkers -> true
            blocks.size >= 2 -> true
            blocks.size == 1 && blocks[0].renderSlices.size >= 2 -> true
            else -> false
        }
}

object MessageBlockParser {
    private const val AUTO_HEADING_MIN_CHARS = 600
    private const val AUTO_L4_HEADING_MIN_CHARS = 1800
    private const val FALLBACK_PLAIN_MIN_CHARS = 3600
    private const val FALLBACK_PLAIN_TARGET_CHARS = 2000
    private const val MAX_RENDER_SLICE_CHARS = 2800
    private const val PREFERRED_SUBHEADING_SLICE_CHARS = 900
    private const val MAX_TITLE_LENGTH = 80
    private const val MAX_PREVIEW_LENGTH = 160
    private const val MAX_CACHE_ENTRIES = 64

    private val ExplicitBlockRegex = Regex(
        pattern = "^ {0,3}<!--\\s*block\\s*[:：]\\s*(.*?)\\s*-->\\s*$",
        option = RegexOption.IGNORE_CASE,
    )
    private val AtxHeadingRegex = Regex("^ {0,3}(#{1,6})\\s+(.+?)\\s*#*\\s*$")
    private val BoldStepRegex = Regex(
        """^ {0,3}\*\*((?:[①-⑳]|[一二三四五六七八九十]+[、.．]|\d{1,2}[、.．)]|[（(]\d{1,2}[）)]).{1,78})\*\*\s*$"""
    )
    private val HorizontalRuleRegex = Regex("^ {0,3}([-*_])(?:\\s*\\1){2,}\\s*$")
    private val FenceOpenRegex = Regex("^ {0,3}(`{3,}|~{3,})(.*)$")
    private val FenceCloseRegex = Regex("^ {0,3}(`{3,}|~{3,})\\s*$")
    private val ListIndentRegex = Regex("^(\\s+)")
    private val ListMarkerRegex = Regex("^ {0,3}([-*+]|\\d{1,9}[.)])\\s")
    private val MarkdownLinkRegex = Regex("\\[([^\\]]+)]\\([^)]*\\)")
    private val MarkdownDecorationRegex = Regex("(\\*\\*|__|~~|`+)")
    private val InlineCodeFenceRegex = Regex("```[\\w-]*")
    private val QuotePrefixRegex = Regex("(?m)^\\s{0,3}>\\s?")
    private val HeadingPrefixRegex = Regex("(?m)^\\s{0,3}#{1,6}\\s+")
    private val WhitespaceRegex = Regex("\\s+")

    private data class CacheKey(
        val text: String,
        val allowAutoFallback: Boolean,
        val streaming: Boolean,
    )

    // Compose 滚动与重组时会反复访问同一条消息的解析结果，LRU 缓存避免主线程重复扫描万字正文
    private val cacheLock = Any()
    private val cache = object : LinkedHashMap<CacheKey, MessageBlockParseResult>(MAX_CACHE_ENTRIES + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CacheKey, MessageBlockParseResult>?): Boolean {
            return size > MAX_CACHE_ENTRIES
        }
    }

    /**
     * 解析一条助手文本为逻辑消息块。
     *
     * @param text 原始或正则替换后的 Markdown 文本
     * @param allowAutoFallback 未包含显式 `<!-- block: ... -->` 标记时，是否自动按标题/超长段落分块
     * @param streaming 是否处于流式生成中；为 true 时自动隐藏末尾未闭合的 `<!-- ...` 注释行
     */
    fun parse(
        text: String,
        allowAutoFallback: Boolean,
        streaming: Boolean = false,
    ): MessageBlockParseResult {
        if (text.isBlank()) {
            return MessageBlockParseResult(emptyList(), usesExplicitMarkers = false)
        }
        val key = CacheKey(text, allowAutoFallback, streaming)
        if (!streaming) {
            synchronized(cacheLock) {
                cache[key]?.let { return it }
            }
        }
        val result = parseUncached(text, allowAutoFallback, streaming)
        if (!streaming) {
            synchronized(cacheLock) {
                cache[key] = result
            }
        }
        return result
    }

    /**
     * 快速清除文本中的显式 `<!-- block: ... -->` 标记行，用于纯文本摘要或非分块预览。
     */
    fun stripExplicitMarkers(text: String): String {
        if (!text.contains("<!--")) return text
        val lines = text.lines()
        val state = ScanState()
        val out = ArrayList<String>(lines.size)
        for (line in lines) {
            val isMarker = !state.inProtectedBlock && ExplicitBlockRegex.matches(line)
            if (!isMarker) {
                out.add(line)
            }
            state.consume(line)
        }
        return out.joinToString("\n")
    }

    private fun parseUncached(
        text: String,
        allowAutoFallback: Boolean,
        streaming: Boolean,
    ): MessageBlockParseResult {
        val rawLines = text.lines()
        val lines = if (streaming && rawLines.isNotEmpty()) {
            val lastTrimmed = rawLines.last().trim()
            if (lastTrimmed.startsWith("<!--") && !lastTrimmed.contains("-->")) {
                rawLines.dropLast(1)
            } else {
                rawLines
            }
        } else {
            rawLines
        }
        if (lines.isEmpty()) {
            return MessageBlockParseResult(emptyList(), usesExplicitMarkers = false)
        }

        // 1. 优先识别显式 <!-- block: 标题 --> 标记
        val explicitResult = parseExplicitBlocks(lines, streaming)
        if (explicitResult != null) {
            return explicitResult
        }

        if (!allowAutoFallback) {
            return MessageBlockParseResult(emptyList(), usesExplicitMarkers = false)
        }

        // 图示数据可能比正文长几千字。它仍参与懒加载切片，但不能决定章节粒度。
        val visibleLength = if (text.contains("visual-diagram")) {
            val state = ScanState()
            var length = 0
            for (line in lines) {
                if (!state.inDiagram) length += line.length + 1
                state.consume(line)
            }
            length
        } else {
            text.length
        }
        if (visibleLength >= AUTO_HEADING_MIN_CHARS || text.contains("**")) {
            parseByHeadings(lines, visibleLength)?.let { return it }
        }

        if (visibleLength >= FALLBACK_PLAIN_MIN_CHARS) {
            val plainResult = parsePlainLongText(lines)
            if (plainResult != null) {
                return plainResult
            }
        }

        return MessageBlockParseResult(emptyList(), usesExplicitMarkers = false)
    }

    private data class ExplicitMarker(
        val lineIndex: Int,
        val title: String,
    )

    private fun parseExplicitBlocks(
        lines: List<String>,
        streaming: Boolean,
    ): MessageBlockParseResult? {
        val state = ScanState()
        val markers = mutableListOf<ExplicitMarker>()
        for (i in lines.indices) {
            val line = lines[i]
            if (!state.inProtectedBlock) {
                ExplicitBlockRegex.matchEntire(line)?.let { match ->
                    markers.add(ExplicitMarker(i, match.groupValues[1].trim()))
                }
            }
            state.consume(line)
        }
        if (markers.isEmpty()) return null

        val blocks = mutableListOf<ParsedMessageBlock>()

        // 首个标记前的导语内容
        if (markers.first().lineIndex > 0) {
            val leadLines = trimEdgeBlankAndRuleLines(lines.subList(0, markers.first().lineIndex))
            if (leadLines.isNotEmpty()) {
                val leadRaw = leadLines.joinToString("\n").trim()
                val leadTitle = extractTitleFromLines(leadLines) ?: "开篇概览"
                blocks.add(
                    buildParsedBlock(
                        index = blocks.size,
                        title = leadTitle,
                        rawContent = leadRaw,
                        renderContent = stripDuplicateLeadingHeading(leadLines, leadTitle),
                        explicit = true,
                    )
                )
            }
        }

        for (mIdx in markers.indices) {
            val marker = markers[mIdx]
            val start = marker.lineIndex + 1
            val end = if (mIdx + 1 < markers.size) markers[mIdx + 1].lineIndex else lines.size
            val bodyLines = trimEdgeBlankAndRuleLines(lines.subList(start, end))
            val isTrailingStreamingBlock = streaming && mIdx == markers.lastIndex
            if (bodyLines.isEmpty() && !isTrailingStreamingBlock) {
                continue
            }
            val cleanedTitle = cleanTitle(marker.title)
                .ifBlank { extractTitleFromLines(bodyLines) ?: "区块 ${blocks.size + 1}" }
            val rawContent = bodyLines.joinToString("\n").trim()
            val renderContent = if (bodyLines.isEmpty()) {
                ""
            } else {
                stripDuplicateLeadingHeading(bodyLines, cleanedTitle)
            }
            blocks.add(
                buildParsedBlock(
                    index = blocks.size,
                    title = cleanedTitle,
                    rawContent = rawContent,
                    renderContent = renderContent,
                    explicit = true,
                )
            )
        }

        if (blocks.isEmpty()) return null
        return MessageBlockParseResult(blocks = blocks, usesExplicitMarkers = true)
    }

    private data class HeadingHit(
        val lineIndex: Int,
        val level: Int,
        val rawTitle: String,
    )

    private fun parseByHeadings(
        lines: List<String>,
        totalLength: Int,
    ): MessageBlockParseResult? {
        val state = ScanState()
        val headings = mutableListOf<HeadingHit>()
        val steps = mutableListOf<HeadingHit>()
        for (i in lines.indices) {
            val line = lines[i]
            if (!state.inProtectedBlock) {
                val heading = AtxHeadingRegex.matchEntire(line)
                if (heading != null) {
                    headings.add(HeadingHit(i, heading.groupValues[1].length, heading.groupValues[2].trim()))
                } else {
                    BoldStepRegex.matchEntire(line)?.let {
                        steps.add(HeadingHit(i, 2, it.groupValues[1].trim()))
                    }
                }
            }
            state.consume(line)
        }
        // 多个独立编号段可在短追问中构成完整的一组，仅有粗体强调时不拆。
        if (headings.isEmpty() && steps.size in 2..45 && totalLength >= 180) {
            headings.addAll(steps)
        } else if (totalLength < AUTO_HEADING_MIN_CHARS) {
            return null
        }
        if (headings.isEmpty()) return null

        val counts = IntArray(7)
        headings.forEach { counts[it.level]++ }

        // 优先选择有实际正文的父章节。纯大纲（如“逐题解析”）仍下钻到题目。
        var splitLevel = (1..3).firstOrNull { level ->
            counts[level] in 2..45 && headings.indices.count { idx ->
                val h = headings[idx]
                if (h.level != level) return@count false
                val next = headings.getOrNull(idx + 1)
                next == null || next.level <= level ||
                    meaningfulCharCount(lines.subList(h.lineIndex + 1, next.lineIndex)) >= 24
            } >= 2
        }
        if (splitLevel == null) splitLevel = (3 downTo 1).firstOrNull { counts[it] in 2..45 }
        if (splitLevel == null) {
            val topThreeCount = counts[1] + counts[2] + counts[3]
            if (topThreeCount >= 2) {
                splitLevel = (3 downTo 1).firstOrNull { counts[it] > 0 }
            }
        }
        if (splitLevel == null && totalLength >= AUTO_L4_HEADING_MIN_CHARS && counts[4] in 2..45) {
            splitLevel = 4
        }
        if (splitLevel == null) return null

        val boundaries = headings.filter { it.level <= splitLevel }
        if (boundaries.size < 2) return null

        val blocks = mutableListOf<ParsedMessageBlock>()

        // 首个标题之前的导语
        val leadLines = trimEdgeBlankAndRuleLines(lines.subList(0, boundaries.first().lineIndex))
        val mergeLead = if (leadLines.any { it.contains("visual-diagram") }) {
            val scan = ScanState()
            leadLines.sumOf { line ->
                val size = if (scan.inDiagram) 0 else line.length
                scan.consume(line)
                size
            } < 320
        } else {
            meaningfulCharCount(leadLines) < 320
        }
        if (leadLines.isNotEmpty() && !mergeLead) {
            val raw = leadLines.joinToString("\n").trim()
            val title = extractTitleFromLines(leadLines) ?: "开篇概览"
            blocks.add(
                buildParsedBlock(
                    index = blocks.size,
                    title = title,
                    rawContent = raw,
                    renderContent = raw,
                    explicit = false,
                )
            )
        }

        // 归并纯大纲父标题（例如 `## 逐题解析` 后紧跟 `### 第 5 题`，中间无正文）
        val pendingPrefixLines = mutableListOf<String>()
        if (mergeLead && leadLines.isNotEmpty()) {
            pendingPrefixLines.addAll(leadLines)
            pendingPrefixLines.add("")
        }

        for (i in boundaries.indices) {
            val current = boundaries[i]
            val endLine = if (i + 1 < boundaries.size) boundaries[i + 1].lineIndex else lines.size
            val sectionLines = trimEdgeBlankAndRuleLines(lines.subList(current.lineIndex, endLine))
            if (sectionLines.isEmpty()) continue

            val next = boundaries.getOrNull(i + 1)
            val bodyOnly = sectionLines.drop(1)
            val isOutlineOnlyParent = next != null &&
                current.level < next.level &&
                meaningfulCharCount(bodyOnly) < 24

            if (isOutlineOnlyParent) {
                pendingPrefixLines.addAll(sectionLines)
                pendingPrefixLines.add("")
                continue
            }

            val title = cleanTitle(current.rawTitle).ifBlank { "第 ${blocks.size + 1} 节" }
            val fullLines = buildList {
                if (pendingPrefixLines.isNotEmpty()) {
                    addAll(pendingPrefixLines)
                }
                addAll(sectionLines)
            }
            // 渲染时省略与块标题头完全重复的那一行主标题，但保留合并进来的父大纲标题与全部正文
            val renderLines = buildList {
                if (pendingPrefixLines.isNotEmpty()) {
                    addAll(pendingPrefixLines)
                }
                addAll(bodyOnly)
            }
            pendingPrefixLines.clear()

            val rawContent = trimEdgeBlankAndRuleLines(fullLines).joinToString("\n").trim()
            val renderContent = trimEdgeBlankAndRuleLines(renderLines).joinToString("\n").trim()
                .ifBlank { rawContent }

            blocks.add(
                buildParsedBlock(
                    index = blocks.size,
                    title = title,
                    rawContent = rawContent,
                    renderContent = renderContent,
                    explicit = false,
                )
            )
        }

        // 若末尾有残余的纯大纲行（极少见），回收到最后一块
        if (pendingPrefixLines.isNotEmpty() && blocks.isNotEmpty()) {
            val last = blocks.removeAt(blocks.lastIndex)
            val suffix = trimEdgeBlankAndRuleLines(pendingPrefixLines).joinToString("\n").trim()
            if (suffix.isNotEmpty()) {
                val mergedRaw = "${last.rawContent}\n\n$suffix"
                val mergedRender = (last.renderSlices.joinToString("\n\n") + "\n\n" + suffix).trim()
                blocks.add(
                    buildParsedBlock(
                        index = last.index,
                        title = last.title,
                        rawContent = mergedRaw,
                        renderContent = mergedRender,
                        explicit = false,
                    )
                )
            } else {
                blocks.add(last)
            }
        }

        if (blocks.size < 2) return null
        return MessageBlockParseResult(blocks = blocks, usesExplicitMarkers = false)
    }

    private fun parsePlainLongText(lines: List<String>): MessageBlockParseResult? {
        val units = splitIntoAtomicUnits(lines)
        if (units.size < 2) return null

        val grouped = mutableListOf<String>()
        val current = StringBuilder()
        for (unit in units) {
            if (current.isNotEmpty() && current.length + unit.length + 2 > FALLBACK_PLAIN_TARGET_CHARS) {
                grouped.add(current.toString().trim())
                current.clear()
            }
            if (current.isNotEmpty()) current.append("\n\n")
            current.append(unit)
        }
        if (current.isNotBlank()) {
            grouped.add(current.toString().trim())
        }
        if (grouped.size < 2) return null

        val blocks = grouped.mapIndexed { idx, chunk ->
            val chunkLines = chunk.lines()
            val title = extractTitleFromLines(chunkLines) ?: "第 ${idx + 1} 段"
            buildParsedBlock(
                index = idx,
                title = title,
                rawContent = chunk,
                renderContent = chunk,
                explicit = false,
            )
        }
        return MessageBlockParseResult(blocks = blocks, usesExplicitMarkers = false)
    }

    private fun buildParsedBlock(
        index: Int,
        title: String,
        rawContent: String,
        renderContent: String,
        explicit: Boolean,
    ): ParsedMessageBlock {
        val slices = if (renderContent.isBlank()) {
            emptyList()
        } else {
            sliceForLazyRendering(renderContent)
        }
        val previewSource = renderContent.ifBlank { rawContent }
        return ParsedMessageBlock(
            index = index,
            title = title,
            rawContent = rawContent,
            renderSlices = slices,
            previewText = buildPreviewText(previewSource),
            explicit = explicit,
        )
    }

    /**
     * 把超长逻辑块透明拆分为若干安全 Markdown 切片，防止单题 8000+ 字卡住手表主线程。
     * 严格保持代码块、公式块、表格和缩进子列表的完整性。
     */
    internal fun sliceForLazyRendering(
        markdown: String,
        maxSliceChars: Int = MAX_RENDER_SLICE_CHARS,
    ): List<String> {
        val trimmed = markdown.trim()
        if (trimmed.isEmpty()) return emptyList()
        if (trimmed.length <= maxSliceChars) return listOf(trimmed)

        val units = splitIntoAtomicUnits(trimmed.lines())
        if (units.size <= 1) return listOf(trimmed)

        val slices = mutableListOf<String>()
        val current = StringBuilder()

        for (unit in units) {
            val isSubHeadingStart = AtxHeadingRegex.matches(unit.lineSequence().firstOrNull().orEmpty())
            val shouldBreakAtHeading = isSubHeadingStart && current.length >= PREFERRED_SUBHEADING_SLICE_CHARS
            val wouldOverflow = current.isNotEmpty() && current.length + unit.length + 2 > maxSliceChars
            if (current.isNotEmpty() && (shouldBreakAtHeading || wouldOverflow)) {
                slices.add(current.toString().trim())
                current.clear()
            }
            if (current.isNotEmpty()) current.append("\n\n")
            current.append(unit)
        }
        if (current.isNotBlank()) {
            slices.add(current.toString().trim())
        }
        return slices.ifEmpty { listOf(trimmed) }
    }

    /**
     * 将 Markdown 行列切分为不可拆分的原子段（代码块/块级公式/连续表格/独立段落）。
     */
    private fun splitIntoAtomicUnits(lines: List<String>): List<String> {
        val units = mutableListOf<MutableList<String>>()
        var current: MutableList<String>? = null
        val state = ScanState()
        var inTable = false

        for (line in lines) {
            val trimmed = line.trim()
            val wasProtected = state.inProtectedBlock

            if (wasProtected) {
                val target = current ?: mutableListOf<String>().also { units.add(it); current = it }
                target.add(line)
                state.consume(line)
                continue
            }

            if (trimmed.isEmpty()) {
                inTable = false
                current = null
                continue
            }

            val isTableLine = trimmed.startsWith("|") && trimmed.endsWith("|") && trimmed.length >= 2
            val isHeadingLine = AtxHeadingRegex.matches(line)

            // 子标题前主动起新原子段，方便切片优先在子标题处落刀
            if (isHeadingLine && current != null) {
                inTable = false
                current = null
            } else if (inTable && !isTableLine) {
                inTable = false
                current = null
            }

            val target = current ?: run {
                val previous = units.lastOrNull()
                val continuesList = previous != null &&
                    !isHeadingLine &&
                    !isTableLine &&
                    ListIndentRegex.containsMatchIn(line) &&
                    previous.any { ListMarkerRegex.containsMatchIn(it) }
                if (continuesList) {
                    previous.add("")
                    previous
                } else {
                    mutableListOf<String>().also { units.add(it) }
                }
            }

            target.add(line)
            current = target
            if (isTableLine) inTable = true
            state.consume(line)
        }

        return units
            .map { it.joinToString("\n").trim() }
            .filter { it.isNotEmpty() }
    }

    private fun trimEdgeBlankAndRuleLines(lines: List<String>): List<String> {
        var start = 0
        var end = lines.size
        while (start < end && isBlankOrRule(lines[start])) start++
        while (end > start && isBlankOrRule(lines[end - 1])) end--
        return if (start >= end) emptyList() else lines.subList(start, end)
    }

    private fun isBlankOrRule(line: String): Boolean {
        val trimmed = line.trim()
        return trimmed.isEmpty() || HorizontalRuleRegex.matches(trimmed)
    }

    private fun meaningfulCharCount(lines: List<String>): Int {
        var count = 0
        for (line in lines) {
            if (!isBlankOrRule(line)) {
                count += line.trim().length
            }
        }
        return count
    }

    private fun stripDuplicateLeadingHeading(lines: List<String>, blockTitle: String): String {
        val firstNonBlankIdx = lines.indexOfFirst { it.isNotBlank() }
        if (firstNonBlankIdx < 0) return ""
        val match = AtxHeadingRegex.matchEntire(lines[firstNonBlankIdx])
        if (match != null) {
            val headingTitle = cleanTitle(match.groupValues[2])
            if (normalizeTitleForCompare(headingTitle) == normalizeTitleForCompare(blockTitle)) {
                val remaining = trimEdgeBlankAndRuleLines(lines.subList(firstNonBlankIdx + 1, lines.size))
                if (remaining.isNotEmpty()) {
                    return remaining.joinToString("\n").trim()
                }
            }
        }
        return lines.joinToString("\n").trim()
    }

    private fun normalizeTitleForCompare(title: String): String =
        title.lowercase().replace(WhitespaceRegex, "")

    private fun extractTitleFromLines(lines: List<String>): String? {
        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || HorizontalRuleRegex.matches(trimmed)) continue
            AtxHeadingRegex.matchEntire(line)?.let { match ->
                val cleaned = cleanTitle(match.groupValues[2])
                if (cleaned.isNotEmpty()) return cleaned
            }
            if (trimmed.startsWith("|") || trimmed.startsWith("```") || trimmed.startsWith("$$")) continue
            val plain = cleanTitle(trimmed)
            if (plain.isNotEmpty()) {
                return if (plain.length > 22) plain.take(22) + "…" else plain
            }
        }
        return null
    }

    internal fun cleanTitle(raw: String): String {
        val cleaned = raw
            .replace(MarkdownLinkRegex, "$1")
            .replace(MarkdownDecorationRegex, "")
            .replace(WhitespaceRegex, " ")
            .trim()
        if (cleaned.length <= MAX_TITLE_LENGTH) return cleaned
        return cleaned.take(min(MAX_TITLE_LENGTH, cleaned.length)).trimEnd() + "…"
    }

    private fun buildPreviewText(markdown: String): String {
        val stripped = markdown
            .replace(InlineCodeFenceRegex, " ")
            .replace(HeadingPrefixRegex, "")
            .replace(QuotePrefixRegex, "")
            .replace(MarkdownLinkRegex, "$1")
            .replace(MarkdownDecorationRegex, "")
            .replace(WhitespaceRegex, " ")
            .trim()
        return if (stripped.length <= MAX_PREVIEW_LENGTH) stripped else stripped.take(MAX_PREVIEW_LENGTH) + "…"
    }

    /**
     * CommonMark 围栏代码块 + LaTeX 块级公式扫描状态机。
     */
    private class ScanState {
        private var fenceChar: Char? = null
        private var fenceLen: Int = 0
        var inDiagram = false
            private set
        private var mathEnd: String? = null

        val inProtectedBlock: Boolean
            get() = fenceChar != null || mathEnd != null

        fun consume(line: String) {
            val trimmed = line.trim()
            if (fenceChar != null) {
                FenceCloseRegex.matchEntire(line)?.let { match ->
                    val run = match.groupValues[1]
                    if (run[0] == fenceChar && run.length >= fenceLen) {
                        fenceChar = null
                        fenceLen = 0
                        inDiagram = false
                    }
                }
                return
            }

            if (mathEnd != null) {
                when (mathEnd) {
                    "$$" -> if (trimmed == "$$" || (trimmed.endsWith("$$") && trimmed != "$$")) {
                        mathEnd = null
                    }
                    "\\]" -> if (trimmed == "\\]" || trimmed.endsWith("\\]")) {
                        mathEnd = null
                    }
                }
                return
            }

            FenceOpenRegex.matchEntire(line)?.let { match ->
                val fence = match.groupValues[1]
                val info = match.groupValues[2]
                // CommonMark: 反引号围栏的 info string 不能包含反引号，防止把行内代码误判为围栏块
                if (fence[0] == '~' || !info.contains('`')) {
                    inDiagram = info.trim() == "visual-diagram"
                    fenceChar = fence[0]
                    fenceLen = fence.length
                    return
                }
            }

            when {
                trimmed == "$$" -> mathEnd = "$$"
                trimmed == "\\[" -> mathEnd = "\\]"
                trimmed.startsWith("$$") && !trimmed.drop(2).contains("$$") -> mathEnd = "$$"
                trimmed.startsWith("\\[") && !trimmed.contains("\\]") -> mathEnd = "\\]"
            }
        }
    }
}
