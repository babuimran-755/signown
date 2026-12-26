package app.signown.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoPlacementTest {
    private val a4 = 595f / 842f
    private val aspects = mapOf(
        ElementKind.SIGNATURE to 3f,
        ElementKind.STAMP to 1f,
        ElementKind.APPROVAL to 2.5f,
        ElementKind.QR to 1f,
    )

    private fun spot(kind: SpotKind, page: Int, left: Float, top: Float) =
        SignatureSpot(kind, "x", NormalizedPlacement(page, left, top, 0.24f, 0.05f), 10)

    private fun check(inspection: PdfInspection): Map<ElementKind, NormalizedPlacement> {
        val result = AutoPlacement.arrange(inspection, aspects)
        assertEquals(aspects.keys, result.keys)
        for ((kind, p) in result) {
            assertTrue("$kind $p", p.left >= 0f && p.top >= 0f && p.left + p.width <= 1.0001f && p.top + p.height <= 1.0001f)
            val shown = p.width / p.height * inspection.pageAspects[p.pageIndex]
            assertEquals("$kind keeps its shape", aspects.getValue(kind), shown, 0.01f)
        }
        return result
    }

    @Test
    fun usesDetectedSpotsOnTheirOwnPages() {
        val result = check(
            PdfInspection(
                listOf(a4, a4, a4),
                listOf(spot(SpotKind.SIGNATURE, 1, 0.6f, 0.8f), spot(SpotKind.STAMP, 2, 0.1f, 0.5f)),
                null,
                false,
            ),
        )
        assertEquals(1, result.getValue(ElementKind.SIGNATURE).pageIndex)
        assertEquals(2, result.getValue(ElementKind.STAMP).pageIndex)
        assertEquals(1, result.getValue(ElementKind.QR).pageIndex)
    }

    @Test
    fun staysOnThePageForEveryCornerAndPageShape() {
        for (left in listOf(0f, 0.4f, 0.76f)) for (top in listOf(0f, 0.5f, 0.95f)) for (aspect in listOf(a4, 1 / a4)) {
            check(PdfInspection(listOf(aspect), listOf(spot(SpotKind.SIGNATURE, 0, left, top)), null, false))
        }
        check(PdfInspection(listOf(a4), emptyList(), null, false))
        assertTrue(AutoPlacement.arrange(PdfInspection(emptyList(), emptyList(), null, false), aspects).isEmpty())
    }
}
