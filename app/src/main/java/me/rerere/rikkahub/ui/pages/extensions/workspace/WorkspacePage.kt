package me.rerere.rikkahub.ui.pages.extensions.workspace

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.CloudServer
import me.rerere.hugeicons.stroke.ComputerTerminal01
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.FolderCode
import me.rerere.hugeicons.stroke.FolderOpen
import me.rerere.hugeicons.stroke.PencilEdit01
import me.rerere.hugeicons.stroke.Settings03
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.db.entity.WorkspaceEntity
import me.rerere.rikkahub.ui.components.ai.ExtensionEmptyState
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.ItemAction
import me.rerere.rikkahub.ui.components.ui.ItemActionMenu
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.utils.plus
import me.rerere.ui.components.RikkaConfirmDialog
import org.koin.androidx.compose.koinViewModel

@Composable
fun WorkspacePage(vm: WorkspaceVM = koinViewModel()) {
    val navController = LocalNavController.current
    val workspaces by vm.workspaces.collectAsStateWithLifecycle()
    val terminalDeck by vm.terminalDeck.collectAsStateWithLifecycle()
    val workspacesById = remember(workspaces) { workspaces.associateBy { it.id } }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    var showTypeSheet by rememberSaveable { mutableStateOf(false) }
    var showAddDialog by rememberSaveable { mutableStateOf(false) }
    var editTarget by remember { mutableStateOf<WorkspaceEntity?>(null) }
    var deleteTarget by remember { mutableStateOf<WorkspaceEntity?>(null) }

    val sortedWorkspaces = remember(workspaces) {
        workspaces.sortedWith(
            compareByDescending<WorkspaceEntity> { it.isSsh() }
                .thenByDescending { it.updatedAt }
        )
    }

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.workspace_page_title)) },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { showTypeSheet = true }) {
                Icon(HugeIcons.Add01, contentDescription = null)
            }
        },
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = CustomColors.topBarColors.containerColor,
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = innerPadding + PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (terminalDeck.tabs.isNotEmpty()) {
                item(key = "active_terminals_banner") {
                    val activeNames = terminalDeck.tabs
                        .map { workspacesById[it.workspaceId]?.name ?: it.workspaceName }
                        .distinct()
                        .joinToString("、")
                    val runningCount = terminalDeck.tabs.count { !it.finished }
                    ActiveTerminalsBanner(
                        totalTabs = terminalDeck.tabs.size,
                        runningTabs = runningCount,
                        workspaceSummary = activeNames,
                        onClick = { navController.navigate(Screen.WorkspaceTerminal()) },
                    )
                }
            }

            if (sortedWorkspaces.isEmpty()) {
                item {
                    ExtensionEmptyState(
                        message = stringResource(R.string.workspace_page_empty),
                        description = stringResource(R.string.workspace_page_empty_desc),
                        icon = HugeIcons.FolderCode,
                    )
                }
            }

            items(sortedWorkspaces, key = { it.id }) { workspace ->
                val openTabCount = terminalDeck.tabCountFor(workspace.root)
                val runningTabCount = terminalDeck.activeTabCountFor(workspace.root)
                WorkspaceItem(
                    workspace = workspace,
                    openTabCount = openTabCount,
                    runningTabCount = runningTabCount,
                    onPrimaryClick = {
                        if (workspace.supportsTerminal()) {
                            navController.navigate(Screen.WorkspaceTerminal(workspace.id))
                        } else {
                            navController.navigate(Screen.WorkspaceDetail(workspace.id))
                        }
                    },
                    onOpenTerminal = { navController.navigate(Screen.WorkspaceTerminal(workspace.id)) },
                    onCreateTerminalTab = {
                        vm.createTerminalTab(workspace)
                        navController.navigate(Screen.WorkspaceTerminal())
                    },
                    onOpenFiles = {
                        navController.navigate(
                            Screen.WorkspaceDetail(
                                id = workspace.id,
                                initialTab = WORKSPACE_DETAIL_TAB_FILES,
                            )
                        )
                    },
                    onOpenDetail = {
                        navController.navigate(
                            Screen.WorkspaceDetail(
                                id = workspace.id,
                                initialTab = WORKSPACE_DETAIL_TAB_BASIC,
                            )
                        )
                    },
                    onEditSsh = { navController.navigate(Screen.WorkspaceSshEditor(workspace.id)) },
                    onCloseTerminals = { vm.closeWorkspaceTerminals(workspace) },
                    onRename = { editTarget = workspace },
                    onDelete = { deleteTarget = workspace },
                )
            }
        }
    }

    if (showTypeSheet) {
        ModalBottomSheet(onDismissRequest = { showTypeSheet = false }) {
            CardGroup(
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 24.dp),
                title = { Text(stringResource(R.string.workspace_page_create)) },
            ) {
                item(
                    onClick = {
                        showTypeSheet = false
                        navController.navigate(Screen.WorkspaceSshEditor())
                    },
                    leadingContent = { CardGroupIcon(HugeIcons.CloudServer) },
                    supportingContent = { Text(stringResource(R.string.workspace_page_type_ssh_desc)) },
                    headlineContent = { Text(stringResource(R.string.workspace_page_type_ssh)) },
                )
                item(
                    onClick = {
                        showTypeSheet = false
                        showAddDialog = true
                    },
                    leadingContent = { CardGroupIcon(HugeIcons.FolderCode) },
                    supportingContent = { Text(stringResource(R.string.workspace_page_type_local_desc)) },
                    headlineContent = { Text(stringResource(R.string.workspace_page_type_local)) },
                )
            }
        }
    }

    if (showAddDialog) {
        EditWorkspaceDialog(
            title = stringResource(R.string.workspace_page_create),
            initialName = "",
            existingNames = workspaces.map { it.name.trim() }.toSet(),
            onDismiss = { showAddDialog = false },
            onConfirm = { name ->
                vm.create(name)
                showAddDialog = false
            },
        )
    }

    editTarget?.let { workspace ->
        EditWorkspaceDialog(
            title = stringResource(R.string.workspace_page_rename),
            initialName = workspace.name,
            existingNames = workspaces.filter { it.id != workspace.id }.map { it.name.trim() }.toSet(),
            onDismiss = { editTarget = null },
            onConfirm = { name ->
                vm.rename(workspace, name)
                editTarget = null
            },
        )
    }

    RikkaConfirmDialog(
        show = deleteTarget != null,
        title = stringResource(R.string.workspace_page_delete),
        confirmText = stringResource(R.string.common_delete),
        dismissText = stringResource(R.string.common_cancel),
        onConfirm = {
            deleteTarget?.let { vm.delete(it) }
            deleteTarget = null
        },
        onDismiss = { deleteTarget = null },
    ) {
        Text(stringResource(R.string.workspace_page_delete_confirm))
    }
}

