package me.rerere.rikkahub.data.repository

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.rerere.rikkahub.data.ai.tools.StudyBlockToolSnapshot
import me.rerere.rikkahub.data.ai.tools.StudyNodeToolSnapshot
import me.rerere.rikkahub.data.ai.tools.StudyToolDataSource
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.db.dao.ConversationDAO
import me.rerere.rikkahub.data.db.dao.StudyDAO
import me.rerere.rikkahub.data.db.entity.StudyBlockAssetEntity
import me.rerere.rikkahub.data.db.entity.StudyBlockEntity
import me.rerere.rikkahub.data.db.entity.StudyNodeEntity
import me.rerere.rikkahub.data.db.entity.StudyPackEntity
import me.rerere.rikkahub.data.db.entity.StudyQaLinkEntity
import me.rerere.rikkahub.data.model.STUDY_CONTEXT_COMPACT_MAX_CHARS
import me.rerere.rikkahub.data.model.STUDY_CONTEXT_HARD_MAX_CHARS
import me.rerere.rikkahub.data.model.STUDY_CONTEXT_SINGLE_MAX_CHARS
import me.rerere.rikkahub.data.model.STUDY_CONTEXT_TOTAL_BUDGET_CHARS
import me.rerere.rikkahub.data.model.StudyAskDraft
import me.rerere.rikkahub.data.model.StudyBlockAssetDto
import me.rerere.rikkahub.data.model.StudyBlockDto
import me.rerere.rikkahub.data.model.StudyNodeDto
import me.rerere.rikkahub.data.model.StudyPackBundleDto
import me.rerere.rikkahub.data.model.StudyPackDto
import me.rerere.rikkahub.data.model.StudyPacksResponseDto
import me.rerere.rikkahub.data.model.StudyQaLinkCreateRequestDto
import me.rerere.rikkahub.data.model.StudyQaLinkDto
import me.rerere.rikkahub.data.model.StudyQaLinksResponseDto
import me.rerere.rikkahub.data.model.StudySearchResponseDto
import me.rerere.rikkahub.data.model.StudySearchResultDto
import me.rerere.rikkahub.data.model.formatCompactStudyPromptContext
import me.rerere.rikkahub.data.model.formatStudyPromptContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import kotlin.uuid.Uuid

private const val TAG = "StudyRepository"
private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

/**
 * 资料中心数据仓库：
 * - 以本地 Room 缓存支撑离线秒开与手表流畅滚动；
 * - 通过 Sync V2 Bearer Token 与云端 /api/sync/v2/study/ 接口增量同步文本与按需下载图片资产；
 * - 所有答疑关联关系独立保存在 study_qa_link，不污染 UIMessage.parts 或 Sync V2 语义哈希。
 */
