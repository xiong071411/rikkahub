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
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.db.dao.ConversationDAO
import me.rerere.rikkahub.data.db.dao.StudyDAO
import me.rerere.rikkahub.data.db.entity.StudyBlockAssetEntity
import me.rerere.rikkahub.data.db.entity.StudyBlockEntity
import me.rerere.rikkahub.data.db.entity.StudyNodeEntity
import me.rerere.rikkahub.data.db.entity.StudyPackEntity
import me.rerere.rikkahub.data.db.entity.StudyQaLinkEntity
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
) {
    private val studyJson = Json(json) {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val assetMutexes = ConcurrentHashMap<String, Mutex>()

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

    private fun syncCredentials(): Pair<String, String>? {
        val cfg = settingsStore.settingsFlow.value.syncServerConfig
        if (!cfg.isSyncEndpointConfigured) return null
        val base = cfg.serverUrl.trim().trimEnd('/')
        val token = cfg.authToken.trim()
        return base to token
    }

    fun isSyncConfigured(): Boolean = syncCredentials() != null

    /** 拉取远端资料包列表并保留本地已有 cachedRevision。 */
    suspend fun refreshPacks(assistantId: String? = null): Result<List<StudyPackEntity>> = withContext(Dispatchers.IO) {
        val (base, token) = syncCredentials()
            ?: return@withContext Result.success(studyDao.getAllPacks())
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
                    studyDao.deletePackById(removedId)
                }
            }
            merged
        }.onFailure {
            Log.w(TAG, "refreshPacks failed", it)
        }
    }

    /** 若远端修订号更高或强制刷新，拉取整期大纲/块/图索引并原子写入 Room。 */
    suspend fun syncPackBundle(packId: String, force: Boolean = false): Result<Unit> = withContext(Dispatchers.IO) {
        val (base, token) = syncCredentials() ?: return@withContext Result.success(Unit)
        val local = studyDao.getPackById(packId)
        if (!force && local != null && local.cachedRevision >= local.revision && local.cachedRevision > 0L) {
            return@withContext Result.success(Unit)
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
        val (base, token) = syncCredentials() ?: return@withContext
        runCatching {
            val req = Request.Builder()
                .url("$base/api/sync/v2/study/qa-links?conversationId=${URLEncoder.encode(conversationId, "UTF-8")}")
                .header("Authorization", "Bearer $token")
                .delete()
                .build()
            okHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Log.w(TAG, "cleanupForDeletedConversation remote returned ${resp.code}")
                }
            }
        }.onFailure {
            Log.w(TAG, "cleanupForDeletedConversation remote push failed", it)
        }
    }

    /**
     * 解析本期的专属答疑会话 ID（拍板 1.A）：优先复用学科/整期绑定会话，若原会话已删除则自动新建。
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
        val existing = subject.trim().takeIf { it.isNotEmpty() }?.let { subjectMap[it] }
            ?.takeIf { it.isNotBlank() }
            ?: pack.defaultConversationId.takeIf { it.isNotBlank() }
        if (existing != null && (conversationDao?.existsById(existing) != false)) {
            existing to false
        } else {
            Uuid.random().toString() to true
        }
    }

    /** 记录一条答疑标记：先写本地保证即时可见，再异步同步至服务端并绑定默认答疑会话。 */
    suspend fun recordQaLink(
        draft: StudyAskDraft,
        conversationId: String,
        messageId: String,
        nodeMsgId: String,
        questionPreview: String,
    ) = withContext(Dispatchers.IO) {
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
        )
        studyDao.upsertQaLink(localEntity)

        // 本地立即更新默认答疑会话绑定，保证同一次离线/连续提问仍复用同一会话
        studyDao.getPackById(draft.packId)?.let { pack ->
            val subjectMap = runCatching {
                studyJson.decodeFromString<Map<String, String>>(pack.subjectConversationsJson)
            }.getOrDefault(emptyMap()).toMutableMap()
            val subj = draft.subject.trim()
            if (subj.isNotEmpty() && subjectMap[subj].isNullOrBlank()) {
                subjectMap[subj] = conversationId
            }
            val nextDefault = pack.defaultConversationId.ifBlank { conversationId }
            studyDao.upsertPack(
                pack.copy(
                    defaultConversationId = nextDefault,
                    subjectConversationsJson = studyJson.encodeToString(subjectMap),
                    qaCount = pack.qaCount + 1,
                )
            )
        }

        val (base, token) = syncCredentials() ?: return@withContext
        runCatching {
            val reqDto = StudyQaLinkCreateRequestDto(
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
                bindDefaultConversation = true,
                subject = draft.subject,
            )
            val body = studyJson.encodeToString(reqDto).toRequestBody(JSON_MEDIA_TYPE)
            val req = Request.Builder()
                .url("$base/api/sync/v2/study/qa-links")
                .header("Authorization", "Bearer $token")
                .post(body)
                .build()
            okHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Log.w(TAG, "recordQaLink upload returned ${resp.code}")
                }
            }
        }.onFailure {
            Log.w(TAG, "recordQaLink remote push failed", it)
        }
    }

    /** 进入会话时静默拉取与该会话关联的资料引用，确保 Web 端创建的提问也可在手机/手表跳回原处。 */
    suspend fun refreshConversationQaLinks(conversationId: String) = withContext(Dispatchers.IO) {
        val (base, token) = syncCredentials() ?: return@withContext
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

    /** 为即将发给上游模型的用户消息组装隐式资料上下文（不修改持久化的用户消息）。 */
    suspend fun buildPromptContextForMessages(
        conversationId: String,
        messageIds: Set<String>,
    ): Map<String, String> = withContext(Dispatchers.IO) {
        if (messageIds.isEmpty()) return@withContext emptyMap()
        val links = studyDao.getQaLinksByConversation(conversationId)
            .filter { it.messageId in messageIds }
        if (links.isEmpty()) return@withContext emptyMap()
        buildMap {
            links.forEach { link ->
                val block = if (link.blockId.isNotBlank()) studyDao.getBlockById(link.blockId) else null
                val node = studyDao.getNodeById(link.nodeId)
                val content = block?.contentMd?.ifBlank { block.plainText } ?: node?.summary.orEmpty()
                val ctx = formatStudyPromptContext(
                    titlePath = link.titlePath.ifBlank { node?.title.orEmpty() },
                    quoteText = link.quoteText,
                    blockTitle = block?.title.orEmpty(),
                    blockContent = content,
                )
                put(link.messageId, ctx)
            }
        }
    }

    /** 跨期检索：优先调服务端 FTS5，离线或异常自动降级本地 Room 检索。 */
    suspend fun searchStudy(
        query: String,
        assistantId: String? = null,
        packId: String? = null,
    ): List<StudySearchResultDto> = withContext(Dispatchers.IO) {
        val kw = query.trim()
        if (kw.isEmpty()) return@withContext emptyList()
        val creds = syncCredentials()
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
                    studyJson.decodeFromString<StudySearchResponseDto>(resp.body?.string().orEmpty()).results
                }
            }.getOrNull()
            if (remote != null) return@withContext remote
        }
        val blocks = studyDao.searchBlocksLocal(kw)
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
    )
}
