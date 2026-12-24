package me.rerere.rikkahub.data.sync.engine

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import me.rerere.ai.provider.ProviderSetting
import me.rerere.asr.ASRProviderSetting
import me.rerere.mediagen.provider.MediaGenerationProviderSetting
import me.rerere.rikkahub.data.ai.mcp.McpServerConfig
import me.rerere.rikkahub.data.datastore.AttachmentDownloadPolicy
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.SyncServerConfig
import me.rerere.rikkahub.data.db.AppDatabase
import me.rerere.rikkahub.data.db.dao.ConversationDAO
import me.rerere.rikkahub.data.db.dao.FavoriteDAO
import me.rerere.rikkahub.data.db.dao.FolderDAO
import me.rerere.rikkahub.data.db.dao.MediaCreationDAO
import me.rerere.rikkahub.data.db.dao.MessageNodeDAO
import me.rerere.rikkahub.data.db.dao.SyncV2Dao
import me.rerere.rikkahub.data.db.entity.FolderEntity
import me.rerere.rikkahub.data.db.entity.SyncConflictEntity
import me.rerere.rikkahub.data.db.entity.SyncEntityStateEntity
import me.rerere.rikkahub.data.db.entity.SyncFileQueueEntity
import me.rerere.rikkahub.data.db.entity.SyncInboxPendingEntity
import me.rerere.rikkahub.data.db.entity.SyncMetaEntity
import me.rerere.rikkahub.data.db.entity.SyncOutboxEntity
import me.rerere.rikkahub.data.files.FileFolders
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.Lorebook
import me.rerere.rikkahub.data.model.PromptInjection
import me.rerere.rikkahub.data.model.QuickMessage
import me.rerere.rikkahub.data.model.Tag
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.data.repository.FolderRepository
import me.rerere.rikkahub.data.repository.MemoryRepository
import me.rerere.rikkahub.data.sync.v2.AttachmentPathNormalizer
import me.rerere.rikkahub.data.sync.v2.AttachmentPathNormalizer.toLocalizedAttachmentPaths
import me.rerere.rikkahub.data.sync.v2.AttachmentPathNormalizer.toPortableAttachmentPaths
import me.rerere.rikkahub.data.sync.v2.CanonicalSyncHash
import me.rerere.rikkahub.data.sync.v2.ExtendedSyncTypes
import me.rerere.rikkahub.data.sync.v2.FavoriteSyncV2Payload
import me.rerere.rikkahub.data.sync.v2.FolderSyncV2Payload
import me.rerere.rikkahub.data.sync.v2.MediaNodeSyncV2Payload
import me.rerere.rikkahub.data.sync.v2.MediaRecordSyncV2Payload
import me.rerere.rikkahub.data.sync.v2.MediaSessionSyncV2Payload
import me.rerere.rikkahub.data.sync.v2.MemorySyncPayload
import me.rerere.rikkahub.data.sync.v2.RemoteSyncApplyContext
import me.rerere.rikkahub.data.sync.v2.SyncCoverage
import me.rerere.rikkahub.data.sync.v2.SyncCoverageStore
import me.rerere.rikkahub.data.sync.v2.SyncLocalFastCache
import me.rerere.rikkahub.data.sync.v2.SyncMutationRecorder
import me.rerere.rikkahub.data.sync.v2.SyncSettingsContract
import me.rerere.rikkahub.diagnostics.PerformanceTrace
import me.rerere.rikkahub.diagnostics.SyncStage
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.ui.theme.CustomTheme
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.search.SearchServiceOptions
import me.rerere.tts.provider.TTSProviderSetting
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap
import kotlin.uuid.Uuid

private const val TAG = "IncrementalSyncEngine"
private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

private const val META_SERVER_ID = "server_id"
private const val META_CURSOR = "cursor"
private const val META_CLIENT_DEVICE_ID = "client_device_id"
private const val META_V2_RECONCILED = "v2_reconciled"
private const val META_COVERAGE = "sync_coverage_version"
private const val META_DIRTY_TRACKER_SEEDED = "dirty_tracker_v1"
private const val META_ATTACHMENT_BASELINE_SCANNED = "attachment_baseline_scanned"
private const val META_CONVERSATION_REPAIR_VERSION = "conversation_sync_repair_version"
private const val CONVERSATION_REPAIR_VERSION = "1"

private const val PULL_PAGE_LIMIT = 200
private const val PUSH_BATCH_LIMIT = 150
private const val FILE_CHECK_BATCH_LIMIT = 500
private const val RECENT_ATTACHMENT_WINDOW_MS = 7L * 24L * 60L * 60L * 1000L
private val PERMANENT_ATTACHMENT_DIRS = setOf("avatar", "fonts", "skills")

// ==================== Sync V2 传输 DTO ====================

/** 单查询聚合的同步状态摘要（冲突数、待传附件数、待推队列数、当前修订号）。 */
data class SyncDashboardSnapshot(
    val unresolvedConflictCount: Int = 0,
    val pendingFileCount: Int = 0,
    val outboxCount: Int = 0,
    val currentRevision: Long = 0L,
)

@Serializable
data class SyncV2InfoResponseDto(
    val protocol_version: Int = 2,
    val supported_entity_types: List<String> = emptyList(),
    val server_id: String = "",
    val current_revision: Long = 0L,
    val server_time: Long = 0L,
    val unresolved_conflicts: Int = 0,
    val supports_auto_merge: Boolean = false,
    val supports_events_stream: Boolean = false,
    val supports_server_memory_consolidation: Boolean = false,
    val supports_file_meta: Boolean = false,
)

@Serializable
data class SyncV2PullRequestDto(
    val device_id: String,
    val device_name: String,
    val server_id: String = "",
    val cursor: Long = 0L,
    val upper_bound_revision: Long? = null,
    val limit: Int = PULL_PAGE_LIMIT,
)

@Serializable
data class SyncV2ChangeItemDto(
    val revision: Long,
    val entity_type: String,
    val entity_id: String,
    val operation: String,
    val payload: String = "",
    val content_hash: String = "",
    val updated_at: Long = 0L,
)

@Serializable
data class SyncV2PullResponseDto(
    val server_id: String = "",
    val current_revision: Long = 0L,
    val upper_bound_revision: Long = 0L,
    val next_cursor: Long = 0L,
    val has_more: Boolean = false,
    val reset_required: Boolean = false,
    val server_time: Long = 0L,
    val changes: List<SyncV2ChangeItemDto> = emptyList(),
)

@Serializable
data class SyncV2MutationItemDto(
    val mutation_id: String,
    val entity_type: String,
    val entity_id: String,
    val operation: String,
    val base_revision: Long = 0L,
    val payload: String = "",
    val content_hash: String = "",
)

@Serializable
data class SyncV2PushRequestDto(
    val device_id: String,
    val device_name: String,
    val server_id: String = "",
    val auto_merge: Boolean = false,
    val mutations: List<SyncV2MutationItemDto> = emptyList(),
)

@Serializable
data class SyncV2MutationResultDto(
    val mutation_id: String,
    val entity_type: String,
    val entity_id: String,
    val status: String,
    val revision: Long = 0L,
    val conflict_id: String? = null,
    val server_operation: String? = null,
    val server_payload: String? = null,
    val server_hash: String? = null,
    val message: String? = null,
)

@Serializable
data class SyncV2PushResponseDto(
    val server_id: String = "",
    val current_revision: Long = 0L,
    val server_time: Long = 0L,
    val reset_required: Boolean = false,
    val results: List<SyncV2MutationResultDto> = emptyList(),
)

@Serializable
data class AiPreferencesSyncDto(
    val favoriteModels: List<String> = emptyList(),
    val chatModelId: String = "",
    val fastModelId: String = "",
    val enableAutoTitle: Boolean = true,
    val titlePrompt: String = "",
    val translatePrompt: String = "",
    val translateTargetLanguage: String = "zh-CN",
    val enableSuggestion: Boolean = true,
    val suggestionPrompt: String = "",
    val ocrPrompt: String = "",
    val defaultTTSPlaybackSpeed: Float = 1.0f,
)

@Serializable
data class FileCheckItemDto(
    val path: String,
    val hash: String = "",
    val size: Long = 0L,
)

@Serializable
data class FilesCheckRequestDto(
    val files: List<FileCheckItemDto>,
)

@Serializable
data class FilesCheckResponseDto(
    val missing_paths: List<String> = emptyList(),
)

@Serializable
data class FilesMetaRequestDto(
    val paths: List<String>,
)

@Serializable
data class FileMetaItemDto(
    val exists: Boolean = false,
    val size: Long = 0L,
    val sha256: String = "",
    val updated_at: Long = 0L,
)

@Serializable
data class FilesMetaResponseDto(
    val files: Map<String, FileMetaItemDto> = emptyMap(),
)

data class LocalAttachmentCleanupResult(
    val deletedFiles: Int,
    val freedBytes: Long,
    val skippedUnverified: Int,
)

enum class OnDemandDownloadResult {
    DOWNLOADED,
    ALREADY_EXISTS,
    NOT_FOUND,
}

data class SyncSummary(
    val pulledConversations: Int,
    val pushedConversations: Int,
    val syncedAssistants: Int,
    val syncedProviders: Int,
    val syncedFiles: Int,
    val conflictsDetected: Int = 0,
    val mergedCount: Int = 0,
    val skippedOldFiles: Int = 0,
    val deferredOnDemandFiles: Int = 0,
    val currentRevision: Long = 0L,
    val serverTimestamp: Long,
    val warnings: List<String> = emptyList(),
) {
    fun toToastMessage(): String {
        if (warnings.isNotEmpty()) {
            return "其他数据已同步，${warnings.size} 个工作区需要处理，请查看页面提示"
        }
        val mergeSuffix = if (mergedCount > 0) "，自动合并 $mergedCount 项" else ""
        val conflictSuffix = if (conflictsDetected > 0) {
            "，保护冲突 $conflictsDetected 项"
        } else {
            ""
        }
        return "同步完成 (Rev #$currentRevision)：拉取 $pulledConversations 条、推送 $pushedConversations 条$mergeSuffix$conflictSuffix"
    }
}

/**
 * 会话与文件夹同步本地访问桥接接口。
 * 生产环境默认委托给 `ChatService`（`ConversationSession` 单一事实源）与 Repository；
 * JVM 单元测试可直接注入内存实现而无需启动 Android `Service` 或 Robolectric。
 */
interface SyncConversationBridge {
    fun isConversationBusyForSync(convId: Uuid): Boolean
    suspend fun getAllConversationIds(): List<String>
    suspend fun loadConversation(convId: Uuid): Conversation?
    suspend fun applyRemoteSyncedConversation(conversation: Conversation)
    suspend fun applyRemoteDeletedConversation(convId: Uuid)
    suspend fun insertForkedConversation(conversation: Conversation)
    suspend fun deleteFolder(folderId: Uuid)
    suspend fun purgeLegacyTombstones(olderThanMs: Long)
}

private class DefaultSyncConversationBridge(
    private val conversationRepository: ConversationRepository,
    private val folderRepository: FolderRepository,
    private val conversationDAO: ConversationDAO,
    private val syncTombstoneManager: SyncTombstoneManager,
    private val lazyChatService: Lazy<ChatService>?,
) : SyncConversationBridge {
    override fun isConversationBusyForSync(convId: Uuid): Boolean =
        lazyChatService?.value?.isConversationBusyForSync(convId) == true

    override suspend fun getAllConversationIds(): List<String> =
        conversationDAO.getAllIds()

    override suspend fun loadConversation(convId: Uuid): Conversation? =
        lazyChatService?.value?.getConversation(convId) ?: conversationRepository.getConversationById(convId)

    override suspend fun applyRemoteSyncedConversation(conversation: Conversation) {
        val chatService = lazyChatService?.value
        if (chatService != null) {
            chatService.applyRemoteSyncedConversation(conversation)
        } else {
            if (conversationDAO.existsById(conversation.id.toString())) {
                conversationRepository.updateConversation(conversation)
            } else {
                conversationRepository.insertConversation(conversation)
            }
        }
    }

    override suspend fun applyRemoteDeletedConversation(convId: Uuid) {
        val chatService = lazyChatService?.value
        if (chatService != null) {
            chatService.applyRemoteDeletedConversation(convId)
        } else {
            conversationRepository.getConversationById(convId)?.let {
                conversationRepository.deleteConversation(it)
            }
        }
    }

    override suspend fun insertForkedConversation(conversation: Conversation) {
        conversationRepository.insertConversation(conversation)
    }

    override suspend fun deleteFolder(folderId: Uuid) {
        val chatService = lazyChatService?.value
        if (chatService != null) {
            chatService.deleteFolder(folderId)
        } else {
            folderRepository.deleteFolder(folderId)
        }
    }

    override suspend fun purgeLegacyTombstones(olderThanMs: Long) {
        syncTombstoneManager.purgeOlderThan(olderThanMs)
    }
}

/**
 * Sync V2 全量业务实体修订增量同步引擎（防丢消息、双副本冲突保护、无损生图同步、低功耗串行版）：
 *
 * 1. 基于服务端单调递增 `revision` + `upper_bound_revision` 快照分页拉取，彻底消除设备时钟漂移与同毫秒漏同步。
 * 2. 本地变更通过 `sync_outbox` + `sync_entity_state` 跟踪乐观并发基线 `base_revision`；
 *    遇到多端并发修改同一实体时，绝不静默丢弃任一端内容，双副本落入 `sync_conflicts` 供冲突中心一键恢复或分叉为新会话。
 * 3. 会话写入与删除严格通过 `ChatService`（`ConversationSession` 单一事实源）执行；若目标会话正在流式生成，
 *    远端更新自动暂存至 `sync_inbox_pending`，生成结束后再无感合并。
 * 4. 覆盖全量 9 类实体：`conversation`、`folder`、`assistant`、`provider`、`favorite`、
 *    `media_session`、`media_node`、`media_record`、`extra_setting`，配合 `@Upsert` 彻底修复生图历史误清空问题。
 * 5. 附件采用 `.tmp` 临时文件 + `fd.sync()` + SHA-256 校验 + 原子重命名，失败进入 `sync_file_queue` 断点续传，不阻塞文本同步。
 */
