package me.rerere.rikkahub.data.sync.v2

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.rerere.rikkahub.data.datastore.AttachmentDownloadPolicy
import me.rerere.rikkahub.data.datastore.SyncServerConfig
import me.rerere.rikkahub.data.sync.engine.AttachmentHydrationManager
import me.rerere.rikkahub.data.sync.engine.AttachmentHydrationState
import me.rerere.rikkahub.data.sync.engine.OnDemandDownloadResult
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.uuid.Uuid

/**
 * 按需附件拉取调度器单元测试：
 * - 切走会话时：旧会话尚未开始的排队任务被移除，正在下载中的文件自然落盘完成且不中断，新会话附件立即拉取；
 * - 切后台/回前台：退后台清空未开始排队项并放行在途下载，回前台自动续拉当前会话缺失附件；
 * - 失败重试、404 防刷屏、冷启动孤儿 .tmp 清理以及续聊前 ensureHydrated 同步兜底。
 */
class AttachmentHydrationManagerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @get:Rule
    val timeout: Timeout = Timeout.seconds(15)

    private lateinit var filesDir: File
    private lateinit var scope: CoroutineScope

    private val syncConfig = SyncServerConfig(
        serverUrl = "https://sync.example.com",
        authToken = "rk_sync_test_token",
        syncFiles = true,
        attachmentDownloadPolicy = AttachmentDownloadPolicy.ON_DEMAND,
    )

    @Before
    fun setUp() {
        filesDir = tempFolder.newFolder("files")
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    private suspend fun awaitCondition(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!predicate()) {
                delay(15L)
            }
        }
    }

    @Test
    fun `switching conversations cancels old queued items while letting in-flight finish and hydrating new chat`() = runBlocking {
        val convA = Uuid.random()
        val convB = Uuid.random()
        val started = CopyOnWriteArrayList<String>()
        val gateA1 = CompletableDeferred<Unit>()
        val gateA2 = CompletableDeferred<Unit>()

        val manager = AttachmentHydrationManager(
            localFilesDir = filesDir,
            appScope = scope,
            configProvider = { syncConfig },
            downloader = { _, relPath ->
                started.add(relPath)
                when (relPath) {
                    "upload/a1.jpg" -> gateA1.await()
                    "upload/a2.jpg" -> gateA2.await()
                }
                val file = File(filesDir, relPath)
                file.parentFile?.mkdirs()
                file.writeBytes("content-$relPath".toByteArray())
                OnDemandDownloadResult.DOWNLOADED
            },
            maxActiveDownloads = 2,
            maxTotalDownloads = 3,
        )

        // 进入会话 A（3 个缺失附件，并发 2 -> a1/a2 开始下载，a3 排队等待）
        manager.activateConversation(convA, listOf("upload/a1.jpg", "upload/a2.jpg", "upload/a3.jpg"))
        awaitCondition {
            manager.currentState("upload/a1.jpg") is AttachmentHydrationState.Downloading &&
                manager.currentState("upload/a2.jpg") is AttachmentHydrationState.Downloading &&
                manager.currentState("upload/a3.jpg") is AttachmentHydrationState.Pending
        }

        // 切进会话 B（b1 应立即利用预留槽开下，同时 a3 从排队移除，但 a1/a2 仍在途不被取消）
        manager.activateConversation(convB, listOf("upload/b1.jpg"))
        manager.deactivateConversation(convA)

        awaitCondition {
            manager.currentState("upload/b1.jpg") is AttachmentHydrationState.Ready
        }
        assertNull(manager.currentState("upload/a3.jpg"))
        assertFalse("未开始的 a3 不应被下载", "upload/a3.jpg" in started)
        assertTrue(File(filesDir, "upload/b1.jpg").isFile)

        // 放行 a1/a2：在途下载自然完整落盘为 Ready
        gateA1.complete(Unit)
        gateA2.complete(Unit)
        awaitCondition {
            manager.currentState("upload/a1.jpg") is AttachmentHydrationState.Ready &&
                manager.currentState("upload/a2.jpg") is AttachmentHydrationState.Ready
        }
        assertTrue(File(filesDir, "upload/a1.jpg").isFile)
        assertTrue(File(filesDir, "upload/a2.jpg").isFile)
        assertFalse(File(filesDir, "upload/a3.jpg").exists())
    }

    @Test
    fun `backgrounding pauses queued items without aborting in-flight and foregrounding resumes`() = runBlocking {
        val conv = Uuid.random()
        val gate1 = CompletableDeferred<Unit>()
        val started = CopyOnWriteArrayList<String>()

        val manager = AttachmentHydrationManager(
            localFilesDir = filesDir,
            appScope = scope,
            configProvider = { syncConfig },
            downloader = { _, relPath ->
                started.add(relPath)
                if (relPath == "upload/bg1.jpg") gate1.await()
                val file = File(filesDir, relPath)
                file.parentFile?.mkdirs()
                file.writeBytes("ok".toByteArray())
                OnDemandDownloadResult.DOWNLOADED
            },
            maxActiveDownloads = 1,
            maxTotalDownloads = 2,
        )

        manager.activateConversation(conv, listOf("upload/bg1.jpg", "upload/bg2.jpg"))
        awaitCondition {
            manager.currentState("upload/bg1.jpg") is AttachmentHydrationState.Downloading &&
                manager.currentState("upload/bg2.jpg") is AttachmentHydrationState.Pending
        }

        // 应用退到后台：清空未开始的 bg2，放行正在下载的 bg1
        manager.onAppBackgrounded()
        awaitCondition { manager.currentState("upload/bg2.jpg") == null }

        gate1.complete(Unit)
        awaitCondition { manager.currentState("upload/bg1.jpg") is AttachmentHydrationState.Ready }
        delay(80L)
        assertFalse("后台状态下不应自动启动 bg2", "upload/bg2.jpg" in started)

        // 回到前台：自动恢复当前活跃会话仍缺失的 bg2
        manager.onAppForegrounded()
        awaitCondition { manager.currentState("upload/bg2.jpg") is AttachmentHydrationState.Ready }
        assertTrue(File(filesDir, "upload/bg2.jpg").isFile)
    }

    @Test
    fun `retry recovers failed downloads, ensureHydrated blocks until ready, and startup cleans orphan temps`() = runBlocking {
        val conv = Uuid.random()
        val shouldFailFirst = AtomicBoolean(true)
        val cleanerCalled = AtomicInteger(0)

        val manager = AttachmentHydrationManager(
            localFilesDir = filesDir,
            appScope = scope,
            configProvider = { syncConfig },
            downloader = { _, relPath ->
                when {
                    relPath == "upload/flaky.jpg" && shouldFailFirst.compareAndSet(true, false) -> {
                        throw java.io.IOException("timeout")
                    }

                    relPath == "upload/missing.jpg" -> OnDemandDownloadResult.NOT_FOUND

                    else -> {
                        val file = File(filesDir, relPath)
                        file.parentFile?.mkdirs()
                        file.writeBytes("hydrated-$relPath".toByteArray())
                        OnDemandDownloadResult.DOWNLOADED
                    }
                }
            },
            orphanTempCleaner = { cleanerCalled.incrementAndGet() },
        )

        manager.cleanupStaleTempFilesOnStartup()
        awaitCondition { cleanerCalled.get() == 1 }

        manager.activateConversation(conv, listOf("upload/flaky.jpg", "upload/missing.jpg"))
        awaitCondition {
            manager.currentState("upload/flaky.jpg") is AttachmentHydrationState.Failed &&
                manager.currentState("upload/missing.jpg") is AttachmentHydrationState.MissingOnServer
        }

        // 手动重试恢复失败文件
        manager.retryAttachment("upload/flaky.jpg", conv)
        awaitCondition { manager.currentState("upload/flaky.jpg") is AttachmentHydrationState.Ready }
        assertTrue(File(filesDir, "upload/flaky.jpg").isFile)

        // 续聊前 ensureHydrated 同步等待缺失上下文附件落盘
        manager.ensureHydrated(listOf("upload/context_doc.pdf"), timeoutMs = 5_000L)
        assertTrue(File(filesDir, "upload/context_doc.pdf").isFile)
        assertTrue(manager.currentState("upload/context_doc.pdf") is AttachmentHydrationState.Ready)
    }
}