class StudyRepository(
    private val context: Context,
    private val studyDao: StudyDAO,
    private val settingsStore: SettingsStore,
    private val okHttpClient: OkHttpClient,
    private val json: Json,
    private val conversationDao: ConversationDAO? = null,
) : StudyToolDataSource {
    private val studyJson = Json(json) {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val assetMutexes = ConcurrentHashMap<String, Mutex>()
    /** 按资料包串行化整包拉取，防止切换资料包或并发刷新时重复下载与慢响应覆盖新数据 */
    private val packSyncMutexes = ConcurrentHashMap<String, Mutex>()
    /** 记录最近云端搜索返回的 blockId/nodeId 所属 packId，模型漏传 pack_id 时兜底按需拉取 */
    private val recentBlockPackIds = ConcurrentHashMap<String, String>()
    private val recentNodePackIds = ConcurrentHashMap<String, String>()
    /** 串行化离线答疑待补推队列与待删会话队列，避免并发重复推送或文件竞争 */
    private val qaFlushMutex = Mutex()
    private val pendingDeleteFile by lazy { File(context.filesDir, "study_pending_qa_deletes.json") }

    fun observePacks(assistantId: String?): Flow<List<StudyPackEntity>> =
        if (assistantId.isNullOrBlank()) {
            studyDao.observeAllPacks()
        } else {
            studyDao.observePacksForAssistant(assistantId)
        }

    fun observePack(packId: String): Flow<StudyPackEntity?> = studyDao.observePackById(packId)

    fun observeNodesByPack(packId: String): Flow<List<StudyNodeEntity>> = studyDao.observeNodesByPack(packId)

    fun observeBlocksByNode(nodeId: String): Flow<List<StudyBlockEntity>> = studyDao.observeBlocksByNode(nodeId)

    fun observeAssetsByPack(packId: String): Flow<List<StudyBlockAssetEntity>> = studyDao.observeAssetsByPack(packId)

    fun observeAssetsByNode(nodeId: String): Flow<List<StudyBlockAssetEntity>> = studyDao.observeAssetsByNode(nodeId)

    fun observeQaLinksByPack(packId: String): Flow<List<StudyQaLinkEntity>> = studyDao.observeQaLinksByPack(packId)

    fun observeQaLinksByNode(nodeId: String): Flow<List<StudyQaLinkEntity>> = studyDao.observeQaLinksByNode(nodeId)

    fun observeQaLinksByConversation(conversationId: String): Flow<List<StudyQaLinkEntity>> =
        studyDao.observeQaLinksByConversation(conversationId)

    /**
     * 读取同步凭证：
     * - 用户主动触发的操作（刷新资料列表、打开资料详情、手动在线搜索）传 requireAutoSync = false；
     * - 后台静默同步（进入普通聊天拉取关联、自动推送答疑、远端删关联）传 requireAutoSync = true，严格遵守 autoSyncEnabled。
     */
    private fun syncCredentials(requireAutoSync: Boolean = false): Pair<String, String>? {
        val cfg = settingsStore.settingsFlow.value.syncServerConfig
        if (!cfg.isSyncEndpointConfigured) return null
        if (requireAutoSync && !cfg.autoSyncEnabled) return null
        val base = cfg.serverUrl.trim().trimEnd('/')
        val token = cfg.authToken.trim()
        return base to token
    }

    fun isSyncConfigured(): Boolean = syncCredentials(requireAutoSync = false) != null

    fun isAutoSyncEnabled(): Boolean = syncCredentials(requireAutoSync = true) != null

    private fun readPendingDeletedConversationsLocked(): MutableSet<String> {
        if (!pendingDeleteFile.isFile) return LinkedHashSet()
        return runCatching {
            studyJson.decodeFromString<List<String>>(pendingDeleteFile.readText()).toCollection(LinkedHashSet())
        }.getOrDefault(LinkedHashSet())
    }

    private fun writePendingDeletedConversationsLocked(ids: Set<String>) {
        if (ids.isEmpty()) {
            pendingDeleteFile.delete()
            return
        }
        pendingDeleteFile.parentFile?.mkdirs()
        val tmp = File(pendingDeleteFile.parentFile, "${pendingDeleteFile.name}.tmp")
        tmp.writeText(studyJson.encodeToString(ids.toList()))
        if (!tmp.renameTo(pendingDeleteFile)) {
            pendingDeleteFile.delete()
            tmp.renameTo(pendingDeleteFile)
        }
    }

    /** 补推尚未获得远端确认的删除请求与离线答疑记录；force=true 用于用户主动刷新时强制补偿。 */
    suspend fun flushPendingQaSync(force: Boolean = false) = withContext(Dispatchers.IO) {
        val (base, token) = syncCredentials(requireAutoSync = !force) ?: return@withContext
        qaFlushMutex.withLock {
            // 1. 先补推待删除的会话级答疑关联，确保远端删除先于本地重建或后续拉取生效
            val pendingDeletes = readPendingDeletedConversationsLocked()
            if (pendingDeletes.isNotEmpty()) {
                val succeededDeletes = ArrayList<String>()
                for (convId in pendingDeletes) {
                    val ok = runCatching {
                        val req = Request.Builder()
                            .url("$base/api/sync/v2/study/qa-links?conversationId=${URLEncoder.encode(convId, "UTF-8")}")
                            .header("Authorization", "Bearer $token")
                            .delete()
                            .build()
                        okHttpClient.newCall(req).execute().use { resp -> resp.isSuccessful }
                    }.onFailure {
                        Log.w(TAG, "flushPendingQaSync delete failed for $convId", it)
                    }.getOrDefault(false)
                    if (ok) succeededDeletes.add(convId)
                }
                if (succeededDeletes.isNotEmpty()) {
                    pendingDeletes.removeAll(succeededDeletes.toSet())
                    writePendingDeletedConversationsLocked(pendingDeletes)
                }
            }

            // 2. 再按创建时间顺序补推待同步的离线答疑记录
            val pendingLinks = studyDao.getPendingQaLinks()
            for (link in pendingLinks) {
                val ok = postQaLinkToRemote(base, token, link)
                if (ok) {
                    studyDao.markQaLinkSynced(link.id)
                }
            }
        }
    }

    private fun postQaLinkToRemote(base: String, token: String, entity: StudyQaLinkEntity): Boolean {
        return runCatching {
            val reqDto = StudyQaLinkCreateRequestDto(
                id = entity.id,
                packId = entity.packId,
                nodeId = entity.nodeId,
                blockId = entity.blockId,
                conversationId = entity.conversationId,
                messageId = entity.messageId,
                nodeMsgId = entity.nodeMsgId,
                quoteText = entity.quoteText.take(600),
                titlePath = entity.titlePath.take(240),
                questionPreview = entity.questionPreview.take(180),
                bindDefaultConversation = entity.bindDefaultConversation,
                subject = entity.subject,
            )
            val body = studyJson.encodeToString(reqDto).toRequestBody(JSON_MEDIA_TYPE)
            val req = Request.Builder()
                .url("$base/api/sync/v2/study/qa-links")
                .header("Authorization", "Bearer $token")
                .post(body)
                .build()
            okHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Log.w(TAG, "postQaLinkToRemote returned ${resp.code} for ${entity.id}")
                }
                resp.isSuccessful
            }
        }.onFailure {
            Log.w(TAG, "postQaLinkToRemote failed for ${entity.id}", it)
        }.getOrDefault(false)
    }

    /** 拉取远端资料包列表并保留本地已有 cachedRevision，同时级联清理已下架资料缓存。 */
    suspend fun refreshPacks(assistantId: String? = null): Result<List<StudyPackEntity>> = withContext(Dispatchers.IO) {
        val (base, token) = syncCredentials(requireAutoSync = false)
            ?: return@withContext Result.success(studyDao.getAllPacks())
        flushPendingQaSync(force = true)
        runCatching {
            val query = if (!assistantId.isNullOrBlank()) {
                "?assistantId=" + URLEncoder.encode(assistantId, "UTF-8")
            } else {
                ""
            }
            val req = Request.Builder()
                .url("$base/api/sync/v2/study/packs$query")
                .header("Authorization", "Bearer $token")
                .get()
                .build()
            val bodyStr = okHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("同步资料列表失败 (${resp.code})")
                resp.body?.string().orEmpty()
            }
            val decoded = studyJson.decodeFromString<StudyPacksResponseDto>(bodyStr)
            val existing = studyDao.getAllPacks().associateBy { it.id }
            val merged = decoded.packs.map { dto ->
                val prev = existing[dto.id]
                dto.toEntity(cachedRevision = prev?.cachedRevision ?: 0L)
            }
            if (merged.isNotEmpty()) {
                studyDao.upsertPacks(merged)
            }
            val remoteIds = decoded.packs.mapTo(HashSet()) { it.id }
            existing.keys.filter { it !in remoteIds }.forEach { removedId ->
                if (assistantId.isNullOrBlank() || existing[removedId]?.assistantId == assistantId) {
                    // 事务级联清理全部子表，防止离线搜索继续命中已下架资料残余
                    studyDao.deletePackCascade(removedId)
                }
            }
            merged
        }.onFailure {
            Log.w(TAG, "refreshPacks failed", it)
        }
    }

    /** 若远端修订号更高或强制刷新，按 packId 串行拉取整期大纲/块/图索引并原子写入 Room。 */
    suspend fun syncPackBundle(packId: String, force: Boolean = false): Result<Unit> = withContext(Dispatchers.IO) {
        val (base, token) = syncCredentials(requireAutoSync = false) ?: return@withContext Result.success(Unit)
        val mutex = packSyncMutexes.computeIfAbsent(packId) { Mutex() }
        mutex.withLock {
            // 锁内先补推本地待同步记录，并在锁内重新读取 cachedRevision，合并并发请求
            flushPendingQaSync(force = true)
            val local = studyDao.getPackById(packId)
            if (!force && local != null && local.cachedRevision >= local.revision && local.cachedRevision > 0L) {
                return@withLock Result.success(Unit)
            }
            runCatching {
                val req = Request.Builder()
                    .url("$base/api/sync/v2/study/packs/${URLEncoder.encode(packId, "UTF-8")}/bundle")
                    .header("Authorization", "Bearer $token")
                    .get()
                    .build()
                val bodyStr = okHttpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("拉取资料详情失败 (${resp.code})")
                    resp.body?.string().orEmpty()
                }
                val bundle = studyJson.decodeFromString<StudyPackBundleDto>(bodyStr)
                val packEntity = bundle.pack.toEntity(cachedRevision = bundle.pack.revision)
                studyDao.replacePackBundle(
                    pack = packEntity,
                    nodes = bundle.nodes.map { it.toEntity() },
                    blocks = bundle.blocks.map { it.toEntity() },
                    assets = bundle.blockAssets.map { it.toEntity() },
                    remoteQaLinks = bundle.qaLinks.map { it.toEntity() },
                )
            }.onFailure {
                Log.w(TAG, "syncPackBundle failed for $packId", it)
            }
        }
    }

    /**
     * 按需将示意图或原始资料图缓存至 filesDir/study_assets/，手表端绝不提前全量拉取大图。
     */
    suspend fun ensureAssetLocalFile(asset: StudyBlockAssetEntity): File? = withContext(Dispatchers.IO) {
        val ext = asset.relPath.substringAfterLast('.', "").lowercase()
            .takeIf { it.matches(Regex("[a-z0-9]{1,6}")) }
            ?: when {
                asset.mimeType.contains("png", ignoreCase = true) -> "png"
                asset.mimeType.contains("webp", ignoreCase = true) -> "webp"
                else -> "jpg"
            }
        val key = asset.sha256.ifBlank { asset.assetId }
        val shard = key.take(2).padEnd(2, '0')
        val target = File(context.filesDir, "study_assets/$shard/$key.$ext")
        if (target.isFile && target.length() > 0L) return@withContext target

        val (base, token) = syncCredentials() ?: return@withContext null
        val mutex = assetMutexes.computeIfAbsent(asset.assetId) { Mutex() }
        mutex.withLock {
            if (target.isFile && target.length() > 0L) return@withLock target
            target.parentFile?.mkdirs()
            val tmp = File(target.parentFile, "${target.name}.part")
            runCatching {
                val req = Request.Builder()
                    .url("$base/api/sync/v2/study/assets/${URLEncoder.encode(asset.assetId, "UTF-8")}/file")
                    .header("Authorization", "Bearer $token")
                    .get()
                    .build()
                okHttpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("下载资料图片失败 (${resp.code})")
                    val body = resp.body ?: error("资料图片响应体为空")
                    body.byteStream().use { input ->
                        tmp.outputStream().use { output -> input.copyTo(output) }
                    }
                }
                if (target.exists()) target.delete()
                check(tmp.renameTo(target)) { "rename failed for ${target.name}" }
                target
            }.onFailure {
                tmp.delete()
                Log.w(TAG, "ensureAssetLocalFile failed for ${asset.assetId}", it)
            }.getOrNull()
        }
    }

    suspend fun conversationExists(conversationId: String): Boolean = withContext(Dispatchers.IO) {
        if (conversationId.isBlank()) return@withContext false
        conversationDao?.existsById(conversationId) ?: true
    }

    /**
     * 仅在整个会话被永久删除时调用：清理本地 study_qa_link、解绑已失效的默认/学科会话，
     * 并在 pushRemote=true 时同步通知服务端清理。单删 AI 回答或单条消息绝不调用此方法。
     */
    suspend fun cleanupForDeletedConversation(
        conversationId: String,
        pushRemote: Boolean = true,
    ) = withContext(Dispatchers.IO) {
        if (conversationId.isBlank()) return@withContext
        studyDao.deleteQaLinksByConversation(conversationId)
        studyDao.getAllPacks().forEach { pack ->
            val subjectMap = runCatching {
                studyJson.decodeFromString<Map<String, String>>(pack.subjectConversationsJson)
            }.getOrDefault(emptyMap())
            val cleanedMap = subjectMap.filterValues { it != conversationId }
            val nextDefault = if (pack.defaultConversationId == conversationId) "" else pack.defaultConversationId
            val nextCount = studyDao.countActiveQaLinksByPack(pack.id)
            if (nextDefault != pack.defaultConversationId || cleanedMap.size != subjectMap.size || nextCount != pack.qaCount) {
                studyDao.upsertPack(
                    pack.copy(
                        defaultConversationId = nextDefault,
                        subjectConversationsJson = studyJson.encodeToString(cleanedMap),
                        qaCount = nextCount,
                    )
                )
            }
        }
        if (!pushRemote) return@withContext
        val creds = syncCredentials(requireAutoSync = true)
        if (creds == null) {
            // 关闭自动同步或未配置同步端点时，先将待删会话记入持久化队列，待下次开启或主动刷新补推
            qaFlushMutex.withLock {
                val pending = readPendingDeletedConversationsLocked()
                pending.add(conversationId)
                writePendingDeletedConversationsLocked(pending)
            }
            return@withContext
        }
        val (base, token) = creds
        val deletedRemotely = runCatching {
            val req = Request.Builder()
                .url("$base/api/sync/v2/study/qa-links?conversationId=${URLEncoder.encode(conversationId, "UTF-8")}")
                .header("Authorization", "Bearer $token")
                .delete()
                .build()
            okHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Log.w(TAG, "cleanupForDeletedConversation remote returned ${resp.code}")
                }
                resp.isSuccessful
            }
        }.onFailure {
            Log.w(TAG, "cleanupForDeletedConversation remote push failed", it)
        }.getOrDefault(false)
        qaFlushMutex.withLock {
            val pending = readPendingDeletedConversationsLocked()
            if (deletedRemotely) {
                if (pending.remove(conversationId)) writePendingDeletedConversationsLocked(pending)
            } else {
                pending.add(conversationId)
                writePendingDeletedConversationsLocked(pending)
            }
        }
    }

    /**
     * 解析本期的专属答疑会话 ID：
     * - 有明确学科时严格按学科隔离，仅复用该学科绑定的会话，绝不回退到整期默认会话；
     * - 无学科归属的节点才使用整期 defaultConversationId；若原会话已删除则自动新建。
     */
    suspend fun resolveQaConversationId(
        packId: String,
        subject: String,
        createNew: Boolean = false,
    ): Pair<String, Boolean> = withContext(Dispatchers.IO) {
        if (createNew) return@withContext Uuid.random().toString() to true
        val pack = studyDao.getPackById(packId) ?: return@withContext Uuid.random().toString() to true
        val subjectMap = runCatching {
            studyJson.decodeFromString<Map<String, String>>(pack.subjectConversationsJson)
        }.getOrDefault(emptyMap())
        val subj = subject.trim()
        val existing = if (subj.isNotEmpty()) {
            subjectMap[subj]?.takeIf { it.isNotBlank() }
        } else {
            pack.defaultConversationId.takeIf { it.isNotBlank() }
        }
        if (existing != null && (conversationDao?.existsById(existing) != false)) {
            existing to false
        } else {
            Uuid.random().toString() to true
        }
    }

    /**
     * 第一步：同步写入本地 Room（必须在 ChatService.runTurn() 之前完成，消除首轮提问缺少原文上下文的竞态）。
     * 默认标记为 SYNC_PENDING_PUSH，远端推送确认后再转为 SYNC_SYNCED。
     */
    suspend fun recordQaLinkLocal(
        draft: StudyAskDraft,
        conversationId: String,
        messageId: String,
        nodeMsgId: String,
        questionPreview: String,
    ): StudyQaLinkEntity = withContext(Dispatchers.IO) {
        val nowMs = System.currentTimeMillis()
        val linkId = Uuid.random().toString()
        val localEntity = StudyQaLinkEntity(
            id = linkId,
            packId = draft.packId,
            nodeId = draft.nodeId,
            blockId = draft.blockId,
            conversationId = conversationId,
            messageId = messageId,
            nodeMsgId = nodeMsgId,
            quoteText = draft.quoteText.take(600),
            titlePath = draft.titlePath.take(240),
            questionPreview = questionPreview.take(180),
            createdAt = nowMs,
            syncState = StudyQaLinkEntity.SYNC_PENDING_PUSH,
            bindDefaultConversation = draft.bindDefaultConversation,
            subject = draft.subject.trim(),
        )
        studyDao.upsertQaLink(localEntity)

        // 仅当用户选择绑定默认会话时，才更新对应学科或无学科的默认答疑会话 ID（失效时自动自愈重绑），尊重「新开独立会话」选择
        studyDao.getPackById(draft.packId)?.let { pack ->
            if (draft.bindDefaultConversation) {
                val subjectMap = runCatching {
                    studyJson.decodeFromString<Map<String, String>>(pack.subjectConversationsJson)
                }.getOrDefault(emptyMap()).toMutableMap()
                val subj = draft.subject.trim()
                val prevDefault = pack.defaultConversationId
                val nextDefault = if (subj.isNotEmpty()) {
                    val prevBound = subjectMap[subj]
                    if (prevBound.isNullOrBlank() || conversationDao?.existsById(prevBound) == false) {
                        subjectMap[subj] = conversationId
                    }
                    prevDefault
                } else {
                    if (prevDefault.isBlank() || conversationDao?.existsById(prevDefault) == false) {
                        conversationId
                    } else {
                        prevDefault
                    }
                }
                studyDao.upsertPack(
                    pack.copy(
                        defaultConversationId = nextDefault,
                        subjectConversationsJson = studyJson.encodeToString(subjectMap),
                        qaCount = pack.qaCount + 1,
                    )
                )
            } else {
                studyDao.upsertPack(pack.copy(qaCount = pack.qaCount + 1))
            }
        }
        localEntity
    }

    /** 第二步：遵循 autoSyncEnabled 异步推送至服务端，成功即标为已同步，失败保留在本地待补推队列。 */
    suspend fun pushQaLinkRemote(entity: StudyQaLinkEntity) = withContext(Dispatchers.IO) {
        val (base, token) = syncCredentials(requireAutoSync = true) ?: return@withContext
        val ok = qaFlushMutex.withLock {
            if (postQaLinkToRemote(base, token, entity)) {
                studyDao.markQaLinkSynced(entity.id)
                true
            } else {
                false
            }
        }
        if (ok) {
            // 当前条成功后顺带清空此前离线积压的队列
            flushPendingQaSync(force = false)
        }
    }

    /** 兼容入口：顺序执行本地落库与远端上传。 */
    suspend fun recordQaLink(
        draft: StudyAskDraft,
        conversationId: String,
        messageId: String,
        nodeMsgId: String,
        questionPreview: String,
    ) {
        val saved = recordQaLinkLocal(draft, conversationId, messageId, nodeMsgId, questionPreview)
        pushQaLinkRemote(saved)
    }

    /**
     * 判断打开某会话时是否需要静默拉取答疑关联，避免普通聊天与无资料助手产生多余后台网络请求。
     */
    suspend fun shouldRefreshConversationQaLinks(
        conversationId: String,
        assistantId: String?,
    ): Boolean = withContext(Dispatchers.IO) {
        if (syncCredentials(requireAutoSync = true) == null) return@withContext false
        if (studyDao.countQaLinksByConversation(conversationId) > 0) return@withContext true
        if (!assistantId.isNullOrBlank()) {
            studyDao.countPacksForAssistant(assistantId) > 0
        } else {
            studyDao.countAllPacks() > 0
        }
    }

    /** 进入学习相关会话时静默拉取关联并补推待同步记录，确保 Web 端创建的提问也可跳回原处。 */
    suspend fun refreshConversationQaLinks(conversationId: String) = withContext(Dispatchers.IO) {
        val (base, token) = syncCredentials(requireAutoSync = true) ?: return@withContext
        flushPendingQaSync(force = false)
        runCatching {
            val req = Request.Builder()
                .url("$base/api/sync/v2/study/qa-links?conversationId=${URLEncoder.encode(conversationId, "UTF-8")}")
                .header("Authorization", "Bearer $token")
                .get()
                .build()
            val bodyStr = okHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext
                resp.body?.string().orEmpty()
            }
            val decoded = studyJson.decodeFromString<StudyQaLinksResponseDto>(bodyStr)
            if (decoded.links.isNotEmpty()) {
                studyDao.upsertQaLinks(decoded.links.map { it.toEntity() })
            }
        }.onFailure {
            Log.w(TAG, "refreshConversationQaLinks failed for $conversationId", it)
        }
    }

    /**
     * 为即将发给上游模型的用户消息组装隐式资料上下文（不修改持久化的用户消息）。
     * - 优先按 messageId 精确匹配；若原提问经过编辑生成了新分支消息 ID，则通过 nodeMsgId 无损回退匹配。
     * - 严格按 [orderedMessageIds] 从旧到新处理：同一资料块仅在首次出现时注入完整正文，
     *   后续重复引用仅携带选中片段与定位信息；超出总预算的新引用也降级为精简形式，
     *   确保新消息追加时不改写历史前缀，稳定命中提示词缓存。
     */
    suspend fun buildPromptContextForMessages(
        conversationId: String,
        orderedMessageIds: List<String>,
        messageIdToNodeId: Map<String, String> = emptyMap(),
        singleMaxChars: Int = STUDY_CONTEXT_SINGLE_MAX_CHARS,
        totalBudgetChars: Int = STUDY_CONTEXT_TOTAL_BUDGET_CHARS,
        hardMaxChars: Int = STUDY_CONTEXT_HARD_MAX_CHARS,
    ): Map<String, String> = withContext(Dispatchers.IO) {
        if (orderedMessageIds.isEmpty()) return@withContext emptyMap()
        val links = studyDao.getQaLinksByConversation(conversationId)
        if (links.isEmpty()) return@withContext emptyMap()
        val byMsgId = links.associateBy { it.messageId }
        val byNodeId = links
            .filter { it.nodeMsgId.isNotBlank() }
            .groupBy { it.nodeMsgId }
            .mapValues { (_, list) -> list.maxBy { it.createdAt } }
        val blockCache = HashMap<String, StudyBlockEntity?>()
        val nodeCache = HashMap<String, StudyNodeEntity?>()
        val seenTargets = HashSet<String>()
        var usedChars = 0
        buildMap {
            orderedMessageIds.forEach { msgId ->
                if (usedChars >= hardMaxChars) return@forEach
                val link = byMsgId[msgId]
                    ?: messageIdToNodeId[msgId]?.let { byNodeId[it] }
                    ?: return@forEach
                val block = if (link.blockId.isNotBlank()) {
                    blockCache.getOrPut(link.blockId) { studyDao.getBlockById(link.blockId) }
                } else {
                    null
                }
                val node = if (link.nodeId.isNotBlank()) {
                    nodeCache.getOrPut(link.nodeId) { studyDao.getNodeById(link.nodeId) }
                } else {
                    null
                }
                val content = block?.contentMd?.ifBlank { block.plainText } ?: node?.summary.orEmpty()
                val titlePath = link.titlePath.ifBlank { node?.title.orEmpty() }
                val blockTitle = block?.title.orEmpty()
                val targetKey = when {
                    link.blockId.isNotBlank() -> "block:${link.blockId}"
                    link.nodeId.isNotBlank() -> "node:${link.nodeId}"
                    else -> "pack:${link.packId}"
                }
                val remainingHard = hardMaxChars - usedChars
                val ctx = when {
                    targetKey in seenTargets -> {
                        formatCompactStudyPromptContext(
                            titlePath = titlePath,
                            quoteText = link.quoteText,
                            blockTitle = blockTitle,
                            blockId = link.blockId,
                            nodeId = link.nodeId,
                            note = "同一资料块完整正文已见前文，此处仅保留本次选中片段与位置。",
                            maxChars = minOf(STUDY_CONTEXT_COMPACT_MAX_CHARS, remainingHard),
                        )
                    }

                    totalBudgetChars - usedChars >= 600 -> {
                        val fullMax = minOf(singleMaxChars, totalBudgetChars - usedChars, remainingHard)
                        seenTargets.add(targetKey)
                        formatStudyPromptContext(
                            titlePath = titlePath,
                            quoteText = link.quoteText,
                            blockTitle = blockTitle,
                            blockContent = content,
                            maxChars = fullMax,
                        )
                    }

                    else -> {
                        formatCompactStudyPromptContext(
                            titlePath = titlePath,
                            quoteText = link.quoteText,
                            blockTitle = blockTitle,
                            blockId = link.blockId,
                            nodeId = link.nodeId,
                            note = "已达单次请求资料总预算，如需完整原文可调用 study_read_block 读取。",
                            fallbackPreview = if (link.quoteText.isBlank()) content.take(320) else "",
                            maxChars = minOf(STUDY_CONTEXT_COMPACT_MAX_CHARS, remainingHard),
                        )
                    }
                }
                if (ctx.isNotBlank()) {
                    put(msgId, ctx)
                    usedChars += ctx.length
                }
            }
        }
    }

    /** 跨期检索：优先调服务端 FTS5，离线或异常自动降级本地 Room 检索（严格按助手/资料包/学科隔离）。 */
    suspend fun searchStudy(
        query: String,
        assistantId: String? = null,
        packId: String? = null,
        subject: String? = null,
    ): List<StudySearchResultDto> = withContext(Dispatchers.IO) {
        val kw = query.trim()
        val subj = subject?.trim()?.takeIf { it.isNotEmpty() }
        if (kw.isEmpty()) return@withContext emptyList()
        val creds = syncCredentials(requireAutoSync = false)
        if (creds != null) {
            val (base, token) = creds
            val remote = runCatching {
                val url = buildString {
                    append(base).append("/api/sync/v2/study/search?q=")
                        .append(URLEncoder.encode(kw, "UTF-8"))
                    if (!assistantId.isNullOrBlank()) {
                        append("&assistantId=").append(URLEncoder.encode(assistantId, "UTF-8"))
                    }
                    if (!packId.isNullOrBlank()) {
                        append("&packId=").append(URLEncoder.encode(packId, "UTF-8"))
                    }
                }
                val req = Request.Builder()
                    .url(url)
                    .header("Authorization", "Bearer $token")
                    .get()
                    .build()
                okHttpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("search failed ${resp.code}")
                    val items = studyJson.decodeFromString<StudySearchResponseDto>(resp.body?.string().orEmpty()).results
                    if (subj == null) {
                        items
                    } else {
                        items.filter {
                            it.subject.equals(subj, ignoreCase = true) ||
                                it.subject.contains(subj, ignoreCase = true)
                        }
                    }
                }
            }.getOrNull()
            if (remote != null) {
                recordRecentSearchPackIds(remote)
                return@withContext remote
            }
        }
        val blocks = studyDao.searchBlocksLocal(
            query = kw,
            assistantId = assistantId,
            packId = packId,
            subject = subj,
        )
        val packsById = studyDao.getAllPacks().associateBy { it.id }
        val nodeCache = HashMap<String, StudyNodeEntity?>()
        blocks.map { block ->
            val node = nodeCache.getOrPut(block.nodeId) { studyDao.getNodeById(block.nodeId) }
            val pack = packsById[block.packId]
            val src = block.plainText.ifBlank { block.contentMd }
            val idx = src.indexOf(kw, ignoreCase = true).coerceAtLeast(0)
            val start = (idx - 30).coerceAtLeast(0)
            val snippet = src.substring(start, (start + 120).coerceAtMost(src.length))
                .replace('\n', ' ')
            StudySearchResultDto(
                packId = block.packId,
                packTitle = pack?.title.orEmpty(),
                nodeId = block.nodeId,
                nodeTitle = node?.title.orEmpty(),
                blockId = block.id,
                subject = node?.subject.orEmpty(),
                title = block.title.ifBlank { node?.title.orEmpty() },
                snippet = snippet,
            )
        }
    }

    // ---- StudyToolDataSource 实现（供学习助手按需调用，严格校验助手边界） ----

    private fun StudyPackEntity.isAccessibleBy(assistantId: String): Boolean =
        this.assistantId.isBlank() || this.assistantId == assistantId

    private suspend fun buildNodeTitlePath(pack: StudyPackEntity, targetNode: StudyNodeEntity?): String {
        if (targetNode == null) return pack.title
        val byId = studyDao.getNodesByPack(pack.id).associateBy { it.id }
        val crumbs = buildList {
            var cur: StudyNodeEntity? = targetNode
            val guard = HashSet<String>()
            while (cur != null && guard.add(cur.id)) {
                add(cur.title)
                cur = cur.parentId.takeIf { it.isNotBlank() }?.let { byId[it] }
            }
        }.reversed()
        return (listOf(pack.title) + crumbs).filter { it.isNotBlank() }.joinToString(" · ")
    }

    override suspend fun listAccessiblePacks(assistantId: String): List<StudyPackEntity> =
        withContext(Dispatchers.IO) {
            val local = studyDao.getPacksForAssistant(assistantId)
            if (local.isNotEmpty() || !isSyncConfigured()) return@withContext local
            refreshPacks(assistantId)
            studyDao.getPacksForAssistant(assistantId)
        }

    override suspend fun getPackOutline(
        packId: String,
        assistantId: String,
    ): Pair<StudyPackEntity, List<StudyNodeEntity>>? = withContext(Dispatchers.IO) {
        var pack = studyDao.getPackById(packId)
        if (pack == null && isSyncConfigured()) {
            syncPackBundle(packId, force = false)
            pack = studyDao.getPackById(packId)
        }
        val resolvedPack = pack ?: return@withContext null
        if (!resolvedPack.isAccessibleBy(assistantId)) return@withContext null
        var nodes = studyDao.getNodesByPack(packId)
        if (nodes.isEmpty() && isSyncConfigured()) {
            syncPackBundle(packId, force = false)
            nodes = studyDao.getNodesByPack(packId)
        }
        resolvedPack to nodes
    }

    override suspend fun searchForTool(
        query: String,
        assistantId: String,
        packId: String?,
        subject: String?,
        limit: Int,
    ): List<StudySearchResultDto> =
        searchStudy(
            query = query,
            assistantId = assistantId,
            packId = packId,
            subject = subject,
        ).take(limit.coerceAtLeast(1))

    private fun recordRecentSearchPackIds(results: List<StudySearchResultDto>) {
        if (recentBlockPackIds.size > 512) recentBlockPackIds.clear()
        if (recentNodePackIds.size > 512) recentNodePackIds.clear()
        results.forEach { item ->
            if (item.packId.isNotBlank()) {
                if (item.blockId.isNotBlank()) recentBlockPackIds[item.blockId] = item.packId
                if (item.nodeId.isNotBlank()) recentNodePackIds[item.nodeId] = item.packId
            }
        }
    }

    /**
     * 按需将目标资料包同步到本地 Room：
     * - 本地已有且不属于当前助手时立即拒绝，严禁越权同步；
     * - 本地缺失、未完整缓存、修订号落后，或命中缺失触发 forceOnMiss 时拉取 bundle；
     * - 同步完成后再次校验助手隔离边界。
     */
    private suspend fun ensurePackSyncedForTool(
        packId: String?,
        assistantId: String,
        forceOnMiss: Boolean = false,
    ): StudyPackEntity? {
        val targetPackId = packId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        var local = studyDao.getPackById(targetPackId)
        if (local != null && !local.isAccessibleBy(assistantId)) return null
        val shouldSync = isSyncConfigured() && (
            local == null ||
                local.cachedRevision <= 0L ||
                local.cachedRevision < local.revision ||
                forceOnMiss
            )
        if (shouldSync) {
            syncPackBundle(targetPackId, force = forceOnMiss && local != null)
            local = studyDao.getPackById(targetPackId)
        }
        return local?.takeIf { it.isAccessibleBy(assistantId) }
    }

    override suspend fun readBlockForTool(
        blockId: String,
        assistantId: String,
        packId: String?,
    ): StudyBlockToolSnapshot? = withContext(Dispatchers.IO) {
        var block = studyDao.getBlockById(blockId)
        if (block == null) {
            val candidatePackId = packId?.trim()?.takeIf { it.isNotEmpty() } ?: recentBlockPackIds[blockId]
            if (ensurePackSyncedForTool(candidatePackId, assistantId, forceOnMiss = true) != null) {
                block = studyDao.getBlockById(blockId)
            }
        }
        val resolvedBlock = block ?: return@withContext null
        val pack = studyDao.getPackById(resolvedBlock.packId) ?: return@withContext null
        if (!pack.isAccessibleBy(assistantId)) return@withContext null
        val node = studyDao.getNodeById(resolvedBlock.nodeId)
        val assets = studyDao.getAssetsByBlock(resolvedBlock.id)
        StudyBlockToolSnapshot(
            pack = pack,
            node = node,
            titlePath = buildNodeTitlePath(pack, node),
            block = resolvedBlock,
            assets = assets,
        )
    }

    override suspend fun readNodeForTool(
        nodeId: String,
        assistantId: String,
        packId: String?,
    ): StudyNodeToolSnapshot? = withContext(Dispatchers.IO) {
        var node = studyDao.getNodeById(nodeId)
        if (node == null) {
            val candidatePackId = packId?.trim()?.takeIf { it.isNotEmpty() } ?: recentNodePackIds[nodeId]
            if (ensurePackSyncedForTool(candidatePackId, assistantId, forceOnMiss = true) != null) {
                node = studyDao.getNodeById(nodeId)
            }
        }
        val resolvedNode = node ?: return@withContext null
        val pack = studyDao.getPackById(resolvedNode.packId) ?: return@withContext null
        if (!pack.isAccessibleBy(assistantId)) return@withContext null
        StudyNodeToolSnapshot(
            pack = pack,
            node = resolvedNode,
            titlePath = buildNodeTitlePath(pack, resolvedNode),
            blocks = studyDao.getBlocksByNode(resolvedNode.id),
            assets = studyDao.getAssetsByNode(resolvedNode.id),
        )
    }

    override suspend fun getQaHistoryForTool(
        assistantId: String,
        packId: String?,
        nodeId: String?,
        blockId: String?,
        limit: Int,
    ): List<StudyQaLinkEntity> = withContext(Dispatchers.IO) {
        val safeLimit = limit.coerceIn(1, 25)
        when {
            !blockId.isNullOrBlank() -> {
                var block = studyDao.getBlockById(blockId)
                if (block == null) {
                    val candidate = packId?.trim()?.takeIf { it.isNotEmpty() } ?: recentBlockPackIds[blockId]
                    if (ensurePackSyncedForTool(candidate, assistantId, forceOnMiss = true) != null) {
                        block = studyDao.getBlockById(blockId)
                    }
                }
                val resolvedBlock = block ?: return@withContext emptyList()
                val pack = studyDao.getPackById(resolvedBlock.packId) ?: return@withContext emptyList()
                if (!pack.isAccessibleBy(assistantId)) return@withContext emptyList()
                studyDao.getQaLinksByBlock(blockId, safeLimit)
            }

            !nodeId.isNullOrBlank() -> {
                var node = studyDao.getNodeById(nodeId)
                if (node == null) {
                    val candidate = packId?.trim()?.takeIf { it.isNotEmpty() } ?: recentNodePackIds[nodeId]
                    if (ensurePackSyncedForTool(candidate, assistantId, forceOnMiss = true) != null) {
                        node = studyDao.getNodeById(nodeId)
                    }
                }
                val resolvedNode = node ?: return@withContext emptyList()
                val pack = studyDao.getPackById(resolvedNode.packId) ?: return@withContext emptyList()
                if (!pack.isAccessibleBy(assistantId)) return@withContext emptyList()
                studyDao.getQaLinksByNode(nodeId, safeLimit)
            }

            !packId.isNullOrBlank() -> {
                val pack = ensurePackSyncedForTool(packId, assistantId, forceOnMiss = false)
                    ?: return@withContext emptyList()
                studyDao.getQaLinksByPack(pack.id, safeLimit)
            }

            else -> studyDao.getRecentQaLinksForAssistant(assistantId, safeLimit)
        }
    }

    override suspend fun getSourceAssetsForTool(
        assistantId: String,
        assetId: String?,
        blockId: String?,
        nodeId: String?,
        packId: String?,
        relation: String?,
    ): List<StudyBlockAssetEntity> = withContext(Dispatchers.IO) {
        val raw = when {
            !assetId.isNullOrBlank() -> {
                var asset = studyDao.getAssetByAssetId(assetId)
                if (asset == null && !packId.isNullOrBlank()) {
                    if (ensurePackSyncedForTool(packId, assistantId, forceOnMiss = true) != null) {
                        asset = studyDao.getAssetByAssetId(assetId)
                    }
                }
                val resolvedAsset = asset ?: return@withContext emptyList()
                val pack = studyDao.getPackById(resolvedAsset.packId) ?: return@withContext emptyList()
                if (!pack.isAccessibleBy(assistantId)) return@withContext emptyList()
                listOf(resolvedAsset)
            }

            !blockId.isNullOrBlank() -> {
                var block = studyDao.getBlockById(blockId)
                if (block == null) {
                    val candidate = packId?.trim()?.takeIf { it.isNotEmpty() } ?: recentBlockPackIds[blockId]
                    if (ensurePackSyncedForTool(candidate, assistantId, forceOnMiss = true) != null) {
                        block = studyDao.getBlockById(blockId)
                    }
                }
                val resolvedBlock = block ?: return@withContext emptyList()
                val pack = studyDao.getPackById(resolvedBlock.packId) ?: return@withContext emptyList()
                if (!pack.isAccessibleBy(assistantId)) return@withContext emptyList()
                studyDao.getAssetsByBlock(blockId)
            }

            !nodeId.isNullOrBlank() -> {
                var node = studyDao.getNodeById(nodeId)
                if (node == null) {
                    val candidate = packId?.trim()?.takeIf { it.isNotEmpty() } ?: recentNodePackIds[nodeId]
                    if (ensurePackSyncedForTool(candidate, assistantId, forceOnMiss = true) != null) {
                        node = studyDao.getNodeById(nodeId)
                    }
                }
                val resolvedNode = node ?: return@withContext emptyList()
                val pack = studyDao.getPackById(resolvedNode.packId) ?: return@withContext emptyList()
                if (!pack.isAccessibleBy(assistantId)) return@withContext emptyList()
                studyDao.getAssetsByNode(nodeId)
            }

            !packId.isNullOrBlank() -> {
                val pack = ensurePackSyncedForTool(packId, assistantId, forceOnMiss = false)
                    ?: return@withContext emptyList()
                studyDao.getAssetsByPack(pack.id)
            }

            else -> emptyList()
        }
        if (relation.isNullOrBlank()) raw else raw.filter { it.relation == relation }
    }

    override suspend fun resolveAssetFileForTool(asset: StudyBlockAssetEntity): File? =
        ensureAssetLocalFile(asset)

    private fun StudyPackDto.toEntity(cachedRevision: Long): StudyPackEntity = StudyPackEntity(
        id = id,
        assistantId = assistantId,
        title = title,
        subtitle = subtitle,
        periodStart = periodStart,
        periodEnd = periodEnd,
        subjectsJson = studyJson.encodeToString(subjects),
        tagsJson = studyJson.encodeToString(tags),
        defaultConversationId = defaultConversationId,
        subjectConversationsJson = studyJson.encodeToString(subjectConversations),
        revision = revision,
        nodeCount = nodeCount,
        qaCount = qaCount,
        assetCount = assetCount,
        updatedAt = updatedAt,
        cachedRevision = cachedRevision,
    )

    private fun StudyNodeDto.toEntity(): StudyNodeEntity = StudyNodeEntity(
        id = id,
        packId = packId,
        parentId = parentId,
        nodeType = nodeType,
        subject = subject,
        title = title,
        subtitle = subtitle,
        summary = summary,
        sortOrder = sortOrder,
        depth = depth,
        metaJson = studyJson.encodeToString(meta),
        updatedAt = updatedAt,
    )

    private fun StudyBlockDto.toEntity(): StudyBlockEntity = StudyBlockEntity(
        id = id,
        packId = packId,
        nodeId = nodeId,
        blockType = blockType,
        title = title,
        contentMd = contentMd,
        plainText = plainText,
        sortOrder = sortOrder,
        metaJson = studyJson.encodeToString(meta),
        updatedAt = updatedAt,
    )

    private fun StudyBlockAssetDto.toEntity(): StudyBlockAssetEntity = StudyBlockAssetEntity(
        id = id,
        packId = packId,
        nodeId = nodeId,
        blockId = blockId,
        assetId = assetId,
        sha256 = sha256,
        relPath = relPath,
        assetKind = assetKind,
        mimeType = mimeType,
        width = width,
        height = height,
        relation = relation,
        caption = caption,
        humanLoc = humanLoc,
        sortOrder = sortOrder,
    )

    private fun StudyQaLinkDto.toEntity(): StudyQaLinkEntity = StudyQaLinkEntity(
        id = id,
        packId = packId,
        nodeId = nodeId,
        blockId = blockId,
        conversationId = conversationId,
        messageId = messageId,
        nodeMsgId = nodeMsgId,
        quoteText = quoteText,
        titlePath = titlePath,
        questionPreview = questionPreview,
        createdAt = createdAt,
        syncState = StudyQaLinkEntity.SYNC_SYNCED,
    )
}
