package me.rerere.rikkahub.data.sync.engine

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SyncServerConfig
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * AutoSyncCoordinator 并发与长连接取消单元测试：
 * 1. 同步期间产生新的本地修改 -> 不会丢失，当前同步结束后自动补推一轮；
 * 2. 同步期间收到更高的远端 SSE 修订号 -> 当前同步结束后自动补拉一轮；
 * 3. 应用切入后台 -> 主动取消底层 OkHttp Call 毫秒级中断阻塞中的 SSE readLine，且快速切前后台时旧会话退出绝不覆盖新会话在线态；
 * 4. 服务端云端记忆整理能力声明与降级判定验证。
 */
class AutoSyncCoordinatorTest {
    @get:Rule
    val timeout: Timeout = Timeout.seconds(15)

    private lateinit var scope: CoroutineScope
    private lateinit var httpClient: OkHttpClient

    @Before
    fun setUp() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        httpClient = OkHttpClient.Builder().build()
    }

    @After
    fun tearDown() {
        scope.cancel()
        httpClient.dispatcher.executorService.shutdown()
        httpClient.connectionPool.evictAll()
    }

    private suspend fun awaitCondition(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!predicate()) {
                delay(15L)
            }
        }
    }

    private fun testSummary(rev: Long) = SyncSummary(
        pulledConversations = 0,
        pushedConversations = 1,
        syncedAssistants = 0,
        syncedProviders = 0,
        syncedFiles = 0,
        currentRevision = rev,
        serverTimestamp = System.currentTimeMillis(),
    )

    @Test
    fun `local mutation during active sync triggers automatic follow-up sync`() = runBlocking {
        val settingsFlow = MutableStateFlow(
            Settings(
                init = false,
                syncServerConfig = SyncServerConfig(
                    serverUrl = "http://127.0.0.1:1",
                    authToken = "rk_sync_test_token",
                    autoSyncEnabled = true,
                ),
            )
        )
        val mutations = MutableSharedFlow<Unit>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        val generationFlow = MutableStateFlow(false)
        val firstSyncStarted = CompletableDeferred<Unit>()
        val releaseFirstSync = CompletableDeferred<Unit>()
        val syncRunning = MutableStateFlow(false)
        val syncCount = AtomicInteger(0)

        val coordinator = AutoSyncCoordinator(
            context = null,
            appScope = scope,
            settingsFlow = settingsFlow,
            awaitSettingsLoaded = {},
            mutationsRecorded = mutations,
            syncRunner = {
                syncRunning.value = true
                try {
                    val n = syncCount.incrementAndGet()
                    if (n == 1) {
                        firstSyncStarted.complete(Unit)
                        releaseFirstSync.await()
                    }
                    Result.success(testSummary(rev = n.toLong()))
                } finally {
                    syncRunning.value = false
                }
            },
            isSyncRunningProvider = { syncRunning.value },
            deviceIdProvider = { "device-test" },
            cursorProvider = { syncCount.get().toLong() },
            activeGenerationFlowProvider = { generationFlow },
            okHttpClient = httpClient,
            localChangeDebounceMs = 20L,
            generationFinishDebounceMs = 20L,
            sseSignalDebounceMs = 20L,
            followUpSyncDebounceMs = 20L,
            backgroundSseGraceMs = 30L,
        )
        coordinator.startObserversForTest()

        // SharedFlow 没有 replay，等观察者真正订阅后再发首个事件，避免 CI 线程调度导致测试丢信号。
        awaitCondition { mutations.subscriptionCount.value > 0 }
        // 触发第 1 轮本地修改同步并阻塞在同步中
        mutations.emit(Unit)
        withTimeout(3_000L) { firstSyncStarted.await() }

        // 在第 1 轮同步仍在执行时产生新的本地变更（如编辑记忆）
        mutations.emit(Unit)
        awaitCondition { coordinator.hasPendingLocalChanges.value }

        // 放行第 1 轮同步 -> 必须自动补跑第 2 轮，之后待推送状态归零
        releaseFirstSync.complete(Unit)
        awaitCondition { syncCount.get() == 2 && !coordinator.hasPendingLocalChanges.value }
        assertEquals(2, syncCount.get())
        assertFalse(coordinator.hasPendingLocalChanges.value)
    }

    @Test
    fun `sse revision arriving during sync triggers follow-up pull and background stop cancels blocked read immediately`() = runBlocking {
        val server = LocalFakeSseServer()
        try {
            val baseUrl = "http://127.0.0.1:${server.port}"
            val settingsFlow = MutableStateFlow(
                Settings(
                    init = false,
                    syncServerConfig = SyncServerConfig(
                        serverUrl = baseUrl,
                        authToken = "rk_sync_test_token",
                        autoSyncEnabled = true,
                    ),
                )
            )
            val mutations = MutableSharedFlow<Unit>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
            val generationFlow = MutableStateFlow(false)
            val firstSyncStarted = CompletableDeferred<Unit>()
            val releaseFirstSync = CompletableDeferred<Unit>()
            val syncRunning = MutableStateFlow(false)
            val syncCount = AtomicInteger(0)
            val cursor = AtomicLong(10L)

            val coordinator = AutoSyncCoordinator(
                context = null,
                appScope = scope,
                settingsFlow = settingsFlow,
                awaitSettingsLoaded = {},
                mutationsRecorded = mutations,
                syncRunner = {
                    syncRunning.value = true
                    try {
                        val n = syncCount.incrementAndGet()
                        if (n == 1) {
                            firstSyncStarted.complete(Unit)
                            releaseFirstSync.await()
                            cursor.set(10L)
                            Result.success(testSummary(rev = 10L))
                        } else {
                            cursor.set(11L)
                            Result.success(testSummary(rev = 11L))
                        }
                    } finally {
                        syncRunning.value = false
                    }
                },
                isSyncRunningProvider = { syncRunning.value },
                deviceIdProvider = { "watch-1" },
                cursorProvider = { cursor.get() },
                activeGenerationFlowProvider = { generationFlow },
                okHttpClient = httpClient,
                localChangeDebounceMs = 20L,
                generationFinishDebounceMs = 20L,
                sseSignalDebounceMs = 20L,
                followUpSyncDebounceMs = 20L,
                backgroundSseGraceMs = 40L,
                sseReconnectBackoffMs = listOf(40L, 80L),
            )
            coordinator.startObserversForTest()

            // 1. 进入前台建立 SSE 长连接并触发第 1 轮同步（游标停在 10）
            coordinator.onAppForeground()
            awaitCondition { coordinator.realtimeConnected.value && server.acceptedCount.get() >= 1 }
            withTimeout(3_000L) { firstSyncStarted.await() }

            // 2. 第 1 轮同步尚未结束时，另一台设备推送产生 rev=11 并通过 SSE 到达
            server.broadcastSse(
                event = "revision",
                data = """{"revision":11,"source_device_id":"phone-2","entity_types":["conversation"]}""",
            )
            delay(80L)

            // 3. 放行第 1 轮（仅返回 rev=10）-> 协调器应检测到远端 11 > 10，自动补跑第 2 轮追平到 11
            releaseFirstSync.complete(Unit)
            awaitCondition { syncCount.get() >= 2 && cursor.get() == 11L }
            assertEquals(11L, cursor.get())

            // 4. 退到后台：宽限 40ms 后必须主动取消底层 OkHttp Call，立即打断无超时 readLine 阻塞
            val bgStart = System.currentTimeMillis()
            coordinator.onAppBackground()
            awaitCondition(timeoutMs = 2_000L) { !coordinator.realtimeConnected.value && server.closedCount.get() >= 1 }
            val disconnectElapsedMs = System.currentTimeMillis() - bgStart
            assertTrue("SSE 应被主动毫秒级打断而非等待心跳，耗时=${disconnectElapsedMs}ms", disconnectElapsedMs < 1_500L)

            // 5. 快速切换前后台：旧会话退出绝不能把新会话已建立的 realtimeConnected=true 覆盖回 false
            coordinator.onAppForeground()
            awaitCondition { coordinator.realtimeConnected.value }
            coordinator.stopRealtimeStream()
            coordinator.ensureRealtimeStreamRunning()
            awaitCondition { coordinator.realtimeConnected.value }
            delay(120L)
            assertTrue("新建立的 SSE 会话状态不应被旧会话退出覆盖", coordinator.realtimeConnected.value)

            coordinator.stopRealtimeStream()
        } finally {
            server.close()
        }
    }

    @Test
    fun `server memory consolidation capability check degrades safely when server reports unsupported`() {
        val base = SyncServerConfig(
            serverUrl = "https://sync.example.com",
            authToken = "rk_sync_test_token",
            autoSyncEnabled = true,
            lastSyncTime = 1_700_000_000_000L,
            serverSupportsMemoryConsolidation = true,
        )
        assertTrue(base.isServerMemoryConsolidationSupported(runtimeCapability = true))
        assertTrue(base.isServerMemoryConsolidationSupported(runtimeCapability = null))
        assertFalse(base.isServerMemoryConsolidationSupported(runtimeCapability = false))

        val unsupportedServer = base.copy(serverSupportsMemoryConsolidation = false)
        assertFalse(unsupportedServer.isServerMemoryConsolidationSupported(runtimeCapability = null))

        val freshConfig = SyncServerConfig(
            serverUrl = "https://new-server.example.com",
            authToken = "rk_sync_test_token",
            lastSyncTime = 0L,
            serverSupportsMemoryConsolidation = null,
        )
        assertFalse(freshConfig.isServerMemoryConsolidationSupported(runtimeCapability = null))
        assertTrue(freshConfig.isServerMemoryConsolidationSupported(runtimeCapability = true))
    }

    /** 极简本机 TCP SSE 测试桩，真实验证 OkHttp Call.cancel() 打断阻塞 readLine() 的套接字行为。 */
    private class LocalFakeSseServer {
        private val serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val port: Int = serverSocket.localPort
        val acceptedCount = AtomicInteger(0)
        val closedCount = AtomicInteger(0)

        private val clientWriters = CopyOnWriteArrayList<Pair<Socket, OutputStreamWriter>>()

        @Volatile
        private var closed = false

        private val acceptThread = thread(isDaemon = true, name = "FakeSseAccept") {
            while (!closed) {
                val socket = runCatching { serverSocket.accept() }.getOrNull() ?: break
                acceptedCount.incrementAndGet()
                thread(isDaemon = true, name = "FakeSseClient") {
                    try {
                        val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        val writer = OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8)
                        val entry = socket to writer
                        clientWriters.add(entry)
                        synchronized(writer) {
                            writer.write(
                                "HTTP/1.1 200 OK\r\n" +
                                    "Content-Type: text/event-stream; charset=utf-8\r\n" +
                                    "Cache-Control: no-cache\r\n" +
                                    "Connection: close\r\n\r\n" +
                                    ": connected\n\n"
                            )
                            writer.flush()
                        }
                        // 阻塞等待客户端关闭连接（模拟真实无心跳长连接被客户端主动断开）
                        runCatching {
                            while (!closed && socket.getInputStream().read() != -1) {
                                // ignore
                            }
                        }
                        clientWriters.remove(entry)
                    } catch (_: Exception) {
                        // client closed
                    } finally {
                        runCatching { socket.close() }
                        closedCount.incrementAndGet()
                    }
                }
            }
        }

        fun broadcastSse(event: String, data: String) {
            for ((_, writer) in clientWriters) {
                runCatching {
                    synchronized(writer) {
                        writer.write("event: $event\ndata: $data\n\n")
                        writer.flush()
                    }
                }
            }
        }

        fun close() {
            closed = true
            runCatching { serverSocket.close() }
            for ((socket, _) in clientWriters) {
                runCatching { socket.close() }
            }
            clientWriters.clear()
            acceptThread.interrupt()
        }
    }
}
