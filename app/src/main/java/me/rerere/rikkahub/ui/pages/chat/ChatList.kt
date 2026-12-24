package me.rerere.rikkahub.ui.pages.chat
import android.os.Process
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.activity.compose.LocalActivity
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalScrollCaptureInProgress
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlin.math.roundToInt
import kotlin.uuid.Uuid
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.BuildConfig
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.getAssistantById
import me.rerere.rikkahub.data.db.entity.StudyQaLinkEntity
import me.rerere.rikkahub.data.files.ChatReadingProgress
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.data.model.withConversation
import me.rerere.rikkahub.service.ChatError
import me.rerere.rikkahub.ui.components.message.ChatMessage
import me.rerere.rikkahub.ui.components.message.ChatMessageBlockSliceCard
import me.rerere.rikkahub.ui.components.message.ChatMessageChunkedFooter
import me.rerere.rikkahub.ui.components.message.ChatMessageChunkedHeader
import me.rerere.rikkahub.ui.components.message.ChatMessageChunkedInlinePart
import me.rerere.rikkahub.ui.components.ui.ErrorCardsDisplay
import me.rerere.rikkahub.ui.context.LocalPerformanceMode
import me.rerere.rikkahub.ui.hooks.ImeLazyListAutoScroller
import me.rerere.rikkahub.ui.theme.ChatFontProvider
import me.rerere.rikkahub.utils.plus
import me.rerere.ui.components.ListSelectableItem

private const val TAG = "ChatList"
private const val LoadingIndicatorKey = "LoadingIndicator"
private const val ScrollBottomKey = "ScrollBottomKey"

