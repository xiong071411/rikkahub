package me.rerere.ai.provider.providers.openai

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.ai.core.TokenUsage
import me.rerere.ai.provider.stream.DecodeResult
import me.rerere.ai.provider.stream.SseEvent
import me.rerere.ai.provider.stream.StreamChunkDecoder
import me.rerere.ai.ui.OpenAIReasoningMetadata
import me.rerere.ai.ui.ReasoningType
import me.rerere.ai.ui.ServerToolStatus
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.toMetadata
import me.rerere.ai.util.json
import me.rerere.ai.util.parseErrorDetail
import me.rerere.common.http.jsonObjectOrNull
import kotlin.time.Clock
import kotlin.time.Instant

internal class ResponseApiStreamDecoder(
    private val clock: () -> Instant = Clock.System::now,
) : StreamChunkDecoder {
    private val state = ResponseStreamState(clock)

    override fun accept(event: SseEvent): DecodeResult {
        if (state.finished) return DecodeResult(completed = true)
        if (event.data == "[DONE]") return DecodeResult(state.finish(), completed = true)

        val payload = json.parseToJsonElement(event.data).jsonObject
        val eventType = payload["type"]?.jsonPrimitive?.contentOrNull
        val chunks = parseEvent(payload)
        val completed = eventType == "response.completed" || eventType == "response.incomplete" ||
            event.event == "response.completed" || event.event == "response.incomplete"
        return DecodeResult(chunks, completed)
    }

    override fun onClosed(): List<StreamChunk> = state.finish()

    private fun parseEvent(payload: JsonObject): List<StreamChunk> {
        val chunkType = payload["type"]?.jsonPrimitive?.content ?: error("chunk type not found")
        val itemId = payload["item_id"]?.jsonPrimitive?.contentOrNull
        val outputIndex = payload["output_index"]?.jsonPrimitive?.intOrNull
        val contentIndex = payload["content_index"]?.jsonPrimitive?.intOrNull ?: 0
        val summaryIndex = payload["summary_index"]?.jsonPrimitive?.intOrNull ?: contentIndex
        val textId = itemId?.let { "$it:text:$contentIndex" }

        return when (chunkType) {
            "response.created", "response.in_progress" -> {
                state.markReasoningBoundaryIfIdle()
                emptyList()
            }
            "response.output_text.delta" -> state.textDelta(
                textId ?: error("item_id not found"),
                payload["delta"]?.jsonPrimitive?.contentOrNull ?: "",
            )
            "response.reasoning_summary_text.delta" -> state.reasoningDelta(
                itemId = itemId ?: error("item_id not found"),
                reasoningType = ReasoningType.SUMMARY_TEXT,
                partIndex = summaryIndex,
                text = payload["delta"]?.jsonPrimitive?.contentOrNull ?: "",
            )
            "response.reasoning_text.delta" -> state.reasoningDelta(
                itemId = itemId ?: error("item_id not found"),
                reasoningType = ReasoningType.REASONING_TEXT,
                partIndex = contentIndex,
                text = payload["delta"]?.jsonPrimitive?.contentOrNull ?: "",
            )
            "response.content_part.added" -> {
                val part = payload["part"]?.jsonObject ?: return emptyList()
                if (part["type"]?.jsonPrimitive?.contentOrNull == "output_text") {
                    state.startText(textId ?: error("item_id not found"))
                } else {
                    emptyList()
                }
            }
            "response.content_part.done", "response.output_text.done" ->
                state.endText(textId ?: error("item_id not found"))
            "response.reasoning_summary_part.added" -> state.startReasoningPart(
                itemId = itemId ?: error("item_id not found"),
                reasoningType = ReasoningType.SUMMARY_TEXT,
            )
            "response.reasoning_summary_part.done",
            "response.reasoning_summary_text.done",
            "response.reasoning_text.done" -> emptyList()
            "response.output_item.added" -> {
                val item = payload["item"]?.jsonObject ?: error("chunk item not found")
                val type = item["type"]?.jsonPrimitive?.content ?: error("chunk type not found")
                val id = item.itemIdOrCallId() ?: error("chunk id not found")
                when (type) {
                    "function_call" -> {
                        val callId = item["call_id"]?.jsonPrimitive?.contentOrNull ?: id
                        state.toolCallIdsByItemId[id] = callId
                        outputIndex?.let { state.toolCallIdsByOutputIndex[it] = callId }
                        state.startTool(
                            id = callId,
                            name = item["name"]?.jsonPrimitive?.contentOrNull ?: "",
                            initialInput = item["arguments"]?.jsonPrimitive?.contentOrNull ?: "",
                        )
                    }
                    "function_call_output" -> {
                        state.clearPendingReasoningBoundary()
                        functionCallOutput(item)
                    }
                    "image_generation_call" -> state.startImage(id)
                    "reasoning" -> {
                        val metadata = OpenAIReasoningMetadata(
                            reasoningId = id,
                            encryptedContent = item["encrypted_content"]?.jsonPrimitive?.contentOrNull,
                        ).toMetadata()
                        state.startReasoningItem(id, metadata)
                    }
                    "message" -> {
                        state.clearPendingReasoningBoundary()
                        emptyList()
                    }
                    else -> if (isOpenAIServerToolCall(type)) {
                        state.startServerTool(item.toOpenAIServerTool())
                    } else {
                        emptyList()
                    }
                }
            }
            "response.output_item.done" -> {
                val item = payload["item"]?.jsonObject ?: error("chunk item not found")
                val type = item["type"]?.jsonPrimitive?.content ?: error("chunk type not found")
                val id = item.itemIdOrCallId() ?: error("chunk id not found")
                val chunks = when (type) {
                    "reasoning" -> {
                        val metadata = OpenAIReasoningMetadata(
                            reasoningId = id,
                            encryptedContent = item["encrypted_content"]?.jsonPrimitive?.contentOrNull,
                        ).toMetadata()
                        state.reasoningMetadata[id] = metadata
                        state.endReasoningItem(id, metadata)
                    }
                    "image_generation_call" -> buildList {
                        addAll(state.startImage(id))
                        item["result"]?.jsonPrimitive?.contentOrNull?.takeIf(String::isNotEmpty)?.let {
                            add(StreamChunk.ImageSnapshot(id, it))
                        }
                        addAll(state.endImage(id))
                    }
                    "function_call" -> state.endTool(state.toolCallIdsByItemId.remove(id) ?: id)
                    "function_call_output" -> functionCallOutput(item)
                    else -> if (isOpenAIServerToolCall(type)) {
                        val tool = item.toOpenAIServerTool()
                        state.endServerTool(
                            id = tool.toolCallId,
                            input = tool.input,
                            output = tool.output,
                            status = tool.status.takeUnless { it == ServerToolStatus.IN_PROGRESS }
                                ?: ServerToolStatus.COMPLETED,
                            metadata = tool.metadata,
                        )
                    } else {
                        emptyList()
                    }
                }
                state.resetReasoningBoundaryIfIdle()
                chunks
            }
            "response.function_call_arguments.delta" -> state.toolDelta(
                resolveToolCallId(payload, itemId, outputIndex),
                payload["delta"]?.jsonPrimitive?.contentOrNull ?: "",
            )
            "response.function_call_arguments.done" -> {
                val toolCallId = resolveToolCallId(payload, itemId, outputIndex)
                buildList {
                    if (toolCallId !in state.toolIdsWithInput) {
                        addAll(state.toolDelta(
                            toolCallId,
                            payload["arguments"]?.jsonPrimitive?.contentOrNull ?: "",
                        ))
                    }
                    addAll(state.endTool(toolCallId))
                }
            }
            "response.image_generation_call.partial_image" -> {
                val requiredItemId = itemId ?: error("item_id not found")
                buildList {
                    addAll(state.startImage(requiredItemId))
                    add(StreamChunk.ImageSnapshot(
                        requiredItemId,
                        payload["partial_image_b64"]?.jsonPrimitive?.contentOrNull ?: "",
                    ))
                }
            }
            "response.completed", "response.incomplete" -> parseTerminalResponse(payload)
            "response.failed" -> failWithResponseError(payload)
            "error" -> failWithError(payload)
            else -> parseServerToolStatusEvent(chunkType, itemId)
        }
    }

    // 部分兼容网关的 arguments 事件不带 item_id，只带 call_id，依次回退到 call_id、output_index
    private fun resolveToolCallId(payload: JsonObject, itemId: String?, outputIndex: Int?): String =
        itemId?.let { state.toolCallIdsByItemId[it] ?: it }
            ?: payload["call_id"]?.jsonPrimitive?.contentOrNull
            ?: outputIndex?.let { state.toolCallIdsByOutputIndex[it] }
            ?: error("item_id not found")

    // 部分兼容网关会在服务端执行函数工具并下发 function_call_output，需挂到对应工具上，避免客户端重复执行
    private fun functionCallOutput(item: JsonObject): List<StreamChunk> {
        val callId = item["call_id"]?.jsonPrimitive?.contentOrNull ?: return emptyList()
        return state.endTool(callId) + StreamChunk.ToolCallOutput(callId, item.functionCallOutputText())
    }

    // function_call 的 item.id 在规范中是可选的，只有 call_id 必填
    private fun JsonObject.itemIdOrCallId(): String? =
        this["id"]?.jsonPrimitive?.contentOrNull ?: this["call_id"]?.jsonPrimitive?.contentOrNull

    private fun parseTerminalResponse(payload: JsonObject): List<StreamChunk> {
        val response = payload["response"]?.jsonObject
        val status = response?.get("status")?.jsonPrimitive?.contentOrNull
            ?: payload["type"]?.jsonPrimitive?.contentOrNull?.removePrefix("response.")
        val incompleteReason = response?.get("incomplete_details")?.jsonObjectOrNull
            ?.get("reason")?.jsonPrimitive?.contentOrNull
        val finishReason = if (status == "incomplete" && incompleteReason != null) {
            "$status:$incompleteReason"
        } else {
            status
        }

        return buildList {
            parseUsage(response?.get("usage") as? JsonObject)?.let { add(StreamChunk.Usage(it)) }
            addAll(state.finish(
                finishReason = finishReason,
                responseId = response?.get("id")?.jsonPrimitive?.contentOrNull,
                model = response?.get("model")?.jsonPrimitive?.contentOrNull,
            ))
        }
    }

    private fun failWithResponseError(payload: JsonObject): Nothing {
        val response = payload["response"]?.jsonObject
        return failWithError(
            response?.get("error")?.takeUnless { it is JsonNull }
                ?: response
                ?: payload
        )
    }

    private fun failWithError(error: JsonElement): Nothing {
        state.abort()
        throw error.parseErrorDetail()
    }

    private fun parseServerToolStatusEvent(chunkType: String, itemId: String?): List<StreamChunk> {
        val event = chunkType.removePrefix("response.")
        val itemType = event.substringBeforeLast('.', missingDelimiterValue = "")
        val providerStatus = event.substringAfterLast('.', missingDelimiterValue = "")
        if (!isOpenAIServerToolCall(itemType) || itemId == null) return emptyList()

        return when (providerStatus) {
            "completed" -> state.endServerTool(itemId, status = ServerToolStatus.COMPLETED)
            "failed", "cancelled", "incomplete" ->
                state.endServerTool(itemId, status = ServerToolStatus.FAILED)
            else -> state.startServerTool(itemId, itemType.removeSuffix("_call"))
        }
    }

    private fun parseUsage(usage: JsonObject?): TokenUsage? {
        if (usage == null) return null
        return TokenUsage(
            promptTokens = usage["input_tokens"]?.jsonPrimitive?.intOrNull ?: 0,
            completionTokens = usage["output_tokens"]?.jsonPrimitive?.intOrNull ?: 0,
            totalTokens = usage["total_tokens"]?.jsonPrimitive?.intOrNull ?: 0,
            cachedTokens = usage["input_tokens_details"]?.jsonObjectOrNull
                ?.get("cached_tokens")?.jsonPrimitive?.intOrNull ?: 0,
        )
    }

    private class ResponseStreamState(
        private val clock: () -> Instant,
    ) {
        private class ReasoningItemState(
            val primaryPartId: String,
            var primaryOwner: ReasoningType? = null,
            var summaryPartId: String? = null,
            var contentPartId: String? = null,
            var lastSummaryIndex: Int? = null,
            var hasSummaryText: Boolean = false,
            var summaryTrailingNewlines: Int = 0,
            var lastContentIndex: Int? = null,
            var hasContentText: Boolean = false,
            var contentTrailingNewlines: Int = 0,
        )

        val toolCallIdsByItemId = mutableMapOf<String, String>()
        val toolCallIdsByOutputIndex = mutableMapOf<Int, String>()
        val toolIdsWithInput = mutableSetOf<String>()
        val reasoningMetadata = mutableMapOf<String, JsonObject>()

        // 文本 id（item:text:index）到当前 part id。xAI 在服务端工具前后都往同一个 message item 写正文，
        // 中间插进了其他 part 时要另起一段，part 才能按生成顺序排列
        private val openTexts = linkedMapOf<String, String>()
        private val textSegmentCounts = mutableMapOf<String, Int>()
        private val interruptedTextIds = mutableSetOf<String>()
        private val reasoningItems = linkedMapOf<String, ReasoningItemState>()
        private val openReasoningIds = linkedSetOf<String>()
        private val openImageIds = linkedSetOf<String>()
        private val openToolIds = linkedSetOf<String>()
        private val openServerToolIds = linkedSetOf<String>()
        private val knownServerToolIds = mutableSetOf<String>()
        // Responses API 经常在响应创建或上一个输出项结束后先静默推理数秒到数十秒，
        // 直到临近结束才发出 reasoning item 或 summary，因此记录最近一次空闲边界作为下一段思考的起点。
        private var pendingReasoningStartAt: Instant? = null
        var finished = false
            private set

        fun abort() {
            finished = true
        }

        private fun hasNoOpenItems(): Boolean =
            openTexts.isEmpty() &&
                openReasoningIds.isEmpty() &&
                openImageIds.isEmpty() &&
                openToolIds.isEmpty() &&
                openServerToolIds.isEmpty()

        fun markReasoningBoundaryIfIdle() {
            if (hasNoOpenItems() && pendingReasoningStartAt == null) {
                pendingReasoningStartAt = clock()
            }
        }

        fun resetReasoningBoundaryIfIdle() {
            if (hasNoOpenItems()) {
                pendingReasoningStartAt = clock()
            }
        }

        fun clearPendingReasoningBoundary() {
            pendingReasoningStartAt = null
        }

        private fun consumeReasoningStartAt(): Instant =
            pendingReasoningStartAt?.also { pendingReasoningStartAt = null } ?: clock()

        fun startText(id: String): List<StreamChunk> = buildList {
            clearPendingReasoningBoundary()
            if (interruptedTextIds.remove(id)) addAll(endText(id))
            if (id !in openTexts) {
                val segment = textSegmentCounts.merge(id, 1, Int::plus)!! - 1
                val partId = if (segment == 0) id else "$id#$segment"
                openTexts[id] = partId
                add(StreamChunk.TextStart(partId))
            }
        }
        fun textDelta(id: String, text: String) = startText(id) + StreamChunk.TextDelta(openTexts.getValue(id), text)
        fun endText(id: String): List<StreamChunk> {
            interruptedTextIds.remove(id)
            return listOfNotNull(openTexts.remove(id)?.let(StreamChunk::TextEnd)).also {
                if (it.isNotEmpty()) resetReasoningBoundaryIfIdle()
            }
        }

        // 正文之后追加了新的 part，正文再有内容就得写到新 part 里
        private fun interruptTexts() {
            interruptedTextIds += openTexts.keys
        }

        fun startReasoningItem(itemId: String, metadata: JsonObject?): List<StreamChunk> {
            if (metadata != null) reasoningMetadata[itemId] = metadata
            if (itemId in reasoningItems) return emptyList()
            val primaryPartId = "$itemId:reasoning"
            reasoningItems[itemId] = ReasoningItemState(primaryPartId = primaryPartId)
            return startReasoning(
                id = primaryPartId,
                metadata = metadata ?: reasoningMetadata[itemId],
                reasoningType = ReasoningType.REASONING_TEXT,
                createdAt = consumeReasoningStartAt(),
            )
        }

        fun startReasoningPart(itemId: String, reasoningType: ReasoningType): List<StreamChunk> {
            val existing = reasoningItems[itemId]
            if (existing != null) {
                // 主槽位尚未被其他类型占用时直接复用已启动的计时器，避免把未到达文本的槽位提前锁死
                if (existing.primaryOwner == null || existing.primaryOwner == reasoningType) {
                    return emptyList()
                }
                val secondaryId = resolveReasoningPartId(existing, itemId, reasoningType)
                return startReasoning(secondaryId, reasoningMetadata[itemId], reasoningType, clock())
            }
            val itemState = ReasoningItemState(primaryPartId = "$itemId:reasoning")
            reasoningItems[itemId] = itemState
            val partId = resolveReasoningPartId(itemState, itemId, reasoningType)
            return startReasoning(partId, reasoningMetadata[itemId], reasoningType, consumeReasoningStartAt())
        }

        private fun resolveReasoningPartId(
            itemState: ReasoningItemState,
            itemId: String,
            reasoningType: ReasoningType,
        ): String = when (reasoningType) {
            ReasoningType.SUMMARY_TEXT -> itemState.summaryPartId ?: run {
                val id = if (itemState.primaryOwner == null || itemState.primaryOwner == ReasoningType.SUMMARY_TEXT) {
                    itemState.primaryOwner = ReasoningType.SUMMARY_TEXT
                    itemState.primaryPartId
                } else {
                    "$itemId:reasoning:summary"
                }
                itemState.summaryPartId = id
                id
            }
            ReasoningType.REASONING_TEXT -> itemState.contentPartId ?: run {
                val id = if (itemState.primaryOwner == null || itemState.primaryOwner == ReasoningType.REASONING_TEXT) {
                    itemState.primaryOwner = ReasoningType.REASONING_TEXT
                    itemState.primaryPartId
                } else {
                    "$itemId:reasoning:content"
                }
                itemState.contentPartId = id
                id
            }
        }

        fun startReasoning(
            id: String,
            metadata: JsonObject?,
            reasoningType: ReasoningType,
            createdAt: Instant? = null,
        ) = if (openReasoningIds.add(id)) {
            interruptTexts()
            listOf(StreamChunk.ReasoningStart(id, metadata, reasoningType, createdAt ?: consumeReasoningStartAt()))
        } else {
            emptyList()
        }

        fun reasoningDelta(
            itemId: String,
            reasoningType: ReasoningType,
            partIndex: Int,
            text: String,
        ): List<StreamChunk> {
            val itemState = reasoningItems.getOrPut(itemId) {
                ReasoningItemState(primaryPartId = "$itemId:reasoning")
            }
            val metadata = reasoningMetadata[itemId]
            val partId = resolveReasoningPartId(itemState, itemId, reasoningType)
            val startChunks = startReasoning(partId, metadata, reasoningType)
            val effectiveText = when (reasoningType) {
                ReasoningType.SUMMARY_TEXT -> {
                    val needsSep = itemState.hasSummaryText &&
                        itemState.lastSummaryIndex != null &&
                        itemState.lastSummaryIndex != partIndex &&
                        text.isNotEmpty()
                    val sep = if (needsSep) summarySeparator(itemState.summaryTrailingNewlines, text) else ""
                    val combined = if (sep.isEmpty()) text else "$sep$text"
                    if (text.isNotEmpty()) {
                        itemState.lastSummaryIndex = partIndex
                        itemState.hasSummaryText = true
                        itemState.summaryTrailingNewlines = countTrailingNewlines(
                            itemState.summaryTrailingNewlines,
                            combined,
                        )
                    }
                    combined
                }
                ReasoningType.REASONING_TEXT -> {
                    val needsSep = itemState.hasContentText &&
                        itemState.lastContentIndex != null &&
                        itemState.lastContentIndex != partIndex &&
                        text.isNotEmpty()
                    val sep = if (needsSep) summarySeparator(itemState.contentTrailingNewlines, text) else ""
                    val combined = if (sep.isEmpty()) text else "$sep$text"
                    if (text.isNotEmpty()) {
                        itemState.lastContentIndex = partIndex
                        itemState.hasContentText = true
                        itemState.contentTrailingNewlines = countTrailingNewlines(
                            itemState.contentTrailingNewlines,
                            combined,
                        )
                    }
                    combined
                }
            }
            return startChunks + StreamChunk.ReasoningDelta(partId, effectiveText, metadata, reasoningType)
        }

        fun endReasoning(id: String, metadata: JsonObject?, finishedAt: Instant = clock()) =
            if (openReasoningIds.remove(id)) listOf(StreamChunk.ReasoningEnd(id, metadata, finishedAt)) else emptyList()

        fun endReasoningItem(itemId: String, metadata: JsonObject?): List<StreamChunk> {
            reasoningMetadata.remove(itemId)
            reasoningItems.remove(itemId)
            val finishedAt = clock()
            val ids = openReasoningIds.filter { it == "$itemId:reasoning" || it.startsWith("$itemId:reasoning:") }
            if (ids.isNotEmpty()) return ids.flatMap { endReasoning(it, metadata, finishedAt) }

            // 网关未发送 output_item.added 直接下发 output_item.done 时，仍需物化 metadata-only reasoning part。
            val id = "$itemId:reasoning"
            val createdAt = consumeReasoningStartAt()
            return startReasoning(id, metadata, ReasoningType.REASONING_TEXT, createdAt) +
                endReasoning(id, metadata, finishedAt)
        }

        private fun summarySeparator(previousTrailingNewlines: Int, nextText: String): String {
            val leadingNewlines = nextText.takeWhile { it == '\n' }.length
            val needed = (2 - previousTrailingNewlines - leadingNewlines).coerceAtLeast(0)
            return "\n".repeat(needed)
        }

        private fun countTrailingNewlines(previous: Int, delta: String): Int {
            if (delta.isEmpty()) return previous
            var count = 0
            for (i in delta.lastIndex downTo 0) {
                if (delta[i] == '\n') {
                    count++
                    if (count >= 2) return 2
                } else {
                    return count
                }
            }
            return (previous + count).coerceAtMost(2)
        }

        fun startImage(id: String) = if (openImageIds.add(id)) {
            clearPendingReasoningBoundary()
            interruptTexts()
            listOf(StreamChunk.ImageStart(id))
        } else {
            emptyList()
        }
        fun endImage(id: String) = if (openImageIds.remove(id)) listOf(StreamChunk.ImageEnd(id)) else emptyList()
        fun startTool(id: String, name: String, initialInput: String): List<StreamChunk> = buildList {
            clearPendingReasoningBoundary()
            if (openToolIds.add(id)) {
                interruptTexts()
                add(StreamChunk.ToolCallStart(id, name))
            }
            if (initialInput.isNotEmpty()) addAll(toolDelta(id, initialInput))
        }
        fun toolDelta(id: String, input: String): List<StreamChunk> = buildList {
            clearPendingReasoningBoundary()
            if (openToolIds.add(id)) {
                interruptTexts()
                add(StreamChunk.ToolCallStart(id))
            }
            if (input.isNotEmpty()) {
                toolIdsWithInput += id
                add(StreamChunk.ToolCallDelta(id, inputDelta = input))
            }
        }
        fun endTool(id: String) = if (openToolIds.remove(id)) {
            toolIdsWithInput.remove(id)
            listOf(StreamChunk.ToolCallEnd(id))
        } else {
            emptyList()
        }

        fun startServerTool(tool: me.rerere.ai.ui.UIMessagePart.ServerTool): List<StreamChunk> =
            startServerTool(tool.toolCallId, tool.toolName, tool.input, tool.metadata)

        fun startServerTool(
            id: String,
            toolName: String,
            input: kotlinx.serialization.json.JsonElement? = null,
            metadata: JsonObject? = null,
        ): List<StreamChunk> {
            clearPendingReasoningBoundary()
            return if (openServerToolIds.add(id)) {
                if (knownServerToolIds.add(id)) interruptTexts()
                listOf(StreamChunk.ServerToolStart(id, toolName, input, metadata))
            } else if (input != null || metadata != null) {
                listOf(StreamChunk.ServerToolStart(id, toolName, input, metadata))
            } else {
                emptyList()
            }
        }

        fun endServerTool(
            id: String,
            input: kotlinx.serialization.json.JsonElement? = null,
            output: kotlinx.serialization.json.JsonElement? = null,
            status: ServerToolStatus,
            metadata: JsonObject? = null,
        ): List<StreamChunk> {
            openServerToolIds.remove(id)
            // 没收到开始事件时 part 在这里新建
            if (knownServerToolIds.add(id)) interruptTexts()
            return listOf(StreamChunk.ServerToolEnd(id, input, output, status, metadata))
        }

        fun finish(
            finishReason: String? = null,
            responseId: String? = null,
            model: String? = null,
        ): List<StreamChunk> {
            if (finished) return emptyList()
            finished = true
            return buildList {
                openTexts.keys.toList().forEach { addAll(endText(it)) }
                val remainingReasoningItems = (reasoningItems.keys + reasoningMetadata.keys).toList()
                remainingReasoningItems.forEach { itemId ->
                    addAll(endReasoningItem(itemId, reasoningMetadata[itemId]))
                }
                openReasoningIds.toList().forEach { addAll(endReasoning(it, null)) }
                openImageIds.toList().forEach { addAll(endImage(it)) }
                openToolIds.toList().forEach { addAll(endTool(it)) }
                openServerToolIds.clear()
                add(StreamChunk.Finish(finishReason, responseId, model))
            }
        }
    }
}
