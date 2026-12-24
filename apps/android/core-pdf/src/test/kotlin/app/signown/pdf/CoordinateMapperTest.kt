package app.signown.pdf

import org.junit.Assert.assertEquals
import org.junit.Test

class CoordinateMapperTest {
    private val eps = 0.01f

    @Test
    fun mapsUnrotatedA4WithCropBoxOffset() {
        val rect = CoordinateMapper.toPdfRect(
            placement = NormalizedPlacement(0, left = 0.1f, top = 0.2f, width = 0.3f, height = 0.1f),
            boxLowerLeftX = 10f,
            boxLowerLeftY = 20f,
            boxWidth = 600f,
            boxHeight = 800f,
            pageRotationDeg = 0,
        )
        assertEquals(70f, rect.x, eps)
        assertEquals(580f, rect.y, eps)
        assertEquals(180f, rect.width, eps)
        assertEquals(80f, rect.height, eps)
    }

    @Test
    fun mapsRotated90And270And180Pages() {
        val placement = NormalizedPlacement(0, left = 0.1f, top = 0.2f, width = 0.25f, height = 0.1f)

        val r90 = CoordinateMapper.toPdfRect(placement, 0f, 0f, 600f, 800f, 90)
        assertEquals(120f, r90.x, eps)
        assertEquals(80f, r90.y, eps)
        assertEquals(60f, r90.width, eps)
        assertEquals(200f, r90.height, eps)

        val r180 = CoordinateMapper.toPdfRect(placement, 0f, 0f, 600f, 800f, 180)
        assertEquals(390f, r180.x, eps)
        assertEquals(160f, r180.y, eps)
        assertEquals(150f, r180.width, eps)
        assertEquals(80f, r180.height, eps)

        val r270 = CoordinateMapper.toPdfRect(placement, 0f, 0f, 600f, 800f, 270)
        assertEquals(420f, r270.x, eps)
        assertEquals(520f, r270.y, eps)
        assertEquals(60f, r270.width, eps)
        assertEquals(200f, r270.height, eps)
    }

    @Test
    fun normalizesNegativeAndOverflowRotation() {
        val placement = NormalizedPlacement(0, left = 0.1f, top = 0.2f, width = 0.2f, height = 0.1f)
        val rNeg90 = CoordinateMapper.toPdfRect(placement, 0f, 0f, 500f, 700f, -90)
        val r270 = CoordinateMapper.toPdfRect(placement, 0f, 0f, 500f, 700f, 270)
        assertEquals(r270, rNeg90)
    }
}
