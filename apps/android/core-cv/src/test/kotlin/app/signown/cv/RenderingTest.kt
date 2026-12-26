package app.signown.cv

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RenderingTest {
    private fun Bitmap.alphaAt(x: Int, y: Int) = Color.alpha(getPixel(x, y))

    private fun Bitmap.inkCount(): Int {
        val pixels = IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) }
        return pixels.count { Color.alpha(it) > 128 }
    }

    /** Text may only touch the frame if it overflowed, so the gaps around it must stay empty. */
    @Test
    fun longTextNeverLeavesTheStamp() {
        val long = "Government Girls Higher Secondary School, Model Town, Lahore"
        val design = StampDesign(long, long, long, long)
        val round = StampRenderer.render(design, "26 Dec 2026")
        val centre = round.width / 2.0
        for (degree in 0 until 360) {
            val angle = Math.toRadians(degree.toDouble())
            // Just inside the inner ring, and between the two outer rings.
            for (radius in listOf(286 - 12.0, 436 - 14.0)) {
                val x = (centre + radius * Math.cos(angle)).toInt()
                val y = (centre + radius * Math.sin(angle)).toInt()
                assertEquals("angle $degree radius $radius", 0, round.alphaAt(x, y))
            }
        }
        val rectangle = StampRenderer.render(design.copy(shape = StampShape.RECTANGLE), "26 Dec 2026")
        for (y in 60 until rectangle.height - 60) assertEquals(0, rectangle.alphaAt(42, y))
    }

    @Test
    fun stampsAreTransparentAndUseTheChosenColour() {
        val stamp = StampRenderer.render(StampDesign("City School", "Ayesha Khan", color = StampColor.RED), "")
        assertEquals(0, stamp.alphaAt(0, 0))
        val ink = stamp.getPixel(stamp.width / 2, 14)
        assertEquals(StampColor.RED.rgb, ink and 0xFFFFFF)
    }

    @Test
    fun longNamesUseTwoRows() {
        assertEquals(listOf("Ayesha Khan"), StampRenderer.splitLongName("Ayesha Khan"))
        assertEquals(
            listOf("Muhammad Abdul", "Rahman Siddiqui"),
            StampRenderer.splitLongName("Muhammad Abdul Rahman Siddiqui"),
        )
        assertEquals(1, StampRenderer.splitLongName("Wolfeschlegelsteinhausen").size)
    }

    @Test
    fun approvalGrowsWithItsText() {
        val short = StampRenderer.renderApproval("Approved", listOf("A. Khan"))
        val long = StampRenderer.renderApproval("Approved", listOf("A. Khan", "", "Head of the Science Department"))
        assertTrue(long.width > short.width && long.height > short.height)
        assertTrue(long.inkCount() > 0)
    }

    @Test
    fun drawnSignatureIsTrimmedAndKeepsSingleTaps() {
        val strokes = listOf(
            listOf(PointF(300f, 300f), PointF(400f, 340f), PointF(500f, 300f)),
            listOf(PointF(520f, 280f)),
        )
        val bitmap = InkDrawing.render(strokes, 6f, 0x0A2E5C)
        assertEquals(1200, bitmap.width)
        assertTrue(bitmap.height < 500)
        assertTrue("the dot survives", bitmap.alphaAt(bitmap.width - 32, 32) > 200)
        assertThrows(IllegalArgumentException::class.java) { InkDrawing.render(emptyList(), 6f, 0) }
    }

    private fun shadedPaper(draw: (Canvas, Paint) -> Unit): Bitmap {
        val photo = Bitmap.createBitmap(1000, 700, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(photo)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        for (x in 0 until 1000) {
            val shade = 245 - x / 10 // One side of the page is in shadow.
            paint.color = Color.rgb(shade, shade, shade - 15)
            canvas.drawLine(x.toFloat(), 0f, x + 1f, 700f, paint)
        }
        paint.strokeWidth = 9f
        draw(canvas, paint)
        return photo
    }

    @Test
    fun scanDropsShadowedPaperAndTrimsToTheInk() {
        val photo = shadedPaper { canvas, paint ->
            paint.color = Color.rgb(20, 20, 60)
            canvas.drawLine(200f, 300f, 800f, 400f, paint)
        }
        val signature = BitmapSignatureProcessor.extractTransparentSignature(photo)
        assertTrue("trimmed to ${signature.width}x${signature.height}", signature.width in 600..680 && signature.height in 100..180)
        assertEquals(0, signature.alphaAt(2, signature.height - 3))
        assertThrows(NoInkFoundException::class.java) {
            BitmapSignatureProcessor.extractTransparentSignature(shadedPaper { _, _ -> })
        }
    }

    @Test
    fun scannedStampKeepsItsColourAndSolidAreas() {
        val photo = shadedPaper { canvas, paint ->
            paint.color = Color.rgb(150, 30, 30)
            canvas.drawCircle(500f, 350f, 90f, paint)
        }
        val stamp = BitmapSignatureProcessor.extractTransparentSignature(
            photo,
            InkPreset.ORIGINAL,
            subject = BitmapSignatureProcessor.Subject.STAMP,
        )
        val centre = stamp.getPixel(stamp.width / 2, stamp.height / 2)
        assertTrue("solid centre", Color.alpha(centre) > 200)
        assertEquals(150, Color.red(centre))
    }
}
