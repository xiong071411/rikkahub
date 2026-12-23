package me.rerere.rikkahub.diagnostics

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.rikkahub.data.datastore.SyncServerConfig
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PerformanceSyncTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun intervalSplitsRunningSyncAndDiscardsPaths() {
        var t = 0L
        val probe = PerformanceTrace.Counters(now = { t })
        probe.request("/api/sync/files/download/private.jpg")
        probe.request("/api/sync/v2/events")
        probe.request("/my-provider/secret")
        probe.change(SyncStage.HANDSHAKE)
        t = 60
        probe.change(SyncStage.SCAN)
        t = 200
        val first = probe.drain()
        assertEquals(3, first.count)
        assertEquals(1, first.syncStarts)
        assertEquals("""{"files":1,"events":1,"other":1}""", first.requests.toString())
        assertEquals("""{"HANDSHAKE":60,"SCAN":140}""", first.stageMs.toString())
        t = 320
        probe.change(null)
        t = 400
        val second = probe.drain()
        assertEquals(0, second.syncStarts)
        assertEquals(0, second.count)
        assertEquals("""{"SCAN":120}""", second.stageMs.toString())
        assertEquals("IDLE", second.stage)
    }

    @Test
    fun handlesProcNamesContainingParenthesesAndMissingStats() {
        val ticks = parseThreadStat("9 (OkHttp private) host) S 1 2 3 4 5 6 7 8 9 10 21 16 0 0 0 0 0 0 1234 0", false)
        assertEquals(ThreadTicks(1234, 37, "http"), ticks)
        assertNull(parseThreadStat("", false))
        assertNull(parseThreadStat("9 (gone) S", true))
    }

    @Test
    fun interruptedReportOnlyExportsCompleteRecordsAndRetentionRemovesReceipt() {
        val store = DiagnosticReports(folder.root)
        val header = buildJsonObject { put("format", REPORT_FORMAT) }
        val file = store.create(1, header)
        file.appendText("""{"type":"sample","summary":"ok"}""" + "\n" + """{"incomplete":""")
        assertFalse(store.read(file).decodeToString().contains("incomplete"))
        assertEquals("记录中断 · ok", store.list().single().summary)
        store.receipt(file).writeText("123")
        file.setLastModified(1000L)
        for (i in 2L..4L) store.create(i, header)
        assertEquals(3, store.list().size)
        assertFalse(file.exists())
        assertFalse(store.receipt(file).exists())
    }

    @Test
    fun uploadDoesNotRequireAutoSyncAndUsesOnlyConfiguredOrigin() = runBlocking {
        val config = SyncServerConfig(serverUrl = "https://example.com/prefix/", authToken = "test-only", autoSyncEnabled = false)
        assertNull(uploadEndpoint(config.copy(authToken = "")))
        assertNull(uploadEndpoint(config.copy(serverUrl = "https://example.com/?key=value")))
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            assertEquals("https://example.com/prefix/api/sync/v2/diagnostics", chain.request().url.toString())
            assertEquals("Bearer test-only", chain.request().header("Authorization"))
            assertEquals("POST", chain.request().method)
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .message("Created").code(201).body("""{"report_id":"1234567890abcdef"}""".toResponseBody()).build()
        }.build()
        try {
            val id = uploadReport(http, config, "data".encodeToByteArray())
            assertEquals("1234567890abcdef", id)
            assertTrue(config.isSyncEndpointConfigured)
        } finally {
            http.dispatcher.executorService.shutdown()
        }
    }
}
