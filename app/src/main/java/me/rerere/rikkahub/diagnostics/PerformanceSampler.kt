package me.rerere.rikkahub.diagnostics

import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.os.Build
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.view.FrameMetrics
import android.view.Window
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.rikkahub.BuildConfig
import kotlin.math.roundToInt

internal class PerformanceSampler(
    context: Context,
    private val reports: DiagnosticReports,
    private val counters: PerformanceTrace.Counters,
) {
    private val am = context.getSystemService(ActivityManager::class.java)
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private val runtime = Runtime.getRuntime()
    private val threads = ThreadCpuSampler(Process.myPid(), runCatching { Os.sysconf(OsConstants._SC_CLK_TCK) }.getOrDefault(0L))
    private val main = Handler(Looper.getMainLooper())
    private var stalls = 0
    private var longest = 0L
    private var peakHeap = 0L
    private var peakCpu = 0
    private var requests = 0
    private var syncs = 0
    private var frames = 0
    private var slow = 0
    private var missed = 0
    private var worstFrame = 0L
    private var totalSlow = 0
    private var totalFrames = 0

    @Volatile var stopRequested = false
    @Volatile var visible = false
    @Volatile var refreshHz = 60f
    @Volatile var frameMetricsEnabled = false

    // 由系统在采样线程回调。静止画面不产生帧，无需主动刷新或保持唤醒。
    val frameListener = Window.OnFrameMetricsAvailableListener { _, metrics, dropped ->
        val duration = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
        if (duration >= 0) {
            frames++
            if (duration > 1_000_000_000.0 / refreshHz) slow++
            worstFrame = maxOf(worstFrame, duration / 1_000_000)
        }
        missed += dropped
    }

    private fun network(): String = runCatching {
        val network = cm?.activeNetwork ?: return@runCatching "offline"
        val caps = cm?.getNetworkCapabilities(network) ?: return@runCatching "unknown"
        when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
            else -> "other"
        }
    }.getOrDefault("unknown")

    private fun memory() = runCatching {
        ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
    }.getOrNull()

    private fun header(start: Long) = buildJsonObject {
        put("type", "device")
        put("format", REPORT_FORMAT)
        put("startMs", start)
        put("app", BuildConfig.APPLICATION_ID)
        put("version", BuildConfig.VERSION_NAME)
        put("build", BuildConfig.VERSION_CODE)
        put("android", Build.VERSION.RELEASE.take(32))
        put("sdk", Build.VERSION.SDK_INT)
        put("model", Build.MODEL.take(80))
        put("manufacturer", Build.MANUFACTURER.take(48))
        put("bits", if (Process.is64Bit()) 64 else 32)
        put("cores", runtime.availableProcessors())
        put("heapLimitKB", runtime.maxMemory() / 1024)
        memory()?.let { put("ramKB", it.totalMem / 1024) }
    }

    private class Pulse(val sent: Long = SystemClock.uptimeMillis()) : Runnable {
        @Volatile var received = -1L
        var counted = false
        override fun run() {
            received = SystemClock.uptimeMillis()
        }
    }

    private var pulse: Pulse? = null
    private var lastStackAt = -5_000L
    private fun heartbeat(): JsonObject {
        val p = checkNotNull(pulse)
        val now = SystemClock.uptimeMillis()
        val ack = p.received
        val wait = (if (ack < 0) now else ack) - p.sent
        longest = maxOf(longest, wait)
        return buildJsonObject {
            put("waitMs", wait)
            put("pending", ack < 0)
            if (wait >= 500 && !p.counted) {
                p.counted = true
                stalls++
            }
            // 同一次长卡顿只计一次。主线程恢复后不再抓取无关调用栈。
            if (wait >= 500 && ack < 0 && now - lastStackAt >= 5_000) {
                lastStackAt = now
                val trace = runCatching { main.looper.thread.stackTrace }.getOrNull()
                if (trace != null && p.received < 0) {
                    put("stack", buildJsonArray {
                        for (frame in trace.take(24)) {
                            add("${frame.className}.${frame.methodName}:${frame.lineNumber}".take(180))
                        }
                    })
                }
            }
        }
    }

    private fun summary(ms: Long) =
        "${ms / 1000} 秒 · CPU 峰值 $peakCpu% · 堆峰值 ${peakHeap / 1024} MB\n" +
            "主线程卡顿 $stalls 次 · 最长响应 $longest ms · 慢帧 $totalSlow/$totalFrames\n" +
            "请求 $requests 次 · 同步启动 $syncs 次"

    private fun traffic(rx: Boolean) = runCatching {
        if (rx) TrafficStats.getUidRxBytes(Process.myUid()) else TrafficStats.getUidTxBytes(Process.myUid())
    }.getOrDefault(-1L)

    private fun gcStat(name: String) = runCatching { Debug.getRuntimeStat(name)?.toLongOrNull() }.getOrNull()

    suspend fun record(update: (String) -> Unit) {
        val start = SystemClock.elapsedRealtime()
        val timestamp = System.currentTimeMillis()
        val file = reports.create(timestamp, header(timestamp))
        var bytes = file.length()
        var prevTime = start
        var prevCpu = Process.getElapsedCpuTime()
        var prevRx = traffic(true)
        var prevTx = traffic(false)
        var lastThreads = start
        var lastMemory = start - 10_000L
        threads.sample()
        java.io.FileOutputStream(file, true).use { output ->
            while (true) {
                // 同时最多留一个未响应的探针，避免主线程阻塞时积压消息。
                if (pulse?.received != -1L) pulse = Pulse().also { main.post(it) }
                delay(500)
                val beat = heartbeat()
                delay(500)
                val now = SystemClock.elapsedRealtime()
                val elapsed = now - start
                val dt = (now - prevTime).coerceAtLeast(1L)
                val cpu = Process.getElapsedCpuTime()
                val percent = ((cpu - prevCpu) * 100.0 / dt).roundToInt()
                val heap = (runtime.totalMemory() - runtime.freeMemory()) / 1024
                val rx = traffic(true)
                val tx = traffic(false)
                val net = network()
                val interval = counters.drain()
                requests += interval.count
                syncs += interval.syncStarts
                peakCpu = maxOf(peakCpu, percent)
                peakHeap = maxOf(peakHeap, heap)
                totalFrames += frames
                totalSlow += slow
                val sample = buildJsonObject {
                    put("type", "sample")
                    put("ms", elapsed)
                    put("intervalMs", dt)
                    put("foreground", visible)
                    put("network", net)
                    put("cpuPct", percent)
                    put("heapKB", heap)
                    put("nativeKB", Debug.getNativeHeapAllocatedSize() / 1024)
                    gcStat("art.gc.gc-count")?.let { put("gcCount", it) }
                    gcStat("art.gc.gc-time")?.let { put("gcMs", it) }
                    if (now - lastMemory >= 10_000) {
                        lastMemory = now
                        runCatching { Debug.getPss() }.getOrNull()?.let { put("pssKB", it) }
                        memory()?.let {
                            put("freeKB", it.availMem / 1024)
                            put("lowRam", it.lowMemory)
                        }
                    }
                    if (now - lastThreads >= 5_000) {
                        threads.sample()?.let {
                            put("threads", it)
                            put("threadIntervalMs", now - lastThreads)
                        }
                        lastThreads = now
                    }
                    if (prevRx >= 0 && rx >= prevRx) put("rxBytes", rx - prevRx)
                    if (prevTx >= 0 && tx >= prevTx) put("txBytes", tx - prevTx)
                    put("http", interval.requests)
                    put("syncStarts", interval.syncStarts)
                    put("stage", interval.stage)
                    put("stageMs", interval.stageMs)
                    put("main", beat)
                    if (frameMetricsEnabled || frames > 0) {
                        put("refreshHz", refreshHz)
                        put("frames", frames)
                        put("slow", slow)
                        put("maxFrameMs", worstFrame)
                        put("lostMetrics", missed)
                    }
                    put("summary", summary(elapsed))
                }
                val data = "$sample\n".toByteArray()
                val full = bytes + data.size > MAX_REPORT_BYTES - 1024
                if (!full) {
                    output.write(data)
                    bytes += data.size
                }
                val reason = when {
                    full -> "size"
                    stopRequested -> "user"
                    elapsed >= 600_000L -> "timeout"
                    else -> null
                }
                if (reason != null) {
                    val end = buildJsonObject {
                        put("type", "end")
                        put("ms", elapsed)
                        put("reason", reason)
                        put("summary", summary(elapsed))
                    }
                    output.write("$end\n".toByteArray())
                    break
                }
                val fps = if (frameMetricsEnabled) "${(frames * 1000.0 / dt).roundToInt()} 帧/秒" else "帧统计不可用"
                update("CPU $percent% · 堆 ${heap / 1024} MB · $fps\n" + summary(elapsed))
                prevTime = now
                prevCpu = cpu
                prevRx = rx
                prevTx = tx
                slow = 0
                frames = 0
                missed = 0
                worstFrame = 0
            }
        }
    }
}