@Composable
private fun ActiveTerminalsBanner(
    totalTabs: Int,
    runningTabs: Int,
    workspaceSummary: String,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CardGroupIcon(
                icon = HugeIcons.ComputerTerminal01,
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = if (runningTabs > 0) "继续终端（$runningTabs 个运行中 / 共 $totalTabs）" else "查看已开终端（$totalTabs）",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = workspaceSummary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                imageVector = HugeIcons.ArrowRight01,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
}

@Composable
private fun WorkspaceItem(
    workspace: WorkspaceEntity,
    openTabCount: Int,
    runningTabCount: Int,
    onPrimaryClick: () -> Unit,
    onOpenTerminal: () -> Unit,
    onCreateTerminalTab: () -> Unit,
    onOpenFiles: () -> Unit,
    onOpenDetail: () -> Unit,
    onEditSsh: () -> Unit,
    onCloseTerminals: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    val canTerminal = workspace.supportsTerminal()
    val statusLine = buildString {
        append(workspace.statusLabel())
        if (runningTabCount > 0) {
            append(" · 运行中 ")
            append(runningTabCount)
        } else if (openTabCount > 0) {
            append(" · 已开 ")
            append(openTabCount)
        }
    }
    val actions = buildList {
        if (canTerminal) {
            add(
                ItemAction(
                    text = "打开终端",
                    icon = HugeIcons.ComputerTerminal01,
                    onClick = onOpenTerminal,
                )
            )
            if (openTabCount > 0) {
                add(
                    ItemAction(
                        text = "新建终端标签",
                        icon = HugeIcons.Add01,
                        onClick = onCreateTerminalTab,
                    )
                )
            }
        }
        add(
            ItemAction(
                text = "文件管理",
                icon = HugeIcons.FolderOpen,
                onClick = onOpenFiles,
            )
        )
        add(
            ItemAction(
                text = "工作区设置",
                icon = HugeIcons.Settings03,
                onClick = onOpenDetail,
            )
        )
        if (workspace.isSsh()) {
            add(
                ItemAction(
                    text = "编辑 SSH 配置",
                    icon = HugeIcons.PencilEdit01,
                    onClick = onEditSsh,
                )
            )
        }
        if (openTabCount > 0) {
            add(
                ItemAction(
                    text = "关闭此工作区终端",
                    icon = HugeIcons.Cancel01,
                    destructive = true,
                    onClick = onCloseTerminals,
                )
            )
        }
        add(
            ItemAction(
                text = stringResource(R.string.common_rename),
                icon = HugeIcons.PencilEdit01,
                onClick = onRename,
            )
        )
        add(
            ItemAction(
                text = stringResource(R.string.common_delete),
                icon = HugeIcons.Delete01,
                destructive = true,
                onClick = onDelete,
            )
        )
    }

    Surface(
        onClick = onPrimaryClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = CustomColors.listItemColors.containerColor,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CardGroupIcon(
                icon = if (workspace.isSsh()) HugeIcons.CloudServer else HugeIcons.FolderCode,
                containerColor = if (runningTabCount > 0) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                },
                contentColor = if (runningTabCount > 0) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 14.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = workspace.name,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = statusLine,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (runningTabCount > 0) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onOpenFiles) {
                Icon(
                    imageVector = HugeIcons.FolderOpen,
                    contentDescription = "文件管理",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            ItemActionMenu(actions = actions)
        }
    }
}

@Composable
private fun EditWorkspaceDialog(
    title: String,
    initialName: String,
    existingNames: Set<String>,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var name by rememberSaveable(initialName) { mutableStateOf(initialName) }
    val trimmedName = name.trim()
    val isDuplicate = trimmedName.isNotEmpty() && trimmedName in existingNames

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.workspace_page_name)) },
                singleLine = true,
                isError = isDuplicate,
                supportingText = if (isDuplicate) {
                    { Text(stringResource(R.string.workspace_page_name_duplicate)) }
                } else null,
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(trimmedName) },
                enabled = name.isNotBlank() && !isDuplicate,
            ) {
                Text(stringResource(R.string.common_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel))
            }
        },
    )
}
