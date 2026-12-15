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
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext

private const val TAG = "AutoSyncCoordinator"

private const val COLD_START_SYNC_DELAY_MS = 3_500L
private const val LOCAL_CHANGE_DEBOUNCE_MS = 1_800L
private const val GENERATION_FINISH_DEBOUNCE_MS = 1_200L
private const val SSE_SIGNAL_DEBOUNCE_MS = 350L
private const val BACKGROUND_SSE_GRACE_MS = 3_000L
private const val SETTINGS_SYNC_COOLDOWN_MS = 1_500L
private const val MAX_CONSECUTIVE_AUTO_FAILURES = 4

/**
 * Sync V2 全自动实时多端同步协调器（事件驱动 + 前台轻 SSE + 后台断连省电）：
 *
 * 状态流转与功耗设计：
 * 1. 所有网络环境（Wi-Fi / 移动数据）均自动工作，但严禁后台高频轮询与无意义 WakeLock，兼顾手机实时性与手表续航。
 * 2. 前台活跃时挂载 `/api/sync/v2/events` 极简 SSE 通道，任一其他设备写入后秒级唤醒增量拉取；
 *    切到后台 3 秒后自动断开 SSE（若仍有未推完的 outbox，先收尾推送一次再休眠）。
 * 3. 本地数据写入（对话、记忆、收藏、文件夹、生图、设置）通过观察 `sync_outbox` 与共享设置快照，
 *    流式生成中不打断，生成结束或编辑完成后防抖 1.2s~1.8s 自动推送。
 * 4. 网络切换或断网重连时重置退避，自动补齐离线变更并重建前台实时通道。
 */
