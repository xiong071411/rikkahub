package me.rerere.rikkahub.ui.pages.chat

import android.os.Process
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.toJavaLocalDateTime
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.Model
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.BuildConfig
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.ArrowUp01
import me.rerere.hugeicons.stroke.Attachment01
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.FavouriteCircle
import me.rerere.hugeicons.stroke.Image01
import me.rerere.hugeicons.stroke.Package01
import me.rerere.hugeicons.stroke.Search01
import me.rerere.hugeicons.stroke.SearchRemove
import me.rerere.hugeicons.stroke.Wrench01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.getAssistantById
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.ui.components.message.MessageBlockParser
import me.rerere.rikkahub.ui.components.ui.AutoAIIcon
import me.rerere.rikkahub.ui.components.ui.UIAvatar
import me.rerere.rikkahub.ui.context.LocalPerformanceMode
import me.rerere.rikkahub.utils.plus
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlin.uuid.Uuid

/**
 * 概览里的一张卡片：一轮对话 = 一条用户消息 + 后面跟着的助手回复（工具调用会拆成多个节点，这里合并）。
 * 对话开头没有用户消息时（如开场白），[user] 为空。
 */
private data class PreviewRound(
    // 这一轮第一个节点的 id，用作列表 key
    val id: Uuid,
    // 这一轮在拍平聊天列表里的起止下标，点击卡片跳到 firstFlatIndex
    val firstFlatIndex: Int,
    val lastFlatIndex: Int,
    val user: UIMessage?,
    val reply: UIMessage?,
    // 去掉 Markdown 标记、折叠空白后的纯文本，搜索和摘要都用它
    val userText: String,
    val replyText: String,
    val replyParts: List<UIMessagePart>,
    val favorite: Boolean,
    // 压缩检查点单独成一张卡片，userText 是摘要
    val checkpoint: Boolean,
    // 助手长回复解析出的逻辑消息块目录（未分块时为空）
    val blocks: List<MessageBlockNavEntry> = emptyList(),
) {
    fun matches(query: String): Boolean =
        userText.contains(query, ignoreCase = true) ||
            replyText.contains(query, ignoreCase = true) ||
            blocks.any { it.matchesQuery(query) }
}

private fun MessageBlockNavEntry.matchesQuery(query: String): Boolean =
    title.contains(query, ignoreCase = true) ||
        previewText.contains(query, ignoreCase = true) ||
        rawContent.contains(query, ignoreCase = true)

/** 概览列表的扁平条目：轮次卡片 + 展开的消息块目录行，让地图滚动也能精准定位到当前消息块。 */
private sealed interface PreviewListRow {
    val key: String

    data class RoundRow(val round: PreviewRound) : PreviewListRow {
        override val key: String = "round:${round.id}"
    }

    data class BlockRow(
        val roundId: Uuid,
        val block: MessageBlockNavEntry,
    ) : PreviewListRow {
        override val key: String = "block:${block.nodeId}:${block.partIndex}:${block.blockIndex}"
    }
}

private fun List<MessageNode>.toPreviewRounds(flatModel: ChatFlatListModel): List<PreviewRound> {
    val groups = mutableListOf<MutableList<IndexedValue<MessageNode>>>()
    forEachIndexed { index, node ->
        // 检查点本身是 USER 消息会自己开一组；它后面的节点也要另起一组，不能并进检查点卡片
        val afterCheckpoint = groups.lastOrNull()?.last()?.value?.currentMessage?.isContextCheckpoint == true
        if (node.currentMessage.role == MessageRole.USER || groups.isEmpty() || afterCheckpoint) {
            groups.add(mutableListOf())
        }
        groups.last().add(IndexedValue(index, node))
    }
    return groups.map { group ->
        val user = group.first().value.currentMessage.takeIf { it.role == MessageRole.USER }
        val replies = group.map { it.value.currentMessage }.filter { it.role != MessageRole.USER }
        val firstNode = group.first().value
        val lastNode = group.last().value
        val firstFlat = flatModel.nodeFirstFlatIndex[firstNode.id] ?: group.first().index
        val lastFlat = flatModel.nodeLastFlatIndex[lastNode.id] ?: group.last().index
        val blocks = group.flatMap { (_, node) -> flatModel.blocksByNodeId[node.id].orEmpty() }
        PreviewRound(
            id = firstNode.id,
            firstFlatIndex = firstFlat,
            lastFlatIndex = lastFlat,
            user = user,
            reply = replies.lastOrNull(),
            userText = user?.toPreviewText().orEmpty(),
            replyText = replies.map { it.toPreviewText() }.filter { it.isNotEmpty() }.joinToString(" "),
            replyParts = replies.flatMap { it.parts },
            favorite = group.any { it.value.isFavorite },
            checkpoint = user?.isContextCheckpoint == true,
            blocks = blocks,
        )
    }
}

