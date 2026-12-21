package me.rerere.rikkahub.ui.components.message

import android.content.ClipData
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.ai.provider.Model
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.isEmptyUIMessage
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.Copy01
import me.rerere.hugeicons.stroke.Tick01
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.ui.components.richtext.MarkdownBlock
import me.rerere.rikkahub.ui.components.richtext.SelectableContent
import me.rerere.rikkahub.ui.components.richtext.buildMarkdownPreviewHtml
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.context.LocalWorkspaceId
import me.rerere.rikkahub.ui.theme.LocalChatFontFamily
import me.rerere.rikkahub.ui.theme.rememberChatFontFamily
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.rikkahub.utils.openUrl
import me.rerere.ui.webview.WebViewContentCache
import java.util.Locale

@Composable
private fun rememberMessageTextStyle() = LocalSettings.current.displaySetting.let { displaySetting ->
    val chatFontFamily = LocalChatFontFamily.current ?: rememberChatFontFamily(displaySetting)
    LocalTextStyle.current.copy(
        fontSize = LocalTextStyle.current.fontSize * displaySetting.fontSizeRatio,
        lineHeight = LocalTextStyle.current.lineHeight * displaySetting.fontSizeRatio,
        fontFamily = chatFontFamily,
    )
}

@Composable
private fun rememberCitationClickHandler(parts: List<UIMessagePart>): (String) -> Unit {
    val context = LocalContext.current
    val partsState by rememberUpdatedState(parts)
    return remember {
        handler@{ citationId ->
            partsState.forEach { part ->
                if (part is UIMessagePart.Tool && part.toolName == "search_web" && part.isExecuted) {
                    val outputText = part.output.filterIsInstance<UIMessagePart.Text>().joinToString("\n") { it.text }
                    val items = runCatching {
                        JsonInstant.parseToJsonElement(outputText).jsonObject["items"]?.jsonArray
                    }.getOrNull() ?: return@forEach
                    items.forEach { item ->
                        val id = item.jsonObject["id"]?.jsonPrimitive?.content ?: return@forEach
                        val url = item.jsonObject["url"]?.jsonPrimitive?.content ?: return@forEach
                        if (citationId == id) {
                            context.openUrl(url)
                            return@handler
                        }
                    }
                }
            }
        }
    }
}

/**
 * 分块助手消息的头部项：展示头像与首个分块之前的思考链/工具调用等部件。
 */
