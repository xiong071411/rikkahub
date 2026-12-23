package me.rerere.rikkahub.diagnostics

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

/** procfs 的 comm 可以包含空格、括号甚至主机名。仅输出预定义的线程类别。 */
internal data class ThreadTicks(val start: Long, val ticks: Long, val group: String)

internal fun parseThreadStat(stat: String, main: Boolean): ThreadTicks? {
    val left = stat.indexOf('(')
    val right = stat.lastIndexOf(')')
    if (left < 0 || right <= left) return null
    val name = stat.substring(left + 1, right)
    val fields = stat.substring(right + 1).trim().split(' ', limit = 21)
    // 余下字段从 state (3) 开始，utime/stime/starttime 分别是 14、15、22。
    val user = fields.getOrNull(11)?.toLongOrNull() ?: return null
    val system = fields.getOrNull(12)?.toLongOrNull() ?: return null
    val start = fields.getOrNull(19)?.toLongOrNull() ?: return null
    val group = when {
        main -> "main"
        name.startsWith("DefaultDispatch") -> "coroutine"
        name.startsWith("OkHttp") -> "http"
        name.startsWith("RenderThread") -> "render"
        name.startsWith("HeapTaskDaemon") -> "gc"
        name.startsWith("Jit thread") -> "jit"
        name.startsWith("RikkaProbe") -> "diagnostic"
        name.startsWith("arch_disk") || name.startsWith("room") -> "db"
        name.startsWith("Binder:") -> "binder"
        else -> "other"
    }
    return ThreadTicks(start, user + system, group)
}

internal class ThreadCpuSampler(private val pid: Int, private val hz: Long) {
    private var previous = emptyMap<Int, ThreadTicks>()

    // 厂商系统可能限制读取自身线程信息。不可用时省略这一项，保留进程 CPU 等数据。
    fun sample(): JsonArray? {
        if (hz <= 0) return null
        val root = File("/proc/self/task")
        val tids = runCatching { root.list() }.getOrNull() ?: return null
        val current = mutableMapOf<Int, ThreadTicks>()
        for (id in tids.take(128)) {
            val tid = id.toIntOrNull() ?: continue
            val line = runCatching { File(root, "$id/stat").readText() }.getOrNull() ?: continue
            current[tid] = parseThreadStat(line, tid == pid) ?: continue
        }
        val prior = previous
        previous = current
        if (current.isEmpty() || prior.isEmpty()) return null
        val ranked = current.mapNotNull { (tid, now) ->
            val old = prior[tid]?.takeIf { it.start == now.start } ?: return@mapNotNull null
            val ms = (now.ticks - old.ticks) * 1000 / hz
            if (ms > 0) Triple(tid, now.group, ms) else null
        }.sortedByDescending { it.third }
        return buildJsonArray {
            for ((tid, group, ms) in ranked.take(6)) {
                add(buildJsonObject {
                    put("tid", tid)
                    put("group", group)
                    put("cpuMs", ms)
                })
            }
        }
    }
}