/**
 * 消息概览：聊天页左滑进入，每轮对话一张卡片，含分块的长回复下方展示紧凑消息块目录，点击精准跳到对应位置。
 * [chatListState] 用来标出当前阅读位置，并在打开时把它滚到可见范围内。
 */
@Composable
internal fun ChatListPreview(
    innerPadding: PaddingValues,
    conversation: Conversation,
    flatModel: ChatFlatListModel,
    chatListState: LazyListState,
    listState: LazyListState,
    settings: Settings,
    hazeState: HazeState,
    onJumpToMessage: (Int) -> Unit,
) {
    var searchQuery by rememberSaveable { mutableStateOf("") }
    val query = searchQuery.trim()
    val compactMapMode = settings.displaySetting.compactConversationMap
    var compactSearchExpanded by remember { mutableStateOf(searchQuery.isNotBlank()) }
    val searchFocusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val hapticFeedback = LocalHapticFeedback.current

    fun closeCompactSearch() {
        searchQuery = ""
        compactSearchExpanded = false
        focusManager.clearFocus(force = true)
        keyboardController?.hide()
    }

    LaunchedEffect(compactMapMode, compactSearchExpanded, settings.displaySetting.disableAutoShowIme) {
        if (compactMapMode && compactSearchExpanded && !settings.displaySetting.disableAutoShowIme) {
            searchFocusRequester.requestFocus()
            keyboardController?.show()
        }
    }

    BackHandler(enabled = compactMapMode && compactSearchExpanded) {
        closeCompactSearch()
    }

    // 长对话里逐条做正则清洗很慢，放到后台算；没算完时为 null。
    // 生成中节点每个 chunk 都在变，conflate 掉中间状态，只算最新的
    val nodes by rememberUpdatedState(conversation.messageNodes)
    val currentFlatModel by rememberUpdatedState(flatModel)
    val loadedRounds by produceState<List<PreviewRound>?>(initialValue = null) {
        snapshotFlow { nodes to currentFlatModel }
            .conflate()
            .collect { (nodeList, model) ->
                value = withContext(Dispatchers.Default) { nodeList.toPreviewRounds(model) }
            }
    }
    val rounds = loadedRounds.orEmpty()
    val filteredRows = remember(rounds, query) {
        buildList {
            for (round in rounds) {
                if (query.isEmpty()) {
                    add(PreviewListRow.RoundRow(round))
                    round.blocks.forEach { block ->
                        add(PreviewListRow.BlockRow(round.id, block))
                    }
                } else if (round.matches(query)) {
                    add(PreviewListRow.RoundRow(round))
                    val matchingBlocks = round.blocks.filter { it.matchesQuery(query) }
                    matchingBlocks.forEach { block ->
                        add(PreviewListRow.BlockRow(round.id, block))
                    }
                }
            }
        }
    }
    val totalNavigationTargets = remember(rounds) {
        rounds.sumOf { if (it.blocks.isNotEmpty()) it.blocks.size else 1 }
    }
    val filteredNavigationTargets = remember(filteredRows, query) {
        if (query.isEmpty()) {
            totalNavigationTargets
        } else {
            val matchedBlockCount = filteredRows.count { it is PreviewListRow.BlockRow }
            if (matchedBlockCount > 0) matchedBlockCount else filteredRows.count { it is PreviewListRow.RoundRow }
        }
    }
    // 地图内按轮次卡片（1 条用户消息 + 对应助手回复，跳过子消息块）快速定位的索引列表
    val roundRowIndices = remember(filteredRows) {
        buildList {
            filteredRows.forEachIndexed { index, row ->
                if (row is PreviewListRow.RoundRow) add(index)
            }
        }
    }
    val showRoundNavigationSlots = remember(filteredRows, roundRowIndices) {
        roundRowIndices.size >= 2 || filteredRows.size > roundRowIndices.size
    }
    val scope = rememberCoroutineScope()
    val backToTopThresholdPx = with(LocalDensity.current) { 32.dp.roundToPx() }
    var roundScrollJob by remember { mutableStateOf<Job?>(null) }

    val prevRoundTarget by remember(listState, roundRowIndices, backToTopThresholdPx) {
        derivedStateOf {
            if (!listState.canScrollBackward && listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0) {
                null
            } else {
                findPrevPreviewRoundTarget(
                    firstVisibleIndex = listState.firstVisibleItemIndex,
                    firstVisibleOffset = listState.firstVisibleItemScrollOffset,
                    roundRowIndices = roundRowIndices,
                    backToTopThresholdPx = backToTopThresholdPx,
                )
            }
        }
    }
    val nextRoundTarget by remember(listState, roundRowIndices) {
        derivedStateOf {
            if (!listState.canScrollForward) {
                null
            } else {
                findNextPreviewRoundTarget(
                    firstVisibleIndex = listState.firstVisibleItemIndex,
                    roundRowIndices = roundRowIndices,
                )
            }
        }
    }

    fun scrollToPreviewRound(target: PreviewRoundJumpTarget) {
        roundScrollJob?.cancel()
        roundScrollJob = scope.launch {
            listState.animateScrollToItem(target.rowIndex)
        }
    }

    fun formatRoundJumpLabel(target: PreviewRoundJumpTarget, isUp: Boolean): String {
        val round = (filteredRows.getOrNull(target.rowIndex) as? PreviewListRow.RoundRow)?.round
        val prefix = when {
            isUp && target.isBackToCurrentRoundTop -> "回到本轮"
            isUp -> "上一轮"
            else -> "下一轮"
        }
        val counter = "${target.roundOrdinal + 1}/${target.totalRounds}"
        val summary = round?.let { r ->
            r.userText.ifBlank { r.replyText }
        }.orEmpty()
        return if (summary.isNotBlank()) {
            "$prefix ($counter) · $summary"
        } else {
            "$prefix ($counter)"
        }
    }

    val assistant = remember(settings.assistants, conversation.assistantId) {
        settings.getAssistantById(conversation.assistantId)
    }
    val modelById = remember(settings.providers) {
        settings.providers.flatMap { it.models }.associateBy { it.id }
    }

    // 打开时的阅读位置；概览期间聊天列表不动，记一次就够
    val currentFlatIndex = remember { chatListState.firstVisibleItemIndex }
    val activeBlock = remember(currentFlatIndex, flatModel) {
        flatModel.findActiveBlock(currentFlatIndex)
    }
    // listState 由外部持有（顶栏胶囊要读它），每次打开都重新定位：优先停在当前消息块前一项，让上面露出上下文。
    val loaded = loadedRounds != null
    LaunchedEffect(loaded) {
        if (!loaded) return@LaunchedEffect
        val activeRowIndex = when {
            activeBlock != null -> filteredRows.indexOfFirst {
                it is PreviewListRow.BlockRow &&
                    it.block.nodeId == activeBlock.nodeId &&
                    it.block.partIndex == activeBlock.partIndex &&
                    it.block.blockIndex == activeBlock.blockIndex
            }

            else -> filteredRows.indexOfFirst {
                it is PreviewListRow.RoundRow &&
                    currentFlatIndex in it.round.firstFlatIndex..it.round.lastFlatIndex
            }
        }
        if (activeRowIndex >= 0) {
            listState.scrollToItem((activeRowIndex - 1).coerceAtLeast(0))
        }
    }
    // 搜索框固定在列表外，滚到中间时改搜索词，结果要从头看
    LaunchedEffect(listState) {
        snapshotFlow { searchQuery.trim() }.drop(1).collect { listState.scrollToItem(0) }
    }

    // 搜索框与最上方/最下方轮次定位键浮在列表外；紧凑模式下顶部仅占一行，最大化释放手表小屏可视区
    val searchBarTop = innerPadding.calculateTopPadding() + 8.dp
    val topControlsHeight = when {
        compactMapMode && compactSearchExpanded -> PreviewSearchBarHeight + 10.dp
        compactMapMode -> CompactPreviewTopBarHeight + 10.dp
        showRoundNavigationSlots -> PreviewSearchBarHeight + 8.dp + PreviewRoundJumpButtonHeight + 10.dp
        else -> PreviewSearchBarHeight + 12.dp
    }
    val listTop = searchBarTop + topControlsHeight
    val listBottom = innerPadding.calculateBottomPadding() + when {
        showRoundNavigationSlots -> PreviewRoundJumpButtonHeight + 20.dp
        compactMapMode -> 16.dp
        else -> 32.dp
    }
    val useOffscreenFadingEdge = !LocalPerformanceMode.current && Process.is64Bit() && BuildConfig.SCALE_FACTOR >= 0.99f
    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(horizontal = 16.dp) + PaddingValues(
                top = listTop,
                bottom = listBottom,
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxSize()
                .then(
                    if (useOffscreenFadingEdge) {
                        Modifier.topFadingEdge(listTop)
                    } else {
                        Modifier
                    }
                )
                .then(
                    if (settings.displaySetting.enableBlurEffect && !LocalPerformanceMode.current) {
                        Modifier.hazeSource(state = hazeState)
                    } else {
                        Modifier
                    }
                ),
        ) {
            if (loaded && filteredRows.isEmpty()) {
                item(key = PreviewEmptyKey) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 96.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = HugeIcons.SearchRemove,
                            contentDescription = null,
                            modifier = Modifier.size(40.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = stringResource(R.string.search_page_no_results),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            items(items = filteredRows, key = { it.key }) { row ->
                when (row) {
                    is PreviewListRow.RoundRow -> {
                        val round = row.round
                        val isCurrentRound = activeBlock == null &&
                            currentFlatIndex in round.firstFlatIndex..round.lastFlatIndex
                        if (round.checkpoint) {
                            PreviewCheckpointCard(
                                round = round,
                                query = query,
                                isCurrent = isCurrentRound,
                                onClick = { onJumpToMessage(round.firstFlatIndex) },
                                modifier = Modifier.animateItem(),
                            )
                        } else {
                            val reply = round.reply
                            PreviewRoundCard(
                                round = round,
                                query = query,
                                assistant = assistant,
                                model = reply?.let { it.modelId?.let(modelById::get) ?: it.snapshotModel() },
                                isCurrent = isCurrentRound,
                                onClick = { onJumpToMessage(round.firstFlatIndex) },
                                modifier = Modifier.animateItem(),
                            )
                        }
                    }

                    is PreviewListRow.BlockRow -> {
                        val block = row.block
                        val isCurrentBlock = activeBlock != null &&
                            activeBlock.nodeId == block.nodeId &&
                            activeBlock.partIndex == block.partIndex &&
                            activeBlock.blockIndex == block.blockIndex
                        PreviewMessageBlockCard(
                            block = block,
                            query = query,
                            isCurrent = isCurrentBlock,
                            onClick = { onJumpToMessage(block.flatIndex) },
                            modifier = Modifier.animateItem(),
                        )
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = searchBarTop),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (compactMapMode) {
                if (compactSearchExpanded) {
                    PreviewSearchBar(
                        query = searchQuery,
                        onQueryChange = { searchQuery = it },
                        resultCount = filteredNavigationTargets,
                        totalCount = totalNavigationTargets,
                        focusRequester = searchFocusRequester,
                        onCloseSearch = ::closeCompactSearch,
                    )
                } else {
                    val topLabel = prevRoundTarget?.let { formatRoundJumpLabel(it, isUp = true) }
                        ?: if (totalNavigationTargets > 0) {
                            "已在顶部 · 长按搜索 ($totalNavigationTargets)"
                        } else {
                            "长按搜索"
                        }
                    CompactPreviewTopNavButton(
                        label = topLabel,
                        hasPrevTarget = prevRoundTarget != null,
                        onClick = { prevRoundTarget?.let(::scrollToPreviewRound) },
                        onLongClick = {
                            hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                            compactSearchExpanded = true
                        },
                    )
                }
            } else {
                PreviewSearchBar(
                    query = searchQuery,
                    onQueryChange = { searchQuery = it },
                    resultCount = filteredNavigationTargets,
                    totalCount = totalNavigationTargets,
                )

                val renderedPrevTarget = remember { mutableStateOf<PreviewRoundJumpTarget?>(null) }
                if (prevRoundTarget != null) renderedPrevTarget.value = prevRoundTarget
                AnimatedVisibility(
                    visible = prevRoundTarget != null,
                    enter = fadeIn(),
                    exit = fadeOut(),
                ) {
                    val target = prevRoundTarget ?: renderedPrevTarget.value ?: return@AnimatedVisibility
                    PreviewRoundJumpButton(
                        isUp = true,
                        label = formatRoundJumpLabel(target, isUp = true),
                        onClick = { scrollToPreviewRound(target) },
                    )
                }
            }
        }

        val renderedNextTarget = remember { mutableStateOf<PreviewRoundJumpTarget?>(null) }
        if (nextRoundTarget != null) renderedNextTarget.value = nextRoundTarget
        AnimatedVisibility(
            visible = nextRoundTarget != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(
                    start = 16.dp,
                    end = 16.dp,
                    bottom = innerPadding.calculateBottomPadding() + 10.dp,
                ),
        ) {
            val target = nextRoundTarget ?: renderedNextTarget.value ?: return@AnimatedVisibility
            PreviewRoundJumpButton(
                isUp = false,
                label = formatRoundJumpLabel(target, isUp = false),
                onClick = { scrollToPreviewRound(target) },
            )
        }
    }
}

private val PreviewSearchBarHeight = 52.dp
private val CompactPreviewTopBarHeight = 40.dp
private val PreviewRoundJumpButtonHeight = 36.dp
private const val PreviewEmptyKey = "PreviewEmpty"

internal data class PreviewRoundJumpTarget(
    val rowIndex: Int,
    val roundOrdinal: Int,
    val totalRounds: Int,
    val isBackToCurrentRoundTop: Boolean = false,
)

/**
 * 在消息地图里查找向上定位的目标轮次卡片：
 * - 若当前停在某轮展开的子消息块上或当前轮已滚出一段，先回到本轮卡片顶部；
 * - 否则跳过全部消息块，直接定位到上一轮卡片。
 */
internal fun findPrevPreviewRoundTarget(
    firstVisibleIndex: Int,
    firstVisibleOffset: Int,
    roundRowIndices: List<Int>,
    backToTopThresholdPx: Int,
): PreviewRoundJumpTarget? {
    if (roundRowIndices.isEmpty()) return null
    val currentOrd = roundRowIndices.indexOfLast { it <= firstVisibleIndex }
    if (currentOrd < 0) return null
    val currentRowIndex = roundRowIndices[currentOrd]
    if (firstVisibleIndex > currentRowIndex || firstVisibleOffset > backToTopThresholdPx) {
        return PreviewRoundJumpTarget(
            rowIndex = currentRowIndex,
            roundOrdinal = currentOrd,
            totalRounds = roundRowIndices.size,
            isBackToCurrentRoundTop = true,
        )
    }
    if (currentOrd == 0) return null
    return PreviewRoundJumpTarget(
        rowIndex = roundRowIndices[currentOrd - 1],
        roundOrdinal = currentOrd - 1,
        totalRounds = roundRowIndices.size,
        isBackToCurrentRoundTop = false,
    )
}

/**
 * 在消息地图里跳过当前轮的所有子消息块，查找下一轮卡片所在的行号。
 */
internal fun findNextPreviewRoundTarget(
    firstVisibleIndex: Int,
    roundRowIndices: List<Int>,
): PreviewRoundJumpTarget? {
    if (roundRowIndices.isEmpty()) return null
    val nextOrd = roundRowIndices.indexOfFirst { it > firstVisibleIndex }
    if (nextOrd < 0) return null
    return PreviewRoundJumpTarget(
        rowIndex = roundRowIndices[nextOrd],
        roundOrdinal = nextOrd,
        totalRounds = roundRowIndices.size,
        isBackToCurrentRoundTop = false,
    )
}

@Composable
private fun PreviewRoundJumpButton(
    isUp: Boolean,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = colors.secondaryContainer.copy(alpha = 0.94f),
        contentColor = colors.onSecondaryContainer,
        tonalElevation = 4.dp,
        shadowElevation = 2.dp,
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.45f)),
        modifier = modifier
            .widthIn(max = 380.dp)
            .height(PreviewRoundJumpButtonHeight),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = if (isUp) HugeIcons.ArrowUp01 else HugeIcons.ArrowDown01,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = colors.primary,
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun CompactPreviewTopNavButton(
    label: String,
    hasPrevTarget: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val containerColor = if (hasPrevTarget) {
        colors.secondaryContainer.copy(alpha = 0.94f)
    } else {
        colors.surfaceContainerHigh.copy(alpha = 0.92f)
    }
    val contentColor = if (hasPrevTarget) {
        colors.onSecondaryContainer
    } else {
        colors.onSurfaceVariant
    }
    Surface(
        shape = CircleShape,
        color = containerColor,
        contentColor = contentColor,
        tonalElevation = 4.dp,
        shadowElevation = 2.dp,
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.45f)),
        modifier = modifier
            .fillMaxWidth()
            .height(CompactPreviewTopBarHeight)
            .clip(CircleShape)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = HugeIcons.ArrowUp01,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = if (hasPrevTarget) colors.primary else colors.onSurfaceVariant.copy(alpha = 0.55f),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = HugeIcons.Search01,
                contentDescription = "长按搜索",
                modifier = Modifier.size(15.dp),
                tint = contentColor.copy(alpha = 0.65f),
            )
        }
    }
}

