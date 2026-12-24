package me.rerere.rikkahub.ui.pages.chat

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PermanentNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.adaptive.currentWindowDpSize
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.ui.components.RikkaConfirmDialog
import me.rerere.ui.toast.ToastType
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.Bookshelf01
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.LeftToRightListBullet
import me.rerere.hugeicons.stroke.Menu03
import me.rerere.hugeicons.stroke.MessageAdd01
import me.rerere.hugeicons.stroke.MoreVertical
import me.rerere.hugeicons.stroke.Share04
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.datastore.ChatScrollMode
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.datastore.getSelectedASRProvider
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.data.sync.engine.AttachmentHydrationManager
import me.rerere.rikkahub.data.sync.engine.CloudTurn
import me.rerere.rikkahub.data.sync.v2.AttachmentPathNormalizer
import me.rerere.rikkahub.service.BackgroundShellStatus
import me.rerere.rikkahub.service.ChatError
import me.rerere.rikkahub.service.SessionActivity
import me.rerere.rikkahub.ui.components.ai.BackgroundTasksSheet
import me.rerere.rikkahub.ui.components.ai.ChatAttachmentPickerActions
import me.rerere.rikkahub.ui.components.ai.ChatInput
import me.rerere.rikkahub.ui.components.ai.ChatTopBarCapsule
import me.rerere.rikkahub.ui.components.ai.FilesPicker
import me.rerere.rikkahub.ui.components.ai.SearchMode
import me.rerere.rikkahub.ui.components.ai.completion.WorkspaceCompletionProvider
import me.rerere.rikkahub.ui.components.ai.rememberChatAttachmentPickerActions
import me.rerere.rikkahub.ui.components.ui.SyncStatusIndicator
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalPerformanceMode
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.context.Navigator
import me.rerere.rikkahub.ui.hooks.ChatInputState
import me.rerere.rikkahub.ui.hooks.EditStateContent
import me.rerere.rikkahub.ui.hooks.useEditState
import me.rerere.rikkahub.ui.pages.home.isHomeTwoPane
import me.rerere.rikkahub.utils.base64Decode
import me.rerere.rikkahub.utils.navigateToChatPage
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import org.koin.core.parameter.parametersOf
import kotlin.uuid.Uuid

