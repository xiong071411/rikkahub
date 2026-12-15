package me.rerere.rikkahub.data.db

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncAdaptiveCursorWindowTest {

    @Test
    fun `32-bit process assigns 512KB window to lightweight count, meta, and light conversation queries`() {
        val lightweightSqls = listOf(
            "SELECT COUNT(*) FROM sync_outbox",
            "SELECT COUNT(*) FROM sync_conflicts WHERE resolved = 0",
            """
            SELECT
                (SELECT COUNT(*) FROM sync_conflicts WHERE resolved = 0) AS unresolvedConflictCount,
                (SELECT COUNT(*) FROM sync_file_queue) AS pendingFileCount,
                (SELECT COUNT(*) FROM sync_outbox) AS outboxCount,
                (SELECT value FROM sync_meta WHERE `key` = ? LIMIT 1) AS currentRevisionRaw
            """.trimIndent(),
            "SELECT id, assistant_id as assistantId, title, is_pinned as isPinned, create_at as createAt, update_at as updateAt, folder_id as folderId, preview FROM conversationentity ORDER BY is_pinned DESC, update_at DESC",
            "SELECT EXISTS(SELECT 1 FROM conversationentity WHERE id = ?)",
            "SELECT * FROM room_table_modification_log WHERE invalidated = 1",
            "PRAGMA integrity_check",
            "SELECT * FROM sync_file_queue ORDER BY updated_at ASC",
        )

        for (sql in lightweightSqls) {
            assertTrue("Expected lightweight: $sql", AdaptiveCursorWindowSizing.isLightweightQuery(sql))
            assertEquals(
                AdaptiveCursorWindowSizing.WINDOW_32BIT_LIGHTWEIGHT_BYTES,
                AdaptiveCursorWindowSizing.selectWindowSizeBytes(sql, is64Bit = false),
            )
            assertEquals(
                AdaptiveCursorWindowSizing.WINDOW_64BIT_LIGHTWEIGHT_BYTES,
                AdaptiveCursorWindowSizing.selectWindowSizeBytes(sql, is64Bit = true),
            )
        }
    }

    @Test
    fun `payload queries cap 32-bit window at 4MB instead of hardcoded 32MB`() {
        val payloadSqls = listOf(
            "SELECT * FROM message_node WHERE conversation_id = ? ORDER BY node_index ASC LIMIT ? OFFSET ?",
            "SELECT * FROM sync_outbox ORDER BY id ASC",
            "SELECT * FROM sync_conflicts WHERE resolved = 0 ORDER BY created_at DESC",
            "SELECT * FROM conversationentity WHERE id = ?",
            null,
        )

        for (sql in payloadSqls) {
            assertFalse("Expected payload query: $sql", AdaptiveCursorWindowSizing.isLightweightQuery(sql))
            assertEquals(
                AdaptiveCursorWindowSizing.WINDOW_32BIT_PAYLOAD_BYTES,
                AdaptiveCursorWindowSizing.selectWindowSizeBytes(sql, is64Bit = false),
            )
            assertEquals(
                AdaptiveCursorWindowSizing.WINDOW_64BIT_PAYLOAD_BYTES,
                AdaptiveCursorWindowSizing.selectWindowSizeBytes(sql, is64Bit = true),
            )
        }
    }

    @Test
    fun `fallbackSizesFor degrades gracefully down to 512KB`() {
        assertArrayEquals(
            intArrayOf(4 * 1024 * 1024, 2 * 1024 * 1024, 1024 * 1024, 512 * 1024),
            AdaptiveCursorWindowSizing.fallbackSizesFor(4 * 1024 * 1024),
        )
        assertArrayEquals(
            intArrayOf(16 * 1024 * 1024, 4 * 1024 * 1024, 2 * 1024 * 1024, 1024 * 1024, 512 * 1024),
            AdaptiveCursorWindowSizing.fallbackSizesFor(16 * 1024 * 1024),
        )
        assertArrayEquals(
            intArrayOf(512 * 1024),
            AdaptiveCursorWindowSizing.fallbackSizesFor(512 * 1024),
        )
    }
}
