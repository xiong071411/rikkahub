package me.rerere.rikkahub.ui.pages.study

import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.material3.surfaceColorAtElevation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.ArrowDownDouble
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.ArrowUp01
import me.rerere.hugeicons.stroke.ArrowUpDouble
import me.rerere.hugeicons.stroke.Book02
import me.rerere.hugeicons.stroke.BubbleChat
import me.rerere.hugeicons.stroke.BubbleChatQuestion
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.Copy01
import me.rerere.hugeicons.stroke.Image02
import me.rerere.hugeicons.stroke.MessageQuestion
import me.rerere.hugeicons.stroke.Refresh01
import me.rerere.hugeicons.stroke.Sparkles
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.db.entity.StudyBlockAssetEntity
import me.rerere.rikkahub.data.db.entity.StudyBlockEntity
import me.rerere.rikkahub.data.db.entity.StudyQaLinkEntity
import me.rerere.rikkahub.ui.components.richtext.MarkdownBlock
import me.rerere.rikkahub.ui.components.richtext.SelectableContent
import me.rerere.rikkahub.ui.components.richtext.ZoomableAsyncImage
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.theme.ChatFontProvider
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.utils.navigateToChatPage
import me.rerere.ui.toast.ToastType
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf
import java.io.File
import kotlin.uuid.Uuid