@Composable
fun ChatPage(id: Uuid, text: String?, files: List<Uri>, nodeId: Uuid? = null, assistantId: Uuid? = null) {
    val vm: ChatVM = koinViewModel(
        parameters = {
            parametersOf(id.toString(), assistantId?.toString())
        }
    )
    val navController = LocalNavController.current
    val scope = rememberCoroutineScope()

    val setting by vm.settings.collectAsStateWithLifecycle()
    val savedConversation by vm.uiConversation.collectAsStateWithLifecycle()
    val cloudTurn by vm.cloud.turn.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lastSaved = savedConversation.messageNodes.lastOrNull()?.currentMessage?.id
    val cloudConfigured = setting.syncServerConfig.isSyncEndpointConfigured
    if (cloudConfigured && lastSaved != null) {
        LaunchedEffect(vm, lifecycle, lastSaved, setting.syncServerConfig.serverUrl) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { vm.cloud.observe() }
        }
    }
    if (cloudTurn.awaitingSync && savedConversation.hasCloudResult(cloudTurn)) {
        SideEffect { vm.cloud.resultVisible(cloudTurn) }
    }
    val conversation = remember(savedConversation, cloudTurn) { savedConversation.withCloudPreview(cloudTurn) }
    val loadingJob by vm.conversationJob.collectAsStateWithLifecycle()
    val sessionActivity by vm.sessionActivity.collectAsStateWithLifecycle()
    val processingStatus by vm.processingStatus.collectAsStateWithLifecycle()
    val currentChatModel by vm.currentChatModel.collectAsStateWithLifecycle()
    val assistant by vm.assistant.collectAsStateWithLifecycle()
    val errors by vm.errors.collectAsStateWithLifecycle()
    val savedReadingProgress by vm.savedReadingProgress.collectAsStateWithLifecycle()
    val collapsedBlockKeys by vm.collapsedBlockKeys.collectAsStateWithLifecycle()

    val flatListCache = remember(id) { ChatFlatListCache() }
    val flatModel = remember(
        conversation.messageNodes,
        assistant,
        loadingJob != null || cloudTurn.showingReply,
        sessionActivity == SessionActivity.Compressing,
        collapsedBlockKeys,
        flatListCache,
    ) {
        ChatFlatListModel.build(
            nodes = conversation.messageNodes,
            assistant = assistant,
            loading = loadingJob != null || cloudTurn.showingReply,
            compressing = sessionActivity == SessionActivity.Compressing,
            collapsedBlockKeys = collapsedBlockKeys,
            cache = flatListCache,
        )
    }

    // 新会话发出第一条消息前，跟随抽屉当前选中的文件夹（#2133）
    val drawerVm: ChatDrawerVM = koinViewModel(viewModelStoreOwner = LocalContext.current as ComponentActivity)
    val selectedFolderId by drawerVm.selectedFolderId.collectAsStateWithLifecycle()
    // IM 模式没有抽屉，新会话不归入任何文件夹
    val imMode = navController.isImMode
    LaunchedEffect(selectedFolderId, imMode) {
        vm.updateDraftFolder(if (imMode) null else selectedFolderId)
    }

    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val softwareKeyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current

    // Handle back press when drawer is open
    // IM 模式不显示抽屉：从打开的抽屉进设置再开启 IM 模式时，恢复出的抽屉状态仍是打开的，不能拦截返回
    BackHandler(enabled = !imMode && drawerState.isOpen) {
        scope.launch {
            drawerState.close()
        }
    }

    // Clear input focus so popup transitions cannot reopen the keyboard.
    LaunchedEffect(drawerState.isOpen) {
        if (drawerState.isOpen) {
            focusManager.clearFocus(force = true)
            softwareKeyboardController?.hide()
        }
    }

    val windowAdaptiveInfo = currentWindowDpSize()
    val isBigScreen =
        windowAdaptiveInfo.width > windowAdaptiveInfo.height && windowAdaptiveInfo.width >= 1100.dp

    // 进入大屏（永久抽屉）模式时重置抽屉状态为关闭，
    // 避免从横屏旋转回竖屏后，模态抽屉残留为打开状态且无法关闭（#1304）
    LaunchedEffect(isBigScreen) {
        if (isBigScreen && drawerState.isOpen) {
            drawerState.close()
        }
    }

    val startVoiceMode = rememberVoiceModeStarter(vm, setting)

    val inputState = vm.inputState

    // 处理传入的 files 和 text 参数，和草稿的先后由 VM 决定
    LaunchedEffect(files, text) {
        vm.applyIncomingContent(files, text?.base64Decode())
    }

    // 进入会话时按从新到旧的顺序触发缺失受管附件的按需拉取；切走会话仅取消未开始排队项，放行正在下载项自然落盘
    val attachmentHydrationManager: AttachmentHydrationManager = koinInject()
    val appFilesDir = LocalContext.current.filesDir
    val managedAttachmentPaths = remember(conversation.messageNodes, appFilesDir) {
        val ordered = LinkedHashSet<String>()
        for (i in conversation.messageNodes.lastIndex downTo 0) {
            val parts = conversation.messageNodes[i].currentMessage.parts
            AttachmentPathNormalizer.extractManagedAttachmentPaths(parts, appFilesDir)
                .forEach(ordered::add)
        }
        ordered.toList()
    }
    LaunchedEffect(
        id,
        managedAttachmentPaths,
        setting.syncServerConfig.syncFiles,
        setting.syncServerConfig.isSyncEndpointConfigured,
    ) {
        attachmentHydrationManager.activateConversation(id, managedAttachmentPaths)
    }
    DisposableEffect(id) {
        onDispose {
            attachmentHydrationManager.deactivateConversation(id)
        }
    }

    val chatListState = rememberLazyListState()
    LaunchedEffect(nodeId, conversation.messageNodes.size, flatModel.items.size) {
        if (!vm.chatListInitialized && conversation.messageNodes.isNotEmpty()) {
            if (nodeId != null) {
                val targetIndex = flatModel.nodeFirstFlatIndex[nodeId]
                    ?: conversation.messageNodes.indexOfFirst { it.id == nodeId }
                if (targetIndex >= 0) {
                    chatListState.scrollToItem(targetIndex)
                }
            } else {
                chatListState.requestScrollToItem(flatModel.items.size + 5)
            }
            vm.chatListInitialized = true
        }
    }

    when {
        // IM 模式下聊天页是从 Home 推进来的二级页面，不带抽屉；宽屏时它在首页右侧，不需要返回按钮
        imMode -> {
            ChatPageContent(
                onStartVoiceMode = startVoiceMode,
                inputState = inputState,
                loadingJob = loadingJob,
                cloud = cloudTurn,
                sessionActivity = sessionActivity,
                processingStatus = processingStatus,
                setting = setting,
                conversation = conversation,
                flatModel = flatModel,
                savedReadingProgress = savedReadingProgress,
                drawerState = drawerState,
                navController = navController,
                vm = vm,
                chatListState = chatListState,
                assistant = assistant,
                currentChatModel = currentChatModel,
                bigScreen = isHomeTwoPane(),
                imMode = true,
                errors = errors,
                onDismissError = { vm.dismissError(it) },
                onClearAllErrors = { vm.clearAllErrors() },
            )
        }

        isBigScreen -> {
            PermanentNavigationDrawer(
                drawerContent = {
                    ChatDrawerContent(
                        navController = navController,
                        currentId = conversation.id,
                        vm = vm,
                        settings = setting
                    )
                }
            ) {
                ChatPageContent(
                    onStartVoiceMode = startVoiceMode,
                    inputState = inputState,
                    loadingJob = loadingJob,
                    cloud = cloudTurn,
                    sessionActivity = sessionActivity,
                    processingStatus = processingStatus,
                    setting = setting,
                    conversation = conversation,
                    flatModel = flatModel,
                    savedReadingProgress = savedReadingProgress,
                    drawerState = drawerState,
                    navController = navController,
                    vm = vm,
                    chatListState = chatListState,
                    assistant = assistant,
                    currentChatModel = currentChatModel,
                    bigScreen = true,
                    errors = errors,
                    onDismissError = { vm.dismissError(it) },
                    onClearAllErrors = { vm.clearAllErrors() },
                )
            }
        }

        else -> {
            // 抽屉完全关闭时不挂载会话列表分页查询与抽屉子树，仅在打开/拖拽/动画可见时按需挂载，
            // 且只传 conversation.id，彻底隔离流式输出对抽屉的无效重组。
            val drawerWidthPx = with(LocalDensity.current) { 300.dp.toPx() }
            val showDrawerContent by remember(drawerState, drawerWidthPx) {
                derivedStateOf {
                    drawerState.isOpen ||
                        drawerState.targetValue == DrawerValue.Open ||
                        drawerState.isAnimationRunning ||
                        (!drawerState.currentOffset.isNaN() && kotlin.math.abs(drawerState.currentOffset) < drawerWidthPx - 1f)
                }
            }
            ModalNavigationDrawer(
                drawerState = drawerState,
                drawerContent = {
                    if (showDrawerContent) {
                        ChatDrawerContent(
                            navController = navController,
                            currentId = conversation.id,
                            vm = vm,
                            settings = setting
                        )
                    } else {
                        ModalDrawerSheet(modifier = Modifier.width(300.dp)) {}
                    }
                }
            ) {
                ChatPageContent(
                    onStartVoiceMode = startVoiceMode,
                    inputState = inputState,
                    loadingJob = loadingJob,
                    cloud = cloudTurn,
                    sessionActivity = sessionActivity,
                    processingStatus = processingStatus,
                    setting = setting,
                    conversation = conversation,
                    flatModel = flatModel,
                    savedReadingProgress = savedReadingProgress,
                    drawerState = drawerState,
                    navController = navController,
                    vm = vm,
                    chatListState = chatListState,
                    assistant = assistant,
                    currentChatModel = currentChatModel,
                    bigScreen = false,
                    errors = errors,
                    onDismissError = { vm.dismissError(it) },
                    onClearAllErrors = { vm.clearAllErrors() },
                )
            }
            BackHandler(drawerState.isOpen) {
                scope.launch { drawerState.close() }
            }
        }
    }
}

