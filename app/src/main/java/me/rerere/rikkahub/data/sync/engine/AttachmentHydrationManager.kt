package me.rerere.rikkahub.data.sync.engine

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.SyncServerConfig
import me.rerere.rikkahub.data.sync.v2.AttachmentPathNormalizer
import me.rerere.rikkahub.data.sync.v2.CanonicalSyncHash
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlin.uuid.Uuid

private const val TAG = "AttachmentHydration"
private const val DEFAULT_MAX_ACTIVE_DOWNLOADS = 2
private const val DEFAULT_MAX_TOTAL_DOWNLOADS = 3
private const val MAX_TRACKED_STATES = 512

/**
 * 单个受管附件的按需拉取状态（纯内存态，供消息气泡/图片组件局部观察，零 SQLite 开销）。
 */
sealed interface AttachmentHydrationState {
    /** 已进入当前会话队列，等待并发槽位开始拉取 */
    data object Pending : AttachmentHydrationState

    /** 正在从云端原子下载中 */
    data object Downloading : AttachmentHydrationState

    /** 已落盘就绪；[version] 单调递增用于刷新 Coil 先前缓存的缺失状态 */
    data class Ready(val version: Long) : AttachmentHydrationState

    /** 网络异常或下载失败，用户可点击重试 */
    data class Failed(val message: String) : AttachmentHydrationState

    /** 云端返回 404（文件尚未上传或不存在），用户仍可点击手动重试 */
    data object MissingOnServer : AttachmentHydrationState
}

/**
 * 会话附件按需拉取调度器：
 * 1. 切换会话时：仅移除旧会话尚未开始的排队任务，**放行当前正在下载的 1~2 个文件自然下完并原子落盘**，
 *    避免中断产生半截残片与流量浪费；同时预留额外并发槽让新会话首屏附件立即开下。
 * 2. 应用退到后台（ON_STOP）：清空尚未开始的普通排队任务，放行正在传输中的单条下载自然落盘，减少后台耗电。
 * 3. 应用强杀/异常退出：所有下载先写入 `.sync_dl_<uuid>.tmp` 并 `fd.sync()` 后原子重命名，绝不污染正式文件；
 *    下次冷启动时后台自动清理早于本次进程启动时间的遗留 `.sync_dl_*.tmp` 碎片。
 * 4. 续聊追问兜底：[ensureHydrated] 以高优先级并发拉取即将发给大模型的缺失历史附件，避免发图/读文档报缺文件。
 */
