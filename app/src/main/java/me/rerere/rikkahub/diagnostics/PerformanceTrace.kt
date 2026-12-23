package me.rerere.rikkahub.diagnostics

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 只传递固定枚举和计数，避免把进度文案、URL、附件路径或异常内容写入报告。 */
internal enum class SyncStage {
    HANDSHAKE, PREPARE, BASELINE, SCAN, PULL, PUSH, FILES, UPLOAD, DOWNLOAD, INSTALL, SAVE,
}

internal object PerformanceTrace {
    @Volatile
    var active: Counters? = null

    // 即使在一轮同步中途才开始记录，也能看到正在执行的阶段。
    @Volatile
    private var stage: SyncStage? = null

    @Synchronized
    fun sync(next: SyncStage?) {
        stage = next
        active?.change(next)
    }

    @Synchronized
    fun begin(): Counters = Counters(stage).also { active = it }

    class Counters(
        initial: SyncStage? = null,
        private val now: () -> Long = { System.nanoTime() / 1_000_000L },
    ) {
        private var stage = initial
        private var since = now()
        private val durations = LongArray(SyncStage.entries.size)
        private val requests = mutableMapOf<String, Int>()
        private var starts = 0

        @Synchronized
        fun change(next: SyncStage?) {
            val t = now()
            stage?.let { durations[it.ordinal] += t - since }
            if (next == SyncStage.HANDSHAKE && stage == null) starts++
            stage = next
            since = t
        }

        @Synchronized
        fun request(path: String) {
            val group = when {
                path.endsWith("/api/sync/v2/events") -> "events"
                path.endsWith("/api/sync/v2/info") -> "info"
                path.endsWith("/api/sync/v2/pull") -> "pull"
                path.endsWith("/api/sync/v2/push") -> "push"
                "/api/sync/files/" in path -> "files"
                "/api/sync/v2/cloud/" in path -> "cloud"
                "/api/sync/v2/study/" in path -> "study"
                else -> "other"
            }
            requests[group] = (requests[group] ?: 0) + 1
        }

        @Synchronized
        fun drain(): Interval {
            change(stage)
            val result = Interval(
                requests.values.sum(), starts, stage?.name ?: "IDLE",
                buildJsonObject { requests.forEach { (name, count) -> put(name, count) } },
                buildJsonObject {
                    for (s in SyncStage.entries) {
                        val ms = durations[s.ordinal]
                        if (ms > 0) put(s.name, ms)
                    }
                }
            )
            requests.clear()
            durations.fill(0)
            starts = 0
            return result
        }
    }

    data class Interval(
        val count: Int,
        val syncStarts: Int,
        val stage: String,
        val requests: JsonObject,
        val stageMs: JsonObject,
    )
}
