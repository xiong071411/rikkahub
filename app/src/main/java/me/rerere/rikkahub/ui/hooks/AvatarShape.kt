package me.rerere.rikkahub.ui.hooks

import android.graphics.Matrix as AndroidMatrix
import android.graphics.Path as AndroidPath
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection

@Composable
fun rememberAvatarShape(loading: Boolean): Shape {
    // 非加载态直接返回静态圆形，避免首页/聊天页大量静态头像在后台常驻 60fps InfiniteTransition 空转
    if (!loading) return CircleShape

    val baseShape = MaterialShapes.Cookie6Sided.toShape(0)
    val infiniteTransition = rememberInfiniteTransition(label = "avatar_shape")
    val rotateAngle = infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = 3000,
                easing = LinearEasing,
            ),
        ),
        label = "avatar_rotate",
    )
    // 将旋转角度读取延后到图形层 Outline 计算阶段，避免每秒 60 次重组整个头像子树与重建 Polygon
    return remember(baseShape, rotateAngle) {
        RotatingOutlineShape(baseShape = baseShape, angleState = rotateAngle)
    }
}

private class RotatingOutlineShape(
    private val baseShape: Shape,
    private val angleState: State<Float>,
) : Shape {
    private val matrix = AndroidMatrix()
    private var cachedSize: Size = Size.Unspecified
    private var cachedDirection: LayoutDirection? = null
    private var cachedDensity: Float = Float.NaN
    private var cachedBaseOutline: Outline? = null
    private var cachedBaseAndroidPath: AndroidPath? = null

    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        if (
            cachedBaseOutline == null ||
            cachedSize != size ||
            cachedDirection != layoutDirection ||
            cachedDensity != density.density
        ) {
            val outline = baseShape.createOutline(size, layoutDirection, density)
            cachedSize = size
            cachedDirection = layoutDirection
            cachedDensity = density.density
            cachedBaseOutline = outline
            cachedBaseAndroidPath = (outline as? Outline.Generic)?.path?.asAndroidPath()?.let(::AndroidPath)
        }
        val basePath = cachedBaseAndroidPath ?: return cachedBaseOutline!!
        val angle = angleState.value
        val rotated = AndroidPath()
        matrix.setRotate(angle, size.width * 0.5f, size.height * 0.5f)
        basePath.transform(matrix, rotated)
        return Outline.Generic(rotated.asComposePath())
    }
}
