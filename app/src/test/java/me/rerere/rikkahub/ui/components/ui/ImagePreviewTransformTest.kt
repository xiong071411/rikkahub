package me.rerere.rikkahub.ui.components.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImagePreviewTransformTest {
    private val viewport = Size(width = 400f, height = 600f)

    @Test
    fun `zoomBy clamps between min and max scale and preserves rotation`() {
        val initial = ImagePreviewTransformState(rotationDegrees = 90)
        val zoomedIn = initial.zoomBy(2f, viewport)
        assertEquals(2f, zoomedIn.scale, 0.001f)
        assertEquals(90, zoomedIn.rotationDegrees)

        val maxed = zoomedIn.zoomBy(100f, viewport)
        assertEquals(ImagePreviewTransformState.MAX_SCALE, maxed.scale, 0.001f)
        assertEquals(90, maxed.rotationDegrees)

        val minned = maxed.zoomBy(0.01f, viewport)
        assertEquals(ImagePreviewTransformState.MIN_SCALE, minned.scale, 0.001f)
        assertEquals(Offset.Zero, minned.offset)
        assertEquals(90, minned.rotationDegrees)
        assertFalse(minned.isZoomed)
    }

    @Test
    fun `doubleTap toggles zoom and keeps rotation`() {
        val rotated = ImagePreviewTransformState(rotationDegrees = 180)
        val zoomed = rotated.doubleTap(Offset(300f, 300f), viewport)
        assertEquals(ImagePreviewTransformState.DOUBLE_TAP_SCALE, zoomed.scale, 0.001f)
        assertEquals(180, zoomed.rotationDegrees)
        assertTrue(zoomed.isZoomed)

        val reset = zoomed.doubleTap(Offset(200f, 300f), viewport)
        assertEquals(1f, reset.scale, 0.001f)
        assertEquals(Offset.Zero, reset.offset)
        assertEquals(180, reset.rotationDegrees)
    }

    @Test
    fun `rotateClockwise wraps after four turns and resets zoom and offset`() {
        var state = ImagePreviewTransformState(scale = 3f, offset = Offset(50f, -40f), rotationDegrees = 0)
        listOf(90, 180, 270, 0).forEach { expected ->
            state = state.rotateClockwise()
            assertEquals(expected, state.rotationDegrees)
            assertEquals(1f, state.scale, 0.001f)
            assertEquals(Offset.Zero, state.offset)
        }
    }

    @Test
    fun `resetZoom clears zoom and offset while preserving rotation`() {
        val state = ImagePreviewTransformState(scale = 2.5f, offset = Offset(80f, 60f), rotationDegrees = 270)
        val reset = state.resetZoom()
        assertEquals(1f, reset.scale, 0.001f)
        assertEquals(Offset.Zero, reset.offset)
        assertEquals(270, reset.rotationDegrees)
    }

    @Test
    fun `transform clamps pan within viewport bounds and resets offset at 1x`() {
        val zoomed = ImagePreviewTransformState().transform(
            centroid = Offset(200f, 300f),
            pan = Offset(5000f, -5000f),
            zoomChange = 2f,
            viewport = viewport,
        )
        assertEquals(2f, zoomed.scale, 0.001f)
        assertEquals(200f, zoomed.offset.x, 0.001f)
        assertEquals(-300f, zoomed.offset.y, 0.001f)

        val restored = zoomed.transform(
            centroid = Offset(200f, 300f),
            pan = Offset(10f, 10f),
            zoomChange = 0.2f,
            viewport = viewport,
        )
        assertEquals(1f, restored.scale, 0.001f)
        assertEquals(Offset.Zero, restored.offset)
    }
}