@Composable
fun ChatList(
    innerPadding: PaddingValues,
    conversation: Conversation,
    flatModel: ChatFlatListModel,
    state: LazyListState,
    previewListState: LazyListState,
    selectionState: ChatSelectionState,
    scrollAnchor: ChatScrollAnchorState,
    loading: Boolean,
    compressing: Boolean = false,
    processingStatus: String? = null,
    previewMode: Boolean,
    onPreviewModeChange: (Boolean) -> Unit,
    settings: Settings,
    hazeState: HazeState,
    errors: List<ChatError> = emptyList(),
    savedReadingProgress: ChatReadingProgress? = null,
    resumeBannerDismissed: Boolean = false,
    userNavigationNonce: Int = 0,
    onReadingProgressChange: (ChatReadingProgress?) -> Unit = {},
    onDismissResumeBanner: () -> Unit = {},
    onToggleBlockCollapse: (String) -> Unit = {},
    onDismissError: (Uuid) -> Unit = {},
    onClearAllErrors: () -> Unit = {},
    onRegenerate: (UIMessage) -> Unit = {},
    onEdit: (UIMessage) -> Unit = {},
    onForkMessage: (UIMessage) -> Unit = {},
    onDelete: (UIMessage) -> Unit = {},
    onUpdateMessage: (MessageNode) -> Unit = {},
    onClickSuggestion: (String) -> Unit = {},
    onTranslate: ((UIMessage, java.util.Locale) -> Unit)? = null,
    onClearTranslation: (UIMessage) -> Unit = {},
    onJumpToMessage: (Int) -> Unit = {},
    onToolApproval: ((toolCallId: String, approved: Boolean, reason: String) -> Unit)? = null,
    onToolAnswer: ((toolCallId: String, answer: String) -> Unit)? = null,
    onToggleFavorite: ((MessageNode) -> Unit)? = null,
    onConversationSystemPromptChange: ((String?) -> Unit)? = null,
    studyQaLinksByMessageId: Map<String, StudyQaLinkEntity> = emptyMap(),
    studyQaLinksByNodeId: Map<String, StudyQaLinkEntity> = emptyMap(),
) {
    val previewProgress = rememberPreviewSwipeProgress(previewMode)
    val scope = rememberCoroutineScope()
    val currentPreviewMode by rememberUpdatedState(previewMode)
    val currentOnPreviewModeChange by rememberUpdatedState(onPreviewModeChange)
    val currentConversation by rememberUpdatedState(conversation)
    val swipeToConversationMap by rememberUpdatedState(settings.displaySetting.swipeToConversationMap)
    val layoutDirection = LocalLayoutDirection.current
    val layoutDirectionSign = if (layoutDirection == LayoutDirection.Rtl) -1f else 1f
    // 概览页只在露出来的时候组合，平时不占资源
    val showPreview by remember { derivedStateOf { previewProgress.value > 0f } }
    val showNormal by remember { derivedStateOf { previewProgress.value < 1f } }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clipToBounds()
            .previewSwipeGesture(
                progress = previewProgress,
                scope = scope,
                layoutDirection = layoutDirection,
                // 关掉左滑进入后，从菜单打开的对话地图仍然可以右滑返回
                canEnterPreview = { swipeToConversationMap && currentConversation.messageNodes.isNotEmpty() },
                isPreviewMode = { currentPreviewMode },
                onPreviewModeChange = { currentOnPreviewModeChange(it) },
            ),
    ) {
        // 两页像翻页一样整体平移：聊天页向左滑出，概览页从右侧跟进
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val p = previewProgress.value
                    translationX = -p * size.width * layoutDirectionSign
                    alpha = if (showNormal) 1f - p * 0.4f else 0f
                },
        ) {
            ChatListNormal(
                innerPadding = innerPadding,
                conversation = conversation,
                flatModel = flatModel,
                state = state,
                scrollAnchor = scrollAnchor,
                loading = loading,
                compressing = compressing,
                processingStatus = processingStatus,
                settings = settings,
                hazeState = hazeState,
                errors = errors,
                savedReadingProgress = savedReadingProgress,
                resumeBannerDismissed = resumeBannerDismissed,
                userNavigationNonce = userNavigationNonce,
                onReadingProgressChange = onReadingProgressChange,
                onDismissResumeBanner = onDismissResumeBanner,
                onToggleBlockCollapse = onToggleBlockCollapse,
                onDismissError = onDismissError,
                onClearAllErrors = onClearAllErrors,
                onRegenerate = onRegenerate,
                onEdit = onEdit,
                onForkMessage = onForkMessage,
                onDelete = onDelete,
                onUpdateMessage = onUpdateMessage,
                onClickSuggestion = onClickSuggestion,
                onTranslate = onTranslate,
                onClearTranslation = onClearTranslation,
                onToolApproval = onToolApproval,
                onToolAnswer = onToolAnswer,
                onToggleFavorite = onToggleFavorite,
                onConversationSystemPromptChange = onConversationSystemPromptChange,
                studyQaLinksByMessageId = studyQaLinksByMessageId,
                studyQaLinksByNodeId = studyQaLinksByNodeId,
                selectionState = selectionState,
            )
        }

        if (showPreview) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val p = previewProgress.value
                        translationX = (1f - p) * size.width * layoutDirectionSign
                        alpha = 0.4f + p * 0.6f
                    },
            ) {
                ChatListPreview(
                    innerPadding = innerPadding,
                    conversation = conversation,
                    flatModel = flatModel,
                    chatListState = state,
                    listState = previewListState,
                    settings = settings,
                    hazeState = hazeState,
                    onJumpToMessage = onJumpToMessage,
                )
            }
        }
    }
}

// 顶部渐隐：消息滚到标题栏下面时逐渐透明，从状态栏一直淡出到标题栏下沿之外，保证标题可读。
// 让内容自己变透明而不是盖一层背景色，背景图和动态渐变背景才不会被盖住。
internal fun Modifier.topFadingEdge(height: Dp): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithCache {
        val fadeHeight = height.toPx()
        val brush = Brush.verticalGradient(
            0f to Color.Transparent,
            0.6f to Color.Black.copy(alpha = 0.15f),
            1f to Color.Black,
            startY = 0f,
            endY = fadeHeight,
        )
        onDrawWithContent {
            drawContent()
            drawRect(brush, size = Size(size.width, fadeHeight), blendMode = BlendMode.DstIn)
        }
    }

