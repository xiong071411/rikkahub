package me.rerere.rikkahub.diagnostics

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Process
import android.view.Window
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.R
import java.io.File
import java.lang.ref.WeakReference

internal data class DiagnosticStatus(
    val recording: Boolean = false,
    val text: String = "",
)

internal fun Context.diagnosticReports() = DiagnosticReports(File(noBackupFilesDir, "performance"))

/** 用户在前台主动开始，离开页面继续采样，不持有唤醒锁。进程被回收后只恢复报告，不重启采集。 */
class PerformanceService : Service() {
    companion object {
        private const val CHANNEL = "performance_diagnostics"
        private const val NOTIFICATION = 2049
        private const val STOP = "stop_performance"
        private val state = MutableStateFlow(DiagnosticStatus())
        internal val status = state.asStateFlow()
        private var pendingStop = false
        private var instance: PerformanceService? = null
        private var window = WeakReference<Window>(null)

        internal fun start(context: Context) {
            if (state.value.recording) return
            pendingStop = false
            state.value = DiagnosticStatus(true, "正在启动…")
            try {
                ContextCompat.startForegroundService(context, Intent(context, PerformanceService::class.java))
            } catch (_: Exception) {
                state.value = DiagnosticStatus(text = "系统未允许启动诊断，请在前台重试")
            }
        }

        internal fun stop() {
            pendingStop = true
            instance?.sampler?.stopRequested = true
        }

        // Activity 切换与监听器增删均在主线程，避免服务持有销毁后的窗口。
        internal fun onWindowStarted(current: Window) {
            window.get()?.let { instance?.detach(it) }
            window = WeakReference(current)
            instance?.attach(current)
        }

        internal fun onWindowStopped(current: Window) {
            if (window.get() !== current) return
            instance?.detach(current)
            window.clear()
        }
    }

    private var sampler: PerformanceSampler? = null
    private var worker: HandlerThread? = null
    private var recording: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            if (sampler == null) stopSelf() else stop()
            return START_NOT_STICKY
        }
        if (recording != null) return START_NOT_STICKY
        try {
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(
                NotificationChannel(CHANNEL, "性能诊断", NotificationManager.IMPORTANCE_LOW)
            )
            val stopAction = PendingIntent.getService(
                this, NOTIFICATION, Intent(this, PerformanceService::class.java).setAction(STOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            startForeground(
                NOTIFICATION,
                NotificationCompat.Builder(this, CHANNEL)
                    .setSmallIcon(R.drawable.ic_stat_rikkahub)
                    .setContentTitle("正在记录 RikkaHub 性能")
                    .setContentText("最多记录 10 分钟，报告仅保存在本机")
                    .addAction(0, "停止并保存", stopAction)
                    .setSilent(true)
                    .setOngoing(true)
                    .build()
            )
            val thread = HandlerThread("RikkaProbe", Process.THREAD_PRIORITY_BACKGROUND)
            worker = thread
            thread.start()
            val handler = Handler(thread.looper)
            val session = PerformanceSampler(this, diagnosticReports(), PerformanceTrace.begin())
            session.stopRequested = pendingStop
            sampler = session
            instance = this
            window.get()?.let { attach(it) }
            recording = CoroutineScope(Dispatchers.Main).launch {
                val message = try {
                    withContext(handler.asCoroutineDispatcher()) {
                        session.record { state.value = DiagnosticStatus(true, it) }
                    }
                    "记录已保存"
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    "记录中断，请检查本机存储空间"
                }
                finishRecording(message)
            }
        } catch (_: Exception) {
            finishRecording("无法启动性能诊断")
        }
        return START_NOT_STICKY
    }

    private fun attach(current: Window) {
        val session = sampler ?: return
        session.visible = true
        val handler = worker?.looper?.let { Handler(it) } ?: return
        session.frameMetricsEnabled = runCatching {
            session.refreshHz = current.decorView.display?.refreshRate?.takeIf { it in 1f..500f } ?: 60f
            current.addOnFrameMetricsAvailableListener(session.frameListener, handler)
        }.isSuccess
    }

    private fun detach(current: Window) {
        val session = sampler ?: return
        session.visible = false
        if (session.frameMetricsEnabled) {
            runCatching { current.removeOnFrameMetricsAvailableListener(session.frameListener) }
            session.frameMetricsEnabled = false
        }
    }

    private fun finishRecording(message: String) {
        window.get()?.let { detach(it) }
        instance = null
        PerformanceTrace.active = null
        sampler = null
        worker?.quitSafely()
        worker = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        state.value = DiagnosticStatus(text = message)
    }

    override fun onDestroy() {
        recording?.cancel()
        if (instance === this) finishRecording("记录已中断")
        super.onDestroy()
    }
}
