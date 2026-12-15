package me.rerere.rikkahub.ui.components.richtext

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.DefaultAlpha
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.request.crossfade
import coil3.request.placeholder
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Refresh01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.sync.engine.AttachmentHydrationState
import me.rerere.rikkahub.data.sync.v2.AttachmentPathNormalizer
import me.rerere.rikkahub.ui.components.ui.ImagePreviewDialog
import me.rerere.rikkahub.ui.context.LocalAttachmentHydrationManager
import me.rerere.rikkahub.ui.modifier.shimmer
import me.rerere.rikkahub.ui.theme.LocalDarkMode
import me.rerere.ui.components.LocalExportContext

@Composable
fun ZoomableAsyncImage(
    model: String?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    alignment: Alignment = Alignment.Center,
    contentScale: ContentScale = ContentScale.Fit,
    alpha: Float = DefaultAlpha,
) {
    var showImageViewer by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val placeholder = if (LocalDarkMode.current) R.drawable.placeholder_dark else R.drawable.placeholder
    val export = LocalExportContext.current

    val hydrationManager = if (export) null else LocalAttachmentHydrationManager.current
    val managedRelPath = remember(model, context.filesDir, hydrationManager) {
        if (hydrationManager == null || model.isNullOrBlank()) {
            null
        } else {
            AttachmentPathNormalizer.resolveLocalManagedPath(model, context.filesDir)
        }
    }

    var hydratedVersion = 0L
    if (hydrationManager != null && managedRelPath != null) {
        val hydrationState by remember(hydrationManager, managedRelPath) {
            hydrationManager.observeState(managedRelPath)
        }.collectAsStateWithLifecycle(initialValue = hydrationManager.currentState(managedRelPath))

        val readyVersion = (hydrationState as? AttachmentHydrationState.Ready)?.version ?: 0L
        val localReady = remember(managedRelPath, readyVersion, hydrationState) {
            hydrationManager.isLocalFileReady(managedRelPath)
        }
        hydratedVersion = readyVersion

        if (!localReady) {
            when (hydrationState) {
                is AttachmentHydrationState.Pending,
                is AttachmentHydrationState.Downloading,
                -> {
                    AttachmentImagePlaceholder(
                        modifier = modifier,
                        label = "加载中",
                        isLoading = true,
                        onClick = null,
                    )
                    return
                }

                is AttachmentHydrationState.Failed -> {
                    AttachmentImagePlaceholder(
                        modifier = modifier,
                        label = "点击重试",
                        isLoading = false,
                        isError = true,
                        onClick = { hydrationManager.retryAttachment(managedRelPath) },
                    )
                    return
                }

                is AttachmentHydrationState.MissingOnServer -> {
                    AttachmentImagePlaceholder(
                        modifier = modifier,
                        label = "云端暂无",
                        isLoading = false,
                        isError = false,
                        onClick = { hydrationManager.retryAttachment(managedRelPath) },
                    )
                    return
                }

                else -> {
                    if (hydrationManager.canHydrateFromCloud()) {
                        val activePending = hydrationManager.isActiveConversationPath(managedRelPath)
                        AttachmentImagePlaceholder(
                            modifier = modifier,
                            label = if (activePending) "加载中" else "点击加载",
                            isLoading = activePending,
                            isError = false,
                            onClick = if (activePending) null else ({ hydrationManager.retryAttachment(managedRelPath) }),
                        )
                        return
                    }
                }
            }
        }
    }

    key(hydratedVersion) {
        val coilModel = remember(context, model, placeholder, export, hydratedVersion) {
            ImageRequest.Builder(context)
                .data(model)
                .placeholder(placeholder)
                .crossfade(false)
                .allowHardware(!export)
                .apply {
                    if (hydratedVersion > 0L && !model.isNullOrBlank()) {
                        memoryCacheKey("$model#hydrated=$hydratedVersion")
                    }
                }
                .build()
        }
        var loading by remember { mutableStateOf(false) }
        AsyncImage(
            model = coilModel,
            contentDescription = contentDescription,
            modifier = modifier
                .shimmer(isLoading = loading)
                .clickable {
                    showImageViewer = true
                },
            contentScale = contentScale,
            alpha = alpha,
            alignment = alignment,
            onLoading = {
                loading = true
            },
            onSuccess = {
                loading = false
            },
            onError = {
                loading = false
            },
        )
    }
    if (showImageViewer) {
        ImagePreviewDialog(images = listOf(model ?: "")) {
            showImageViewer = false
        }
    }
}

@Composable
private fun AttachmentImagePlaceholder(
    modifier: Modifier,
    label: String,
    isLoading: Boolean,
    isError: Boolean = false,
    onClick: (() -> Unit)?,
) {
    val contentTint = if (isError) {
        MaterialTheme.colorScheme.error
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Box(
        modifier = modifier
            .defaultMinSize(minWidth = 72.dp, minHeight = 72.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary,
                )
            } else {
                Icon(
                    imageVector = HugeIcons.Refresh01,
                    contentDescription = label,
                    tint = contentTint,
                    modifier = Modifier.size(18.dp),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = contentTint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
