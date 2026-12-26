package app.signown.pdf

import kotlin.math.max
import kotlin.math.min

/**
 * Moving, resizing and fitting boxes in normalized page space. Every result stays on the page.
 *
 * [ratio] is always the box's width / height *in normalized units*. Because pages are not square
 * that differs from the image's own shape; convert with [normalizedRatio].
 */
object PlacementMath {
    const val MIN_SIZE = 0.03f

    fun normalizedRatio(imageAspect: Float, pageAspect: Float): Float = imageAspect / pageAspect

    fun move(box: NormalizedPlacement, dx: Float, dy: Float): NormalizedPlacement =
        keepOnPage(box.copy(left = box.left + dx, top = box.top + dy))

    /** Resizes from the bottom-right corner. With a [ratio] the shape is kept, so nothing distorts. */
    fun resize(box: NormalizedPlacement, dx: Float, dy: Float, ratio: Float?): NormalizedPlacement {
        val maxWidth = 1f - box.left
        val maxHeight = 1f - box.top
        if (ratio == null) {
            return box.copy(
                width = (box.width + dx).coerceIn(min(MIN_SIZE, maxWidth), maxWidth),
                height = (box.height + dy).coerceIn(min(MIN_SIZE, maxHeight), maxHeight),
            )
        }
        // Follow whichever direction the finger moved further, measured in width.
        val growth = if (kotlin.math.abs(dx) >= kotlin.math.abs(dy * ratio)) dx else dy * ratio
        val largest = min(maxWidth, maxHeight * ratio)
        val smallest = min(max(MIN_SIZE, MIN_SIZE * ratio), largest)
        val width = (box.width + growth).coerceIn(smallest, largest)
        return box.copy(width = width, height = width / ratio)
    }

    /** The largest box of shape [ratio] inside [area], centred and resting on its bottom edge. */
    fun fitInside(area: NormalizedPlacement, ratio: Float): NormalizedPlacement {
        val width = min(area.width, area.height * ratio)
        val height = width / ratio
        return keepOnPage(
            area.copy(
                left = area.left + (area.width - width) / 2f,
                top = area.top + area.height - height,
                width = width,
                height = height,
            ),
        )
    }

    private fun keepOnPage(box: NormalizedPlacement): NormalizedPlacement = box.copy(
        left = box.left.coerceIn(0f, max(0f, 1f - box.width)),
        top = box.top.coerceIn(0f, max(0f, 1f - box.height)),
    )
}
