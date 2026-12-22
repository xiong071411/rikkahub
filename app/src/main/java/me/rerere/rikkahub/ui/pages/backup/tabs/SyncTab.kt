package me.rerere.rikkahub.ui.pages.backup.tabs

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import me.rerere.ai.provider.ModelType
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Alert01
import me.rerere.hugeicons.stroke.Brain02
import me.rerere.hugeicons.stroke.Clean
import me.rerere.hugeicons.stroke.Refresh01
import me.rerere.hugeicons.stroke.View
import me.rerere.hugeicons.stroke.ViewOff
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.AttachmentDownloadPolicy
import me.rerere.rikkahub.data.datastore.SyncServerConfig
import me.rerere.rikkahub.data.db.entity.SyncConflictEntity
import me.rerere.rikkahub.ui.components.ai.ModelField
import me.rerere.rikkahub.ui.components.ai.ModelListSheet
import me.rerere.rikkahub.ui.components.ai.ReasoningButton
import me.rerere.rikkahub.ui.components.ai.rememberModelListState
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.pages.backup.BackupVM
import me.rerere.ui.toast.ToastType
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

// 线程安全单例时间格式化器，避免每次 Compose 重组重复构造 SimpleDateFormat（兼顾手表小屏性能与 GC 开销）
private val SYNC_TIME_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

private fun formatEpochMillis(epochMillis: Long): String {
    if (epochMillis <= 0L) return ""
    return Instant.ofEpochMilli(epochMillis)
        .atZone(ZoneId.systemDefault())
        .format(SYNC_TIME_FORMATTER)
}

private fun formatBytesReadable(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(Locale.US, "%.2f MB", mb)
    return String.format(Locale.US, "%.2f GB", mb / 1024.0)
}

