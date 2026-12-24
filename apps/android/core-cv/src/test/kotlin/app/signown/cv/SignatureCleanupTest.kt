package app.signown.cv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SignatureCleanupTest {
    @Test
    fun oneTimeCodeExcludesAmbiguousCharacters() {
        repeat(50) {
            val code = OneTimeCodeGenerator.generate()
            assertEquals(6, code.length)
            assertFalse("Code should not contain 0/O/1/I: $code", code.any { it in "0O1I" })
        }
    }

    @Test
    fun lightPaperBecomesFullyTransparent() {
        val pixel = SignatureCleanup.pixelToTransparentInk(
            argb = 0xFFFFFFFF.toInt(),
            localPaperLuminance = 250f,
        )
        assertEquals(0x00000000, pixel)
    }

    @Test
    fun darkInkBecomesFullyOpaqueAndAppliesTint() {
        val pixel = SignatureCleanup.pixelToTransparentInk(
            argb = 0xFF101010.toInt(),
            localPaperLuminance = 240f,
            config = SignatureCleanup.CleanupConfig(inkTintRgb = 0xFF0A2E5C.toInt()),
        )
        assertEquals(0xFF, (pixel ushr 24) and 0xFF)
        assertEquals(0x0A2E5C, pixel and 0x00FFFFFF)
    }

    @Test
    fun antiAliasedStrokeGetsIntermediateAlpha() {
        val pixel = SignatureCleanup.pixelToTransparentInk(
            argb = 0xFFB8B8B8.toInt(), // ~184/250 = 0.736 (between 0.62 and 0.88)
            localPaperLuminance = 250f,
        )
        val alpha = (pixel ushr 24) and 0xFF
        assertTrue("Expected soft alpha in (10, 245), got $alpha", alpha in 11..244)
    }
}
