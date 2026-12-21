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
import kotlinx.serialization.json.put
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.data.model.getChatModelOf
import me.rerere.rikkahub.data.repository.StudyRepository
import me.rerere.rikkahub.data.sync.engine.CloudTurn
import me.rerere.rikkahub.data.sync.engine.IncrementalSyncEngine
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.service.CloudNotificationJob
import kotlin.uuid.Uuid

// 云端预览只参与渲染，不能写入待同步队列。最终会话由 Sync V2 经 ChatService 更新。
fun Conversation.withCloudPreview(turn: CloudTurn): Conversation {
    val nodeId = turn.nodeId ?: return this
    val messageId = turn.messageId ?: return this
    if (!turn.active || turn.parts.isEmpty()) return this
    val preview = UIMessage(id = messageId, role = MessageRole.ASSISTANT, parts = turn.parts)
    val last = messageNodes.lastOrNull() ?: return this
    val nodes = when {
        last.id == nodeId -> messageNodes.dropLast(1) + last.copy(
            messages = last.messages.filterNot { it.id == messageId } + preview,
            selectIndex = last.messages.count { it.id != messageId },
        )
        last.role == MessageRole.USER -> messageNodes + MessageNode(id = nodeId, messages = listOf(preview))
        else -> return this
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
    val busy get() = state.value.active || state.value.status in setOf("preparing", "confirm", "uncertain")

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
            } catch (e: Exception) {
                state.value = CloudTurn(status = "uncertain", error = e.message ?: "未收到服务器确认")
            }
        }
    }

    fun action(stop: Boolean, callId: String = "", approved: Boolean = false, reason: String = "", answer: String? = null) {
        val job = state.value.jobId
        if (job.isBlank()) return
        scope.launch {
            try {
                api.request(id, if (stop) "/stop" else "/approval", buildJsonObject {
                    put("jobId", job)
                    put("toolCallId", callId)
                    put("approved", approved)
                    put("reason", reason)
                    if (answer != null) put("answer", answer)
                })
                if (!stop) CloudNotificationJob.schedule(app, id, job)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state.value = state.value.copy(error = e.message ?: "操作失败")
            }
            refresh.value++
        }
    }

    suspend fun observe() {
        if (!settings.awaitLoaded().syncServerConfig.isSyncEndpointConfigured) return
        refresh.collectLatest {
            var after = ""
            var backoff = 1500L
            while (true) {
                try {
                    val before = state.value
                    if (before.status in setOf("preparing", "confirm")) break
                    val next = api.request(id, after)
                    if (state.value !== before) break
                    if (!next.active) {
                        val node = chat.getConversationFlow(id).value.messageNodes.lastOrNull()
                        val latest = node != null && node.id == next.nodeId
                        if (before.active || (latest && next.status in setOf("failed", "interrupted"))) {
                            state.value = next
                        }
                        if (before.active || (latest && node?.currentMessage?.finishedAt == null)) {
                            engine.startBackgroundSync()
                        }
                        break
                    }
                    state.value = next
                    after = "?jobId=" + next.jobId + "&after=" + next.seq
                    backoff = 1500L
                    delay(350)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (!state.value.active) break
                    state.value = state.value.copy(error = "正在重连云端")
                    delay(backoff)
                    backoff = (backoff * 2).coerceAtMost(30000L)
                }
            }
        }
    }
}
