package me.rerere.rikkahub.ui.components.message

import me.rerere.ai.ui.ReasoningType
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class ChatMessageCotTest {

    @Test
    fun `groupMessageParts merges consecutive reasoning parts and preserves total span`() {
        val t0 = Instant.parse("2026-12-16T09:20:00Z")
        val parts = listOf(
            UIMessagePart.Reasoning(
                reasoning = "**Checking ellipse solutions**",
                createdAt = t0,
                finishedAt = t0 + 2.seconds,
                reasoningType = ReasoningType.SUMMARY_TEXT,
            ),
            UIMessagePart.Reasoning(
                reasoning = "**Checking ellipse calculations**",
                createdAt = t0 + 2.seconds,
                finishedAt = t0 + 2_008.milliseconds,
                reasoningType = ReasoningType.SUMMARY_TEXT,
            ),
            UIMessagePart.Reasoning(
                reasoning = "",
                createdAt = t0 + 8.seconds,
                finishedAt = t0 + 8_002.milliseconds,
                reasoningType = ReasoningType.REASONING_TEXT,
            ),
            UIMessagePart.Reasoning(
                reasoning = "**Verifying answers**",
                createdAt = t0 + 12.seconds,
                finishedAt = t0 + 15.seconds,
                reasoningType = ReasoningType.SUMMARY_TEXT,
            ),
            UIMessagePart.Text("Final answer"),
        )

        val blocks = parts.groupMessageParts()
        assertEquals(2, blocks.size)

        val thinking = blocks[0] as MessagePartBlock.ThinkingBlock
        assertEquals(1, thinking.steps.size)
        val merged = (thinking.steps.single() as ThinkingStep.ReasoningStep).reasoning
        assertEquals(
            "**Checking ellipse solutions**\n\n**Checking ellipse calculations**\n\n**Verifying answers**",
            merged.reasoning,
        )
        assertEquals(t0, merged.createdAt)
        assertEquals(t0 + 15.seconds, merged.finishedAt)
    }

    @Test
    fun `groupMessageParts drops finished blank metadata-only reasoning shorter than threshold`() {
        val t0 = Instant.parse("2026-12-16T09:20:00Z")
        val parts = listOf(
            UIMessagePart.Reasoning(
                reasoning = "",
                createdAt = t0,
                finishedAt = t0 + 1.milliseconds,
            ),
            UIMessagePart.Text("Answer only"),
        )

        val blocks = parts.groupMessageParts()
        assertEquals(1, blocks.size)
        assertTrue(blocks.single() is MessagePartBlock.ContentBlock)
    }

    @Test
    fun `groupMessageParts keeps streaming blank reasoning and long encrypted-only reasoning`() {
        val t0 = Instant.parse("2026-12-16T09:20:00Z")
        val streamingBlocks = listOf(
            UIMessagePart.Reasoning(
                reasoning = "",
                createdAt = t0,
                finishedAt = null,
            ),
        ).groupMessageParts()
        assertEquals(1, streamingBlocks.size)
        val streamingStep = (streamingBlocks.single() as MessagePartBlock.ThinkingBlock).steps.single() as ThinkingStep.ReasoningStep
        assertNull(streamingStep.reasoning.finishedAt)

        val encryptedBlocks = listOf(
            UIMessagePart.Reasoning(
                reasoning = "",
                createdAt = t0,
                finishedAt = t0 + 8.seconds,
            ),
            UIMessagePart.Text("Answer"),
        ).groupMessageParts()
        assertEquals(2, encryptedBlocks.size)
        val encryptedStep = (encryptedBlocks[0] as MessagePartBlock.ThinkingBlock).steps.single() as ThinkingStep.ReasoningStep
        assertEquals(8.seconds, encryptedStep.reasoning.finishedAt!! - encryptedStep.reasoning.createdAt)
    }

    @Test
    fun `groupMessageParts does not merge reasoning across tool boundaries`() {
        val t0 = Instant.parse("2026-12-16T09:20:00Z")
        val parts = listOf(
            UIMessagePart.Reasoning(
                reasoning = "**Before tool**",
                createdAt = t0,
                finishedAt = t0 + 3.seconds,
            ),
            UIMessagePart.Tool(
                toolCallId = "call_1",
                toolName = "memory_read",
                input = "{}",
                output = listOf(UIMessagePart.Text("ok")),
            ),
            UIMessagePart.Reasoning(
                reasoning = "**After tool**",
                createdAt = t0 + 4.seconds,
                finishedAt = t0 + 9.seconds,
            ),
        )

        val blocks = parts.groupMessageParts()
        val thinking = blocks.single() as MessagePartBlock.ThinkingBlock
        assertEquals(3, thinking.steps.size)
        assertEquals("**Before tool**", (thinking.steps[0] as ThinkingStep.ReasoningStep).reasoning.reasoning)
        assertTrue(thinking.steps[1] is ThinkingStep.ToolStep)
        assertEquals("**After tool**", (thinking.steps[2] as ThinkingStep.ReasoningStep).reasoning.reasoning)
    }

    @Test
    fun `groupMessageParts keeps merging reasoning across empty signature text part`() {
        val t0 = Instant.parse("2026-12-16T09:20:00Z")
        val parts = listOf(
            UIMessagePart.Reasoning(
                reasoning = "**Part 1**",
                createdAt = t0,
                finishedAt = t0 + 2.seconds,
            ),
            UIMessagePart.Text(""),
            UIMessagePart.Reasoning(
                reasoning = "**Part 2**",
                createdAt = t0 + 3.seconds,
                finishedAt = t0 + 6.seconds,
            ),
        )

        val blocks = parts.groupMessageParts()
        val thinking = blocks.single() as MessagePartBlock.ThinkingBlock
        assertEquals(1, thinking.steps.size)
        val merged = (thinking.steps.single() as ThinkingStep.ReasoningStep).reasoning
        assertEquals("**Part 1**\n\n**Part 2**", merged.reasoning)
        assertEquals(6.seconds, merged.finishedAt!! - merged.createdAt)
    }
}