@Composable
private fun ChatPageContent(
    onStartVoiceMode: () -> Unit,
    inputState: ChatInputState,
    loadingJob: Job?,
    cloud: CloudTurn,
    sessionActivity: SessionActivity?,
    processingStatus: String? = null,
    setting: Settings,
    bigScreen: Boolean,
    imMode: Boolean = false,
    conversation: Conversation,
    flatModel: ChatFlatListModel,
    savedReadingProgress: me.rerere.rikkahub.data.files.ChatReadingProgress?,
    drawerState: DrawerState,
    navController: Navigator,
    vm: ChatVM,
    chatListState: LazyListState,
    assistant: Assistant,
    currentChatModel: Model?,
    errors: List<ChatError>,
    onDismissError: (Uuid) -> Unit,
    onClearAllErrors: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val toaster = LocalToaster.current
    var chooseSend by remember { mutableStateOf(false) }
    var regenerate by remember { mutableStateOf<me.rerere.ai.ui.UIMessage?>(null) }
    var transfer by remember { mutableStateOf(false) }
    val cloudEnabled = setting.syncServerConfig.isSyncEndpointConfigured
    val workspaceRepository: WorkspaceRepository = koinInject()
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current

    var previewMode by rememberSaveable { mutableStateOf(false) }
    var userNavigationNonce by remember { mutableIntStateOf(0) }
    val hideBottomBarInMap = previewMode && setting.displaySetting.compactConversationMap

    LaunchedEffect(hideBottomBarInMap) {
        if (hideBottomBarInMap) {
            focusManager.clearFocus(force = true)
            keyboardController?.hide()
        }
    }
    val selectionState = rememberChatSelectionState()
    var showDeleteConfirm by remember { mutableStateOf(false) }
    val hazeState = rememberHazeState()
    var showFilesSheet by remember { mutableStateOf(false) }
    val attachmentPickerActions = rememberChatAttachmentPickerActions(
        inputState = inputState,
        setting = setting,
        onAttachmentAdded = { showFilesSheet = false },
    )
    val allowAudioVideoAttachments =
        currentChatModel?.findProvider(setting.providers) is ProviderSetting.Google

    val completionProviders = remember(assistant.workspaceId, conversation.workspaceCwd, workspaceRepository) {
        assistant.workspaceId?.let { workspaceId ->
            listOf(
                WorkspaceCompletionProvider(
                    workspaceId = workspaceId.toString(),
                    repository = workspaceRepository,
                    currentCwd = conversation.workspaceCwd,
                )
            )
        }.orEmpty()
    }

    val chatScrollAnchor = remember(setting.displaySetting.chatScrollMode) {
        ChatScrollAnchorState(followReply = setting.displaySetting.chatScrollMode == ChatScrollMode.FOLLOW_REPLY)
    }

    val cloudFollow = remember(chatListState, conversation.id) { CloudScrollFollow() }
    SideEffect {
        val follow = cloudFollow.onRender(
            jobId = cloud.jobId,
            showing = cloud.showingReply,
            model = flatModel,
            atBottom = !chatListState.canScrollForward,
            allowFollow = chatScrollAnchor.followReply && !chatListState.isScrollInProgress &&
                !previewMode && !selectionState.selecting,
        )
        if (follow) chatListState.requestScrollToItem(flatModel.items.size + 5)
    }

    fun sendCloud() {
        if (currentChatModel == null || !cloudEnabled || loadingJob != null || vm.cloud.busy || vm.messageQueue.value.items.isNotEmpty()) {
            toaster.show("请先配置同步服务、选择模型并等待当前任务结束", type = ToastType.Error)
            return
        }
        chatScrollAnchor.anchorNextUserMessage(conversation.messageNodes)
        vm.handleMessageSend(inputState.getContents(), inCloud = true)
        inputState.clearInput()
    }

    if (chooseSend) {
        AlertDialog(
            onDismissRequest = { chooseSend = false },
            title = { Text("发送这条消息") },
            text = { Text("云端接收后可离线。下一条仍由本机生成。") },
            confirmButton = { TextButton(onClick = {
                chooseSend = false
                sendCloud()
            }) { Text("云端执行") } },
            dismissButton = { TextButton(onClick = {
                chooseSend = false
                chatScrollAnchor.anchorNextUserMessage(conversation.messageNodes)
                vm.handleMessageSend(inputState.getContents(), answer = false)
                inputState.clearInput()
            }) { Text("仅发送") } },
        )
    }
    regenerate?.let { message ->
        AlertDialog(
            onDismissRequest = { regenerate = null },
            title = { Text("重新生成") },
            text = { Text("云端将使用当前会话的模型和已同步工具。已有回复会保留为分支。") },
            confirmButton = { TextButton(onClick = {
                regenerate = null
                vm.cloud.request("regenerate", message.id)
            }) { Text("云端生成") } },
            dismissButton = {
                Column {
                    if (message.role == me.rerere.ai.core.MessageRole.ASSISTANT) {
                        TextButton(onClick = {
                            regenerate = null
                            vm.cloud.request("continue", message.id)
                        }) { Text("保留原文并云端续写") }
                    }
                    TextButton(onClick = {
                        regenerate = null
                        vm.regenerateAtMessage(message)
                    }) { Text("本机生成") }
                }
            },
        )
    }
    if (transfer) {
        AlertDialog(
            onDismissRequest = { transfer = false },
            title = { Text("转到云端续写？") },
            text = { Text("将停止本机生成，保留已有内容并重新请求模型，可能额外计费。已执行的命令不会迁移，请先确认工具状态。") },
            confirmButton = { TextButton(onClick = {
                transfer = false
                val last = conversation.messageNodes.lastOrNull()?.currentMessage
                if (last?.getTools()?.any { !it.isExecuted } == true) {
                    toaster.show("请先等待工具执行完成", type = ToastType.Error)
                } else {
                    vm.cloud.request("continue", last?.id)
                }
            }) { Text("停止并续写") } },
            dismissButton = { TextButton(onClick = { transfer = false }) { Text("取消") } },
        )
    }
    if (cloud.status == "confirm") {
        AlertDialog(
            onDismissRequest = vm.cloud::dismiss,
            title = { Text("云端能力有差异") },
            text = { Text(cloud.warnings.joinToString("\n")) },
            confirmButton = { TextButton(onClick = vm.cloud::start) { Text("仍在云端执行") } },
            dismissButton = { TextButton(onClick = vm.cloud::dismiss) { Text("取消") } },
        )
    }

    // 列表滚到标题栏下面时才显示胶囊背景，空页面或在顶部时按钮直接浮在背景上
    // 概览页有自己的列表，切过去后跟着它判断
    val previewListState = rememberLazyListState()
    val listScrolledUnderTopBar by remember(chatListState, previewListState) {
        derivedStateOf {
            if (previewMode) previewListState.canScrollBackward else chatListState.canScrollBackward
        }
    }

    TTSAutoPlay(vm = vm, setting = setting, conversation = conversation)

    BackHandler(previewMode) {
        previewMode = false
    }

    Surface(
        color = MaterialTheme.colorScheme.background,
        modifier = Modifier.fillMaxSize()
    ) {
        AssistantBackground(
            setting = setting,
            modifier = if (setting.displaySetting.enableBlurEffect && !LocalPerformanceMode.current) Modifier.hazeSource(hazeState) else Modifier,
        )
        Scaffold(
            topBar = {
                TopBar(
                    settings = setting,
                    assistant = assistant,
                    chatModel = currentChatModel,
                    conversation = conversation,
                    bigScreen = bigScreen,
                    drawerState = drawerState,
                    onBack = if (imMode && !bigScreen) navController::popBackStack else null,
                    hazeState = hazeState,
                    showCapsuleBackground = listScrolledUnderTopBar,
                    onNewChat = {
                        navigateToChatPage(navController)
                    },
                    onShowOverview = {
                        selectionState.selecting = false
                        previewMode = true
                    },
                    onExport = {
                        // 跟消息上的分享一样进入多选，默认全选，用户可以再挑
                        previewMode = false
                        selectionState.start(conversation.messageNodes.map { it.id })
                    },
                    onDelete = {
                        showDeleteConfirm = true
                    },
                    onUpdateTitle = {
                        vm.updateTitle(it)
                    }
                )
            },
            bottomBar = {
                // 消息地图紧凑模式下彻底隐藏底部输入栏及其展开按钮，最大化释放小屏可视空间
                if (!hideBottomBarInMap) {
                    val messageQueue by vm.messageQueue.collectAsStateWithLifecycle()
                    val voiceState by vm.voiceSession.state.collectAsStateWithLifecycle()
                    val backgroundTasks by vm.backgroundTasks.collectAsStateWithLifecycle()
                    var showBackgroundTasks by remember { mutableStateOf(false) }
                    if (showBackgroundTasks) {
                        BackgroundTasksSheet(
                            tasks = backgroundTasks,
                            onStop = vm::stopBackgroundTask,
                            onDismiss = { showBackgroundTasks = false },
                        )
                    }
                    val currentStudyRef by vm.pendingStudyRef.collectAsStateWithLifecycle()
                    Column(modifier = Modifier.fillMaxWidth()) {
                        if (currentStudyRef != null) {
                            val ref = currentStudyRef!!
                            Surface(
                                // 点击卡片主体跳回原资料位置并保留当前草稿与待发送引用，方便核对后继续提问
                                onClick = {
                                    navController.navigate(
                                        Screen.StudyDetail(
                                            packId = ref.packId,
                                            nodeId = ref.nodeId,
                                            highlightBlockId = ref.blockId.ifBlank { null },
                                            quoteText = ref.quoteText.ifBlank { null },
                                            fromChat = true,
                                        )
                                    )
                                },
                                shape = MaterialTheme.shapes.medium,
                                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.9f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 4.dp),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(
                                        imageVector = HugeIcons.Bookshelf01,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(
                                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Text(
                                                text = "引用资料：${ref.titlePath.ifBlank { "阶段资料" }}",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f, fill = false),
                                            )
                                            Icon(
                                                imageVector = HugeIcons.ArrowRight01,
                                                contentDescription = "点击跳回原资料",
                                                modifier = Modifier.size(13.dp),
                                                tint = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.72f),
                                            )
                                        }
                                        if (ref.quoteText.isNotBlank()) {
                                            Text(
                                                text = ref.quoteText,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f),
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        if (!ref.attachedAssetLocalPath.isNullOrBlank()) {
                                            Text(
                                                text = "已附带对应示意图",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.primary,
                                            )
                                        }
                                    }
                                    TextButton(
                                        onClick = {
                                            if (currentChatModel == null) {
                                                toaster.show("请先选择模型", type = ToastType.Error)
                                            } else {
                                                chatScrollAnchor.anchorNextUserMessage(conversation.messageNodes)
                                                val prompt = if (ref.quoteText.isNotBlank()) {
                                                    "请详细解释我引用的这部分内容，讲清前置原因、原始公式与容易出错的地方。"
                                                } else {
                                                    "请进一步拆解这个版块的核心内容与常见易错点。"
                                                }
                                                // 示意图统一在 ChatVM.handleMessageSend 中复制为托管附件（标准 file:// URI），避免 File.toURI() 前缀不兼容
                                                vm.handleMessageSend(listOf(UIMessagePart.Text(prompt)))
                                            }
                                        },
                                    ) {
                                        Text("直接解释")
                                    }
                                    IconButton(
                                        onClick = { vm.clearPendingStudyRef() },
                                        modifier = Modifier.size(28.dp),
                                    ) {
                                        Icon(
                                            imageVector = HugeIcons.Cancel01,
                                            contentDescription = "移除资料引用",
                                            modifier = Modifier.size(16.dp),
                                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                        )
                                    }
                                }
                            }
                        }
                        if (cloud.showingReply || cloud.status == "preparing" || cloud.error.isNotBlank()) {
                            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.secondaryContainer) {
                                Row(
                                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                                ) {
                                    Text(
                                        when {
                                            cloud.syncError.isNotBlank() -> cloud.syncError
                                            cloud.awaitingSync -> "正在同步最终回复"
                                            cloud.error.isNotBlank() -> cloud.error
                                            cloud.status == "preparing" -> "正在同步，请等云端确认"
                                            cloud.status == "waiting" -> "云端等待工具确认"
                                            else -> "云端执行中，可离线"
                                        },
                                        modifier = Modifier.weight(1f),
                                        style = MaterialTheme.typography.labelLarge,
                                        maxLines = 4,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (cloud.active) {
                                        TextButton(onClick = { vm.cloud.action(true) }) { Text("停止") }
                                    } else if (cloud.syncError.isNotBlank()) {
                                        TextButton(onClick = vm.cloud::retrySync) { Text("重试同步") }
                                        TextButton(onClick = vm.cloud::dismiss) { Text("关闭") }
                                    } else if (!cloud.awaitingSync && cloud.status != "preparing") {
                                        if (cloud.status == "uncertain") {
                                            TextButton(onClick = vm.cloud::start) { Text("重试") }
                                        }
                                        TextButton(onClick = vm.cloud::dismiss) { Text("关闭") }
                                    }
                                }
                            }
                        } else if (loadingJob != null && cloudEnabled && sessionActivity == SessionActivity.Generating) {
                            TextButton(onClick = { transfer = true }) { Text("转到云端续写") }
                        }
                        ChatInput(
                        onStartVoiceMode = onStartVoiceMode,
                        voiceState = voiceState,
                        onStopVoiceMode = vm.voiceSession::stop,
                        state = inputState,
                        messageQueue = messageQueue,
                        onRemoveQueuedMessage = vm::removeQueuedMessage,
                        onBeginEditQueuedMessage = vm::beginEditQueuedMessage,
                        onFinishEditQueuedMessage = vm::finishEditQueuedMessage,
                        onResumeMessageQueue = vm::resumeMessageQueue,
                        runningBackgroundTasks = backgroundTasks.count { it.status == BackgroundShellStatus.RUNNING },
                        onShowBackgroundTasks = { showBackgroundTasks = true },
                        loading = loadingJob != null,
                        settings = setting,
                        assistant = assistant,
                        chatModel = currentChatModel,
                        hazeState = hazeState,
                        completionProviders = completionProviders,
                        onCancelClick = {
                            vm.stopGeneration()
                        },
                        onSendClick = {
                            if (vm.cloud.busy) {
                                toaster.show("请先停止或等待云端任务完成", type = ToastType.Error)
                                return@ChatInput
                            }
                            if (currentChatModel == null) {
                                toaster.show("请先选择模型", type = ToastType.Error)
                                return@ChatInput
                            }
                            if (inputState.isEditing()) {
                                vm.handleMessageEdit(
                                    parts = inputState.getContents(),
                                    messageId = inputState.editingMessage!!,
                                )
                            } else {
                                chatScrollAnchor.anchorNextUserMessage(conversation.messageNodes)
                                vm.handleMessageSend(inputState.getContents())
                            }
                            inputState.clearInput()
                        },
                        onLongSendClick = {
                            if (vm.cloud.busy) {
                                toaster.show("请先停止或等待云端任务完成", type = ToastType.Error)
                            } else if (inputState.isEditing()) {
                                vm.handleMessageEdit(parts = inputState.getContents(), messageId = inputState.editingMessage!!)
                                inputState.clearInput()
                            } else {
                                chooseSend = true
                            }
                        },
                        onUpdateChatModel = vm::setChatModel,
                        onUpdateAssistant = vm::updateAssistant,
                        onMoreClick = {
                            showFilesSheet = true
                        },
                    )
                    }
                }
            },
            containerColor = Color.Transparent,
        ) { innerPadding ->
            val studyQaLinksMap by vm.studyQaLinksByMessageId.collectAsStateWithLifecycle()
            val studyQaLinksByNodeMap by vm.studyQaLinksByNodeId.collectAsStateWithLifecycle()
            ChatList(
                innerPadding = innerPadding,
                conversation = conversation,
                flatModel = flatModel,
                state = chatListState,
                previewListState = previewListState,
                selectionState = selectionState,
                scrollAnchor = chatScrollAnchor,
                loading = loadingJob != null || cloud.showingReply,
                compressing = sessionActivity == SessionActivity.Compressing,
                processingStatus = processingStatus,
                previewMode = previewMode,
                onPreviewModeChange = { previewMode = it },
                settings = setting,
                hazeState = hazeState,
                errors = errors,
                savedReadingProgress = savedReadingProgress,
                resumeBannerDismissed = vm.resumeBannerDismissed,
                userNavigationNonce = userNavigationNonce,
                studyQaLinksByMessageId = studyQaLinksMap,
                studyQaLinksByNodeId = studyQaLinksByNodeMap,
                onReadingProgressChange = vm::updateReadingProgress,
                onDismissResumeBanner = vm::dismissResumeBanner,
                onToggleBlockCollapse = vm::toggleBlockCollapsed,
                onDismissError = onDismissError,
                onClearAllErrors = onClearAllErrors,
                onRegenerate = {
                    if (!vm.cloud.busy) {
                        chatScrollAnchor.anchorTurnOf(conversation.messageNodes, it.id)
                        if (cloudEnabled && it.id == conversation.messageNodes.lastOrNull()?.currentMessage?.id) {
                            regenerate = it
                        } else {
                            vm.regenerateAtMessage(it)
                        }
                    }
                },
                onEdit = {
                    inputState.editingMessage = it.id
                    inputState.setContents(it.parts)
                },
                onForkMessage = {
                    scope.launch {
                        val fork = vm.forkMessage(message = it)
                        navigateToChatPage(navController, chatId = fork.id)
                    }
                },
                onDelete = {
                    if (loadingJob != null || vm.cloud.busy) {
                        vm.showDeleteBlockedWhileGeneratingError()
                    } else {
                        vm.deleteMessage(it)
                    }
                },
                onUpdateMessage = { newNode ->
                    if (!vm.cloud.busy) vm.selectMessageNode(newNode.id, newNode.selectIndex)
                },
                onClickSuggestion = { suggestion ->
                    inputState.exitEditing()
                    inputState.setMessageText(suggestion)
                },
                onTranslate = { message, locale ->
                    vm.translateMessage(message, locale)
                },
                onClearTranslation = { message ->
                    vm.clearTranslationField(message.id)
                },
                onJumpToMessage = { flatIndex ->
                    previewMode = false
                    userNavigationNonce++
                    vm.dismissResumeBanner()
                    scope.launch {
                        chatListState.requestScrollToItem(flatIndex)
                    }
                },
                onToolApproval = { toolCallId, approved, reason ->
                    vm.handleToolApproval(toolCallId, approved, reason)
                },
                onToolAnswer = { toolCallId, answer ->
                    vm.handleToolAnswer(toolCallId, answer)
                },
                onToggleFavorite = { node ->
                    vm.toggleMessageFavorite(node)
                },
                onConversationSystemPromptChange = { newPrompt ->
                    vm.updateConversationSystemPrompt(newPrompt)
                },
            )
        }

        RikkaConfirmDialog(
            show = showDeleteConfirm,
            title = stringResource(R.string.confirm_delete),
            confirmText = stringResource(R.string.delete),
            dismissText = stringResource(R.string.cancel),
            onConfirm = {
                showDeleteConfirm = false
                scope.launch {
                    vm.deleteConversation(conversation).join()
                    // IM 模式删完回到会话列表，经典模式开一个新会话
                    if (imMode) navController.popBackStack() else navigateToChatPage(navController)
                }
            },
            onDismiss = { showDeleteConfirm = false },
            text = { Text(stringResource(R.string.chat_page_delete_conversation_confirm)) },
        )

        if (showFilesSheet) {
            ChatFilesPickerSheet(
                inputState = inputState,
                setting = setting,
                conversation = conversation,
                assistant = assistant,
                chatModel = currentChatModel,
                vm = vm,
                attachmentPickerActions = attachmentPickerActions,
                onStartVoiceMode = onStartVoiceMode,
                onDismiss = { showFilesSheet = false },
            )
        }
    }
}