@Composable
fun ChatMessageChunkedHeader(
    message: UIMessage,
    preParts: List<MessagePartBlock>,
    model: Model?,
    assistant: Assistant?,
    loading: Boolean,
    onToolApproval: ((toolCallId: String, approved: Boolean, reason: String) -> Unit)? = null,
    onToolAnswer: ((toolCallId: String, answer: String) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val displaySetting = LocalSettings.current.displaySetting
    val textStyle = rememberMessageTextStyle()
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (!message.parts.isEmptyUIMessage()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                ChatMessageAssistantAvatar(
                    message = message,
                    model = model,
                    assistant = assistant,
                    loading = loading,
                    modifier = Modifier.weight(1f),
                )
                ChatMessageUserAvatar(
                    message = message,
                    avatar = displaySetting.userAvatar,
                    nickname = displaySetting.userNickname,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        if (preParts.isNotEmpty()) {
            CompositionLocalProvider(
                LocalTextStyle provides textStyle,
                LocalWorkspaceId provides assistant?.workspaceId?.toString(),
            ) {
                MessagePartsBlock(
                    assistant = assistant,
                    role = message.role,
                    model = model,
                    parts = message.parts,
                    annotations = emptyList(),
                    loading = loading,
                    groupedPartsOverride = preParts,
                    showAnnotations = false,
                    onToolApproval = onToolApproval,
                    onToolAnswer = onToolAnswer,
                )
            }
        }
    }
}

/**
 * 分块助手消息中间穿插的非分块部件（如图片、文件、图表、后续思考链）。
 */
@Composable
fun ChatMessageChunkedInlinePart(
    message: UIMessage,
    partBlock: MessagePartBlock,
    model: Model?,
    assistant: Assistant?,
    loading: Boolean,
    onToolApproval: ((toolCallId: String, approved: Boolean, reason: String) -> Unit)? = null,
    onToolAnswer: ((toolCallId: String, answer: String) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val textStyle = rememberMessageTextStyle()
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.Start,
    ) {
        CompositionLocalProvider(
            LocalTextStyle provides textStyle,
            LocalWorkspaceId provides assistant?.workspaceId?.toString(),
        ) {
            MessagePartsBlock(
                assistant = assistant,
                role = message.role,
                model = model,
                parts = message.parts,
                annotations = emptyList(),
                loading = loading,
                groupedPartsOverride = listOf(partBlock),
                showAnnotations = false,
                onToolApproval = onToolApproval,
                onToolAnswer = onToolAnswer,
            )
        }
    }
}

/**
 * 逻辑消息块的一个懒加载切片。
 * - 首片顶部附带 MD3 Expressive 轻量标题头（序号徽标 + 块标题 + 复制本块 + 折叠/展开）；
 * - 气泡模式与非气泡模式均自动衔接同一逻辑块的多个切片。
 */
@Composable
fun ChatMessageBlockSliceCard(
    message: UIMessage,
    assistant: Assistant?,
    block: ParsedMessageBlock,
    globalBlockIndex: Int,
    totalBlocksInMessage: Int,
    sliceIndex: Int,
    totalSlicesInBlock: Int,
    sliceContent: String,
    isCollapsed: Boolean,
    isStreamingSlice: Boolean,
    onToggleCollapse: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val displaySetting = LocalSettings.current.displaySetting
    val textStyle = rememberMessageTextStyle()
    val handleClickCitation = rememberCitationClickHandler(message.parts)
    val showBubble = displaySetting.showAssistantBubble
    val isFirstSlice = sliceIndex == 0
    val isLastSlice = isCollapsed || sliceIndex == totalSlicesInBlock - 1

    val containerShape = when {
        isFirstSlice && isLastSlice -> RoundedCornerShape(18.dp)
        isFirstSlice -> RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 4.dp, bottomEnd = 4.dp)
        isLastSlice -> RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp, bottomStart = 18.dp, bottomEnd = 18.dp)
        else -> RoundedCornerShape(4.dp)
    }

    val bubbleColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = displaySetting.bubbleOpacity)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(if (showBubble) 0.dp else 6.dp),
    ) {
        if (isFirstSlice) {
            val chatFontFamily = LocalChatFontFamily.current ?: rememberChatFontFamily(displaySetting)
            MessageBlockHeaderBar(
                index = globalBlockIndex,
                totalCount = totalBlocksInMessage,
                title = block.title,
                copyContent = block.rawContent,
                isCollapsed = isCollapsed,
                attachedToBubble = showBubble && !isCollapsed && sliceContent.isNotBlank(),
                bubbleAlpha = displaySetting.bubbleOpacity,
                titleFontSizeRatio = displaySetting.messageBlockTitleFontSizeRatio,
                chatFontFamily = chatFontFamily,
                onToggleCollapse = onToggleCollapse,
            )
        }

        if (!isCollapsed && sliceContent.isNotBlank()) {
            CompositionLocalProvider(
                LocalTextStyle provides textStyle,
                LocalWorkspaceId provides assistant?.workspaceId?.toString(),
            ) {
                SelectableContent {
                    if (showBubble) {
                        val contentShape = if (isFirstSlice) {
                            RoundedCornerShape(
                                topStart = 0.dp,
                                topEnd = 0.dp,
                                bottomStart = if (isLastSlice) 18.dp else 4.dp,
                                bottomEnd = if (isLastSlice) 18.dp else 4.dp,
                            )
                        } else {
                            containerShape
                        }
                        val contentColor = contentColorFor(bubbleColor)
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clipDrawing(contentShape)
                                .background(bubbleColor)
                                .padding(
                                    start = 10.dp,
                                    end = 10.dp,
                                    top = if (isFirstSlice) 8.dp else 4.dp,
                                    bottom = if (isLastSlice) 10.dp else 4.dp,
                                ),
                        ) {
                            CompositionLocalProvider(LocalContentColor provides contentColor) {
                                MarkdownBlock(
                                    content = sliceContent,
                                    streaming = isStreamingSlice,
                                    onClickCitation = handleClickCitation,
                                )
                            }
                        }
                    } else {
                        MarkdownBlock(
                            content = sliceContent,
                            streaming = isStreamingSlice,
                            onClickCitation = handleClickCitation,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MessageBlockHeaderBar(
    index: Int,
    totalCount: Int,
    title: String,
    copyContent: String,
    isCollapsed: Boolean,
    attachedToBubble: Boolean,
    bubbleAlpha: Float,
    titleFontSizeRatio: Float,
    chatFontFamily: FontFamily,
    onToggleCollapse: () -> Unit,
) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1500L)
            copied = false
        }
    }
    val arrowRotation by animateFloatAsState(
        targetValue = if (isCollapsed) -90f else 0f,
        label = "MessageBlockArrowRotation",
    )
    val colors = MaterialTheme.colorScheme
    val clampedRatio = titleFontSizeRatio.coerceIn(0.5f, 2.0f)
    val baseTitleStyle = MaterialTheme.typography.titleSmallEmphasized
    val titleStyle = baseTitleStyle.copy(
        fontSize = baseTitleStyle.fontSize * clampedRatio,
        lineHeight = baseTitleStyle.lineHeight * clampedRatio,
        fontFamily = chatFontFamily,
    )
    val shape = if (attachedToBubble) {
        RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 0.dp, bottomEnd = 0.dp)
    } else {
        RoundedCornerShape(14.dp)
    }
    val containerColor = if (attachedToBubble) {
        colors.surfaceContainerHighest.copy(alpha = bubbleAlpha)
    } else {
        colors.surfaceContainerHigh.copy(alpha = bubbleAlpha.coerceAtLeast(0.85f))
    }

    Surface(
        onClick = onToggleCollapse,
        shape = shape,
        color = containerColor,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // 序号徽标保持固定尺寸，不随标题字号放大挤占横向空间
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(colors.secondaryContainer)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(
                    text = "${index + 1}/$totalCount",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSecondaryContainer,
                    maxLines = 1,
                )
            }
            if (title.contains("\\(") || title.contains('$')) {
                MarkdownBlock(content = title, style = titleStyle.copy(color = colors.onSurface), modifier = Modifier.weight(1f))
            } else {
                Text(text = title, style = titleStyle, color = colors.onSurface, modifier = Modifier.weight(1f))
            }
            if (copyContent.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable {
                            scope.launch {
                                clipboard.setClipEntry(
                                    ClipEntry(ClipData.newPlainText(title, copyContent))
                                )
                                copied = true
                            }
                        }
                        .padding(4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (copied) HugeIcons.Tick01 else HugeIcons.Copy01,
                        contentDescription = "复制本块",
                        modifier = Modifier.size(15.dp),
                        tint = if (copied) colors.primary else colors.onSurfaceVariant,
                    )
                }
            }
            Icon(
                imageVector = HugeIcons.ArrowDown01,
                contentDescription = if (isCollapsed) "展开" else "折叠",
                modifier = Modifier
                    .size(16.dp)
                    .rotate(arrowRotation),
                tint = colors.onSurfaceVariant,
            )
        }
    }
}

