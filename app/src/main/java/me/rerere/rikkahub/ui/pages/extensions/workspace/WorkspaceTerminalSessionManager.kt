package me.rerere.rikkahub.ui.pages.extensions.workspace

import android.content.Context
import android.util.Log
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalTransport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.db.entity.WorkspaceEntity
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.workspace.WorkspaceManager
import me.rerere.workspace.WorkspaceMountUnavailableException
import java.util.concurrent.atomic.AtomicLong

/**
 * 独立于终端页面生命周期持有所有工作区的终端会话，支持在同一顶部标签栏里跨工作区多标签混排与保活。
 *
 * 终端页仅把 [com.termux.view.TerminalView] 绑定到当前选中的标签；跳去文件管理或其他页面时，
 * 各个工作区的 SSH/本地 Shell 与屏幕缓冲都会持续保活，直到显式关闭标签、删除工作区或进程自行退出。
 */
class WorkspaceTerminalSessionManager internal constructor(
    context: Context,
    private val appScope: AppScope,
    private val workspaceManager: WorkspaceManager,
    private val workspaceRepository: WorkspaceRepository,
) {
    private val appContext = context.applicationContext
    private val deckState = MutableStateFlow(WorkspaceTerminalDeckState())
    private val nextTabId = AtomicLong(1)
    private val nextErrorId = AtomicLong(1)
    private val creationJobs = mutableMapOf<String, Job>()

    internal fun observeDeck(): StateFlow<WorkspaceTerminalDeckState> = deckState.asStateFlow()

    /**
     * 打开指定工作区：若顶部栏已有该工作区的标签则直接切到其最新标签，否则新建一个标签并选中。
     */
    internal fun openOrSelectWorkspace(workspace: WorkspaceEntity) {
        val existing = deckState.value.tabs
            .lastOrNull { it.workspaceRoot == workspace.root && !it.finished }
            ?: deckState.value.tabs.lastOrNull { it.workspaceRoot == workspace.root }
        if (existing != null) {
            selectTab(existing.id)
            return
        }
        launchCreateTab(workspace = workspace, onlyIfEmptyForWorkspace = true, replaceTabId = null)
    }

    internal fun createTab(workspace: WorkspaceEntity) {
        launchCreateTab(workspace = workspace, onlyIfEmptyForWorkspace = false, replaceTabId = null)
    }

    internal fun reconnectTab(tabId: Long) {
        val target = deckState.value.tabs.firstOrNull { it.id == tabId } ?: return
        appScope.launch(Dispatchers.Main.immediate) {
            val workspace = workspaceRepository.getById(target.workspaceId) ?: return@launch
            launchCreateTab(workspace = workspace, onlyIfEmptyForWorkspace = false, replaceTabId = tabId)
        }
    }

    internal fun selectTab(tabId: Long) {
        deckState.update { state ->
            if (state.tabs.none { it.id == tabId }) state else state.copy(selectedTabId = tabId)
        }
    }

    internal fun closeTab(tabId: Long) {
        var closedTab: WorkspaceTerminalTab? = null
        deckState.update { state ->
            val closedIndex = state.tabs.indexOfFirst { it.id == tabId }
            if (closedIndex < 0) return@update state

            closedTab = state.tabs[closedIndex]
            val remainingTabs = state.tabs.filterNot { it.id == tabId }
            val selectedTabId = if (state.selectedTabId == tabId) {
                remainingTabs.getOrNull(closedIndex)?.id
                    ?: remainingTabs.getOrNull(closedIndex - 1)?.id
            } else {
                state.selectedTabId
            }
            state.copy(
                tabs = remainingTabs,
                selectedTabId = selectedTabId,
            )
        }

        // 先从 UI 可观察状态移除再终止会话，避免 finish 回调在销毁 TerminalView 期间把标签写回界面。
        closedTab?.let { tab ->
            tab.client.terminalView = null
            tab.session.finishIfRunning()
        }
    }

    internal fun clearLastError(errorId: Long) {
        deckState.update { state ->
            if (state.lastError?.id == errorId) state.copy(lastError = null) else state
        }
    }

    /**
     * 在替换 Rootfs 或删除工作区前停止该工作区下的全部终端会话。
     */
    internal suspend fun closeWorkspace(root: String) = withContext(Dispatchers.Main.immediate) {
        creationJobs[root]?.cancelAndJoin()

        val removedTabs = mutableListOf<WorkspaceTerminalTab>()
        deckState.update { state ->
            val (toRemove, remaining) = state.tabs.partition { it.workspaceRoot == root }
            removedTabs += toRemove
            val nextSelectedId = if (state.selectedTabId != null && remaining.any { it.id == state.selectedTabId }) {
                state.selectedTabId
            } else {
                remaining.lastOrNull()?.id
            }
            state.copy(
                tabs = remaining,
                selectedTabId = nextSelectedId,
                creatingWorkspaceRoots = state.creatingWorkspaceRoots - root,
                readinessByRoot = state.readinessByRoot - root,
                nextNumberByRoot = state.nextNumberByRoot - root,
                lastError = state.lastError?.takeUnless { it.root == root },
            )
        }
        removedTabs.forEach { tab ->
            tab.client.terminalView = null
            tab.session.finishIfRunning()
        }
    }

    private fun launchCreateTab(
        workspace: WorkspaceEntity,
        onlyIfEmptyForWorkspace: Boolean,
        replaceTabId: Long?,
    ) {
        val root = workspace.root
        if (root in creationJobs) return

        lateinit var job: Job
        job = appScope.launch(Dispatchers.Main.immediate, start = CoroutineStart.LAZY) {
            try {
                createTabInternal(
                    cachedWorkspace = workspace,
                    onlyIfEmptyForWorkspace = onlyIfEmptyForWorkspace,
                    replaceTabId = replaceTabId,
                )
            } finally {
                creationJobs.remove(root, job)
            }
        }
        creationJobs[root] = job
        job.start()
    }

    private suspend fun createTabInternal(
        cachedWorkspace: WorkspaceEntity,
        onlyIfEmptyForWorkspace: Boolean,
        replaceTabId: Long?,
    ) = withContext(Dispatchers.Main.immediate) {
        // 调用方拿到的可能是旧快照，挂载表与 SSH 配置以数据库为准
        val workspace = workspaceRepository.getById(cachedWorkspace.id) ?: cachedWorkspace
        val root = workspace.root
        val snapshot = deckState.value
        if (root in snapshot.creatingWorkspaceRoots) return@withContext
        if (onlyIfEmptyForWorkspace && snapshot.tabs.any { it.workspaceRoot == root }) {
            val existing = snapshot.tabs.lastOrNull { it.workspaceRoot == root && !it.finished }
                ?: snapshot.tabs.lastOrNull { it.workspaceRoot == root }
            if (existing != null) selectTab(existing.id)
            return@withContext
        }

        deckState.update {
            it.copy(
                creatingWorkspaceRoots = it.creatingWorkspaceRoots + root,
                lastError = it.lastError?.takeUnless { err -> err.root == root },
            )
        }

        val currentReadiness = deckState.value.readinessByRoot[root] ?: WorkspaceTerminalReadiness.Loading
        val prepared = if (!workspace.capabilities().rootfs ||
            currentReadiness == WorkspaceTerminalReadiness.Ready
        ) {
            true
        } else {
            try {
                withContext(Dispatchers.IO) {
                    if (!workspaceManager.hasRootfs(root)) {
                        false
                    } else {
                        workspaceManager.prepareTerminal(root, appContext.activeDnsServers())
                        true
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                Log.e(TAG, "Failed to prepare terminal for workspace $root", error)
                false
            }
        }

        if (!prepared) {
            val message = appContext.getString(R.string.workspace_terminal_not_installed)
            deckState.update {
                it.copy(
                    creatingWorkspaceRoots = it.creatingWorkspaceRoots - root,
                    readinessByRoot = it.readinessByRoot + (root to WorkspaceTerminalReadiness.NotInstalled),
                    lastError = TerminalCreationError(
                        id = nextErrorId.getAndIncrement(),
                        root = root,
                        message = "${workspace.name}：$message",
                    ),
                )
            }
            return@withContext
        }

        val replacedTab = replaceTabId?.let { id -> deckState.value.tabs.firstOrNull { it.id == id } }
        val tabId = nextTabId.getAndIncrement()
        val tabNumber = replacedTab?.number ?: (deckState.value.nextNumberByRoot[root] ?: 1)
        val client = WorkspaceTerminalSessionClient(
            context = appContext,
            onTitleUpdated = { title -> updateTitle(tabId, title) },
            onFinished = { markFinished(tabId) },
        )
        val result = runCatching {
            createWorkspaceTerminalSession(
                transport = terminalTransport(workspace),
                root = root,
                client = client,
            )
        }.onFailure { error ->
            Log.e(TAG, "Failed to create terminal for workspace $root", error)
        }
        val session = result.getOrNull()

        if (session == null) {
            val reason = when (val error = result.exceptionOrNull()) {
                is WorkspaceMountUnavailableException -> appContext.getString(
                    R.string.workspace_terminal_mounts_unavailable,
                    error.targets.joinToString(),
                )

                else -> error?.message ?: appContext.getString(R.string.workspace_terminal_start_failed)
            }
            deckState.update {
                it.copy(
                    creatingWorkspaceRoots = it.creatingWorkspaceRoots - root,
                    lastError = TerminalCreationError(
                        id = nextErrorId.getAndIncrement(),
                        root = root,
                        message = "${workspace.name}：$reason",
                    ),
                )
            }
            return@withContext
        }

        val newTab = WorkspaceTerminalTab(
            id = tabId,
            workspaceId = workspace.id,
            workspaceRoot = root,
            workspaceName = workspace.name,
            isSsh = workspace.isSsh(),
            number = tabNumber,
            session = session,
            client = client,
        )

        var oldTabToFinish: WorkspaceTerminalTab? = null
        deckState.update { state ->
            val replaceIndex = replaceTabId?.let { id -> state.tabs.indexOfFirst { it.id == id } } ?: -1
            val updatedTabs = if (replaceIndex >= 0) {
                oldTabToFinish = state.tabs[replaceIndex]
                state.tabs.toMutableList().apply { set(replaceIndex, newTab) }
            } else {
                state.tabs + newTab
            }
            val nextNumbers = if (replaceIndex >= 0) {
                state.nextNumberByRoot
            } else {
                state.nextNumberByRoot + (root to (tabNumber + 1))
            }
            state.copy(
                tabs = updatedTabs,
                selectedTabId = newTab.id,
                creatingWorkspaceRoots = state.creatingWorkspaceRoots - root,
                readinessByRoot = state.readinessByRoot + (root to WorkspaceTerminalReadiness.Ready),
                nextNumberByRoot = nextNumbers,
                lastError = state.lastError?.takeUnless { err -> err.root == root },
            )
        }

        oldTabToFinish?.let { oldTab ->
            oldTab.client.terminalView = null
            oldTab.session.finishIfRunning()
        }
    }

    private fun terminalTransport(workspace: WorkspaceEntity): TerminalTransport =
        if (workspace.isSsh()) {
            val settings = workspace.sshSettings() ?: error("SSH workspace config is missing: ${workspace.id}")
            SshTerminalTransport(address = "${settings.username}@${settings.host}:${settings.port}") { columns, rows ->
                workspaceRepository.openSshShell(workspace, columns, rows)
            }
        } else {
            workspaceManager.terminalLaunch(
                root = workspace.root,
                shellCompatibilityMode = workspace.shellCompatibilityMode,
                extraMounts = workspace.extraBindMounts(),
            )?.toTransport()
                ?: error("Interactive terminal is not supported")
        }

    private fun updateTitle(tabId: Long, title: String?) {
        val normalizedTitle = title?.trim()?.takeIf { it.isNotEmpty() }
        deckState.update { state ->
            if (state.tabs.none { it.id == tabId }) return@update state
            state.copy(
                tabs = state.tabs.map { tab ->
                    if (tab.id == tabId) tab.copy(title = normalizedTitle) else tab
                },
            )
        }
    }

    private fun markFinished(tabId: Long) {
        deckState.update { state ->
            if (state.tabs.none { it.id == tabId }) return@update state
            state.copy(
                tabs = state.tabs.map { tab ->
                    if (tab.id == tabId) tab.copy(finished = true) else tab
                },
            )
        }
    }

    private companion object {
        const val TAG = "WorkspaceTerminalManager"
    }
}

internal data class TerminalCreationError(
    val id: Long,
    val root: String,
    val message: String,
)

internal data class WorkspaceTerminalDeckState(
    val tabs: List<WorkspaceTerminalTab> = emptyList(),
    val selectedTabId: Long? = null,
    val creatingWorkspaceRoots: Set<String> = emptySet(),
    val readinessByRoot: Map<String, WorkspaceTerminalReadiness> = emptyMap(),
    val nextNumberByRoot: Map<String, Int> = emptyMap(),
    val lastError: TerminalCreationError? = null,
) {
    val selectedTab: WorkspaceTerminalTab?
        get() = tabs.firstOrNull { it.id == selectedTabId } ?: tabs.firstOrNull()

    val isCreatingAny: Boolean
        get() = creatingWorkspaceRoots.isNotEmpty()

    fun tabCountFor(root: String): Int = tabs.count { it.workspaceRoot == root }

    fun activeTabCountFor(root: String): Int = tabs.count { it.workspaceRoot == root && !it.finished }
}

internal data class WorkspaceTerminalTab(
    val id: Long,
    val workspaceId: String,
    val workspaceRoot: String,
    val workspaceName: String,
    val isSsh: Boolean,
    val number: Int,
    val session: TerminalSession,
    val client: WorkspaceTerminalSessionClient,
    val title: String? = null,
    val finished: Boolean = false,
)

internal enum class WorkspaceTerminalReadiness {
    Loading,
    Ready,
    NotInstalled,
}

internal fun formatWorkspaceTerminalTabLabel(
    workspaceName: String,
    tabNumber: Int,
    sessionTitle: String?,
    sameWorkspaceTabCount: Int,
): String {
    val cleanWorkspace = workspaceName.trim().ifEmpty { "终端" }
    val cleanTitle = sessionTitle?.trim()?.takeIf { it.isNotEmpty() }
    return when {
        cleanTitle != null && cleanTitle.equals(cleanWorkspace, ignoreCase = true) -> {
            if (sameWorkspaceTabCount > 1) "$cleanWorkspace #$tabNumber" else cleanWorkspace
        }
        cleanTitle != null -> "$cleanWorkspace · $cleanTitle"
        sameWorkspaceTabCount > 1 -> "$cleanWorkspace #$tabNumber"
        else -> cleanWorkspace
    }
}
