package me.rerere.rikkahub.diagnostics

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.common.http.await
import me.rerere.rikkahub.data.ai.RequestLoggingInterceptor
import me.rerere.rikkahub.data.datastore.SyncServerConfig
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

internal const val MAX_REPORT_BYTES = 900 * 1024
internal const val REPORT_FORMAT = "rikka-performance-v1"

internal data class DiagnosticReport(
    val file: File,
    val summary: String,
    val receipt: String?,
)

/** 每行单独落盘。异常退出可能留下半行，导出时只保留完整记录。调用者使用 IO 线程。 */
internal class DiagnosticReports(private val directory: File) {
    private fun files() = directory.listFiles().orEmpty()
        .filter { it.isFile && it.extension == "jsonl" && it.nameWithoutExtension.toLongOrNull() != null }
        .sortedByDescending { it.lastModified() }

    fun create(timestamp: Long, header: JsonObject): File {
        directory.mkdirs()
        val file = File(directory, "$timestamp.jsonl")
        check(file.createNewFile())
        file.writeText("$header\n")
        files().filterNot { it == file }.drop(2).forEach { delete(it) }
        return file
    }

    fun delete(file: File) {
        receipt(file).delete()
        check(!file.exists() || file.delete())
    }

    fun receipt(file: File) = File(directory, file.name + ".id")

    fun read(file: File): ByteArray {
        require(file.length() in 1L..MAX_REPORT_BYTES.toLong())
        val bytes = file.readBytes()
        val end = bytes.lastIndexOf('\n'.code.toByte()) + 1
        require(end > 0)
        return if (end == bytes.size) bytes else bytes.copyOf(end)
    }

    fun list(): List<DiagnosticReport> = files().mapNotNull { file ->
        runCatching {
            val last = read(file).toString(Charsets.UTF_8).trimEnd().substringAfterLast('\n')
            val obj = Json.parseToJsonElement(last).jsonObject
            val prefix = if (obj["type"]?.jsonPrimitive?.content == "end") "" else "记录中断 · "
            val text = obj["summary"]?.jsonPrimitive?.content ?: "仅设备信息"
            val id = receipt(file).takeIf { it.isFile }?.readText()
            DiagnosticReport(file, prefix + text, id)
        }.getOrNull()
    }
}

internal fun uploadEndpoint(config: SyncServerConfig) = config.serverUrl.trim().trimEnd('/')
    .toHttpUrlOrNull()?.takeIf {
        config.isSyncEndpointConfigured && it.username.isEmpty() && it.password.isEmpty() &&
            it.query == null && it.fragment == null
    }?.newBuilder()?.addPathSegments("api/sync/v2/diagnostics")?.build()

internal class ReportUploadError(val hint: String) : IOException(hint)

// 不经附件同步队列，中转跳转也不携带令牌。只接受服务端生成的固定格式回执。
internal suspend fun uploadReport(client: OkHttpClient, config: SyncServerConfig, bytes: ByteArray): String {
    require(bytes.size in 1..MAX_REPORT_BYTES)
    val endpoint = requireNotNull(uploadEndpoint(config))
    val request = Request.Builder()
        .url(endpoint)
        .header("Authorization", "Bearer " + config.authToken.trim())
        .post(bytes.toRequestBody("application/x-ndjson".toMediaType()))
        .build()
    val http = client.newBuilder()
        .apply { networkInterceptors().removeAll { it is RequestLoggingInterceptor } }
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .callTimeout(45, TimeUnit.SECONDS)
        .build()
    return http.newCall(request).await().use { response ->
        if (!response.isSuccessful) {
            throw ReportUploadError(
                when (response.code) {
                    401, 403 -> "鉴权失败，请检查同步令牌"
                    404, 405 -> "服务器尚未支持诊断报告"
                    413 -> "报告超出服务器大小限制"
                    else -> "上传失败，HTTP ${response.code}"
                }
            )
        }
        val id = Json.parseToJsonElement(response.peekBody(1024).string()).jsonObject["report_id"]?.jsonPrimitive?.content
        if (id == null || !Regex("[a-f0-9]{16}").matches(id)) throw ReportUploadError("服务器未返回有效报告编号")
        id
    }
}
