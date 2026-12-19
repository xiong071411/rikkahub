package me.rerere.rikkahub.ui.pages.study

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import me.rerere.rikkahub.data.datastore.DisplaySetting
import org.junit.Assert.assertEquals
import org.junit.Test

class StudyTypographyTest {
    @Test
    fun `resolveStudyFontRatios maps body and chrome independently`() {
        val setting = DisplaySetting(
            fontSizeRatio = 1.4f,
            messageBlockTitleFontSizeRatio = 0.8f,
        )
        val ratios = resolveStudyFontRatios(setting)
        assertEquals(1.4f, ratios.bodyRatio, 0.0001f)
        assertEquals(0.8f, ratios.chromeRatio, 0.0001f)
    }

    @Test
    fun `clampStudyFontRatio clamps out of bounds and handles non finite values`() {
        assertEquals(0.5f, clampStudyFontRatio(0.2f), 0.0001f)
        assertEquals(2.0f, clampStudyFontRatio(3.5f), 0.0001f)
        assertEquals(1.0f, clampStudyFontRatio(Float.NaN), 0.0001f)
        assertEquals(1.0f, clampStudyFontRatio(Float.POSITIVE_INFINITY), 0.0001f)
        assertEquals(1.0f, clampStudyFontRatio(Float.NEGATIVE_INFINITY), 0.0001f)
    }

    @Test
    fun `scaleStudyTextStyle scales sp values and preserves unspecified units`() {
        val spStyle = TextStyle(fontSize = 14.sp, lineHeight = 20.sp)
        val scaled = scaleStudyTextStyle(spStyle, ratio = 1.5f, fontFamily = FontFamily.Serif)
        assertEquals(21f, scaled.fontSize.value, 0.0001f)
        assertEquals(30f, scaled.lineHeight.value, 0.0001f)
        assertEquals(FontFamily.Serif, scaled.fontFamily)

        val unspecifiedStyle = TextStyle(fontSize = TextUnit.Unspecified, lineHeight = TextUnit.Unspecified)
        val unchanged = scaleStudyTextStyle(unspecifiedStyle, ratio = 1.5f, fontFamily = FontFamily.Monospace)
        assertEquals(TextUnit.Unspecified, unchanged.fontSize)
        assertEquals(TextUnit.Unspecified, unchanged.lineHeight)
        assertEquals(FontFamily.Monospace, unchanged.fontFamily)
    }

    @Test
    fun `StudyTextScale applies distinct body and chrome ratios`() {
        val scale = StudyTextScale(
            bodyRatio = 1.25f,
            chromeRatio = 0.75f,
            fontFamily = FontFamily.Default,
        )
        val base = TextStyle(fontSize = 16.sp, lineHeight = 24.sp)
        assertEquals(20f, scale.body(base).fontSize.value, 0.0001f)
        assertEquals(30f, scale.body(base).lineHeight.value, 0.0001f)
        assertEquals(12f, scale.chrome(base).fontSize.value, 0.0001f)
        assertEquals(18f, scale.chrome(base).lineHeight.value, 0.0001f)
    }
}
