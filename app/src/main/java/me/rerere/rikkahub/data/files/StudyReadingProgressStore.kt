package me.rerere.rikkahub.data.files

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import me.rerere.rikkahub.utils.JsonInstant
import java.io.File
import java.security.MessageDigest

private const val TAG = "StudyReadingProgress"

/**
 * 资料中心单个节点的本地阅读断点。
 * 纯本机 UI 状态，不写入数据库也不参与 Sync V2 同步。
 */
@Serializable
data class StudyReadingProgress(
    val packId: String,
    val nodeId: String,
    val firstVisibleItemIndex: Int = 0,
    val firstVisibleItemScrollOffset: Int = 0,
    val updatedAt: Long = 0L,
)

/**
 * 轻量文件存储：`filesDir/study_reading_progress/<sha256前32位>.json`。
 * 用 SHA-256 生成文件名，避免 packId / nodeId 包含斜杠或特殊字符导致路径异常。
 */
class StudyReadingProgressStore(
    private val dir: File,
) {
    constructor(context: Context) : this(context.filesDir.resolve(FileFolders.STUDY_READING_PROGRESS))

    private val mutex = Mutex()

    private fun fileOf(packId: String, nodeId: String): File {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$packId::$nodeId".toByteArray(Charsets.UTF_8))
        val key = digest.take(16).joinToString("") { "%02x".format(it) }
        return dir.resolve("$key.json")
    }

    suspend fun load(packId: String, nodeId: String): StudyReadingProgress? = withContext(Dispatchers.IO) {
        if (packId.isBlank() || nodeId.isBlank()) return@withContext null
        mutex.withLock {
            val file = fileOf(packId, nodeId)
            if (!file.exists()) return@withLock null
            runCatching {
                JsonInstant.decodeFromString<StudyReadingProgress>(file.readText())
            }.onFailure { err ->
                runCatching { Log.w(TAG, "Failed to read study progress ${file.name}", err) }
            }.getOrNull()
        }
    }

    suspend fun save(progress: StudyReadingProgress) = withContext(Dispatchers.IO) {
        if (progress.packId.isBlank() || progress.nodeId.isBlank()) return@withContext
        mutex.withLock {
            val file = fileOf(progress.packId, progress.nodeId)
            dir.mkdirs()
            val tmp = dir.resolve("${file.name}.tmp")
            tmp.writeText(JsonInstant.encodeToString(progress))
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        }
    }

    suspend fun clear(packId: String, nodeId: String) = withContext(Dispatchers.IO) {
        if (packId.isBlank() || nodeId.isBlank()) return@withContext
        mutex.withLock {
            val file = fileOf(packId, nodeId)
            file.delete()
            dir.resolve("${file.name}.tmp").delete()
        }
    }
}
