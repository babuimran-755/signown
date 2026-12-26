package app.signown.cv

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import kotlin.math.max

/** Turns finger or stylus strokes into the same kind of transparent bitmap a scan produces. */
object InkDrawing {
    /** A smooth path through the points of one stroke. */
    fun smoothPath(stroke: List<PointF>): Path = Path().apply {
        val first = stroke.firstOrNull() ?: return@apply
        moveTo(first.x, first.y)
        if (stroke.size == 1) {
            lineTo(first.x + 0.1f, first.y) // A tap still leaves a dot.
            return@apply
        }
        for (i in 1 until stroke.size) {
            val previous = stroke[i - 1]
            val point = stroke[i]
            quadTo(previous.x, previous.y, (previous.x + point.x) / 2f, (previous.y + point.y) / 2f)
        }
        lineTo(stroke.last().x, stroke.last().y)
    }

    fun render(strokes: List<List<PointF>>, strokeWidth: Float, inkRgb: Int, targetWidth: Int = 1200): Bitmap {
        val points = strokes.flatten()
        require(points.isNotEmpty()) { "Draw your signature first." }
        val left = points.minOf { it.x } - strokeWidth
        val top = points.minOf { it.y } - strokeWidth
        val width = points.maxOf { it.x } + strokeWidth - left
        val height = points.maxOf { it.y } + strokeWidth - top
        val scale = targetWidth / max(width, height)

        val bitmap = Bitmap.createBitmap(
            max(1, (width * scale).toInt()),
            max(1, (height * scale).toInt()),
            Bitmap.Config.ARGB_8888,
        )
        val canvas = Canvas(bitmap)
        canvas.scale(scale, scale)
        canvas.translate(-left, -top)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            this.strokeWidth = strokeWidth
            color = Color.rgb(inkRgb shr 16 and 0xFF, inkRgb shr 8 and 0xFF, inkRgb and 0xFF)
        }
        strokes.filter { it.isNotEmpty() }.forEach { canvas.drawPath(smoothPath(it), paint) }
        return bitmap
    }
}