private fun entityTypeLabel(entityType: String): String = when (entityType) {
    "conversation" -> "对话"
    "folder" -> "文件夹"
    "memory_file" -> "助手记忆"
    "assistant" -> "助手"
    "provider" -> "服务商"
    "favorite" -> "收藏"
    "media_session" -> "生图会话"
    "media_node" -> "生图节点"
    "media_record" -> "生图记录"
    "extra_setting" -> "扩展设置"
    "workspace" -> "工作区配置"
    "skill_bundle" -> "技能"
    "file_asset" -> "附件"
    "ui_preference" -> "界面偏好"
    "translation_history" -> "翻译历史"
    "usage_record" -> "用量记录"
    "gen_media" -> "旧版生图记录"
    "managed_file" -> "文件信息"
    "memory_progress" -> "记忆整理进度"
    else -> entityType
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SyncTab(
    vm: BackupVM,
) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val syncConfig = settings.syncServerConfig
    val isSyncing by vm.isSyncing.collectAsStateWithLifecycle()
    val realtimeConnected by vm.realtimeSyncConnected.collectAsStateWithLifecycle()
    val serverSupportsMemoryConsolidation by vm.serverSupportsMemoryConsolidation.collectAsStateWithLifecycle()
    val syncStatusMessage by vm.syncStatusMessage.collectAsStateWithLifecycle()
    val syncErrorMessage by vm.syncErrorMessage.collectAsStateWithLifecycle()
    val syncWarnings by vm.syncWarnings.collectAsStateWithLifecycle()
    val unresolvedConflicts by vm.unresolvedSyncConflicts.collectAsStateWithLifecycle()
    val syncDashboardStats by vm.syncDashboardStats.collectAsStateWithLifecycle()
    val pendingFileCount = syncDashboardStats.pendingFileCount
    val outboxCount = syncDashboardStats.outboxCount
    val currentRevision = syncDashboardStats.currentRevision

    val toaster = LocalToaster.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var isTesting by remember { mutableStateOf(false) }
    var isCleaningCache by remember { mutableStateOf(false) }
    var showCleanConfirmDialog by remember { mutableStateOf(false) }
    var showToken by remember { mutableStateOf(false) }
    var showConflictDialog by remember { mutableStateOf(false) }

    // 方案 2A：复用全端统一的 memoryModelId，在此页可直接选择服务端与全端共用的记忆整理模型
    val memoryModel = rememberModelListState(
        modelId = settings.memoryModelId,
        providers = settings.providers,
        type = ModelType.CHAT,
    )
    val mergeModel = rememberModelListState(
        modelId = settings.memoryMergeModelId,
        providers = settings.providers,
        type = ModelType.CHAT,
    )
    val fallbackModel = rememberModelListState(
        modelId = settings.memoryMergeFallbackModelId,
        providers = settings.providers,
        type = ModelType.CHAT,
    )
    val fastModel = rememberModelListState(
        modelId = settings.fastModelId,
        providers = settings.providers,
        type = ModelType.CHAT,
    )

    fun updateConfig(block: (SyncServerConfig) -> SyncServerConfig) {
        vm.updateSettings {
            it.copy(syncServerConfig = block(it.syncServerConfig))
        }
    }

    val isConfigured = syncConfig.serverUrl.trim().startsWith("http") && syncConfig.authToken.isNotBlank()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // 说明卡片
        CardGroup {
            formItem {
                Column(modifier = Modifier.padding(vertical = 4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "⚡ 自建全自动多端同步",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f),
                        )
                        val badgeContainer = when {
                            !isConfigured -> MaterialTheme.colorScheme.surfaceContainerHighest
                            syncConfig.autoSyncEnabled && realtimeConnected -> MaterialTheme.colorScheme.primaryContainer
                            syncConfig.autoSyncEnabled -> MaterialTheme.colorScheme.secondaryContainer
                            else -> MaterialTheme.colorScheme.surfaceContainerHighest
                        }
                        val badgeTextColor = when {
                            !isConfigured -> MaterialTheme.colorScheme.onSurfaceVariant
                            syncConfig.autoSyncEnabled && realtimeConnected -> MaterialTheme.colorScheme.onPrimaryContainer
                            syncConfig.autoSyncEnabled -> MaterialTheme.colorScheme.onSecondaryContainer
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        val badgeLabel = when {
                            !isConfigured -> "未配置"
                            syncConfig.autoSyncEnabled && realtimeConnected -> "实时在线"
                            syncConfig.autoSyncEnabled -> "自动同步"
                            else -> "手动模式"
                        }
                        Surface(
                            color = badgeContainer,
                            shape = RoundedCornerShape(999.dp),
                        ) {
                            Text(
                                text = badgeLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = badgeTextColor,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "所有网络环境下自动推送本地修改与秒级拉取云端更新，离线并发修改由服务端自动三方合并，切后台自动断开长连接省电。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // 未解决并发冲突保护横幅（仅极少数兜底场景出现）
        if (unresolvedConflicts.isNotEmpty()) {
            CardGroup {
                formItem {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = HugeIcons.Alert01,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = "检测到 ${unresolvedConflicts.size} 项未自动合并冲突",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                            Text(
                                text = "本地与云端双副本均已完整保留，未丢弃任何内容。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            FilledTonalButton(
                                onClick = { showConflictDialog = true },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("打开冲突中心处理 (${unresolvedConflicts.size})")
                            }
                        }
                    }
                }
            }
        }

        // 同步状态与自动开关
        CardGroup(title = { Text("同步状态与自动策略") }) {
            switchItem(
                checked = syncConfig.autoSyncEnabled,
                onCheckedChange = { enabled -> updateConfig { it.copy(autoSyncEnabled = enabled) } },
                headlineContent = { Text("全自动多端实时同步") },
                supportingContent = {
                    Text("Wi-Fi 与移动网络下均自动触发：发完消息、改完记忆或设置后自动推送，前台秒级接收其他设备更新")
                },
            )
            formItem {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                ) {
                    val neverStr = stringResource(R.string.backup_page_sync_server_never)
                    val lastSyncStr = remember(syncConfig.lastSyncTime, neverStr) {
                        if (syncConfig.lastSyncTime > 0L) formatEpochMillis(syncConfig.lastSyncTime) else neverStr
                    }

                    Text(
                        text = stringResource(R.string.backup_page_sync_server_last_time, lastSyncStr),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "当前修订游标: #$currentRevision · 待推变更: $outboxCount · 附件队列: $pendingFileCount",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    if (!syncConfig.syncFiles || pendingFileCount > 0) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = if (!syncConfig.syncFiles) {
                                "提示：当前已关闭附件文件传输，对话文字与记忆正常同步；缺失附件已记入队列 ($pendingFileCount)。"
                            } else {
                                "提示：当前有 $pendingFileCount 个附件待下次同步自动重试传输。"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.tertiary
                        )
                    }

                    if (syncConfig.authToken.isBlank()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "尚未填写 Sync Token：请在下方填入服务端配置的 RIKKA_SYNC_TOKEN。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }

                    AnimatedVisibility(visible = isSyncing) {
                        Column(modifier = Modifier.padding(top = 8.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Text(
                                    text = syncStatusMessage.ifEmpty {
                                        stringResource(
                                            R.string.backup_page_sync_server_syncing
                                        )
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }

                    syncErrorMessage?.let { message ->
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            message,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    syncWarnings.forEach { message ->
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            message,
                            color = MaterialTheme.colorScheme.tertiary,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                vm.triggerIncrementalSync { result ->
                                    result.onSuccess { summary ->
                                        toaster.show(
                                            summary.toToastMessage(),
                                            type = ToastType.Success
                                        )
                                    }.onFailure { e ->
                                        if (e !is kotlinx.coroutines.CancellationException) {
                                            e.printStackTrace()
                                            toaster.show(e.message ?: "同步失败", type = ToastType.Error)
                                        }
                                    }
                                }
                            },
                            enabled = !isSyncing && !isTesting && !isCleaningCache,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(HugeIcons.Refresh01, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.size(6.dp))
                            Text(stringResource(R.string.backup_page_sync_server_sync_now))
                        }

                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    isTesting = true
                                    try {
                                        val info = vm.testSyncServer()
                                        val caps = buildList {
                                            if (info.supports_auto_merge) add("自动合并")
                                            if (info.supports_events_stream) add("实时推送")
                                            if (info.supports_server_memory_consolidation) add("云端记忆")
                                        }.joinToString(" · ")
                                        val capSuffix = if (caps.isNotEmpty()) " [$caps]" else ""
                                        toaster.show(
                                            "连接成功 (Sync V${info.protocol_version}, Rev #${info.current_revision})$capSuffix",
                                            type = ToastType.Success
                                        )
                                    } catch (e: Exception) {
                                        e.printStackTrace()
                                        toaster.show(
                                            context.getString(R.string.backup_page_connection_failed, e.message ?: ""),
                                            type = ToastType.Error
                                        )
                                    } finally {
                                        isTesting = false
                                    }
                                }
                            },
                            enabled = !isSyncing && !isTesting && !isCleaningCache
                        ) {
                            if (isTesting) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            } else {
                                Text(stringResource(R.string.backup_page_sync_server_test))
                            }
                        }
                    }
                }
            }
        }

        // 云端记忆整理与统一模型选择（方案 2A）
        CardGroup(title = { Text("云端记忆整理与冲突融合") }) {
            val serverMemSupported = syncConfig.isServerMemoryConsolidationSupported(serverSupportsMemoryConsolidation)
            val showServerMemFallbackHint =
                settings.serverMemoryConsolidation && syncConfig.isSyncEndpointConfigured && !serverMemSupported
            switchItem(
                checked = settings.serverMemoryConsolidation,
                onCheckedChange = { enabled ->
                    vm.updateSettings { latest -> latest.copy(serverMemoryConsolidation = enabled) }
                },
                headlineContent = { Text("由服务端统一自动整理记忆") },
                supportingContent = {
                    if (showServerMemFallbackHint) {
                        val effectiveCap = serverSupportsMemoryConsolidation ?: syncConfig.serverSupportsMemoryConsolidation
                        Text(
                            text = if (effectiveCap == false) {
                                "当前同步服务器暂不支持云端记忆整理，已自动降级为本机整理；升级服务端后将自动恢复云端整理"
                            } else {
                                "尚未与当前服务器完成能力握手，确认支持前暂由本机兜底整理（点击“测试连接”或完成一次同步即可确认）"
                            },
                            color = MaterialTheme.colorScheme.error,
                        )
                    } else {
                        Text("开启自动同步时，新对话由服务端统一整理记忆并秒推回全端，手机/手表不再各自重复跑后台整理；仍随时支持在本机手动编辑或手动整理记忆")
                    }
                },
            )
            formItem(
                headlineContent = { Text("服务端记忆整理模型") },
                supportingContent = {
                    Text("与默认模型页同步统一，修改后自动生效于服务端与全部设备；未指定时跟随快速模型")
                },
                leadingContent = {
                    CardGroupIcon(
                        icon = HugeIcons.Brain02,
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    )
                },
            ) {
                ModelField(
                    model = memoryModel.currentModel,
                    onClick = { memoryModel.open() },
                    placeholder = stringResource(R.string.setting_model_page_memory_model_follow_fast),
                    onClear = { vm.updateSettings { latest -> latest.copy(memoryModelId = null) } },
                )
            }
            if (memoryModel.currentModel != null) {
                item(
                    headlineContent = { Text("记忆整理推理强度") },
                    trailingContent = {
                        ReasoningButton(
                            reasoningLevel = settings.memoryModelReasoningLevel,
                            onUpdateReasoningLevel = { level ->
                                vm.updateSettings { latest -> latest.copy(memoryModelReasoningLevel = level) }
                            },
                        )
                    },
                )
            }
            formItem(
                headlineContent = { Text("记忆冲突融合模型") },
                supportingContent = {
                    Text("仅在同一段记忆无法自动合并时使用。默认跟随记忆整理模型，未设置时跟随快速模型。")
                    if (settings.memoryMergeModelId != null && mergeModel.currentModel == null) {
                        TextButton(onClick = { vm.updateSettings { it.copy(memoryMergeModelId = null) } }) { Text("恢复跟随") }
                    }
                },
            ) {
                ModelField(
                    model = mergeModel.currentModel,
                    onClick = { mergeModel.open() },
                    placeholder = if (settings.memoryMergeModelId != null) "所选模型不可用" else
                        "跟随 · ${memoryModel.currentModel?.displayName ?: fastModel.currentModel?.displayName ?: "未设置"}",
                    onClear = { vm.updateSettings { it.copy(memoryMergeModelId = null) } },
                )
            }
            formItem(
                headlineContent = { Text("备用融合模型") },
                supportingContent = {
                    Text("仅在主模型不可用、超时或返回无效内容时尝试。全部失败时保留双副本。")
                    if (settings.memoryMergeFallbackModelId != null && fallbackModel.currentModel == null) {
                        TextButton(onClick = { vm.updateSettings { it.copy(memoryMergeFallbackModelId = null) } }) { Text("清除备用模型") }
                    }
                },
            ) {
                ModelField(
                    model = fallbackModel.currentModel,
                    onClick = { fallbackModel.open() },
                    placeholder = if (settings.memoryMergeFallbackModelId != null) "所选模型不可用" else "不启用备用模型",
                    onClear = { vm.updateSettings { it.copy(memoryMergeFallbackModelId = null) } },
                )
            }
            switchItem(
                checked = settings.learningMemorySearch,
                onCheckedChange = { enabled -> vm.updateSettings { it.copy(learningMemorySearch = enabled) } },
                headlineContent = { Text("按知识点检索学习记忆") },
                supportingContent = { Text("学习模式下可同时查找多个知识点。保留全文读取，关闭后恢复原有读取方式。") },
            )
        }

        // 本机附件同步策略与空间管理（仅作用于当前设备，不影响云端）
        CardGroup(title = { Text("本机附件同步与存储空间") }) {
            switchItem(
                checked = syncConfig.syncFiles,
                onCheckedChange = { enabled -> updateConfig { it.copy(syncFiles = enabled) } },
                headlineContent = { Text(stringResource(R.string.backup_page_sync_server_sync_files)) },
                supportingContent = {
                    Text("基于 SHA-256 增量校验上传与原子下载附件，支持断网续传")
                },
            )
            val currentAttachmentPolicy = syncConfig.effectiveAttachmentDownloadPolicy
            val policyOptions = listOf(
                Triple(
                    AttachmentDownloadPolicy.ALL,
                    "自动同步全部附件",
                    "同步时自动下载全部云端附件；若本机曾手动清理，进入会话时仍会按需补拉",
                ),
                Triple(
                    AttachmentDownloadPolicy.RECENT_7D,
                    "仅自动同步 7 天内附件",
                    "同步时仅自动下载 7 天内附件，7 天外旧附件点进会话时按需拉取（不自动清理本机缓存）",
                ),
                Triple(
                    AttachmentDownloadPolicy.ON_DEMAND,
                    "仅按需拉取附件",
                    "同步时仅上传本机新附件并同步头像/字体/技能，会话图片与文档仅在点进会话且本机缺失时拉取，最省手表空间",
                ),
            )
            policyOptions.forEach { (policy, title, desc) ->
                val selected = currentAttachmentPolicy == policy
                item(
                    onClick = if (syncConfig.syncFiles) {
                        { vm.updateAttachmentDownloadPolicy(policy) }
                    } else null,
                    headlineContent = { Text(title) },
                    supportingContent = { Text(desc) },
                    trailingContent = {
                        RadioButton(
                            selected = selected,
                            onClick = null,
                            enabled = syncConfig.syncFiles,
                        )
                    },
                )
            }
            item(
                onClick = if (isConfigured && !isSyncing && !isCleaningCache) {
                    { showCleanConfirmDialog = true }
                } else null,
                leadingContent = {
                    CardGroupIcon(
                        icon = HugeIcons.Clean,
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                },
                headlineContent = { Text("手动清理 7 天前已备份的本地附件") },
                supportingContent = {
                    Text("仅删除本机超过 7 天且已确认云端存在完整备份的对话/生图大附件，绝不删除云端与未上传文件")
                },
                trailingContent = {
                    if (isCleaningCache) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    }
                },
            )
        }

        // 服务器连接参数卡片
        CardGroup(title = { Text("服务器连接参数") }) {
            formItem {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedTextField(
                        value = syncConfig.serverUrl,
                        onValueChange = {
                            updateConfig { cfg ->
                                cfg.copy(
                                    serverUrl = it,
                                    serverSupportsMemoryConsolidation = if (cfg.serverUrl.trim() == it.trim()) {
                                        cfg.serverSupportsMemoryConsolidation
                                    } else {
                                        null
                                    },
                                )
                            }
                        },
                        label = { Text(stringResource(R.string.backup_page_sync_server_url)) },
                        placeholder = { Text("https://sync.qingningplayer.top") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = syncConfig.authToken,
                        onValueChange = { updateConfig { cfg -> cfg.copy(authToken = it) } },
                        label = { Text(stringResource(R.string.backup_page_sync_server_token)) },
                        placeholder = { Text("填入服务端 RIKKA_SYNC_TOKEN") },
                        singleLine = true,
                        visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { showToken = !showToken }) {
                                Icon(
                                    imageVector = if (showToken) HugeIcons.View else HugeIcons.ViewOff,
                                    contentDescription = null
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = syncConfig.deviceName,
                        onValueChange = { updateConfig { cfg -> cfg.copy(deviceName = it) } },
                        label = { Text("本机设备名称（可选）") },
                        placeholder = { Text("留空则自动使用设备型号") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }

    // 统一记忆整理模型选择弹窗
    ModelListSheet(state = memoryModel) { selected ->
        vm.updateSettings { latest -> latest.copy(memoryModelId = selected.id) }
    }

    ModelListSheet(state = mergeModel) { selected ->
        vm.updateSettings { it.copy(memoryMergeModelId = selected.id) }
    }
    ModelListSheet(state = fallbackModel) { selected ->
        vm.updateSettings { it.copy(memoryMergeFallbackModelId = selected.id) }
    }

    if (showCleanConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showCleanConfirmDialog = false },
            title = { Text("清理 7 天前本地附件") },
            text = {
                Text(
                    "将扫描本机超过 7 天的对话、图片与生图附件，并向服务端二次校验 SHA-256，仅删除已确认安全备份至云端的本地副本。\n\n" +
                        "• 云端完整附件绝不受影响\n" +
                        "• 未上传成功的新本地文件绝不删除\n" +
                        "• 头像、自定义字体与技能包绝不删除"
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showCleanConfirmDialog = false
                        scope.launch {
                            isCleaningCache = true
                            runCatching { vm.cleanOldUploadedAttachments(olderThanDays = 7) }
                                .onSuccess { res ->
                                    val msg = if (res.deletedFiles == 0) {
                                        if (res.skippedUnverified > 0) {
                                            "无可安全清理的旧附件（已保护 ${res.skippedUnverified} 个未备份文件）"
                                        } else {
                                            "本机没有超过 7 天且已备份的旧附件"
                                        }
                                    } else {
                                        val skipHint = if (res.skippedUnverified > 0) {
                                            "，已保护 ${res.skippedUnverified} 个未备份文件"
                                        } else {
                                            ""
                                        }
                                        "已清理 ${res.deletedFiles} 个旧附件，释放 ${formatBytesReadable(res.freedBytes)}$skipHint"
                                    }
                                    toaster.show(msg, type = ToastType.Success)
                                }
                                .onFailure { err ->
                                    toaster.show(err.message ?: "清理失败", type = ToastType.Error)
                                }
                            isCleaningCache = false
                        }
                    }
                ) {
                    Text("确认清理")
                }
            },
            dismissButton = {
                TextButton(onClick = { showCleanConfirmDialog = false }) {
                    Text("取消")
                }
            }
        )
    }

    if (showConflictDialog) {
        SyncConflictCenterDialog(
            conflicts = unresolvedConflicts,
            onDismissDialog = { showConflictDialog = false },
            onForkConversation = { item ->
                scope.launch {
                    runCatching { vm.forkConflictConversation(item) }
                        .onSuccess { forked ->
                            toaster.show("已另存为新对话：${forked.title}", type = ToastType.Success)
                        }
                        .onFailure { err ->
                            toaster.show(err.message ?: "另存失败", type = ToastType.Error)
                        }
                }
            },
            onApplyLocal = { item ->
                scope.launch {
                    runCatching { vm.applyConflictLocalCopy(item) }
                        .onSuccess {
                            toaster.show("已恢复本地副本，系统将自动推送至云端", type = ToastType.Success)
                        }
                        .onFailure { err ->
                            toaster.show(err.message ?: "应用本地副本失败", type = ToastType.Error)
                        }
                }
            },
            onKeepAttachments = { ids ->
                scope.launch {
                    runCatching { vm.dismissConflicts(ids) }
                        .onSuccess { toaster.show("已保留云端附件并归档 ${ids.size} 条冲突", type = ToastType.Success) }
                        .onFailure { toaster.show(it.message ?: "操作失败", type = ToastType.Error) }
                }
            },
            onKeepRemote = { item ->
                scope.launch {
                    runCatching { vm.dismissConflict(item) }
                        .onSuccess {
                            toaster.show("已保留云端版本并归档该冲突", type = ToastType.Success)
                        }
                        .onFailure { err ->
                            toaster.show(err.message ?: "操作失败", type = ToastType.Error)
                        }
                }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SyncConflictCenterDialog(
    conflicts: List<SyncConflictEntity>,
    onDismissDialog: () -> Unit,
    onForkConversation: (SyncConflictEntity) -> Unit,
    onApplyLocal: (SyncConflictEntity) -> Unit,
    onKeepRemote: (SyncConflictEntity) -> Unit,
    onKeepAttachments: (List<String>) -> Unit,
) {
    val attachments = remember(conflicts) {
        conflicts.filter { it.entityType == "file_asset" || it.entityType == "managed_file" }.map { it.id }
    }
    var pending by remember { mutableStateOf<List<String>>(emptyList()) }
    if (pending.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { pending = emptyList() },
            title = { Text("批量保留云端附件？") },
            text = { Text("将归档选中的 ${pending.size} 条附件冲突，不应用本地副本。会话、记忆和之后新增的冲突不受影响。") },
            confirmButton = {
                TextButton(onClick = {
                    onKeepAttachments(pending)
                    pending = emptyList()
                }) { Text("保留云端") }
            },
            dismissButton = { TextButton(onClick = { pending = emptyList() }) { Text("取消") } }
        )
        return
    }
    AlertDialog(
        onDismissRequest = onDismissDialog,
        title = {
            Text(
                text = "同步冲突中心 (${conflicts.size})",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            if (conflicts.isEmpty()) {
                Text("当前没有待处理的同步冲突。")
            } else {
                // 使用带稳定主键与 contentType 的 LazyColumn，防止多条冲突时造成帧抖动或内存暴涨
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(
                        items = conflicts,
                        key = { it.id },
                        contentType = { "sync_conflict" }
                    ) { conflict ->
                        ConflictItemCard(
                            conflict = conflict,
                            onForkConversation = { onForkConversation(conflict) },
                            onApplyLocal = { onApplyLocal(conflict) },
                            onKeepRemote = { onKeepRemote(conflict) },
                        )
                    }
                }
            }
        },
        dismissButton = {
            if (attachments.size > 1) {
                TextButton(onClick = { pending = attachments }) { Text("全部附件保留云端 (${attachments.size})") }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismissDialog) {
                Text("关闭")
            }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConflictItemCard(
    conflict: SyncConflictEntity,
    onForkConversation: () -> Unit,
    onApplyLocal: () -> Unit,
    onKeepRemote: () -> Unit,
) {
    val createdTimeStr = remember(conflict.createdAt) {
        formatEpochMillis(conflict.createdAt)
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "[${entityTypeLabel(conflict.entityType)}] ${conflict.title}",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "基线 #${conflict.baseRevision} vs 云端 #${conflict.serverRevision} · $createdTimeStr",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (conflict.entityType == "conversation" && conflict.localPayload.isNotBlank()) {
                    FilledTonalButton(onClick = onForkConversation) {
                        Text("另存为新会话", style = MaterialTheme.typography.labelMedium)
                    }
                }
                OutlinedButton(onClick = onApplyLocal) {
                    Text("采用本地覆盖", style = MaterialTheme.typography.labelMedium)
                }
                TextButton(onClick = onKeepRemote) {
                    Text("保留云端", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}
