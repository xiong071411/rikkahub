package me.rerere.rikkahub.data.sync.engine

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.util.Log
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull
import me.rerere.rikkahub.data.datastore.AttachmentDownloadPolicy
import me.rerere.rikkahub.data.datastore.BackupReminderConfig
import me.rerere.rikkahub.data.datastore.DEFAULT_ASSISTANT_ID
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.SyncServerConfig
import me.rerere.rikkahub.data.sync.v2.SyncMutationRecorder
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.utils.JsonInstant
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "AutoSyncCoordinator"

private const val COLD_START_SYNC_DELAY_MS = 3_500L
private const val LOCAL_CHANGE_DEBOUNCE_MS = 1_800L
private const val GENERATION_FINISH_DEBOUNCE_MS = 1_200L
private const val SSE_SIGNAL_DEBOUNCE_MS = 350L
private const val FOLLOWUP_SYNC_DEBOUNCE_MS = 400L
private const val BACKGROUND_SSE_GRACE_MS = 3_000L
private const val SETTINGS_SYNC_COOLDOWN_MS = 1_500L
private const val MAX_CONSECUTIVE_AUTO_FAILURES = 4

/**
 * Sync V2 全自动实时多端同步协调器（事件驱动 + 前台轻 SSE + 后台断连省电）：
 *
 * 状态流转与并发不变量：
 * 1. 所有网络环境（Wi-Fi / 移动数据）均自动工作，但严禁后台高频轮询与无意义 WakeLock，兼顾手机实时性与手表续航。
 * 2. 前台活跃时挂载 `/api/sync/v2/events` 极简 SSE 通道，任一其他设备写入后秒级唤醒增量拉取；
 *    切到后台 3 秒后主动取消底层 OkHttp `Call` 毫秒级打断阻塞读取并断开 SSE，同时以单调 `sessionId` 隔离旧连接退出，
 *    防止快速切前后台时旧连接误覆盖新连接的在线状态。
 * 3. 单飞防抖 + 同步期脏标记（`localMutationEpoch` / `dirtyDuringSync` / `latestObservedRemoteRevision`）：
 *    正在同步期间产生的本地新修改或新远端修订号绝不会被丢弃，本轮同步结束后自动补跑一轮直至两端完全对齐。
 * 4. 网络切换或断网重连时立即打断僵尸套接字并重置退避，自动补齐离线变更并重建前台实时通道。
 */
