package app.signown.pdf

/**
 * Axis-aligned rectangle in PDF user-space points (bottom-left origin relative to CropBox).
 */
data class PdfRectPoints(
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
)

/**
 * Converts normalized UI coordinates (top-left origin, [0f..1f] on the displayed rotated page)
 * into unrotated PDF page points (bottom-left origin relative to CropBox).
 */
object CoordinateMapper {
    fun toPdfRect(
        placement: NormalizedPlacement,
        boxLowerLeftX: Float,
        boxLowerLeftY: Float,
        boxWidth: Float,
        boxHeight: Float,
        pageRotationDeg: Int,
    ): PdfRectPoints {
        val rot = ((pageRotationDeg % 360) + 360) % 360
        return when (rot) {
            90 -> {
                val x = boxLowerLeftX + placement.top * boxWidth
                val y = boxLowerLeftY + placement.left * boxHeight
                val w = placement.height * boxWidth
                val h = placement.width * boxHeight
                PdfRectPoints(x, y, w, h)
            }
            180 -> {
                val x = boxLowerLeftX + (1f - placement.left - placement.width) * boxWidth
                val y = boxLowerLeftY + placement.top * boxHeight
                PdfRectPoints(x, y, placement.width * boxWidth, placement.height * boxHeight)
            }
            270 -> {
                val x = boxLowerLeftX + (1f - placement.top - placement.height) * boxWidth
                val y = boxLowerLeftY + (1f - placement.left - placement.width) * boxHeight
                val w = placement.height * boxWidth
                val h = placement.width * boxHeight
                PdfRectPoints(x, y, w, h)
            }
            else -> {
                val x = boxLowerLeftX + placement.left * boxWidth
                val y = boxLowerLeftY + (1f - placement.top - placement.height) * boxHeight
                PdfRectPoints(x, y, placement.width * boxWidth, placement.height * boxHeight)
            }
        }
    }
}
