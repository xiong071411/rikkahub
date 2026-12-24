package me.rerere.rikkahub.ui.pages.chat

import android.app.Application
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.devicePerformanceMode
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.data.model.getChatModelOf
import me.rerere.rikkahub.data.repository.StudyRepository
import me.rerere.rikkahub.data.sync.engine.CloudRequestRejected
import me.rerere.rikkahub.data.sync.engine.CloudTurn
import me.rerere.rikkahub.data.sync.engine.IncrementalSyncEngine
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.service.CloudNotificationJob
import java.time.ZoneId
import java.util.Locale
import kotlin.uuid.Uuid

internal fun Conversation.hasCloudResult(turn: CloudTurn): Boolean {
    val last = messageNodes.lastOrNull() ?: return false
    return last.id == turn.nodeId && last.messages.any { it.id == turn.messageId && it.finishedAt != null }
}

// 续写会新增节点，重新生成会新增分支。只有来源仍是末条或已经收到了对应占位时才合成预览。
internal fun Conversation.expectsCloudReply(turn: CloudTurn): Boolean {
    val last = messageNodes.lastOrNull() ?: return false
    val selected = last.messages.getOrNull(last.selectIndex) ?: return false
    if (last.id == turn.nodeId) {
        val target = last.messages.firstOrNull { it.id == turn.messageId }
        if (target != null) return target.finishedAt == null && selected.id == target.id
        return turn.sourceId == null || selected.id == turn.sourceId
    }
    return if (turn.sourceId != null) selected.id == turn.sourceId else last.role == MessageRole.USER
}

internal fun CloudTurn.waitForSyncedReply(previous: CloudTurn): CloudTurn {
    val same = jobId.isNotBlank() && jobId == previous.jobId &&
        nodeId == previous.nodeId && messageId == previous.messageId
    return copy(
        parts = if (same && parts.isEmpty()) previous.parts else parts,
        sourceId = sourceId ?: previous.sourceId?.takeIf { same },
        awaitingSync = true,
        syncError = "",
    )
}

// 云端预览只参与渲染，不能写入待同步队列。同步先于完成通知抵达时，正式回复始终优先。
fun Conversation.withCloudPreview(turn: CloudTurn): Conversation {
    val nodeId = turn.nodeId ?: return this
    val messageId = turn.messageId ?: return this
    if (!turn.showingReply || turn.parts.isEmpty() || !expectsCloudReply(turn)) return this
    val last = messageNodes.last()
    val existing = last.messages.firstOrNull { it.id == messageId }
    val preview = existing?.copy(parts = turn.parts)
        ?: UIMessage(id = messageId, role = MessageRole.ASSISTANT, parts = turn.parts)
    val nodes = if (last.id == nodeId) {
        val index = last.messages.indexOfFirst { it.id == messageId }
        val messages = if (index < 0) last.messages + preview else last.messages.toMutableList().apply {
            set(index, preview)
        }
        messageNodes.dropLast(1) + last.copy(messages = messages, selectIndex = if (index < 0) messages.lastIndex else index)
    } else {
        messageNodes + MessageNode(id = nodeId, messages = listOf(preview))
    }
    return copy(messageNodes = nodes)
}

