package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Alert02
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.ArrowUp02
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.CheckList
import me.rerere.hugeicons.stroke.CloudServer
import me.rerere.hugeicons.stroke.CloudUpload
import me.rerere.hugeicons.stroke.Refresh01
import me.rerere.hugeicons.stroke.SmartPhone01
import me.rerere.hugeicons.stroke.Sparkles
import me.rerere.hugeicons.stroke.StopCircle
import me.rerere.rikkahub.data.sync.engine.CloudTurn
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.context.LocalPerformanceMode

private enum class CloudBannerTone {
    PROGRESS,
    WAITING,
    ERROR,
}

@Composable
internal fun CloudTurnStatusBanner(
    cloud: CloudTurn,
    onStop: () -> Unit,
    onRetrySync: () -> Unit,
    onRetryStart: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val visible = cloud.showingReply || cloud.status == "preparing" || cloud.error.isNotBlank()
    val performanceMode = LocalPerformanceMode.current
    val tone = when {
        cloud.syncError.isNotBlank() || cloud.error.isNotBlank() || cloud.status == "uncertain" -> CloudBannerTone.ERROR
        cloud.status == "waiting" -> CloudBannerTone.WAITING
        else -> CloudBannerTone.PROGRESS
    }
    val colors = MaterialTheme.colorScheme
    val containerColor = when (tone) {
        CloudBannerTone.PROGRESS -> colors.secondaryContainer.copy(alpha = 0.94f)
        CloudBannerTone.WAITING -> colors.tertiaryContainer.copy(alpha = 0.95f)
        CloudBannerTone.ERROR -> colors.errorContainer.copy(alpha = 0.95f)
    }
    val contentColor = when (tone) {
        CloudBannerTone.PROGRESS -> colors.onSecondaryContainer
        CloudBannerTone.WAITING -> colors.onTertiaryContainer
        CloudBannerTone.ERROR -> colors.onErrorContainer
    }
    val borderColor = contentColor.copy(alpha = 0.14f)
    val title = when {
        cloud.syncError.isNotBlank() -> "回复同步失败"
        cloud.awaitingSync -> "正在同步最终回复"
        cloud.error.isNotBlank() -> when (cloud.status) {
            "uncertain" -> "未收到云端确认"
            else -> if (cloud.active) "正在重连云端" else "云端执行失败"
        }
        cloud.status == "preparing" -> "正在提交云端任务"
        cloud.status == "waiting" -> "云端等待工具确认"
        else -> "云端执行中"
    }
    val subtitle = when {
        cloud.syncError.isNotBlank() -> cloud.syncError
        cloud.awaitingSync -> "完成后将自动替换预览"
        cloud.error.isNotBlank() -> cloud.error
        cloud.status == "preparing" -> "请等待云端确认会话状态"
        cloud.status == "waiting" -> "请在下方工具卡片中允许或拒绝"
        else -> "可切后台或离线，完成后自动同步"
    }

    val body: @Composable () -> Unit = {
        Surface(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
            shape = MaterialTheme.shapes.extraLarge,
            color = containerColor,
            contentColor = contentColor,
            border = BorderStroke(1.dp, borderColor),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .background(contentColor.copy(alpha = 0.12f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    if (tone == CloudBannerTone.PROGRESS && !performanceMode) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = contentColor,
                            trackColor = contentColor.copy(alpha = 0.18f),
                        )
                    } else {
                        Icon(
                            imageVector = when (tone) {
                                CloudBannerTone.PROGRESS -> HugeIcons.CloudServer
                                CloudBannerTone.WAITING -> HugeIcons.CheckList
                                CloudBannerTone.ERROR -> HugeIcons.Alert02
                            },
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = contentColor,
                        )
                    }
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(1.dp),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmallEmphasized,
                        color = contentColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = contentColor.copy(alpha = 0.86f),
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    when {
                        cloud.active -> {
                            Surface(
                                onClick = onStop,
                                shape = CircleShape,
                                color = contentColor.copy(alpha = 0.14f),
                                contentColor = contentColor,
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(
                                        imageVector = HugeIcons.StopCircle,
                                        contentDescription = null,
                                        modifier = Modifier.size(15.dp),
                                    )
                                    Text(
                                        text = "停止",
                                        style = MaterialTheme.typography.labelMedium,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                        cloud.syncError.isNotBlank() -> {
                            CloudCompactPillButton(
                                text = "重试同步",
                                icon = HugeIcons.Refresh01,
                                contentColor = contentColor,
                                onClick = onRetrySync,
                            )
                            IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                                Icon(
                                    imageVector = HugeIcons.Cancel01,
                                    contentDescription = "关闭",
                                    modifier = Modifier.size(16.dp),
                                    tint = contentColor,
                                )
                            }
                        }
                        !cloud.awaitingSync && cloud.status != "preparing" -> {
                            if (cloud.status == "uncertain") {
                                CloudCompactPillButton(
                                    text = "重试",
                                    icon = HugeIcons.Refresh01,
                                    contentColor = contentColor,
                                    onClick = onRetryStart,
                                )
                            }
                            IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                                Icon(
                                    imageVector = HugeIcons.Cancel01,
                                    contentDescription = "关闭",
                                    modifier = Modifier.size(16.dp),
                                    tint = contentColor,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (performanceMode) {
        if (visible) body()
    } else {
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            body()
        }
    }
}

@Composable
private fun CloudCompactPillButton(
    text: String,
    icon: ImageVector,
    contentColor: Color,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = contentColor.copy(alpha = 0.14f),
        contentColor = contentColor,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
            )
        }
    }
}

@Composable
internal fun CloudTransferPill(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.End,
    ) {
        Surface(
            onClick = onClick,
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.primary,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = HugeIcons.CloudUpload,
                    contentDescription = null,
                    modifier = Modifier.size(15.dp),
                )
                Text(
                    text = "转到云端续写",
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                )
                Icon(
                    imageVector = HugeIcons.ArrowRight01,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                    tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.72f),
                )
            }
        }
    }
}

