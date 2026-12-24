package me.rerere.rikkahub.data.sync.engine

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.datastore.DevicePerformanceMode
import me.rerere.rikkahub.data.sync.v2.SyncLocalFastCache
import me.rerere.rikkahub.utils.JsonInstant
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import kotlin.uuid.Uuid

class SyncPerformanceTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun localSwitchSurvivesRestartAndIsolatedFromOtherDevices() = runBlocking {
        val watch = folder.newFolder()
        val phone = folder.newFolder()
        val first = DevicePerformanceMode()
        first.load(watch)
        assertFalse(first.enabled.value)
        first.save(watch, true)
        val restarted = DevicePerformanceMode()
        restarted.load(watch)
        assertTrue(restarted.enabled.value)
        first.load(phone)
        assertFalse(first.enabled.value)
        restarted.save(watch, false)
        first.load(watch)
        assertFalse(first.enabled.value)
    }

    @Test
    fun incrementalPreviewMergesReasoningTextAndReplacementsWithoutEditingBase() {
        val base = CloudTurn(jobId = "task", seq = 7, parts = listOf(UIMessagePart.Reasoning("思")))
        val wire = """{"jobId":"task","seq":12,"status":"running","delta":{"baseSeq":7,"keep":1,"append":"考"},"parts":[{"type":"text","text":"回答"}]}"""
        val next = JsonInstant.decodeFromString<CloudTurn>(wire).expandPreview(base)
        assertNull(next.delta)
        assertEquals("思", (base.parts.single() as UIMessagePart.Reasoning).reasoning)
        assertEquals("思考", (next.parts.first() as UIMessagePart.Reasoning).reasoning)
        val full = next.copy(seq = 14, delta = CloudPreviewDelta(12, 2, "🌙"), parts = emptyList()).expandPreview(next)
        assertEquals("回答🌙", (full.parts.last() as UIMessagePart.Text).text)
        val replaced = full.copy(seq = 15, parts = emptyList(), delta = CloudPreviewDelta(14, 1)).expandPreview(full)
        assertEquals(full.parts.take(1), replaced.parts)
        assertSame(full, full.expandPreview(null))
    }

    @Test
    fun badBaseCannotMixPreviews() {
        val base = CloudTurn(jobId = "first", seq = 3)
        val next = base.copy(seq = 4, delta = CloudPreviewDelta(3, 0))
        for (invalid in listOf(
            next.copy(jobId = "second"), next.copy(messageId = Uuid.random()),
            next.copy(delta = CloudPreviewDelta(2, 0)), next.copy(delta = CloudPreviewDelta(3, 1)),
            next.copy(delta = CloudPreviewDelta(3, 0, "unexpected")),
        )) {
            assertTrue(runCatching { invalid.expandPreview(base) }.exceptionOrNull() is IOException)
        }
    }

    @Test
    fun duplicateAttachmentNeedsVerifiedSourceAndExplicitAcknowledgment() {
        val sha = "a".repeat(64)
        val path = "sync_blobs/$sha"
        val entry = SyncLocalFastCache.CachedFileEntry(
            "upload/p.png", 123, 456, sha, verifiedServerId = "server", verifiedSha256 = sha, verifiedSize = 123,
        )
        var calls = 0
        var response = """{"reused":true,"sha256":"$sha"}"""
        var code = 200
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            val req = chain.request()
            val body = Buffer().apply { checkNotNull(req.body).writeTo(this) }.readUtf8()
            val data = JsonInstant.parseToJsonElement(body).jsonObject
            assertEquals(entry.path, data.getValue("source").jsonPrimitive.content)
            assertEquals(path, data.getValue("path").jsonPrimitive.content)
            assertEquals(sha, data.getValue("sha256").jsonPrimitive.content)
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("test")
                .body(response.toResponseBody()).build()
        }.build()
        fun SyncAttachmentReuse.reuse() = tryReuse(client, "https://sync.test/files/reuse", "test", path, sha)
        assertFalse(SyncAttachmentReuse("other", listOf(entry), setOf(path)).reuse())
        val reuse = SyncAttachmentReuse("server", listOf(entry), setOf(entry.path, path))
        assertFalse(reuse.reuse())
        assertEquals(0, calls)
        reuse.confirmed(entry.path, sha)
        assertTrue(reuse.reuse())
        assertTrue(SyncAttachmentReuse("server", listOf(entry), setOf(path)).reuse())
        response = """{"reused":true,"sha256":"wrong"}"""
        assertFalse(reuse.reuse())
        code = 404
        assertFalse(reuse.reuse())
        assertFalse(reuse.reuse())
        assertEquals(4, calls)
    }
}