class CloudTurnController(
    private val id: Uuid,
    private val app: Application,
    private val scope: CoroutineScope,
    private val settings: SettingsStore,
    private val chat: ChatService,
    private val engine: IncrementalSyncEngine,
    private val study: StudyRepository?,
) {
    private val api = engine.cloudApi()
    private val state = MutableStateFlow(CloudTurn())
    val turn = state.asStateFlow()
    private var pending: JsonObject? = null
    private val refresh = MutableStateFlow(0)
    val busy get() = state.value.showingReply || state.value.status in setOf("preparing", "confirm", "uncertain")

    // 必须等界面已经拿到同一条正式消息才释放预览。数据库写完和 UI 流更新可能在不同帧。
    fun resultVisible(shown: CloudTurn) {
        if (shown.awaitingSync && state.value === shown) {
            state.value = shown.copy(awaitingSync = false, parts = emptyList(), syncError = "")
        }
    }

    fun retrySync() {
        refresh.value++
    }

    fun dismiss() {
        pending = null
        state.value = CloudTurn()
    }

    fun request(
        mode: String,
        source: Uuid? = null,
        hasStudyRef: Boolean = false,
        save: (suspend () -> Uuid)? = null,
    ) {
        if (busy) return
        state.value = CloudTurn(status = "preparing")
        scope.launch {
            try {
                val cfg = settings.awaitLoaded().syncServerConfig
                check(cfg.isSyncEndpointConfigured) { "请先配置增量同步服务" }
                if (mode == "continue" && chat.isConversationBusyForSync(id)) {
                    check(chat.getConversationFlow(id).value.messageNodes.lastOrNull()?.currentMessage
                        ?.getTools()?.none { !it.isExecuted } != false) { "请等待工具执行完成后再续写" }
                    chat.stopGeneration(id)
                }
                val target = save?.invoke() ?: source ?: error("没有可提交的消息")
                check(!chat.isConversationBusyForSync(id)) { "请先处理本地队列" }
                if (hasStudyRef) study?.flushPendingQaSync(force = true)
                // 前一轮自动同步可能在用户发送前已生成快照，必要时补跑。
                engine.awaitBackgroundSync(cfg)
                val rev = runCatching { api.syncedRevision(id) }.getOrElse {
                    engine.awaitBackgroundSync(cfg)
                    api.syncedRevision(id)
                }
                val current = chat.getConversationFlow(id).value
                check(current.messageNodes.lastOrNull()?.currentMessage?.id == target) { "会话已变化，请从最后一条消息重试" }
                val model = checkNotNull(settings.awaitLoaded().getChatModelOf(current)) { "请先选择聊天模型" }
                pending = buildJsonObject {
                    put("jobId", Uuid.random().toString())
                    put("sourceId", target.toString())
                    put("modelId", model.id.toString())
                    put("baseRevision", rev)
                    put("mode", mode)
                    put("studyRef", hasStudyRef)
                    put("locale", Locale.getDefault().toLanguageTag())
                    put("timeZone", ZoneId.systemDefault().id)
                }
                start()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state.value = CloudTurn(status = "error", error = e.message ?: "同步失败")
            }
        }
    }

    fun start() {
        val payload = pending ?: return
        val confirmed = state.value.status == "confirm"
        if (confirmed) pending = JsonObject(payload + ("confirmed" to kotlinx.serialization.json.JsonPrimitive(true)))
        val request = pending ?: return
        state.value = CloudTurn(status = "preparing")
        scope.launch {
            try {
                val result = api.request(id, "/start", request)
                state.value = result
                if (result.status != "confirm") {
                    pending = null
                    if (result.active) CloudNotificationJob.schedule(app, id, result.jobId)
                    refresh.value++
                    if (!result.active) engine.startBackgroundSync()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: CloudRequestRejected) {
                // 明确拒绝时重放旧修订没有意义。重新拉取也能发现其他设备已经开始的任务。
                pending = null
                state.value = CloudTurn(status = "error", error = e.message ?: "云端拒绝了请求")
                engine.startBackgroundSync()
                refresh.value++
            } catch (e: Exception) {
                state.value = CloudTurn(
                    jobId = request.getValue("jobId").jsonPrimitive.content,
                    status = "uncertain",
                    error = e.message ?: "未收到服务器确认",
                )
                refresh.value++
            }
        }
    }

    fun action(stop: Boolean, callId: String = "", approved: Boolean = false, reason: String = "", answer: String? = null) {
        val job = state.value.jobId
        if (job.isBlank() || !state.value.active) return
        scope.launch {
            try {
                api.request(id, if (stop) "/stop" else "/approval", buildJsonObject {
                    put("jobId", job)
                    put("toolCallId", callId)
                    put("approved", approved)
                    put("reason", reason)
                    if (answer != null) put("answer", answer)
                })
                if (!stop && state.value.jobId == job) CloudNotificationJob.schedule(app, id, job)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (state.value.jobId == job) state.value = state.value.copy(error = e.message ?: "操作失败")
            }
            refresh.value++
        }
    }

    private suspend fun finish(before: CloudTurn, next: CloudTurn) {
        if (!next.terminal) {
            if (before.showingReply) {
                state.value = CloudTurn(status = "error", error = "云端任务已不存在，请检查同步状态")
                engine.startBackgroundSync()
            }
            return
        }
        val flow = chat.getConversationFlow(id)
        val same = before.jobId == next.jobId && before.jobId.isNotBlank()
        val current = flow.value
        val completed = current.hasCloudResult(next)
        if (completed && same && before.showingReply) {
            state.value = next.waitForSyncedReply(before)
            return
        }
        if (completed || !current.expectsCloudReply(next) || next.messageId == null) {
            if (before.showingReply || same || (completed && next.error.isNotBlank())) state.value = next
            return
        }

        state.value = next.waitForSyncedReply(before)
        val waiting = state.value
        try {
            // 正在运行的同步可能在回复完成前已固定拉取上界，检查消息本身再决定是否补拉。
            repeat(2) {
                engine.awaitBackgroundSync()
                if (state.value !== waiting || flow.value.hasCloudResult(next)) return
                if (!flow.value.expectsCloudReply(next)) {
                    state.value = next
                    return
                }
            }
            error("未收到最终回复，请检查同步冲突")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (state.value === waiting) {
                state.value = waiting.copy(syncError = "回复同步失败，" + (e.message ?: "请重试"))
            }
        }
    }

    suspend fun observe() {
        if (!settings.awaitLoaded().syncServerConfig.isSyncEndpointConfigured) return
        refresh.collectLatest {
            var after = "?delta=true"
            var backoff = 1500L
            while (true) {
                try {
                    val before = state.value
                    if (before.status == "preparing" || before.status == "confirm") break
                    if (before.awaitingSync) {
                        finish(before, before.copy(awaitingSync = false, syncError = "", parts = emptyList()))
                        break
                    }
                    val next = api.request(id, after, previous = before)
                    if (state.value !== before) break
                    if (before.status == "uncertain") {
                        if (next.jobId != before.jobId) break
                        pending = null
                        if (next.active) CloudNotificationJob.schedule(app, id, next.jobId)
                    }
                    if (!next.active) {
                        finish(before, next)
                        break
                    }
                    state.value = next
                    after = "?delta=true&jobId=" + next.jobId + "&after=" + next.seq
                    backoff = 1500L
                    delay(if (devicePerformanceMode.enabled.value) 1_200L else 350L)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: CloudRequestRejected) {
                    if (state.value.active) state.value = CloudTurn(status = "error", error = e.message.orEmpty())
                    break
                } catch (e: Exception) {
                    if (!state.value.active) break
                    after = "?delta=true"
                    state.value = state.value.copy(error = "正在重连云端")
                    delay(backoff)
                    backoff = (backoff * 2).coerceAtMost(30000L)
                }
            }
        }
    }
}