@Composable
private fun ChatFilesPickerSheet(
    inputState: ChatInputState,
    setting: Settings,
    conversation: Conversation,
    assistant: Assistant,
    chatModel: Model?,
    vm: ChatVM,
    attachmentPickerActions: ChatAttachmentPickerActions,
    onStartVoiceMode: () -> Unit,
    onDismiss: () -> Unit,
) {
    val voiceState by vm.voiceSession.state.collectAsStateWithLifecycle()
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    var showCompressDialog by remember { mutableStateOf(false) }

    fun dismissAll() {
        showCompressDialog = false
        onDismiss()
    }

    val filesSheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)
    )
    ModalBottomSheet(
        sheetState = filesSheetState,
        onDismissRequest = { dismissAll() },
    ) {
        FilesPicker(
            conversation = conversation,
            state = inputState,
            assistant = assistant,
            chatModel = chatModel,
            mcpManager = vm.mcpManager,
            onCompressContext = vm::handleCompressContext,
            onUpdateAssistant = vm::updateAssistant,
            onUpdateWorkspaceCwd = vm::updateWorkspaceCwd,
            onUpdateSearchMode = { mode ->
                vm.updateSearch(
                    enableWebSearch = mode == SearchMode.LOCAL,
                    builtInSearch = mode == SearchMode.BUILT_IN,
                )
            },
            onUpdateSearchService = { index ->
                vm.updateSettings { it.copy(searchServiceSelected = index) }
            },
            showCompressDialog = showCompressDialog,
            onShowCompressDialogChange = { showCompressDialog = it },
            onDismiss = { dismissAll() },
            onTakePic = attachmentPickerActions.onTakePicture,
            onPickImage = attachmentPickerActions.onPickImage,
            onPickVideo = attachmentPickerActions.onPickVideo,
            onPickAudio = attachmentPickerActions.onPickAudio,
            onPickFile = attachmentPickerActions.onPickFile,
            onSketch = attachmentPickerActions.onSketch,
            onStartVoiceMode = if (
                setting.getSelectedASRProvider()?.supportsServerVadVoiceMode == true &&
                voiceState.phase == VoicePhase.Off
            ) {
                {
                    dismissAll()
                    focusManager.clearFocus(force = true)
                    keyboardController?.hide()
                    onStartVoiceMode()
                }
            } else null,
        )
    }
}

