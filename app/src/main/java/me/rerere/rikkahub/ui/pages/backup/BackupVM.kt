package me.rerere.rikkahub.ui.pages.backup

import android.net.Uri
import android.util.Log
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.datastore.AttachmentDownloadPolicy
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.WebDavConfig
import me.rerere.rikkahub.data.db.entity.SyncConflictEntity
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.files.saveUploadFromBytes
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.data.sync.S3BackupItem
import me.rerere.rikkahub.data.sync.S3Sync
import me.rerere.rikkahub.data.sync.engine.AutoSyncCoordinator
import me.rerere.rikkahub.data.sync.engine.LocalAttachmentCleanupResult
import me.rerere.rikkahub.data.sync.engine.SyncDashboardSnapshot
import me.rerere.rikkahub.data.sync.engine.SyncV2InfoResponseDto
import me.rerere.rikkahub.data.sync.importer.ChatboxImporter
import me.rerere.rikkahub.data.sync.importer.CherryStudioProviderImporter
import me.rerere.rikkahub.data.sync.importer.DeepSeekImportResult
import me.rerere.rikkahub.data.sync.importer.DeepSeekMigrator
import me.rerere.rikkahub.data.sync.webdav.WebDavBackupItem
import me.rerere.rikkahub.data.sync.webdav.WebDavSync
import me.rerere.rikkahub.utils.UiState
import java.io.File

private const val TAG = "BackupVM"

