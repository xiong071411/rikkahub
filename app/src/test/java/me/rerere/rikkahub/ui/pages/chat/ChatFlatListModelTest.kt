package me.rerere.rikkahub.ui.pages.chat

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.sync.engine.CloudTurn
import me.rerere.rikkahub.data.model.MessageNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class ChatFlatListModelTest {

    @Test
    fun cloudPreviewLeavesHistoryIntactAndReplacesOnlyItsOwnPlaceholder() {
        val nodes = buildChunkedConversationNodes()
        val saved = Conversation(assistantId = Uuid.random(), messageNodes = nodes)
        val job = CloudTurn(
            status = "waiting",
            nodeId = nodes.last().id,
            messageId = Uuid.random(),
            parts = listOf(UIMessagePart.Text("云端进度")),
        )
        val first = saved.withCloudPreview(job)
        val next = first.withCloudPreview(job.copy(status = "running"))
        assertEquals(1, saved.messageNodes.last().messages.size)
        assertEquals(2, next.messageNodes.last().messages.size)
        assertEquals(job.messageId, next.currentMessages.last().id)
        assertEquals(job.parts, next.currentMessages.last().parts)
        assertSame(saved, saved.withCloudPreview(job.copy(status = "done")))
        val newQuestion = saved.copy(messageNodes = nodes.take(1))
        assertEquals(2, newQuestion.withCloudPreview(job).messageNodes.size)
    }

    @Test
    fun cloudCompletionKeepsChunkKeysUntilMatchingSavedReplyIsReady() {
        val nodes = buildChunkedConversationNodes()
        val message = nodes.last().currentMessage
        val saved = Conversation(assistantId = Uuid.random(), messageNodes = nodes)
        val placeholder = saved.copy(messageNodes = nodes.dropLast(1) +
            nodes.last().copy(messages = listOf(message.copy(parts = emptyList()))))
        val active = CloudTurn(
            jobId = "job-1",
            status = "running",
            nodeId = nodes.last().id,
            messageId = message.id,
            sourceId = nodes.first().currentMessage.id,
            parts = message.parts,
        )
        val finished = saved.copy(messageNodes = nodes.dropLast(1) +
            nodes.last().copy(messages = listOf(message.copy(finishedAt = message.createdAt))))
        val assistant = Assistant(enableMessageBlocks = true)
        fun keys(turn: CloudTurn) = ChatFlatListModel.build(
            nodes = placeholder.withCloudPreview(turn).messageNodes,
            assistant = assistant,
            loading = turn.showingReply,
            compressing = false,
        ).items.map { it.key }
        val previewKeys = keys(active)
        assertTrue(previewKeys.size > 5)
        for (status in listOf("done", "stopped", "interrupted", "failed")) {
            val done = active.copy(status = status, parts = emptyList())
            val waiting = done.waitForSyncedReply(active)
            assertEquals(previewKeys, keys(waiting))
            assertEquals(previewKeys, keys(waiting.copy(syncError = "offline")))
            assertFalse(placeholder.hasCloudResult(waiting))
            assertTrue(finished.hasCloudResult(waiting))
            assertSame(finished, finished.withCloudPreview(waiting))
            assertSame(finished, finished.withCloudPreview(active))
            assertTrue(done.copy(jobId = "job-2").waitForSyncedReply(active).parts.isEmpty())
            assertTrue(done.copy(messageId = Uuid.random()).waitForSyncedReply(active).parts.isEmpty())
        }
        assertTrue(placeholder.currentMessages.last().parts.isEmpty())
    }

    @Test
    fun cloudContinuationPreviewsOnlyOnMatchingSourceAndPreservesChosenBranch() {
        val nodes = buildChunkedConversationNodes()
        val saved = Conversation(assistantId = Uuid.random(), messageNodes = nodes)
        val continuation = CloudTurn(
            jobId = "job",
            status = "waiting",
            sourceId = nodes.last().currentMessage.id,
            nodeId = Uuid.random(),
            messageId = Uuid.random(),
            parts = listOf(UIMessagePart.Text("待审批")),
        )
        assertEquals(3, saved.withCloudPreview(continuation).messageNodes.size)
        assertSame(saved, saved.withCloudPreview(continuation.copy(sourceId = Uuid.random())))
        val regen = continuation.copy(nodeId = nodes.last().id)
        val other = UIMessage.assistant("另一个分支")
        val branch = nodes.last().copy(messages = listOf(
            UIMessage.assistant("占位").copy(id = requireNotNull(regen.messageId)), other,
        ))
        val branched = saved.copy(messageNodes = nodes.dropLast(1) + branch)
        val visible = branched.withCloudPreview(regen).messageNodes.last()
        assertEquals(0, visible.selectIndex)
        assertSame(other, visible.messages.last())
        val switched = saved.copy(messageNodes = nodes.dropLast(1) + branch.copy(selectIndex = 1))
        assertSame(switched, switched.withCloudPreview(regen))
    }

    @Test
    fun cloudFollowKeepsBottomButRespectsScrollingAndOneTimeCompletion() {
        val tracker = CloudScrollFollow()
        val model = ChatFlatListModel.build(buildChunkedConversationNodes(), Assistant(), true, false)
        assertFalse(tracker.onRender("job", true, model, true, true))
        assertFalse(tracker.onRender("job", true, model, true, true))
        assertFalse(tracker.onRender("job", true, model.copy(), false, true))
        assertFalse(tracker.onRender("job", true, model.copy(), true, false))
        assertTrue(tracker.onRender("job", true, model.copy(), true, true))
        assertTrue(tracker.onRender("job", false, model.copy(), true, true))
        assertFalse(tracker.onRender("job", false, model.copy(), true, true))
        assertFalse(tracker.onRender("next", true, model.copy(), true, true))
        assertFalse(tracker.onRender("next", false, model.copy(), false, true))
    }

    private fun buildChunkedConversationNodes(): List<MessageNode> {
        val userNode = MessageNode(
            id = Uuid.parse("10000000-0000-0000-0000-000000000001"),
            messages = listOf(UIMessage.user("帮我分析整套数学试卷")),
        )
        val longBlockBody = buildString {
            repeat(5) { idx ->
                appendLine("#### 第 (${idx + 1}) 问详解")
                appendLine("这里详细演示代入、消元与范围验证每一步推导细节。".repeat(30))
                appendLine()
            }
        }
        val assistantText = buildString {
            appendLine("<!-- block: 整体诊断 -->")
            appendLine("总分 72 分，基础题稳定，解析几何计算失误较多。")
            appendLine()
            appendLine("<!-- block: 第 5 题（单选） -->")
            appendLine("正弦型函数相邻零点距离为半周期。")
            appendLine()
            appendLine("<!-- block: 第 19 题（压轴解答） -->")
            append(longBlockBody)
        }

        val assistantNode = MessageNode(
            id = Uuid.parse("10000000-0000-0000-0000-000000000002"),
            messages = listOf(
                UIMessage(
                    id = Uuid.parse("20000000-0000-0000-0000-000000000002"),
                    role = MessageRole.ASSISTANT,
                    parts = listOf(
                        UIMessagePart.Reasoning("思考试卷结构..."),
                        UIMessagePart.Text(assistantText),
                    ),
                )
            ),
        )
        return listOf(userNode, assistantNode)
    }

    @Test
    fun `normal assistant without switch keeps unannotated long markdown as WholeMessage`() {
        val userNode = MessageNode(messages = listOf(UIMessage.user("分析试卷")))
        val headingReply = buildString {
            repeat(4) { i ->
                appendLine("### 第 ${i + 1} 题")
                appendLine("这是普通助手没有开启分块模式时生成的较长文本内容。".repeat(12))
                appendLine()
            }
        }
        val assistantNode = MessageNode(messages = listOf(UIMessage.assistant(headingReply)))

        val model = ChatFlatListModel.build(
            nodes = listOf(userNode, assistantNode),
            assistant = Assistant(enableMessageBlocks = false),
            loading = false,
            compressing = false,
        )

        assertFalse(model.hasAnyMessageBlocks)
        assertEquals(2, model.items.size)
        assertTrue(model.items.all { it is ChatFlatItem.WholeMessage })
    }

    @Test
    fun `chunked assistant message flattens into header, block slices, and footer with collapse support`() {
        val nodes = buildChunkedConversationNodes()
        val assistantNodeId = nodes[1].id
        val model = ChatFlatListModel.build(
            nodes = nodes,
            assistant = Assistant(enableMessageBlocks = true),
            loading = false,
            compressing = false,
        )

        assertTrue(model.hasAnyMessageBlocks)
        assertTrue(model.items[0] is ChatFlatItem.WholeMessage)
        assertTrue(model.items[1] is ChatFlatItem.ChunkedHeader)
        assertTrue(model.items.last() is ChatFlatItem.ChunkedFooter)

        val navBlocks = model.blocksByNodeId[assistantNodeId]
        assertNotNull(navBlocks)
        assertEquals(3, navBlocks!!.size)
        assertEquals(listOf("整体诊断", "第 5 题（单选）", "第 19 题（压轴解答）"), navBlocks.map { it.title })

        // 第 19 题被透明切成多个切片
        val bigBlock = navBlocks[2]
        assertTrue(bigBlock.endFlatIndex > bigBlock.flatIndex)

        // 折叠第 19 题后，多余切片被移除，只保留它的 1 行标题头
        val bigSliceItem = model.items[bigBlock.flatIndex] as ChatFlatItem.MessageBlockSlice
        val collapsedModel = ChatFlatListModel.build(
            nodes = nodes,
            assistant = Assistant(enableMessageBlocks = true),
            loading = false,
            compressing = false,
            collapsedBlockKeys = setOf(bigSliceItem.blockCollapseKey),
        )
        val collapsedBig = collapsedModel.blocksByNodeId[assistantNodeId]!![2]
        assertEquals(collapsedBig.flatIndex, collapsedBig.endFlatIndex)
        val collapsedItem = collapsedModel.items[collapsedBig.flatIndex] as ChatFlatItem.MessageBlockSlice
        assertTrue(collapsedItem.isCollapsed)
    }

    @Test
    fun `jumper targets navigate between blocks and first-tap returns to top of current long block`() {
        val nodes = buildChunkedConversationNodes()
        val model = ChatFlatListModel.build(
            nodes = nodes,
            assistant = Assistant(enableMessageBlocks = true),
            loading = false,
            compressing = false,
        )
        val blocks = model.blocksByNodeId[nodes[1].id]!!
        val block0Flat = blocks[0].flatIndex
        val block1Flat = blocks[1].flatIndex
        val block2Flat = blocks[2].flatIndex
        val block2SecondSlice = block2Flat + 1

        // 向下跳：块 0 -> 块 1 -> 块 2 -> 列表底部占位项（ScrollBottomKey）
        assertEquals(block1Flat, model.findNextJumpTarget(block0Flat))
        assertEquals(block2Flat, model.findNextJumpTarget(block1Flat))
        assertEquals(model.items.size, model.findNextJumpTarget(block2Flat, totalItemsCount = model.items.size + 1))
        assertEquals(model.items.size, model.findNextJumpTarget(block2SecondSlice, totalItemsCount = model.items.size + 1))

        // 向上跳：停在长块第 2 个切片时，第一次先回到当前块首片
        assertEquals(block2Flat, model.findPreviousJumpTarget(block2SecondSlice, firstVisibleItemScrollOffset = 0, minBackToTopOffsetPx = 100))
        // 停在块首片但向下滚动超过阈值时，第一次先回块首
        assertEquals(block2Flat, model.findPreviousJumpTarget(block2Flat, firstVisibleItemScrollOffset = 220, minBackToTopOffsetPx = 100))
        // 已在块首顶部时，再次点向上跳到上一块
        assertEquals(block1Flat, model.findPreviousJumpTarget(block2Flat, firstVisibleItemScrollOffset = 10, minBackToTopOffsetPx = 100))
    }

    @Test
    fun `un-chunked last message jumps down to list bottom spacer and jumps back to its top`() {
        val userNode = MessageNode(messages = listOf(UIMessage.user("分析试卷")))
        val longReply = buildString {
            repeat(6) { i ->
                appendLine("### 第 ${i + 1} 题")
                appendLine("这是未开启消息分块时的长助手回复内容。".repeat(12))
                appendLine()
            }
        }
        val assistantNode = MessageNode(messages = listOf(UIMessage.assistant(longReply)))

        val model = ChatFlatListModel.build(
            nodes = listOf(userNode, assistantNode),
            assistant = Assistant(enableMessageBlocks = false),
            loading = false,
            compressing = false,
        )

        assertEquals(2, model.items.size)
        assertEquals(listOf(0, 1), model.jumpAnchorFlatIndices)

        // 列表末尾包含 ScrollBottomKey（总项数 3）：用户消息 -> 最后一条助手消息 -> 底部占位项
        assertEquals(1, model.findNextJumpTarget(0, totalItemsCount = 3))
        assertEquals(2, model.findNextJumpTarget(1, totalItemsCount = 3))
        // 列表末尾还包含 ConversationSystemPrompt + ScrollBottomKey（总项数 4）时同样滚到最末项
        assertEquals(3, model.findNextJumpTarget(1, totalItemsCount = 4))
        // 已停在底部占位项时不越界
        assertEquals(2, model.findNextJumpTarget(2, totalItemsCount = 3))

        // 从底部占位项向上跳，应先回到最后一条消息顶部，而不是跳过它直达用户消息
        assertEquals(
            1,
            model.findPreviousJumpTarget(
                firstVisibleItemIndex = 2,
                firstVisibleItemScrollOffset = 0,
                minBackToTopOffsetPx = 100,
            ),
        )
    }

    @Test
    fun `reading progress captures exact slice and degrades gracefully when collapsed or deleted`() {
        val nodes = buildChunkedConversationNodes()
        val model = ChatFlatListModel.build(
            nodes = nodes,
            assistant = Assistant(enableMessageBlocks = true),
            loading = false,
            compressing = false,
        )
        val blocks = model.blocksByNodeId[nodes[1].id]!!
        val bigBlockSecondSlice = blocks[2].flatIndex + 1

        val captured = model.captureReadingProgress(bigBlockSecondSlice, firstVisibleItemScrollOffset = 180, nowMs = 123456L)
        assertNotNull(captured)
        assertEquals(2, captured!!.blockIndex)
        assertEquals(3, captured.blockCount)
        assertEquals("第 19 题（压轴解答）", captured.blockTitle)
        assertEquals(1, captured.sliceIndex)
        assertEquals(180, captured.scrollOffset)

        // 正常恢复精确命中该切片和偏移
        assertEquals(bigBlockSecondSlice to 180, model.resolveReadingProgressTarget(captured))

        // 若该块被折叠（次切片消失），优雅降级回该块首片偏移 0
        val bigSliceItem = model.items[blocks[2].flatIndex] as ChatFlatItem.MessageBlockSlice
        val collapsedModel = ChatFlatListModel.build(
            nodes = nodes,
            assistant = Assistant(enableMessageBlocks = true),
            loading = false,
            compressing = false,
            collapsedBlockKeys = setOf(bigSliceItem.blockCollapseKey),
        )
        val collapsedBlock2Flat = collapsedModel.blocksByNodeId[nodes[1].id]!![2].flatIndex
        assertEquals(collapsedBlock2Flat to 0, collapsedModel.resolveReadingProgressTarget(captured))

        // 消息地图活跃块识别
        val active = model.findActiveBlock(bigBlockSecondSlice)
        assertEquals("第 19 题（压轴解答）", active?.title)

        // 消息已删除时返回 null
        val emptyModel = ChatFlatListModel.build(
            nodes = listOf(nodes[0]),
            assistant = Assistant(enableMessageBlocks = true),
            loading = false,
            compressing = false,
        )
        assertNull(emptyModel.resolveReadingProgressTarget(captured))
    }

    @Test
    fun `incremental cache reuses unchanged prefix nodes during streaming and matches fresh build`() {
        val nodes = buildChunkedConversationNodes()
        val assistant = Assistant(enableMessageBlocks = true)
        val cache = ChatFlatListCache()
        val streamingNodeId = Uuid.parse("10000000-0000-0000-0000-000000000003")
        val streamingMessageId = Uuid.parse("20000000-0000-0000-0000-000000000003")

        val streamingNode1 = MessageNode(
            id = streamingNodeId,
            messages = listOf(
                UIMessage(
                    id = streamingMessageId,
                    role = MessageRole.ASSISTANT,
                    parts = listOf(UIMessagePart.Text("正在生成第一段")),
                )
            ),
        )
        val firstCached = ChatFlatListModel.build(
            nodes = nodes + streamingNode1,
            assistant = assistant,
            loading = true,
            compressing = false,
            cache = cache,
        )

        val streamingNode2 = MessageNode(
            id = streamingNodeId,
            messages = listOf(
                UIMessage(
                    id = streamingMessageId,
                    role = MessageRole.ASSISTANT,
                    parts = listOf(UIMessagePart.Text("正在生成第一段，追加更多流式内容")),
                )
            ),
        )
        val secondCached = ChatFlatListModel.build(
            nodes = nodes + streamingNode2,
            assistant = assistant,
            loading = true,
            compressing = false,
            cache = cache,
        )
        val secondFresh = ChatFlatListModel.build(
            nodes = nodes + streamingNode2,
            assistant = assistant,
            loading = true,
            compressing = false,
        )

        assertEquals(secondFresh, secondCached)
        // 未变更的前置节点应复用完全相同的 ChatFlatItem 实例引用
        val prefixCount = secondCached.nodeFirstFlatIndex[streamingNodeId]!!
        assertTrue(prefixCount > 2)
        for (i in 0 until prefixCount) {
            assertSame("prefix item $i should be reused from cache", firstCached.items[i], secondCached.items[i])
        }

        // 折叠状态变更时自动失效并得到与全量构建一致的结果
        val firstSlice = secondCached.items.filterIsInstance<ChatFlatItem.MessageBlockSlice>().first()
        val collapsedCached = ChatFlatListModel.build(
            nodes = nodes + streamingNode2,
            assistant = assistant,
            loading = true,
            compressing = false,
            collapsedBlockKeys = setOf(firstSlice.blockCollapseKey),
            cache = cache,
        )
        val collapsedFresh = ChatFlatListModel.build(
            nodes = nodes + streamingNode2,
            assistant = assistant,
            loading = true,
            compressing = false,
            collapsedBlockKeys = setOf(firstSlice.blockCollapseKey),
        )
        assertEquals(collapsedFresh, collapsedCached)
    }

    @Test
    fun `throttleLatestWhile coalesces burst stream updates and never drops final value`() = runTest {
        var generating = true
        val upstream = MutableStateFlow("chunk-0")
        val collected = mutableListOf<String>()
        val job = launch {
            upstream.throttleLatestWhile(intervalMs = 64L) { generating }.collect {
                collected.add(it)
            }
        }

        runCurrent()
        assertEquals(listOf("chunk-0"), collected)

        // 窗口内高频连发 10 个 token，应被合并为窗口结束后仅发射最新末值
        for (i in 1..10) {
            upstream.value = "chunk-$i"
        }
        runCurrent()
        assertEquals(listOf("chunk-0"), collected)

        advanceTimeBy(64L)
        runCurrent()
        assertEquals(listOf("chunk-0", "chunk-10"), collected)

        // 非生成态立即直通，不做任何延迟
        generating = false
        advanceTimeBy(64L)
        runCurrent()
        upstream.value = "manual-edit-1"
        runCurrent()
        upstream.value = "manual-edit-2"
        runCurrent()
        assertEquals(listOf("chunk-0", "chunk-10", "manual-edit-1", "manual-edit-2"), collected)

        job.cancel()
    }
}