@Composable
private fun TopBar(
    settings: Settings,
    assistant: Assistant,
    chatModel: Model?,
    conversation: Conversation,
    drawerState: DrawerState,
    bigScreen: Boolean,
    onBack: (() -> Unit)?,
    hazeState: HazeState,
    showCapsuleBackground: Boolean,
    onNewChat: () -> Unit,
    onShowOverview: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
    onUpdateTitle: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    val toaster = LocalToaster.current
    val titleState = useEditState<String> {
        onUpdateTitle(it)
    }

    TopAppBar(
        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
        navigationIcon = {
            if (onBack != null) {
                ChatTopBarCapsule(
                    hazeState = hazeState,
                    displaySetting = settings.displaySetting,
                    showBackground = showCapsuleBackground,
                    modifier = Modifier.padding(start = 8.dp, end = 4.dp),
                ) {
                    IconButton(onClick = onBack) {
                        Icon(HugeIcons.ArrowLeft01, stringResource(R.string.back))
                    }
                }
            } else if (!bigScreen) {
                ChatTopBarCapsule(
                    hazeState = hazeState,
                    displaySetting = settings.displaySetting,
                    showBackground = showCapsuleBackground,
                    modifier = Modifier.padding(start = 8.dp, end = 4.dp),
                ) {
                    IconButton(
                        onClick = {
                            scope.launch { drawerState.open() }
                        }
                    ) {
                        Icon(HugeIcons.Menu03, stringResource(R.string.chat_page_open_conversation_list))
                    }
                }
            }
        },
        title = {
            val editTitleWarning = stringResource(R.string.chat_page_edit_title_warning)
            Surface(
                onClick = {
                    if (conversation.messageNodes.isNotEmpty()) {
                        titleState.open(conversation.title)
                    } else {
                        toaster.show(editTitleWarning, type = ToastType.Warning)
                    }
                },
                color = Color.Transparent,
            ) {
                Column {
                    val provider = chatModel?.findProvider(providers = settings.providers, checkOverwrite = false)
                    Text(
                        text = conversation.title.ifBlank { stringResource(R.string.chat_page_new_chat) },
                        maxLines = 1,
                        style = MaterialTheme.typography.bodyMedium,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (chatModel != null && provider != null) {
                        Text(
                            text = "${assistant.name.ifBlank { stringResource(R.string.assistant_page_default_assistant) }} / ${chatModel.displayName} (${provider.name})",
                            overflow = TextOverflow.Ellipsis,
                            maxLines = 1,
                            color = LocalContentColor.current.copy(0.65f),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 8.sp,
                            )
                        )
                    }
                }
            }
        },
        actions = {
            ChatTopBarCapsule(
                hazeState = hazeState,
                displaySetting = settings.displaySetting,
                showBackground = showCapsuleBackground,
                modifier = Modifier.padding(start = 4.dp, end = 8.dp),
            ) {
                SyncStatusIndicator(syncConfig = settings.syncServerConfig)
                IconButton(
                    onClick = {
                        onNewChat()
                    }
                ) {
                    Icon(HugeIcons.MessageAdd01, stringResource(R.string.chat_page_new_conversation))
                }
                ChatPageMenu(
                    enabled = conversation.messageNodes.isNotEmpty(),
                    onShowOverview = onShowOverview,
                    onExport = onExport,
                    onDelete = onDelete,
                )
            }
        },
    )
    titleState.EditStateContent { title, onUpdate ->
        AlertDialog(
            onDismissRequest = {
                titleState.dismiss()
            },
            title = {
                Text(stringResource(R.string.chat_page_edit_title))
            },
            text = {
                OutlinedTextField(
                    value = title,
                    onValueChange = onUpdate,
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        titleState.confirm()
                    }
                ) {
                    Text(stringResource(R.string.chat_page_save))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        titleState.dismiss()
                    }
                ) {
                    Text(stringResource(R.string.chat_page_cancel))
                }
            }
        )
    }
}