class IncrementalSyncEngine(
    private val localFilesDir: File,
    private val database: AppDatabase?,
    private val syncV2Dao: SyncV2Dao,
    private val syncMutationRecorder: SyncMutationRecorder,
    private val settingsStore: SettingsStore,
    private val memoryRepository: MemoryRepository,
    private val conversationBridge: SyncConversationBridge,
    private val folderDAO: FolderDAO,
    private val favoriteDAO: FavoriteDAO,
    private val mediaCreationDAO: MediaCreationDAO,
    private val okHttpClient: OkHttpClient,
    private val pullPageLimit: Int = PULL_PAGE_LIMIT,
    private val json: Json = JsonInstant,
    private val coverage: SyncCoverage? = null,
    private val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    constructor(
        context: Context,
        database: AppDatabase,
        syncV2Dao: SyncV2Dao,
        syncMutationRecorder: SyncMutationRecorder,
        settingsStore: SettingsStore,
        memoryRepository: MemoryRepository,
        conversationRepository: ConversationRepository,
        folderRepository: FolderRepository,
        conversationDAO: ConversationDAO,
        folderDAO: FolderDAO,
        @Suppress("UNUSED_PARAMETER") messageNodeDAO: MessageNodeDAO,
        favoriteDAO: FavoriteDAO,
        mediaCreationDAO: MediaCreationDAO,
        syncTombstoneManager: SyncTombstoneManager,
        okHttpClient: OkHttpClient,
        lazyChatService: Lazy<ChatService>? = null,
        json: Json = JsonInstant,
        sshPool: me.rerere.workspace.ssh.SshConnectionPool? = null,
        appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    ) : this(
        localFilesDir = context.filesDir,
        database = database,
        syncV2Dao = syncV2Dao,
        syncMutationRecorder = syncMutationRecorder,
        settingsStore = settingsStore,
        memoryRepository = memoryRepository,
        conversationBridge = DefaultSyncConversationBridge(
            conversationRepository = conversationRepository,
            folderRepository = folderRepository,
            conversationDAO = conversationDAO,
            syncTombstoneManager = syncTombstoneManager,
            lazyChatService = lazyChatService,
        ),
        folderDAO = folderDAO,
        favoriteDAO = favoriteDAO,
        mediaCreationDAO = mediaCreationDAO,
        okHttpClient = okHttpClient,
        pullPageLimit = PULL_PAGE_LIMIT,
        json = json,
        coverage = SyncCoverageStore(context, database, sshPool),
        appScope = appScope,
    )

    private val syncMutex = Mutex()
    private val backgroundJobLock = Any()
    private val fastCache = SyncLocalFastCache(database)
    // 按内容路径复用前台和同步队列的下载，避免为每个历史附件永久持有锁。
    private val downloadLocks = Array(64) { Mutex() }
    private val activeDownloadTempFiles = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    private var activeBackgroundJob: Deferred<Result<SyncSummary>>? = null

    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

    private val _syncStatusMessage = MutableStateFlow("")
    val syncStatusMessage: StateFlow<String> = _syncStatusMessage.asStateFlow()

    private val _syncErrorMessage = MutableStateFlow<String?>(null)
    val syncErrorMessage: StateFlow<String?> = _syncErrorMessage.asStateFlow()

    private val _syncWarnings = MutableStateFlow<List<String>>(emptyList())
    val syncWarnings: StateFlow<List<String>> = _syncWarnings.asStateFlow()

    private val _serverSupportsEvents = MutableStateFlow(false)
    val serverSupportsEvents: StateFlow<Boolean> = _serverSupportsEvents.asStateFlow()

    private val _serverSupportsMemoryConsolidation = MutableStateFlow<Boolean?>(null)
    val serverSupportsMemoryConsolidation: StateFlow<Boolean?> = _serverSupportsMemoryConsolidation.asStateFlow()

    // 纯内存态计数快照（仅在同步结束或冲突处理后更新，供顶栏状态指示器零 SQLite 订阅，保护 32 位手表）
    private val _unresolvedConflictCount = MutableStateFlow(0)
    val unresolvedConflictCount: StateFlow<Int> = _unresolvedConflictCount.asStateFlow()

    private val _pendingFileCount = MutableStateFlow(0)
    val pendingFileCount: StateFlow<Int> = _pendingFileCount.asStateFlow()

    suspend fun getClientDeviceId(config: SyncServerConfig): String = getOrCreateClientDeviceId(config)

    suspend fun getCurrentCursor(): Long = syncV2Dao.getMetaValue(META_CURSOR)?.toLongOrNull() ?: 0L

    suspend fun resetAttachmentBaselineScan() {
        syncV2Dao.upsertMeta(SyncMetaEntity(META_ATTACHMENT_BASELINE_SCANNED, "0"))
    }

    private val defaultDeviceName: String by lazy {
        val mfr = runCatching { Build.MANUFACTURER }.getOrNull().orEmpty()
        val mdl = runCatching { Build.MODEL }.getOrNull().orEmpty()
        "$mfr $mdl".trim().ifEmpty { "Android Device" }
    }

    private suspend fun <R> runInTransaction(block: suspend () -> R): R {
        return if (database != null) {
            database.withTransaction { block() }
        } else {
            block()
        }
    }

    private fun logWarn(msg: String, tr: Throwable? = null) {
        runCatching {
            if (tr != null) Log.w(TAG, msg, tr) else Log.w(TAG, msg)
        }
    }

    // Push 时遵循外键拓扑顺序，保证 media_session 先于 media_node、media_node 先于 media_record 到达服务端
    private val entityPushPriority: Map<String, Int> = mapOf(
        "workspace" to 0, "skill_bundle" to 1, "file_asset" to 1,
        "ui_preference" to 4, "translation_history" to 20, "usage_record" to 20,
        "gen_media" to 20, "managed_file" to 20, "memory_progress" to 30,
        "folder" to 1,
        "assistant" to 2,
        "provider" to 3,
        "extra_setting" to 4,
        "memory_file" to 5,
        "conversation" to 5,
        "favorite" to 6,
        "media_session" to 7,
        "media_node" to 8,
        "media_record" to 9,
    )

    // ---- 响应式状态查询（供 SyncTab 与设置页单连接低开销订阅） ----

    fun observeDashboardStats(): Flow<SyncDashboardSnapshot> =
        syncV2Dao.observeDashboardStats(META_CURSOR).map { row ->
            SyncDashboardSnapshot(
                unresolvedConflictCount = row.unresolvedConflictCount,
                pendingFileCount = row.pendingFileCount,
                outboxCount = row.outboxCount,
                currentRevision = row.currentRevisionRaw?.toLongOrNull() ?: 0L,
            )
        }

    fun observeUnresolvedConflicts(): Flow<List<SyncConflictEntity>> =
        syncV2Dao.observeUnresolvedConflicts()

    fun observeUnresolvedConflictCount(): Flow<Int> =
        syncV2Dao.observeUnresolvedConflictCount()

    fun observePendingFileCount(): Flow<Int> =
        syncV2Dao.observePendingFileCount()

    fun observeOutboxCount(): Flow<Int> =
        syncV2Dao.observeOutboxCount()

    internal fun cloudApi() = CloudApi(okHttpClient, settingsStore, syncV2Dao)

    fun observeCurrentRevision(): Flow<Long> =
        syncV2Dao.observeMetaValue(META_CURSOR).map { it?.toLongOrNull() ?: 0L }

    private fun buildUrl(baseUrl: String, path: String): String =
        baseUrl.trim().trimEnd('/') + "/" + path.trimStart('/')

    private suspend fun getOrCreateClientDeviceId(config: SyncServerConfig): String {
        if (config.deviceName.isNotBlank()) return config.deviceName.trim()
        val stored = syncV2Dao.getMetaValue(META_CLIENT_DEVICE_ID)
        if (!stored.isNullOrBlank()) return stored
        val rawModel = runCatching { Build.MODEL }.getOrNull() ?: "Android"
        val modelPrefix = rawModel.replace(Regex("[^A-Za-z0-9_-]"), "_").ifBlank { "Android" }
        val generated = "${modelPrefix}_${Uuid.random().toString().take(8)}"
        syncV2Dao.upsertMeta(SyncMetaEntity(META_CLIENT_DEVICE_ID, generated))
        return generated
    }

    private fun resolveDeviceName(config: SyncServerConfig): String =
        config.deviceName.trim().ifEmpty { defaultDeviceName }

    private fun validateConfigOrThrow(config: SyncServerConfig): Pair<String, String> {
        val baseUrl = config.serverUrl.trim().trimEnd('/')
        require(baseUrl.isNotBlank()) { "同步服务器地址不能为空" }
        require(baseUrl.startsWith("http://") || baseUrl.startsWith("https://")) {
            "服务器地址必须以 http:// 或 https:// 开头"
        }
        val token = config.authToken.trim()
        require(token.isNotBlank()) {
            "同步令牌 (Sync Token) 未配置，请在服务器运行 manage_secrets.py 获取独立令牌后填入"
        }
        return baseUrl to token
    }

    private fun parseHttpError(code: Int, rawBody: String, fallbackLabel: String): Nothing {
        val detail = runCatching {
            val obj = json.parseToJsonElement(rawBody) as? JsonObject
            ((obj?.get("detail") ?: obj?.get("error")) as? JsonPrimitive)?.takeIf { it.isString }?.content
        }.getOrNull()

        // 始终保留 HTTP 状态码与中文操作引导，服务端 detail 仅作为补充附在末尾，
        // 避免服务端返回英文简短提示（如 "Invalid sync token"）时用户无法判断错误类别。
        val suffix = detail?.let { "（服务端：$it）" }.orEmpty()
        val msg = when (code) {
            401, 403 -> "同步令牌鉴权失败 (HTTP $code)，请核对 Sync Token 是否与服务端一致$suffix"
            426 -> "同步协议版本不匹配 (HTTP 426)，请升级客户端与服务端至 Sync V2$suffix"
            404 -> "服务端未暴露 Sync V2 接口 (HTTP 404)，请确认服务端已更新至统一版 2.0+"
            else -> detail?.let { "$fallbackLabel (HTTP $code): $it" } ?: "$fallbackLabel: HTTP $code"
        }
        error(msg)
    }

    /**
     * 测试与 Sync V2 服务端的连通性及 Bearer Token 合法性。
     */
    suspend fun testConnection(config: SyncServerConfig): Result<SyncV2InfoResponseDto> = withContext(Dispatchers.IO) {
        runCatching {
            val (baseUrl, token) = validateConfigOrThrow(config)
            val info = fetchServerInfo(baseUrl, token)
            _serverSupportsEvents.value = info.supports_events_stream
            _serverSupportsMemoryConsolidation.value = info.supports_server_memory_consolidation
            val configuredUrl = settingsStore.settingsFlow.value.syncServerConfig.serverUrl.trim().trimEnd('/')
            if (configuredUrl == baseUrl) {
                settingsStore.update { current ->
                    current.copy(
                        syncServerConfig = current.syncServerConfig.copy(
                            serverSupportsMemoryConsolidation = info.supports_server_memory_consolidation,
                        )
                    )
                }
            }
            info
        }
    }

    private fun fetchServerInfo(baseUrl: String, token: String): SyncV2InfoResponseDto {
        val req = Request.Builder()
            .url(buildUrl(baseUrl, "api/sync/v2/info"))
            .addHeader("Authorization", "Bearer $token")
            .get()
            .build()
        return okHttpClient.newCall(req).execute().use { resp ->
            val bodyStr = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                parseHttpError(resp.code, bodyStr, "连接同步服务器失败")
            }
            val info = json.decodeFromString<SyncV2InfoResponseDto>(bodyStr)
            if (info.protocol_version < 2) {
                error("远端协议版本过低 (v${info.protocol_version})，需要 Sync V2")
            }
            info
        }
    }

    /**
     * 在应用级全局作用域后台启动增量同步，不随页面切换或 ViewModel 销毁而取消。
     * 若已有同步任务正在执行，则直接复用当前任务。
     */
    fun startBackgroundSync(
        config: SyncServerConfig = settingsStore.settingsFlow.value.syncServerConfig,
        onComplete: ((Result<SyncSummary>) -> Unit)? = null,
    ): Deferred<Result<SyncSummary>> {
        val deferred = synchronized(backgroundJobLock) {
            val current = activeBackgroundJob
            if (current != null && current.isActive) {
                current
            } else {
                _isSyncing.value = true
                _syncErrorMessage.value = null
                _syncWarnings.value = emptyList()
                _syncStatusMessage.value = "准备同步..."
                appScope.async(Dispatchers.IO) {
                    sync(config)
                }.also { created ->
                    activeBackgroundJob = created
                }
            }
        }
        if (onComplete != null) {
            appScope.launch {
                val result = runCatching { deferred.await() }.getOrElse { Result.failure(it) }
                onComplete(result)
            }
        }
        return deferred
    }

    /**
     * 在后台启动增量同步并等待完成；即使调用方协程（如页面或 ViewModel）中途取消，
     * 后台同步协程仍会在应用级作用域内继续完成，不会中断或回滚。
     */
    suspend fun awaitBackgroundSync(
        config: SyncServerConfig = settingsStore.settingsFlow.value.syncServerConfig,
    ): SyncSummary {
        return startBackgroundSync(config).await().getOrThrow()
    }

    /**
     * 执行完整的 Sync V2 增量同步闭环。
     */
    suspend fun sync(
        config: SyncServerConfig,
        onProgress: (String) -> Unit = {},
    ): Result<SyncSummary> = withContext(Dispatchers.IO) {
        var stage = "准备同步"
        val reportProgress: (String) -> Unit = { message ->
            stage = message
            _syncStatusMessage.value = message
            onProgress(message)
        }
        runCatching {
            syncMutex.withLock {
                _isSyncing.value = true
                _syncErrorMessage.value = null
                _syncWarnings.value = emptyList()
                _syncStatusMessage.value = "准备同步..."
                try {
                    PerformanceTrace.sync(SyncStage.HANDSHAKE)
                    val (baseUrl, token) = validateConfigOrThrow(config)
                    val clientDeviceId = getOrCreateClientDeviceId(config)
                    val clientDeviceName = resolveDeviceName(config)

                    reportProgress("正在验证 Sync V2 服务器与修订基线...")
                    val serverInfo = fetchServerInfo(baseUrl, token)
                    _serverSupportsEvents.value = serverInfo.supports_events_stream
                    _serverSupportsMemoryConsolidation.value = serverInfo.supports_server_memory_consolidation
                    require("memory_file" in serverInfo.supported_entity_types) {
                        "服务端尚未支持记忆与完整偏好同步，请先升级服务端（客户端至少需要记忆同步能力）"
                    }

                    if (coverage != null) {
                        val missing = ExtendedSyncTypes.all - serverInfo.supported_entity_types.toSet()
                        require(missing.isEmpty()) { "请先升级同步服务端，缺少同步能力：${missing.joinToString()}" }
                    }

                    // 0. 检查 server_id 是否变化（如切换到新服务器或服务端重建了数据库）
                    val storedServerId = syncV2Dao.getMetaValue(META_SERVER_ID)
                    var cursor = syncV2Dao.getMetaValue(META_CURSOR)?.toLongOrNull() ?: 0L
                    var isReconciled = syncV2Dao.getMetaValue(META_V2_RECONCILED) == "1"

                    if (!storedServerId.isNullOrBlank() && storedServerId != serverInfo.server_id) {
                        logWarn(
                            "Server ID changed ($storedServerId -> ${serverInfo.server_id}), resetting local sync baseline"
                        )
                        runInTransaction {
                            syncV2Dao.clearAllEntityStates()
                            syncV2Dao.upsertMeta(SyncMetaEntity(META_SERVER_ID, serverInfo.server_id))
                            syncV2Dao.upsertMeta(SyncMetaEntity(META_CURSOR, "0"))
                            syncV2Dao.upsertMeta(SyncMetaEntity(META_V2_RECONCILED, "0"))
                            syncV2Dao.upsertMeta(SyncMetaEntity(META_DIRTY_TRACKER_SEEDED, "0"))
                            syncV2Dao.upsertMeta(SyncMetaEntity(META_ATTACHMENT_BASELINE_SCANNED, "0"))
                        }
                        fastCache.clearServerVerifications()
                        cursor = 0L
                        isReconciled = false
                    } else if (storedServerId.isNullOrBlank()) {
                        syncV2Dao.upsertMeta(SyncMetaEntity(META_SERVER_ID, serverInfo.server_id))
                    }

                    // 197 可能已忽略新实体但推进游标；升级后重新读取一次云端完整基线，不清空本地队列或内容。
                    if (syncV2Dao.getMetaValue(META_COVERAGE) != SyncSettingsContract.COVERAGE_VERSION) {
                        cursor = 0L
                        isReconciled = false
                        syncV2Dao.upsertMeta(SyncMetaEntity(META_ATTACHMENT_BASELINE_SCANNED, "0"))
                        // 197 会确认自己不认识的记忆实体却不保存正文。仅重置游标仍会因哈希相同跳过应用，
                        // 随后的删除扫描还可能误删云端记忆；保留修订和待推队列，仅废弃这些未落地实体的哈希。
                        syncV2Dao.getEntityStatesByType("memory_file").forEach { state ->
                            syncV2Dao.upsertEntityState(state.copy(lastSyncedHash = ""))
                        }
                    }

                    if (syncV2Dao.getMetaValue(META_CONVERSATION_REPAIR_VERSION) != CONVERSATION_REPAIR_VERSION) {
                        val conversationStates = syncV2Dao.getEntityStatesByType("conversation")
                            .filterNot { it.deleted }
                        runInTransaction {
                            syncV2Dao.upsertEntityStates(
                                conversationStates.map { it.copy(lastSyncedHash = "") }
                            )
                            syncV2Dao.upsertMeta(SyncMetaEntity(META_CURSOR, "0"))
                            syncV2Dao.upsertMeta(SyncMetaEntity(META_V2_RECONCILED, "0"))
                        }
                        cursor = 0L
                        isReconciled = false
                    }

                    // These conversations must be replayed from the server, not queued as local deletions.
                    val missingConversationReplay =
                        rewindForMissingSyncedConversations(cursor, isReconciled)
                    cursor = missingConversationReplay.cursor

                    PerformanceTrace.sync(SyncStage.PREPARE)
                    reportProgress("正在检查工作区凭据...")
                    coverage?.refreshAvailability()
                    val sshWorkspaceIds = resolveSshWorkspaceIds()
                    // Step 0a: 重试暂存变更；重新可读的工作区可能需要先保护本地差异。
                    val conflictsBeforeDrain = syncV2Dao.getUnresolvedConflicts().size
                    drainReadyInboxPending()

                    var pulledConvCount = 0
                    var syncedAssistantsCount = 0
                    var syncedProvidersCount = 0
                    var conflictsCount = (syncV2Dao.getUnresolvedConflicts().size - conflictsBeforeDrain).coerceAtLeast(0)
                    val referencedRemoteFiles = LinkedHashSet<String>()
                    var scannedAllLocalInThisRun = false

                    if (!isReconciled || cursor == 0L) {
                        // ---- 首次 V2 基线对账模式（兼容 V1 老用户无损平滑升级与新设备首次全量拉取） ----
                        PerformanceTrace.sync(SyncStage.BASELINE)
                        reportProgress("正在执行 Sync V2 首次基线对账...")
                        val reconcileStats = pullAndReconcileInitialBaseline(
                            baseUrl = baseUrl,
                            token = token,
                            deviceId = clientDeviceId,
                            deviceName = clientDeviceName,
                            serverId = serverInfo.server_id,
                            targetRevision = serverInfo.current_revision,
                            sshWorkspaceIds = sshWorkspaceIds,
                            onProgress = reportProgress,
                        )
                        pulledConvCount += reconcileStats.pulledConversations
                        syncedAssistantsCount += reconcileStats.syncedAssistants
                        syncedProvidersCount += reconcileStats.syncedProviders
                        conflictsCount += reconcileStats.conflicts
                        referencedRemoteFiles.addAll(reconcileStats.referencedFiles)
                        cursor = reconcileStats.newCursor
                        scannedAllLocalInThisRun = true

                        // 对账完成后，扫描本地独有的实体（如服务端尚不存在的新会话、生图节点与生图记录）入队待推
                        PerformanceTrace.sync(SyncStage.SCAN)
                        reportProgress("正在扫描本地独有对话与创作记录...")
                        val dirtyTrackerReady = fastCache.isSupported &&
                            syncV2Dao.getMetaValue(META_DIRTY_TRACKER_SEEDED) == "1"
                        val diffOutcome = enqueueLocalDiffIntoOutbox(
                            includeRoomEntities = true,
                            useFastDirtyPath = dirtyTrackerReady,
                            refreshWorkspaces = false,
                            sshWorkspaceIds = sshWorkspaceIds,
                        )
                        referencedRemoteFiles.addAll(diffOutcome.referencedFiles)
                        if (fastCache.isSupported && !dirtyTrackerReady) {
                            syncV2Dao.upsertMeta(SyncMetaEntity(META_DIRTY_TRACKER_SEEDED, "1"))
                        }
                    } else {
                        // ---- 常规 Sync V2 增量同步模式 ----
                        // Step 0b: 在拉取前先把本地变更固化进 sync_outbox，保留各自的旧 baseRevision
                        PerformanceTrace.sync(SyncStage.SCAN)
                        reportProgress("正在检查本地未同步变更...")
                        val dirtyTrackerReady = fastCache.isSupported &&
                            syncV2Dao.getMetaValue(META_DIRTY_TRACKER_SEEDED) == "1"
                        val diffOutcome = enqueueLocalDiffIntoOutbox(
                            includeRoomEntities = true,
                            useFastDirtyPath = dirtyTrackerReady,
                            refreshWorkspaces = false,
                            sshWorkspaceIds = sshWorkspaceIds,
                            replayingConversationIds = missingConversationReplay.entityIds,
                        )
                        referencedRemoteFiles.addAll(diffOutcome.referencedFiles)
                        if (diffOutcome.scannedFullSnapshot) {
                            scannedAllLocalInThisRun = true
                        }
                        if (fastCache.isSupported && !dirtyTrackerReady) {
                            syncV2Dao.upsertMeta(SyncMetaEntity(META_DIRTY_TRACKER_SEEDED, "1"))
                        }

                        // Step 1: 锁定 upper_bound_revision 分页拉取云端增量
                        if (serverInfo.current_revision > cursor) {
                            PerformanceTrace.sync(SyncStage.PULL)
                            reportProgress("正在分页拉取云端增量修订...")
                            val pullStats = pullIncrementalChanges(
                                baseUrl = baseUrl,
                                token = token,
                                deviceId = clientDeviceId,
                                deviceName = clientDeviceName,
                                serverId = serverInfo.server_id,
                                startCursor = cursor,
                                upperBoundRevision = serverInfo.current_revision,
                                onProgress = reportProgress,
                            )
                            if (pullStats.resetRequired) {
                                // 服务端修订日志已被裁剪，自动回退做一次无损全量对账
                                logWarn("Server requested cursor reset, running baseline reconciliation")
                                PerformanceTrace.sync(SyncStage.BASELINE)
                                val rec = pullAndReconcileInitialBaseline(
                                    baseUrl = baseUrl,
                                    token = token,
                                    deviceId = clientDeviceId,
                                    deviceName = clientDeviceName,
                                    serverId = serverInfo.server_id,
                                    targetRevision = serverInfo.current_revision,
                                    sshWorkspaceIds = sshWorkspaceIds,
                                    onProgress = reportProgress,
                                )
                                pulledConvCount += rec.pulledConversations
                                syncedAssistantsCount += rec.syncedAssistants
                                syncedProvidersCount += rec.syncedProviders
                                conflictsCount += rec.conflicts
                                referencedRemoteFiles.addAll(rec.referencedFiles)
                                cursor = rec.newCursor
                                scannedAllLocalInThisRun = true
                                PerformanceTrace.sync(SyncStage.SCAN)
                                val resetDiff = enqueueLocalDiffIntoOutbox(
                                    includeRoomEntities = true,
                                    useFastDirtyPath = false,
                                    refreshWorkspaces = false,
                                    sshWorkspaceIds = sshWorkspaceIds,
                                )
                                referencedRemoteFiles.addAll(resetDiff.referencedFiles)
                            } else {
                                pulledConvCount += pullStats.pulledConversations
                                syncedAssistantsCount += pullStats.syncedAssistants
                                syncedProvidersCount += pullStats.syncedProviders
                                referencedRemoteFiles.addAll(pullStats.referencedFiles)
                                cursor = pullStats.newCursor
                            }
                        }
                    }

                    // Step 2: 按外键拓扑顺序分批推送本地 sync_outbox
                    PerformanceTrace.sync(SyncStage.PUSH)
                    val outboxEntries = syncV2Dao.getAllOutboxOrdered()
                        .filterNot { isUnavailable(it.entityType, it.entityId) }
                        .sortedWith(compareBy({ entityPushPriority[it.entityType] ?: 99 }, { it.id }))

                    var pushedConvCount = 0
                    var mergedCount = 0
                    var latestKnownRevision = cursor

                    if (outboxEntries.isNotEmpty()) {
                        val batches = outboxEntries.chunked(PUSH_BATCH_LIMIT)
                        batches.forEachIndexed { batchIdx, batch ->
                            reportProgress("正在推送本地变更 (${batchIdx + 1}/${batches.size})...")
                            val pushOutcome = pushOutboxBatch(
                                baseUrl = baseUrl,
                                token = token,
                                deviceId = clientDeviceId,
                                deviceName = clientDeviceName,
                                serverId = serverInfo.server_id,
                                batch = batch,
                                autoMerge = serverInfo.supports_auto_merge,
                            )
                            pushedConvCount += pushOutcome.pushedConversations
                            syncedAssistantsCount += pushOutcome.pushedAssistants
                            syncedProvidersCount += pushOutcome.pushedProviders
                            conflictsCount += pushOutcome.conflicts
                            mergedCount += pushOutcome.mergedCount
                            referencedRemoteFiles.addAll(pushOutcome.conflictServerFiles)
                            if (pushOutcome.currentRevision > latestKnownRevision) {
                                latestKnownRevision = pushOutcome.currentRevision
                            }
                        }

                        // Push 后如果 cursor 和最新 revision 之间没有穿插其他设备的变更，顺带对齐一次增量游标
                        PerformanceTrace.sync(SyncStage.PULL)
                        val finalPull = pullIncrementalChanges(
                            baseUrl = baseUrl,
                            token = token,
                            deviceId = clientDeviceId,
                            deviceName = clientDeviceName,
                            serverId = serverInfo.server_id,
                            startCursor = cursor,
                            upperBoundRevision = latestKnownRevision,
                            onProgress = {},
                        )
                        if (!finalPull.resetRequired) {
                            pulledConvCount += finalPull.pulledConversations
                            referencedRemoteFiles.addAll(finalPull.referencedFiles)
                            cursor = finalPull.newCursor
                        }
                    }

                    // Step 3: 附件校验、上传与原子下载（含断点重试队列 sync_file_queue、7 天窗口与按需拉取策略）
                    PerformanceTrace.sync(SyncStage.FILES)
                    val conflictsBeforeFiles = syncV2Dao.getUnresolvedConflicts().size
                    val needFullAttachmentScan = !scannedAllLocalInThisRun &&
                        syncV2Dao.getMetaValue(META_ATTACHMENT_BASELINE_SCANNED) != "1"
                    val attachmentOutcome = syncAttachments(
                        baseUrl = baseUrl,
                        token = token,
                        serverId = serverInfo.server_id,
                        syncFilesEnabled = config.syncFiles,
                        attachmentDownloadPolicy = config.effectiveAttachmentDownloadPolicy,
                        serverSupportsFileMeta = serverInfo.supports_file_meta,
                        newlyReferencedRelPaths = referencedRemoteFiles,
                        scanAllLocalMissing = needFullAttachmentScan,
                        onProgress = reportProgress,
                    )
                    val syncedFilesCount = attachmentOutcome.syncedFiles
                    val skippedOldFilesCount = attachmentOutcome.skippedOldFiles
                    val deferredOnDemandFilesCount = attachmentOutcome.deferredOnDemandFiles
                    syncV2Dao.upsertMeta(SyncMetaEntity(META_ATTACHMENT_BASELINE_SCANNED, "1"))

                    PerformanceTrace.sync(SyncStage.SAVE)
                    val unresolvedAfterFiles = syncV2Dao.getUnresolvedConflicts().size
                    conflictsCount += (unresolvedAfterFiles - conflictsBeforeFiles).coerceAtLeast(0)
                    val pendingFiles = syncV2Dao.getAllFileQueue().size
                    _unresolvedConflictCount.value = unresolvedAfterFiles
                    _pendingFileCount.value = pendingFiles
                    syncV2Dao.upsertMeta(SyncMetaEntity(META_COVERAGE, SyncSettingsContract.COVERAGE_VERSION))
                    // Step 4: 更新最后同步时间、服务端能力声明并清理旧版遗留墓碑表
                    val nowTime = System.currentTimeMillis()
                    settingsStore.update { current ->
                        current.copy(
                            syncServerConfig = current.syncServerConfig.copy(
                                lastSyncTime = nowTime,
                                serverSupportsMemoryConsolidation = serverInfo.supports_server_memory_consolidation,
                            )
                        )
                    }
                    conversationBridge.purgeLegacyTombstones(nowTime - 30L * 24 * 3600 * 1000)

                    val warnings = coverage?.issues.orEmpty().map { it.message }
                    _syncWarnings.value = warnings

                    reportProgress(
                        if (warnings.isNotEmpty()) {
                            "其他数据同步完成，${warnings.size} 个工作区需要重新填写 SSH 凭据"
                        } else if (conflictsCount > 0) {
                            "同步完成（检测到 $conflictsCount 项并发冲突，已完整保护至冲突中心）"
                        } else if (pendingFiles > 0) {
                            "数据同步完成，仍有 $pendingFiles 个附件等待传输"
                        } else if (mergedCount > 0) {
                            "同步完成（已自动无损合并 $mergedCount 项并发修改）"
                        } else {
                            "Sync V2 增量同步完成！"
                        }
                    )

                    SyncSummary(
                        pulledConversations = pulledConvCount,
                        pushedConversations = pushedConvCount,
                        syncedAssistants = syncedAssistantsCount,
                        syncedProviders = syncedProvidersCount,
                        syncedFiles = syncedFilesCount,
                        conflictsDetected = conflictsCount,
                        mergedCount = mergedCount,
                        skippedOldFiles = skippedOldFilesCount,
                        deferredOnDemandFiles = deferredOnDemandFilesCount,
                        currentRevision = cursor,
                        serverTimestamp = nowTime,
                        warnings = warnings,
                    )
                } finally {
                    PerformanceTrace.sync(null)
                    _isSyncing.value = false
                }
            }
        }.recoverCatching { failure ->
            if (failure is CancellationException || failure !is Exception) throw failure
            val detail = failure.message?.takeIf { it.isNotBlank() } ?: failure.javaClass.simpleName
            val wrapped = IllegalStateException("同步失败：$stage（$detail）", failure)
            _syncErrorMessage.value = wrapped.message
            throw wrapped
        }
    }

    // ==================== 冲突中心恢复操作 ====================

    /**
     * 将会话冲突中的本地未覆盖副本另存为一条全新的独立会话，确保两端消息均不丢失。
     */
    suspend fun resolveConflictForkConversation(
        conflictId: String,
        config: SyncServerConfig,
    ): Result<Conversation> = withContext(Dispatchers.IO) {
        runCatching {
            val conflict = syncV2Dao.getConflictById(conflictId)
                ?: error("未找到对应的冲突记录")
            require(conflict.entityType == "conversation" && conflict.localPayload.isNotBlank()) {
                "仅非空的会话冲突支持另存为新会话"
            }
            val parsed = json.decodeFromString<Conversation>(conflict.localPayload)
            val now = Instant.now()
            val forked = parsed.toLocalizedAttachmentPaths(localFilesDir).copy(
                id = Uuid.random(),
                title = "${parsed.title.ifBlank { "未命名对话" }} (冲突恢复副本)",
                isPinned = false,
                createAt = now,
                updateAt = now,
            )
            // 不带 RemoteSyncApplyContext 写入，使其自动进入 sync_outbox 同步至云端
            conversationBridge.insertForkedConversation(forked)
            syncV2Dao.markConflictResolved(conflictId)
            _unresolvedConflictCount.value = syncV2Dao.getUnresolvedConflicts().size
            ackRemoteConflictQuietly(conflictId, config)
            forked
        }
    }

    /**
     * 采用本地冲突副本覆盖当前版本（重新排队推送至云端）。
     */
    suspend fun resolveConflictApplyLocal(
        conflictId: String,
        config: SyncServerConfig,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val conflict = syncV2Dao.getConflictById(conflictId)
                ?: error("未找到对应的冲突记录")

            val currentState = syncV2Dao.getEntityState(conflict.entityType, conflict.entityId)
            val baseRev = maxOf(currentState?.lastSyncedRevision ?: 0L, conflict.serverRevision)

            if (conflict.operation == "delete") {
                // 先在本地应用删除，再以最新 serverRevision 作为 baseRevision 入队推送
                withContext(RemoteSyncApplyContext) {
                    applyRemoteDeleteLocally(conflict.entityType, conflict.entityId)
                }
                val delHash = CanonicalSyncHash.computeSemanticHash(conflict.entityType, "")
                syncV2Dao.insertOrReplaceOutbox(
                    SyncOutboxEntity(
                        mutationId = Uuid.random().toString(),
                        entityType = conflict.entityType,
                        entityId = conflict.entityId,
                        operation = "delete",
                        baseRevision = baseRev,
                        payload = "",
                        contentHash = delHash,
                        createdAt = System.currentTimeMillis(),
                    )
                )
            } else {
                require(conflict.localPayload.isNotBlank()) { "本地冲突副本为空，无法覆盖应用" }
                withContext(RemoteSyncApplyContext) {
                    applyRemoteUpsertLocally(conflict.entityType, conflict.entityId, conflict.localPayload)
                }
                val norm = CanonicalSyncHash.normalizeEntityPayload(
                    conflict.entityType,
                    conflict.localPayload,
                    localFilesDir
                )
                val hash = CanonicalSyncHash.computeSemanticHash(conflict.entityType, norm, localFilesDir)
                syncV2Dao.insertOrReplaceOutbox(
                    SyncOutboxEntity(
                        mutationId = Uuid.random().toString(),
                        entityType = conflict.entityType,
                        entityId = conflict.entityId,
                        operation = "upsert",
                        baseRevision = baseRev,
                        payload = norm,
                        contentHash = hash,
                        createdAt = System.currentTimeMillis(),
                    )
                )
            }

            syncV2Dao.markConflictResolved(conflictId)
            _unresolvedConflictCount.value = syncV2Dao.getUnresolvedConflicts().size
            ackRemoteConflictQuietly(conflictId, config)
        }
    }

    /**
     * 保留云端版本并将冲突标记为已处理。
     */
    suspend fun resolveConflictDismiss(
        conflictId: String,
        config: SyncServerConfig,
    ): Result<Unit> = resolveConflictsDismiss(listOf(conflictId), config)

    suspend fun resolveConflictsDismiss(
        conflictIds: List<String>,
        config: SyncServerConfig,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val ids = conflictIds.distinct()
            runInTransaction { ids.forEach { syncV2Dao.markConflictResolved(it) } }
            _unresolvedConflictCount.value = syncV2Dao.getUnresolvedConflicts().size
            ids.forEach { ackRemoteConflictQuietly(it, config) }
        }
    }

    private fun ackRemoteConflictQuietly(conflictId: String, config: SyncServerConfig) {
        if (conflictId.startsWith("resource-") || conflictId.startsWith("reconcile-")) return
        val baseUrl = config.serverUrl.trim().trimEnd('/')
        val token = config.authToken.trim()
        if (baseUrl.isBlank() || token.isBlank()) return
        runCatching {
            val req = Request.Builder()
                .url(buildUrl(baseUrl, "api/sync/v2/conflicts/$conflictId/ack"))
                .addHeader("Authorization", "Bearer $token")
                .post("{}".toRequestBody(JSON_MEDIA_TYPE))
                .build()
            okHttpClient.newCall(req).execute().close()
        }
    }

    // ==================== 内部阶段实现 ====================

    private data class PullOutcome(
        val pulledConversations: Int,
        val syncedAssistants: Int,
        val syncedProviders: Int,
        val conflicts: Int = 0,
        val newCursor: Long,
        val resetRequired: Boolean = false,
        val referencedFiles: Set<String> = emptySet(),
    )

    private data class PushOutcome(
        val pushedConversations: Int,
        val pushedAssistants: Int,
        val pushedProviders: Int,
        val conflicts: Int,
        val mergedCount: Int = 0,
        val currentRevision: Long,
        val conflictServerFiles: Set<String>,
    )

    private data class AttachmentSyncOutcome(
        val syncedFiles: Int,
        val skippedOldFiles: Int = 0,
        val deferredOnDemandFiles: Int = 0,
    )

    /**
     * 重试因生成中、记忆分支未就绪或工作区凭据不可读而暂存的远端更新。
     */
    private suspend fun drainReadyInboxPending() {
        val pendingList = syncV2Dao.getAllInboxPending()
        if (pendingList.isEmpty()) return
        val now = System.currentTimeMillis()
        for (pending in pendingList) {
            if (pending.entityType == "conversation") {
                val convId = runCatching { Uuid.parse(pending.entityId) }.getOrNull()
                if (convId != null && conversationBridge.isConversationBusyForSync(convId)) {
                    continue
                }
            }
            val existingOutbox = syncV2Dao.getOutboxEntry(pending.entityType, pending.entityId)
            if (existingOutbox != null) continue
            if (isUnavailable(pending.entityType, pending.entityId)) continue
            // 首次对账时不可读的工作区尚无基线；凭据修复后先保护本地配置，再应用暂存的云端版本。
            if (pending.entityType == "workspace" &&
                syncV2Dao.getEntityState(pending.entityType, pending.entityId) == null) {
                val local = coverage?.snapshotEntity(pending.entityType, pending.entityId)
                if (local != null && CanonicalSyncHash.computeSemanticHash(pending.entityType, local, localFilesDir) !=
                    pending.contentHash) {
                    saveLocalConflictRecord(
                        conflictId = "reconcile-${pending.entityType}-${pending.entityId}-${pending.revision}",
                        entityType = pending.entityType,
                        entityId = pending.entityId,
                        operation = "upsert",
                        baseRevision = 0L,
                        serverRevision = pending.revision,
                        localPayload = local,
                        serverPayload = pending.payload,
                    )
                }
            }
            applyOrStageRemoteChange(
                SyncV2ChangeItemDto(
                    revision = pending.revision,
                    entity_type = pending.entityType,
                    entity_id = pending.entityId,
                    operation = pending.operation,
                    payload = pending.payload,
                    content_hash = pending.contentHash,
                    updated_at = pending.receivedAt,
                ),
                pending.contentHash,
                now,
            )
        }
    }

    /**
     * 首次对齐或重置对齐：从 cursor=0 拉取全部远端快照，利用语义哈希无损匹配已一致数据，
     * 对两边内容确有差异的记录在本地 `sync_conflicts` 保存本地副本后再应用云端权威版本。
     */
    private suspend fun pullAndReconcileInitialBaseline(
        baseUrl: String,
        token: String,
        deviceId: String,
        deviceName: String,
        serverId: String,
        targetRevision: Long,
        sshWorkspaceIds: Set<String> = emptySet(),
        onProgress: (String) -> Unit,
    ): PullOutcome {
        val allChanges = mutableListOf<SyncV2ChangeItemDto>()
        var cursor = 0L
        var upperBound = targetRevision
        var page = 0

        if (targetRevision > 0L) {
            while (true) {
                page++
                onProgress("正在拉取云端基线数据 (第 $page 页)...")
                val reqBody = SyncV2PullRequestDto(
                    device_id = deviceId,
                    device_name = deviceName,
                    server_id = serverId,
                    cursor = cursor,
                    upper_bound_revision = upperBound,
                    limit = pullPageLimit,
                )
                val httpReq = Request.Builder()
                    .url(buildUrl(baseUrl, "api/sync/v2/pull"))
                    .addHeader("Authorization", "Bearer $token")
                    .post(json.encodeToString(reqBody).toRequestBody(JSON_MEDIA_TYPE))
                    .build()

                val respDto: SyncV2PullResponseDto = okHttpClient.newCall(httpReq).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) parseHttpError(resp.code, raw, "拉取基线失败")
                    json.decodeFromString(raw)
                }
                upperBound = respDto.upper_bound_revision
                allChanges.addAll(respDto.changes)
                cursor = respDto.next_cursor
                if (!respDto.has_more) break
            }
        }

        // 读取本地当前快照映射 (entityType, entityId) -> portableJson
        onProgress("正在扫描本地数据并对齐云端基线...")
        val localSnapshotMap = collectLocalEntitySnapshotMap(
            refreshWorkspaces = false,
            sshWorkspaceIds = sshWorkspaceIds,
        )
        val now = System.currentTimeMillis()
        var pulledConvs = 0
        var syncedAssts = 0
        var syncedProvs = 0
        var conflicts = 0
        val refFiles = LinkedHashSet<String>()
        for ((key, rawJson) in localSnapshotMap) {
            refFiles.addAll(
                CanonicalSyncHash.extractReferencedFilesFromEntity(key.first, rawJson, localFilesDir)
            )
        }

        // 按外键依赖顺序排列，防止 media_node / media_record 早于 media_session 落库触发外键失败
        val orderedChanges = allChanges.sortedWith(
            compareBy<SyncV2ChangeItemDto> {
                if (it.operation == "delete") {
                    // 删除时子表优先于父表
                    100 - (entityPushPriority[it.entity_type] ?: 50)
                } else {
                    entityPushPriority[it.entity_type] ?: 50
                }
            }.thenBy { it.revision }
        )

        val appliedSettings = applySettingsBatch(orderedChanges, initial = true)

        for (change in orderedChanges) {
            val key = change.entity_type to change.entity_id
            val remoteHash = change.content_hash.ifBlank {
                CanonicalSyncHash.computeSemanticHash(change.entity_type, change.payload, localFilesDir)
            }
            if (isUnavailable(change.entity_type, change.entity_id)) {
                stageUnavailableChange(change, remoteHash, now)
                continue
            }
            if (change.operation == "upsert" && change.payload.isNotBlank()) {
                refFiles.addAll(
                    CanonicalSyncHash.extractReferencedFilesFromEntity(
                        change.entity_type,
                        change.payload,
                        localFilesDir
                    )
                )
            }

            val localJson = localSnapshotMap[key]
            val existingOutbox = syncV2Dao.getOutboxEntry(change.entity_type, change.entity_id)

            if (change.operation == "upsert") {
                if (localJson != null) {
                    val localHash = CanonicalSyncHash.computeSemanticHash(change.entity_type, localJson, localFilesDir)
                    if (localHash == remoteHash) {
                        // 两端内容语义完全一致，无需重写本地数据库，直接建立基线！
                        existingOutbox?.let { syncV2Dao.deleteOutboxByMutationId(it.mutationId) }
                        syncV2Dao.upsertEntityState(
                            SyncEntityStateEntity(
                                entityType = change.entity_type,
                                entityId = change.entity_id,
                                lastSyncedRevision = change.revision,
                                lastSyncedHash = remoteHash,
                                deleted = false,
                                updatedAt = now,
                            )
                        )
                        coverage?.confirmLocal(change.entity_type, change.entity_id, change.payload)
                        continue
                    }
                    // 对会话、收藏、生图记录等重要用户创作，若本地与云端升级前已有差异，先保存本地副本至冲突中心防丢
                    if (change.entity_type in setOf("conversation", "memory_file", "media_session", "media_record") ||
                        change.entity_type in ExtendedSyncTypes.all ||
                        existingOutbox != null) {
                        saveLocalConflictRecord(
                            conflictId = "reconcile-${change.entity_type}-${change.entity_id}-${change.revision}",
                            entityType = change.entity_type,
                            entityId = change.entity_id,
                            operation = "upsert",
                            baseRevision = 0L,
                            serverRevision = change.revision,
                            localPayload = localJson,
                            serverPayload = change.payload,
                        )
                        conflicts++
                    }
                }

                val appliedNow = applyOrStageRemoteChange(change, remoteHash, now, settingsAlreadyApplied =
                    (change.entity_type to change.entity_id) in appliedSettings)
                if (appliedNow) {
                    when (change.entity_type) {
                        "conversation" -> pulledConvs++
                        "assistant" -> syncedAssts++
                        "provider" -> syncedProvs++
                    }
                }
                existingOutbox?.let { syncV2Dao.deleteOutboxByMutationId(it.mutationId) }
            } else {
                // remote delete
                if (localJson != null &&
                    (existingOutbox?.operation == "upsert" || change.entity_type in ExtendedSyncTypes.all)) {
                    saveLocalConflictRecord(
                        conflictId = "reconcile-del-${change.entity_type}-${change.entity_id}-${change.revision}",
                        entityType = change.entity_type,
                        entityId = change.entity_id,
                        operation = "upsert",
                        baseRevision = 0L,
                        serverRevision = change.revision,
                        localPayload = localJson,
                        serverPayload = "",
                    )
                    conflicts++
                }
                applyOrStageRemoteChange(change, remoteHash, now, settingsAlreadyApplied =
                    (change.entity_type to change.entity_id) in appliedSettings)
                existingOutbox?.let { syncV2Dao.deleteOutboxByMutationId(it.mutationId) }
            }
        }

        runInTransaction {
            syncV2Dao.upsertMeta(SyncMetaEntity(META_SERVER_ID, serverId))
            syncV2Dao.upsertMeta(SyncMetaEntity(META_CURSOR, cursor.toString()))
            syncV2Dao.upsertMeta(SyncMetaEntity(META_V2_RECONCILED, "1"))
            syncV2Dao.upsertMeta(SyncMetaEntity(META_CONVERSATION_REPAIR_VERSION, CONVERSATION_REPAIR_VERSION))
        }

        return PullOutcome(
            pulledConversations = pulledConvs,
            syncedAssistants = syncedAssts,
            syncedProviders = syncedProvs,
            conflicts = conflicts,
            newCursor = cursor,
            referencedFiles = refFiles,
        )
    }

    /**
     * 常规增量分页拉取（锁定 `upperBoundRevision` 快照上界）。
     * 若某实体在本地 `sync_outbox` 中有未推送修改，Pull 阶段保留本地修改及其原始 `baseRevision`，交由后续 Push 阶段统一判定并发冲突。
     */
    private suspend fun pullIncrementalChanges(
        baseUrl: String,
        token: String,
        deviceId: String,
        deviceName: String,
        serverId: String,
        startCursor: Long,
        upperBoundRevision: Long,
        onProgress: (String) -> Unit,
    ): PullOutcome {
        if (upperBoundRevision <= startCursor) {
            return PullOutcome(0, 0, 0, newCursor = startCursor)
        }

        val collectedChanges = mutableListOf<SyncV2ChangeItemDto>()
        var cursor = startCursor
        var lockedUpper = upperBoundRevision
        var page = 0

        while (true) {
            page++
            onProgress("正在拉取云端变更 (第 $page 页)...")
            val reqBody = SyncV2PullRequestDto(
                device_id = deviceId,
                device_name = deviceName,
                server_id = serverId,
                cursor = cursor,
                upper_bound_revision = lockedUpper,
                limit = pullPageLimit,
            )
            val httpReq = Request.Builder()
                .url(buildUrl(baseUrl, "api/sync/v2/pull"))
                .addHeader("Authorization", "Bearer $token")
                .post(json.encodeToString(reqBody).toRequestBody(JSON_MEDIA_TYPE))
                .build()

            val respDto: SyncV2PullResponseDto = okHttpClient.newCall(httpReq).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) parseHttpError(resp.code, raw, "增量拉取失败")
                json.decodeFromString(raw)
            }
            if (respDto.reset_required) {
                return PullOutcome(0, 0, 0, newCursor = startCursor, resetRequired = true)
            }
            lockedUpper = respDto.upper_bound_revision
            collectedChanges.addAll(respDto.changes)
            cursor = respDto.next_cursor
            if (!respDto.has_more) break
        }

        val now = System.currentTimeMillis()
        var pulledConvs = 0
        var syncedAssts = 0
        var syncedProvs = 0
        val refFiles = LinkedHashSet<String>()

        val orderedChanges = collectedChanges.sortedWith(
            compareBy<SyncV2ChangeItemDto> {
                if (it.operation == "delete") {
                    100 - (entityPushPriority[it.entity_type] ?: 50)
                } else {
                    entityPushPriority[it.entity_type] ?: 50
                }
            }.thenBy { it.revision }
        )

        val appliedSettings = applySettingsBatch(orderedChanges, initial = false)

        for (change in orderedChanges) {
            val remoteHash = change.content_hash.ifBlank {
                CanonicalSyncHash.computeSemanticHash(change.entity_type, change.payload, localFilesDir)
            }
            if (change.operation == "upsert" && change.payload.isNotBlank()) {
                refFiles.addAll(
                    CanonicalSyncHash.extractReferencedFilesFromEntity(
                        change.entity_type,
                        change.payload,
                        localFilesDir
                    )
                )
            }

            if (isUnavailable(change.entity_type, change.entity_id)) {
                stageUnavailableChange(change, remoteHash, now)
                continue
            }
            // 关键保护：如果本地已有未推送修改，绝不在此处静默覆盖，留给 Step 2 Push 走服务端乐观并发校验与冲突保护！
            val pendingOutbox = syncV2Dao.getOutboxEntry(change.entity_type, change.entity_id)
            if (pendingOutbox != null) {
                continue
            }

            val appliedNow = applyOrStageRemoteChange(change, remoteHash, now, settingsAlreadyApplied =
                (change.entity_type to change.entity_id) in appliedSettings)
            if (appliedNow && change.operation == "upsert") {
                when (change.entity_type) {
                    "conversation" -> pulledConvs++
                    "assistant" -> syncedAssts++
                    "provider" -> syncedProvs++
                }
            }
        }

        syncV2Dao.upsertMeta(SyncMetaEntity(META_CURSOR, cursor.toString()))
        return PullOutcome(
            pulledConversations = pulledConvs,
            syncedAssistants = syncedAssts,
            syncedProviders = syncedProvs,
            newCursor = cursor,
            referencedFiles = refFiles,
        )
    }

    private fun isUnavailable(type: String, id: String): Boolean =
        coverage?.issues.orEmpty().any { it.entityType == type && it.entityId == id }

    private suspend fun rewindForMissingSyncedConversations(
        cursor: Long,
        isReconciled: Boolean,
    ): MissingConversationReplay {
        val localIds = conversationBridge.getAllConversationIds().toSet()
        val dirtyConversationIds = fastCache.getDirtyEntries()
            .asSequence()
            .filter { it.entityType == "conversation" }
            .mapTo(HashSet()) { it.entityId }
        val missingStates = syncV2Dao.getEntityStatesByType("conversation")
            .filter { !it.deleted && it.entityId !in localIds }
            .filterNot { state ->
                state.entityId in dirtyConversationIds ||
                    syncV2Dao.getOutboxEntry("conversation", state.entityId)?.operation == "delete"
            }
        if (missingStates.isEmpty()) return MissingConversationReplay(cursor, emptySet())

        val rewindCursor = if (isReconciled && cursor > 0L) {
            minOf(cursor, (missingStates.minOf { it.lastSyncedRevision } - 1L).coerceAtLeast(0L))
        } else {
            cursor
        }
        runInTransaction {
            syncV2Dao.upsertEntityStates(missingStates.map { it.copy(lastSyncedHash = "") })
            if (rewindCursor < cursor) {
                syncV2Dao.upsertMeta(SyncMetaEntity(META_CURSOR, rewindCursor.toString()))
            }
        }
        logWarn("Replaying sync changes for ${missingStates.size} locally missing conversation(s)")
        val entityIds = missingStates.mapTo(LinkedHashSet()) { it.entityId }
        return MissingConversationReplay(rewindCursor, entityIds)
    }

    private suspend fun stageUnavailableChange(change: SyncV2ChangeItemDto, hash: String, now: Long) {
        syncV2Dao.upsertInboxPending(SyncInboxPendingEntity(
            entityType = change.entity_type,
            entityId = change.entity_id,
            revision = change.revision,
            operation = change.operation,
            payload = change.payload,
            contentHash = hash,
            receivedAt = now,
        ))
    }

    /** 应用远端变更；目标尚不可用时保留待重试记录，且不推进该实体基线。 */
    private suspend fun applyOrStageRemoteChange(
        change: SyncV2ChangeItemDto,
        remoteHash: String,
        now: Long,
        settingsAlreadyApplied: Boolean = false,
        forceMemory: Boolean = false,
    ): Boolean {
        if (!forceMemory && isUnavailable(change.entity_type, change.entity_id)) {
            stageUnavailableChange(change, remoteHash, now)
            return false
        }
        if (change.entity_type == "conversation") {
            val convId = runCatching { Uuid.parse(change.entity_id) }.getOrNull()
            if (convId != null && conversationBridge.isConversationBusyForSync(convId)) {
                syncV2Dao.upsertInboxPending(
                    SyncInboxPendingEntity(
                        entityType = change.entity_type,
                        entityId = change.entity_id,
                        revision = change.revision,
                        operation = change.operation,
                        payload = change.payload,
                        contentHash = remoteHash,
                        receivedAt = now,
                    )
                )
                return false
            }
        }

        val currentState = syncV2Dao.getEntityState(change.entity_type, change.entity_id)
        val alreadyIdentical = currentState != null &&
            currentState.deleted == (change.operation == "delete") &&
            currentState.lastSyncedHash == remoteHash

        // 拉取请求在网络中等待时，用户仍可修改本地扩展数据。确认当前内容仍等于基线后才应用；
        // 新修改固化为旧修订上的待推项，让服务端保留双方冲突副本。
        if (!forceMemory && !alreadyIdentical && currentState != null && change.entity_type in ExtendedSyncTypes.all) {
            val local = coverage?.snapshotEntity(change.entity_type, change.entity_id)
            // 等待网络期间密钥也可能失效；快照重新检查后，不能把不可读误判为本地删除。
            if (isUnavailable(change.entity_type, change.entity_id)) {
                stageUnavailableChange(change, remoteHash, now)
                return false
            }
            val localHash = local?.let { CanonicalSyncHash.computeSemanticHash(change.entity_type, it, localFilesDir) }
            if ((!currentState.deleted && localHash != currentState.lastSyncedHash) ||
                (currentState.deleted && local != null)) {
                if (local != null) {
                    syncMutationRecorder.recordUpsert(change.entity_type, change.entity_id, local, emitEvent = false)
                } else if (change.entity_type !in
                    setOf("translation_history", "managed_file")) {
                    syncMutationRecorder.recordDelete(change.entity_type, change.entity_id, emitEvent = false)
                }
                if (syncV2Dao.getOutboxEntry(change.entity_type, change.entity_id) != null) return false
            }
        }

        if (!alreadyIdentical || forceMemory) {
            if (change.entity_type == "memory_file") {
                val applied = if (change.operation == "delete") {
                    memoryRepository.deleteFromSync(change.entity_id, forceMemory)
                } else {
                    val payload = json.decodeFromString<MemorySyncPayload>(change.payload).validate()
                    require(payload.entityId == change.entity_id) { "记忆同步实体 ID 不匹配" }
                    memoryRepository.upsertFromSync(payload.toEntity(), forceMemory)
                }
                if (!applied) {
                    syncV2Dao.upsertInboxPending(SyncInboxPendingEntity(
                        entityType = change.entity_type,
                        entityId = change.entity_id,
                        revision = change.revision,
                        operation = change.operation,
                        payload = change.payload,
                        contentHash = remoteHash,
                        receivedAt = now,
                    ))
                    return false
                }
            } else if (!settingsAlreadyApplied) {
                withContext(RemoteSyncApplyContext) {
                    if (change.operation == "delete") {
                        applyRemoteDeleteLocally(change.entity_type, change.entity_id)
                    } else {
                        applyRemoteUpsertLocally(change.entity_type, change.entity_id, change.payload)
                    }
                }
            }
            if (fastCache.isSupported && change.entity_type !in setOf("memory_file", "managed_file")) {
                val seqAfterApply = fastCache.getDirtySeq(change.entity_type, change.entity_id)
                fastCache.clearDirtyIfSeq(change.entity_type, change.entity_id, seqAfterApply)
            }
        }

        syncV2Dao.upsertEntityState(
            SyncEntityStateEntity(
                entityType = change.entity_type,
                entityId = change.entity_id,
                lastSyncedRevision = change.revision,
                lastSyncedHash = remoteHash,
                deleted = change.operation == "delete",
                updatedAt = now,
            )
        )
        syncV2Dao.deleteInboxPending(change.entity_type, change.entity_id)
        return !alreadyIdentical
    }

    /**
     * 分批向 `/api/sync/v2/push` 提交本地 `sync_outbox` 队列，处理 `applied` / `merged` / `noop` / `busy` / `conflict`。
     */
    private suspend fun pushOutboxBatch(
        baseUrl: String,
        token: String,
        deviceId: String,
        deviceName: String,
        serverId: String,
        batch: List<SyncOutboxEntity>,
        autoMerge: Boolean = false,
    ): PushOutcome {
        val reqDto = SyncV2PushRequestDto(
            device_id = deviceId,
            device_name = deviceName,
            server_id = serverId,
            auto_merge = autoMerge,
            mutations = batch.map { item ->
                SyncV2MutationItemDto(
                    mutation_id = item.mutationId,
                    entity_type = item.entityType,
                    entity_id = item.entityId,
                    operation = item.operation,
                    base_revision = item.baseRevision,
                    payload = item.payload,
                    content_hash = item.contentHash,
                )
            },
        )
        val httpReq = Request.Builder()
            .url(buildUrl(baseUrl, "api/sync/v2/push"))
            .addHeader("Authorization", "Bearer $token")
            .post(json.encodeToString(reqDto).toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val respDto: SyncV2PushResponseDto = okHttpClient.newCall(httpReq).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) parseHttpError(resp.code, raw, "推送变更失败")
            json.decodeFromString(raw)
        }

        val byMutationId = batch.associateBy { it.mutationId }
        val now = System.currentTimeMillis()
        var pushedConvs = 0
        var pushedAssts = 0
        var pushedProvs = 0
        var conflicts = 0
        var mergedCount = 0
        val conflictFiles = LinkedHashSet<String>()

        for (res in respDto.results) {
            val outbox = byMutationId[res.mutation_id] ?: continue
            when (res.status) {
                "applied", "noop" -> {
                    runInTransaction {
                        syncV2Dao.upsertEntityState(
                            SyncEntityStateEntity(
                                entityType = outbox.entityType,
                                entityId = outbox.entityId,
                                lastSyncedRevision = res.revision,
                                lastSyncedHash = outbox.contentHash,
                                deleted = outbox.operation == "delete",
                                updatedAt = now,
                            )
                        )
                        val latest = syncV2Dao.getOutboxEntry(outbox.entityType, outbox.entityId)
                        if (latest?.mutationId == outbox.mutationId) {
                            syncV2Dao.deleteOutboxByMutationId(outbox.mutationId)
                        } else if (latest != null && latest.baseRevision == outbox.baseRevision) {
                            // 请求发出后又编辑了记忆：只确认已发送版本，新内容保留并接续刚确认的基线。
                            syncV2Dao.insertOrReplaceOutbox(latest.copy(baseRevision = res.revision))
                        }
                    }
                    coverage?.confirmLocal(outbox.entityType, outbox.entityId, outbox.payload.takeIf {
                        outbox.operation ==
                            "upsert"
                    })
                    if (res.status == "applied" && outbox.operation == "upsert") {
                        when (outbox.entityType) {
                            "conversation" -> pushedConvs++
                            "assistant" -> pushedAssts++
                            "provider" -> pushedProvs++
                        }
                    }
                }
                "merged" -> {
                    // 服务端已完成三方智能自动合并：直接无感落库合并后的权威版本，不产生冲突记录
                    mergedCount++
                    val serverOp = res.server_operation ?: "upsert"
                    val serverPayload = res.server_payload.orEmpty()
                    val serverHash = res.server_hash?.takeIf { it.isNotBlank() }
                        ?: CanonicalSyncHash.computeSemanticHash(outbox.entityType, serverPayload, localFilesDir)

                    if (serverOp != "delete" && serverPayload.isNotBlank()) {
                        conflictFiles.addAll(
                            CanonicalSyncHash.extractReferencedFilesFromEntity(
                                outbox.entityType,
                                serverPayload,
                                localFilesDir,
                            )
                        )
                    }

                    val latest = syncV2Dao.getOutboxEntry(outbox.entityType, outbox.entityId)
                    if (latest != null && latest.mutationId != outbox.mutationId) {
                        // 推送途中本地又有新编辑：推进基线版本，保留最新本地改动留待下一轮继续合并
                        syncV2Dao.upsertEntityState(
                            SyncEntityStateEntity(
                                entityType = outbox.entityType,
                                entityId = outbox.entityId,
                                lastSyncedRevision = res.revision,
                                lastSyncedHash = serverHash,
                                deleted = serverOp == "delete",
                                updatedAt = now,
                            )
                        )
                        if (latest.baseRevision == outbox.baseRevision) {
                            syncV2Dao.insertOrReplaceOutbox(latest.copy(baseRevision = res.revision))
                        }
                        continue
                    }

                    applyOrStageRemoteChange(
                        change = SyncV2ChangeItemDto(
                            revision = res.revision,
                            entity_type = outbox.entityType,
                            entity_id = outbox.entityId,
                            operation = if (serverOp == "delete") "delete" else "upsert",
                            payload = serverPayload,
                            content_hash = serverHash,
                            updated_at = now,
                        ),
                        remoteHash = serverHash,
                        now = now,
                        forceMemory = true,
                    )
                    syncV2Dao.deleteOutboxByMutationId(outbox.mutationId)
                    if (serverOp == "upsert") {
                        when (outbox.entityType) {
                            "conversation" -> pushedConvs++
                            "assistant" -> pushedAssts++
                            "provider" -> pushedProvs++
                        }
                    }
                }
                "busy" -> {
                    // Web 端当前正在流式生成此会话，保留在本地 outbox 待下次空闲自动重推
                    syncV2Dao.markOutboxRetry(outbox.id, res.message ?: "远端会话正在生成回复，稍后重试")
                }
                "conflict" -> {
                    conflicts++
                    val cid = res.conflict_id ?: Uuid.random().toString()
                    val serverOp = res.server_operation ?: "upsert"
                    val serverPayload = res.server_payload.orEmpty()
                    val serverHash = res.server_hash?.takeIf { it.isNotBlank() }
                        ?: CanonicalSyncHash.computeSemanticHash(outbox.entityType, serverPayload, localFilesDir)

                    saveLocalConflictRecord(
                        conflictId = cid,
                        entityType = outbox.entityType,
                        entityId = outbox.entityId,
                        operation = outbox.operation,
                        baseRevision = outbox.baseRevision,
                        serverRevision = res.revision,
                        localPayload = outbox.payload,
                        serverPayload = serverPayload,
                    )

                    if (serverOp != "delete" && serverPayload.isNotBlank()) {
                        conflictFiles.addAll(
                            CanonicalSyncHash.extractReferencedFilesFromEntity(
                                outbox.entityType,
                                serverPayload,
                                localFilesDir
                            )
                        )
                    }

                    if (syncV2Dao.getOutboxEntry(outbox.entityType, outbox.entityId)?.mutationId !=
                        outbox.mutationId) {
                        continue
                    }

                    // 将本地主记录对齐至服务端当前权威版本，本地差异副本已在双端 sync_conflicts 永久保护
                    applyOrStageRemoteChange(
                        change = SyncV2ChangeItemDto(
                            revision = res.revision,
                            entity_type = outbox.entityType,
                            entity_id = outbox.entityId,
                            operation = if (serverOp == "delete") "delete" else "upsert",
                            payload = serverPayload,
                            content_hash = serverHash,
                            updated_at = now,
                        ),
                        remoteHash = serverHash,
                        now = now,
                        forceMemory = true,
                    )
                    syncV2Dao.deleteOutboxByMutationId(outbox.mutationId)
                }
            }
        }

        return PushOutcome(
            pushedConversations = pushedConvs,
            pushedAssistants = pushedAssts,
            pushedProviders = pushedProvs,
            conflicts = conflicts,
            mergedCount = mergedCount,
            currentRevision = respDto.current_revision,
            conflictServerFiles = conflictFiles,
        )
    }

    private suspend fun saveLocalConflictRecord(
        conflictId: String,
        entityType: String,
        entityId: String,
        operation: String,
        baseRevision: Long,
        serverRevision: Long,
        localPayload: String,
        serverPayload: String,
    ) {
        val title = extractDisplayTitle(entityType, localPayload.ifBlank { serverPayload }, entityId)
        syncV2Dao.upsertConflict(
            SyncConflictEntity(
                id = conflictId,
                entityType = entityType,
                entityId = entityId,
                title = title,
                operation = operation,
                baseRevision = baseRevision,
                serverRevision = serverRevision,
                localPayload = localPayload,
                serverPayload = serverPayload,
                resolved = false,
                createdAt = System.currentTimeMillis(),
            )
        )
    }

    private fun extractDisplayTitle(entityType: String, payloadJson: String, fallbackId: String): String {
        if (payloadJson.isNotBlank()) {
            val obj = runCatching { json.parseToJsonElement(payloadJson) as? JsonObject }.getOrNull()
            if (entityType == "file_asset" || entityType == "managed_file") {
                ((obj?.get("path") ?: obj?.get("relativePath")) as? JsonPrimitive)?.content
                    ?.substringAfterLast('/')?.takeIf { it.isNotBlank() }?.let { return it }
            }
            val candidate = ((obj?.get("title") ?: obj?.get("name")) as? JsonPrimitive)
                ?.takeIf { it.isString }
                ?.content
                ?.trim()
            if (!candidate.isNullOrEmpty()) return candidate
        }
        if (entityType == "memory_file") {
            return runCatching { json.decodeFromString<MemorySyncPayload>(payloadJson).path }.getOrDefault(fallbackId)
        }
        return "$entityType:$fallbackId"
    }

    private data class LocalDiffOutcome(
        val referencedFiles: Set<String> = emptySet(),
        val scannedFullSnapshot: Boolean = false,
    )

    private data class MissingConversationReplay(
        val cursor: Long,
        val entityIds: Set<String>,
    )

    private suspend fun resolveSshWorkspaceIds(): Set<String> =
        coverage?.sshWorkspaceIds()
            ?: database?.workspaceDao()?.getAll()?.filter { it.isSsh() }?.mapTo(HashSet()) { it.id }
            ?: emptySet()

    /**
     * 采集当前本地全部 9 类同步实体的可移植 JSON 快照映射 `(entityType, entityId) -> portableJson`。
     */
    private suspend fun collectLocalEntitySnapshotMap(
        refreshWorkspaces: Boolean = true,
        sshWorkspaceIds: Set<String>? = null,
    ): Map<Pair<String, String>, String> {
        val currentSettings = settingsStore.awaitLoaded()
        val sshIds = sshWorkspaceIds ?: resolveSshWorkspaceIds()
        val result = LinkedHashMap<Pair<String, String>, String>()

        // 1. Assistants
        currentSettings.assistants.forEach { asst ->
            val portable = asst.toPortableAttachmentPaths(localFilesDir)
            result["assistant" to asst.id.toString()] = json.encodeToString(portable)
        }

        // 2. Providers
        currentSettings.providers.forEach { prov ->
            result["provider" to prov.id.toString()] = json.encodeToString(prov)
        }

        // 3. Extra Settings (11 keys)
        buildExtraSettingsMap(currentSettings).forEach { (k, payloadStr) ->
            result["extra_setting" to k] = payloadStr
        }

        // 4. Folders
        folderDAO.getAllFolders().forEach { f ->
            result["folder" to f.id] = json.encodeToString(FolderSyncV2Payload.fromEntity(f, f.createAt))
        }

        // 5. Conversations
        conversationBridge.getAllConversationIds().forEach { idStr ->
            val conv = runCatching { Uuid.parse(idStr) }.getOrNull()?.let { uuid ->
                conversationBridge.loadConversation(uuid)
            } ?: return@forEach
            // 尚未产生实际内容的空白草稿会话不参与云端同步
            if (conv.title.isBlank() && conv.messageNodes.isEmpty()) return@forEach
            val portable = portableConversation(conv, sshIds)
            result["conversation" to idStr] = json.encodeToString(portable)
        }

        // 6. Favorites
        favoriteDAO.getAllFavorites().forEach { fav ->
            result["favorite" to fav.id] = json.encodeToString(FavoriteSyncV2Payload.fromEntity(fav))
        }

        // 7. Media Creation Sessions / Nodes / Records
        mediaCreationDAO.getAllSessions().forEach { s ->
            result["media_session" to s.id] = json.encodeToString(MediaSessionSyncV2Payload.fromEntity(s))
        }
        mediaCreationDAO.getAllNodes().forEach { n ->
            result["media_node" to n.id] = json.encodeToString(MediaNodeSyncV2Payload.fromEntity(n))
        }
        mediaCreationDAO.getAllRecords().forEach { r ->
            result["media_record" to r.id] = json.encodeToString(MediaRecordSyncV2Payload.fromEntity(r))
        }

        memoryRepository.getAllFiles().forEach { file ->
            val payload = MemorySyncPayload.fromEntity(file).validate()
            result["memory_file" to payload.entityId] = json.encodeToString(payload)
        }
        coverage?.snapshot(refreshWorkspaces)?.let { result.putAll(it) }
        return result
    }

    private suspend fun loadSingleRoomEntityPayload(
        entityType: String,
        entityId: String,
        sshWorkspaceIds: Set<String>,
    ): String? = when (entityType) {
        "conversation" -> {
            val uuid = runCatching { Uuid.parse(entityId) }.getOrNull() ?: return null
            val conv = conversationBridge.loadConversation(uuid) ?: return null
            if (conv.title.isBlank() && conv.messageNodes.isEmpty()) return null
            json.encodeToString(portableConversation(conv, sshWorkspaceIds))
        }
        "folder" -> folderDAO.getFolderById(entityId)?.let {
            json.encodeToString(FolderSyncV2Payload.fromEntity(it, it.createAt))
        }
        "favorite" -> favoriteDAO.getById(entityId)?.let {
            json.encodeToString(FavoriteSyncV2Payload.fromEntity(it))
        }
        "media_session" -> mediaCreationDAO.getSession(entityId)?.let {
            json.encodeToString(MediaSessionSyncV2Payload.fromEntity(it))
        }
        "media_node" -> mediaCreationDAO.getNode(entityId)?.let {
            json.encodeToString(MediaNodeSyncV2Payload.fromEntity(it))
        }
        "media_record" -> mediaCreationDAO.getRecord(entityId)?.let {
            json.encodeToString(MediaRecordSyncV2Payload.fromEntity(it))
        }
        in ExtendedSyncTypes.all -> coverage?.snapshotEntity(entityType, entityId)
        else -> null
    }

    /**
     * 对比本地当前快照与 `sync_entity_state` 基线，把所有未入队的新增、修改与删除补入 `sync_outbox`。
     * 启用 `useFastDirtyPath` 时，仅读取并哈希 `sync_local_dirty` 标记的变更实体与轻量级设置/文件缓存，
     * 避免在手表等低功耗设备上每次全量反序列化所有历史会话。
     */
    private suspend fun enqueueLocalDiffIntoOutbox(
        includeRoomEntities: Boolean,
        useFastDirtyPath: Boolean = false,
        refreshWorkspaces: Boolean = true,
        sshWorkspaceIds: Set<String>? = null,
        replayingConversationIds: Set<String> = emptySet(),
    ): LocalDiffOutcome {
        val currentSettings = settingsStore.awaitLoaded()
        val statesByKey = syncV2Dao.getAllEntityStates().associateBy { it.entityType to it.entityId }
        val checkedTypes = if (includeRoomEntities) {
            setOf(
                "assistant",
                "provider",
                "folder",
                "conversation",
                "favorite",
                "memory_file",
                "media_session",
                "media_node",
                "media_record",
            ) + (if (coverage != null) {
                ExtendedSyncTypes.all - setOf("translation_history", "managed_file")
            } else {
                emptySet()
            })
        } else {
            setOf("assistant", "provider")
        }

        if (includeRoomEntities && useFastDirtyPath && fastCache.isSupported) {
            val liveRoomKeys = fastCache.loadLiveEntityKeys(
                includeExtended = coverage != null,
                memoryEntityIdOf = MemorySyncPayload::entityId,
                pathIdOf = SyncCoverageStore::pathId,
                isResourcePath = ExtendedSyncTypes::isResourcePath,
            )
            val filesAndPrefs = if (coverage != null) coverage.snapshotFilesAndPrefs() else emptyMap()
            if (liveRoomKeys != null && filesAndPrefs != null) {
                val dirtyEntries = fastCache.getDirtyEntries()
                val sshIds = sshWorkspaceIds ?: resolveSshWorkspaceIds()
                val snapshotToCheck = LinkedHashMap<Pair<String, String>, String>()
                val settingsKeys = HashSet<Pair<String, String>>()

                currentSettings.assistants.forEach { asst ->
                    val key = "assistant" to asst.id.toString()
                    settingsKeys.add(key)
                    snapshotToCheck[key] = json.encodeToString(asst.toPortableAttachmentPaths(localFilesDir))
                }
                currentSettings.providers.forEach { prov ->
                    val key = "provider" to prov.id.toString()
                    settingsKeys.add(key)
                    snapshotToCheck[key] = json.encodeToString(prov)
                }
                buildExtraSettingsMap(currentSettings).forEach { (k, v) ->
                    val key = "extra_setting" to k
                    settingsKeys.add(key)
                    snapshotToCheck[key] = v
                }

                snapshotToCheck.putAll(filesAndPrefs)

                val scanMemoryFiles = dirtyEntries.any { it.entityType == "memory_file" } ||
                    liveRoomKeys.any {
                        it.first == "memory_file" &&
                            (statesByKey[it] == null || statesByKey[it]?.deleted == true)
                    }
                if (scanMemoryFiles) {
                    memoryRepository.getAllFiles().forEach { file ->
                        val payload = MemorySyncPayload.fromEntity(file).validate()
                        snapshotToCheck["memory_file" to payload.entityId] = json.encodeToString(payload)
                    }
                }

                val scanManagedFiles = coverage != null && (
                    dirtyEntries.any { it.entityType == "managed_file" } ||
                        liveRoomKeys.any {
                            it.first == "managed_file" &&
                                (statesByKey[it] == null || statesByKey[it]?.deleted == true)
                        }
                    )
                if (scanManagedFiles) {
                    database?.syncCoverageDao()?.managedFiles()
                        ?.filter { ExtendedSyncTypes.isResourcePath(it.relativePath) }
                        ?.forEach { managed ->
                            val payload = JsonObject(
                                (json.encodeToJsonElement(managed) as JsonObject) - "id"
                            ).toString()
                            snapshotToCheck["managed_file" to SyncCoverageStore.pathId(managed.relativePath)] = payload
                        }
                }

                val nonSentinelRoomTypes = setOf(
                    "folder",
                    "conversation",
                    "favorite",
                    "media_session",
                    "media_node",
                    "media_record",
                    "workspace",
                    "usage_record",
                    "translation_history",
                    "gen_media",
                    "memory_progress",
                )
                val candidateRoomKeys = LinkedHashSet<Pair<String, String>>()
                for (entry in dirtyEntries) {
                    if (entry.entityType in nonSentinelRoomTypes) {
                        candidateRoomKeys.add(entry.entityType to entry.entityId)
                    }
                }
                for (key in liveRoomKeys) {
                    if (key.first in nonSentinelRoomTypes) {
                        val st = statesByKey[key]
                        if (st == null || st.deleted) {
                            candidateRoomKeys.add(key)
                        }
                    }
                }

                for ((entityType, entityId) in candidateRoomKeys) {
                    if (isUnavailable(entityType, entityId)) continue
                    val raw = loadSingleRoomEntityPayload(entityType, entityId, sshIds)
                    if (raw != null) {
                        snapshotToCheck[entityType to entityId] = raw
                    } else if (entityType !in setOf("translation_history", "managed_file") &&
                        !(entityType == "conversation" && entityId in replayingConversationIds)) {
                        val state = statesByKey[entityType to entityId]
                        if ((state != null && !state.deleted) ||
                            syncV2Dao.getOutboxEntry(entityType, entityId) != null) {
                            syncMutationRecorder.recordDelete(entityType, entityId, emitEvent = false)
                        }
                    }
                }

                val localRefFiles = LinkedHashSet<String>()
                for ((key, rawJson) in snapshotToCheck) {
                    val (entityType, entityId) = key
                    val (norm, hash) = CanonicalSyncHash.normalizeAndComputeHash(entityType, rawJson, localFilesDir)
                    val state = statesByKey[key]
                    if (state == null || state.deleted || state.lastSyncedHash != hash) {
                        syncMutationRecorder.recordNormalizedUpsert(entityType, entityId, norm, hash, emitEvent = false)
                        localRefFiles.addAll(
                            CanonicalSyncHash.extractReferencedFilesFromEntity(entityType, norm, localFilesDir)
                        )
                    }
                }

                val allLiveKeys = HashSet<Pair<String, String>>(
                    liveRoomKeys.size + settingsKeys.size + filesAndPrefs.size
                )
                allLiveKeys.addAll(liveRoomKeys)
                allLiveKeys.addAll(settingsKeys)
                allLiveKeys.addAll(filesAndPrefs.keys)

                for ((key, state) in statesByKey) {
                    // 本地清理缓存、手动删磁盘附件或开启“仅保留7天内附件”导致的本地文件缺失，
                    // 绝不可自动推断为云端 file_asset / managed_file 删除，保护云端与其他设备清单
                    if (!state.deleted && key.first in checkedTypes && key !in allLiveKeys &&
                        key.first !in setOf("file_asset", "managed_file") &&
                        !(key.first == "conversation" && key.second in replayingConversationIds) &&
                        !isUnavailable(key.first, key.second)) {
                        syncMutationRecorder.recordDelete(key.first, key.second, emitEvent = false)
                    }
                }

                fastCache.clearDirtyEntries(dirtyEntries)
                return LocalDiffOutcome(referencedFiles = localRefFiles, scannedFullSnapshot = false)
            }
        }

        val dirtyBeforeFullScan = if (includeRoomEntities && fastCache.isSupported) {
            fastCache.getDirtyEntries()
        } else {
            emptyList()
        }

        val snapshotMap = if (includeRoomEntities) {
            collectLocalEntitySnapshotMap(
                refreshWorkspaces = refreshWorkspaces,
                sshWorkspaceIds = sshWorkspaceIds,
            )
        } else {
            val map = LinkedHashMap<Pair<String, String>, String>()
            currentSettings.assistants.forEach { asst ->
                map["assistant" to asst.id.toString()] =
                    json.encodeToString(asst.toPortableAttachmentPaths(localFilesDir))
            }
            currentSettings.providers.forEach { prov ->
                map["provider" to prov.id.toString()] = json.encodeToString(prov)
            }
            buildExtraSettingsMap(currentSettings).forEach { (k, v) ->
                map["extra_setting" to k] = v
            }
            map
        }

        val localRefFiles = LinkedHashSet<String>()
        // 1. 新增或修改项
        for ((key, rawJson) in snapshotMap) {
            val (entityType, entityId) = key
            val (norm, hash) = CanonicalSyncHash.normalizeAndComputeHash(entityType, rawJson, localFilesDir)
            val state = statesByKey[key]
            if (state == null || state.deleted || state.lastSyncedHash != hash) {
                syncMutationRecorder.recordNormalizedUpsert(entityType, entityId, norm, hash, emitEvent = false)
            }
            if (includeRoomEntities) {
                localRefFiles.addAll(
                    CanonicalSyncHash.extractReferencedFilesFromEntity(entityType, norm, localFilesDir)
                )
            }
        }

        // 2. 已在基线中存在但本地当前已删除的项（例如删除了某个自定义助手或提供商）
        // 排除 file_asset / managed_file：清理本机磁盘附件或按 7 天窗口跳过下载绝不向云端传播删除
        for ((key, state) in statesByKey) {
            if (!state.deleted && key.first in checkedTypes && key !in snapshotMap &&
                key.first !in setOf("file_asset", "managed_file") &&
                !(key.first == "conversation" && key.second in replayingConversationIds) &&
                !isUnavailable(key.first, key.second)) {
                syncMutationRecorder.recordDelete(key.first, key.second, emitEvent = false)
            }
        }

        if (dirtyBeforeFullScan.isNotEmpty()) {
            fastCache.clearDirtyEntries(dirtyBeforeFullScan)
        }
        return LocalDiffOutcome(referencedFiles = localRefFiles, scannedFullSnapshot = includeRoomEntities)
    }

    private fun portableConversation(
        conversation: Conversation,
        sshWorkspaceIds: Set<String>,
    ): Conversation {
        val portable = conversation.toPortableAttachmentPaths(localFilesDir)
        val wsId = conversation.config?.workspaceId?.toString().orEmpty()
        return if (coverage != null && wsId !in sshWorkspaceIds) {
            portable.copy(workspaceCwd = null)
        } else {
            portable
        }
    }

    private fun buildExtraSettingsMap(settings: Settings): Map<String, String> =
        SyncSettingsContract.buildExtraSettings(settings, json, localFilesDir)

    private suspend fun applySettingsBatch(changes: List<SyncV2ChangeItemDto>, initial: Boolean): Set<Pair<String, String>> {
        val eligible = mutableListOf<SyncV2ChangeItemDto>()
        for (change in changes) {
            if (change.entity_type !in setOf("assistant", "provider", "extra_setting")) continue
            if (!initial && syncV2Dao.getOutboxEntry(change.entity_type, change.entity_id) != null) continue
            eligible.add(change)
        }
        if (eligible.isNotEmpty()) {
            val batch = eligible.map {
                SyncSettingsContract.Change(
                    it.entity_type,
                    it.entity_id,
                    it.operation,
                    it.payload
                )
            }
            withContext(RemoteSyncApplyContext) {
                settingsStore.update { current ->
                    SyncSettingsContract.applyChanges(
                        current,
                        batch,
                        json,
                        localFilesDir
                    )
                }
            }
        }
        return eligible.mapTo(HashSet()) { it.entity_type to it.entity_id }
    }

    // ==================== 本地实体原子应用（均运行于 RemoteSyncApplyContext 下） ====================

    private suspend fun applyRemoteUpsertLocally(
        entityType: String,
        entityId: String,
        payloadJson: String,
    ) {
        require(payloadJson.isNotBlank()) { "同步负载为空" }
        if (entityType in ExtendedSyncTypes.all) {
            requireNotNull(coverage) { "当前客户端不支持该同步实体：$entityType" }.apply(entityType, entityId, payloadJson)
            return
        }
        when (entityType) {
            "conversation" -> {
                val remoteConv = decodeRemoteConversation(payloadJson)
                var localized = remoteConv.toLocalizedAttachmentPaths(localFilesDir)
                if (coverage != null &&
                    database?.workspaceDao()?.getById(remoteConv.config?.workspaceId?.toString().orEmpty())?.isSsh() !=
                    true) {
                    localized =
                        localized.copy(workspaceCwd = conversationBridge.loadConversation(remoteConv.id)?.workspaceCwd)
                }
                conversationBridge.applyRemoteSyncedConversation(localized)
            }
            "folder" -> {
                val dto = runCatching { json.decodeFromString<FolderSyncV2Payload>(payloadJson) }.getOrNull() ?: return
                val existing = folderDAO.getFolderById(dto.id)
                if (existing == null) {
                    folderDAO.insert(dto.toEntity())
                } else {
                    folderDAO.update(
                        existing.copy(
                            assistantId = dto.assistantId.ifEmpty { existing.assistantId },
                            name = dto.name,
                            sortIndex = dto.sortIndex,
                        )
                    )
                }
            }
            "assistant", "provider", "extra_setting" -> {
                settingsStore.update { current ->
                    SyncSettingsContract.applyChanges(
                        current,
                        listOf(SyncSettingsContract.Change(entityType, entityId, "upsert", payloadJson)),
                        json,
                        localFilesDir,
                    )
                }
            }
            "memory_file" -> {
                val payload = json.decodeFromString<MemorySyncPayload>(payloadJson).validate()
                require(payload.entityId == entityId) { "记忆同步实体 ID 不匹配" }
                memoryRepository.upsertFromSync(payload.toEntity(), force = true)
            }
            "favorite" -> {
                val dto =
                    runCatching { json.decodeFromString<FavoriteSyncV2Payload>(payloadJson) }.getOrNull() ?: return
                favoriteDAO.upsert(dto.toEntity())
            }
            "media_session" -> {
                val norm = CanonicalSyncHash.normalizeEntityPayload("media_session", payloadJson, localFilesDir)
                val dto = runCatching { json.decodeFromString<MediaSessionSyncV2Payload>(norm) }.getOrNull() ?: return
                // 使用 @Upsert，绝不触发 ON DELETE CASCADE 清空子表 node / record！
                mediaCreationDAO.insertSession(dto.toEntity())
            }
            "media_node" -> {
                val dto =
                    runCatching { json.decodeFromString<MediaNodeSyncV2Payload>(payloadJson) }.getOrNull() ?: return
                // 外键安全检查：父 session 存在时才写入，防止孤儿节点外键异常
                if (mediaCreationDAO.getSession(dto.sessionId) != null) {
                    mediaCreationDAO.upsertNode(dto.toEntity())
                } else {
                    logWarn("Skipping orphan media_node ${dto.id} because session ${dto.sessionId} is absent")
                }
            }
            "media_record" -> {
                val norm = CanonicalSyncHash.normalizeEntityPayload("media_record", payloadJson, localFilesDir)
                val dto = runCatching { json.decodeFromString<MediaRecordSyncV2Payload>(norm) }.getOrNull() ?: return
                if (mediaCreationDAO.getSession(dto.sessionId) != null &&
                    mediaCreationDAO.getNode(dto.nodeId) != null) {
                    mediaCreationDAO.upsertRecord(dto.toEntity())
                } else {
                    logWarn("Skipping orphan media_record ${dto.id} because parent session/node is absent")
                }
            }
            else -> error("当前客户端不支持该同步实体：$entityType")
        }
    }

    private fun decodeRemoteConversation(payloadJson: String): Conversation {
        val root = json.parseToJsonElement(payloadJson) as? JsonObject
            ?: error("会话同步负载必须是 JSON 对象")
        val nodes = root["messageNodes"] as? JsonArray ?: return json.decodeFromJsonElement(root)
        val localizedNodes = JsonArray(nodes.map { nodeElement ->
            val node = nodeElement as? JsonObject ?: return@map nodeElement
            val messages = node["messages"] as? JsonArray ?: return@map nodeElement
            val localizedMessages = JsonArray(messages.map { messageElement ->
                val message = messageElement as? JsonObject ?: return@map messageElement
                val localized = message.toMutableMap()
                for (field in listOf("createdAt", "finishedAt")) {
                    message[field]?.let { value ->
                        localized[field] = localizedMessageDateTime(value)
                    }
                }
                JsonObject(localized)
            })
            JsonObject(node + ("messages" to localizedMessages))
        })
        return json.decodeFromJsonElement(JsonObject(root + ("messageNodes" to localizedNodes)))
    }

    private fun localizedMessageDateTime(value: JsonElement): JsonElement {
        val primitive = value as? JsonPrimitive ?: return value
        if (!primitive.isString) return value
        val localDateTime = runCatching {
            OffsetDateTime.parse(primitive.content)
                .atZoneSameInstant(ZoneId.systemDefault())
                .toLocalDateTime()
                .toString()
        }.getOrNull() ?: return value
        return JsonPrimitive(localDateTime)
    }

    private suspend fun applyRemoteDeleteLocally(entityType: String, entityId: String) {
        if (entityType in ExtendedSyncTypes.all) {
            requireNotNull(coverage) { "当前客户端不支持该同步实体：$entityType" }.apply(entityType, entityId, null)
            return
        }
        when (entityType) {
            "conversation" -> {
                val convId = runCatching { Uuid.parse(entityId) }.getOrNull() ?: return
                conversationBridge.applyRemoteDeletedConversation(convId)
            }
            "folder" -> {
                val folderId = runCatching { Uuid.parse(entityId) }.getOrNull() ?: return
                conversationBridge.deleteFolder(folderId)
            }
            "assistant", "provider", "extra_setting" -> {
                settingsStore.update { current ->
                    SyncSettingsContract.applyChanges(
                        current,
                        listOf(SyncSettingsContract.Change(entityType, entityId, "delete", "")),
                        json,
                        localFilesDir,
                    )
                }
            }
            "memory_file" -> {
                memoryRepository.deleteFromSync(entityId, force = true)
            }
            "favorite" -> {
                favoriteDAO.deleteById(entityId)
            }
            "media_record" -> {
                mediaCreationDAO.deleteRecord(entityId)
            }
            "media_node" -> {
                mediaCreationDAO.deleteNode(entityId)
            }
            "media_session" -> {
                mediaCreationDAO.deleteSession(entityId)
            }
            else -> error("当前客户端不支持该同步实体：$entityType")
        }
    }

    private suspend fun resolveProtectedPermanentBlobPaths(): Set<String> {
        val dao = database?.syncCoverageDao() ?: return emptySet()
        val protected = HashSet<String>()
        runCatching {
            dao.resources().forEach { res ->
                if (res.deleted || res.payload.isBlank()) return@forEach
                when (res.entityType) {
                    "skill_bundle" -> {
                        runCatching {
                            json.decodeFromString<me.rerere.rikkahub.data.sync.v2.SkillBundleSyncPayload>(res.payload)
                                .files.forEach { protected.add(it.blobPath) }
                        }
                    }
                    "file_asset" -> {
                        runCatching {
                            val blob = json.decodeFromString<me.rerere.rikkahub.data.sync.v2.SyncBlobFile>(res.payload)
                            if (blob.path.substringBefore('/') in PERMANENT_ATTACHMENT_DIRS) {
                                protected.add(blob.blobPath)
                            }
                        }
                    }
                }
            }
        }
        return protected
    }

    private fun isProtectedPermanentAttachment(relPath: String, protectedBlobs: Set<String>): Boolean {
        val topDir = relPath.substringBefore('/')
        return topDir in PERMANENT_ATTACHMENT_DIRS || relPath in protectedBlobs
    }

    private fun fetchRemoteFilesMeta(
        baseUrl: String,
        token: String,
        paths: List<String>,
    ): Map<String, FileMetaItemDto> {
        if (paths.isEmpty()) return emptyMap()
        val result = HashMap<String, FileMetaItemDto>(paths.size)
        for (chunk in paths.chunked(FILE_CHECK_BATCH_LIMIT)) {
            val req = Request.Builder()
                .url(buildUrl(baseUrl, "api/sync/files/meta"))
                .addHeader("Authorization", "Bearer $token")
                .post(json.encodeToString(FilesMetaRequestDto(chunk)).toRequestBody(JSON_MEDIA_TYPE))
                .build()
            runCatching {
                okHttpClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val dto = json.decodeFromString<FilesMetaResponseDto>(resp.body?.string().orEmpty())
                        result.putAll(dto.files)
                    }
                }
            }.onFailure { err ->
                if (err is CancellationException) throw err
                logWarn("Fetch remote files meta failed", err)
            }
        }
        return result
    }

    /**
     * 手动清理超过 [olderThanDays] 天且已确认安全备份至当前云端的本机大附件缓存。
     * 绝不自动调用、绝不删除云端文件、绝不删除头像/字体/技能包，也绝不删除尚未确认上传成功的本地新文件。
     */
    suspend fun cleanOldUploadedAttachments(
        config: SyncServerConfig,
        olderThanDays: Int = 7,
    ): Result<LocalAttachmentCleanupResult> = withContext(Dispatchers.IO) {
        runCatching {
            syncMutex.withLock {
                val (baseUrl, token) = validateConfigOrThrow(config)
                val serverInfo = fetchServerInfo(baseUrl, token)
                val serverId = serverInfo.server_id
                val cutoffMs = System.currentTimeMillis() - olderThanDays.coerceAtLeast(1) * 24L * 60L * 60L * 1000L
                val protectedBlobs = resolveProtectedPermanentBlobPaths()
                val pendingUploads = syncV2Dao.getFileQueueByDirection("upload").mapTo(HashSet()) { it.relativePath }
                val diskCache = HashMap(fastCache.getAllFileCache())

                val candidateDirs = listOf(
                    FileFolders.UPLOAD,
                    FileFolders.MEDIA_CREATION,
                    "images",
                    "sync_blobs",
                )
                val candidates = mutableListOf<Triple<String, File, String>>()
                val needRemoteVerify = mutableListOf<FileCheckItemDto>()

                for (dirName in candidateDirs) {
                    val dir = File(localFilesDir, dirName)
                    if (!dir.isDirectory) continue
                    dir.walkTopDown()
                        .filter { it.isFile && !it.name.startsWith(".sync_") && !it.name.endsWith(".tmp") }
                        .forEach { file ->
                            val rel = file.relativeTo(localFilesDir).invariantSeparatorsPath
                            if (!AttachmentPathNormalizer.isManagedRelativePath(rel)) return@forEach
                            if (isProtectedPermanentAttachment(rel, protectedBlobs)) return@forEach
                            if (rel in pendingUploads) return@forEach
                            val mod = file.lastModified()
                            if (mod <= 0L || mod >= cutoffMs) return@forEach

                            val size = file.length()
                            val cached = diskCache[rel]
                            val sha = if (cached != null && cached.size == size && cached.modified == mod && cached.sha256.isNotBlank()) {
                                cached.sha256
                            } else {
                                runCatching { CanonicalSyncHash.sha256File(file) }.getOrDefault("")
                            }
                            if (sha.isBlank()) return@forEach
                            candidates.add(Triple(rel, file, sha))
                            val alreadyVerified = cached != null &&
                                cached.verifiedServerId == serverId &&
                                cached.verifiedSha256 == sha &&
                                cached.verifiedSize == size
                            if (!alreadyVerified) {
                                needRemoteVerify.add(FileCheckItemDto(path = rel, hash = sha, size = size))
                            }
                        }
                }

                // 未验证过的候选文件先向服务端二次确认存在且哈希一致，绝不误删云端缺失的本地文件
                val missingOnServer = HashSet<String>()
                var verifyFailed = false
                for (chunk in needRemoteVerify.chunked(FILE_CHECK_BATCH_LIMIT)) {
                    val req = Request.Builder()
                        .url(buildUrl(baseUrl, "api/sync/files/check"))
                        .addHeader("Authorization", "Bearer $token")
                        .post(json.encodeToString(FilesCheckRequestDto(chunk)).toRequestBody(JSON_MEDIA_TYPE))
                        .build()
                    runCatching {
                        okHttpClient.newCall(req).execute().use { resp ->
                            if (!resp.isSuccessful) error("HTTP ${resp.code}")
                            val dto = json.decodeFromString<FilesCheckResponseDto>(resp.body?.string().orEmpty())
                            missingOnServer.addAll(dto.missing_paths)
                        }
                    }.onFailure {
                        verifyFailed = true
                    }
                }

                val unverifiedPaths = if (verifyFailed) needRemoteVerify.mapTo(HashSet()) { it.path } else missingOnServer
                var deletedFiles = 0
                var freedBytes = 0L
                var skippedUnverified = 0
                for ((rel, file, _) in candidates) {
                    if (rel in unverifiedPaths) {
                        skippedUnverified++
                        continue
                    }
                    val size = file.length()
                    if (file.delete()) {
                        deletedFiles++
                        freedBytes += size
                        syncV2Dao.deleteFileQueue("download", rel)
                    }
                }
                LocalAttachmentCleanupResult(
                    deletedFiles = deletedFiles,
                    freedBytes = freedBytes,
                    skippedUnverified = skippedUnverified,
                )
            }
        }
    }

    /**
     * 按需拉取单个受管附件（独立于 syncMutex，不阻塞或被后台全量同步卡住）。
     * 采用 `.sync_dl_<uuid>.tmp` + `fd.sync()` + 原子重命名落盘，进程强杀绝不残留半截损坏文件。
     */
    suspend fun downloadManagedFileOnDemand(
        config: SyncServerConfig,
        relPath: String,
    ): OnDemandDownloadResult = withContext(Dispatchers.IO) {
        require(AttachmentPathNormalizer.isManagedRelativePath(relPath)) {
            "非法受管附件路径: $relPath"
        }
        val destFile = File(localFilesDir, relPath)
        if (isManagedFileLocallyReady(relPath, destFile)) {
            runCatching { syncV2Dao.deleteFileQueue("download", relPath) }
            return@withContext OnDemandDownloadResult.ALREADY_EXISTS
        }
        val (baseUrl, token) = validateConfigOrThrow(config)
        val asset = coverage?.managedAsset(relPath)
        val downloaded = if (asset == null) {
            downloadFileAtomically(baseUrl, token, relPath, destFile)
        } else {
            downloadFileAtomically(
                baseUrl, token, asset.blobPath, File(localFilesDir, asset.blobPath), fallbackPath = relPath
            ) && coverage?.installManagedAsset(asset) == true
        }
        if (downloaded) {
            runCatching { syncV2Dao.deleteFileQueue("download", relPath) }
            OnDemandDownloadResult.DOWNLOADED
        } else {
            OnDemandDownloadResult.NOT_FOUND
        }
    }

    /**
     * 清理上次异常退出或被系统强杀遗留的 `.sync_dl_*.tmp` 未完成下载碎片。
     * 仅删除创建时间早于 [olderThanMs] 且不在当前活跃下载集合中的临时文件，对正在进行的下载零干扰。
     */
    fun cleanupOrphanDownloadTempFiles(olderThanMs: Long): Int {
        val managedDirs = listOf(
            FileFolders.UPLOAD,
            FileFolders.MEDIA_CREATION,
            "sync_blobs",
            FileFolders.FONTS,
            "avatar",
            "images",
            FileFolders.SKILLS,
        )
        var cleaned = 0
        for (dirName in managedDirs) {
            val dir = File(localFilesDir, dirName)
            if (!dir.isDirectory) continue
            runCatching {
                dir.walkTopDown()
                    .filter { it.isFile && it.name.startsWith(".sync_dl_") && it.name.endsWith(".tmp") }
                    .forEach { file ->
                        if (file.absolutePath in activeDownloadTempFiles) return@forEach
                        val modified = file.lastModified()
                        if (modified in 1L until olderThanMs && file.delete()) {
                            cleaned++
                        }
                    }
            }
        }
        return cleaned
    }

    private fun isManagedFileLocallyReady(relPath: String, file: File): Boolean {
        if (!file.isFile) return false
        return if (relPath.startsWith("sync_blobs/")) {
            runCatching { CanonicalSyncHash.sha256File(file) == relPath.substringAfterLast('/') }.getOrDefault(false)
        } else {
            file.length() > 0L
        }
    }

    // ==================== 附件原子同步与断点续传 ====================

    private suspend fun syncAttachments(
        baseUrl: String,
        token: String,
        serverId: String,
        syncFilesEnabled: Boolean,
        attachmentDownloadPolicy: AttachmentDownloadPolicy,
        serverSupportsFileMeta: Boolean,
        newlyReferencedRelPaths: Set<String>,
        scanAllLocalMissing: Boolean,
        onProgress: (String) -> Unit,
    ): AttachmentSyncOutcome {
        val now = System.currentTimeMillis()
        val downloadCandidates = LinkedHashSet<String>()
        newlyReferencedRelPaths.filterTo(downloadCandidates) { AttachmentPathNormalizer.isManagedRelativePath(it) }

        if (scanAllLocalMissing) {
            collectAllReferencedManagedPathsFromLocalEntities().filterTo(downloadCandidates) {
                AttachmentPathNormalizer.isManagedRelativePath(it)
            }
        } else {
            for (conflict in syncV2Dao.getUnresolvedConflicts()) {
                for (payload in listOf(conflict.localPayload, conflict.serverPayload)) {
                    CanonicalSyncHash.extractReferencedFilesFromEntity(conflict.entityType, payload, localFilesDir)
                        .filterTo(downloadCandidates) { AttachmentPathNormalizer.isManagedRelativePath(it) }
                }
            }
        }

        val diskCache = HashMap(fastCache.getAllFileCache())
        val pendingCacheWrites = LinkedHashMap<String, SyncLocalFastCache.CachedFileEntry>()

        fun cachedOrComputeSha(rel: String, file: File): String {
            val size = file.length()
            val mod = file.lastModified()
            val cached = diskCache[rel]
            if (cached != null && cached.size == size && cached.modified == mod && cached.sha256.isNotBlank()) {
                return cached.sha256
            }
            val sha = runCatching { CanonicalSyncHash.sha256File(file) }.getOrDefault("")
            if (sha.isNotBlank()) {
                val entry = SyncLocalFastCache.CachedFileEntry(
                    path = rel,
                    size = size,
                    modified = mod,
                    sha256 = sha,
                    blobPath = cached?.blobPath.orEmpty(),
                    blobModified = cached?.blobModified ?: 0L,
                    verifiedServerId = if (cached?.verifiedSha256 == sha) cached.verifiedServerId else "",
                    verifiedSha256 = if (cached?.verifiedSha256 == sha) cached.verifiedSha256 else "",
                    verifiedSize = if (cached?.verifiedSha256 == sha) cached.verifiedSize else 0L,
                )
                diskCache[rel] = entry
                pendingCacheWrites[rel] = entry
            }
            return sha
        }

        // 把本地缺失的远端引用附件先登记进下载队列（即便当前关闭了 syncFiles，后续打开开关也能自动补拉！）
        val coveredTargets = coverage?.managedTargets().orEmpty()
        downloadCandidates.removeAll(coveredTargets)
        val queuedDownloads = syncV2Dao.getFileQueueByDirection("download").associateBy { it.relativePath }
        val missingLocalRelPaths = downloadCandidates.filter { rel ->
            val f = File(localFilesDir, rel)
            !f.isFile ||
                (if (rel.startsWith("sync_blobs/")) {
                    cachedOrComputeSha(rel, f) != rel.substringAfterLast('/')
                } else {
                    f.length() == 0L
                })
        }
        if (missingLocalRelPaths.isNotEmpty()) {
            syncV2Dao.upsertFileQueueAll(
                missingLocalRelPaths.map { rel ->
                    queuedDownloads[rel] ?: SyncFileQueueEntity(
                        direction = "download",
                        relativePath = rel,
                        updatedAt = now,
                    )
                }
            )
        }

        if (!syncFilesEnabled) {
            fastCache.upsertFileCacheBatch(pendingCacheWrites.values)
            return AttachmentSyncOutcome(syncedFiles = 0)
        }

        var syncedCount = 0

        // 1. 扫描本地受管目录文件并仅对未校验或有改动的文件校验服务端缺失/损坏列表
        onProgress("正在校验多媒体与附件完整性...")
        val managedDirs = listOf(
            FileFolders.UPLOAD,
            FileFolders.MEDIA_CREATION,
            "sync_blobs",
            FileFolders.FONTS,
            "avatar",
            "images",
        )
        val localFilesToCheck = mutableListOf<FileCheckItemDto>()
        val shaByRelPath = HashMap<String, String>()
        val fileMetaByRelPath = HashMap<String, Pair<Long, Long>>()
        for (dirName in managedDirs) {
            val dir = File(localFilesDir, dirName)
            if (!dir.isDirectory) continue
            dir.walkTopDown()
                .filter { it.isFile && !it.name.startsWith(".sync_") && !it.name.endsWith(".tmp") }
                .forEach { file ->
                    val rel = file.relativeTo(localFilesDir).invariantSeparatorsPath
                    if (AttachmentPathNormalizer.isManagedRelativePath(rel)) {
                        val size = file.length()
                        val mod = file.lastModified()
                        val sha = cachedOrComputeSha(rel, file)
                        shaByRelPath[rel] = sha
                        fileMetaByRelPath[rel] = size to mod
                        val cached = diskCache[rel]
                        val alreadyVerified = cached != null &&
                            sha.isNotBlank() &&
                            cached.verifiedServerId == serverId &&
                            cached.verifiedSha256 == sha &&
                            cached.verifiedSize == size
                        if (!alreadyVerified) {
                            localFilesToCheck.add(
                                FileCheckItemDto(
                                    path = rel,
                                    hash = sha,
                                    size = size,
                                )
                            )
                        }
                    }
                }
        }

        val missingOnServer = LinkedHashSet<String>()

        for (chunk in localFilesToCheck.chunked(FILE_CHECK_BATCH_LIMIT)) {
            val checkHttpReq = Request.Builder()
                .url(buildUrl(baseUrl, "api/sync/files/check"))
                .addHeader("Authorization", "Bearer $token")
                .post(json.encodeToString(FilesCheckRequestDto(chunk)).toRequestBody(JSON_MEDIA_TYPE))
                .build()
            runCatching {
                okHttpClient.newCall(checkHttpReq).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val dto = json.decodeFromString<FilesCheckResponseDto>(resp.body?.string().orEmpty())
                        val missingSet = dto.missing_paths.toHashSet()
                        missingOnServer.addAll(dto.missing_paths)
                        for (item in chunk) {
                            if (item.path !in missingSet && item.hash.isNotBlank()) {
                                val prev = diskCache[item.path]
                                val meta = fileMetaByRelPath[item.path]
                                val entry = SyncLocalFastCache.CachedFileEntry(
                                    path = item.path,
                                    size = meta?.first ?: item.size,
                                    modified = meta?.second ?: prev?.modified ?: 0L,
                                    sha256 = item.hash,
                                    blobPath = prev?.blobPath.orEmpty(),
                                    blobModified = prev?.blobModified ?: 0L,
                                    verifiedServerId = serverId,
                                    verifiedSha256 = item.hash,
                                    verifiedSize = item.size,
                                )
                                diskCache[item.path] = entry
                                pendingCacheWrites[item.path] = entry
                            }
                        }
                    }
                }
            }.onFailure { e ->
                if (e is CancellationException) throw e
                logWarn("File check batch failed, will retry next sync", e)
            }
        }

        // 合并此前上传失败留在队列里的文件
        syncV2Dao.getFileQueueByDirection("upload").forEach { q ->
            if (File(localFilesDir, q.relativePath).isFile) {
                missingOnServer.add(q.relativePath)
            } else {
                syncV2Dao.deleteFileQueue("upload", q.relativePath)
            }
        }

        // 2. 逐个上传服务端缺失附件
        PerformanceTrace.sync(SyncStage.UPLOAD)
        val uploadList = missingOnServer.filter { AttachmentPathNormalizer.isManagedRelativePath(it) }
        val reuse = SyncAttachmentReuse(serverId, diskCache.values, missingOnServer)
        val reuseUrl = buildUrl(baseUrl, "api/sync/files/reuse")
        uploadList.forEachIndexed { idx, relPath ->
            val file = File(localFilesDir, relPath)
            if (!file.isFile) {
                syncV2Dao.deleteFileQueue("upload", relPath)
                return@forEachIndexed
            }
            onProgress("正在上传附件 (${idx + 1}/${uploadList.size})...")
            val sha = shaByRelPath[relPath]?.takeIf { it.isNotBlank() }
                ?: cachedOrComputeSha(relPath, file)

            val uploadRes = runCatching {
                if (reuse.tryReuse(okHttpClient, reuseUrl, token, relPath, sha)) return@runCatching
                val formBuilder = MultipartBody.Builder()
                    .setType(MultipartBody.FORM)
                    .addFormDataPart("path", relPath)
                if (sha.isNotBlank()) {
                    formBuilder.addFormDataPart("sha256", sha)
                }
                formBuilder.addFormDataPart("file", file.name, file.asRequestBody())
                val req = Request.Builder()
                    .url(buildUrl(baseUrl, "api/sync/files/upload"))
                    .addHeader("Authorization", "Bearer $token")
                    .post(formBuilder.build())
                    .build()
                okHttpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        error("HTTP ${resp.code}")
                    }
                }
            }

            uploadRes.onSuccess {
                reuse.confirmed(relPath, sha)
                syncedCount++
                syncV2Dao.deleteFileQueue("upload", relPath)
                if (sha.isNotBlank()) {
                    val prev = diskCache[relPath]
                    val size = file.length()
                    val entry = SyncLocalFastCache.CachedFileEntry(
                        path = relPath,
                        size = size,
                        modified = file.lastModified(),
                        sha256 = sha,
                        blobPath = prev?.blobPath.orEmpty(),
                        blobModified = prev?.blobModified ?: 0L,
                        verifiedServerId = serverId,
                        verifiedSha256 = sha,
                        verifiedSize = size,
                    )
                    diskCache[relPath] = entry
                    pendingCacheWrites[relPath] = entry
                }
            }.onFailure { err ->
                if (err is CancellationException) throw err
                logWarn("Failed to upload attachment $relPath", err)
                val existing = syncV2Dao.getFileQueueByDirection("upload").find { it.relativePath == relPath }
                if (existing == null) {
                    syncV2Dao.upsertFileQueue(
                        SyncFileQueueEntity(
                            direction = "upload",
                            relativePath = relPath,
                            sha256 = sha,
                            size = file.length(),
                            retryCount = 1,
                            lastError = err.message,
                            updatedAt = System.currentTimeMillis(),
                        )
                    )
                } else {
                    syncV2Dao.markFileQueueRetry("upload", relPath, err.message, System.currentTimeMillis())
                }
            }
        }

        // 3. 逐个原子下载本地缺失附件（支持 全部自动同步 / 仅同步近7天 / 仅按需拉取 三种本机策略；头像/字体/技能始终自动同步）
        PerformanceTrace.sync(SyncStage.DOWNLOAD)
        val downloadQueue = syncV2Dao.getFileQueueByDirection("download")
        val skippedOldRelPaths = HashSet<String>()
        val deferredOnDemandRelPaths = HashSet<String>()
        when (attachmentDownloadPolicy) {
            AttachmentDownloadPolicy.ON_DEMAND -> {
                if (downloadQueue.isNotEmpty()) {
                    val protectedBlobs = resolveProtectedPermanentBlobPaths()
                    for (item in downloadQueue) {
                        val rel = item.relativePath
                        if (!AttachmentPathNormalizer.isManagedRelativePath(rel) || rel in coveredTargets) continue
                        if (!isProtectedPermanentAttachment(rel, protectedBlobs)) {
                            deferredOnDemandRelPaths.add(rel)
                            syncV2Dao.deleteFileQueue("download", rel)
                        }
                    }
                }
            }

            AttachmentDownloadPolicy.RECENT_7D -> {
                if (serverSupportsFileMeta && downloadQueue.isNotEmpty()) {
                    val protectedBlobs = resolveProtectedPermanentBlobPaths()
                    val filterCandidates = downloadQueue
                        .map { it.relativePath }
                        .filter { AttachmentPathNormalizer.isManagedRelativePath(it) && it !in coveredTargets }
                        .filterNot { isProtectedPermanentAttachment(it, protectedBlobs) }
                        .distinct()
                    if (filterCandidates.isNotEmpty()) {
                        val cutoffMs = System.currentTimeMillis() - RECENT_ATTACHMENT_WINDOW_MS
                        val metaMap = fetchRemoteFilesMeta(baseUrl, token, filterCandidates)
                        for (rel in filterCandidates) {
                            val meta = metaMap[rel] ?: continue
                            if (meta.exists && meta.updated_at in 1L until cutoffMs) {
                                skippedOldRelPaths.add(rel)
                                syncV2Dao.deleteFileQueue("download", rel)
                            }
                        }
                    }
                }
            }

            AttachmentDownloadPolicy.ALL -> Unit
        }
        val effectiveDownloadQueue = downloadQueue.filterNot {
            it.relativePath in skippedOldRelPaths || it.relativePath in deferredOnDemandRelPaths
        }
        effectiveDownloadQueue.forEachIndexed { idx, item ->
            val relPath = item.relativePath
            if (!AttachmentPathNormalizer.isManagedRelativePath(relPath) || relPath in coveredTargets) {
                syncV2Dao.deleteFileQueue("download", relPath)
                return@forEachIndexed
            }
            val retryDelay = (1L shl item.retryCount.coerceAtMost(8)) * 1000L
            if (item.retryCount > 0 && System.currentTimeMillis() - item.updatedAt < retryDelay) return@forEachIndexed
            val destFile = File(localFilesDir, relPath)
            if (destFile.isFile &&
                (if (relPath.startsWith("sync_blobs/")) {
                    cachedOrComputeSha(relPath, destFile) == relPath.substringAfterLast('/')
                } else {
                    destFile.length() > 0L
                })) {
                syncV2Dao.deleteFileQueue("download", relPath)
                return@forEachIndexed
            }

            onProgress("正在下载云端附件 (${idx + 1}/${effectiveDownloadQueue.size})...")
            val dlRes = runCatching {
                downloadFileAtomically(baseUrl, token, relPath, destFile)
            }
            dlRes.onSuccess { downloaded ->
                if (downloaded) syncedCount++
                if (downloaded) {
                    syncV2Dao.deleteFileQueue("download", relPath)
                    if (destFile.isFile) {
                        val sha = if (relPath.startsWith("sync_blobs/")) {
                            relPath.substringAfterLast('/')
                        } else {
                            diskCache[relPath]?.sha256.orEmpty()
                        }
                        if (sha.isNotBlank()) {
                            val size = destFile.length()
                            val entry = SyncLocalFastCache.CachedFileEntry(
                                path = relPath,
                                size = size,
                                modified = destFile.lastModified(),
                                sha256 = sha,
                                verifiedServerId = serverId,
                                verifiedSha256 = sha,
                                verifiedSize = size,
                            )
                            diskCache[relPath] = entry
                            pendingCacheWrites[relPath] = entry
                        }
                    }
                } else {
                    syncV2Dao.markFileQueueRetry("download", relPath, "云端文件尚未就绪", System.currentTimeMillis())
                }
            }.onFailure { err ->
                if (err is CancellationException) throw err
                logWarn("Failed to download attachment $relPath", err)
                syncV2Dao.markFileQueueRetry("download", relPath, err.message, System.currentTimeMillis())
            }
        }

        fastCache.upsertFileCacheBatch(pendingCacheWrites.values)
        PerformanceTrace.sync(SyncStage.INSTALL)
        coverage?.materializeResources()
        return AttachmentSyncOutcome(
            syncedFiles = syncedCount,
            skippedOldFiles = skippedOldRelPaths.size,
            deferredOnDemandFiles = deferredOnDemandRelPaths.size,
        )
    }

    /**
     * 先下载至同目录隐藏 `.tmp` 文件并刷盘 `fd.sync()`，再原子重命名为正式目标文件，防止断网或强杀留下半截损坏图片。
     * @return true 表示成功落盘，false 表示远端返回 404（文件不存在）。
     */
    private suspend fun downloadFileAtomically(
        baseUrl: String,
        token: String,
        relPath: String,
        destFile: File,
        fallbackPath: String? = null,
    ): Boolean = downloadLocks[relPath.hashCode() and 63].withLock {
        // 等待锁时另一个下载可能已完成。旧服务仅支持原路径，回退时仍按清单校验哈希。
        isManagedFileLocallyReady(relPath, destFile) ||
            fetchFileAtomically(baseUrl, token, relPath, destFile, relPath) ||
            (fallbackPath != null && fetchFileAtomically(baseUrl, token, relPath, destFile, fallbackPath))
    }

    private fun fetchFileAtomically(
        baseUrl: String,
        token: String,
        relPath: String,
        destFile: File,
        sourcePath: String,
    ): Boolean {
        val parent = destFile.parentFile ?: error("目标路径缺少父目录: $relPath")
        if (!parent.exists()) parent.mkdirs()
        val tmpFile = File(parent, ".sync_dl_${Uuid.random()}.tmp")
        activeDownloadTempFiles.add(tmpFile.absolutePath)

        try {
            val req = Request.Builder()
                .url(buildUrl(baseUrl, "api/sync/files/download/$sourcePath"))
                .addHeader("Authorization", "Bearer $token")
                .get()
                .build()

            okHttpClient.newCall(req).execute().use { resp ->
                if (resp.code == 404) {
                    return false
                }
                if (!resp.isSuccessful) {
                    error("下载附件失败 HTTP ${resp.code}")
                }
                val body = resp.body ?: error("下载响应体为空")
                FileOutputStream(tmpFile).use { fos ->
                    body.byteStream().copyTo(fos, bufferSize = 32 * 1024)
                    fos.flush()
                    runCatching { fos.fd.sync() }
                }
            }

            if (relPath.startsWith("sync_blobs/")) {
                require(CanonicalSyncHash.sha256File(tmpFile) == relPath.substringAfterLast('/')) { "同步文件校验失败" }
            }
            if (tmpFile.length() == 0L && !relPath.startsWith("sync_blobs/")) {
                tmpFile.delete()
                return false
            }

            // 无清单的旧路径可能在网络请求期间已由另一方写入，不能覆盖。
            if (!relPath.startsWith("sync_blobs/") && isManagedFileLocallyReady(relPath, destFile)) return true
            try {
                Files.move(
                    tmpFile.toPath(),
                    destFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: Exception) {
                Files.move(
                    tmpFile.toPath(),
                    destFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
            return true
        } finally {
            runCatching {
                if (tmpFile.exists()) {
                    tmpFile.delete()
                }
            }
            activeDownloadTempFiles.remove(tmpFile.absolutePath)
        }
    }

    private suspend fun collectAllReferencedManagedPathsFromLocalEntities(): Set<String> {
        val refs = LinkedHashSet<String>()
        val snapshot = collectLocalEntitySnapshotMap()
        for ((key, rawJson) in snapshot) {
            refs.addAll(CanonicalSyncHash.extractReferencedFilesFromEntity(key.first, rawJson, localFilesDir))
        }
        // 冲突副本中的资源也属于用户数据，即使主记录已切换为远端版本，仍需补传、补下载。
        for (conflict in syncV2Dao.getUnresolvedConflicts()) {
            for (payload in listOf(conflict.localPayload, conflict.serverPayload)) {
                refs.addAll(
                    CanonicalSyncHash.extractReferencedFilesFromEntity(conflict.entityType, payload, localFilesDir)
                )
            }
        }
        return refs
    }
}