/**
 * 分块助手消息的尾部项：完整保留引用角标、翻译、操作按钮、已编辑文件、Nerd 行与操作弹窗。
 */
@Composable
fun ChatMessageChunkedFooter(
    node: MessageNode,
    message: UIMessage,
    model: Model?,
    assistant: Assistant?,
    loading: Boolean,
    lastMessage: Boolean,
    isFavorite: Boolean,
    onFork: () -> Unit,
    onRegenerate: () -> Unit,
    onEdit: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
    onUpdate: (MessageNode) -> Unit,
    onToggleFavorite: (() -> Unit)? = null,
    onTranslate: ((UIMessage, Locale) -> Unit)? = null,
    onClearTranslation: (UIMessage) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val textStyle = rememberMessageTextStyle()
    var showActionsSheet by remember { mutableStateOf(false) }
    var showSelectCopySheet by remember { mutableStateOf(false) }
    val navController = LocalNavController.current
    val context = LocalContext.current
    val colorScheme = MaterialTheme.colorScheme

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (message.annotations.isNotEmpty()) {
            ChatMessageCitations(annotations = message.annotations)
        }

        message.translation?.let { translation ->
            CompositionLocalProvider(LocalTextStyle provides textStyle) {
                CollapsibleTranslationText(
                    content = translation,
                    onClickCitation = {},
                )
            }
        }

        val showActions = if (lastMessage) {
            !loading
        } else {
            message.parts.isEmptyUIMessage().not()
        }

        val motionScheme = MaterialTheme.motionScheme
        AnimatedVisibility(
            visible = showActions,
            enter = slideInVertically(motionScheme.defaultSpatialSpec()) { it / 2 } +
                fadeIn(motionScheme.defaultEffectsSpec()),
            exit = slideOutVertically(motionScheme.fastSpatialSpec()) { it / 2 } +
                fadeOut(motionScheme.fastEffectsSpec()),
        ) {
            Column(modifier = Modifier.animateContentSize()) {
                ChatMessageActionButtons(
                    message = message,
                    onRegenerate = onRegenerate,
                    node = node,
                    onUpdate = onUpdate,
                    onOpenActionSheet = { showActionsSheet = true },
                    onTranslate = onTranslate,
                    onClearTranslation = onClearTranslation,
                )
            }
        }

        EditedFilesList(
            parts = message.parts,
            assistant = assistant,
        )

        ProvideTextStyle(textStyle) {
            ChatMessageNerdLine(message = message)
        }
    }

    if (showActionsSheet) {
        ChatMessageActionsSheet(
            message = message,
            onEdit = onEdit,
            onDelete = onDelete,
            onShare = onShare,
            onFork = onFork,
            model = model,
            onSelectAndCopy = { showSelectCopySheet = true },
            isFavorite = isFavorite,
            onToggleFavorite = onToggleFavorite,
            onWebViewPreview = {
                val textContent = message.parts
                    .filterIsInstance<UIMessagePart.Text>()
                    .joinToString("\n\n") { it.text }
                    .trim()
                if (textContent.isNotBlank()) {
                    val htmlContent = buildMarkdownPreviewHtml(
                        context = context,
                        markdown = textContent,
                        colorScheme = colorScheme,
                    )
                    val contentId = WebViewContentCache.store(context.cacheDir, htmlContent)
                    navController.navigate(Screen.WebView(contentId = contentId))
                }
            },
            onDismissRequest = { showActionsSheet = false },
        )
    }

    if (showSelectCopySheet) {
        ChatMessageCopySheet(
            message = message,
            onDismissRequest = { showSelectCopySheet = false },
        )
    }
}
