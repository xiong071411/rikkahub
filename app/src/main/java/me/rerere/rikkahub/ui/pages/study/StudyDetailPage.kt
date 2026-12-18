package me.rerere.rikkahub.ui.pages.study

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.BubbleChatQuestion
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.Copy01
import me.rerere.hugeicons.stroke.Image02
import me.rerere.hugeicons.stroke.MessageQuestion
import me.rerere.hugeicons.stroke.Sparkles
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.db.entity.StudyBlockAssetEntity
import me.rerere.rikkahub.data.db.entity.StudyBlockEntity
import me.rerere.rikkahub.data.db.entity.StudyQaLinkEntity
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.richtext.MarkdownBlock
import me.rerere.rikkahub.ui.components.richtext.SelectableContent
import me.rerere.rikkahub.ui.components.richtext.ZoomableAsyncImage
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.utils.navigateToChatPage
import me.rerere.rikkahub.utils.readClipboardText
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf
import java.io.File
import kotlin.uuid.Uuid

@Composable
fun StudyDetailPage(
    packId: String,
    nodeId: String,
    highlightBlockId: String? = null,
    quoteText: String? = null,
    vm: StudyDetailVM = koinViewModel(parameters = { parametersOf(packId, nodeId) }),
) {
    val navController = LocalNavController.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by vm.uiState.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()

    var showRawSheet by remember { mutableStateOf(false) }
    var qaPickerLinks by remember { mutableStateOf<List<StudyQaLinkEntity>>(emptyList()) }
    var activeHighlightBlockId by remember(highlightBlockId) { mutableStateOf(highlightBlockId) }

    // 捕获划词选区工具条状态，用于提供悬浮「针对选中内容问 AI」操作条
    var activeSelectionCopy by remember { mutableStateOf<(() -> Unit)?>(null) }
    var activeSelectionBlockId by remember { mutableStateOf("") }
    val delegateToolbar = LocalTextToolbar.current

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

    // 回跳到指定 blockId 时自动滚动定位并播放短暂高亮脉冲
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
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = state.node?.title ?: "资料详情",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = { BackButton() },
                actions = {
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
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilledTonalButton(
                            onClick = {
                                val copyAction = activeSelectionCopy
                                val targetBlock = activeSelectionBlockId
                                activeSelectionCopy = null
                                delegateToolbar.hide()
                                scope.launch {
                                    val before = runCatching { context.readClipboardText() }.getOrDefault("")
                                    copyAction?.invoke()
                                    delay(90L)
                                    val picked = runCatching { context.readClipboardText() }.getOrDefault("")
                                        .ifBlank { before }
                                    launchAskAi(blockId = targetBlock, quote = picked)
                                }
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(HugeIcons.Sparkles, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.size(6.dp))
                            Text("针对选中内容问 AI", maxLines = 1)
                        }
                        IconButton(onClick = {
                            activeSelectionCopy?.invoke()
                            activeSelectionCopy = null
                            delegateToolbar.hide()
                        }) {
                            Icon(HugeIcons.Copy01, contentDescription = "复制")
                        }
                        IconButton(onClick = {
                            activeSelectionCopy = null
                            delegateToolbar.hide()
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

        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // 面包屑与来源信息
            item(key = "header") {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (state.breadcrumbs.isNotEmpty()) {
                        Text(
                            text = state.breadcrumbs.joinToString(" › ") { it.title },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    state.node?.subtitle?.takeIf { it.isNotBlank() }?.let { sub ->
                        Text(
                            text = sub,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                                style = MaterialTheme.typography.bodySmall,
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
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        state.children.forEach { child ->
                            Surface(
                                onClick = {
                                    navController.navigate(Screen.StudyDetail(packId = packId, nodeId = child.id))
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
                                        Text(text = child.title, style = MaterialTheme.typography.bodyMedium)
                                        if (child.summary.isNotBlank()) {
                                            Text(
                                                text = child.summary,
                                                style = MaterialTheme.typography.bodySmall,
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
                    textToolbar = blockToolbar,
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
                            val link = links.first()
                            val convUuid = runCatching { Uuid.parse(link.conversationId) }.getOrNull() ?: return@StudyBlockCard
                            val nodeUuid = link.nodeMsgId.takeIf { it.isNotBlank() }?.let { runCatching { Uuid.parse(it) }.getOrNull() }
                            navigateToChatPage(navController, chatId = convUuid, nodeId = nodeUuid)
                        } else {
                            qaPickerLinks = links
                        }
                    },
                )
            }

            // 节点级未归属某单块的示意图
            if (state.nodeDiagrams.isNotEmpty()) {
                item(key = "node_diagrams") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("本节示意图", style = MaterialTheme.typography.titleSmall)
                        state.nodeDiagrams.forEach { asset ->
                            StudyAssetPreviewCard(
                                asset = asset,
                                resolveAssetFile = vm::ensureAssetLocalFile,
                                onAsk = { launchAskAi(blockId = "", quote = asset.caption, attachedAsset = asset) },
                            )
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(24.dp)) }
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
                Text("本节关联原始资料（${state.nodeRawAssets.size} 张）", style = MaterialTheme.typography.titleMedium)
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 460.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(state.nodeRawAssets, key = { it.id }) { asset ->
                        StudyAssetPreviewCard(
                            asset = asset,
                            resolveAssetFile = vm::ensureAssetLocalFile,
                            onAsk = null,
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }

    // 同一块存在多条答疑记录时供选择跳转
    if (qaPickerLinks.isNotEmpty()) {
        ModalBottomSheet(onDismissRequest = { qaPickerLinks = emptyList() }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("选择要回看的答疑记录", style = MaterialTheme.typography.titleMedium)
                qaPickerLinks.forEach { link ->
                    Surface(
                        onClick = {
                            qaPickerLinks = emptyList()
                            val convUuid = runCatching { Uuid.parse(link.conversationId) }.getOrNull() ?: return@Surface
                            val nodeUuid = link.nodeMsgId.takeIf { it.isNotBlank() }?.let { runCatching { Uuid.parse(it) }.getOrNull() }
                            navigateToChatPage(navController, chatId = convUuid, nodeId = nodeUuid)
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
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (link.quoteText.isNotBlank()) {
                                Text(
                                    text = "引用：${link.quoteText}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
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
    textToolbar: TextToolbar,
    resolveAssetFile: suspend (StudyBlockAssetEntity) -> File?,
    onAskBlock: (createNew: Boolean) -> Unit,
    onAskDiagram: (StudyBlockAssetEntity) -> Unit,
    onClickQaLinks: (List<StudyQaLinkEntity>) -> Unit,
) {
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
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Box {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = { onAskBlock(false) },
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(
                                imageVector = HugeIcons.MessageQuestion,
                                contentDescription = "就这块问 AI",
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
                CompositionLocalProvider(LocalTextToolbar provides textToolbar) {
                    SelectableContent {
                        MarkdownBlock(
                            content = block.contentMd,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }

            // 绑定示意图
            diagrams.forEach { asset ->
                StudyAssetPreviewCard(
                    asset = asset,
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
                            style = MaterialTheme.typography.labelMedium,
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
                                resolveAssetFile = resolveAssetFile,
                                onAsk = null,
                            )
                        }
                    }
                }
            }

            // 答疑标记胶囊（点击跳回原答疑消息）
            if (qaLinks.isNotEmpty()) {
                Surface(
                    onClick = { onClickQaLinks(qaLinks) },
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
                            text = "已答疑 ${qaLinks.size} 次 · 点此回看",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StudyAssetPreviewCard(
    asset: StudyBlockAssetEntity,
    resolveAssetFile: suspend (StudyBlockAssetEntity) -> File?,
    onAsk: (() -> Unit)?,
) {
    val file by produceState<File?>(initialValue = null, key1 = asset.assetId) {
        value = resolveAssetFile(asset)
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
            if (file != null) {
                ZoomableAsyncImage(
                    model = file?.toURI()?.toString(),
                    contentDescription = asset.caption.ifBlank { asset.humanLoc },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 80.dp, max = 280.dp)
                        .clip(MaterialTheme.shapes.small),
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(96.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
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
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (asset.humanLoc.isNotBlank() && asset.caption.isNotBlank()) {
                        Text(
                            text = asset.humanLoc,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (onAsk != null) {
                    TextButton(onClick = onAsk) {
                        Text("就图提问")
                    }
                }
            }
        }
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
