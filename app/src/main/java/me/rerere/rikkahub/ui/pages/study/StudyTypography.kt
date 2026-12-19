package me.rerere.rikkahub.ui.pages.study

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import me.rerere.rikkahub.data.datastore.DisplaySetting
import me.rerere.rikkahub.ui.theme.LocalChatFontFamily
import me.rerere.rikkahub.ui.theme.rememberChatFontFamily

internal const val STUDY_FONT_SCALE_MIN = 0.5f
internal const val STUDY_FONT_SCALE_MAX = 2.0f

/**
 * 将字号倍率收敛到安全范围（50% ~ 200%）；遇到 NaN 或无穷大时回退为 1.0f，避免排版崩溃。
 */
internal fun clampStudyFontRatio(ratio: Float): Float =
    if (ratio.isFinite()) ratio.coerceIn(STUDY_FONT_SCALE_MIN, STUDY_FONT_SCALE_MAX) else 1.0f

/**
 * 资料中心双字号倍率：
 * - [bodyRatio] 对应设置页「聊天字体大小」（用于资料正文、搜索摘要与引用原文）；
 * - [chromeRatio] 对应设置页「消息块标题字体大小」（用于章节大纲、块标题、筛选芯片、快跳目录等）。
 */
internal data class StudyFontRatios(
    val bodyRatio: Float,
    val chromeRatio: Float,
)

internal fun resolveStudyFontRatios(displaySetting: DisplaySetting): StudyFontRatios =
    StudyFontRatios(
        bodyRatio = clampStudyFontRatio(displaySetting.fontSizeRatio),
        chromeRatio = clampStudyFontRatio(displaySetting.messageBlockTitleFontSizeRatio),
    )

/**
 * 按倍率等比缩放 [TextStyle] 的字号与行高。
 * 仅在单位为 sp 时缩放，避免对 [androidx.compose.ui.unit.TextUnit.Unspecified] 做乘法抛异常。
 */
internal fun scaleStudyTextStyle(
    base: TextStyle,
    ratio: Float,
    fontFamily: FontFamily? = null,
): TextStyle {
    val clamped = clampStudyFontRatio(ratio)
    return base.copy(
        fontSize = if (base.fontSize.isSp) base.fontSize * clamped else base.fontSize,
        lineHeight = if (base.lineHeight.isSp) base.lineHeight * clamped else base.lineHeight,
        fontFamily = fontFamily ?: base.fontFamily,
    )
}

/**
 * 资料中心界面可复用的不可变字号/字体缩放配置，缓存后可避免列表滚动时反复计算。
 */
@Immutable
internal data class StudyTextScale(
    val bodyRatio: Float,
    val chromeRatio: Float,
    val fontFamily: FontFamily,
) {
    fun body(base: TextStyle): TextStyle = scaleStudyTextStyle(base, bodyRatio, fontFamily)

    fun chrome(base: TextStyle): TextStyle = scaleStudyTextStyle(base, chromeRatio, fontFamily)
}

@Composable
internal fun rememberStudyTextScale(displaySetting: DisplaySetting): StudyTextScale {
    val fontFamily = LocalChatFontFamily.current ?: rememberChatFontFamily(displaySetting)
    val ratios = resolveStudyFontRatios(displaySetting)
    return remember(ratios, fontFamily) {
        StudyTextScale(
            bodyRatio = ratios.bodyRatio,
            chromeRatio = ratios.chromeRatio,
            fontFamily = fontFamily,
        )
    }
}