// 顶栏右侧的会话菜单；空对话没有内容可概览、导出或删除，菜单项全部置灰
@Composable
private fun ChatPageMenu(
    enabled: Boolean,
    onShowOverview: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }

    @Composable
    fun MenuItem(
        text: String,
        icon: ImageVector,
        index: Int,
        count: Int,
        destructive: Boolean = false,
        onClick: () -> Unit,
    ) {
        DropdownMenuItem(
            text = { Text(text) },
            onClick = {
                expanded = false
                onClick()
            },
            shape = MenuDefaults.itemShape(index = index, count = count).shape,
            leadingIcon = { Icon(icon, contentDescription = null) },
            enabled = enabled,
            colors = if (destructive) {
                val errorColor = MaterialTheme.colorScheme.error
                MenuDefaults.itemColors(textColor = errorColor, leadingIconColor = errorColor)
            } else {
                MenuDefaults.itemColors()
            },
        )
    }

    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(HugeIcons.MoreVertical, stringResource(R.string.more_options))
        }
        DropdownMenuPopup(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            DropdownMenuGroup(shapes = MenuDefaults.groupShape(index = 0, count = 2)) {
                MenuItem(
                    text = stringResource(R.string.chat_page_conversation_map),
                    icon = HugeIcons.LeftToRightListBullet,
                    index = 0,
                    count = 2,
                    onClick = onShowOverview,
                )
                MenuItem(
                    text = stringResource(R.string.export_title),
                    icon = HugeIcons.Share04,
                    index = 1,
                    count = 2,
                    onClick = onExport,
                )
            }
            Spacer(Modifier.height(MenuDefaults.GroupSpacing))
            DropdownMenuGroup(shapes = MenuDefaults.groupShape(index = 1, count = 2)) {
                MenuItem(
                    text = stringResource(R.string.delete),
                    icon = HugeIcons.Delete01,
                    index = 0,
                    count = 1,
                    destructive = true,
                    onClick = onDelete,
                )
            }
        }
    }
}