class AttachmentHydrationManager(
    private val localFilesDir: File,
    private val appScope: CoroutineScope,
    private val configProvider: () -> SyncServerConfig,
    private val downloader: suspend (SyncServerConfig, String) -> OnDemandDownloadResult,
    private val orphanTempCleaner: (Long) -> Int = { 0 },
    private val maxActiveDownloads: Int = DEFAULT_MAX_ACTIVE_DOWNLOADS,
    private val maxTotalDownloads: Int = DEFAULT_MAX_TOTAL_DOWNLOADS,
) {
    constructor(
        context: Context,
        appScope: CoroutineScope,
        settingsStore: SettingsStore,
        incrementalSyncEngine: IncrementalSyncEngine,
    ) : this(
        localFilesDir = context.filesDir,
        appScope = appScope,
        configProvider = { settingsStore.settingsFlow.value.syncServerConfig },
        downloader = { cfg, relPath -> incrementalSyncEngine.downloadManagedFileOnDemand(cfg, relPath) },
        orphanTempCleaner = { olderThanMs -> incrementalSyncEngine.cleanupOrphanDownloadTempFiles(olderThanMs) },
    )

    private data class PendingRequest(
        val relPath: String,
        val conversationId: Uuid?,
        val highPriority: Boolean,
    )

    private data class InFlightDownload(
        val conversationId: Uuid?,
        val highPriority: Boolean,
    )

    private val processStartTimeMs = System.currentTimeMillis()
    private val stateMutex = Mutex()
    private val versionCounter = AtomicLong(0L)
    private val activationSeq = AtomicLong(0L)

    private var activeConversationId: Uuid? = null
    private var activeConversationPaths: List<String> = emptyList()
    private val pendingQueue = ArrayDeque<PendingRequest>()
    private val inFlight = LinkedHashMap<String, InFlightDownload>()
    private val waiters = LinkedHashMap<String, CompletableDeferred<Unit>>()

    @Volatile
    private var activeRequestedPaths: Set<String> = emptySet()

    private val _states = MutableStateFlow<Map<String, AttachmentHydrationState>>(emptyMap())
    val states: StateFlow<Map<String, AttachmentHydrationState>> = _states.asStateFlow()

    /** 仅订阅单个相对路径的状态变化，避免某个附件完成引起列表里其他附件不必要重组。 */
    fun observeState(relativePath: String): Flow<AttachmentHydrationState?> =
        _states.map { it[relativePath] }.distinctUntilChanged()

    fun currentState(relativePath: String): AttachmentHydrationState? = _states.value[relativePath]

    /** 供首帧 UI 判断该路径是否已由当前活跃会话提交拉取，避免入队前 1 帧闪烁“点击加载”。 */
    fun isActiveConversationPath(relativePath: String): Boolean = relativePath in activeRequestedPaths

    /** 当前设备是否具备从云端按需拉取附件的配置条件。 */
    fun canHydrateFromCloud(): Boolean {
        val cfg = configProvider()
        return cfg.syncFiles && cfg.isSyncEndpointConfigured
    }

    /** 快速检查指定受管相对路径是否已在本地磁盘完整就绪。 */
    fun isLocalFileReady(relativePath: String): Boolean {
        if (!AttachmentPathNormalizer.isManagedRelativePath(relativePath)) return false
        val file = File(localFilesDir, relativePath)
        if (!file.isFile) return false
        return if (relativePath.startsWith("sync_blobs/")) {
            runCatching { CanonicalSyncHash.sha256File(file) == relativePath.substringAfterLast('/') }.getOrDefault(false)
        } else {
            file.length() > 0L
        }
    }

    /**
     * 冷启动时后台清理上一次异常退出或被系统强杀遗留的 `.sync_dl_*.tmp` 未完成碎片。
     * 仅清理修改时间早于本次进程启动的临时文件，绝不干扰正在进行的下载。
     */
    fun cleanupStaleTempFilesOnStartup() {
        appScope.launch(Dispatchers.IO) {
            runCatching {
                val cleaned = orphanTempCleaner(processStartTimeMs)
                if (cleaned > 0) {
                    logInfo("Cleaned $cleaned orphaned attachment temp file(s) from previous session")
                }
            }.onFailure { err ->
                logWarn("Failed to cleanup orphaned attachment temp files", err)
            }
        }
    }

    /**
     * 进入或刷新当前会话时调用：[managedRelPathsInPriorityOrder] 建议按从最新消息往旧消息排列，
     * 使首屏可见附件最先完成加载。
     *
     * 切换会话时仅移除旧会话尚未开始的排队任务，放行正在下载中的文件自然落盘完毕。
     */
    fun activateConversation(
        conversationId: Uuid,
        managedRelPathsInPriorityOrder: List<String>,
    ) {
        val seq = activationSeq.incrementAndGet()
        val dedupedPaths = managedRelPathsInPriorityOrder
            .asSequence()
            .filter { AttachmentPathNormalizer.isManagedRelativePath(it) }
            .distinct()
            .toList()
        activeRequestedPaths = dedupedPaths.toHashSet()

        appScope.launch(Dispatchers.IO) {
            val missingPaths = dedupedPaths.filterNot { isLocalFileReady(it) }
            val readyPaths = dedupedPaths.filter { it !in missingPaths }
            val canHydrate = canHydrateFromCloud()

            stateMutex.withLock {
                // 若磁盘检测期间已经切到更新的会话，直接放弃过期调度
                if (seq < activationSeq.get()) return@withLock

                activeConversationId = conversationId
                activeConversationPaths = dedupedPaths

                // 仅清理属于其他会话且尚未开始下载的普通排队项；绝不取消 inFlight 中的下载
                val newSet = missingPaths.toHashSet()
                val removedPending = mutableListOf<String>()
                val iterator = pendingQueue.iterator()
                while (iterator.hasNext()) {
                    val item = iterator.next()
                    if (!item.highPriority && item.conversationId != conversationId && item.relPath !in newSet) {
                        iterator.remove()
                        removedPending.add(item.relPath)
                    }
                }
                if (removedPending.isNotEmpty()) {
                    clearPendingStatesLocked(removedPending)
                }

                // 已被本地落盘或刚由旧会话 inFlight 下完的文件同步标为 Ready
                for (path in readyPaths) {
                    val cur = _states.value[path]
                    if (cur != null && cur !is AttachmentHydrationState.Ready) {
                        setStateLocked(path, AttachmentHydrationState.Ready(versionCounter.incrementAndGet()))
                    }
                }

                if (!canHydrate || missingPaths.isEmpty()) {
                    pumpQueueLocked()
                    return@withLock
                }

                val queuedSet = pendingQueue.mapTo(HashSet()) { it.relPath }
                for (relPath in missingPaths) {
                    if (relPath in inFlight) continue
                    if (relPath in queuedSet) continue
                    // 404 不在同一次会话浏览里反复自动重刷，用户可点击手动重试
                    if (_states.value[relPath] is AttachmentHydrationState.MissingOnServer) continue
                    pendingQueue.addLast(
                        PendingRequest(
                            relPath = relPath,
                            conversationId = conversationId,
                            highPriority = false,
                        )
                    )
                    queuedSet.add(relPath)
                    setStateLocked(relPath, AttachmentHydrationState.Pending)
                }

                pumpQueueLocked()
            }
        }
    }

    /**
     * 离开某个会话页面时调用：移除该会话尚未开始的普通排队任务，放行正在下载中的文件自然完成。
     */
    fun deactivateConversation(conversationId: Uuid) {
        appScope.launch(Dispatchers.IO) {
            stateMutex.withLock {
                val activeSet = if (activeConversationId != null && activeConversationId != conversationId) {
                    activeConversationPaths.toHashSet()
                } else {
                    emptySet()
                }
                val removed = mutableListOf<String>()
                val iterator = pendingQueue.iterator()
                while (iterator.hasNext()) {
                    val item = iterator.next()
                    if (!item.highPriority && item.conversationId == conversationId && item.relPath !in activeSet) {
                        iterator.remove()
                        removed.add(item.relPath)
                    }
                }
                if (removed.isNotEmpty()) {
                    clearPendingStatesLocked(removed)
                }
                if (activeConversationId == conversationId) {
                    activeConversationId = null
                    activeConversationPaths = emptyList()
                    activeRequestedPaths = emptySet()
                }
            }
        }
    }

    /**
     * 应用进入后台（ProcessLifecycleOwner ON_STOP）：
     * 停止启动新的普通排队下载以省电，同时放行当前正在下载的 1~2 个文件在系统冻结前自然落盘。
     */
    fun onAppBackgrounded() {
        appScope.launch(Dispatchers.IO) {
            stateMutex.withLock {
                val removed = mutableListOf<String>()
                val iterator = pendingQueue.iterator()
                while (iterator.hasNext()) {
                    val item = iterator.next()
                    if (!item.highPriority) {
                        iterator.remove()
                        removed.add(item.relPath)
                    }
                }
                if (removed.isNotEmpty()) {
                    clearPendingStatesLocked(removed)
                }
            }
        }
    }

    /**
     * 应用回到前台（ProcessLifecycleOwner ON_START）：
     * 若仍停留在某个会话中，自动续拉尚未落盘的附件（含此前因离线短暂失败的项）。
     */
    fun onAppForegrounded() {
        appScope.launch(Dispatchers.IO) {
            val snapshot = stateMutex.withLock {
                val convId = activeConversationId ?: return@withLock null
                convId to activeConversationPaths.toList()
            } ?: return@launch

            if (!canHydrateFromCloud()) return@launch
            val (convId, paths) = snapshot
            val missingPaths = paths.filterNot { isLocalFileReady(it) }
            if (missingPaths.isEmpty()) return@launch

            stateMutex.withLock {
                if (activeConversationId != convId) return@withLock
                val queuedSet = pendingQueue.mapTo(HashSet()) { it.relPath }
                for (relPath in missingPaths) {
                    if (relPath in inFlight || relPath in queuedSet) continue
                    if (_states.value[relPath] is AttachmentHydrationState.MissingOnServer) continue
                    pendingQueue.addLast(
                        PendingRequest(
                            relPath = relPath,
                            conversationId = convId,
                            highPriority = false,
                        )
                    )
                    queuedSet.add(relPath)
                    setStateLocked(relPath, AttachmentHydrationState.Pending)
                }
                pumpQueueLocked()
            }
        }
    }

    /**
     * 用户手动点击失败/缺失附件时触发单文件高优重试。
     */
    fun retryAttachment(relPath: String, conversationId: Uuid? = null) {
        if (!AttachmentPathNormalizer.isManagedRelativePath(relPath)) return
        appScope.launch(Dispatchers.IO) {
            if (isLocalFileReady(relPath)) {
                stateMutex.withLock {
                    setStateLocked(relPath, AttachmentHydrationState.Ready(versionCounter.incrementAndGet()))
                }
                return@launch
            }
            if (!configProvider().isSyncEndpointConfigured) {
                stateMutex.withLock {
                    setStateLocked(relPath, AttachmentHydrationState.Failed("未配置同步服务器"))
                }
                return@launch
            }
            stateMutex.withLock {
                if (relPath in inFlight) return@withLock
                val iter = pendingQueue.iterator()
                while (iter.hasNext()) {
                    if (iter.next().relPath == relPath) iter.remove()
                }
                pendingQueue.addFirst(
                    PendingRequest(
                        relPath = relPath,
                        conversationId = conversationId ?: activeConversationId,
                        highPriority = true,
                    )
                )
                setStateLocked(relPath, AttachmentHydrationState.Pending)
                pumpQueueLocked()
            }
        }
    }

    /**
     * 续聊发请求前的同步兜底：以高优先级拉取即将发给大模型的缺失历史附件，并等待完成（带超时保护，不阻死聊天）。
     */
    suspend fun ensureHydrated(
        relPaths: Collection<String>,
        timeoutMs: Long = 20_000L,
    ) = withContext(Dispatchers.IO) {
        if (!canHydrateFromCloud()) return@withContext
        val missing = relPaths
            .asSequence()
            .filter { AttachmentPathNormalizer.isManagedRelativePath(it) }
            .distinct()
            .filterNot { isLocalFileReady(it) }
            .toList()
        if (missing.isEmpty()) return@withContext

        val deferredList = stateMutex.withLock {
            val list = mutableListOf<CompletableDeferred<Unit>>()
            for (relPath in missing) {
                val waiter = waiters.getOrPut(relPath) { CompletableDeferred() }
                list.add(waiter)
                if (relPath !in inFlight) {
                    val iter = pendingQueue.iterator()
                    while (iter.hasNext()) {
                        if (iter.next().relPath == relPath) iter.remove()
                    }
                    pendingQueue.addFirst(
                        PendingRequest(
                            relPath = relPath,
                            conversationId = activeConversationId,
                            highPriority = true,
                        )
                    )
                    setStateLocked(relPath, AttachmentHydrationState.Pending)
                }
            }
            pumpQueueLocked()
            list
        }

        withTimeoutOrNull(timeoutMs) {
            deferredList.awaitAll()
        }
    }

    private fun pumpQueueLocked() {
        while (pendingQueue.isNotEmpty()) {
            val totalRunning = inFlight.size
            if (totalRunning >= maxTotalDownloads) break

            val next = pendingQueue.first()
            val activeRunning = inFlight.values.count {
                it.highPriority || (activeConversationId != null && it.conversationId == activeConversationId)
            }
            if (!next.highPriority && activeRunning >= maxActiveDownloads) break

            pendingQueue.removeFirst()
            if (next.relPath in inFlight) continue

            inFlight[next.relPath] = InFlightDownload(
                conversationId = next.conversationId,
                highPriority = next.highPriority,
            )
            setStateLocked(next.relPath, AttachmentHydrationState.Downloading)
            launchDownload(next.relPath)
        }
    }

    private fun launchDownload(relPath: String) {
        appScope.launch(Dispatchers.IO) {
            val resultState: AttachmentHydrationState = try {
                val config = configProvider()
                if (!config.isSyncEndpointConfigured) {
                    AttachmentHydrationState.Failed("未配置同步服务器")
                } else {
                    when (downloader(config, relPath)) {
                        OnDemandDownloadResult.DOWNLOADED,
                        OnDemandDownloadResult.ALREADY_EXISTS,
                        -> AttachmentHydrationState.Ready(versionCounter.incrementAndGet())

                        OnDemandDownloadResult.NOT_FOUND -> AttachmentHydrationState.MissingOnServer
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (err: Throwable) {
                logWarn("On-demand attachment download failed: $relPath", err)
                AttachmentHydrationState.Failed(err.message?.takeIf { it.isNotBlank() } ?: "下载失败")
            }

            stateMutex.withLock {
                inFlight.remove(relPath)
                setStateLocked(relPath, resultState)
                waiters.remove(relPath)?.complete(Unit)
                pruneTrackedStatesLocked()
                pumpQueueLocked()
            }
        }
    }

    private fun setStateLocked(relPath: String, state: AttachmentHydrationState) {
        _states.update { current ->
            if (current[relPath] == state) current else current + (relPath to state)
        }
    }

    private fun clearPendingStatesLocked(relPaths: List<String>) {
        _states.update { current ->
            var next: MutableMap<String, AttachmentHydrationState>? = null
            for (path in relPaths) {
                if (path !in inFlight && current[path] is AttachmentHydrationState.Pending) {
                    if (next == null) next = current.toMutableMap()
                    next.remove(path)
                }
            }
            next ?: current
        }
    }

    private fun pruneTrackedStatesLocked() {
        val cur = _states.value
        if (cur.size <= MAX_TRACKED_STATES) return
        val keepSet = activeConversationPaths.toHashSet()
        _states.update { map ->
            if (map.size <= MAX_TRACKED_STATES) {
                map
            } else {
                map.filter { (path, st) ->
                    path in keepSet || path in inFlight || st !is AttachmentHydrationState.Ready
                }
            }
        }
    }

    private fun logInfo(msg: String) {
        runCatching { Log.i(TAG, msg) }
    }

    private fun logWarn(msg: String, err: Throwable? = null) {
        runCatching {
            if (err != null) Log.w(TAG, msg, err) else Log.w(TAG, msg)
        }
    }
}