class AutoSyncCoordinator(
    private val context: Context,
    private val appScope: CoroutineScope,
    private val settingsStore: SettingsStore,
    private val syncMutationRecorder: SyncMutationRecorder,
    private val incrementalSyncEngine: IncrementalSyncEngine,
    private val okHttpClient: OkHttpClient,
    private val lazyChatService: Lazy<ChatService>,
    private val json: Json = JsonInstant,
) {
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
    private var scheduledSyncJob: Job? = null
    private var sseJob: Job? = null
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

    private fun isAutoSyncActive(config: SyncServerConfig = currentConfig()): Boolean =
        config.autoSyncEnabled &&
            config.serverUrl.trim().startsWith("http") &&
            config.authToken.isNotBlank()

    private fun currentConfig(): SyncServerConfig =
        settingsStore.settingsFlow.value.syncServerConfig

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

    private fun onAppForeground() {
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

    private fun onAppBackground() {
        isForeground = false
        // 切后台前仅在内存标记存在未推变更且不在流式生成中时收尾推送，不再额外打开 SQLite Cursor
        if (isAutoSyncActive() && !hasActiveGeneration && hasLocalUnpushedMutation) {
            scheduleSync("background_flush", debounceMs = 150L)
        }
        // 3 秒宽限后断开前台 SSE，释放手表/手机待机功耗
        synchronized(jobLock) {
            backgroundDisconnectJob?.cancel()
            backgroundDisconnectJob = appScope.launch(Dispatchers.IO) {
                delay(BACKGROUND_SSE_GRACE_MS)
                if (!isForeground) {
                    stopRealtimeStream()
                }
            }
        }
    }

    private fun registerNetworkCallback() {
        runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            cm.registerDefaultNetworkCallback(
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        if (!isAutoSyncActive()) return
                        consecutiveFailures = 0
                        if (isForeground) {
                            ensureRealtimeStreamRunning()
                            scheduleSync("network_available", debounceMs = 800L, resetFailures = true)
                        } else if (hasLocalUnpushedMutation) {
                            scheduleSync("network_flush", debounceMs = 1_000L, resetFailures = true)
                        }
                    }

                    override fun onLost(network: Network) {
                        _realtimeConnected.value = false
                    }
                }
            )
        }.onFailure { err ->
            Log.w(TAG, "registerDefaultNetworkCallback skipped: ${err.message}")
        }
    }

    private fun observeSyncConfig() {
        appScope.launch(Dispatchers.IO) {
            settingsStore.settingsFlow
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
            // 监听纯内存变更通知流：零 Room 表查询、零 CursorWindow 分配，彻底规避 32 位手表内存峰值
            syncMutationRecorder.mutationsRecorded.collect {
                if (incrementalSyncEngine.isSyncing.value) return@collect
                hasLocalUnpushedMutation = true
                if (isAutoSyncActive() && !hasActiveGeneration) {
                    scheduleSync("outbox_changed", debounceMs = LOCAL_CHANGE_DEBOUNCE_MS, resetFailures = true)
                }
            }
        }
    }

    private fun observeGenerationState() {
        appScope.launch(Dispatchers.IO) {
            // 等待 Settings 加载完成后再安全解析 ChatService，避免冷启动顺序竞争
            settingsStore.awaitLoaded()
            lazyChatService.value.getConversationJobs()
                .map { jobs -> jobs.values.any { it != null && it.isActive } }
                .distinctUntilChanged()
                .collect { active ->
                    val wasActive = hasActiveGeneration
                    hasActiveGeneration = active
                    if (wasActive && !active && isAutoSyncActive()) {
                        // AI 回复刚生成结束，立刻自动把最新对话推到云端并触发云端整理记忆
                        scheduleSync("generation_finished", debounceMs = GENERATION_FINISH_DEBOUNCE_MS, resetFailures = true)
                    }
                }
        }
    }

    private fun observeSharedSettingsChanges() {
        appScope.launch(Dispatchers.IO) {
            var initialized = false
            settingsStore.settingsFlow
                .filter { !it.init }
                .map(::sharedSettingsSignature)
                .distinctUntilChanged()
                .collect {
                    if (!initialized) {
                        initialized = true
                        return@collect
                    }
                    // 跳过同步引擎回写远端设置导致的变更，杜绝自触发回环
                    if (incrementalSyncEngine.isSyncing.value) return@collect
                    if (System.currentTimeMillis() - lastSyncFinishedAtMs < SETTINGS_SYNC_COOLDOWN_MS) return@collect
                    hasLocalUnpushedMutation = true
                    if (isAutoSyncActive()) {
                        scheduleSync("settings_changed", debounceMs = LOCAL_CHANGE_DEBOUNCE_MS, resetFailures = true)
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
        displaySetting = s.displaySetting.copy(
            fontSizeRatio = 1.0f,
            messageBlockTitleFontSizeRatio = 1.0f,
            compactConversationMap = false,
        ),
    )

    fun scheduleSync(
        reason: String,
        debounceMs: Long = LOCAL_CHANGE_DEBOUNCE_MS,
        resetFailures: Boolean = false,
    ) {
        if (!isAutoSyncActive()) return
        if (resetFailures) {
            consecutiveFailures = 0
        }
        if (consecutiveFailures >= MAX_CONSECUTIVE_AUTO_FAILURES) return

        synchronized(jobLock) {
            scheduledSyncJob?.cancel()
            scheduledSyncJob = appScope.launch(Dispatchers.IO) {
                if (debounceMs > 0L) delay(debounceMs)
                if (!isAutoSyncActive()) return@launch
                // 避免在流式输出高刷期间打断或发半截数据
                if (hasActiveGeneration && reason != "sse_revision" && reason != "sse_hello") return@launch

                val config = currentConfig()
                val result = incrementalSyncEngine.startBackgroundSync(config).await()
                result.onSuccess {
                    consecutiveFailures = 0
                    hasLocalUnpushedMutation = false
                    lastSyncFinishedAtMs = System.currentTimeMillis()
                    if (isForeground && !sseBlockedByAuthOr404) {
                        ensureRealtimeStreamRunning()
                    }
                }.onFailure { err ->
                    if (err is CancellationException) return@onFailure
                    consecutiveFailures++
                    Log.w(TAG, "Auto sync ($reason) failed (#$consecutiveFailures): ${err.message}")
                    if (consecutiveFailures < MAX_CONSECUTIVE_AUTO_FAILURES && isAutoSyncActive()) {
                        val backoffMs = when (consecutiveFailures) {
                            1 -> 5_000L
                            2 -> 15_000L
                            else -> 45_000L
                        }
                        scheduleSync("retry_$reason", debounceMs = backoffMs)
                    }
                }
            }
        }
    }

    private fun restartRealtimeStream() {
        stopRealtimeStream()
        ensureRealtimeStreamRunning()
    }

    private fun ensureRealtimeStreamRunning() {
        if (!isForeground || !isAutoSyncActive() || sseBlockedByAuthOr404) return
        synchronized(jobLock) {
            if (sseJob?.isActive == true) return
            sseJob = appScope.launch(Dispatchers.IO) {
                runRealtimeEventLoop()
            }
        }
    }

    private fun stopRealtimeStream() {
        synchronized(jobLock) {
            sseJob?.cancel()
            sseJob = null
        }
        _realtimeConnected.value = false
    }

    private suspend fun runRealtimeEventLoop() {
        var reconnectAttempt = 0
        while (appScope.isActive && isForeground && isAutoSyncActive() && !sseBlockedByAuthOr404) {
            val config = currentConfig()
            val baseUrl = config.serverUrl.trim().trimEnd('/')
            val token = config.authToken.trim()
            if (!baseUrl.startsWith("http") || token.isBlank()) break

            val deviceId = runCatching { incrementalSyncEngine.getClientDeviceId(config) }.getOrDefault("")
            val cursor = runCatching { incrementalSyncEngine.getCurrentCursor() }.getOrDefault(0L)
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
            val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { call.cancel() }
            try {
                call.execute().use { resp ->
                    if (resp.code == 401 || resp.code == 403 || resp.code == 404) {
                        Log.w(TAG, "Sync SSE stopped permanently for current config: HTTP ${resp.code}")
                        sseBlockedByAuthOr404 = true
                        _realtimeConnected.value = false
                        return
                    }
                    if (!resp.isSuccessful) {
                        throw IllegalStateException("HTTP ${resp.code}")
                    }
                    val body = resp.body ?: throw IllegalStateException("Empty SSE body")
                    _realtimeConnected.value = true
                    reconnectAttempt = 0

                    BufferedReader(InputStreamReader(body.byteStream(), Charsets.UTF_8)).use { reader ->
                        var currentEvent = "message"
                        val dataBuf = StringBuilder()

                        while (appScope.isActive && isForeground && isAutoSyncActive()) {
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
                _realtimeConnected.value = false
                throw ce
            } catch (err: Exception) {
                call.cancel()
                _realtimeConnected.value = false
                if (!isForeground || !isAutoSyncActive()) break
                reconnectAttempt++
                val backoffMs = when (reconnectAttempt) {
                    1 -> 3_000L
                    2 -> 8_000L
                    3 -> 20_000L
                    else -> 45_000L
                }
                Log.w(TAG, "Sync SSE disconnected (attempt $reconnectAttempt): ${err.message}")
                delay(backoffMs)
            } finally {
                cancelHandle?.dispose()
            }
        }
        _realtimeConnected.value = false
    }

    private suspend fun handleSseEvent(eventType: String, rawData: String, myDeviceId: String) {
        if (eventType == "ping" || rawData.isBlank()) return
        val obj = runCatching { json.parseToJsonElement(rawData) as? JsonObject }.getOrNull() ?: return
        val localCursor = runCatching { incrementalSyncEngine.getCurrentCursor() }.getOrDefault(0L)

        when (eventType) {
            "hello" -> {
                val remoteRev = (obj["current_revision"] as? JsonPrimitive)?.longOrNull ?: 0L
                val behind = (obj["behind"] as? JsonPrimitive)?.booleanOrNull == true
                if (behind || remoteRev > localCursor) {
                    scheduleSync("sse_hello", debounceMs = SSE_SIGNAL_DEBOUNCE_MS, resetFailures = true)
                }
            }
            "revision" -> {
                val remoteRev = (obj["revision"] as? JsonPrimitive)?.longOrNull ?: 0L
                val sourceDevice = (obj["source_device_id"] as? JsonPrimitive)?.content.orEmpty()
                if (sourceDevice.isNotBlank() && sourceDevice == myDeviceId) return
                if (remoteRev > localCursor) {
                    scheduleSync("sse_revision", debounceMs = SSE_SIGNAL_DEBOUNCE_MS, resetFailures = true)
                }
            }
        }
    }

    private data class SyncConfigWatchKey(
        val serverUrl: String,
        val authToken: String,
        val autoSyncEnabled: Boolean,
        val syncFiles: Boolean,
        val attachmentDownloadPolicy: AttachmentDownloadPolicy,
    )
}
