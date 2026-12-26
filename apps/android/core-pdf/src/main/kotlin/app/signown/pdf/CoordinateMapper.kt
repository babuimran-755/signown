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

    /** Inverse of [toPdfRect]: where a rectangle in PDF points appears on the displayed page. */
    fun toPlacement(
        rect: PdfRectPoints,
        pageIndex: Int,
        boxLowerLeftX: Float,
        boxLowerLeftY: Float,
        boxWidth: Float,
        boxHeight: Float,
        pageRotationDeg: Int,
    ): NormalizedPlacement {
        val x = (rect.x - boxLowerLeftX) / boxWidth
        val y = (rect.y - boxLowerLeftY) / boxHeight
        val w = rect.width / boxWidth
        val h = rect.height / boxHeight
        return when (((pageRotationDeg % 360) + 360) % 360) {
            90 -> NormalizedPlacement(pageIndex, left = y, top = x, width = h, height = w)
            180 -> NormalizedPlacement(pageIndex, left = 1f - x - w, top = y, width = w, height = h)
            270 -> NormalizedPlacement(pageIndex, left = 1f - y - h, top = 1f - x - w, width = h, height = w)
            else -> NormalizedPlacement(pageIndex, left = x, top = 1f - y - h, width = w, height = h)
        }
    }
}
