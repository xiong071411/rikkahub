package me.rerere.rikkahub.ui.pages.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatListPreviewNavigationTest {

    // 模拟 3 轮对话的地图行号：第 1 轮在 0（下挂 1..15 共 15 个消息块），第 2 轮在 16（下挂 17..19），第 3 轮在 20
    private val roundRows = listOf(0, 16, 20)

    @Test
    fun `prev target returns null at very top of first round`() {
        assertNull(
            findPrevPreviewRoundTarget(
                firstVisibleIndex = 0,
                firstVisibleOffset = 10,
                roundRowIndices = roundRows,
                backToTopThresholdPx = 50,
            )
        )
    }

    @Test
    fun `prev target first jumps back to current round top when inside its message blocks or scrolled past threshold`() {
        // 停在第 1 轮的第 8 个消息块（行号 8）时，先回到第 1 轮顶部（行号 0）
        val fromBlock = findPrevPreviewRoundTarget(
            firstVisibleIndex = 8,
            firstVisibleOffset = 0,
            roundRowIndices = roundRows,
            backToTopThresholdPx = 50,
        )
        assertEquals(
            PreviewRoundJumpTarget(rowIndex = 0, roundOrdinal = 0, totalRounds = 3, isBackToCurrentRoundTop = true),
            fromBlock,
        )

        // 停在第 2 轮卡片但已向下滑出超过阈值时，先回到第 2 轮顶部（行号 16）
        val fromOffset = findPrevPreviewRoundTarget(
            firstVisibleIndex = 16,
            firstVisibleOffset = 120,
            roundRowIndices = roundRows,
            backToTopThresholdPx = 50,
        )
        assertEquals(
            PreviewRoundJumpTarget(rowIndex = 16, roundOrdinal = 1, totalRounds = 3, isBackToCurrentRoundTop = true),
            fromOffset,
        )
    }

    @Test
    fun `prev target skips all blocks of previous round when already at round top`() {
        // 停在第 2 轮顶部（行号 16），直接跳过第 1 轮的 15 个消息块回到第 1 轮（行号 0）
        val prev = findPrevPreviewRoundTarget(
            firstVisibleIndex = 16,
            firstVisibleOffset = 0,
            roundRowIndices = roundRows,
            backToTopThresholdPx = 50,
        )
        assertEquals(
            PreviewRoundJumpTarget(rowIndex = 0, roundOrdinal = 0, totalRounds = 3, isBackToCurrentRoundTop = false),
            prev,
        )
        assertFalse(prev!!.isBackToCurrentRoundTop)

        // 停在第 3 轮顶部（行号 20），直接跳过第 2 轮子块回到第 2 轮（行号 16）
        val prevFromThird = findPrevPreviewRoundTarget(
            firstVisibleIndex = 20,
            firstVisibleOffset = 0,
            roundRowIndices = roundRows,
            backToTopThresholdPx = 50,
        )
        assertEquals(16, prevFromThird?.rowIndex)
        assertEquals(1, prevFromThird?.roundOrdinal)
    }

    @Test
    fun `next target skips all remaining blocks of current round and stops at last round`() {
        // 在第 1 轮顶部或任意子块（如行号 0、行号 9），点下一轮都直接跳过子块落到第 2 轮（行号 16）
        val nextFromTop = findNextPreviewRoundTarget(firstVisibleIndex = 0, roundRowIndices = roundRows)
        assertEquals(
            PreviewRoundJumpTarget(rowIndex = 16, roundOrdinal = 1, totalRounds = 3, isBackToCurrentRoundTop = false),
            nextFromTop,
        )

        val nextFromBlock = findNextPreviewRoundTarget(firstVisibleIndex = 9, roundRowIndices = roundRows)
        assertEquals(16, nextFromBlock?.rowIndex)
        assertEquals(1, nextFromBlock?.roundOrdinal)

        // 第 2 轮内跳到第 3 轮（行号 20）
        val nextFromSecond = findNextPreviewRoundTarget(firstVisibleIndex = 18, roundRowIndices = roundRows)
        assertEquals(20, nextFromSecond?.rowIndex)
        assertEquals(2, nextFromSecond?.roundOrdinal)

        // 已在最后一轮时返回 null
        assertNull(findNextPreviewRoundTarget(firstVisibleIndex = 20, roundRowIndices = roundRows))
        assertNull(findNextPreviewRoundTarget(firstVisibleIndex = 25, roundRowIndices = roundRows))

        // 空列表安全返回 null
        assertNull(findNextPreviewRoundTarget(firstVisibleIndex = 0, roundRowIndices = emptyList()))
        assertTrue(findPrevPreviewRoundTarget(0, 0, emptyList(), 50) == null)
    }
}