class BackupVM(
    private val settingsStore: SettingsStore,
    private val webDavSync: WebDavSync,
    private val s3Sync: S3Sync,
    private val conversationRepository: ConversationRepository,
    private val filesManager: FilesManager,
    private val incrementalSyncEngine: me.rerere.rikkahub.data.sync.engine.IncrementalSyncEngine,
    private val autoSyncCoordinator: AutoSyncCoordinator,
    private val deepSeekMigrator: DeepSeekMigrator,
) : ViewModel() {
    val settings = settingsStore.settingsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = Settings.dummy()
    )

    val isSyncing = incrementalSyncEngine.isSyncing
    val realtimeSyncConnected = autoSyncCoordinator.realtimeConnected
    val serverSupportsMemoryConsolidation = incrementalSyncEngine.serverSupportsMemoryConsolidation
    val syncStatusMessage = incrementalSyncEngine.syncStatusMessage
    val syncErrorMessage = incrementalSyncEngine.syncErrorMessage
    val syncWarnings = incrementalSyncEngine.syncWarnings

    // 按需订阅（WhileSubscribed）：合并统计查询为单条 Flow，离开同步页 2 秒后自动解绑 Room 查询
    val unresolvedSyncConflicts = incrementalSyncEngine.observeUnresolvedConflicts()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(2_000), emptyList())

    val syncDashboardStats = incrementalSyncEngine.observeDashboardStats()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(2_000), SyncDashboardSnapshot())

    val webDavBackupItems = MutableStateFlow<UiState<List<WebDavBackupItem>>>(UiState.Idle)
    val s3BackupItems = MutableStateFlow<UiState<List<S3BackupItem>>>(UiState.Idle)
    val localBackupItems = MutableStateFlow(WebDavConfig.BackupItem.entries.toList())

    init {
        loadBackupFileItems()
        loadS3BackupFileItems()
    }

    fun updateSettings(fn: (Settings) -> Settings) {
        viewModelScope.launch {
            settingsStore.update(fn)
        }
    }

    fun updateLocalBackupItems(items: List<WebDavConfig.BackupItem>) {
        localBackupItems.value = items
    }

    fun loadBackupFileItems() {
        viewModelScope.launch {
            runCatching {
                webDavBackupItems.emit(UiState.Loading)
                webDavBackupItems.emit(
                    value = UiState.Success(
                        data = webDavSync.listBackupFiles(
                            config = settings.value.webDavConfig
                        ).sortedByDescending { it.lastModified }
                    )
                )
            }.onFailure {
                webDavBackupItems.emit(UiState.Error(it))
            }
        }
    }

    suspend fun testSyncServer(): SyncV2InfoResponseDto {
        return incrementalSyncEngine.testConnection(settings.value.syncServerConfig).getOrThrow()
    }

    fun triggerIncrementalSync(
        onComplete: ((Result<me.rerere.rikkahub.data.sync.engine.SyncSummary>) -> Unit)? = null,
    ) {
        incrementalSyncEngine.startBackgroundSync(
            config = settings.value.syncServerConfig,
            onComplete = onComplete,
        )
    }

    suspend fun startIncrementalSync(): me.rerere.rikkahub.data.sync.engine.SyncSummary {
        return incrementalSyncEngine.awaitBackgroundSync(settings.value.syncServerConfig)
    }

    suspend fun cleanOldUploadedAttachments(olderThanDays: Int = 7): LocalAttachmentCleanupResult {
        return incrementalSyncEngine.cleanOldUploadedAttachments(
            config = settings.value.syncServerConfig,
            olderThanDays = olderThanDays,
        ).getOrThrow()
    }

    fun updateAttachmentDownloadPolicy(policy: AttachmentDownloadPolicy) {
        viewModelScope.launch {
            val prevPolicy = settings.value.syncServerConfig.effectiveAttachmentDownloadPolicy
            settingsStore.update {
                it.copy(
                    syncServerConfig = it.syncServerConfig.copy(
                        attachmentDownloadPolicy = policy,
                        onlySyncRecentAttachments7d = policy == AttachmentDownloadPolicy.RECENT_7D,
                    )
                )
            }
            // 从更严格策略切到更宽松策略（如 按需 -> 近7天/全部，或 近7天 -> 全部）时，重置附件基线扫描以自动补拉
            val broadened = when (prevPolicy) {
                AttachmentDownloadPolicy.ON_DEMAND -> policy != AttachmentDownloadPolicy.ON_DEMAND
                AttachmentDownloadPolicy.RECENT_7D -> policy == AttachmentDownloadPolicy.ALL
                AttachmentDownloadPolicy.ALL -> false
            }
            if (broadened) {
                incrementalSyncEngine.resetAttachmentBaselineScan()
            }
        }
    }

    suspend fun forkConflictConversation(conflict: SyncConflictEntity): Conversation {
        return incrementalSyncEngine.resolveConflictForkConversation(
            conflictId = conflict.id,
            config = settings.value.syncServerConfig,
        ).getOrThrow()
    }

    suspend fun applyConflictLocalCopy(conflict: SyncConflictEntity) {
        incrementalSyncEngine.resolveConflictApplyLocal(
            conflictId = conflict.id,
            config = settings.value.syncServerConfig,
        ).getOrThrow()
    }

    suspend fun dismissConflict(conflict: SyncConflictEntity) {
        incrementalSyncEngine.resolveConflictDismiss(
            conflictId = conflict.id,
            config = settings.value.syncServerConfig,
        ).getOrThrow()
    }

    suspend fun dismissConflicts(ids: List<String>) {
        incrementalSyncEngine.resolveConflictsDismiss(ids, settings.value.syncServerConfig).getOrThrow()
    }

    suspend fun testWebDav() {
        webDavSync.testConnection(settings.value.webDavConfig)
    }

    suspend fun backup() {
        webDavSync.backup(settings.value.webDavConfig)
        recordBackupTime()
    }

    suspend fun restore(item: WebDavBackupItem) {
        webDavSync.restore(config = settings.value.webDavConfig, item = item)
    }

    suspend fun deleteWebDavBackupFile(item: WebDavBackupItem) {
        webDavSync.deleteBackupFile(settings.value.webDavConfig, item)
    }

    suspend fun exportToFile(): File {
        val file = webDavSync.prepareBackupFile(
            settings.value.webDavConfig.copy(items = localBackupItems.value)
        )
        recordBackupTime()
        return file
    }

    suspend fun restoreFromLocalFile(file: File) {
        webDavSync.restoreFromLocalFile(
            file,
            settings.value.webDavConfig.copy(items = localBackupItems.value),
        )
    }

    suspend fun restoreFromChatBox(file: File): ChatboxRestoreResult = withContext(Dispatchers.IO) {
        val currentSettings = settings.value
        var importedConversations = 0
        var skippedExistingConversations = 0
        val result = ChatboxImporter.importStreaming(
            file = file,
            assistantId = currentSettings.assistantId,
            providers = currentSettings.providers,
            shouldImportConversation = { conversationId ->
                val exists = conversationRepository.existsConversationById(conversationId)
                if (exists) skippedExistingConversations++
                !exists
            },
            saveImage = { resource ->
                val entity = filesManager.saveUploadFromBytes(
                    bytes = resource.bytes,
                    displayName = resource.fileName,
                    mimeType = resource.mimeType,
                )
                filesManager.getFile(entity).toUri().toString()
            },
            onConversation = { conversation ->
                conversationRepository.insertConversation(conversation)
                importedConversations++
            }
        )

        val targetAssistantId = currentSettings.assistantId
        settingsStore.update { latestSettings ->
            latestSettings.copy(
                providers = result.providers + latestSettings.providers.filterNot { existing ->
                    result.providers.any { imported -> imported.id == existing.id }
                },
                assistants = latestSettings.assistants.map { assistant ->
                    if (result.hasConversationSystemPrompt && assistant.id == targetAssistantId) {
                        assistant.copy(allowConversationSystemPrompt = true)
                    } else {
                        assistant
                    }
                }
            )
        }

        Log.i(
            TAG,
            "restoreFromChatBox: import ${result.providers.size} providers, " +
                "$importedConversations conversations, skip $skippedExistingConversations existing, " +
                "import ${result.importedImageParts} images, drop ${result.skippedImageParts} images, " +
                "skip ${result.skippedForkMessages} fork messages and ${result.skippedSessions} sessions"
        )
        ChatboxRestoreResult(
            importedProviders = result.providers.size,
            importedConversations = importedConversations,
            skippedExistingConversations = skippedExistingConversations,
            importedImageParts = result.importedImageParts,
            skippedImageParts = result.skippedImageParts,
            skippedEmptyMessages = result.skippedEmptyMessages,
            skippedForkMessages = result.skippedForkMessages,
            skippedSessions = result.skippedSessions,
        )
    }

    suspend fun restoreFromDeepSeek(uri: Uri): DeepSeekImportResult = deepSeekMigrator.import(uri)

    fun restoreFromCherryStudio(file: File) {
        val importProviders = CherryStudioProviderImporter.importProviders(file)

        if (importProviders.isEmpty()) {
            throw IllegalArgumentException("No importable providers found in Cherry Studio backup")
        }

        Log.i(TAG, "restoreFromCherryStudio: import ${importProviders.size} providers: $importProviders")

        updateSettings {
            it.copy(
                providers = importProviders + it.providers,
            )
        }
    }

    // S3 Backup methods
    fun loadS3BackupFileItems() {
        viewModelScope.launch {
            runCatching {
                s3BackupItems.emit(UiState.Loading)
                s3BackupItems.emit(
                    value = UiState.Success(
                        data = s3Sync.listBackupFiles(
                            config = settings.value.s3Config
                        )
                    )
                )
            }.onFailure {
                s3BackupItems.emit(UiState.Error(it))
            }
        }
    }

    suspend fun testS3() {
        s3Sync.testS3(settings.value.s3Config)
    }

    suspend fun backupToS3() {
        s3Sync.backupToS3(settings.value.s3Config)
        recordBackupTime()
    }

    suspend fun restoreFromS3(item: S3BackupItem) {
        s3Sync.restoreFromS3(config = settings.value.s3Config, item = item)
    }

    suspend fun deleteS3BackupFile(item: S3BackupItem) {
        s3Sync.deleteS3BackupFile(settings.value.s3Config, item)
    }

    private suspend fun recordBackupTime() {
        settingsStore.update { settings ->
            settings.copy(
                backupReminderConfig = settings.backupReminderConfig.copy(
                    lastBackupTime = System.currentTimeMillis()
                )
            )
        }
    }
}

data class ChatboxRestoreResult(
    val importedProviders: Int,
    val importedConversations: Int,
    val skippedExistingConversations: Int,
    val importedImageParts: Int,
    val skippedImageParts: Int,
    val skippedEmptyMessages: Int,
    val skippedForkMessages: Int,
    val skippedSessions: Int,
)
