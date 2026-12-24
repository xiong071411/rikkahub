package me.rerere.rikkahub.ui.pages.setting

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.devicePerformanceMode
import me.rerere.rikkahub.diagnostics.DiagnosticReport
import me.rerere.rikkahub.diagnostics.PerformanceService
import me.rerere.rikkahub.diagnostics.ReportUploadError
import me.rerere.rikkahub.diagnostics.diagnosticReports
import me.rerere.rikkahub.diagnostics.uploadEndpoint
import me.rerere.rikkahub.diagnostics.uploadReport
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.context.LocalPerformanceMode
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.ui.toast.ToastType
import okhttp3.OkHttpClient
import org.koin.compose.koinInject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val reportTime = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")

@Composable
fun PerformancePage() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val toaster = LocalToaster.current
    val client = koinInject<OkHttpClient>()
    val settings by koinInject<SettingsStore>().settingsFlow.collectAsStateWithLifecycle()
    val config = settings.syncServerConfig
    val endpoint = remember(config.serverUrl, config.authToken) { uploadEndpoint(config) }
    val performanceMode = LocalPerformanceMode.current
    var savingMode by remember { mutableStateOf(false) }
    val state by PerformanceService.status.collectAsStateWithLifecycle()
    val store = remember(context) { context.diagnosticReports() }
    var reports by remember { mutableStateOf(emptyList<DiagnosticReport>()) }
    var refresh by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf<DiagnosticReport?>(null) }
    var uploading by remember(endpoint) { mutableStateOf<DiagnosticReport?>(null) }
    var deleting by remember { mutableStateOf<DiagnosticReport?>(null) }

    LaunchedEffect(store, state.recording, refresh) {
        if (!state.recording) reports = withContext(Dispatchers.IO) { store.list() }
    }

    fun perform(failure: String, action: suspend () -> String) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val message = withContext(Dispatchers.IO) { action() }
                toaster.show(message, ToastType.Success)
                refresh++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toaster.show((e as? ReportUploadError)?.hint ?: failure, ToastType.Error)
            } finally {
                busy = false
            }
        }
    }

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val report = exporting
        exporting = null
        if (uri != null && report != null) {
            perform("无法写入所选文件") {
                val bytes = store.read(report.file)
                checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
                "已导出完整报告"
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("性能模式与诊断") },
                navigationIcon = { BackButton() },
                colors = CustomColors.topBarColors,
            )
        },
        containerColor = CustomColors.topBarColors.containerColor,
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            CardGroup {
                switchItem(
                    checked = performanceMode,
                    enabled = !savingMode,
                    headlineContent = { Text("性能模式") },
                    supportingContent = {
                        Text("减少动画和模糊效果，降低生成时的刷新频率。仅保存在本机，不参与云同步。")
                    },
                    onCheckedChange = { enabled ->
                        savingMode = true
                        scope.launch {
                            try {
                                devicePerformanceMode.save(context.noBackupFilesDir, enabled)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                toaster.show("无法保存性能模式，请重试", ToastType.Error)
                            } finally {
                                savingMode = false
                            }
                        }
                    },
                )
            }
            CardGroup(title = { Text("性能诊断") }) {
                formItem(headlineContent = {
                    Text(
                        if (state.recording) "正在记录" else "本机性能记录",
                        style = MaterialTheme.typography.titleMediumEmphasized,
                    )
                }) {
                    if (state.text.isNotEmpty()) Text(state.text, style = MaterialTheme.typography.bodyMedium)
                    Button(
                        onClick = {
                            if (state.recording) PerformanceService.stop() else PerformanceService.start(context)
                        },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(if (state.recording) "停止并保存" else "开始记录") }
                    Text(
                        "先断网使用 1 分钟，联网后继续使用 2 分钟，再切到后台 1 分钟。返回这里停止记录。最多记录 10 分钟。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                item(
                    headlineContent = { Text("每秒采样 · 单核满载为 100%") },
                    supportingContent = {
                        Text("记录设备型号、内存、线程、实际绘制帧、网络与同步统计。主线程响应超过 500 毫秒时尝试抓取调用栈。静止时帧数低属正常。")
                    },
                )
            }
            if (!state.recording) {
                Text(
                    if (busy) "正在处理报告…" else "仅保留最近 3 份。不会自动上传，不记录聊天内容、请求正文或令牌。",
                    style = MaterialTheme.typography.bodyMedium,
                )
                for (report in reports) {
                    val time = remember(report.file) {
                        Instant.ofEpochMilli(report.file.nameWithoutExtension.toLong()).atZone(ZoneId.systemDefault()).format(reportTime)
                    }
                    val receipt = report.receipt
                    CardGroup(title = { Text(time) }) {
                        item(
                            headlineContent = { Text(report.summary) },
                            supportingContent = { if (receipt != null) Text("云端编号 $receipt") },
                        )
                        if (!busy) {
                            if (endpoint != null) {
                                item(
                                    headlineContent = { Text(if (receipt == null) "上传到 Sync V2" else "再次上传") },
                                    supportingContent = { Text(endpoint.host) },
                                    onClick = { uploading = report },
                                )
                            } else {
                                item(headlineContent = { Text("配置增量同步地址和令牌后可手动上传") })
                            }
                            item(
                                headlineContent = { Text("导出完整报告") },
                                onClick = {
                                    exporting = report
                                    try {
                                        save.launch("RikkaHub-${report.file.nameWithoutExtension}.jsonl.txt")
                                    } catch (_: ActivityNotFoundException) {
                                        exporting = null
                                        toaster.show("系统未提供文件选择器，可手动上传或复制摘要", ToastType.Error)
                                    }
                                },
                            )
                            item(
                                headlineContent = { Text("复制摘要和编号") },
                                onClick = {
                                    val text = "RikkaHub $time\n${report.summary}" + (receipt?.let { "\n云端编号 $it" } ?: "")
                                    runCatching {
                                        checkNotNull(context.getSystemService(ClipboardManager::class.java))
                                            .setPrimaryClip(ClipData.newPlainText("性能摘要", text))
                                    }.onSuccess { toaster.show("已复制摘要") }
                                        .onFailure { toaster.show("无法访问剪贴板", ToastType.Error) }
                                },
                            )
                            item(
                                headlineContent = { Text("删除本机报告", color = MaterialTheme.colorScheme.error) },
                                onClick = { deleting = report },
                            )
                        }
                    }
                }
            }
        }
    }

    val selected = uploading
    if (selected != null && endpoint != null) {
        AlertDialog(
            onDismissRequest = { uploading = null },
            title = { Text("上传这份报告？") },
            text = {
                val warning = if (endpoint.isHttps) "" else "当前使用 HTTP，报告和令牌将以明文传输。"
                Text(
                    "将设备信息、性能统计和卡顿调用栈发送到 ${endpoint.host}:${endpoint.port}，供服务器管理员排查。$warning",
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    uploading = null
                    perform("上传失败，请检查网络和服务器设置") {
                        val id = uploadReport(client, config, store.read(selected.file))
                        store.receipt(selected.file).writeText(id)
                        "上传成功，编号 $id"
                    }
                }) { Text("上传") }
            },
            dismissButton = { TextButton(onClick = { uploading = null }) { Text("取消") } },
        )
    }
    deleting?.let { report ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("删除本机报告？") },
            text = { Text("已上传的云端副本不受影响。") },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    perform("删除失败") {
                        store.delete(report.file)
                        "本机报告已删除"
                    }
                }) { Text("删除") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } },
        )
    }
}
