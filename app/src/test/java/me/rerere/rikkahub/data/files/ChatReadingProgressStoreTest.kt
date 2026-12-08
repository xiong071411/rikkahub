package me.rerere.rikkahub.data.files

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.uuid.Uuid

class ChatReadingProgressStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `save load overwrite clear and corrupt file recovery work cleanly`() = runBlocking {
        val dir = tempFolder.newFolder("chat_reading_progress")
        val store = ChatReadingProgressStore(dir)
        val convId = Uuid.parse("30000000-0000-0000-0000-000000000001")

        assertNull(store.load(convId))

        val first = ChatReadingProgress(
            nodeId = Uuid.parse("30000000-0000-0000-0000-000000000010"),
            messageId = Uuid.parse("30000000-0000-0000-0000-000000000020"),
            partIndex = 1,
            blockIndex = 4,
            blockCount = 15,
            blockTitle = "第 8 题（单选）",
            sliceIndex = 0,
            scrollOffset = 96,
            updatedAt = 1796725238905L,
        )
        store.save(convId, first)
        assertEquals(first, store.load(convId))

        val second = first.copy(blockIndex = 12, blockTitle = "第 19 题", sliceIndex = 1, scrollOffset = 240)
        store.save(convId, second)
        assertEquals(second, store.load(convId))

        store.clear(convId)
        assertNull(store.load(convId))

        // 损坏文件不应抛出异常
        dir.resolve("$convId.json").writeText("{not-valid-json")
        assertNull(store.load(convId))
    }
}
