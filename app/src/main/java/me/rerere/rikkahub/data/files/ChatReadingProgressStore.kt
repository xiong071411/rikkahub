package me.rerere.rikkahub.data.files

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import me.rerere.rikkahub.utils.JsonInstant
import java.io.File
import kotlin.uuid.Uuid

private const val TAG = "ChatReadingProgressStore"

/**
 * 单个会话的本地阅读断点。
 * 纯本机 UI 阅读状态，不写入数据库也不参与 Sync V2 同步。
 */
@Serializable
data class ChatReadingProgress(
    val nodeId: Uuid,
    val messageId: Uuid,
    val partIndex: Int = -1,
    val blockIndex: Int = -1,
    val blockCount: Int = 0,
    val blockTitle: String = "",
    val sliceIndex: Int = 0,
    val scrollOffset: Int = 0,
    val updatedAt: Long = 0L,
)

/**
 * 每个会话的阅读断点存成 `filesDir/chat_reading_progress/<会话 id>.json`，
 * 读到底部或会话删除后清除文件。
 */
class ChatReadingProgressStore(
    private val dir: File,
) {
    constructor(context: Context) : this(context.filesDir.resolve(FileFolders.CHAT_READING_PROGRESS))

    private val mutex = Mutex()

    private fun fileOf(conversationId: Uuid) = dir.resolve("$conversationId.json")

    suspend fun load(conversationId: Uuid): ChatReadingProgress? = withContext(Dispatchers.IO) {
        mutex.withLock { read(fileOf(conversationId)) }
    }

    suspend fun save(conversationId: Uuid, progress: ChatReadingProgress) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val file = fileOf(conversationId)
            dir.mkdirs()
            val tmp = dir.resolve("$conversationId.json.tmp")
            tmp.writeText(JsonInstant.encodeToString(progress))
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        }
    }

    suspend fun clear(conversationId: Uuid) = withContext(Dispatchers.IO) {
        mutex.withLock {
            fileOf(conversationId).delete()
            dir.resolve("$conversationId.json.tmp").delete()
        }
    }

    private fun read(file: File): ChatReadingProgress? {
        if (!file.exists()) return null
        return runCatching { JsonInstant.decodeFromString<ChatReadingProgress>(file.readText()) }
            .onFailure { err ->
                runCatching { Log.w(TAG, "Failed to read reading progress ${file.name}", err) }
            }
            .getOrNull()
    }
}
