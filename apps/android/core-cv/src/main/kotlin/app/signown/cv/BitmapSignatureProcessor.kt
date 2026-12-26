package app.signown.cv

import android.graphics.Bitmap
import android.graphics.Color
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.min

enum class InkPreset(val label: String, val tintRgb: Int?) {
    ORIGINAL("Original Ink", null),
    FOUNTAIN_BLUE("Fountain Blue", 0x0A2E5C),
    DEEP_BLACK("Deep Black", 0x111827),
}

class NoInkFoundException :
    Exception("No ink was found. Try better light, a darker pen, or raise the ink strength.")

fun Bitmap.toPng(): ByteArray = ByteArrayOutputStream().use { out ->
    compress(Bitmap.CompressFormat.PNG, 100, out)
    out.toByteArray()
}

/**
 * On-device signature extraction pipeline (zero server upload, zero OpenCV bloat):
 * 1. Downscales huge camera frames to max ~1400px width for fast processing.
 * 2. Computes local paper illumination using an O(W*H) integral-image box blur
 *    so shadows and yellowish lighting are removed evenly.
 * 3. Applies SignatureCleanup's soft alpha ramp for smooth anti-aliased strokes.
 * 4. Trims empty transparent margins with a small breathing margin.
 */
object BitmapSignatureProcessor {
    enum class Subject { SIGNATURE, STAMP }

    fun extractTransparentSignature(
        source: Bitmap,
        inkPreset: InkPreset = InkPreset.FOUNTAIN_BLUE,
        maxDimension: Int = 1400,
        strength: Float = SignatureCleanup.DEFAULT_STRENGTH,
        subject: Subject = Subject.SIGNATURE,
    ): Bitmap {
        val scaled = scaleDownIfNeeded(source, maxDimension)
        val w = scaled.width
        val h = scaled.height

        val pixels = IntArray(w * h)
        scaled.getPixels(pixels, 0, w, 0, 0, w, h)

        // Build integral image of pixel luminance (1-indexed padded by +1)
        val stride = w + 1
        val integral = DoubleArray(stride * (h + 1))
        for (y in 0 until h) {
            var rowSum = 0.0
            val srcOffset = y * w
            val dstOffset = (y + 1) * stride
            val prevOffset = y * stride
            for (x in 0 until w) {
                val c = pixels[srcOffset + x]
                val luma = 0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)
                rowSum += luma
                integral[dstOffset + x + 1] = integral[prevOffset + x + 1] + rowSum
            }
        }

        // The window must be much wider than the ink, or it reads the ink itself as paper. Pen strokes
        // are thin; stamps have solid areas, so they get a far wider window.
        val radius = when (subject) {
            Subject.SIGNATURE -> max(18, min(64, max(w, h) / 18))
            Subject.STAMP -> max(18, max(w, h) / 4)
        }
        val outPixels = IntArray(w * h)
        val config = SignatureCleanup.configFor(strength, inkPreset.tintRgb)

        var minX = w
        var minY = h
        var maxX = -1
        var maxY = -1

        for (y in 0 until h) {
            val y0 = max(0, y - radius)
            val y1 = min(h - 1, y + radius)
            val rowOffset = y * w
            for (x in 0 until w) {
                val x0 = max(0, x - radius)
                val x1 = min(w - 1, x + radius)
                val count = ((x1 - x0 + 1) * (y1 - y0 + 1)).toFloat()
                val sum =
                    integral[(y1 + 1) * stride + (x1 + 1)] -
                        integral[y0 * stride + (x1 + 1)] -
                        integral[(y1 + 1) * stride + x0] +
                        integral[y0 * stride + x0]
                val localPaperLuma = (sum / count).toFloat()

                val argb = SignatureCleanup.pixelToTransparentInk(
                    argb = pixels[rowOffset + x],
                    localPaperLuminance = localPaperLuma,
                    config = config,
                )
                outPixels[rowOffset + x] = argb
                if ((argb ushr 24) > 24) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }

        val fullOut = Bitmap.createBitmap(outPixels, w, h, Bitmap.Config.ARGB_8888)
        if (maxX < minX || maxY < minY) {
            throw NoInkFoundException()
        }
        val pad = max(8, min(28, max(maxX - minX, maxY - minY) / 20))
        val cropX = max(0, minX - pad)
        val cropY = max(0, minY - pad)
        val cropW = min(w - cropX, (maxX - minX + 1) + pad * 2)
        val cropH = min(h - cropY, (maxY - minY + 1) + pad * 2)
        return Bitmap.createBitmap(fullOut, cropX, cropY, cropW, cropH)
    }

    private fun scaleDownIfNeeded(src: Bitmap, maxDim: Int): Bitmap {
        val largest = max(src.width, src.height)
        if (largest <= maxDim) return src
        val ratio = maxDim.toFloat() / largest.toFloat()
        return Bitmap.createScaledBitmap(
            src,
            max(1, (src.width * ratio).toInt()),
            max(1, (src.height * ratio).toInt()),
            true,
        )
    }
}