@Composable
private fun ChatListNormal(
    innerPadding: PaddingValues,
    conversation: Conversation,
    flatModel: ChatFlatListModel,
    state: LazyListState,
    scrollAnchor: ChatScrollAnchorState,
    loading: Boolean,
    compressing: Boolean,
    processingStatus: String? = null,
    settings: Settings,
    hazeState: HazeState,
    errors: List<ChatError>,
    savedReadingProgress: ChatReadingProgress?,
    resumeBannerDismissed: Boolean,
    userNavigationNonce: Int,
    onReadingProgressChange: (ChatReadingProgress?) -> Unit,
    onDismissResumeBanner: () -> Unit,
    onToggleBlockCollapse: (String) -> Unit,
    onDismissError: (Uuid) -> Unit,
    onClearAllErrors: () -> Unit,
    onRegenerate: (UIMessage) -> Unit,
    onEdit: (UIMessage) -> Unit,
    onForkMessage: (UIMessage) -> Unit,
    onDelete: (UIMessage) -> Unit,
    onUpdateMessage: (MessageNode) -> Unit,
    onClickSuggestion: (String) -> Unit,
    onTranslate: ((UIMessage, java.util.Locale) -> Unit)?,
    onClearTranslation: (UIMessage) -> Unit,
    onToolApproval: ((toolCallId: String, approved: Boolean, reason: String) -> Unit)? = null,
    onToolAnswer: ((toolCallId: String, answer: String) -> Unit)? = null,
    onToggleFavorite: ((MessageNode) -> Unit)? = null,
    onConversationSystemPromptChange: ((String?) -> Unit)? = null,
    studyQaLinksByMessageId: Map<String, StudyQaLinkEntity> = emptyMap(),
    studyQaLinksByNodeId: Map<String, StudyQaLinkEntity> = emptyMap(),
    selectionState: ChatSelectionState,
) {
    val scope = rememberCoroutineScope()
    val loadingState by rememberUpdatedState(loading)
    var isRecentScroll by remember { mutableStateOf(false) }
    // 用户尚未主动滚动/跳转前停在底部时，不覆盖本地已保存的上次阅读断点
    var userInteractedWithScroll by remember(conversation.id) { mutableStateOf(false) }
    val flatModelUpdated by rememberUpdatedState(flatModel)
    val onReadingProgressChangeUpdated by rememberUpdatedState(onReadingProgressChange)
    val enableReadingResume by rememberUpdatedState(settings.displaySetting.enableReadingResume)
    val density = LocalDensity.current
    val activity = LocalActivity.current as? me.rerere.rikkahub.RouteActivity
    // 监听器只注册一次，设置和内边距要实时读：首次组合时设置可能还是 Settings.dummy()
    val currentDisplaySetting by rememberUpdatedState(settings.displaySetting)
    val currentInnerPadding by rememberUpdatedState(innerPadding)

    LaunchedEffect(userNavigationNonce) {
        if (userNavigationNonce > 0) {
            userInteractedWithScroll = true
        }
    }

    DisposableEffect(Unit) {
        val listener: (Boolean) -> Boolean = { isVolumeUp ->
            val displaySetting = currentDisplaySetting
            if (displaySetting.enableVolumeKeyScroll) {
                userInteractedWithScroll = true
                // 列表视口包含标题栏和输入区遮住的部分，翻页时只按可见区域计算
                val padding = currentInnerPadding
                val coveredPx = with(density) {
                    (padding.calculateTopPadding() + 32.dp + padding.calculateBottomPadding()).toPx()
                }
                val scrollAmount = (state.layoutInfo.viewportSize.height - coveredPx) *
                    displaySetting.volumeKeyScrollRatio
                scope.launch { state.scrollBy(if (isVolumeUp) -scrollAmount else scrollAmount) }
                true
            } else false
        }
        activity?.volumeKeyListeners?.add(listener)
        onDispose {
            activity?.volumeKeyListeners?.remove(listener)
        }
    }

    fun List<LazyListItemInfo>.isAtBottom(): Boolean {
        val lastItem = lastOrNull() ?: return false
        val inputBarHeight = with(density) { innerPadding.calculateBottomPadding().toPx() }
        val lastPos = lastItem.offset + lastItem.size
        val inputPos = (state.layoutInfo.viewportEndOffset - inputBarHeight.roundToInt())
        // println("lastPos = $lastPos, inputPos = $inputPos  | ${lastPos <= inputPos - 8}")
        return lastPos <= inputPos - 8
    }

    // 聊天选择
    val selectedItems = selectionState.selectedItems
    var showExportSheet by remember { mutableStateOf(false) }

    // 自动跟随键盘滚动
    ImeLazyListAutoScroller(lazyListState = state, canScroll = scrollAnchor::allowsImeScroll)

    // 发送后用户消息置顶，最后一条消息把下面不够一屏的部分用空白补上
    val lastNodeMinHeight = scrollAnchor.rememberLastNodeMinHeight(
        listState = state,
        nodes = conversation.messageNodes,
        flatModel = flatModel,
        bottomKey = ScrollBottomKey,
    )

    val assistant = remember(
        settings.assistants,
        conversation.assistantId,
        conversation.config,
        conversation.modeInjectionIds,
        conversation.lorebookIds,
    ) {
        // 工作区等配置在会话开始后以会话上固定的为准
        settings.getAssistantById(conversation.assistantId)?.withConversation(conversation)
    }
    val modelById = remember(settings.providers) {
        settings.providers
            .flatMap { it.models }
            .associateBy { it.id }
    }
    val lastMessageIndex = conversation.messageNodes.lastIndex
    val lastFlatIndex = flatModel.items.lastIndex
    val resolvedResumeTarget = remember(savedReadingProgress, flatModel) {
        savedReadingProgress?.let(flatModel::resolveReadingProgressTarget)
    }

    Box(
        modifier = Modifier
            .fillMaxSize(),
    ) {
        // 停在底部时跟随输出；有置顶的用户消息时回复在它下面展开，不跟随
        LaunchedEffect(state) {
            snapshotFlow { state.layoutInfo.visibleItemsInfo }.collect { visibleItemsInfo ->
                if (!state.isScrollInProgress && loadingState && scrollAnchor.nodeId == null) {
                    if (visibleItemsInfo.isAtBottom()) {
                        state.requestScrollToItem(flatModelUpdated.items.size + 10)
                    }
                }
            }
        }

        // 判断最近是否滚动，并标记用户已开始主动阅读
        LaunchedEffect(state.isScrollInProgress) {
            if (state.isScrollInProgress) {
                userInteractedWithScroll = true
                isRecentScroll = true
                delay(1500)
                isRecentScroll = false
            } else {
                delay(1500)
                isRecentScroll = false
            }
        }

        // 断点续读跟踪：仅在开启开关且用户主动浏览分块长消息后记录；读到底部时自动清除
        LaunchedEffect(state) {
            snapshotFlow {
                Triple(
                    state.firstVisibleItemIndex,
                    state.firstVisibleItemScrollOffset,
                    state.isScrollInProgress,
                )
            }.collect { (firstIdx, firstOffset, scrolling) ->
                if (scrolling || !enableReadingResume || !userInteractedWithScroll) return@collect
                val model = flatModelUpdated
                if (!model.hasAnyMessageBlocks || model.items.isEmpty()) return@collect
                val visible = state.layoutInfo.visibleItemsInfo
                val bottomReached = visible.any { it.key == ScrollBottomKey } && visible.isAtBottom()
                if (bottomReached) {
                    onReadingProgressChangeUpdated(null)
                } else {
                    model.captureReadingProgress(firstIdx, firstOffset)?.let(onReadingProgressChangeUpdated)
                }
            }
        }

        val useOffscreenFadingEdge = !LocalPerformanceMode.current && Process.is64Bit() && BuildConfig.SCALE_FACTOR >= 0.99f
        ChatFontProvider(displaySetting = settings.displaySetting) {
            LazyColumn(
                state = state,
                // 顶部留白放进 contentPadding，让消息可以滚动到透明标题栏下面
                contentPadding = PaddingValues(16.dp) + PaddingValues(
                    top = innerPadding.calculateTopPadding(),
                    bottom = 32.dp + innerPadding.calculateBottomPadding(),
                ),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Top,
                modifier = Modifier
                    .fillMaxSize()
                    // 32 位/手表 50% 缩放变体跳过全屏 CompositingStrategy.Offscreen 离屏合成，大幅减轻手表 GPU 压力
                    .then(
                        if (useOffscreenFadingEdge) {
                            Modifier.topFadingEdge(innerPadding.calculateTopPadding() + 24.dp)
                        } else {
                            Modifier
                        }
                    )
                    // 仅在开启模糊/玻璃背景时挂载 hazeSource，避免默认关闭态每帧记录离屏层
                    .then(
                        if (settings.displaySetting.enableBlurEffect && !LocalPerformanceMode.current) {
                            Modifier.hazeSource(state = hazeState)
                        } else {
                            Modifier
                        }
                    ),
            ) {
            itemsIndexed(
                items = flatModel.items,
                key = { _, item -> item.key },
                contentType = { _, item -> item::class },
            ) { index, item ->
                val prevItem = if (index > 0) flatModel.items[index - 1] else null
                val topSpacing = when {
                    prevItem == null -> 0.dp
                    prevItem.node.id != item.node.id -> 12.dp
                    item is ChatFlatItem.MessageBlockSlice && item.sliceIndex > 0 -> 0.dp
                    item is ChatFlatItem.MessageBlockSlice -> 8.dp
                    item is ChatFlatItem.ChunkedInlinePart -> 6.dp
                    item is ChatFlatItem.ChunkedFooter -> 4.dp
                    else -> 8.dp
                }
                val isLastFlatItem = index == lastFlatIndex
                val isLastMessageNode = item.nodeIndex == lastMessageIndex
                val isNodeLoading = loading && !compressing && isLastMessageNode
                val messageModel = item.message.modelId?.let(modelById::get) ?: item.message.snapshotModel()

                Column(
                    modifier = Modifier
                        .padding(top = topSpacing)
                        .then(if (isLastFlatItem) Modifier.chatAnchorMinHeight(lastNodeMinHeight) else Modifier),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ListSelectableItem(
                        key = item.node.id,
                        modifier = if (item is ChatFlatItem.WholeMessage && item.node.id == scrollAnchor.nodeId) {
                            Modifier.chatAnchorMessage(scrollAnchor)
                        } else {
                            Modifier
                        },
                        onSelectChange = {
                            if (!selectedItems.contains(item.node.id)) {
                                selectedItems.add(item.node.id)
                            } else {
                                selectedItems.remove(item.node.id)
                            }
                        },
                        selectedKeys = selectedItems,
                        enabled = selectionState.selecting,
                    ) {
                        when (item) {
                            is ChatFlatItem.WholeMessage -> {
                                ChatMessage(
                                    node = item.node,
                                    model = messageModel,
                                    assistant = assistant,
                                    loading = isNodeLoading,
                                    onRegenerate = { onRegenerate(item.message) },
                                    onEdit = { onEdit(item.message) },
                                    onFork = { onForkMessage(item.message) },
                                    onDelete = { onDelete(item.message) },
                                    onShare = {
                                        // 默认选中从第一条到这一条
                                        selectionState.start(
                                            conversation.messageNodes.map { it.id }
                                                .subList(0, item.nodeIndex + 1)
                                        )
                                    },
                                    onUpdate = { onUpdateMessage(it) },
                                    isFavorite = item.node.isFavorite,
                                    onToggleFavorite = { onToggleFavorite?.invoke(item.node) },
                                    onTranslate = onTranslate,
                                    onClearTranslation = onClearTranslation,
                                    onToolApproval = onToolApproval,
                                    onToolAnswer = onToolAnswer,
                                    studyQaLink = studyQaLinksByMessageId[item.message.id.toString()]
                                        ?: studyQaLinksByNodeId[item.node.id.toString()],
                                    lastMessage = isLastMessageNode,
                                )
                            }

                            is ChatFlatItem.ChunkedHeader -> {
                                ChatMessageChunkedHeader(
                                    message = item.message,
                                    preParts = item.preParts,
                                    model = messageModel,
                                    assistant = assistant,
                                    loading = isNodeLoading,
                                    onToolApproval = onToolApproval,
                                    onToolAnswer = onToolAnswer,
                                )
                            }

                            is ChatFlatItem.ChunkedInlinePart -> {
                                ChatMessageChunkedInlinePart(
                                    message = item.message,
                                    partBlock = item.partBlock,
                                    model = messageModel,
                                    assistant = assistant,
                                    loading = isNodeLoading,
                                    onToolApproval = onToolApproval,
                                    onToolAnswer = onToolAnswer,
                                )
                            }

                            is ChatFlatItem.MessageBlockSlice -> {
                                ChatMessageBlockSliceCard(
                                    message = item.message,
                                    assistant = assistant,
                                    block = item.block,
                                    globalBlockIndex = item.globalBlockIndex,
                                    totalBlocksInMessage = item.totalBlocksInMessage,
                                    sliceIndex = item.sliceIndex,
                                    totalSlicesInBlock = item.totalSlicesInBlock,
                                    sliceContent = item.sliceContent,
                                    isCollapsed = item.isCollapsed,
                                    isStreamingSlice = item.isStreamingSlice,
                                    onToggleCollapse = { onToggleBlockCollapse(item.blockCollapseKey) },
                                )
                            }

                            is ChatFlatItem.ChunkedFooter -> {
                                ChatMessageChunkedFooter(
                                    node = item.node,
                                    message = item.message,
                                    model = messageModel,
                                    assistant = assistant,
                                    loading = isNodeLoading,
                                    lastMessage = isLastMessageNode,
                                    isFavorite = item.node.isFavorite,
                                    onRegenerate = { onRegenerate(item.message) },
                                    onEdit = { onEdit(item.message) },
                                    onFork = { onForkMessage(item.message) },
                                    onDelete = { onDelete(item.message) },
                                    onShare = {
                                        selectionState.start(
                                            conversation.messageNodes.map { it.id }
                                                .subList(0, item.nodeIndex + 1)
                                        )
                                    },
                                    onUpdate = { onUpdateMessage(it) },
                                    onToggleFavorite = { onToggleFavorite?.invoke(item.node) },
                                    onTranslate = onTranslate,
                                    onClearTranslation = onClearTranslation,
                                )
                            }
                        }
                    }
                    // 加载行放在列表最后一项里，置顶补的空白才会在它下面，而不是把它挤到输入框上面
                    if (loading && isLastFlatItem) {
                        ChatLoadingIndicator(
                            processingStatus = processingStatus,
                            modifier = Modifier.align(Alignment.CenterHorizontally),
                        )
                    }
                }
            }

            if (!loading && assistant?.allowConversationSystemPrompt == true && onConversationSystemPromptChange != null) {
                item(key = "ConversationSystemPrompt") {
                    ConversationSystemPromptButton(
                        customSystemPrompt = conversation.customSystemPrompt,
                        onSystemPromptChange = onConversationSystemPromptChange,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
            }

            // 还没有消息时没有地方放加载行，单独占一项
            if (loading && conversation.messageNodes.isEmpty()) {
                item(LoadingIndicatorKey) {
                    ChatLoadingIndicator(processingStatus = processingStatus)
                }
            }

            // 为了能正确滚动到这
            item(ScrollBottomKey) {
                Spacer(
                    Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                )
            }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            // 错误消息卡片
            ErrorCardsDisplay(
                errors = errors,
                onDismissError = onDismissError,
                onClearAllErrors = onClearAllErrors,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .zIndex(5f)
            )

            // 完成选择
            ChatSelectionToolbar(
                state = selectionState,
                allIds = conversation.messageNodes.map { it.id },
                onConfirm = {
                    selectionState.selecting = false
                    if (conversation.messageNodes.any { it.id in selectedItems }) {
                        showExportSheet = true
                    }
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .offset(y = -(48).dp),
            )

            // 导出对话框
            ChatExportSheet(
                visible = showExportSheet,
                onDismissRequest = {
                    showExportSheet = false
                    selectedItems.clear()
                },
                conversation = conversation,
                selectedMessages = conversation.messageNodes.filter { it.id in selectedItems }
                    .map { it.currentMessage }
            )

            val captureProgress = LocalScrollCaptureInProgress.current

            // 消息/消息块快速跳转
            MessageJumper(
                show = isRecentScroll && !state.isScrollInProgress && settings.displaySetting.showMessageJumper && !captureProgress,
                onLeft = settings.displaySetting.messageJumperOnLeft,
                scope = scope,
                state = state,
                flatModel = flatModel,
                onUserJump = { userInteractedWithScroll = true },
            )

            val showResumeBanner by remember(
                settings.displaySetting.enableReadingResume,
                resumeBannerDismissed,
                captureProgress,
                selectionState.selecting,
                savedReadingProgress,
                resolvedResumeTarget,
            ) {
                derivedStateOf {
                    val target = resolvedResumeTarget
                    settings.displaySetting.enableReadingResume &&
                        !resumeBannerDismissed &&
                        !captureProgress &&
                        !selectionState.selecting &&
                        savedReadingProgress != null &&
                        target != null &&
                        state.firstVisibleItemIndex != target.first
                }
            }

            // 断点续读提示仅短暂展示 3 秒，不操作自动收起，避免常驻遮挡底部正文
            LaunchedEffect(showResumeBanner, savedReadingProgress) {
                if (showResumeBanner) {
                    delay(3000L)
                    onDismissResumeBanner()
                }
            }

            // 输入框上方区域：继续阅读胶囊 + 建议回复行（互不遮挡）
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(bottom = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ReadingResumeBanner(
                    visible = showResumeBanner,
                    progress = savedReadingProgress,
                    onResume = {
                        val target = resolvedResumeTarget ?: return@ReadingResumeBanner
                        userInteractedWithScroll = true
                        onDismissResumeBanner()
                        scope.launch {
                            state.scrollToItem(target.first, target.second)
                        }
                    },
                    onDismiss = onDismissResumeBanner,
                )

                if (conversation.chatSuggestions.isNotEmpty() && !captureProgress) {
                    ChatSuggestionsRow(
                        conversation = conversation,
                        onClickSuggestion = onClickSuggestion,
                    )
                }
            }
        }
    }
}

// 压缩时也用这一行，processingStatus 显示的是压缩中
@Composable
private fun ChatLoadingIndicator(processingStatus: String?, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (LocalPerformanceMode.current) {
            if (processingStatus.isNullOrBlank()) {
                Text("正在生成…", style = MaterialTheme.typography.labelLarge)
            }
        } else {
            ContainedLoadingIndicator(modifier = Modifier.size(28.dp))
        }
        AnimatedVisibility(
            visible = processingStatus != null,
        ) {
            Text(
                text = processingStatus ?: "",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
