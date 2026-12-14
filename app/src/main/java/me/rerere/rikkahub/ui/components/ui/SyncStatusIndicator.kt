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
import me.rerere.hugeicons.stroke.Refresh01
import me.rerere.hugeicons.stroke.Tick02
import me.rerere.rikkahub.data.datastore.SyncServerConfig
import me.rerere.rikkahub.data.sync.engine.IncrementalSyncEngine
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.theme.LocalDarkMode
import me.rerere.ui.toast.ToastType
import org.koin.compose.koinInject

private val SyncSuccessGreenLight = Color(0xFF2E7D32)
private val SyncSuccessGreenDark = Color(0xFF66BB6A)

private enum class TopBarSyncVisualState {
    SYNCING,
    SUCCESS,
    ERROR,
    IDLE,
}

/**
 * 顶栏轻量同步状态指示器：
 * - 未配置 Sync Token 时隐藏，不占用顶栏空间；
 * - 同步中显示转圈动画，同步完成后显示绿色对勾，出错显示警告图标；
 * - 独立读取内存态 StateFlow（零 SQLite 查询），仅自身局部重组，不影响聊天列表性能。
 */
@Composable
fun SyncStatusIndicator(
    syncConfig: SyncServerConfig,
    modifier: Modifier = Modifier,
) {
    if (!syncConfig.serverUrl.trim().startsWith("http") || syncConfig.authToken.isBlank()) {
        return
    }

    val syncEngine: IncrementalSyncEngine = koinInject()
    val isSyncing by syncEngine.isSyncing.collectAsStateWithLifecycle()
    val syncError by syncEngine.syncErrorMessage.collectAsStateWithLifecycle()
    val toaster = LocalToaster.current
    val darkMode = LocalDarkMode.current

    val visualState = when {
        isSyncing -> TopBarSyncVisualState.SYNCING
        syncError != null -> TopBarSyncVisualState.ERROR
        syncConfig.lastSyncTime > 0L -> TopBarSyncVisualState.SUCCESS
        else -> TopBarSyncVisualState.IDLE
    }

    IconButton(
        onClick = {
            if (!isSyncing) {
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
                TopBarSyncVisualState.SUCCESS -> {
                    Icon(
                        imageVector = HugeIcons.Tick02,
                        contentDescription = "已同步",
                        tint = if (darkMode) SyncSuccessGreenDark else SyncSuccessGreenLight,
                        modifier = Modifier.size(20.dp),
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
