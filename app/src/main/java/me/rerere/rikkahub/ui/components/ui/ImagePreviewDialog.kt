package me.rerere.rikkahub.ui.components.ui

import android.graphics.drawable.ColorDrawable
import android.view.ViewGroup
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.lifecycleScope
import coil3.compose.AsyncImagePainter
import coil3.compose.rememberAsyncImagePainter
import kotlinx.coroutines.launch
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.Download01
import me.rerere.hugeicons.stroke.RotateCwSquare
import me.rerere.hugeicons.stroke.ZoomIn
import me.rerere.hugeicons.stroke.ZoomOut
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.ui.toast.ToastType
import org.koin.compose.koinInject
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun ImagePreviewDialog(
    images: List<String>,
    initialPage: Int = 0,
    // 底部操作栏里额外的按钮，参数是当前页
    actions: @Composable RowScope.(page: Int) -> Unit = {},
    onDismissRequest: () -> Unit,
) {
    if (images.isEmpty()) return

    val context = LocalContext.current
    val resources = LocalResources.current
    val filesManager: FilesManager = koinInject()
    val safeInitialPage = initialPage.coerceIn(0, (images.size - 1).coerceAtLeast(0))
    val pagerState = rememberPagerState(initialPage = safeInitialPage) { images.size }
    val transformStates = remember(images) { mutableStateMapOf<Int, ImagePreviewTransformState>() }
    var viewportSize by remember { mutableStateOf(Size.Zero) }
    val toaster = LocalToaster.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val isRound = LocalConfiguration.current.isScreenRound

    val currentPage = pagerState.currentPage.coerceIn(0, images.lastIndex)
    val currentTransform = transformStates[currentPage] ?: ImagePreviewTransformState()

    fun updateTransform(page: Int, reducer: (ImagePreviewTransformState) -> ImagePreviewTransformState) {
        val current = transformStates[page] ?: ImagePreviewTransformState()
        transformStates[page] = reducer(current)
    }

    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            if (window != null) {
                WindowCompat.setDecorFitsSystemWindows(window, false)
                window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                window.setBackgroundDrawable(ColorDrawable(android.graphics.Color.TRANSPARENT))
                window.setDimAmount(0f)
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = false
                    isAppearanceLightNavigationBars = false
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
        ) {
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize(),
                userScrollEnabled = !currentTransform.isZoomed,
                key = { index -> "$index:${images[index]}" },
            ) { page ->
                val pageTransform = transformStates[page] ?: ImagePreviewTransformState()
                val painter = rememberAsyncImagePainter(images[page])
                val painterState by painter.state.collectAsState()
                val rotatedPainter = remember(painter, pageTransform.rotationDegrees) {
                    RotatedPainter(painter, pageTransform.rotationDegrees)
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clipToBounds()
                        .onSizeChanged { size ->
                            if (page == currentPage) {
                                viewportSize = Size(size.width.toFloat(), size.height.toFloat())
                            }
                        }
                        .pointerInput(page) {
                            detectTapGestures(
                                onDoubleTap = { point ->
                                    val sizePx = Size(size.width.toFloat(), size.height.toFloat())
                                    viewportSize = sizePx
                                    updateTransform(page) { it.doubleTap(point, sizePx) }
                                },
                            )
                        }
                        .pointerInput(page) {
                            awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false)
                                do {
                                    val event = awaitPointerEvent()
                                    val pressedCount = event.changes.count { it.pressed }
                                    val activeState = transformStates[page] ?: ImagePreviewTransformState()
                                    // 仅在双指捏合或当前已放大时消费拖动/缩放事件，1x 单指滑动交回 HorizontalPager 翻页
                                    if (pressedCount >= 2 || activeState.isZoomed) {
                                        val zoom = event.calculateZoom()
                                        val pan = event.calculatePan()
                                        val centroid = event.calculateCentroid(useCurrent = false)
                                        if (abs(zoom - 1f) > 0.001f || pan != androidx.compose.ui.geometry.Offset.Zero) {
                                            val sizePx = Size(size.width.toFloat(), size.height.toFloat())
                                            viewportSize = sizePx
                                            updateTransform(page) {
                                                it.transform(
                                                    centroid = centroid,
                                                    pan = pan,
                                                    zoomChange = zoom,
                                                    viewport = sizePx,
                                                )
                                            }
                                            event.changes.forEach { change ->
                                                if (change.positionChanged()) change.consume()
                                            }
                                        }
                                    }
                                } while (event.changes.any { it.pressed })
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        painter = rotatedPainter,
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                scaleX = pageTransform.scale
                                scaleY = pageTransform.scale
                                translationX = pageTransform.offset.x
                                translationY = pageTransform.offset.y
                            },
                    )
                    if (painterState is AsyncImagePainter.State.Loading) {
                        CircularProgressIndicator(color = Color.White)
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout)),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .padding(horizontal = if (isRound) 28.dp else 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val label = buildString {
                        if (images.size > 1) {
                            append("${currentPage + 1} / ${images.size}")
                        }
                        if (currentTransform.rotationDegrees != 0) {
                            if (isNotEmpty()) append(" · ")
                            append("${currentTransform.rotationDegrees}°")
                        }
                    }
                    if (label.isNotEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = Color.Black.copy(alpha = 0.56f),
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelMedium,
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    IconButton(
                        onClick = onDismissRequest,
                        colors = IconButtonDefaults.iconButtonColors(
                            containerColor = Color.Black.copy(alpha = 0.56f),
                            contentColor = Color.White,
                        ),
                    ) {
                        Icon(HugeIcons.Cancel01, contentDescription = "关闭图像预览")
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            start = 8.dp,
                            end = 8.dp,
                            top = 4.dp,
                            bottom = if (isRound) 22.dp else 12.dp,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = Color.Black.copy(alpha = 0.64f),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f)),
                    ) {
                        Row(
                            modifier = Modifier
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            val buttonColors = IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = Color.White.copy(alpha = 0.14f),
                                contentColor = Color.White,
                                disabledContainerColor = Color.White.copy(alpha = 0.05f),
                                disabledContentColor = Color.White.copy(alpha = 0.35f),
                            )
                            FilledTonalIconButton(
                                onClick = {
                                    updateTransform(currentPage) {
                                        it.zoomBy(1f / ImagePreviewTransformState.ZOOM_STEP, viewportSize)
                                    }
                                },
                                enabled = currentTransform.isZoomed,
                                colors = buttonColors,
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(HugeIcons.ZoomOut, contentDescription = "缩小", modifier = Modifier.size(18.dp))
                            }
                            Text(
                                text = "${(currentTransform.scale * 100).roundToInt()}%",
                                style = MaterialTheme.typography.labelMedium,
                                color = Color.White,
                                modifier = Modifier
                                    .clickable(enabled = currentTransform.isZoomed) {
                                        updateTransform(currentPage) { it.resetZoom() }
                                    }
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                            )
                            FilledTonalIconButton(
                                onClick = {
                                    updateTransform(currentPage) {
                                        it.zoomBy(ImagePreviewTransformState.ZOOM_STEP, viewportSize)
                                    }
                                },
                                enabled = currentTransform.scale < ImagePreviewTransformState.MAX_SCALE - 0.01f,
                                colors = buttonColors,
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(HugeIcons.ZoomIn, contentDescription = "放大", modifier = Modifier.size(18.dp))
                            }
                            IconButton(
                                onClick = { updateTransform(currentPage) { it.rotateClockwise() } },
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(
                                    imageVector = HugeIcons.RotateCwSquare,
                                    contentDescription = "顺时针旋转90度",
                                    tint = Color.White,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            IconButton(
                                onClick = {
                                    lifecycleOwner.lifecycleScope.launch {
                                        // 保存完成前一直显示，结束后收起，避免和结果提示叠在一起
                                        val saving = toaster.showProgress(
                                            resources.getString(R.string.image_preview_saving)
                                        )
                                        runCatching {
                                            val imgUrl = images[currentPage]
                                            filesManager.saveMessageImage(context, imgUrl)
                                        }.onSuccess {
                                            saving.dismiss()
                                            toaster.show(
                                                message = resources.getString(R.string.image_preview_saved),
                                                type = ToastType.Success,
                                            )
                                        }.onFailure {
                                            saving.dismiss()
                                            it.printStackTrace()
                                            toaster.show(
                                                message = it.toString(),
                                                type = ToastType.Error,
                                            )
                                        }
                                    }
                                },
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(
                                    imageVector = HugeIcons.Download01,
                                    contentDescription = "保存图片",
                                    tint = Color.White,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            actions(currentPage)
                        }
                    }
                }
            }
        }
    }
}
