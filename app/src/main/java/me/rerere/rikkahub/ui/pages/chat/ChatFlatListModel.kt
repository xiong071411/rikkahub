package me.rerere.rikkahub.ui.pages.chat

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.files.ChatReadingProgress
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.AssistantAffectScope
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.data.model.replaceRegexes
import me.rerere.rikkahub.ui.components.message.MessageBlockParser
import me.rerere.rikkahub.ui.components.message.MessagePartBlock
import me.rerere.rikkahub.ui.components.message.ParsedMessageBlock
import me.rerere.rikkahub.ui.components.message.groupMessageParts
import kotlin.uuid.Uuid

/**
 * 拍平后的聊天列表渲染项：
 * - 普通消息保持 [WholeMessage] 单项，零改动兼容原有渲染与动画；
 * - 分块助手消息拆分为 [ChunkedHeader] + 多个 [MessageBlockSlice] (+ 可选穿插的 [ChunkedInlinePart]) + [ChunkedFooter]，
 *   让外层 LazyColumn 按可见视口懒加载，手表长消息首屏无需全量解析渲染。
 */
sealed interface ChatFlatItem {
    val key: String
    val nodeIndex: Int
    val node: MessageNode
    val message: UIMessage
    val isJumpAnchor: Boolean

    data class WholeMessage(
        override val nodeIndex: Int,
        override val node: MessageNode,
        override val message: UIMessage,
    ) : ChatFlatItem {
        override val key: String = "node:${node.id}"
        override val isJumpAnchor: Boolean = true
    }

    data class ChunkedHeader(
        override val nodeIndex: Int,
        override val node: MessageNode,
        override val message: UIMessage,
        val preParts: List<MessagePartBlock>,
        val totalBlockCount: Int,
    ) : ChatFlatItem {
        override val key: String = "node:${node.id}:header"
        override val isJumpAnchor: Boolean = preParts.isNotEmpty()
    }

    data class ChunkedInlinePart(
        override val nodeIndex: Int,
        override val node: MessageNode,
        override val message: UIMessage,
        val partBlock: MessagePartBlock,
        val partOrder: Int,
    ) : ChatFlatItem {
        override val key: String = "node:${node.id}:part:$partOrder"
        override val isJumpAnchor: Boolean = false
    }

    data class MessageBlockSlice(
        override val nodeIndex: Int,
        override val node: MessageNode,
        override val message: UIMessage,
        val partIndex: Int,
        val block: ParsedMessageBlock,
        val globalBlockIndex: Int,
        val totalBlocksInMessage: Int,
        val sliceIndex: Int,
        val totalSlicesInBlock: Int,
        val sliceContent: String,
        val isCollapsed: Boolean,
        val isStreamingSlice: Boolean,
    ) : ChatFlatItem {
        val blockCollapseKey: String
            get() = "${node.id}:${message.id}:$partIndex:${block.index}"

        override val key: String = "node:${node.id}:p$partIndex:b${block.index}:s$sliceIndex"
        override val isJumpAnchor: Boolean = sliceIndex == 0
    }

    data class ChunkedFooter(
        override val nodeIndex: Int,
        override val node: MessageNode,
        override val message: UIMessage,
    ) : ChatFlatItem {
        override val key: String = "node:${node.id}:footer"
        override val isJumpAnchor: Boolean = false
    }
}

/**
 * 用于消息地图、侧边跳转与断点续读的逻辑消息块索引条目。
 */
data class MessageBlockNavEntry(
    val nodeIndex: Int,
    val nodeId: Uuid,
    val messageId: Uuid,
    val partIndex: Int,
    val blockIndex: Int,
    val globalBlockIndex: Int,
    val totalBlocksInMessage: Int,
    val title: String,
    val previewText: String,
    val rawContent: String,
    val flatIndex: Int,
    val endFlatIndex: Int,
)

/**
 * 节点级增量拍平缓存：流式输出仅变更末尾节点时，前面所有未变节点按 `===` 指针命中缓存直接复用，
 * 将主线程 `ChatFlatListModel.build` 开销从 O(全会话消息数) 降至 O(1)。
 */
class ChatFlatListCache {
    internal data class CachedNodeEntry(
        val node: MessageNode,
        val nodeIndex: Int,
        val isNodeLoading: Boolean,
        val startFlatIndex: Int,
        val items: List<ChatFlatItem>,
        val navEntries: List<MessageBlockNavEntry>?,
    )

