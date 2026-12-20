package me.rerere.rikkahub.ui.pages.study

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.Bookshelf01
import me.rerere.hugeicons.stroke.BubbleChatQuestion
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.Image02
import me.rerere.hugeicons.stroke.Refresh01
import me.rerere.hugeicons.stroke.Search01
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.db.entity.StudyNodeEntity
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.theme.ChatFontProvider
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf

@Composable
fun StudyHubPage(
    assistantId: String? = null,
    initialPackId: String? = null,
    vm: StudyHubVM = koinViewModel(parameters = { parametersOf(assistantId, initialPackId) }),
) {
    val navController = LocalNavController.current
    val displaySetting = LocalSettings.current.displaySetting
    val state by vm.uiState.collectAsStateWithLifecycle()
    val searchQuery by vm.searchQuery.collectAsStateWithLifecycle()
    var searchExpanded by remember { mutableStateOf(false) }
    val expandedNodes = remember { mutableStateMapOf<String, Boolean>() }
    val autoHideTopBar = displaySetting.autoHideStudyTopBar
    val topAppBarState = rememberTopAppBarState()
    val scrollBehavior = TopAppBarDefaults.enterAlwaysScrollBehavior(
        state = topAppBarState,
        canScroll = { autoHideTopBar && !searchExpanded },
    )

    // 关闭自动收起或展开搜索时立即还原顶栏，避免搜索关闭按钮被隐藏
    LaunchedEffect(autoHideTopBar, searchExpanded) {
        if (!autoHideTopBar || searchExpanded) {
            topAppBarState.heightOffset = 0f
            topAppBarState.contentOffset = 0f
        }
    }

    ChatFontProvider(displaySetting = displaySetting) {
    val textScale = rememberStudyTextScale(displaySetting)

    Scaffold(
        modifier = if (autoHideTopBar && !searchExpanded) {
            Modifier.nestedScroll(scrollBehavior.nestedScrollConnection)
        } else {
            Modifier
        },
        topBar = {
            TopAppBar(
                title = { Text("资料中心", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { BackButton() },
                scrollBehavior = if (autoHideTopBar && !searchExpanded) scrollBehavior else null,
                actions = {
                    IconButton(onClick = {
                        searchExpanded = !searchExpanded
                        if (!searchExpanded) vm.updateSearchQuery("")
                    }) {
                        Icon(
                            imageVector = if (searchExpanded) HugeIcons.Cancel01 else HugeIcons.Search01,
                            contentDescription = if (searchExpanded) "关闭搜索" else "搜索资料",
                        )
                    }
                    IconButton(
                        enabled = !state.isRefreshing,
                        onClick = { vm.refresh(forceBundle = true) },
                    ) {
                        if (state.isRefreshing) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(HugeIcons.Refresh01, contentDescription = "同步刷新")
                        }
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (searchExpanded) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { vm.updateSearchQuery(it) },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        textStyle = textScale.chrome(MaterialTheme.typography.bodyLarge),
                        placeholder = {
                            Text(
                                text = "跨期搜索公式、题型或关键词",
                                style = textScale.chrome(MaterialTheme.typography.bodyLarge),
                            )
                        },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { vm.runSearch() }),
                    )
                    IconButton(onClick = { vm.runSearch() }) {
                        Icon(HugeIcons.Search01, contentDescription = "执行搜索")
                    }
                }
            }

            state.errorMessage?.let { err ->
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = err,
                        style = textScale.chrome(MaterialTheme.typography.bodySmall),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }

            if (searchExpanded && searchQuery.isNotBlank()) {
                if (state.isSearching) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                } else if (state.searchResults.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = "未找到匹配内容",
                            style = textScale.chrome(MaterialTheme.typography.bodyMedium),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(
                            items = state.searchResults,
                            key = { "${it.packId}:${it.nodeId}:${it.blockId}" },
                        ) { item ->
                            Surface(
                                onClick = {
                                    navController.navigate(
                                        Screen.StudyDetail(
                                            packId = item.packId,
                                            nodeId = item.nodeId,
                                            highlightBlockId = item.blockId.ifBlank { null },
                                        )
                                    )
                                },
                                shape = MaterialTheme.shapes.medium,
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        text = "${item.packTitle} · ${item.subject.ifBlank { "综合" }}",
                                        style = textScale.chrome(MaterialTheme.typography.labelSmall),
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = item.title.ifBlank { item.nodeTitle },
                                        style = textScale.chrome(MaterialTheme.typography.titleSmall),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (item.snippet.isNotBlank()) {
                                        Text(
                                            text = item.snippet,
                                            // 搜索结果摘要属于正文片段，跟随聊天正文字号
                                            style = textScale.body(MaterialTheme.typography.bodySmall),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 3,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                return@Column
            }

            if (state.packs.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(24.dp),
                    ) {
                        Icon(
                            imageVector = HugeIcons.Bookshelf01,
                            contentDescription = null,
                            modifier = Modifier.size(36.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = if (state.syncConfigured) "暂无已发布的阶段资料" else "请先在设置中配置 Sync V2 服务器与令牌",
                            style = textScale.chrome(MaterialTheme.typography.bodyMedium),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                return@Column
            }

            if (!autoHideTopBar) {
                StudyPackSwitcherRow(
                    packs = state.packs,
                    selectedPackId = state.selectedPackId,
                    textScale = textScale,
                    horizontalPadding = 12.dp,
                    onSelectPack = vm::selectPack,
                )
                if (state.subjects.isNotEmpty()) {
                    StudySubjectFilterRow(
                        subjects = state.subjects,
                        selectedSubject = state.selectedSubject,
                        textScale = textScale,
                        horizontalPadding = 12.dp,
                        onSelectSubject = vm::selectSubject,
                    )
                }
            }

            // 多级大纲列表（扁平化展示，保证手表低开销滚动）
            val childrenByParent = remember(state.nodes) {
                state.nodes.groupBy { it.parentId }
            }
            val visibleNodes = remember(state.nodes, childrenByParent, expandedNodes.toMap()) {
                buildList {
                    fun dfs(parentId: String, level: Int) {
                        val kids = childrenByParent[parentId].orEmpty()
                        kids.forEach { node ->
                            val hasKids = !childrenByParent[node.id].isNullOrEmpty()
                            add(OutlineRow(node = node, level = level, hasChildren = hasKids))
                            val isExpanded = expandedNodes[node.id] ?: (level == 0)
                            if (hasKids && isExpanded) {
                                dfs(node.id, level + 1)
                            }
                        }
                    }
                    dfs("", 0)
                }
            }

            val packId = state.selectedPackId.orEmpty()
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (autoHideTopBar) {
                    item(key = "pack_switcher") {
                        StudyPackSwitcherRow(
                            packs = state.packs,
                            selectedPackId = state.selectedPackId,
                            textScale = textScale,
                            horizontalPadding = 0.dp,
                            onSelectPack = vm::selectPack,
                        )
                    }
                    if (state.subjects.isNotEmpty()) {
                        item(key = "subject_filter") {
                            StudySubjectFilterRow(
                                subjects = state.subjects,
                                selectedSubject = state.selectedSubject,
                                textScale = textScale,
                                horizontalPadding = 0.dp,
                                onSelectSubject = vm::selectSubject,
                            )
                        }
                    }
                }
                items(
                    items = visibleNodes,
                    key = { it.node.id },
                ) { row ->
                    val node = row.node
                    val qaCount = state.nodeQaCounts[node.id] ?: 0
                    val rawCount = state.nodeRawCounts[node.id] ?: 0
                    val isExpanded = expandedNodes[node.id] ?: (row.level == 0)

                    Surface(
                        onClick = {
                            if (row.hasChildren && node.nodeType == "volume") {
                                expandedNodes[node.id] = !isExpanded
                            } else {
                                navController.navigate(Screen.StudyDetail(packId = packId, nodeId = node.id))
                            }
                        },
                        shape = MaterialTheme.shapes.medium,
                        color = if (row.level == 0) {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerLow
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = (row.level * 12).coerceAtMost(36).dp),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (row.hasChildren) {
                                Icon(
                                    imageVector = if (isExpanded) HugeIcons.ArrowDown01 else HugeIcons.ArrowRight01,
                                    contentDescription = if (isExpanded) "折叠" else "展开",
                                    modifier = Modifier
                                        .size(18.dp)
                                        .clickable { expandedNodes[node.id] = !isExpanded },
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else {
                                Spacer(Modifier.size(18.dp))
                            }

                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = node.title,
                                    style = textScale.chrome(
                                        if (row.level == 0) {
                                            MaterialTheme.typography.titleSmall
                                        } else {
                                            MaterialTheme.typography.bodyMedium
                                        },
                                    ),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (node.summary.isNotBlank()) {
                                    Text(
                                        text = node.summary,
                                        style = textScale.chrome(MaterialTheme.typography.bodySmall),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }

                            if (rawCount > 0) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Icon(
                                        imageVector = HugeIcons.Image02,
                                        contentDescription = "原图",
                                        modifier = Modifier.size(13.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        text = "$rawCount",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }

                            if (qaCount > 0) {
                                Surface(
                                    shape = MaterialTheme.shapes.small,
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                                    ) {
                                        Icon(
                                            imageVector = HugeIcons.BubbleChatQuestion,
                                            contentDescription = null,
                                            modifier = Modifier.size(12.dp),
                                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                        )
                                        Text(
                                            text = "$qaCount",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                item { Spacer(Modifier.height(16.dp)) }
            }
        }
    }
    }
}

@Composable
private fun StudyPackSwitcherRow(
    packs: List<me.rerere.rikkahub.data.db.entity.StudyPackEntity>,
    selectedPackId: String?,
    textScale: StudyTextScale,
    horizontalPadding: Dp,
    onSelectPack: (String) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = horizontalPadding, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        packs.forEach { pack ->
            FilterChip(
                selected = pack.id == selectedPackId,
                onClick = { onSelectPack(pack.id) },
                label = {
                    Text(
                        text = pack.title,
                        style = textScale.chrome(MaterialTheme.typography.labelLarge),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
            )
        }
    }
}

@Composable
private fun StudySubjectFilterRow(
    subjects: List<String>,
    selectedSubject: String,
    textScale: StudyTextScale,
    horizontalPadding: Dp,
    onSelectSubject: (String) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = horizontalPadding, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        FilterChip(
            selected = selectedSubject.isEmpty(),
            onClick = { onSelectSubject("") },
            label = {
                Text(
                    text = "全部",
                    style = textScale.chrome(MaterialTheme.typography.labelLarge),
                )
            },
        )
        subjects.forEach { subj ->
            FilterChip(
                selected = selectedSubject == subj,
                onClick = { onSelectSubject(subj) },
                label = {
                    Text(
                        text = subj,
                        style = textScale.chrome(MaterialTheme.typography.labelLarge),
                    )
                },
            )
        }
    }
}

private data class OutlineRow(
    val node: StudyNodeEntity,
    val level: Int,
    val hasChildren: Boolean,
)
