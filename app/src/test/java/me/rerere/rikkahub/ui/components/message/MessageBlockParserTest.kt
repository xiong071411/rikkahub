package me.rerere.rikkahub.ui.components.message

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageBlockParserTest {

    @Test
    fun `explicit block markers parse blocks and strip duplicate leading heading only from render slices`() {
        val markdown = """
            先给出本次试卷整体复盘说明。

            <!-- block: 第 5 题（单选） -->
            ### 第 5 题（单选）
            知识点：正弦函数周期公式 ${'$'}${'$'}T = \frac{2\pi}{\omega}${'$'}${'$'}。

            <!-- block：第 6 题（单选） -->
            直接开始分析题意与步骤。
        """.trimIndent()

        val result = MessageBlockParser.parse(markdown, allowAutoFallback = false, streaming = false)
        assertTrue(result.usesExplicitMarkers)
        assertTrue(result.shouldFlatten)
        assertEquals(3, result.blocks.size)

        assertEquals("先给出本次试卷整体复盘说明。", result.blocks[0].title)
        assertEquals("第 5 题（单选）", result.blocks[1].title)
        assertEquals("第 6 题（单选）", result.blocks[2].title)

        // rawContent 保留完整原文（含标题）便于单块复制；renderSlices 去掉与块标题头重复的首标题行
        assertTrue(result.blocks[1].rawContent.startsWith("### 第 5 题（单选）"))
        assertFalse(result.blocks[1].renderSlices.first().startsWith("### 第 5 题（单选）"))
        assertTrue(result.blocks[1].renderSlices.first().contains("正弦函数周期公式"))
    }

    @Test
    fun `markers and headings inside fenced code or display math are never split`() {
        val markdown = """
            <!-- block: 第一块 -->
            ```markdown
            <!-- block: 代码块里的假标记 -->
            ### 代码块里的假标题
            ```

            $$
            <!-- block: 公式里的假标记 -->
            a + b = c
            $$

            <!-- block: 第二块 -->
            正文内容。
        """.trimIndent()

        val result = MessageBlockParser.parse(markdown, allowAutoFallback = true, streaming = false)
        assertEquals(2, result.blocks.size)
        assertEquals("第一块", result.blocks[0].title)
        assertEquals("第二块", result.blocks[1].title)
        assertTrue(result.blocks[0].rawContent.contains("代码块里的假标记"))
        assertTrue(result.blocks[0].rawContent.contains("公式里的假标记"))
    }

    @Test
    fun `streaming hides incomplete trailing html comment and preserves trailing newly opened block`() {
        val halfMarker = """
            <!-- block: 第 1 题 -->
            这是第一题解析内容。
            <!-- block: 第 2
        """.trimIndent()
        val halfResult = MessageBlockParser.parse(halfMarker, allowAutoFallback = true, streaming = true)
        assertEquals(1, halfResult.blocks.size)
        assertEquals("第 1 题", halfResult.blocks[0].title)
        assertFalse(halfResult.blocks[0].rawContent.contains("<!-- block: 第 2"))

        val openedEmpty = """
            <!-- block: 第 1 题 -->
            第一题完毕。
            <!-- block: 第 2 题 -->
        """.trimIndent()
        val openedResult = MessageBlockParser.parse(openedEmpty, allowAutoFallback = true, streaming = true)
        assertEquals(2, openedResult.blocks.size)
        assertEquals("第 2 题", openedResult.blocks[1].title)
        assertTrue(openedResult.blocks[1].renderSlices.isEmpty())
    }

    @Test
    fun `auto heading fallback merges outline-only parent headings and slices oversized question safely`() {
        val longQuestionBody = buildString {
            appendLine("#### 题目信息")
            appendLine("已知函数定义域与导数条件，请完成下列各小问。")
            appendLine()
            appendLine("| 步序 | 关键结论 | 得分点 |")
            appendLine("| --- | --- | --- |")
            repeat(12) { row ->
                appendLine("| 步骤 ${row + 1} | 单调区间与极值判定推导说明内容填充_${row + 1} | ${row + 1} 分 |")
            }
            appendLine()
            repeat(6) { part ->
                appendLine("#### 第 (${part + 1}) 问推导")
                appendLine("这一小问需要详细展开每一步代数变形、边界检验以及分类讨论过程。".repeat(25))
                appendLine()
                appendLine("$$")
                appendLine("f_${part + 1}(x) = \\frac{x^2 + ${part + 1}}{e^x}")
                appendLine("$$")
                appendLine()
            }
        }

        val markdown = buildString {
            appendLine("## 得分统计与试卷分析")
            appendLine()
            appendLine("### 各题得分明细")
            appendLine("本次共考查 19 题，基础模块得分稳定，压轴题计算失分较多。".repeat(8))
            appendLine()
            appendLine("## 逐题解析与草稿纠错")
            appendLine()
            appendLine("---")
            appendLine()
            appendLine("### 第 5 题（单选，5 分）")
            appendLine("#### 题目信息")
            appendLine("三角函数平移与周期分析。".repeat(12))
            appendLine()
            appendLine("### 第 19 题（解答题，17 分）")
            append(longQuestionBody)
            appendLine("## 后续复习优先级建议")
            appendLine("建议先巩固三角函数与立体几何基础公式，再攻克导数压轴题分类讨论。".repeat(6))
        }

        val result = MessageBlockParser.parse(markdown, allowAutoFallback = true, streaming = false)
        assertFalse(result.usesExplicitMarkers)
        assertTrue(result.shouldFlatten)

        // 纯大纲父标题 `## 得分统计与试卷分析` 和 `## 逐题解析与草稿纠错` 应被并入下一个实际块，不产生空块
        assertEquals(
            listOf(
                "各题得分明细",
                "第 5 题（单选，5 分）",
                "第 19 题（解答题，17 分）",
                "后续复习优先级建议",
            ),
            result.blocks.map { it.title },
        )

        // 第 5 题内容中保留了合并进来的父级大纲 `## 逐题解析与草稿纠错`
        assertTrue(result.blocks[1].renderSlices.first().contains("## 逐题解析与草稿纠错"))

        // 超长第 19 题作为 1 个逻辑块，但内部被透明切分成多个安全懒加载切片
        val bigQuestion = result.blocks[2]
        assertTrue("Expected oversized block to be sliced, actual=${bigQuestion.renderSlices.size}", bigQuestion.renderSlices.size >= 2)
        // 表格和块级公式必须完整落在某个切片内，不能被劈成两半
        val tableSlice = bigQuestion.renderSlices.first { it.contains("| 步序 | 关键结论 | 得分点 |") }
        assertTrue(tableSlice.contains("| 步骤 12 |"))
        for (slice in bigQuestion.renderSlices) {
            val fenceDelimiters = Regex("(?m)^\\s*\\$\\$\\s*$").findAll(slice).count()
            assertEquals("Math block delimiter must stay balanced in every slice", 0, fenceDelimiters % 2)
        }
    }

    @Test
    fun `short message without explicit markers is not flattened`() {
        val shortReply = "### 提示\n这道题选 A，因为周期是 π。"
        val result = MessageBlockParser.parse(shortReply, allowAutoFallback = true, streaming = false)
        assertFalse(result.shouldFlatten)
    }

    @Test
    fun `stripExplicitMarkers removes block comments outside code blocks`() {
        val text = "<!-- block: 概览 -->\n正文\n```html\n<!-- block: 保留 -->\n```"
        val stripped = MessageBlockParser.stripExplicitMarkers(text)
        assertFalse(stripped.contains("<!-- block: 概览 -->"))
        assertTrue(stripped.contains("<!-- block: 保留 -->"))
    }

    @Test
    fun `physics sections retain the introduction and related cases without extra blocks`() {
        val text = buildString {
            appendLine("先比较两种力。")
            repeat(6) {
                appendLine("## 第 ${it + 1} 节")
                appendLine("电场力不变，洛伦兹力随速度变化。".repeat(10))
                if (it == 2) repeat(3) { step ->
                    appendLine("### 速度情况 $step")
                    appendLine("分析偏转情况。")
                }
            }
        }
        val blocks = MessageBlockParser.parse(text, true).blocks
        assertEquals(6, blocks.size)
        assertTrue(blocks.first().renderSlices.first().startsWith("先比较"))
        assertTrue(blocks[2].rawContent.contains("速度情况 2"))
    }

    @Test
    fun `numbered bold steps survive a diagram and fake headings in the fence are ignored`() {
        val diagram = "```visual-diagram\n**① 伪标题**\n" + "x".repeat(4200) + "\n```"
        assertFalse(MessageBlockParser.parse("简答\n$diagram\n\n说明", true).shouldFlatten)
        val text = listOf("① 慢 \\(v<v_0\\)", "② 平衡", "③ 快").joinToString("\n") {
            "**$it**\n" + "比较两种力的大小。".repeat(10)
        }
        val blocks = MessageBlockParser.parse("说明\n$diagram\n$text", true).blocks
        assertEquals(3, blocks.size)
        assertEquals("① 慢 \\(v<v_0\\)", blocks.first().title)
        assertTrue(blocks.first().rawContent.contains(diagram))
    }
}