    internal var lastAssistant: Assistant? = null
    internal var lastCollapsedBlockKeys: Set<String> = emptySet()
    internal val entries = HashMap<Uuid, CachedNodeEntry>()

    internal fun clear() {
        entries.clear()
    }
}

/**
 * 聊天列表的单一索引事实源：把 [MessageNode] 索引与拍平后的 LazyColumn 索引严格解耦。
 */
data class ChatFlatListModel(
    val items: List<ChatFlatItem>,
    val nodeFirstFlatIndex: Map<Uuid, Int>,
    val nodeLastFlatIndex: Map<Uuid, Int>,
    val blocksByNodeId: Map<Uuid, List<MessageBlockNavEntry>>,
    val jumpAnchorFlatIndices: List<Int>,
) {
    val hasAnyMessageBlocks: Boolean
        get() = blocksByNodeId.isNotEmpty()

    /**
     * 查找向上跳转的目标 flatIndex。
     * 若当前正停在长消息/长块的中途（或同逻辑块的后续切片上），第一次点击先回到当前块顶部，
     * 再次点击才跳到上一个消息或消息块。
     */
    fun findPreviousJumpTarget(
        firstVisibleItemIndex: Int,
        firstVisibleItemScrollOffset: Int,
        minBackToTopOffsetPx: Int,
    ): Int {
        if (items.isEmpty()) return 0
        val clamped = firstVisibleItemIndex.coerceIn(0, items.lastIndex)
        if (jumpAnchorFlatIndices.isEmpty()) return (clamped - 1).coerceAtLeast(0)

        val currentAnchorIdx = jumpAnchorFlatIndices.indexOfLast { it <= clamped }
        if (currentAnchorIdx < 0) return 0
        val currentAnchor = jumpAnchorFlatIndices[currentAnchorIdx]

        // 已向下滚动超过阈值，或者停在当前逻辑块的后续切片/尾部占位项（含 ScrollBottomKey）上：先回本块开头
        if (firstVisibleItemIndex > currentAnchor || firstVisibleItemScrollOffset > minBackToTopOffsetPx) {
            return currentAnchor
        }
        return if (currentAnchorIdx > 0) jumpAnchorFlatIndices[currentAnchorIdx - 1] else 0
    }

    /**
     * 查找向下跳转的目标 LazyColumn 索引：
     * - 存在下一个消息或逻辑消息块锚点时，返回该锚点下标；
     * - 已处于最后一条消息或最后一个逻辑消息块（后面无更多锚点）时，
     *   返回列表最末项下标（即底部占位项 ScrollBottomKey），让最后一条消息（无论是否开启分块）都能平滑滚到界面最底部。
     */
    fun findNextJumpTarget(
        firstVisibleItemIndex: Int,
        totalItemsCount: Int = items.size,
    ): Int {
        val lastScrollableIndex = (totalItemsCount - 1).coerceAtLeast(0)
        if (items.isEmpty()) return lastScrollableIndex
        if (firstVisibleItemIndex >= items.size) return lastScrollableIndex
        val clamped = firstVisibleItemIndex.coerceIn(0, items.lastIndex)
        val next = jumpAnchorFlatIndices.firstOrNull { it > clamped }
        return next ?: maxOf(items.lastIndex, lastScrollableIndex)
    }

    /** 查找当前视口顶部所处的逻辑消息块（用于消息地图高亮与自动定位）。 */
    fun findActiveBlock(firstVisibleItemIndex: Int): MessageBlockNavEntry? {
        if (items.isEmpty() || firstVisibleItemIndex !in items.indices) return null
        val item = items[firstVisibleItemIndex]
        val nodeBlocks = blocksByNodeId[item.node.id] ?: return null
        return when (item) {
            is ChatFlatItem.MessageBlockSlice ->
                nodeBlocks.firstOrNull { it.partIndex == item.partIndex && it.blockIndex == item.block.index }

            is ChatFlatItem.ChunkedFooter -> nodeBlocks.lastOrNull()
            else -> nodeBlocks.firstOrNull { firstVisibleItemIndex in it.flatIndex..it.endFlatIndex }
        }
    }

    /**
     * 将当前列表视口位置快照为本地阅读断点。
     * 仅在停留在某个逻辑消息块（或会话包含分块消息且停留在中部）时记录，避免普通短对话打扰。
     */
    fun captureReadingProgress(
        firstVisibleItemIndex: Int,
        firstVisibleItemScrollOffset: Int,
        nowMs: Long = System.currentTimeMillis(),
    ): ChatReadingProgress? {
        if (!hasAnyMessageBlocks || items.isEmpty() || firstVisibleItemIndex !in items.indices) return null
        return when (val item = items[firstVisibleItemIndex]) {
            is ChatFlatItem.MessageBlockSlice -> ChatReadingProgress(
                nodeId = item.node.id,
                messageId = item.message.id,
                partIndex = item.partIndex,
                blockIndex = item.globalBlockIndex,
                blockCount = item.totalBlocksInMessage,
                blockTitle = item.block.title,
                sliceIndex = item.sliceIndex,
                scrollOffset = firstVisibleItemScrollOffset.coerceAtLeast(0),
                updatedAt = nowMs,
            )

            else -> {
                // 若停留在含消息块的消息头部，记录为该消息第 1 块，避免刚看头部切走丢失上下文
                val firstBlock = blocksByNodeId[item.node.id]?.firstOrNull() ?: return null
                ChatReadingProgress(
                    nodeId = item.node.id,
                    messageId = item.message.id,
                    partIndex = firstBlock.partIndex,
                    blockIndex = firstBlock.globalBlockIndex,
                    blockCount = firstBlock.totalBlocksInMessage,
                    blockTitle = firstBlock.title,
                    sliceIndex = 0,
                    scrollOffset = 0,
                    updatedAt = nowMs,
                )
            }
        }
    }

    /**
     * 把本地保存的阅读断点解析回当前列表中的 `(flatIndex, scrollOffset)`。
     * 若对应切片因折叠或消息更新已不存在，按 切片 -> 块首 -> 消息首 逐级优雅降级；
     * 若对应消息已删除则返回 null。
     */
    fun resolveReadingProgressTarget(progress: ChatReadingProgress): Pair<Int, Int>? {
        if (items.isEmpty()) return null
        if (progress.partIndex >= 0 && progress.blockIndex >= 0) {
            val exactSliceIdx = items.indexOfFirst { item ->
                item is ChatFlatItem.MessageBlockSlice &&
                    item.node.id == progress.nodeId &&
                    item.message.id == progress.messageId &&
                    item.partIndex == progress.partIndex &&
                    item.globalBlockIndex == progress.blockIndex &&
                    item.sliceIndex == progress.sliceIndex
            }
            if (exactSliceIdx >= 0) {
                return exactSliceIdx to progress.scrollOffset.coerceAtLeast(0)
            }
            val blockEntry = blocksByNodeId[progress.nodeId]?.firstOrNull {
                it.messageId == progress.messageId && it.globalBlockIndex == progress.blockIndex
            }
            if (blockEntry != null) {
                return blockEntry.flatIndex to 0
            }
        }
        val nodeHead = nodeFirstFlatIndex[progress.nodeId] ?: return null
        return nodeHead to 0
    }

    companion object {
        val Empty = ChatFlatListModel(
            items = emptyList(),
            nodeFirstFlatIndex = emptyMap(),
            nodeLastFlatIndex = emptyMap(),
            blocksByNodeId = emptyMap(),
            jumpAnchorFlatIndices = emptyList(),
        )

        /**
         * 将会话的 [MessageNode] 列表构建为拍平模型。
         * 传入 [cache] 时，未发生变更的前置节点会按指针命中缓存直接复用，流式输出仅重算末尾节点。
         */
        fun build(
            nodes: List<MessageNode>,
            assistant: Assistant?,
            loading: Boolean,
            compressing: Boolean,
            collapsedBlockKeys: Set<String> = emptySet(),
            cache: ChatFlatListCache? = null,
        ): ChatFlatListModel {
            if (nodes.isEmpty()) {
                cache?.clear()
                return Empty
            }

            if (cache != null && (cache.lastAssistant != assistant || cache.lastCollapsedBlockKeys != collapsedBlockKeys)) {
                cache.clear()
                cache.lastAssistant = assistant
                cache.lastCollapsedBlockKeys = collapsedBlockKeys
            }

            val items = ArrayList<ChatFlatItem>(nodes.size + 8)
            val nodeFirst = HashMap<Uuid, Int>(nodes.size)
            val nodeLast = HashMap<Uuid, Int>(nodes.size)
            val blocksByNode = LinkedHashMap<Uuid, List<MessageBlockNavEntry>>()
            val anchors = ArrayList<Int>(nodes.size + 8)
            val allowAutoFallback = assistant?.enableMessageBlocks == true
            val lastNodeIndex = nodes.lastIndex

            nodes.forEachIndexed { nodeIndex, node ->
                val message = node.messages.getOrNull(node.selectIndex) ?: node.messages.firstOrNull() ?: return@forEachIndexed
                val isNodeLoading = loading && !compressing && nodeIndex == lastNodeIndex
                val startFlatIndex = items.size

                val cached = cache?.entries?.get(node.id)
                if (
                    cached != null &&
                    cached.node === node &&
                    cached.nodeIndex == nodeIndex &&
                    cached.isNodeLoading == isNodeLoading &&
                    cached.startFlatIndex == startFlatIndex
                ) {
                    items.addAll(cached.items)
                    if (!cached.navEntries.isNullOrEmpty()) {
                        blocksByNode[node.id] = cached.navEntries
                    }
                } else {
                    val flattened = tryFlattenAssistantMessage(
                        nodeIndex = nodeIndex,
                        node = node,
                        message = message,
                        assistant = assistant,
                        allowAutoFallback = allowAutoFallback,
                        isNodeLoading = isNodeLoading,
                        collapsedBlockKeys = collapsedBlockKeys,
                        itemsOut = items,
                    )

                    if (flattened == null) {
                        items.add(ChatFlatItem.WholeMessage(nodeIndex, node, message))
                    } else if (flattened.isNotEmpty()) {
                        blocksByNode[node.id] = flattened
                    }

                    if (cache != null) {
                        val producedItems = ArrayList(items.subList(startFlatIndex, items.size))
                        cache.entries[node.id] = ChatFlatListCache.CachedNodeEntry(
                            node = node,
                            nodeIndex = nodeIndex,
                            isNodeLoading = isNodeLoading,
                            startFlatIndex = startFlatIndex,
                            items = producedItems,
                            navEntries = flattened?.takeIf { it.isNotEmpty() },
                        )
                    }
                }

                val endFlatIndex = items.lastIndex
                nodeFirst[node.id] = startFlatIndex
                nodeLast[node.id] = endFlatIndex
                for (flatIdx in startFlatIndex..endFlatIndex) {
                    if (items[flatIdx].isJumpAnchor) {
                        anchors.add(flatIdx)
                    }
                }
            }

            if (cache != null && cache.entries.size > nodes.size + 16) {
                cache.entries.keys.retainAll(nodeFirst.keys)
            }

            return ChatFlatListModel(
                items = items,
                nodeFirstFlatIndex = nodeFirst,
                nodeLastFlatIndex = nodeLast,
                blocksByNodeId = blocksByNode,
                jumpAnchorFlatIndices = anchors,
            )
        }

        /**
         * 若该助手消息包含需要拍平的消息块，将其展开追加至 [itemsOut] 并返回导航索引列表；
         * 否则返回 null，由调用方按常规 [ChatFlatItem.WholeMessage] 渲染。
         */
        private fun tryFlattenAssistantMessage(
            nodeIndex: Int,
            node: MessageNode,
            message: UIMessage,
            assistant: Assistant?,
            allowAutoFallback: Boolean,
            isNodeLoading: Boolean,
            collapsedBlockKeys: Set<String>,
            itemsOut: MutableList<ChatFlatItem>,
        ): List<MessageBlockNavEntry>? {
            if (message.role != MessageRole.ASSISTANT || message.isContextCheckpoint || message.isNoticeOnly) {
                return null
            }

            val grouped = message.parts.groupMessageParts()
            if (grouped.isEmpty()) return null

            // 先对所有 Text part 试解析，只有确实需要拍平时才走拆分路径
            val parsedByPartIndex = HashMap<Int, List<ParsedMessageBlock>>()
            var totalBlocks = 0
            var anyShouldFlatten = false

            for (block in grouped) {
                if (block is MessagePartBlock.ContentBlock && block.part is UIMessagePart.Text) {
                    val rawText = block.part.text
                    // 未开启助手开关且不含显式标记前缀时直接跳过扫描，O(1) 无开销
                    if (!allowAutoFallback && !rawText.contains("<!--")) continue
                    val displayText = rawText.replaceRegexes(
                        assistant = assistant,
                        scope = AssistantAffectScope.ASSISTANT,
                        visual = true,
                    )
                    val isStreamingPart = isNodeLoading && block.index == message.parts.lastIndex
                    val parsed = MessageBlockParser.parse(
                        text = displayText,
                        allowAutoFallback = allowAutoFallback,
                        streaming = isStreamingPart,
                    )
                    if (parsed.shouldFlatten) {
                        anyShouldFlatten = true
                        parsedByPartIndex[block.index] = parsed.blocks
                        totalBlocks += parsed.blocks.size
                    }
                }
            }

            if (!anyShouldFlatten || totalBlocks == 0) return null

            // 找到第一个被分块的 Text part，它之前的 ThinkingBlock / 媒体部件放进 ChunkedHeader 紧随头像展示
            val firstChunkedGroupIdx = grouped.indexOfFirst {
                it is MessagePartBlock.ContentBlock && it.index in parsedByPartIndex
            }
            val preParts = if (firstChunkedGroupIdx > 0) grouped.subList(0, firstChunkedGroupIdx) else emptyList()

            itemsOut.add(
                ChatFlatItem.ChunkedHeader(
                    nodeIndex = nodeIndex,
                    node = node,
                    message = message,
                    preParts = preParts,
                    totalBlockCount = totalBlocks,
                )
            )

            val navEntries = ArrayList<MessageBlockNavEntry>(totalBlocks)
            var globalBlockIdx = 0

            for (gIdx in firstChunkedGroupIdx until grouped.size) {
                val partBlock = grouped[gIdx]
                val parsedBlocks = if (partBlock is MessagePartBlock.ContentBlock) {
                    parsedByPartIndex[partBlock.index]
                } else {
                    null
                }

                if (parsedBlocks == null) {
                    itemsOut.add(
                        ChatFlatItem.ChunkedInlinePart(
                            nodeIndex = nodeIndex,
                            node = node,
                            message = message,
                            partBlock = partBlock,
                            partOrder = gIdx,
                        )
                    )
                    continue
                }

                val partIndex = (partBlock as MessagePartBlock.ContentBlock).index
                val isStreamingPart = isNodeLoading && partIndex == message.parts.lastIndex

                for (bIdx in parsedBlocks.indices) {
                    val parsedBlock = parsedBlocks[bIdx]
                    val currentGlobalIdx = globalBlockIdx++
                    val collapseKey = "${node.id}:${message.id}:$partIndex:${parsedBlock.index}"
                    val isCollapsed = collapseKey in collapsedBlockKeys
                    val slices = parsedBlock.renderSlices.ifEmpty { listOf("") }
                    val blockStartFlatIdx = itemsOut.size

                    if (isCollapsed) {
                        itemsOut.add(
                            ChatFlatItem.MessageBlockSlice(
                                nodeIndex = nodeIndex,
                                node = node,
                                message = message,
                                partIndex = partIndex,
                                block = parsedBlock,
                                globalBlockIndex = currentGlobalIdx,
                                totalBlocksInMessage = totalBlocks,
                                sliceIndex = 0,
                                totalSlicesInBlock = slices.size,
                                sliceContent = "",
                                isCollapsed = true,
                                isStreamingSlice = false,
                            )
                        )
                    } else {
                        for (sIdx in slices.indices) {
                            val isLastStreamingSlice = isStreamingPart &&
                                bIdx == parsedBlocks.lastIndex &&
                                sIdx == slices.lastIndex
                            itemsOut.add(
                                ChatFlatItem.MessageBlockSlice(
                                    nodeIndex = nodeIndex,
                                    node = node,
                                    message = message,
                                    partIndex = partIndex,
                                    block = parsedBlock,
                                    globalBlockIndex = currentGlobalIdx,
                                    totalBlocksInMessage = totalBlocks,
                                    sliceIndex = sIdx,
                                    totalSlicesInBlock = slices.size,
                                    sliceContent = slices[sIdx],
                                    isCollapsed = false,
                                    isStreamingSlice = isLastStreamingSlice,
                                )
                            )
                        }
                    }

                    navEntries.add(
                        MessageBlockNavEntry(
                            nodeIndex = nodeIndex,
                            nodeId = node.id,
                            messageId = message.id,
                            partIndex = partIndex,
                            blockIndex = parsedBlock.index,
                            globalBlockIndex = currentGlobalIdx,
                            totalBlocksInMessage = totalBlocks,
                            title = parsedBlock.title,
                            previewText = parsedBlock.previewText,
                            rawContent = parsedBlock.rawContent,
                            flatIndex = blockStartFlatIdx,
                            endFlatIndex = itemsOut.lastIndex,
                        )
                    )
                }
            }

            itemsOut.add(
                ChatFlatItem.ChunkedFooter(
                    nodeIndex = nodeIndex,
                    node = node,
                    message = message,
                )
            )

            return navEntries
        }
    }
}
