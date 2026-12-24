package me.rerere.rikkahub.data.sync.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.db.dao.SyncV2Dao
import me.rerere.rikkahub.utils.JsonInstant
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.uuid.Uuid

@Serializable
data class CloudPreviewDelta(
    val baseSeq: Long,
    val keep: Int,
    val append: String = "",
)

@Serializable
data class CloudTurn(
    val jobId: String = "",
    val status: String = "idle",
    val seq: Long = 0,
    val nodeId: Uuid? = null,
    val messageId: Uuid? = null,
    val sourceId: Uuid? = null,
    val pendingToolId: String = "",
    val parts: List<UIMessagePart> = emptyList(),
    val warnings: List<String> = emptyList(),
    val error: String = "",
    val delta: CloudPreviewDelta? = null,
    @Transient val awaitingSync: Boolean = false,
    @Transient val syncError: String = "",
) {
    val active get() = status == "running" || status == "waiting"
    val showingReply get() = active || awaitingSync
    val terminal get() = status == "done" || status == "failed" || status == "stopped" || status == "interrupted"
}

// 只有已收过的同一任务、同一版预览才能复用。协议不匹配时丢弃补丁，下一次请求完整快照。
internal fun CloudTurn.expandPreview(previous: CloudTurn?): CloudTurn {
    val patch = delta ?: return this
    if (previous == null || jobId.isBlank() || jobId != previous.jobId ||
        nodeId != previous.nodeId || messageId != previous.messageId ||
        patch.baseSeq != previous.seq || seq < patch.baseSeq || patch.keep !in 0..previous.parts.size
    ) throw IOException("云端预览版本已改变")

    val merged = previous.parts.take(patch.keep).toMutableList()
    if (patch.append.isNotEmpty()) {
        val part = when (val last = merged.lastOrNull()) {
            is UIMessagePart.Text -> last.copy(text = last.text + patch.append)
            is UIMessagePart.Reasoning -> last.copy(reasoning = last.reasoning + patch.append)
            else -> throw IOException("云端预览类型已改变")
        }
        merged[merged.lastIndex] = part
    }
    merged.addAll(parts)
    return copy(parts = merged, delta = null)
}

internal class CloudRequestRejected(message: String) : IOException(message)

internal class CloudApi(
    client: OkHttpClient,
    private val settings: SettingsStore,
    private val dao: SyncV2Dao,
) {
    private val http = client.newBuilder().followRedirects(false)
        .readTimeout(35, TimeUnit.SECONDS).build()

    suspend fun syncedRevision(id: Uuid): Long {
        check(dao.getOutboxEntry("conversation", id.toString()) == null) { "会话尚未同步，请重试" }
        return checkNotNull(dao.getEntityState("conversation", id.toString())).lastSyncedRevision
    }

    // 只有前台聊天页会挂起等待下一次变更。页面不可见时立即取消网络请求。
    suspend fun request(
        id: Uuid,
        path: String = "",
        body: JsonObject? = null,
        previous: CloudTurn? = null,
    ): CloudTurn =
        withContext(Dispatchers.IO) {
            val cfg = settings.awaitLoaded().syncServerConfig
            check(cfg.isSyncEndpointConfigured) { "请先配置增量同步服务" }
            val url = cfg.serverUrl.trim().trimEnd('/') + "/api/sync/v2/cloud/$id$path"
            val req = Request.Builder().url(url).header("Authorization", "Bearer " + cfg.authToken.trim())
            if (body != null) req.post(body.toString().toRequestBody("application/json".toMediaType()))
            suspendCancellableCoroutine { cont ->
                val call = http.newCall(req.build())
                cont.invokeOnCancellation { call.cancel() }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        cont.resumeWithException(e)
                    }

                    override fun onResponse(call: Call, response: Response) {
                        try {
                            response.use {
                                val data = it.body?.string().orEmpty()
                                if (!it.isSuccessful) {
                                    val detail = runCatching {
                                        JsonInstant.parseToJsonElement(data).jsonObject["detail"]?.jsonPrimitive?.content
                                    }.getOrNull()
                                    val message = detail ?: "云端请求失败 HTTP " + it.code
                                    if (it.code in 400..499 && it.code != 408 && it.code != 429) {
                                        throw CloudRequestRejected(message)
                                    }
                                    throw IOException(message)
                                }
                                cont.resume(JsonInstant.decodeFromString<CloudTurn>(data).expandPreview(previous))
                            }
                        } catch (e: Exception) {
                            cont.resumeWithException(e)
                        }
                    }
                })
            }
        }
}
