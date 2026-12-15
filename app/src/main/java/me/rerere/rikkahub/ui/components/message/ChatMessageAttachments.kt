package me.rerere.rikkahub.ui.components.message

import android.content.Context
import android.content.Intent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.util.lerp
import androidx.core.content.FileProvider
import androidx.core.net.toFile
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Refresh01
import me.rerere.rikkahub.data.sync.engine.AttachmentHydrationManager
import me.rerere.rikkahub.data.sync.engine.AttachmentHydrationState
import me.rerere.rikkahub.data.sync.v2.AttachmentPathNormalizer
import me.rerere.rikkahub.ui.context.LocalAttachmentHydrationManager

internal enum class ManagedAttachmentVisualStatus {
    READY,
    LOADING,
    RETRYABLE_ERROR,
    TAP_TO_LOAD,
}

internal data class ManagedAttachmentUiState(
    val status: ManagedAttachmentVisualStatus,
    val managedRelPath: String?,
    val hydrationManager: AttachmentHydrationManager?,
    val labelHint: String? = null,
) {
    fun retry() {
        val path = managedRelPath ?: return
        hydrationManager?.retryAttachment(path)
    }
}

@Composable
internal fun rememberManagedAttachmentUiState(url: String): ManagedAttachmentUiState {
    val context = LocalContext.current
    val hydrationManager = LocalAttachmentHydrationManager.current
    val managedRelPath = remember(url, context.filesDir, hydrationManager) {
        if (hydrationManager == null || url.isBlank()) {
            null
        } else {
            AttachmentPathNormalizer.resolveLocalManagedPath(url, context.filesDir)
        }
    }
    if (hydrationManager == null || managedRelPath == null) {
        return ManagedAttachmentUiState(
            status = ManagedAttachmentVisualStatus.READY,
            managedRelPath = null,
            hydrationManager = null,
        )
    }
    val hydrationState by remember(hydrationManager, managedRelPath) {
        hydrationManager.observeState(managedRelPath)
    }.collectAsStateWithLifecycle(initialValue = hydrationManager.currentState(managedRelPath))

    val readyVersion = (hydrationState as? AttachmentHydrationState.Ready)?.version ?: 0L
    val localReady = remember(managedRelPath, readyVersion, hydrationState) {
        hydrationManager.isLocalFileReady(managedRelPath)
    }
    if (localReady) {
        return ManagedAttachmentUiState(
            status = ManagedAttachmentVisualStatus.READY,
            managedRelPath = managedRelPath,
            hydrationManager = hydrationManager,
        )
    }
    return when (hydrationState) {
        is AttachmentHydrationState.Pending,
        is AttachmentHydrationState.Downloading,
        -> ManagedAttachmentUiState(
            status = ManagedAttachmentVisualStatus.LOADING,
            managedRelPath = managedRelPath,
            hydrationManager = hydrationManager,
            labelHint = "加载中",
        )

        is AttachmentHydrationState.Failed -> ManagedAttachmentUiState(
            status = ManagedAttachmentVisualStatus.RETRYABLE_ERROR,
            managedRelPath = managedRelPath,
            hydrationManager = hydrationManager,
            labelHint = "重试",
        )

        is AttachmentHydrationState.MissingOnServer -> ManagedAttachmentUiState(
            status = ManagedAttachmentVisualStatus.TAP_TO_LOAD,
            managedRelPath = managedRelPath,
            hydrationManager = hydrationManager,
            labelHint = "云端暂无",
        )

        else -> if (hydrationManager.canHydrateFromCloud()) {
            val activePending = hydrationManager.isActiveConversationPath(managedRelPath)
            ManagedAttachmentUiState(
                status = if (activePending) ManagedAttachmentVisualStatus.LOADING else ManagedAttachmentVisualStatus.TAP_TO_LOAD,
                managedRelPath = managedRelPath,
                hydrationManager = hydrationManager,
                labelHint = if (activePending) "加载中" else "点击加载",
            )
        } else {
            ManagedAttachmentUiState(
                status = ManagedAttachmentVisualStatus.READY,
                managedRelPath = managedRelPath,
                hydrationManager = hydrationManager,
            )
        }
    }
}

/**
 * 按压进度：按下趋向 1，松开回到 0，用来让容器的圆角在按下时收紧。
 * 回弹时可能略微超出 0..1
 */
@Composable
internal fun animatePressProgress(interactionSource: InteractionSource): State<Float> {
    val pressed by interactionSource.collectIsPressedAsState()
    return animateFloatAsState(
        targetValue = if (pressed) 1f else 0f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "PressProgress",
    )
}

internal fun Context.openLocalFile(url: String): Boolean {
    return runCatching {
        val file = url.toUri().toFile()
        if (!file.isFile) return false
        val intent = Intent(Intent.ACTION_VIEW)
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        intent.data = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        startActivity(Intent.createChooser(intent, null))
        true
    }.getOrDefault(false)
}

// 视频、音频附件：和图片缩略图等高的色块（支持按需拉取加载态与失败重试）
@Composable
internal fun ChatMessageMediaTile(
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    attachmentState: ManagedAttachmentUiState? = null,
) {
    val status = attachmentState?.status ?: ManagedAttachmentVisualStatus.READY
    val interactionSource = remember { MutableInteractionSource() }
    val pressProgress by animatePressProgress(interactionSource)
    val effectiveOnClick: () -> Unit = when (status) {
        ManagedAttachmentVisualStatus.READY -> onClick
        ManagedAttachmentVisualStatus.LOADING -> ({})
        ManagedAttachmentVisualStatus.RETRYABLE_ERROR,
        ManagedAttachmentVisualStatus.TAP_TO_LOAD,
        -> ({ attachmentState?.retry() })
    }
    Surface(
        onClick = effectiveOnClick,
        enabled = status != ManagedAttachmentVisualStatus.LOADING,
        modifier = modifier,
        shape = RoundedCornerShape(lerp(20.dp, 8.dp, pressProgress)),
        color = MaterialTheme.colorScheme.secondaryContainer,
        interactionSource = interactionSource,
    ) {
        Box(modifier = Modifier.size(72.dp), contentAlignment = Alignment.Center) {
            when (status) {
                ManagedAttachmentVisualStatus.READY -> {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        modifier = Modifier.size(28.dp),
                    )
                }

                ManagedAttachmentVisualStatus.LOADING -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = attachmentState?.labelHint ?: "加载中",
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                        )
                    }
                }

                ManagedAttachmentVisualStatus.RETRYABLE_ERROR,
                ManagedAttachmentVisualStatus.TAP_TO_LOAD,
                -> {
                    val tint = if (status == ManagedAttachmentVisualStatus.RETRYABLE_ERROR) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSecondaryContainer
                    }
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = HugeIcons.Refresh01,
                            contentDescription = attachmentState?.labelHint,
                            tint = tint,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = attachmentState?.labelHint ?: "重试",
                            style = MaterialTheme.typography.labelSmall,
                            color = tint,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

// 文件胶囊：文档附件、工作区里改过的文件
@Composable
internal fun ChatMessageFileChip(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.tertiaryContainer,
    enabled: Boolean = true,
    icon: (@Composable () -> Unit)? = null,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressProgress by animatePressProgress(interactionSource)
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        shape = RoundedCornerShape(percent = lerp(50, 22, pressProgress).coerceIn(0, 50)),
        color = color,
        interactionSource = interactionSource,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            icon?.invoke()
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 200.dp),
            )
        }
    }
}
