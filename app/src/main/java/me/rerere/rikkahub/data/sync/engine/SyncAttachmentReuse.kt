package me.rerere.rikkahub.data.sync.engine

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import me.rerere.rikkahub.data.sync.v2.SyncLocalFastCache
import me.rerere.rikkahub.utils.JsonInstant
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

@Serializable
private data class ReuseRequest(val source: String, val path: String, val sha256: String)

@Serializable
private data class ReuseResult(val reused: Boolean = false, val sha256: String = "")

/**
 * 同一个附件可能先以原路径上传，下一轮才生成 sync_blobs 副本。优先复用当前服务器
 * 已确认的内容，仍然逐条确认路径。服务端会重新检查源文件，避免使用过期的本地缓存。
 */
internal class SyncAttachmentReuse(
    serverId: String,
    cache: Collection<SyncLocalFastCache.CachedFileEntry>,
    missing: Set<String>,
) {
    private val sources = HashMap<String, String>()
    private var supported = true

    init {
        if (missing.isNotEmpty()) {
            for (entry in cache) {
                if (entry.verifiedServerId == serverId && entry.path !in missing &&
                    entry.verifiedSize == entry.size && entry.verifiedSha256 == entry.sha256
                ) {
                    confirmed(entry.path, entry.sha256)
                }
            }
        }
    }

    fun confirmed(path: String, sha: String) {
        if (sha.isNotBlank()) sources[sha] = path
    }

    fun tryReuse(client: OkHttpClient, url: String, token: String, path: String, sha: String): Boolean {
        val source = sources[sha] ?: return false
        if (!supported || source == path) return false
        val payload = JsonInstant.encodeToString(ReuseRequest(source, path, sha))
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        return client.newCall(request).execute().use { response ->
            // 旧服务端不支持复用，沿用原有上传和失败重试路径。
            if (response.code == 404 || response.code == 405) supported = false
            if (!response.isSuccessful) return@use false
            val result = runCatching {
                JsonInstant.decodeFromString<ReuseResult>(response.body?.string().orEmpty())
            }.getOrNull()
            result?.reused == true && result.sha256 == sha
        }
    }
}