@Composable
internal fun CloudSendActionSheet(
    modelName: String?,
    onCloudSend: () -> Unit,
    onSendOnly: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    ModalBottomSheet(
        sheetState = sheetState,
        onDismissRequest = onDismiss,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CloudSheetHeader(
                title = "选择发送方式",
                subtitle = "提交后下一条仍默认由本机生成",
                modelName = modelName,
            )
            CardGroup {
                item(
                    onClick = onCloudSend,
                    leadingContent = {
                        CardGroupIcon(
                            icon = HugeIcons.CloudServer,
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    },
                    supportingContent = {
                        Text("提交后可切后台或离线，完成后自动同步回本机")
                    },
                    trailingContent = {
                        Icon(
                            imageVector = HugeIcons.ArrowRight01,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                ) {
                    Text(
                        text = "云端执行",
                        style = MaterialTheme.typography.titleSmallEmphasized,
                    )
                }
                item(
                    onClick = onSendOnly,
                    leadingContent = {
                        CardGroupIcon(
                            icon = HugeIcons.ArrowUp02,
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    },
                    supportingContent = {
                        Text("仅保存到当前会话，暂不触发模型回复")
                    },
                    trailingContent = {
                        Icon(
                            imageVector = HugeIcons.ArrowRight01,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                ) {
                    Text(
                        text = "仅发送消息",
                        style = MaterialTheme.typography.titleSmallEmphasized,
                    )
                }
            }
        }
    }
}

@Composable
internal fun CloudRegenerateActionSheet(
    modelName: String?,
    allowContinue: Boolean,
    onCloudRegenerate: () -> Unit,
    onCloudContinue: () -> Unit,
    onLocalRegenerate: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    ModalBottomSheet(
        sheetState = sheetState,
        onDismissRequest = onDismiss,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CloudSheetHeader(
                title = "重新生成回复",
                subtitle = "已有回复会保留为分支，可随时切换",
                modelName = modelName,
            )
            CardGroup {
                item(
                    onClick = onCloudRegenerate,
                    leadingContent = {
                        CardGroupIcon(
                            icon = HugeIcons.CloudServer,
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    },
                    supportingContent = {
                        Text("使用当前模型和已同步工具生成新分支，可离线")
                    },
                    trailingContent = {
                        Icon(
                            imageVector = HugeIcons.ArrowRight01,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                ) {
                    Text(
                        text = "云端重新生成",
                        style = MaterialTheme.typography.titleSmallEmphasized,
                    )
                }
                if (allowContinue) {
                    item(
                        onClick = onCloudContinue,
                        leadingContent = {
                            CardGroupIcon(
                                icon = HugeIcons.Sparkles,
                                containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                            )
                        },
                        supportingContent = {
                            Text("保留已有正文，交给云端继续补全剩余内容")
                        },
                        trailingContent = {
                            Icon(
                                imageVector = HugeIcons.ArrowRight01,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                    ) {
                        Text(
                            text = "保留原文并云端续写",
                            style = MaterialTheme.typography.titleSmallEmphasized,
                        )
                    }
                }
                item(
                    onClick = onLocalRegenerate,
                    leadingContent = {
                        CardGroupIcon(
                            icon = HugeIcons.SmartPhone01,
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    },
                    supportingContent = {
                        Text("在当前设备上直接请求模型生成新分支")
                    },
                    trailingContent = {
                        Icon(
                            imageVector = HugeIcons.ArrowRight01,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                ) {
                    Text(
                        text = "本机重新生成",
                        style = MaterialTheme.typography.titleSmallEmphasized,
                    )
                }
            }
        }
    }
}

@Composable
private fun CloudSheetHeader(
    title: String,
    subtitle: String,
    modelName: String?,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMediumEmphasized,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!modelName.isNullOrBlank()) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ) {
                    Text(
                        text = modelName,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun CloudTransferConfirmDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = HugeIcons.CloudUpload,
                    contentDescription = null,
                    modifier = Modifier.size(22.dp),
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        },
        title = {
            Text(
                text = "转到云端续写？",
                style = MaterialTheme.typography.titleMediumEmphasized,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                CloudBulletLine("停止本机当前生成任务")
                CloudBulletLine("保留已生成内容并由云端重新请求模型，可能产生额外计费")
                CloudBulletLine("已执行的工具不会迁移，请先确认工具状态")
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
            ) {
                Text("停止并转云端")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        },
    )
}

@Composable
internal fun CloudCapabilityConfirmDialog(
    warnings: List<String>,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .background(MaterialTheme.colorScheme.tertiaryContainer, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = HugeIcons.Alert02,
                    contentDescription = null,
                    modifier = Modifier.size(22.dp),
                    tint = MaterialTheme.colorScheme.onTertiaryContainer,
                )
            }
        },
        title = {
            Text(
                text = "云端能力有差异",
                style = MaterialTheme.typography.titleMediumEmphasized,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 260.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                warnings.forEach { warning ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = HugeIcons.Alert02,
                                contentDescription = null,
                                modifier = Modifier
                                    .padding(top = 2.dp)
                                    .size(16.dp),
                                tint = MaterialTheme.colorScheme.tertiary,
                            )
                            Text(
                                text = warning,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            FilledTonalButton(
                onClick = onConfirm,
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
            ) {
                Text("仍在云端执行")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        },
    )
}

@Composable
private fun CloudBulletLine(text: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .padding(top = 7.dp)
                .size(5.dp)
                .background(MaterialTheme.colorScheme.primary, CircleShape),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
