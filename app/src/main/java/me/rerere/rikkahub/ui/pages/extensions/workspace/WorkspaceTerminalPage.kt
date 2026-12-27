package me.rerere.rikkahub.ui.pages.extensions.workspace

import android.graphics.Typeface
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SecondaryScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.res.ResourcesCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.termux.view.TerminalView
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.CloudServer
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.FolderCode
import me.rerere.hugeicons.stroke.FolderOpen
import me.rerere.hugeicons.stroke.PencilEdit01
import me.rerere.hugeicons.stroke.Refresh01
import me.rerere.hugeicons.stroke.Settings03
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.db.entity.WorkspaceEntity
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.theme.ColorMode
import me.rerere.rikkahub.ui.theme.RikkahubTheme
import me.rerere.ui.toast.ToastType
import org.koin.compose.koinInject

@Composable
fun WorkspaceTerminalPage(id: String? = null) {
    val context = LocalContext.current
    val navController = LocalNavController.current
    val toaster = LocalToaster.current
    val workspaceRepository: WorkspaceRepository = koinInject()
    val sessionManager: WorkspaceTerminalSessionManager = koinInject()
    val prefsStore = remember(context) { TerminalPreferencesStore(context) }
    var uiPrefs by remember(prefsStore) { mutableStateOf(prefsStore.load()) }
    var showFontDialog by remember { mutableStateOf(false) }
    var showWorkspacePicker by remember { mutableStateOf(false) }
    var pendingCloseTabId by remember { mutableStateOf<Long?>(null) }

    val workspaces by remember(workspaceRepository) {
        workspaceRepository.listFlow()
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    val workspacesById = remember(workspaces) { workspaces.associateBy { it.id } }
    val deckState by sessionManager.observeDeck().collectAsStateWithLifecycle()

    // 仅在首次进入或目标工作区参数变化时自动选中/打开对应工作区，避免切到其他工作区标签后被覆盖。
    var handledInitialId by rememberSaveable(id) { mutableStateOf<String?>(null) }
    val initialWorkspace = remember(id, workspaces) {
        id?.let { targetId -> workspaces.firstOrNull { it.id == targetId } }
    }
    LaunchedEffect(initialWorkspace?.id) {
        val workspace = initialWorkspace ?: return@LaunchedEffect
        if (handledInitialId != workspace.id) {
            handledInitialId = workspace.id
            sessionManager.openOrSelectWorkspace(workspace)
        }
    }

    LaunchedEffect(deckState.lastError) {
        val error = deckState.lastError ?: return@LaunchedEffect
        if (deckState.tabs.isNotEmpty()) {
            toaster.show(error.message, type = ToastType.Error)
            sessionManager.clearLastError(error.id)
        }
    }

    fun updateFontSize(sp: Int) {
        val clamped = clampTerminalFontSize(sp)
        if (clamped != uiPrefs.fontSizeSp) {
            uiPrefs = uiPrefs.copy(fontSizeSp = clamped)
            prefsStore.saveFontSizeSp(clamped)
        }
    }

    fun cycleScrollMode() {
        val next = uiPrefs.scrollMode.next()
        uiPrefs = uiPrefs.copy(scrollMode = next)
        prefsStore.saveScrollMode(next)
    }

    fun toggleExtraKeysExpanded() {
        val next = !uiPrefs.extraKeysExpanded
        uiPrefs = uiPrefs.copy(extraKeysExpanded = next)
        prefsStore.saveExtraKeysExpanded(next)
    }

    fun requestCloseTab(tab: WorkspaceTerminalTab) {
        if (tab.finished) {
            sessionManager.closeTab(tab.id)
        } else {
            pendingCloseTabId = tab.id
        }
    }

    val activeWorkspace = deckState.selectedTab?.let { workspacesById[it.workspaceId] } ?: initialWorkspace

    val isInitializing = id != null && handledInitialId == null

    RikkahubTheme(colorMode = ColorMode.DARK) {
        Scaffold { innerPadding ->
            WorkspaceTerminalContent(
                state = deckState,
                workspacesById = workspacesById,
                initialWorkspace = initialWorkspace,
                isInitializing = isInitializing,
                hasAnyWorkspaces = workspaces.isNotEmpty(),
                uiPrefs = uiPrefs,
                contentPadding = innerPadding,
                onCreateTab = {
                    val target = activeWorkspace
                    if (target != null && target.supportsTerminal()) {
                        sessionManager.createTab(target)
                    } else {
                        showWorkspacePicker = true
                    }
                },
                onOpenWorkspacePicker = { showWorkspacePicker = true },
                onSelectTab = sessionManager::selectTab,
                onCloseTab = ::requestCloseTab,
                onOpenFiles = { workspaceId ->
                    navController.navigate(
                        Screen.WorkspaceDetail(
                            id = workspaceId,
                            initialTab = WORKSPACE_DETAIL_TAB_FILES,
                        )
                    )
                },
                onOpenWorkspaceDetail = { workspaceId ->
                    navController.navigate(
                        Screen.WorkspaceDetail(
                            id = workspaceId,
                            initialTab = WORKSPACE_DETAIL_TAB_BASIC,
                        )
                    )
                },
                onEditSsh = { workspaceId ->
                    navController.navigate(Screen.WorkspaceSshEditor(workspaceId))
                },
                onCreateTabForWorkspace = { workspaceId ->
                    val ws = workspacesById[workspaceId]
                    if (ws != null && ws.supportsTerminal()) {
                        sessionManager.createTab(ws)
                    }
                },
                onReconnectTab = sessionManager::reconnectTab,
                onUpdateFontSize = ::updateFontSize,
                onOpenFontDialog = { showFontDialog = true },
                onCycleScrollMode = ::cycleScrollMode,
                onToggleExtraKeysExpanded = ::toggleExtraKeysExpanded,
            )
        }

        if (showFontDialog) {
            TerminalFontSizeDialog(
                fontSizeSp = uiPrefs.fontSizeSp,
                onFontSizeChange = ::updateFontSize,
                onDismiss = { showFontDialog = false },
            )
        }

        if (showWorkspacePicker) {
            TerminalWorkspacePickerSheet(
                workspaces = workspaces,
                deckState = deckState,
                currentWorkspaceId = activeWorkspace?.id,
                onSelectWorkspace = { workspace ->
                    showWorkspacePicker = false
                    if (workspace.supportsTerminal()) {
                        sessionManager.createTab(workspace)
                    } else {
                        navController.navigate(Screen.WorkspaceDetail(workspace.id))
                    }
                },
                onCreateSsh = {
                    showWorkspacePicker = false
                    navController.navigate(Screen.WorkspaceSshEditor())
                },
                onManageWorkspaces = {
                    showWorkspacePicker = false
                    navController.navigate(Screen.Workspaces)
                },
                onDismiss = { showWorkspacePicker = false },
            )
        }

        val pendingCloseTab = deckState.tabs.firstOrNull { it.id == pendingCloseTabId }
        if (pendingCloseTab != null) {
            val liveName = workspacesById[pendingCloseTab.workspaceId]?.name ?: pendingCloseTab.workspaceName
            val tabLabel = formatWorkspaceTerminalTabLabel(
                workspaceName = liveName,
                tabNumber = pendingCloseTab.number,
                sessionTitle = pendingCloseTab.title,
                sameWorkspaceTabCount = deckState.tabCountFor(pendingCloseTab.workspaceRoot),
            )
            AlertDialog(
                onDismissRequest = { pendingCloseTabId = null },
                title = {
                    Text(text = "关闭「$tabLabel」？")
                },
                text = {
                    Text(stringResource(R.string.workspace_terminal_close_confirm_message))
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            sessionManager.closeTab(pendingCloseTab.id)
                            pendingCloseTabId = null
                        },
                    ) {
                        Text(stringResource(R.string.workspace_terminal_close))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { pendingCloseTabId = null }) {
                        Text(stringResource(R.string.common_cancel))
                    }
                },
            )
        }
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun WorkspaceTerminalContent(
    state: WorkspaceTerminalDeckState,
    workspacesById: Map<String, WorkspaceEntity>,
    initialWorkspace: WorkspaceEntity?,
    isInitializing: Boolean,
    hasAnyWorkspaces: Boolean,
    uiPrefs: TerminalUiPreferences,
    contentPadding: PaddingValues,
    onCreateTab: () -> Unit,
    onOpenWorkspacePicker: () -> Unit,
    onSelectTab: (Long) -> Unit,
    onCloseTab: (WorkspaceTerminalTab) -> Unit,
    onOpenFiles: (String) -> Unit,
    onOpenWorkspaceDetail: (String) -> Unit,
    onEditSsh: (String) -> Unit,
    onCreateTabForWorkspace: (String) -> Unit,
    onReconnectTab: (Long) -> Unit,
    onUpdateFontSize: (Int) -> Unit,
    onOpenFontDialog: () -> Unit,
    onCycleScrollMode: () -> Unit,
    onToggleExtraKeysExpanded: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val selectedIndex = state.tabs.indexOfFirst { it.id == state.selectedTabId }
        .takeIf { it >= 0 }
        ?: 0
    val selectedTab = state.tabs.getOrNull(selectedIndex)
    var menuTabId by remember { mutableStateOf<Long?>(null) }

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding)
            .consumeWindowInsets(contentPadding)
            // Resize to the final IME height at animation start so the toolbar moves immediately
            // and terminal rows stay stable instead of sending a SIGWINCH for every frame.
            .windowInsetsPadding(WindowInsets.imeAnimationTarget),
        color = Color.Black,
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .background(MaterialTheme.colorScheme.surface),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BackButton()
                Box(modifier = Modifier.weight(1f)) {
                    if (selectedTab != null) {
                        SecondaryScrollableTabRow(
                            selectedTabIndex = selectedIndex,
                            modifier = Modifier.fillMaxWidth(),
                            edgePadding = 0.dp,
                            minTabWidth = 132.dp,
                            containerColor = MaterialTheme.colorScheme.surface,
                        ) {
                            state.tabs.forEach { tab ->
                                val liveWorkspace = workspacesById[tab.workspaceId]
                                val workspaceName = liveWorkspace?.name ?: tab.workspaceName
                                val tabTitle = formatWorkspaceTerminalTabLabel(
                                    workspaceName = workspaceName,
                                    tabNumber = tab.number,
                                    sessionTitle = tab.title,
                                    sameWorkspaceTabCount = state.tabCountFor(tab.workspaceRoot),
                                )
                                val isSelected = selectedTab.id == tab.id
                                val closeDescription = stringResource(
                                    R.string.workspace_terminal_close_tab,
                                    tab.number,
                                )
                                val contentTint = when {
                                    tab.finished -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                                    isSelected -> MaterialTheme.colorScheme.onSurface
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                }
                                val iconTint = when {
                                    tab.finished -> MaterialTheme.colorScheme.error.copy(alpha = 0.7f)
                                    isSelected -> MaterialTheme.colorScheme.primary
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                }

                                Box(
                                    modifier = Modifier
                                        .height(48.dp)
                                        .widthIn(min = 132.dp, max = 236.dp)
                                        .combinedClickable(
                                            onClick = { onSelectTab(tab.id) },
                                            onLongClick = {
                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                menuTabId = tab.id
                                            },
                                        )
                                        .semantics { contentDescription = tabTitle },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = 10.dp, end = 2.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Icon(
                                            imageVector = if (tab.isSsh) HugeIcons.CloudServer else HugeIcons.FolderCode,
                                            contentDescription = null,
                                            modifier = Modifier.size(14.dp),
                                            tint = iconTint,
                                        )
                                        Text(
                                            text = tabTitle,
                                            modifier = Modifier
                                                .weight(1f)
                                                .then(
                                                    if (isSelected) Modifier.basicMarquee(iterations = Int.MAX_VALUE)
                                                    else Modifier,
                                                ),
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = if (isSelected) TextOverflow.Clip else TextOverflow.Ellipsis,
                                            color = contentTint,
                                            style = MaterialTheme.typography.labelMedium.copy(
                                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                            ),
                                        )
                                        IconButton(
                                            onClick = { onCloseTab(tab) },
                                            modifier = Modifier
                                                .size(36.dp)
                                                .semantics {
                                                    contentDescription = closeDescription
                                                },
                                        ) {
                                            Text(
                                                text = "×",
                                                fontSize = 18.sp,
                                                color = contentTint,
                                            )
                                        }
                                    }

                                    DropdownMenu(
                                        expanded = menuTabId == tab.id,
                                        onDismissRequest = { menuTabId = null },
                                    ) {
                                        DropdownMenuItem(
                                            text = { Text("进入文件管理") },
                                            leadingIcon = { Icon(HugeIcons.FolderOpen, contentDescription = null) },
                                            onClick = {
                                                menuTabId = null
                                                onOpenFiles(tab.workspaceId)
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text("工作区设置") },
                                            leadingIcon = { Icon(HugeIcons.Settings03, contentDescription = null) },
                                            onClick = {
                                                menuTabId = null
                                                onOpenWorkspaceDetail(tab.workspaceId)
                                            },
                                        )
                                        if (tab.isSsh) {
                                            DropdownMenuItem(
                                                text = { Text("编辑 SSH 配置") },
                                                leadingIcon = { Icon(HugeIcons.PencilEdit01, contentDescription = null) },
                                                onClick = {
                                                    menuTabId = null
                                                    onEditSsh(tab.workspaceId)
                                                },
                                            )
                                        }
                                        if (liveWorkspace?.supportsTerminal() == true) {
                                            DropdownMenuItem(
                                                text = { Text("在此工作区新建终端") },
                                                leadingIcon = { Icon(HugeIcons.Add01, contentDescription = null) },
                                                onClick = {
                                                    menuTabId = null
                                                    onCreateTabForWorkspace(tab.workspaceId)
                                                },
                                            )
                                        }
                                        DropdownMenuItem(
                                            text = { Text(if (tab.isSsh) "重新连接" else "重启终端") },
                                            leadingIcon = { Icon(HugeIcons.Refresh01, contentDescription = null) },
                                            onClick = {
                                                menuTabId = null
                                                onReconnectTab(tab.id)
                                            },
                                        )
                                        HorizontalDivider()
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    text = "关闭此终端",
                                                    color = MaterialTheme.colorScheme.error,
                                                )
                                            },
                                            leadingIcon = {
                                                Icon(
                                                    HugeIcons.Delete01,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.error,
                                                )
                                            },
                                            onClick = {
                                                menuTabId = null
                                                onCloseTab(tab)
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                val newTabDescription = stringResource(R.string.workspace_terminal_new_tab)
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .combinedClickable(
                            onClick = onCreateTab,
                            onLongClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onOpenWorkspacePicker()
                            },
                        )
                        .semantics { contentDescription = newTabDescription },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "+",
                        fontSize = 24.sp,
                        color = if (state.isCreatingAny) {
                            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                    )
                }
            }
            if (selectedTab != null) {
                WorkspaceTerminalTabContent(
                    tab = selectedTab,
                    uiPrefs = uiPrefs,
                    onReconnect = { onReconnectTab(selectedTab.id) },
                    onUpdateFontSize = onUpdateFontSize,
                    onOpenFontDialog = onOpenFontDialog,
                    onCycleScrollMode = onCycleScrollMode,
                    onToggleExtraKeysExpanded = onToggleExtraKeysExpanded,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                )
            } else {
                val initialReadiness = initialWorkspace?.let { state.readinessByRoot[it.root] }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = when {
                                isInitializing || state.isCreatingAny -> stringResource(R.string.workspace_terminal_loading)
                                initialReadiness == WorkspaceTerminalReadiness.NotInstalled -> {
                                    stringResource(R.string.workspace_terminal_not_installed)
                                }
                                state.lastError != null -> state.lastError.message
                                else -> stringResource(R.string.workspace_terminal_no_tabs)
                            },
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f),
                        )
                        if (hasAnyWorkspaces && !isInitializing && !state.isCreatingAny) {
                            FilledTonalButton(onClick = onOpenWorkspacePicker) {
                                Text("选择工作区打开终端")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TerminalWorkspacePickerSheet(
    workspaces: List<WorkspaceEntity>,
    deckState: WorkspaceTerminalDeckState,
    currentWorkspaceId: String?,
    onSelectWorkspace: (WorkspaceEntity) -> Unit,
    onCreateSsh: () -> Unit,
    onManageWorkspaces: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sortedWorkspaces = remember(workspaces) {
        workspaces.sortedWith(
            compareByDescending<WorkspaceEntity> { it.supportsTerminal() }
                .thenByDescending { it.isSsh() }
                .thenByDescending { it.updatedAt }
        )
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "选择工作区添加终端",
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                modifier = Modifier.padding(top = 4.dp),
            )
            Text(
                text = "将在顶部栏新增该工作区的终端标签，可随时切换",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 8.dp),
            )

            if (sortedWorkspaces.isEmpty()) {
                Text(
                    text = "暂无工作区，可先新建一个 SSH 或本地工作区",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
            } else {
                Column(
                    modifier = Modifier
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    sortedWorkspaces.forEach { workspace ->
                        val openCount = deckState.tabCountFor(workspace.root)
                        val isCurrent = workspace.id == currentWorkspaceId
                        val canTerminal = workspace.supportsTerminal()
                        val statusText = buildString {
                            append(workspace.statusLabel())
                            if (openCount > 0) {
                                append(" · 已开 ")
                                append(openCount)
                                append(" 个标签")
                            }
                        }
                        ListItem(
                            leadingContent = {
                                Icon(
                                    imageVector = if (workspace.isSsh()) HugeIcons.CloudServer else HugeIcons.FolderCode,
                                    contentDescription = null,
                                    tint = if (isCurrent) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                            },
                            headlineContent = {
                                Text(
                                    text = workspace.name,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                )
                            },
                            supportingContent = {
                                Text(
                                    text = statusText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            trailingContent = {
                                when {
                                    !canTerminal -> Text(
                                        text = "去配置",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    isCurrent -> Text(
                                        text = "当前",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    else -> Icon(
                                        imageVector = HugeIcons.Add01,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            },
                            colors = ListItemDefaults.colors(
                                containerColor = if (isCurrent) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
                                } else {
                                    Color.Transparent
                                },
                            ),
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .clickable { onSelectWorkspace(workspace) },
                        )
                    }
                }
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))

            ListItem(
                leadingContent = { Icon(HugeIcons.CloudServer, contentDescription = null) },
                headlineContent = { Text("新建 SSH 工作区") },
                trailingContent = {
                    Icon(
                        imageVector = HugeIcons.ArrowRight01,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .clickable(onClick = onCreateSsh),
            )
            ListItem(
                leadingContent = { Icon(HugeIcons.FolderCode, contentDescription = null) },
                headlineContent = { Text("管理全部工作区") },
                trailingContent = {
                    Icon(
                        imageVector = HugeIcons.ArrowRight01,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .clickable(onClick = onManageWorkspaces),
            )
        }
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun WorkspaceTerminalTabContent(
    tab: WorkspaceTerminalTab,
    uiPrefs: TerminalUiPreferences,
    onReconnect: () -> Unit,
    onUpdateFontSize: (Int) -> Unit,
    onOpenFontDialog: () -> Unit,
    onCycleScrollMode: () -> Unit,
    onToggleExtraKeysExpanded: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val terminalTextSizePx = with(LocalDensity.current) { uiPrefs.fontSizeSp.sp.roundToPx() }
    val terminalTypeface = remember(context) {
        ResourcesCompat.getFont(context, R.font.jetbrains_mono) ?: Typeface.MONOSPACE
    }
    var modifierState by remember(tab.id) { mutableStateOf(TerminalModifierState()) }
    var appliedTextSizePx by remember(tab.id) { mutableIntStateOf(0) }
    val currentFontSizeSp by rememberUpdatedState(uiPrefs.fontSizeSp)
    val currentScrollMode by rememberUpdatedState(uiPrefs.scrollMode)
    val currentOnUpdateFontSize by rememberUpdatedState(onUpdateFontSize)
    val currentImeVisible by rememberUpdatedState(WindowInsets.isImeVisible)
    val currentDisableAutoShowIme by rememberUpdatedState(LocalSettings.current.displaySetting.disableAutoShowIme)
    val currentOnToggleExtraKeysExpanded by rememberUpdatedState(onToggleExtraKeysExpanded)

    val viewClient = remember(tab.id) {
        WorkspaceTerminalViewClient(context)
    }

    fun updateModifiers(transform: (TerminalModifierState) -> TerminalModifierState) {
        val next = transform(modifierState)
        modifierState = next
        viewClient.modifierState = next
    }

    viewClient.modifierState = modifierState
    viewClient.onModifierConsumed = {
        updateModifiers { it.onCombinationUsed() }
    }
    viewClient.onScaleStep = { deltaSp ->
        currentOnUpdateFontSize(currentFontSizeSp + deltaSp)
    }
    viewClient.isImeVisibleProvider = { currentImeVisible }
    viewClient.onSingleTapWhileImeVisible = {
        currentOnToggleExtraKeysExpanded()
    }

    val touchListener = remember(tab.id, context) {
        createTerminalScrollTouchListener(context) { currentScrollMode }
    }

    DisposableEffect(tab.id, viewClient) {
        onDispose {
            if (tab.client.terminalView === viewClient.terminalView) {
                tab.client.terminalView = null
            }
            viewClient.terminalView = null
        }
    }

    Column(modifier = modifier) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { viewContext ->
                    TerminalView(viewContext, null).apply {
                        isFocusable = true
                        isFocusableInTouchMode = true
                        setTextSize(terminalTextSizePx)
                        appliedTextSizePx = terminalTextSizePx
                        setTypeface(terminalTypeface)
                        setTerminalViewClient(viewClient)
                        setOnTouchListener(touchListener)
                        attachSession(tab.session)
                        tab.client.terminalView = this
                        viewClient.terminalView = this
                        post {
                            if (!currentDisableAutoShowIme) {
                                viewClient.focusAndShowKeyboard()
                            }
                        }
                    }
                },
                update = { terminalView ->
                    terminalView.isFocusable = true
                    terminalView.isFocusableInTouchMode = true
                    if (appliedTextSizePx != terminalTextSizePx) {
                        terminalView.setTextSize(terminalTextSizePx)
                        appliedTextSizePx = terminalTextSizePx
                    }
                    terminalView.setTerminalViewClient(viewClient)
                    terminalView.setOnTouchListener(touchListener)
                    tab.client.terminalView = terminalView
                    viewClient.terminalView = terminalView
                    terminalView.attachSession(tab.session)
                    terminalView.onScreenUpdated()
                },
            )
            if (tab.finished) {
                Surface(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(12.dp),
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
                ) {
                    Row(
                        modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.workspace_terminal_exited),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(
                            onClick = onReconnect,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                        ) {
                            Text(text = if (tab.isSsh) "重新连接" else "重启")
                        }
                    }
                }
            }
        }
        TerminalExtraKeysPanel(
            modifierState = modifierState,
            fontSizeSp = uiPrefs.fontSizeSp,
            scrollMode = uiPrefs.scrollMode,
            expanded = uiPrefs.extraKeysExpanded,
            onModifierPress = { key ->
                updateModifiers { it.onPressDown(key) }
            },
            onModifierRelease = { key, isLongPress ->
                updateModifiers { it.onRelease(key, isLongPress) }
            },
            onModifierCancel = { key ->
                updateModifiers { it.onCancel(key) }
            },
            onActionKey = { action ->
                viewClient.isDispatchingExtraKey = true
                val shouldConsume = try {
                    dispatchTerminalKeyAction(
                        action = action,
                        session = tab.session,
                        terminalView = viewClient.terminalView,
                        modifiers = modifierState,
                    )
                } finally {
                    viewClient.isDispatchingExtraKey = false
                }
                if (shouldConsume) {
                    updateModifiers { it.onCombinationUsed() }
                }
            },
            onPaste = {
                pasteClipboardToTerminal(context, tab.session)
            },
            onDecreaseFont = { onUpdateFontSize(uiPrefs.fontSizeSp - 1) },
            onIncreaseFont = { onUpdateFontSize(uiPrefs.fontSizeSp + 1) },
            onOpenFontDialog = onOpenFontDialog,
            onCycleScrollMode = onCycleScrollMode,
            onToggleExpanded = onToggleExtraKeysExpanded,
        )
    }
}
