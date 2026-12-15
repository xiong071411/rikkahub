package me.rerere.rikkahub.ui.pages.setting

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import me.rerere.rikkahub.data.ai.mcp.McpManager
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.sync.engine.AutoSyncCoordinator
import me.rerere.rikkahub.data.sync.engine.IncrementalSyncEngine
import me.rerere.rikkahub.data.sync.engine.SyncDashboardSnapshot
import me.rerere.rikkahub.data.sync.engine.SyncSummary

class SettingVM(
    private val settingsStore: SettingsStore,
    private val mcpManager: McpManager,
    private val incrementalSyncEngine: IncrementalSyncEngine,
    private val autoSyncCoordinator: AutoSyncCoordinator,
) :
    ViewModel() {
    // 设置在应用启动时就读进了内存，初始值直接取当前值；
    // 用占位值的话，每次进设置页第一帧都是默认设置，随后才跳成真实数据
    val settings: StateFlow<Settings> = settingsStore.settingsFlow
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Lazily,
            initialValue = settingsStore.settingsFlow.value.takeUnless { it.init }
                ?: Settings(init = true, providers = emptyList()),
        )

    val launchCount: StateFlow<Int> = settingsStore.launchCountFlow
        .stateIn(viewModelScope, SharingStarted.Lazily, 0)

    val isSyncing: StateFlow<Boolean> = incrementalSyncEngine.isSyncing
    val realtimeSyncConnected: StateFlow<Boolean> = autoSyncCoordinator.realtimeConnected
    val syncStatusMessage: StateFlow<String> = incrementalSyncEngine.syncStatusMessage
    val syncErrorMessage: StateFlow<String?> = incrementalSyncEngine.syncErrorMessage

    // 合并为单条按需 Room Flow（WhileSubscribed），离开设置页 2 秒后解绑，避免 4 条并发查询争抢 32 位游标内存
    val syncDashboardStats: StateFlow<SyncDashboardSnapshot> = incrementalSyncEngine.observeDashboardStats()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(2_000), SyncDashboardSnapshot())

    fun triggerIncrementalSync(
        onComplete: ((Result<SyncSummary>) -> Unit)? = null,
    ) {
        incrementalSyncEngine.startBackgroundSync(
            config = settings.value.syncServerConfig,
            onComplete = onComplete,
        )
    }

    fun updateSettings(fn: (Settings) -> Settings) {
        viewModelScope.launch {
            settingsStore.update(fn)
        }
    }
}