class AutoSyncCoordinator internal constructor(
    private val context: Context?,
    private val appScope: CoroutineScope,
    private val settingsFlow: StateFlow<Settings>,
    private val awaitSettingsLoaded: suspend () -> Unit,
    private val mutationsRecorded: Flow<Unit>,
    private val syncRunner: suspend (SyncServerConfig) -> Result<SyncSummary>,
    private val isSyncRunningProvider: () -> Boolean,
    private val deviceIdProvider: suspend (SyncServerConfig) -> String,
    private val cursorProvider: suspend () -> Long,
    private val activeGenerationFlowProvider: () -> Flow<Boolean>,
    private val okHttpClient: OkHttpClient,
    private val json: Json = JsonInstant,
    private val localChangeDebounceMs: Long = LOCAL_CHANGE_DEBOUNCE_MS,
    private val generationFinishDebounceMs: Long = GENERATION_FINISH_DEBOUNCE_MS,
    private val sseSignalDebounceMs: Long = SSE_SIGNAL_DEBOUNCE_MS,
    private val followUpSyncDebounceMs: Long = FOLLOWUP_SYNC_DEBOUNCE_MS,
    private val backgroundSseGraceMs: Long = BACKGROUND_SSE_GRACE_MS,
    private val settingsSyncCooldownMs: Long = SETTINGS_SYNC_COOLDOWN_MS,
    private val retryBackoffMs: List<Long> = listOf(5_000L, 15_000L, 45_000L),
    private val sseReconnectBackoffMs: List<Long> = listOf(3_000L, 8_000L, 20_000L, 45_000L),
) {
    constructor(
        context: Context,
        appScope: CoroutineScope,
        settingsStore: SettingsStore,
        syncMutationRecorder: SyncMutationRecorder,
        incrementalSyncEngine: IncrementalSyncEngine,
        okHttpClient: OkHttpClient,
        lazyChatService: Lazy<ChatService>,
        json: Json = JsonInstant,
    ) : this(
        context = context,
        appScope = appScope,
        settingsFlow = settingsStore.settingsFlow,
        awaitSettingsLoaded = { settingsStore.awaitLoaded() },
        mutationsRecorded = syncMutationRecorder.mutationsRecorded,
        syncRunner = { cfg -> incrementalSyncEngine.startBackgroundSync(cfg).await() },
        isSyncRunningProvider = { incrementalSyncEngine.isSyncing.value },
        deviceIdProvider = { cfg -> incrementalSyncEngine.getClientDeviceId(cfg) },
        cursorProvider = { incrementalSyncEngine.getCurrentCursor() },
        activeGenerationFlowProvider = {
            lazyChatService.value.getConversationJobs()
                .map { jobs -> jobs.values.any { it != null && it.isActive } }
        },
        okHttpClient = okHttpClient,
        json = json,
    )

    private val started = AtomicBoolean(false)
    private val sseClient: OkHttpClient by lazy {
        okHttpClient.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    private val _realtimeConnected = MutableStateFlow(false)
    val realtimeConnected: StateFlow<Boolean> = _realtimeConnected.asStateFlow()

    // 纯内存待推送状态流：供顶栏状态指示器零 SQLite 订阅，精准区分“已对齐”与“待上传”
    private val _hasPendingLocalChanges = MutableStateFlow(false)
    val hasPendingLocalChanges: StateFlow<Boolean> = _hasPendingLocalChanges.asStateFlow()

    @Volatile
    private var isForeground: Boolean = false

    @Volatile
    private var hasActiveGeneration: Boolean = false

    @Volatile
    private var hasLocalUnpushedMutation: Boolean = false

    @Volatile
    private var lastSyncFinishedAtMs: Long = 0L

    @Volatile
    private var consecutiveFailures: Int = 0

    @Volatile
    private var sseBlockedByAuthOr404: Boolean = false

    private val jobLock = Any()
    private var pendingDebounceJob: Job? = null
    private var runningSyncJob: Job? = null
    private var isSyncLoopExecuting: Boolean = false
    private var dirtyDuringSync: Boolean = false
    private var pendingFollowUpRequested: Boolean = false
    private var pendingFollowUpReason: String? = null
    private var localMutationEpoch: Long = 0L
    private var latestObservedRemoteRevision: Long = 0L

    private var sseJob: Job? = null
    private var activeSseCall: Call? = null
    private var sseSessionCounter: Long = 0L
    private var activeSseSessionId: Long = 0L
    private var backgroundDisconnectJob: Job? = null

    fun start() {
        if (!started.compareAndSet(false, true)) return

        registerLifecycleObserver()
        registerNetworkCallback()
        observeSyncConfig()
        observeOutboxChanges()
        observeGenerationState()
        observeSharedSettingsChanges()
    }

    internal fun startObserversForTest() {
        if (!started.compareAndSet(false, true)) return
        observeSyncConfig()
        observeOutboxChanges()
        observeGenerationState()
        observeSharedSettingsChanges()
    }

    private fun isAutoSyncActive(config: SyncServerConfig = currentConfig()): Boolean =
        config.autoSyncEnabled && config.isSyncEndpointConfigured

    private fun currentConfig(): SyncServerConfig =
        settingsFlow.value.syncServerConfig

    private fun registerLifecycleObserver() {
        appScope.launch(Dispatchers.Main.immediate) {
            val lifecycle = ProcessLifecycleOwner.get().lifecycle
            isForeground = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            if (isForeground && isAutoSyncActive()) {
                // 冷启动错峰延迟，避开首屏 Paging3 会话列表与启动数据库维护的并发 CursorWindow 高峰（保护 32 位手表）
                appScope.launch(Dispatchers.IO) {
                    delay(COLD_START_SYNC_DELAY_MS)
                    if (isForeground && isAutoSyncActive()) {
                        ensureRealtimeStreamRunning()
                        scheduleSync("cold_start", debounceMs = 200L, resetFailures = true)
                    }
                }
            }
            lifecycle.addObserver(
                LifecycleEventObserver { _, event ->
                    when (event) {
                        Lifecycle.Event.ON_START -> onAppForeground()
                        Lifecycle.Event.ON_STOP -> onAppBackground()
                        else -> Unit
                    }
                }
            )
        }
    }

    internal fun onAppForeground() {
        isForeground = true
        synchronized(jobLock) {
            backgroundDisconnectJob?.cancel()
            backgroundDisconnectJob = null
        }
        if (isAutoSyncActive()) {
            consecutiveFailures = 0
            ensureRealtimeStreamRunning()
            scheduleSync("foreground", debounceMs = 250L, resetFailures = true)
        }
    }

    internal fun onAppBackground() {
        isForeground = false
        // 切后台前仅在内存标记存在未推变更且不在流式生成中时收尾推送，不再额外打开 SQLite Cursor
        if (isAutoSyncActive() && !hasActiveGeneration && hasLocalUnpushedMutation) {
            scheduleSync("background_flush", debounceMs = 150L)
        }
        // 宽限期后断开前台 SSE，释放手表/手机待机功耗
        synchronized(jobLock) {
            backgroundDisconnectJob?.cancel()
            backgroundDisconnectJob = appScope.launch(Dispatchers.IO) {
                if (backgroundSseGraceMs > 0L) {
                    delay(backgroundSseGraceMs)
                }
                if (!isForeground) {
                    stopRealtimeStream()
                }
            }
        }
    }

    internal fun onNetworkAvailable() {
        if (!isAutoSyncActive()) return
        consecutiveFailures = 0
        if (isForeground) {
            ensureRealtimeStreamRunning()
            scheduleSync("network_available", debounceMs = 800L, resetFailures = true)
        } else if (hasLocalUnpushedMutation) {
            scheduleSync("network_flush", debounceMs = 1_000L, resetFailures = true)
        }
    }

    internal fun onNetworkLost() {
        // 断网瞬间在锁内更新状态并主动中断阻塞中的长连接，避免无超时的读套接字长时间假活
        val callToCancel = synchronized(jobLock) {
            _realtimeConnected.value = false
            activeSseCall
        }
        runCatching { callToCancel?.cancel() }
    }

    private fun registerNetworkCallback() {
        val ctx = context ?: return
        runCatching {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            cm.registerDefaultNetworkCallback(
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        onNetworkAvailable()
                    }

                    override fun onLost(network: Network) {
                        onNetworkLost()
                    }
                }
            )
        }.onFailure { err ->
            logWarn("registerDefaultNetworkCallback skipped: ${err.message}")
        }
    }

    private fun observeSyncConfig() {
        appScope.launch(Dispatchers.IO) {
            settingsFlow
                .filter { !it.init }
                .map {
                    val c = it.syncServerConfig
                    SyncConfigWatchKey(
                        serverUrl = c.serverUrl.trim(),
                        authToken = c.authToken.trim(),
                        autoSyncEnabled = c.autoSyncEnabled,
                        syncFiles = c.syncFiles,
                        attachmentDownloadPolicy = c.effectiveAttachmentDownloadPolicy,
                    )
                }
                .distinctUntilChanged()
                .collectLatest { key ->
                    sseBlockedByAuthOr404 = false
                    consecutiveFailures = 0
                    if (key.autoSyncEnabled && key.serverUrl.startsWith("http") && key.authToken.isNotBlank()) {
                        if (isForeground) {
                            restartRealtimeStream()
                            scheduleSync("config_ready", debounceMs = 400L, resetFailures = true)
                        }
                    } else {
                        stopRealtimeStream()
                    }
                }
        }
    }

    private fun observeOutboxChanges() {
        appScope.launch(Dispatchers.IO) {
            // 监听纯内存变更通知流：零 Room 表查询、零 CursorWindow 分配，彻底规避 32 位手表内存峰值；
            // 若同步正在进行，则记录 dirtyDuringSync 并在本轮结束后自动补推，绝不漏掉并发修改。
            mutationsRecorded.collect {
                val loopRunning = synchronized(jobLock) {
                    localMutationEpoch++
                    hasLocalUnpushedMutation = true
                    _hasPendingLocalChanges.value = true
                    val running = isSyncLoopExecuting || isSyncRunningProvider()
                    if (running) {
                        dirtyDuringSync = true
                    }
                    isSyncLoopExecuting
                }
                if (!loopRunning && isAutoSyncActive() && !hasActiveGeneration) {
                    scheduleSync("outbox_changed", debounceMs = localChangeDebounceMs, resetFailures = true)
                }
            }
        }
    }

    private fun observeGenerationState() {
        appScope.launch(Dispatchers.IO) {
            // 等待 Settings 加载完成后再安全解析 ChatService，避免冷启动顺序竞争
            awaitSettingsLoaded()
            activeGenerationFlowProvider()
                .distinctUntilChanged()
                .collect { active ->
                    val wasActive = hasActiveGeneration
                    hasActiveGeneration = active
                    if (wasActive && !active && isAutoSyncActive()) {
                        // AI 回复刚生成结束，立刻自动把最新对话推到云端并触发云端整理记忆
                        scheduleSync("generation_finished", debounceMs = generationFinishDebounceMs, resetFailures = true)
                    }
                }
        }
    }

    private fun observeSharedSettingsChanges() {
        appScope.launch(Dispatchers.IO) {
            var initialized = false
            settingsFlow
                .filter { !it.init }
                .map(::sharedSettingsSignature)
                .distinctUntilChanged()
                .collect {
                    if (!initialized) {
                        initialized = true
                        return@collect
                    }
                    // 跳过同步引擎回写远端设置导致的变更，杜绝自触发回环
                    if (isSyncRunningProvider()) return@collect
                    if (System.currentTimeMillis() - lastSyncFinishedAtMs < settingsSyncCooldownMs) return@collect
                    val loopRunning = synchronized(jobLock) {
                        localMutationEpoch++
                        hasLocalUnpushedMutation = true
                        _hasPendingLocalChanges.value = true
                        if (isSyncLoopExecuting) {
                            dirtyDuringSync = true
                        }
                        isSyncLoopExecuting
                    }
                    if (!loopRunning && isAutoSyncActive()) {
                        scheduleSync("settings_changed", debounceMs = localChangeDebounceMs, resetFailures = true)
                    }
                }
        }
    }

    /** 剥离所有设备本机专属字段，避免 lastSyncTime 等本地进度更新误触发自动推送死循环。 */
    private fun sharedSettingsSignature(s: Settings): Settings = s.copy(
        init = false,
        developerMode = false,
        networkSetting = me.rerere.rikkahub.data.datastore.NetworkSetting(),
        assistantId = DEFAULT_ASSISTANT_ID,
        webDavConfig = me.rerere.rikkahub.data.datastore.WebDavConfig(),
        s3Config = me.rerere.rikkahub.data.sync.s3.S3Config(),
        uploadS3Config = me.rerere.rikkahub.data.sync.s3.S3Config(),
        webServerEnabled = false,
        webServerPort = 8080,
        webServerJwtEnabled = false,
        webServerAccessPassword = "",
        webServerLocalhostOnly = false,
        backupReminderConfig = BackupReminderConfig(),
        syncServerConfig = SyncServerConfig(),
        sponsorAlertDismissedAt = 0,
        chatGPTRegistrations = emptyList(),
        displaySetting = s.displaySetting.copy(
            fontSizeRatio = 1.0f,
            messageBlockTitleFontSizeRatio = 1.0f,
            compactConversationMap = false,
            autoHideStudyTopBar = false,
            disableAutoShowIme = false,
        ),
    )

    fun scheduleSync(
        reason: String,
        debounceMs: Long = localChangeDebounceMs,
        resetFailures: Boolean = false,
    ) {
        if (!isAutoSyncActive()) return
        if (resetFailures) {
            consecutiveFailures = 0
        }
        if (consecutiveFailures >= MAX_CONSECUTIVE_AUTO_FAILURES) return

        synchronized(jobLock) {
            // 若当前已有协调器同步在执行中，不取消正在等待网络返回的协程，而是记下待补跑标记等本轮结束后无缝续跑
            if (isSyncLoopExecuting) {
                pendingFollowUpRequested = true
                if (pendingFollowUpReason == null || reason == "sse_revision" || reason == "sse_hello") {
                    pendingFollowUpReason = reason
                }
                return
            }
            pendingDebounceJob?.cancel()
            pendingDebounceJob = appScope.launch(Dispatchers.IO) {
                if (debounceMs > 0L) delay(debounceMs)
                if (!isAutoSyncActive()) return@launch
                // 避免在流式输出高刷期间打断或发半截数据
                if (hasActiveGeneration && !isRemotePullReason(reason)) return@launch
                launchSingleFlightSync(reason)
            }
        }
    }

    private fun isRemotePullReason(reason: String): Boolean =
        reason == "sse_revision" || reason == "sse_hello" || reason == "followup_remote_revision"

    private fun launchSingleFlightSync(reason: String) {
        val epochBeforeSync: Long
        synchronized(jobLock) {
            if (isSyncLoopExecuting) {
                pendingFollowUpRequested = true
                pendingFollowUpReason = pendingFollowUpReason ?: reason
                return
            }
            isSyncLoopExecuting = true
            dirtyDuringSync = false
            pendingFollowUpRequested = false
            pendingFollowUpReason = null
            epochBeforeSync = localMutationEpoch
            runningSyncJob = appScope.launch(Dispatchers.IO) {
                executeSyncRound(reason, epochBeforeSync)
            }
        }
    }

    private suspend fun executeSyncRound(reason: String, epochBeforeSync: Long) {
        val config = currentConfig()
        val result = try {
            syncRunner(config)
        } catch (ce: CancellationException) {
            synchronized(jobLock) {
                isSyncLoopExecuting = false
                runningSyncJob = null
            }
            throw ce
        } catch (err: Throwable) {
            Result.failure(err)
        }

        var nextFollowUp: Pair<String, Long>? = null
        result.onSuccess { summary ->
            consecutiveFailures = 0
            lastSyncFinishedAtMs = System.currentTimeMillis()
            synchronized(jobLock) {
                isSyncLoopExecuting = false
                runningSyncJob = null
                val localChangedWhileSyncing = dirtyDuringSync || localMutationEpoch != epochBeforeSync
                val remoteStillAhead = latestObservedRemoteRevision > summary.currentRevision
                val explicitFollowUp = pendingFollowUpRequested
                val explicitReason = pendingFollowUpReason
                dirtyDuringSync = false
                pendingFollowUpRequested = false
                pendingFollowUpReason = null

                hasLocalUnpushedMutation = localChangedWhileSyncing
                _hasPendingLocalChanges.value = localChangedWhileSyncing

                nextFollowUp = when {
                    remoteStillAhead -> "followup_remote_revision" to sseSignalDebounceMs
                    localChangedWhileSyncing -> "followup_local_dirty" to followUpSyncDebounceMs
                    explicitFollowUp -> (explicitReason ?: "followup_requested") to followUpSyncDebounceMs
                    else -> null
                }
            }
            if (isForeground && !sseBlockedByAuthOr404) {
                ensureRealtimeStreamRunning()
            }
            val followUp = nextFollowUp
            if (followUp != null && isAutoSyncActive() && (!hasActiveGeneration || isRemotePullReason(followUp.first))) {
                scheduleSync(
                    reason = followUp.first,
                    debounceMs = followUp.second,
                    resetFailures = true,
                )
            }
        }.onFailure { err ->
            synchronized(jobLock) {
                isSyncLoopExecuting = false
                runningSyncJob = null
            }
            if (err is CancellationException) return@onFailure
            consecutiveFailures++
            logWarn("Auto sync ($reason) failed (#$consecutiveFailures): ${err.message}")
            if (consecutiveFailures < MAX_CONSECUTIVE_AUTO_FAILURES && isAutoSyncActive()) {
                val idx = (consecutiveFailures - 1).coerceIn(0, retryBackoffMs.lastIndex)
                scheduleSync("retry_$reason", debounceMs = retryBackoffMs[idx])
            }
        }
    }

    private fun restartRealtimeStream() {
        stopRealtimeStream()
        ensureRealtimeStreamRunning()
    }

    internal fun ensureRealtimeStreamRunning() {
        if (!isForeground || !isAutoSyncActive() || sseBlockedByAuthOr404) return
        synchronized(jobLock) {
            if (sseJob?.isActive == true) return
            val sessionId = ++sseSessionCounter
            activeSseSessionId = sessionId
            sseJob = appScope.launch(Dispatchers.IO) {
                runRealtimeEventLoop(sessionId)
            }
        }
    }

    internal fun stopRealtimeStream() {
        val callToCancel: Call?
        val jobToCancel: Job?
        synchronized(jobLock) {
            // 先作废会话令牌并清零连接态，再在锁外取消底层套接字，彻底杜绝竞态覆盖新连接状态
            activeSseSessionId = 0L
            callToCancel = activeSseCall
            activeSseCall = null
            jobToCancel = sseJob
            sseJob = null
            _realtimeConnected.value = false
        }
        // 在锁外先主动取消 OkHttp Call，立即打断阻塞中的 reader.readLine()
        runCatching { callToCancel?.cancel() }
        jobToCancel?.cancel()
    }

    private fun isCurrentSession(sessionId: Long): Boolean =
        synchronized(jobLock) { activeSseSessionId == sessionId }

    private fun setRealtimeConnectedIfCurrent(sessionId: Long, connected: Boolean) {
        synchronized(jobLock) {
            if (activeSseSessionId == sessionId) {
                _realtimeConnected.value = connected
            }
        }
    }

    private suspend fun runRealtimeEventLoop(sessionId: Long) {
        var reconnectAttempt = 0
        while (appScope.isActive && isForeground && isAutoSyncActive() && !sseBlockedByAuthOr404 && isCurrentSession(sessionId)) {
            val config = currentConfig()
            val baseUrl = config.serverUrl.trim().trimEnd('/')
            val token = config.authToken.trim()
            if (!baseUrl.startsWith("http") || token.isBlank()) break

            val deviceId = runCatching { deviceIdProvider(config) }.getOrDefault("")
            val cursor = runCatching { cursorProvider() }.getOrDefault(0L)
            val encodedDevice = URLEncoder.encode(deviceId, "UTF-8")
            val url = "$baseUrl/api/sync/v2/events?device_id=$encodedDevice&cursor=$cursor"

            val req = Request.Builder()
                .url(url)
                .addHeader("Authorization", "Bearer $token")
                .addHeader("Accept", "text/event-stream")
                .addHeader("Cache-Control", "no-cache")
                .get()
                .build()

            val call = sseClient.newCall(req)
            val abortedBeforeStart = synchronized(jobLock) {
                if (activeSseSessionId != sessionId) {
                    true
                } else {
                    activeSseCall = call
                    false
                }
            }
            if (abortedBeforeStart) {
                call.cancel()
                return
            }

            try {
                call.execute().use { resp ->
                    if (!isCurrentSession(sessionId)) {
                        call.cancel()
                        return
                    }
                    if (resp.code == 401 || resp.code == 403 || resp.code == 404) {
                        logWarn("Sync SSE stopped permanently for current config: HTTP ${resp.code}")
                        sseBlockedByAuthOr404 = true
                        setRealtimeConnectedIfCurrent(sessionId, false)
                        return
                    }
                    if (!resp.isSuccessful) {
                        throw IllegalStateException("HTTP ${resp.code}")
                    }
                    val body = resp.body ?: throw IllegalStateException("Empty SSE body")
                    setRealtimeConnectedIfCurrent(sessionId, true)
                    reconnectAttempt = 0

                    BufferedReader(InputStreamReader(body.byteStream(), Charsets.UTF_8)).use { reader ->
                        var currentEvent = "message"
                        val dataBuf = StringBuilder()

                        while (appScope.isActive && isForeground && isAutoSyncActive() && isCurrentSession(sessionId)) {
                            val line = reader.readLine() ?: break
                            when {
                                line.isEmpty() -> {
                                    if (dataBuf.isNotEmpty()) {
                                        handleSseEvent(currentEvent, dataBuf.toString().trim(), deviceId)
                                        dataBuf.setLength(0)
                                    }
                                    currentEvent = "message"
                                }
                                line.startsWith(":") -> Unit
                                line.startsWith("event:") -> {
                                    currentEvent = line.substringAfter("event:").trim()
                                }
                                line.startsWith("data:") -> {
                                    if (dataBuf.isNotEmpty()) dataBuf.append('\n')
                                    dataBuf.append(line.substringAfter("data:").trimStart())
                                }
                            }
                        }
                    }
                }
            } catch (ce: CancellationException) {
                call.cancel()
                setRealtimeConnectedIfCurrent(sessionId, false)
                throw ce
            } catch (err: Exception) {
                call.cancel()
                setRealtimeConnectedIfCurrent(sessionId, false)
                // 会话已被主动停止或切到后台时直接退出，不再重连也不误写新会话状态
                if (!isCurrentSession(sessionId) || !isForeground || !isAutoSyncActive()) break
                reconnectAttempt++
                val idx = (reconnectAttempt - 1).coerceIn(0, sseReconnectBackoffMs.lastIndex)
                logWarn("Sync SSE disconnected (attempt $reconnectAttempt): ${err.message}")
                delay(sseReconnectBackoffMs[idx])
            } finally {
                synchronized(jobLock) {
                    if (activeSseCall === call) {
                        activeSseCall = null
                    }
                }
            }
        }
        setRealtimeConnectedIfCurrent(sessionId, false)
    }

    private suspend fun handleSseEvent(eventType: String, rawData: String, myDeviceId: String) {
        if (eventType == "ping" || rawData.isBlank()) return
        val obj = runCatching { json.parseToJsonElement(rawData) as? JsonObject }.getOrNull() ?: return
        val localCursor = runCatching { cursorProvider() }.getOrDefault(0L)

        when (eventType) {
            "hello" -> {
                val remoteRev = (obj["current_revision"] as? JsonPrimitive)?.longOrNull ?: 0L
                val behind = (obj["behind"] as? JsonPrimitive)?.booleanOrNull == true
                if (behind || remoteRev > localCursor) {
                    recordRemoteRevisionAndSchedule(remoteRev, "sse_hello")
                }
            }
            "revision" -> {
                val remoteRev = (obj["revision"] as? JsonPrimitive)?.longOrNull ?: 0L
                val sourceDevice = (obj["source_device_id"] as? JsonPrimitive)?.content.orEmpty()
                if (sourceDevice.isNotBlank() && sourceDevice == myDeviceId) return
                if (remoteRev > localCursor) {
                    recordRemoteRevisionAndSchedule(remoteRev, "sse_revision")
                }
            }
        }
    }

    private fun recordRemoteRevisionAndSchedule(remoteRev: Long, reason: String) {
        synchronized(jobLock) {
            if (remoteRev > latestObservedRemoteRevision) {
                latestObservedRemoteRevision = remoteRev
            }
        }
        scheduleSync(reason, debounceMs = sseSignalDebounceMs, resetFailures = true)
    }

    private fun logWarn(msg: String) {
        runCatching { Log.w(TAG, msg) }
    }

    private data class SyncConfigWatchKey(
        val serverUrl: String,
        val authToken: String,
        val autoSyncEnabled: Boolean,
        val syncFiles: Boolean,
        val attachmentDownloadPolicy: AttachmentDownloadPolicy,
    )
}
