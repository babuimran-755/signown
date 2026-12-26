package app.signown.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlacementMathTest {
    private val eps = 0.0001f
    private val box = NormalizedPlacement(2, left = 0.2f, top = 0.3f, width = 0.4f, height = 0.1f)

    private fun assertOnPage(p: NormalizedPlacement) {
        assertTrue("$p", p.left >= -eps && p.top >= -eps && p.left + p.width <= 1 + eps && p.top + p.height <= 1 + eps)
        assertTrue("$p", p.width > 0 && p.height > 0)
    }

    @Test
    fun moveStopsAtPageEdges() {
        assertEquals(0.6f, PlacementMath.move(box, 5f, 0f).left, eps)
        assertEquals(0.9f, PlacementMath.move(box, 0f, 5f).top, eps)
        assertEquals(0f, PlacementMath.move(box, -5f, -5f).left, eps)
    }

    @Test
    fun resizeKeepsShapeAndStaysOnPage() {
        for (dx in listOf(-2f, -0.1f, 0.05f, 2f)) for (dy in listOf(-2f, -0.1f, 0.05f, 2f)) {
            for (ratio in listOf(0.2f, 1f, 4f)) {
                val start = PlacementMath.fitInside(box, ratio)
                val resized = PlacementMath.resize(start, dx, dy, ratio)
                assertOnPage(resized)
                assertEquals(ratio, resized.width / resized.height, ratio * 0.001f)
            }
            assertOnPage(PlacementMath.resize(box, dx, dy, null))
        }
    }

    @Test
    fun fitInsideKeepsShapeAndRestsOnTheLine() {
        val wide = PlacementMath.fitInside(box, 10f)
        assertEquals(0.4f, wide.width, eps)
        assertEquals(0.4f, wide.top + wide.height, eps)
        val tall = PlacementMath.fitInside(box, 1f)
        assertEquals(0.1f, tall.width, eps)
        assertEquals(0.4f, tall.left + tall.width / 2, eps)
        assertEquals(2, tall.pageIndex)
    }

    @Test
    fun placementSurvivesARoundTripThroughPdfSpaceAtEveryRotation() {
        for (rotation in listOf(0, 90, 180, 270, -90)) {
            val rect = CoordinateMapper.toPdfRect(box, 10f, 20f, 600f, 800f, rotation)
            val back = CoordinateMapper.toPlacement(rect, 2, 10f, 20f, 600f, 800f, rotation)
            assertEquals(box.left, back.left, eps)
            assertEquals(box.top, back.top, eps)
            assertEquals(box.width, back.width, eps)
            assertEquals(box.height, back.height, eps)
        }
    }
}