@Composable
private fun PreviewSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    resultCount: Int,
    totalCount: Int,
    focusRequester: FocusRequester? = null,
    onCloseSearch: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val showClearOrClose = query.isNotEmpty() || onCloseSearch != null
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .height(PreviewSearchBarHeight),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(
            modifier = Modifier.padding(start = 18.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = HugeIcons.Search01,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (query.isEmpty()) {
                    Text(
                        text = stringResource(R.string.history_page_search_messages),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(
                        color = MaterialTheme.colorScheme.onSurface,
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(focusRequester?.let { Modifier.focusRequester(it) } ?: Modifier),
                )
            }
            Text(
                text = if (query.isBlank()) "$totalCount" else "$resultCount / $totalCount",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(end = if (!showClearOrClose) 12.dp else 0.dp),
            )
            if (showClearOrClose) {
                IconButton(
                    onClick = {
                        if (query.isNotEmpty()) {
                            onQueryChange("")
                        } else {
                            onCloseSearch?.invoke()
                        }
                    }
                ) {
                    Icon(
                        imageVector = HugeIcons.Cancel01,
                        contentDescription = stringResource(R.string.chat_page_cancel),
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun PreviewRoundCard(
    round: PreviewRound,
    query: String,
    assistant: Assistant?,
    model: Model?,
    isCurrent: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = colors.surfaceContainer,
        border = if (isCurrent) BorderStroke(1.5.dp, colors.primary) else null,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // 用户消息：一行
            val user = round.user
            if (user != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(modifier = Modifier.weight(1f)) {
                        if (round.userText.isNotEmpty()) {
                            HighlightedSnippet(
                                text = round.userText,
                                query = query,
                                maxLines = 1,
                                style = MaterialTheme.typography.titleSmallEmphasized,
                                color = colors.onSurface,
                            )
                        } else {
                            PreviewAttachmentSummary(parts = user.parts)
                        }
                    }
                    if (round.favorite) {
                        Icon(
                            imageVector = HugeIcons.FavouriteCircle,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                            tint = colors.primary,
                        )
                    }
                    Text(
                        text = remember(user.createdAt) {
                            user.createdAt.toJavaLocalDateTime().toPreviewTimeString()
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }

            // 助手回复：两行，前面带模型图标区分角色；若已拆分为消息块则在卡片内显示块数量提示
            if (round.reply != null && (round.replyText.isNotEmpty() || round.replyParts.hasAttachmentSummary())) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PreviewReplyAvatar(assistant = assistant, model = model)
                    Box(modifier = Modifier.weight(1f)) {
                        if (round.blocks.isNotEmpty() && query.isEmpty()) {
                            Text(
                                text = "共 ${round.blocks.size} 个消息块，点下方目录直达",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        } else if (round.replyText.isNotEmpty()) {
                            HighlightedSnippet(
                                text = round.replyText,
                                query = query,
                                maxLines = 2,
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.onSurfaceVariant,
                            )
                        } else {
                            PreviewAttachmentSummary(parts = round.replyParts)
                        }
                    }
                }
            }
        }
    }
}

/**
 * 消息地图中的单个消息块目录项：缩进排在对应轮次卡片下方，点击精准跳到该块标题头。
 */
@Composable
private fun PreviewMessageBlockCard(
    block: MessageBlockNavEntry,
    query: String,
    isCurrent: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val snippetSource = remember(block.previewText, block.rawContent, query) {
        if (query.isNotEmpty() && !block.previewText.contains(query, ignoreCase = true)) {
            block.rawContent
                .replace(CodeFenceRegex, " ")
                .replace(HeadingRegex, "")
                .replace(QuoteRegex, "")
                .replace(EmphasisRegex, "")
                .replace(WhitespaceRegex, " ")
                .trim()
        } else {
            block.previewText
        }
    }
    Surface(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 12.dp),
        shape = MaterialTheme.shapes.medium,
        color = if (isCurrent) colors.primaryContainer.copy(alpha = 0.45f) else colors.surfaceContainerLow,
        border = if (isCurrent) BorderStroke(1.5.dp, colors.primary) else null,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (isCurrent) colors.primary else colors.secondaryContainer)
                        .padding(horizontal = 6.dp, vertical = 1.dp),
                ) {
                    Text(
                        text = "${block.globalBlockIndex + 1}/${block.totalBlocksInMessage}",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isCurrent) colors.onPrimary else colors.onSecondaryContainer,
                        maxLines = 1,
                    )
                }
                Box(modifier = Modifier.weight(1f)) {
                    HighlightedSnippet(
                        text = block.title,
                        query = query,
                        maxLines = 1,
                        style = MaterialTheme.typography.titleSmallEmphasized,
                        color = colors.onSurface,
                    )
                }
            }
            if (snippetSource.isNotEmpty()) {
                HighlightedSnippet(
                    text = snippetSource,
                    query = query,
                    maxLines = 1,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * 压缩检查点：用色调容器和图标和普通对话区分开，一眼能看出上下文从哪里开始被摘要替代。
 */
@Composable
private fun PreviewCheckpointCard(
    round: PreviewRound,
    query: String,
    isCurrent: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = colors.secondaryContainer,
        contentColor = colors.onSecondaryContainer,
        border = if (isCurrent) BorderStroke(1.5.dp, colors.primary) else null,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = HugeIcons.Package01,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = stringResource(R.string.chat_page_compress_checkpoint_title),
                    style = MaterialTheme.typography.titleSmallEmphasized,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                round.user?.let { user ->
                    Text(
                        text = remember(user.createdAt) {
                            user.createdAt.toJavaLocalDateTime().toPreviewTimeString()
                        },
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                    )
                }
            }
            if (round.userText.isNotEmpty()) {
                HighlightedSnippet(
                    text = round.userText,
                    query = query,
                    maxLines = 2,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSecondaryContainer.copy(alpha = 0.8f),
                )
            }
        }
    }
}

@Composable
private fun HighlightedSnippet(
    text: String,
    query: String,
    maxLines: Int,
    style: androidx.compose.ui.text.TextStyle,
    color: Color,
) {
    val highlightColor = MaterialTheme.colorScheme.tertiaryContainer
    val highlightTextColor = MaterialTheme.colorScheme.onTertiaryContainer
    val annotated = remember(text, query, highlightColor, highlightTextColor) {
        buildHighlightedText(
            // Text 会把整段文字都排版一遍才截到 maxLines，长回复必须先截短
            text = extractMatchingSnippet(text, query).take(SnippetMaxLength),
            query = query,
            highlightColor = highlightColor,
            highlightTextColor = highlightTextColor,
        )
    }
    Text(
        text = annotated,
        style = style,
        color = color,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun PreviewReplyAvatar(
    assistant: Assistant?,
    model: Model?,
) {
    // 和两行正文的首行对齐
    val avatarModifier = Modifier
        .padding(top = 1.dp)
        .size(18.dp)
    when {
        assistant?.useAssistantAvatar == true -> UIAvatar(
            name = assistant.name,
            value = assistant.avatar,
            modifier = avatarModifier,
        )

        model != null -> AutoAIIcon(name = model.modelId, modifier = avatarModifier)
    }
}

/**
 * 图片、文件、工具调用没有文字，用图标 + 数量概括，避免整条只剩空白。
 */
@Composable
private fun PreviewAttachmentSummary(parts: List<UIMessagePart>) {
    val images = parts.count { it is UIMessagePart.Image }
    val files = parts.count { it is UIMessagePart.Document || it is UIMessagePart.Video || it is UIMessagePart.Audio }
    val tools = remember(parts) {
        parts.filterIsInstance<UIMessagePart.Tool>().map { it.toolName }.distinct()
    }
    if (images == 0 && files == 0 && tools.isEmpty()) return

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (images > 0) AttachmentChip(icon = HugeIcons.Image01, label = images.toString())
        if (files > 0) AttachmentChip(icon = HugeIcons.Attachment01, label = files.toString())
        if (tools.isNotEmpty()) {
            AttachmentChip(
                icon = HugeIcons.Wrench01,
                label = tools.joinToString(", "),
                modifier = Modifier.weight(1f, fill = false),
            )
        }
    }
}

private fun List<UIMessagePart>.hasAttachmentSummary(): Boolean = any {
    it is UIMessagePart.Image || it is UIMessagePart.Document || it is UIMessagePart.Video ||
        it is UIMessagePart.Audio || it is UIMessagePart.Tool
}

@Composable
private fun AttachmentChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(14.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

// 概览里空间有限：当天只显示时间，其他日子用短日期 + 时间，不带秒
private fun LocalDateTime.toPreviewTimeString(): String {
    val style = if (toLocalDate() == LocalDate.now()) {
        DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
    } else {
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)
    }
    return style.withLocale(Locale.getDefault()).format(this)
}

private val CodeFenceRegex = Regex("```[\\w-]*")
private val HeadingRegex = Regex("(?m)^\\s{0,3}#{1,6}\\s+")
private val QuoteRegex = Regex("(?m)^\\s{0,3}>\\s?")
private val EmphasisRegex = Regex("\\*\\*|__|~~")
private val WhitespaceRegex = Regex("\\s+")

private fun UIMessage.toPreviewText(): String = MessageBlockParser.stripExplicitMarkers(toText())
    .replace(CodeFenceRegex, " ")
    .replace(HeadingRegex, "")
    .replace(QuoteRegex, "")
    .replace(EmphasisRegex, "")
    .replace(WhitespaceRegex, " ")
    .trim()

/**
 * 截取包含搜索词的片段：匹配词前保留一小段上下文，保证三行内能看到匹配位置。
 */
private fun extractMatchingSnippet(text: String, query: String): String {
    if (query.isBlank()) return text
    val matchIndex = text.indexOf(query, ignoreCase = true)
    if (matchIndex <= SnippetContextLength) return text
    // 尽量从词边界开始截，免得开头是半个单词
    val start = text.indexOf(' ', matchIndex - SnippetContextLength).let { space ->
        if (space in 0 until matchIndex) space + 1 else matchIndex - SnippetContextLength
    }
    return "…" + text.substring(start)
}

private const val SnippetContextLength = 24

// 卡片最多显示两行，留足宽屏和小字号的余量
private const val SnippetMaxLength = 300

private fun buildHighlightedText(
    text: String,
    query: String,
    highlightColor: Color,
    highlightTextColor: Color,
): AnnotatedString {
    if (query.isBlank()) return AnnotatedString(text)
    return buildAnnotatedString {
        var startIndex = 0
        var index = text.indexOf(query, startIndex, ignoreCase = true)
        while (index >= 0) {
            append(text.substring(startIndex, index))
            withStyle(
                SpanStyle(
                    background = highlightColor,
                    color = highlightTextColor,
                    fontWeight = FontWeight.SemiBold,
                )
            ) {
                append(text.substring(index, index + query.length))
            }
            startIndex = index + query.length
            index = text.indexOf(query, startIndex, ignoreCase = true)
        }
        if (startIndex < text.length) append(text.substring(startIndex))
    }
}
