package me.rerere.ui.diagrams

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VisualDiagramSpecTest {
    @Test
    fun projectedConeHasBackArcAndLabels() {
        val parsed = VisualDiagramSpec.fromJson("""{"version":2,"width":120,"height":100,"elements":[{"type":"cone","center":[60,76],"apex":[60,10],"rx":42,"ry":12,"heightLabel":"h","radiusLabel":"r"}]}""")!!
        assertEquals(2, parsed.elements.filterIsInstance<VisualDiagramElement.Label>().size)
        assertEquals(1, parsed.elements.filterIsInstance<VisualDiagramElement.Shape>().count { it.dashed })
    }

    @Test
    fun `parses a bounded physics diagram with force arrows and labels`() {
        val spec = VisualDiagramSpec.fromJson(
            """{"version":1,"width":100,"height":70,"elements":[{"type":"arrow","from":[50,48],"to":[50,12],"color":"red"},{"type":"polygon","points":[[40,40],[60,40],[60,55],[40,55]],"fill":"secondary"},{"type":"text","at":[56,12],"text":"N","align":"start"}]}""",
        )

        assertNotNull(spec)
        assertEquals(3, spec!!.elements.size)
        assertEquals(0, spec.skippedElementCount)
        assertEquals(VisualDiagramElement.Alignment.START, (spec.elements.last() as VisualDiagramElement.Label).alignment)
    }

    @Test
    fun `normalizes small model text and keeps valid elements when one is malformed`() {
        val spec = VisualDiagramSpec.fromJson(
            """{"version":1,"width":100,"height":70,"elements":[{"type":"text","at":[10,10],"text":"N","fontSize":4.5},{"type":"rect","x":90,"y":60,"width":20,"height":20},{"type":"arrow","from":[20,50],"to":[20,20]}]}""",
        )

        assertNotNull(spec)
        assertEquals(2, spec!!.elements.size)
        assertEquals(1, spec.skippedElementCount)
        assertEquals(12f, (spec.elements.first() as VisualDiagramElement.Label).fontSize)
    }

    @Test
    fun `counts dropped force arrow when one of four arrows is out of bounds`() {
        val spec = VisualDiagramSpec.fromJson(
            """{"version":2,"width":100,"height":100,"elements":[
                {"type":"arrow","from":[50,50],"to":[50,15],"color":"red"},
                {"type":"arrow","from":[50,50],"to":[50,85],"color":"blue"},
                {"type":"arrow","from":[50,50],"to":[85,50],"color":"green"},
                {"type":"arrow","from":[50,50],"to":[120,50],"color":"orange"}
            ]}""",
        )

        assertNotNull(spec)
        assertEquals(3, spec!!.elements.size)
        assertEquals(1, spec.skippedElementCount)
    }

    @Test
    fun `parses centered rectangles emitted in model diagrams`() {
        val spec = VisualDiagramSpec.fromJson(
            """{"version":1,"width":120,"height":75,"elements":[{"type":"rect","center":[48,38],"width":12,"height":8,"color":"primary","fill":"secondary"}]}""",
        )

        assertNotNull(spec)
        val rectangle = spec!!.elements.single() as VisualDiagramElement.Rectangle
        assertEquals(42f, rectangle.x)
        assertEquals(34f, rectangle.y)
        assertEquals(12f, rectangle.width)
        assertEquals(8f, rectangle.height)
    }

    @Test
    fun `parses explicit circles and computes triangle incircles and circumcircles`() {
        val spec = VisualDiagramSpec.fromJson(
            """{"version":1,"width":100,"height":100,"elements":[{"type":"circle","center":[50,50],"radius":20},{"type":"incircle","triangle":[[20,20],[80,20],[50,80]],"color":"blue"},{"type":"circumcircle","triangle":[[20,20],[80,20],[50,80]],"color":"red"}]}""",
        )

        assertNotNull(spec)
        val circles = spec!!.elements.map { it as VisualDiagramElement.Circle }
        assertEquals(50f, circles[0].center.x)
        assertEquals(20f, circles[0].radius)
        assertEquals(50f, circles[1].center.x, 0.01f)
        assertEquals(38.6f, circles[1].center.y, 0.1f)
        assertEquals(18.5f, circles[1].radius, 0.1f)
        assertEquals(50f, circles[2].center.x, 0.01f)
        assertEquals(42.5f, circles[2].center.y, 0.01f)
        assertEquals(37.5f, circles[2].radius, 0.01f)
    }

    @Test
    fun `drops degenerate and out of bounds constructed circles`() {
        assertNull(
            VisualDiagramSpec.fromJson(
                """{"version":1,"width":100,"height":100,"elements":[{"type":"incircle","triangle":[[20,20],[50,50],[80,80]]}]}""",
            )
        )
        assertNull(
            VisualDiagramSpec.fromJson(
                """{"version":1,"width":100,"height":100,"elements":[{"type":"circumcircle","triangle":[[10,10],[90,10],[50,20]]}]}""",
            )
        )
    }

    @Test
    fun `rejects executable shapes invalid coordinates and too many elements`() {
        assertNull(VisualDiagramSpec.fromJson("""{"version":1,"width":100,"height":70,"elements":[{"type":"script","code":"alert(1)"}]}"""))
        assertNull(VisualDiagramSpec.fromJson("""{"version":1,"width":100,"height":70,"elements":[{"type":"line","from":[-1,4],"to":[2,3]}]}"""))
        val manyElements = (1..129).joinToString(",") { "{\"type\":\"line\",\"from\":[0,0],\"to\":[1,1]}" }
        assertNull(VisualDiagramSpec.fromJson("""{"version":1,"width":100,"height":70,"elements":[$manyElements]}"""))
    }

    @Test
    fun `supports surface none and null fills plus embedded shape labels`() {
        val spec = VisualDiagramSpec.fromJson(
            """{"version":1,"width":120,"height":80,"elements":[
                {"type":"rect","center":[60,40],"width":30,"height":16,"fill":"surface","label":"R0","labelColor":"primary"},
                {"type":"circle","center":[20,20],"radius":10,"fill":"none","label":"A"},
                {"type":"polygon","points":[[80,20],[100,20],[90,40]],"fill":null,"label":"B"}
            ]}""",
        )

        assertNotNull(spec)
        val elements = spec!!.elements
        assertEquals(3, elements.size)
        val rect = elements[0] as VisualDiagramElement.Rectangle
        assertEquals(VisualDiagramColor.SURFACE, rect.fillColor)
        assertEquals("R0", rect.label)
        assertEquals(VisualDiagramColor.PRIMARY, rect.labelColor)
        val circle = elements[1] as VisualDiagramElement.Circle
        assertNull(circle.fillColor)
        assertEquals("A", circle.label)
        val polygon = elements[2] as VisualDiagramElement.Shape
        assertNull(polygon.fillColor)
        assertEquals("B", polygon.label)
    }

    @Test
    fun `resolves soft opaque fill tints with readable text contrast in light and dark themes`() {
        val sakuraLight = lightColorScheme(
            primary = Color(0xFF8E4955),
            secondary = Color(0xFF76565A),
            tertiary = Color(0xFF785831),
            error = Color(0xFFBA1A1A),
            surface = Color(0xFFFFF8F7),
            onSurface = Color(0xFF22191A),
            surfaceContainerLow = Color(0xFFFFF0F1),
            surfaceContainerHigh = Color(0xFFF6E4E5),
            surfaceContainerHighest = Color(0xFFF0DEDF),
        )
        val sakuraDark = darkColorScheme(
            primary = Color(0xFFFFB2BC),
            secondary = Color(0xFFE5BDC1),
            tertiary = Color(0xFFEABF8F),
            error = Color(0xFFFFB4AB),
            surface = Color(0xFF1A1112),
            onSurface = Color(0xFFF0DEDF),
            surfaceContainerLow = Color(0xFF22191A),
            surfaceContainerHigh = Color(0xFF312828),
            surfaceContainerHighest = Color(0xFF3D3233),
        )

        VisualDiagramColor.entries.forEach { fill ->
            val lightFill = resolveDiagramFillColor(fill, sakuraLight, sakuraLight.surfaceContainerLow)
            assertEquals(1f, lightFill.alpha, 0.001f)
            assertTrue(
                "Light fill $fill should remain readable with onSurface text",
                diagramContrastRatio(sakuraLight.onSurface, lightFill) >= 4.5f,
            )

            val darkFill = resolveDiagramFillColor(fill, sakuraDark, sakuraDark.surfaceContainerLow)
            assertEquals(1f, darkFill.alpha, 0.001f)
            assertTrue(
                "Dark fill $fill should remain readable with onSurface text",
                diagramContrastRatio(sakuraDark.onSurface, darkFill) >= 4.5f,
            )
        }

        // 低对比度文字色会自动兜底到高对比色
        val fallback = ensureReadableDiagramTextColor(
            preferred = Color(0xFF6E5659),
            background = Color(0xFF76565A),
            colors = sakuraLight,
        )
        assertTrue(diagramContrastRatio(fallback, Color(0xFF76565A)) >= 4.5f)
    }

    @Test
    fun `auto fits slightly overflowing hyperbola curves and large-canvas lines without dropping`() {
        val curveSpec = VisualDiagramSpec.fromJson(
            """{"version":2,"width":340,"height":224,"elements":[
                {"type":"curve","from":[66,22],"control":[164,127],"to":[66,232],"color":"blue","strokeWidth":2},
                {"type":"curve","from":[274,22],"control":[176,127],"to":[274,232],"color":"blue","strokeWidth":2}
            ]}""",
        )
        assertNotNull(curveSpec)
        assertEquals(0, curveSpec!!.skippedElementCount)
        assertEquals(2, curveSpec.elements.size)
        assertTrue(curveSpec.height > 224f)

        val lineSpec = VisualDiagramSpec.fromJson(
            """{"version":2,"width":365,"height":265,"elements":[
                {"type":"line","from":[287.47,72],"to":[193.98,280],"color":"blue","strokeWidth":2},
                {"type":"line","from":[65,122],"to":[193.98,280],"color":"red","dashed":true,"strokeWidth":2}
            ]}""",
        )
        assertNotNull(lineSpec)
        assertEquals(0, lineSpec!!.skippedElementCount)
        assertEquals(2, lineSpec.elements.size)
        assertTrue(lineSpec.height > 265f)
    }

    @Test
    fun `accepts borderless filled rect empty text flat polyline axes default and align aliases`() {
        val spec = VisualDiagramSpec.fromJson(
            """{"version":2,"width":600,"height":400,"elements":[
                {"type":"rect","x":70,"y":7,"width":39,"height":79,"fill":"green","color":"none"},
                {"type":"text","at":[32,51],"text":"","color":"text"},
                {"type":"text","at":[40,51],"text":"L","align":"left","color":"black"},
                {"type":"polyline","points":[22,54,30,55,37,58,43,63],"color":"red","strokeWidth":2},
                {"type":"axes","center":[300,200]}
            ]}""",
        )
        assertNotNull(spec)
        assertEquals(
            buildString {
                append("skipped=").append(spec!!.skippedElementCount)
                append(" elements=").append(spec.elements.map { it::class.simpleName })
                append(" rect=").append(VisualDiagramSpec.fromJson("""{"version":2,"width":600,"height":400,"elements":[{"type":"rect","x":70,"y":7,"width":39,"height":79,"fill":"green","color":"none"}]}""")?.skippedElementCount)
                append(" emptyText=").append(VisualDiagramSpec.fromJson("""{"version":2,"width":600,"height":400,"elements":[{"type":"text","at":[32,51],"text":"","color":"text"},{"type":"text","at":[40,51],"text":"L","align":"left","color":"black"}]}""")?.skippedElementCount)
                append(" poly=").append(VisualDiagramSpec.fromJson("""{"version":2,"width":600,"height":400,"elements":[{"type":"polyline","points":[22,54,30,55,37,58,43,63],"color":"red","strokeWidth":2}]}""")?.skippedElementCount)
                append(" axes=").append(VisualDiagramSpec.fromJson("""{"version":2,"width":600,"height":400,"elements":[{"type":"axes","center":[300,200]}]}""")?.skippedElementCount)
            },
            0L,
            spec!!.skippedElementCount.toLong(),
        )
        val rect = spec.elements.filterIsInstance<VisualDiagramElement.Rectangle>().single()
        assertEquals(VisualDiagramColor.NONE, rect.color)
        assertEquals(VisualDiagramColor.GREEN, rect.fillColor)
        val label = spec.elements.filterIsInstance<VisualDiagramElement.Label>().single()
        assertEquals(VisualDiagramElement.Alignment.START, label.alignment)
        assertEquals(VisualDiagramColor.TEXT, label.color)
        assertTrue(spec.elements.filterIsInstance<VisualDiagramElement.Shape>().any { it.points.size == 4 })
    }
}
