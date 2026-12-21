package me.rerere.rikkahub.service

import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.PersistableBundle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.CHAT_COMPLETED_NOTIFICATION_CHANNEL_ID
import me.rerere.rikkahub.conversationIntent
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.sync.engine.CloudRequestRejected
import me.rerere.rikkahub.data.sync.engine.IncrementalSyncEngine
import me.rerere.rikkahub.utils.sendNotification
import org.koin.android.ext.android.get
import kotlin.uuid.Uuid

// 没有推送通道时交给系统调度，仅有未完成的任务才检查，断网和待机时允许延迟。
class CloudNotificationJob : JobService() {
    companion object {
        fun schedule(context: Context, id: Uuid, task: String, notifiedTool: String = "") {
            val args = PersistableBundle().apply {
                putString("id", id.toString())
                putString("task", task)
                putString("notifiedTool", notifiedTool)
            }
            val info = JobInfo.Builder(id.hashCode(), ComponentName(context, CloudNotificationJob::class.java))
                .setExtras(args)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setMinimumLatency(60000L)
                .setBackoffCriteria(90000L, JobInfo.BACKOFF_POLICY_LINEAR)
                .build()
            runCatching { context.getSystemService(JobScheduler::class.java)?.schedule(info) }
        }
    }

    private val checks = mutableMapOf<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        val id = Uuid.parse(params.extras.getString("id") ?: return false)
        val jobId = params.extras.getString("task") ?: return false
        checks[params.jobId] = get<AppScope>().launch {
            var notifiedTool: String? = null
            val retry = try {
                val settings = get<SettingsStore>().awaitLoaded()
                if (!settings.syncServerConfig.isSyncEndpointConfigured ||
                    !settings.displaySetting.enableNotificationOnMessageGeneration
                ) {
                    false
                } else {
                    val engine = get<IncrementalSyncEngine>()
                    val turn = engine.cloudApi().request(id, "?brief=true")
                    if (turn.jobId != jobId) {
                        false
                    } else {
                        val pending = turn.pendingToolId.ifBlank { "waiting" }
                        val newApproval = turn.status == "waiting" && params.extras.getString("notifiedTool") != pending
                        if (!turn.active || newApproval) {
                            if (!turn.active) engine.startBackgroundSync()
                            if (newApproval) notifiedTool = pending
                            sendNotification(CHAT_COMPLETED_NOTIFICATION_CHANNEL_ID, params.jobId) {
                                title = when (turn.status) {
                                    "done" -> "云端回复已完成"
                                    "waiting" -> "云端工具等待确认"
                                    "stopped" -> "云端任务已停止"
                                    else -> "云端任务需要处理"
                                }
                                content = "点击查看会话"
                                autoCancel = true
                                contentIntent = PendingIntent.getActivity(
                                    this@CloudNotificationJob, params.jobId, conversationIntent(this@CloudNotificationJob, id.toString()),
                                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                                )
                            }
                        }
                        turn.active && !newApproval
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: CloudRequestRejected) {
                false
            } catch (_: Exception) {
                true
            }
            checks.remove(params.jobId)
            jobFinished(params, retry)
            // 可能在网页或另一台设备上审批。只提醒同一次审批一次，仍按系统退避检查最终结果。
            notifiedTool?.let { schedule(this@CloudNotificationJob, id, jobId, it) }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        checks.remove(params.jobId)?.cancel()
        return true
    }
}