@OptIn(FlowPreview::class)
@Composable
fun StudyDetailPage(
    packId: String,
    nodeId: String,
    highlightBlockId: String? = null,
    quoteText: String? = null,
    fromChat: Boolean = false,
    vm: StudyDetailVM = koinViewModel(parameters = { parametersOf(packId, nodeId) }),
) {
    val navController = LocalNavController.current
    val settings = LocalSettings.current
    val context = LocalContext.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val state by vm.uiState.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()

    var showRawSheet by remember { mutableStateOf(false) }
    var showOutlineSheet by remember { mutableStateOf(false) }
    var qaPickerLinks by remember { mutableStateOf<List<StudyQaLinkEntity>>(emptyList()) }
    var activeHighlightBlockId by remember(highlightBlockId) { mutableStateOf(highlightBlockId) }
    var progressRestored by remember(packId, nodeId) { mutableStateOf(false) }
    var isRecentScroll by remember { mutableStateOf(false) }
    var jumperInteractNonce by remember { mutableIntStateOf(0) }
    val nodeLevelQaLinks = remember(state.nodeQaLinks) {
        state.nodeQaLinks.filter { it.blockId.isBlank() }
    }
    val canScrollContent by remember {
        derivedStateOf {
            listState.canScrollForward || listState.canScrollBackward || state.blocks.size > 1
        }
    }
    val showQuickPager =
        isRecentScroll && !listState.isScrollInProgress && settings.displaySetting.showMessageJumper && canScrollContent
    val jumperOnLeft = settings.displaySetting.messageJumperOnLeft
    val showReturnToChat = fromChat && navController.hasChatInBackStack()
    val autoHideTopBar = settings.displaySetting.autoHideStudyTopBar
    val topAppBarState = rememberTopAppBarState()
    val scrollBehavior = TopAppBarDefaults.enterAlwaysScrollBehavior(
        state = topAppBarState,
        canScroll = { autoHideTopBar },
    )

    LaunchedEffect(autoHideTopBar, packId, nodeId) {
        topAppBarState.heightOffset = 0f
        topAppBarState.contentOffset = 0f
    }

    ChatFontProvider(displaySetting = settings.displaySetting) {
    val textScale = rememberStudyTextScale(settings.displaySetting)

    // 对齐聊天页 MessageJumper：仅滚动停顿后的 1.5s 内显示，点击翻页键自动续期，避免常驻遮挡正文
    LaunchedEffect(listState.isScrollInProgress, jumperInteractNonce) {
        if (listState.isScrollInProgress) {
            isRecentScroll = true
            delay(1500L)
            isRecentScroll = false
        } else if (isRecentScroll) {
            delay(1500L)
            isRecentScroll = false
        }
    }

    // 导航 1.B：从对话直接跳入时，返回先逐级退回上一级资料菜单直至本期目录；顶栏另有「返回对话」快捷入口
    fun navigateBackToParentOrPop() {
        if (!fromChat || navController.hasPreviousStudyScreen()) {
            navController.popBackStack()
            return
        }
        val parentNode = state.breadcrumbs.getOrNull(state.breadcrumbs.size - 2)
        if (parentNode != null) {
            navController.replaceTop(
                Screen.StudyDetail(
                    packId = packId,
                    nodeId = parentNode.id,
                    fromChat = true,
                ),
            )
        } else if (state.node != null || !state.loading) {
            navController.replaceTop(
                Screen.StudyHub(
                    assistantId = state.pack?.assistantId?.ifBlank { null },
                    initialPackId = packId,
                ),
            )
        } else {
            navController.popBackStack()
        }
    }

    BackHandler(enabled = fromChat && !navController.hasPreviousStudyScreen()) {
        navigateBackToParentOrPop()
    }

    fun jumpToQaLinkSafely(link: StudyQaLinkEntity) {
        scope.launch {
            if (!vm.conversationExists(link.conversationId)) {
                vm.cleanupDeadConversation(link.conversationId)
                toaster.show("原答疑对话已删除", type = ToastType.Error)
                return@launch
            }
            val convUuid = runCatching { Uuid.parse(link.conversationId) }.getOrNull() ?: return@launch
            val nodeUuid = link.nodeMsgId.takeIf { it.isNotBlank() }?.let { runCatching { Uuid.parse(it) }.getOrNull() }
            navigateToChatPage(navController, chatId = convUuid, nodeId = nodeUuid)
        }
    }

    fun jumpToBlockIndex(blockIndex: Int, blockId: String) {
        scope.launch {
            val baseOffset = if (state.children.isNotEmpty()) 2 else 1
            val targetIdx = (baseOffset + blockIndex)
                .coerceAtMost((listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0))
                .coerceAtLeast(0)
            runCatching { listState.animateScrollToItem(targetIdx) }
            activeHighlightBlockId = blockId
            delay(1800L)
            if (activeHighlightBlockId == blockId) {
                activeHighlightBlockId = null
            }
        }
    }

    // 捕获划词选区工具条状态，用于提供悬浮「针对选中内容问 AI」操作条
    var activeSelectionCopy by remember { mutableStateOf<(() -> Unit)?>(null) }
    var activeSelectionBlockId by remember { mutableStateOf("") }
    val selectionResetNonces = remember { mutableStateMapOf<String, Int>() }
    var capturingSelection by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val haptic = LocalHapticFeedback.current
    val delegateToolbar = LocalTextToolbar.current

    fun dismissSelection(clearTextSelection: Boolean = true) {
        val prevBlockId = activeSelectionBlockId
        activeSelectionCopy = null
        activeSelectionBlockId = ""
        runCatching { delegateToolbar.hide() }
        if (clearTextSelection) {
            focusManager.clearFocus(force = true)
            if (prevBlockId.isNotBlank()) {
                selectionResetNonces[prevBlockId] = (selectionResetNonces[prevBlockId] ?: 0) + 1
            }
        }
    }

    fun launchAskAi(
        blockId: String,
        quote: String,
        createNew: Boolean = false,
        attachedAsset: StudyBlockAssetEntity? = null,
    ) {
        scope.launch {
            val (convId, asstId) = vm.prepareAskAi(
                blockId = blockId,
                quoteText = quote,
                createNewSession = createNew,
                attachedAsset = attachedAsset,
            )
            val parsedConv = runCatching { Uuid.parse(convId) }.getOrNull() ?: Uuid.random()
            val parsedAsst = asstId?.let { runCatching { Uuid.parse(it) }.getOrNull() }
            navigateToChatPage(
                navigator = navController,
                chatId = parsedConv,
                assistantId = parsedAsst,
            )
        }
    }

    fun askFromActiveSelection(createNew: Boolean) {
        if (capturingSelection) return
        val copyAction = activeSelectionCopy
        val targetBlock = activeSelectionBlockId
        if (copyAction == null) {
            dismissSelection(clearTextSelection = true)
            toaster.show("未能获取选中文本，请重新选中后重试", type = ToastType.Error)
            return
        }
        capturingSelection = true
        scope.launch {
            val picked = try {
                // 必须先完成复制捕获再清理选区，否则重置选择容器会导致剪贴板捕获为空
                captureSelectionTextFromCopy(context, copyAction)
            } finally {
                capturingSelection = false
                dismissSelection(clearTextSelection = true)
            }
            if (picked.isNullOrBlank()) {
                // 绝不回退读取旧剪贴板，避免将无关私人剪贴板内容带入 AI 提问
                toaster.show("未能获取选中文本，请重新选中后重试", type = ToastType.Error)
            } else {
                launchAskAi(blockId = targetBlock, quote = picked, createNew = createNew)
            }
        }
    }

    // 回跳到指定 blockId 时优先滚动定位并播放高亮；否则恢复本地阅读断点
    LaunchedEffect(highlightBlockId, state.blocks) {
        if (!highlightBlockId.isNullOrBlank() && state.blocks.isNotEmpty()) {
            val idx = state.blocks.indexOfFirst { it.id == highlightBlockId }
            if (idx >= 0) {
                val offsetIndex = if (state.children.isNotEmpty()) idx + 2 else idx + 1
                runCatching { listState.animateScrollToItem(offsetIndex.coerceAtMost(listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)) }
                activeHighlightBlockId = highlightBlockId
                delay(2200L)
                activeHighlightBlockId = null
            }
            progressRestored = true
        }
    }

    LaunchedEffect(packId, nodeId, highlightBlockId, state.blocks.size) {
        if (progressRestored || !highlightBlockId.isNullOrBlank() || state.blocks.isEmpty()) return@LaunchedEffect
        val saved = vm.loadReadingProgress()
        if (saved != null && (saved.firstVisibleItemIndex > 0 || saved.firstVisibleItemScrollOffset > 0)) {
            val maxIndex = (state.blocks.size + if (state.children.isNotEmpty()) 2 else 1).coerceAtLeast(0)
            runCatching {
                listState.scrollToItem(
                    saved.firstVisibleItemIndex.coerceIn(0, maxIndex),
                    saved.firstVisibleItemScrollOffset.coerceAtLeast(0),
                )
            }
        }
        progressRestored = true
    }

    // 滚动停顿 500ms 后保存轻量本地阅读断点；回到顶部或已读到底部时自动清除
    LaunchedEffect(packId, nodeId, progressRestored, state.blocks.size) {
        if (!progressRestored || state.blocks.isEmpty()) return@LaunchedEffect
        snapshotFlow {
            Triple(
                listState.firstVisibleItemIndex,
                listState.firstVisibleItemScrollOffset,
                !listState.canScrollForward,
            )
        }
            .distinctUntilChanged()
            .debounce(500L)
            .collect { (idx, offset, atBottom) ->
                if (atBottom || (idx == 0 && offset < 120)) {
                    vm.clearReadingProgress()
                } else {
                    vm.saveReadingProgress(idx, offset)
                }
            }
    }

    Scaffold(
        modifier = if (autoHideTopBar) {
            Modifier.nestedScroll(scrollBehavior.nestedScrollConnection)
        } else {
            Modifier
        },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = state.node?.title ?: "资料详情",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                scrollBehavior = if (autoHideTopBar) scrollBehavior else null,
                navigationIcon = {
                    FilledTonalIconButton(
                        onClick = { navigateBackToParentOrPop() },
                        shapes = IconButtonDefaults.shapes(),
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = CustomColors.listItemColors.containerColor,
                        ),
                    ) {
                        Icon(
                            imageVector = HugeIcons.ArrowLeft01,
                            contentDescription = stringResource(R.string.back),
                        )
                    }
                },
                actions = {
                    if (showReturnToChat) {
                        TextButton(onClick = { navController.popToChat() }) {
                            Icon(HugeIcons.BubbleChat, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.size(4.dp))
                            Text("对话", maxLines = 1)
                        }
                    }
                    if (state.blocks.isNotEmpty() || state.children.isNotEmpty()) {
                        IconButton(onClick = { showOutlineSheet = true }) {
                            Icon(
                                imageVector = HugeIcons.Book02,
                                contentDescription = "本页小节目录",
                            )
                        }
                    }
                    if (state.nodeRawAssets.isNotEmpty()) {
                        TextButton(onClick = { showRawSheet = true }) {
                            Icon(HugeIcons.Image02, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.size(4.dp))
                            Text("原图 ${state.nodeRawAssets.size}")
                        }
                    }
                },
            )
        },
        bottomBar = {
            AnimatedVisibility(
                visible = activeSelectionCopy != null,
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                Surface(
                    tonalElevation = 4.dp,
                    shadowElevation = 4.dp,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier
                                .weight(1f)
                                .clip(CircleShape)
                                .combinedClickable(
                                    enabled = !capturingSelection,
                                    onClick = { askFromActiveSelection(createNew = false) },
                                    onLongClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        askFromActiveSelection(createNew = true)
                                    },
                                ),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(HugeIcons.Sparkles, contentDescription = null, modifier = Modifier.size(16.dp))
                                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                    Text(
                                        text = "针对选中内容问 AI",
                                        style = MaterialTheme.typography.labelLarge,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "长按新开独立会话",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f),
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                        IconButton(onClick = {
                            activeSelectionCopy?.invoke()
                            dismissSelection(clearTextSelection = true)
                        }) {
                            Icon(HugeIcons.Copy01, contentDescription = "复制")
                        }
                        IconButton(onClick = {
                            dismissSelection(clearTextSelection = true)
                        }) {
                            Icon(HugeIcons.Cancel01, contentDescription = "关闭")
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        if (state.loading && state.node == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator()
            }
            return@Scaffold
        }

        if (!state.loading && state.node == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(horizontal = 24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = state.errorMessage ?: "未找到该资料节点或尚未同步",
                        style = textScale.chrome(MaterialTheme.typography.bodyMedium),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = { vm.retry(force = true) }) {
                            Icon(HugeIcons.Refresh01, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.size(6.dp))
                            Text("重试加载")
                        }
                        OutlinedButton(
                            onClick = {
                                navController.replaceTop(
                                    Screen.StudyHub(
                                        assistantId = state.pack?.assistantId?.ifBlank { null },
                                        initialPackId = packId,
                                    ),
                                )
                            },
                        ) {
                            Text("打开资料目录")
                        }
                    }
                }
            }
            return@Scaffold
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // 可点击面包屑导航条（含最左侧「资料中心」根目录）与来源信息
            item(key = "header") {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = "资料中心",
                            style = textScale.chrome(MaterialTheme.typography.labelSmall),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .clip(MaterialTheme.shapes.extraSmall)
                                .clickable {
                                    navController.navigate(
                                        Screen.StudyHub(
                                            assistantId = state.pack?.assistantId?.ifBlank { null },
                                            initialPackId = packId,
                                        ),
                                    )
                                }
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                        )
                        state.breadcrumbs.forEachIndexed { idx, crumb ->
                            Text(
                                text = "›",
                                style = textScale.chrome(MaterialTheme.typography.labelSmall),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            val isCurrent = idx == state.breadcrumbs.lastIndex
                            Text(
                                text = crumb.title,
                                style = textScale.chrome(MaterialTheme.typography.labelSmall),
                                color = if (isCurrent) {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                } else {
                                    MaterialTheme.colorScheme.primary
                                },
                                maxLines = 1,
                                modifier = Modifier
                                    .clip(MaterialTheme.shapes.extraSmall)
                                    .then(
                                        if (isCurrent) {
                                            Modifier
                                        } else {
                                            Modifier.clickable {
                                                navController.navigate(
                                                    Screen.StudyDetail(
                                                        packId = packId,
                                                        nodeId = crumb.id,
                                                        fromChat = fromChat,
                                                    ),
                                                )
                                            }
                                        },
                                    )
                                    .padding(horizontal = 4.dp, vertical = 2.dp),
                            )
                        }
                    }
                    state.node?.subtitle?.takeIf { it.isNotBlank() }?.let { sub ->
                        Text(
                            text = sub,
                            style = textScale.chrome(MaterialTheme.typography.bodySmall),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (state.nodeDiagrams.isEmpty() && nodeLevelQaLinks.isNotEmpty()) {
                        QaLinksBadge(
                            label = "本节已答疑 ${nodeLevelQaLinks.size} 次 · 点此回看",
                            textScale = textScale,
                            onClick = {
                                if (nodeLevelQaLinks.size == 1) {
                                    jumpToQaLinkSafely(nodeLevelQaLinks.first())
                                } else {
                                    qaPickerLinks = nodeLevelQaLinks
                                }
                            },
                        )
                    }
                    if (!quoteText.isNullOrBlank()) {
                        Surface(
                            color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.65f),
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = "定位引用：$quoteText",
                                // 定位引用属于正文片段，跟随聊天正文字号
                                style = textScale.body(MaterialTheme.typography.bodySmall),
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(8.dp),
                            )
                        }
                    }
                }
            }

            // 若当前节点仍有下级子版块，提供快速钻取入口
            if (state.children.isNotEmpty()) {
                item(key = "children") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "下级版块",
                            style = textScale.chrome(MaterialTheme.typography.labelMedium),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        state.children.forEach { child ->
                            Surface(
                                onClick = {
                                    navController.navigate(
                                        Screen.StudyDetail(
                                            packId = packId,
                                            nodeId = child.id,
                                            fromChat = fromChat,
                                        ),
                                    )
                                },
                                shape = MaterialTheme.shapes.medium,
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = child.title,
                                            style = textScale.chrome(MaterialTheme.typography.bodyMedium),
                                        )
                                        if (child.summary.isNotBlank()) {
                                            Text(
                                                text = child.summary,
                                                style = textScale.chrome(MaterialTheme.typography.bodySmall),
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                    Icon(HugeIcons.ArrowRight01, contentDescription = null, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }
            }

            // 按语义内容块懒加载渲染
            items(
                items = state.blocks,
                key = { it.id },
            ) { block ->
                val blockToolbar = remember(delegateToolbar, block.id) {
                    StudySelectionToolbar(
                        delegate = delegateToolbar,
                        onSelectionMenu = { copyAction ->
                            activeSelectionCopy = copyAction
                            activeSelectionBlockId = block.id
                        },
                        onSelectionHide = {
                            if (activeSelectionBlockId == block.id) {
                                activeSelectionCopy = null
                                activeSelectionBlockId = ""
                            }
                        },
                    )
                }
                StudyBlockCard(
                    block = block,
                    diagrams = state.blockDiagrams[block.id].orEmpty(),
                    rawAssets = state.blockRawAssets[block.id].orEmpty(),
                    qaLinks = state.qaLinksByBlock[block.id].orEmpty(),
                    highlighted = activeHighlightBlockId == block.id,
                    textScale = textScale,
                    textToolbar = blockToolbar,
                    selectionResetNonce = selectionResetNonces[block.id] ?: 0,
                    resolveAssetFile = vm::ensureAssetLocalFile,
                    onAskBlock = { createNew ->
                        launchAskAi(
                            blockId = block.id,
                            quote = block.plainText.ifBlank { block.title }.take(280),
                            createNew = createNew,
                        )
                    },
                    onAskDiagram = { asset ->
                        launchAskAi(
                            blockId = block.id,
                            quote = asset.caption.ifBlank { block.title },
                            attachedAsset = asset,
                        )
                    },
                    onClickQaLinks = { links ->
                        if (links.size == 1) {
                            jumpToQaLinkSafely(links.first())
                        } else {
                            qaPickerLinks = links
                        }
                    },
                )
            }

            // 节点级未归属某单块的示意图及节点级答疑回看入口
            if (state.nodeDiagrams.isNotEmpty()) {
                item(key = "node_diagrams") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "本节示意图",
                                style = textScale.chrome(MaterialTheme.typography.titleSmall),
                                modifier = Modifier.weight(1f),
                            )
                            if (nodeLevelQaLinks.isNotEmpty()) {
                                QaLinksBadge(
                                    label = "本节已答疑 ${nodeLevelQaLinks.size} 次 · 回看",
                                    textScale = textScale,
                                    onClick = {
                                        if (nodeLevelQaLinks.size == 1) {
                                            jumpToQaLinkSafely(nodeLevelQaLinks.first())
                                        } else {
                                            qaPickerLinks = nodeLevelQaLinks
                                        }
                                    },
                                )
                            }
                        }
                        state.nodeDiagrams.forEach { asset ->
                            StudyAssetPreviewCard(
                                asset = asset,
                                textScale = textScale,
                                resolveAssetFile = vm::ensureAssetLocalFile,
                                onAsk = { launchAskAi(blockId = "", quote = asset.caption, attachedAsset = asset) },
                            )
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(24.dp)) }
        }

        // 侧边快速定位与智能翻页栏（对齐聊天页 MessageJumper 滚动显隐与左右位置设置）
        StudyLeftQuickPager(
            show = showQuickPager,
            onLeft = jumperOnLeft,
            listState = listState,
            onOpenOutline = { showOutlineSheet = true },
            onInteract = {
                isRecentScroll = true
                jumperInteractNonce++
            },
        )
        }
    }

    // 本页小节目录快跳弹窗
    if (showOutlineSheet) {
        ModalBottomSheet(onDismissRequest = { showOutlineSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = state.node?.title ?: "本页目录",
                    style = textScale.chrome(MaterialTheme.typography.titleMedium),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (state.children.isNotEmpty()) {
                        items(state.children, key = { "child_${it.id}" }) { child ->
                            Surface(
                                onClick = {
                                    showOutlineSheet = false
                                    navController.navigate(
                                        Screen.StudyDetail(
                                            packId = packId,
                                            nodeId = child.id,
                                            fromChat = fromChat,
                                        ),
                                    )
                                },
                                shape = MaterialTheme.shapes.medium,
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = child.title,
                                        style = textScale.chrome(MaterialTheme.typography.bodyMedium),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Icon(HugeIcons.ArrowRight01, contentDescription = null, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                    items(state.blocks.size, key = { "blk_${state.blocks[it].id}" }) { idx ->
                        val block = state.blocks[idx]
                        val qaCnt = state.qaLinksByBlock[block.id]?.size ?: 0
                        Surface(
                            onClick = {
                                showOutlineSheet = false
                                jumpToBlockIndex(idx, block.id)
                            },
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = "${idx + 1}. ${block.title.ifBlank { block.plainText.take(24).ifBlank { "内容块" } }}",
                                    style = textScale.chrome(MaterialTheme.typography.bodyMedium),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                if (qaCnt > 0) {
                                    Text(
                                        text = "答疑 $qaCnt",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }

    // 原始资料拍照图片底栏
    if (showRawSheet) {
        ModalBottomSheet(onDismissRequest = { showRawSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "本节关联原始资料（${state.nodeRawAssets.size} 张）",
                    style = textScale.chrome(MaterialTheme.typography.titleMedium),
                )
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 460.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(state.nodeRawAssets, key = { it.id }) { asset ->
                        StudyAssetPreviewCard(
                            asset = asset,
                            textScale = textScale,
                            resolveAssetFile = vm::ensureAssetLocalFile,
                            onAsk = null,
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }

    // 同一块或本节存在多条答疑记录时供选择跳转（支持滚动，适配手表小屏）
    if (qaPickerLinks.isNotEmpty()) {
        ModalBottomSheet(onDismissRequest = { qaPickerLinks = emptyList() }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "选择要回看的答疑记录",
                    style = textScale.chrome(MaterialTheme.typography.titleMedium),
                )
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(
                        items = qaPickerLinks,
                        key = { it.id },
                    ) { link ->
                        Surface(
                            onClick = {
                                val target = link
                                qaPickerLinks = emptyList()
                                jumpToQaLinkSafely(target)
                            },
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Text(
                                    text = link.questionPreview.ifBlank { "答疑提问" },
                                    style = textScale.chrome(MaterialTheme.typography.bodyMedium),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (link.quoteText.isNotBlank()) {
                                    Text(
                                        text = "引用：${link.quoteText}",
                                        // 引用原文属于正文片段，跟随聊天正文字号
                                        style = textScale.body(MaterialTheme.typography.bodySmall),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
    }
}

@Composable
private fun StudyBlockCard(
    block: StudyBlockEntity,
    diagrams: List<StudyBlockAssetEntity>,
    rawAssets: List<StudyBlockAssetEntity>,
    qaLinks: List<StudyQaLinkEntity>,
    highlighted: Boolean,
    textScale: StudyTextScale,
    textToolbar: TextToolbar,
    selectionResetNonce: Int,
    resolveAssetFile: suspend (StudyBlockAssetEntity) -> File?,
    onAskBlock: (createNew: Boolean) -> Unit,
    onAskDiagram: (StudyBlockAssetEntity) -> Unit,
    onClickQaLinks: (List<StudyQaLinkEntity>) -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    var menuExpanded by remember { mutableStateOf(false) }
    var rawExpanded by remember { mutableStateOf(false) }
    val borderColor by animateColorAsState(
        targetValue = if (highlighted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
        animationSpec = tween(durationMillis = 360),
        label = "study_highlight_border",
    )

    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(if (highlighted) 2.dp else 1.dp, borderColor),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // 块头：标题 + 整块一步问 AI
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = block.title.ifBlank { "内容详情" },
                    style = textScale.chrome(MaterialTheme.typography.titleSmall),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Box {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .combinedClickable(
                                    onClick = { onAskBlock(false) },
                                    onLongClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onAskBlock(true)
                                    },
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = HugeIcons.MessageQuestion,
                                contentDescription = "就这块问 AI（长按新开独立会话）",
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                        IconButton(
                            onClick = { menuExpanded = true },
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                imageVector = HugeIcons.ArrowDown01,
                                contentDescription = "更多提问选项",
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                        DropdownMenuItem(
                            text = { Text("在默认答疑会话中提问") },
                            onClick = {
                                menuExpanded = false
                                onAskBlock(false)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("新开独立会话提问") },
                            onClick = {
                                menuExpanded = false
                                onAskBlock(true)
                            },
                        )
                    }
                }
            }

            if (block.contentMd.isNotBlank()) {
                val baseBodyStyle = LocalTextStyle.current
                val markdownBodyStyle = textScale.body(
                    if (baseBodyStyle.fontSize.isSp) baseBodyStyle else MaterialTheme.typography.bodyLarge,
                )
                CompositionLocalProvider(
                    LocalTextStyle provides markdownBodyStyle,
                    LocalTextToolbar provides textToolbar,
                ) {
                    // 仅按当前块递增 nonce 重建选择容器，彻底清除高亮与拖动手柄，防止底栏收起时重排重新弹回
                    key(selectionResetNonce) {
                        SelectableContent {
                            MarkdownBlock(
                                content = block.contentMd,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }

            // 绑定示意图
            diagrams.forEach { asset ->
                StudyAssetPreviewCard(
                    asset = asset,
                    textScale = textScale,
                    resolveAssetFile = resolveAssetFile,
                    onAsk = { onAskDiagram(asset) },
                )
            }

            // 绑定原始资料拍照图（默认折叠省流量省内存）
            if (rawAssets.isNotEmpty()) {
                Surface(
                    onClick = { rawExpanded = !rawExpanded },
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(HugeIcons.Image02, contentDescription = null, modifier = Modifier.size(15.dp))
                        Text(
                            text = "核对原始资料（${rawAssets.size} 张）",
                            style = textScale.chrome(MaterialTheme.typography.labelMedium),
                            modifier = Modifier.weight(1f),
                        )
                        Icon(
                            imageVector = if (rawExpanded) HugeIcons.ArrowDown01 else HugeIcons.ArrowRight01,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }
                if (rawExpanded) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        rawAssets.forEach { asset ->
                            StudyAssetPreviewCard(
                                asset = asset,
                                textScale = textScale,
                                resolveAssetFile = resolveAssetFile,
                                onAsk = null,
                            )
                        }
                    }
                }
            }

            // 答疑标记胶囊（点击跳回原答疑消息）
            if (qaLinks.isNotEmpty()) {
                QaLinksBadge(
                    label = "已答疑 ${qaLinks.size} 次 · 点此回看",
                    textScale = textScale,
                    onClick = { onClickQaLinks(qaLinks) },
                )
            }
        }
    }
}

@Composable
private fun QaLinksBadge(
    label: String,
    textScale: StudyTextScale,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = HugeIcons.BubbleChatQuestion,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Text(
                text = label,
                style = textScale.chrome(MaterialTheme.typography.labelSmall),
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
}

private sealed interface AssetLoadState {
    data object Loading : AssetLoadState
    data class Loaded(val file: File) : AssetLoadState
    data object Failed : AssetLoadState
}

@Composable
private fun StudyAssetPreviewCard(
    asset: StudyBlockAssetEntity,
    textScale: StudyTextScale,
    resolveAssetFile: suspend (StudyBlockAssetEntity) -> File?,
    onAsk: (() -> Unit)?,
) {
    var retryNonce by remember(asset.assetId) { mutableIntStateOf(0) }
    val loadState by produceState<AssetLoadState>(
        initialValue = AssetLoadState.Loading,
        key1 = asset.assetId,
        key2 = retryNonce,
    ) {
        value = AssetLoadState.Loading
        val resolved = resolveAssetFile(asset)
        value = if (resolved != null && resolved.isFile) {
            AssetLoadState.Loaded(resolved)
        } else {
            AssetLoadState.Failed
        }
    }

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            when (val current = loadState) {
                is AssetLoadState.Loaded -> {
                    ZoomableAsyncImage(
                        model = Uri.fromFile(current.file).toString(),
                        contentDescription = asset.caption.ifBlank { asset.humanLoc },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 80.dp, max = 280.dp)
                            .clip(MaterialTheme.shapes.small),
                    )
                }

                AssetLoadState.Loading -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(96.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    }
                }

                AssetLoadState.Failed -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(96.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        TextButton(onClick = { retryNonce++ }) {
                            Icon(HugeIcons.Refresh01, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.size(4.dp))
                            Text(
                                text = "图片加载失败，点击重试",
                                style = textScale.chrome(MaterialTheme.typography.labelMedium),
                            )
                        }
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    val label = asset.caption.ifBlank { asset.humanLoc }
                    if (label.isNotBlank()) {
                        Text(
                            text = label,
                            style = textScale.chrome(MaterialTheme.typography.labelSmall),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (asset.humanLoc.isNotBlank() && asset.caption.isNotBlank()) {
                        Text(
                            text = asset.humanLoc,
                            style = textScale.chrome(MaterialTheme.typography.labelSmall),
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (onAsk != null) {
                    TextButton(onClick = onAsk) {
                        Text(
                            text = "就图提问",
                            style = textScale.chrome(MaterialTheme.typography.labelMedium),
                        )
                    }
                }
            }
        }
    }
}

/**
 * 通过剪贴板变更监听严格捕获本次划词复制的新文本，绝不回退读取旧剪贴板内容，避免隐私泄露。
 */
private suspend fun captureSelectionTextFromCopy(
    context: Context,
    copyAction: () -> Unit,
): String? {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
    val beforeTs = runCatching { clipboard.primaryClipDescription?.timestamp ?: -1L }.getOrDefault(-1L)
    val changed = CompletableDeferred<Boolean>()
    val listener = ClipboardManager.OnPrimaryClipChangedListener {
        if (!changed.isCompleted) changed.complete(true)
    }
    return try {
        clipboard.addPrimaryClipChangedListener(listener)
        copyAction()
        val signaled = withTimeoutOrNull(350L) { changed.await() } == true
        val afterTs = runCatching { clipboard.primaryClipDescription?.timestamp ?: -1L }.getOrDefault(-1L)
        if (!signaled && afterTs == beforeTs) {
            null
        } else {
            runCatching {
                clipboard.primaryClip
                    ?.takeIf { it.itemCount > 0 }
                    ?.getItemAt(0)
                    ?.coerceToText(context)
                    ?.toString()
                    ?.trim()
                    ?.takeIf { it.isNotBlank() }
            }.getOrNull()
        }
    } catch (_: Throwable) {
        null
    } finally {
        runCatching { clipboard.removePrimaryClipChangedListener(listener) }
    }
}

/**
 * 装饰系统 TextToolbar：保持原复制菜单同时触发底部「针对选中内容问 AI」悬浮条。
 */
private class StudySelectionToolbar(
    private val delegate: TextToolbar,
    private val onSelectionMenu: ((() -> Unit)?) -> Unit,
    private val onSelectionHide: () -> Unit,
) : TextToolbar {
    override val status: TextToolbarStatus
        get() = delegate.status

    override fun showMenu(
        rect: Rect,
        onCopyRequested: (() -> Unit)?,
        onPasteRequested: (() -> Unit)?,
        onCutRequested: (() -> Unit)?,
        onSelectAllRequested: (() -> Unit)?,
    ) {
        if (onCopyRequested != null) onSelectionMenu(onCopyRequested)
        delegate.showMenu(rect, onCopyRequested, onPasteRequested, onCutRequested, onSelectAllRequested)
    }

    override fun showMenu(
        rect: Rect,
        onCopyRequested: (() -> Unit)?,
        onPasteRequested: (() -> Unit)?,
        onCutRequested: (() -> Unit)?,
        onSelectAllRequested: (() -> Unit)?,
        onAutofillRequested: (() -> Unit)?,
    ) {
        if (onCopyRequested != null) onSelectionMenu(onCopyRequested)
        delegate.showMenu(
            rect,
            onCopyRequested,
            onPasteRequested,
            onCutRequested,
            onSelectAllRequested,
            onAutofillRequested,
        )
    }

    override fun hide() {
        onSelectionHide()
        delegate.hide()
    }
}

/**
 * 侧边浮动快速定位与智能翻页栏（完全对齐主聊天 MessageJumper 的显隐、方向与滑入滑出动效，兼顾手表点击面积）。
 * - 单点上/下：若当前长块在目标方向仍有超过 25% 视口高度的未读部分，先平滑步进约 80% 视口；否则跳上/下一块。
 */
@Composable
private fun BoxScope.StudyLeftQuickPager(
    show: Boolean,
    onLeft: Boolean,
    listState: LazyListState,
    onOpenOutline: () -> Unit,
    onInteract: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    AnimatedVisibility(
        visible = show,
        modifier = Modifier
            .align(if (onLeft) Alignment.CenterStart else Alignment.CenterEnd)
            .padding(horizontal = 6.dp),
        enter = slideInHorizontally(
            initialOffsetX = { if (onLeft) -it * 2 else it * 2 },
        ),
        exit = slideOutHorizontally(
            targetOffsetX = { if (onLeft) -it * 2 else it * 2 },
        ),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val btnColor = MaterialTheme.colorScheme.surfaceColorAtElevation(4.dp).copy(alpha = 0.68f)
            Surface(
                onClick = {
                    onInteract()
                    scope.launch { listState.scrollToItem(0) }
                },
                shape = CircleShape,
                tonalElevation = 3.dp,
                color = btnColor,
            ) {
                Icon(
                    imageVector = HugeIcons.ArrowUpDouble,
                    contentDescription = "回到顶部",
                    modifier = Modifier.padding(5.dp).size(18.dp),
                )
            }
            Surface(
                onClick = {
                    onInteract()
                    scope.launch {
                        val info = listState.layoutInfo
                        val viewportH = (info.viewportEndOffset - info.viewportStartOffset).coerceAtLeast(1)
                        val firstVis = info.visibleItemsInfo.firstOrNull()
                        if (firstVis != null && -firstVis.offset > viewportH * 0.25f) {
                            listState.animateScrollBy(-(viewportH * 0.8f))
                        } else {
                            val prev = (listState.firstVisibleItemIndex - 1).coerceAtLeast(0)
                            listState.animateScrollToItem(prev)
                        }
                    }
                },
                shape = CircleShape,
                tonalElevation = 3.dp,
                color = btnColor,
            ) {
                Icon(
                    imageVector = HugeIcons.ArrowUp01,
                    contentDescription = "上一屏/上一块",
                    modifier = Modifier.padding(5.dp).size(18.dp),
                )
            }
            Surface(
                onClick = {
                    onInteract()
                    onOpenOutline()
                },
                shape = CircleShape,
                tonalElevation = 3.dp,
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.82f),
            ) {
                Icon(
                    imageVector = HugeIcons.Book02,
                    contentDescription = "本页小节目录",
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(5.dp).size(18.dp),
                )
            }
            Surface(
                onClick = {
                    onInteract()
                    scope.launch {
                        val info = listState.layoutInfo
                        val viewportH = (info.viewportEndOffset - info.viewportStartOffset).coerceAtLeast(1)
                        val firstVis = info.visibleItemsInfo.firstOrNull()
                        val remainingInFirst = if (firstVis != null) {
                            (firstVis.offset + firstVis.size) - info.viewportEndOffset
                        } else {
                            0
                        }
                        if (firstVis != null && remainingInFirst > viewportH * 0.25f) {
                            listState.animateScrollBy(viewportH * 0.8f)
                        } else {
                            val lastIdx = (info.totalItemsCount - 1).coerceAtLeast(0)
                            val next = (listState.firstVisibleItemIndex + 1).coerceAtMost(lastIdx)
                            listState.animateScrollToItem(next)
                        }
                    }
                },
                shape = CircleShape,
                tonalElevation = 3.dp,
                color = btnColor,
            ) {
                Icon(
                    imageVector = HugeIcons.ArrowDown01,
                    contentDescription = "下一屏/下一块",
                    modifier = Modifier.padding(5.dp).size(18.dp),
                )
            }
            Surface(
                onClick = {
                    onInteract()
                    scope.launch {
                        val lastIdx = (listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
                        listState.scrollToItem(lastIdx)
                    }
                },
                shape = CircleShape,
                tonalElevation = 3.dp,
                color = btnColor,
            ) {
                Icon(
                    imageVector = HugeIcons.ArrowDownDouble,
                    contentDescription = "跳到底部",
                    modifier = Modifier.padding(5.dp).size(18.dp),
                )
            }
        }
    }
}
