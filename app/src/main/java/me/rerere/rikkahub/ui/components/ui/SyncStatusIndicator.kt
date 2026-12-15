package me.rerere.rikkahub.ui.components.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Alert01
import me.rerere.hugeicons.stroke.AlertCircle
import me.rerere.hugeicons.stroke.CloudServer
import me.rerere.hugeicons.stroke.CloudUpload
import me.rerere.hugeicons.stroke.Refresh01
import me.rerere.hugeicons.stroke.Tick02
import me.rerere.rikkahub.data.datastore.SyncServerConfig
import me.rerere.rikkahub.data.sync.engine.AutoSyncCoordinator
import me.rerere.rikkahub.data.sync.engine.IncrementalSyncEngine
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.theme.LocalDarkMode
import me.rerere.ui.toast.ToastType
import org.koin.compose.koinInject

private val SyncSuccessGreenLight = Color(0xFF2E7D32)
private val SyncSuccessGreenDark = Color(0xFF66BB6A)
private val SyncPendingAmberLight = Color(0xFFF57F17)
private val SyncPendingAmberDark = Color(0xFFFFD54F)
private val SyncConflictOrangeLight = Color(0xFFE65100)
private val SyncConflictOrangeDark = Color(0xFFFFB74D)

private enum class TopBarSyncVisualState {
    SYNCING,
    ERROR,
    CONFLICT,
    PENDING_UPLOAD,
    OFFLINE,
    SUCCESS,
    IDLE,
}

/**
 * 顶栏轻量多态同步状态指示器（全纯内存 StateFlow，零 Room 查询，保护 32 位手表内存与帧率）：
 * - 同步中：转圈动画
 * - 同步失败：红色警告图标
 * - 存在未解决冲突：橙色感叹号圆圈
 * - 有本地待推变更或待传附件：琥珀色云上传图标
 * - 自动同步开启但实时通道已断开：灰色云朵图标（避免离线时给出假绿勾）
 * - 已对齐且实时在线：绿色对勾
 * - 未配置 Sync Token 时隐藏，不占用顶栏空间；点击可立即触发同步并重连实时通道。
 */
@Composable
fun SyncStatusIndicator(
    syncConfig: SyncServerConfig,
    modifier: Modifier = Modifier,
) {
    if (!syncConfig.isSyncEndpointConfigured) {
        return
    }

    val syncEngine: IncrementalSyncEngine = koinInject()
    val autoSyncCoordinator: AutoSyncCoordinator = koinInject()
    val isSyncing by syncEngine.isSyncing.collectAsStateWithLifecycle()
    val syncError by syncEngine.syncErrorMessage.collectAsStateWithLifecycle()
    val unresolvedConflicts by syncEngine.unresolvedConflictCount.collectAsStateWithLifecycle()
    val pendingFiles by syncEngine.pendingFileCount.collectAsStateWithLifecycle()
    val realtimeConnected by autoSyncCoordinator.realtimeConnected.collectAsStateWithLifecycle()
    val hasPendingLocalChanges by autoSyncCoordinator.hasPendingLocalChanges.collectAsStateWithLifecycle()
    val toaster = LocalToaster.current
    val darkMode = LocalDarkMode.current

    val visualState = when {
        isSyncing -> TopBarSyncVisualState.SYNCING
        syncError != null -> TopBarSyncVisualState.ERROR
        unresolvedConflicts > 0 -> TopBarSyncVisualState.CONFLICT
        hasPendingLocalChanges || pendingFiles > 0 -> TopBarSyncVisualState.PENDING_UPLOAD
        syncConfig.autoSyncEnabled && !realtimeConnected && syncConfig.lastSyncTime > 0L ->
            TopBarSyncVisualState.OFFLINE
        syncConfig.lastSyncTime > 0L -> TopBarSyncVisualState.SUCCESS
        else -> TopBarSyncVisualState.IDLE
    }

    IconButton(
        onClick = {
            if (!isSyncing) {
                if (syncConfig.autoSyncEnabled) {
                    autoSyncCoordinator.ensureRealtimeStreamRunning()
                }
                syncEngine.startBackgroundSync(syncConfig) { result ->
                    result.onSuccess { summary ->
                        toaster.show(summary.toToastMessage(), type = ToastType.Success)
                    }.onFailure { err ->
                        if (err !is CancellationException) {
                            toaster.show(err.message ?: "同步失败", type = ToastType.Error)
                        }
                    }
                }
            }
        },
        enabled = !isSyncing,
        modifier = modifier,
    ) {
        AnimatedContent(
            targetState = visualState,
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            label = "sync_status_indicator",
        ) { state ->
            when (state) {
                TopBarSyncVisualState.SYNCING -> {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                TopBarSyncVisualState.ERROR -> {
                    Icon(
                        imageVector = HugeIcons.Alert01,
                        contentDescription = "同步失败，点击重试",
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(18.dp),
                    )
                }
                TopBarSyncVisualState.CONFLICT -> {
                    Icon(
                        imageVector = HugeIcons.AlertCircle,
                        contentDescription = "存在未解决同步冲突，请前往备份与同步处理",
                        tint = if (darkMode) SyncConflictOrangeDark else SyncConflictOrangeLight,
                        modifier = Modifier.size(19.dp),
                    )
                }
                TopBarSyncVisualState.PENDING_UPLOAD -> {
                    Icon(
                        imageVector = HugeIcons.CloudUpload,
                        contentDescription = "有本地修改或附件等待同步，点击立即上传",
                        tint = if (darkMode) SyncPendingAmberDark else SyncPendingAmberLight,
                        modifier = Modifier.size(19.dp),
                    )
                }
                TopBarSyncVisualState.OFFLINE -> {
                    Icon(
                        imageVector = HugeIcons.CloudServer,
                        contentDescription = "实时同步通道未连接，点击重试连接并同步",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(19.dp),
                    )
                }
                TopBarSyncVisualState.SUCCESS -> {
                    Icon(
                        imageVector = HugeIcons.Tick02,
                        contentDescription = "已同步且实时在线",
                        tint = if (darkMode) SyncSuccessGreenDark else SyncSuccessGreenLight,
                        modifier = Modifier.size(20.dp),
                    )
                }
                TopBarSyncVisualState.IDLE -> {
                    Icon(
                        imageVector = HugeIcons.Refresh01,
                        contentDescription = "点击立即同步",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}
