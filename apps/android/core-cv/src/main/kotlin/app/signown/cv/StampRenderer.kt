package app.signown.cv

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.sqrt

/** Draws stamps and approval text as transparent bitmaps. Text shrinks to fit, never overflows. */
object StampRenderer {
    private const val SIZE = 900
    private const val MIN_TEXT = 12f

    fun render(design: StampDesign, dateText: String): Bitmap = when (design.shape) {
        StampShape.ROUND -> renderRound(design, dateText)
        StampShape.RECTANGLE -> renderRectangle(design, dateText)
    }

    /** For example "APPROVED" above the signer's name, role and the date. */
    fun renderApproval(title: String, details: List<String>, color: StampColor = StampColor.BLACK): Bitmap {
        val titlePaint = textPaint(color, 64f, bold = true)
        val detailPaint = textPaint(color, 40f, bold = false)
        val lines = listOf(title to titlePaint) + details.filter(String::isNotBlank).map { it to detailPaint }
        val padding = 14f
        val width = lines.maxOf { (text, paint) -> paint.measureText(text) } + padding * 2
        val height = lines.sumOf { (_, paint) -> paint.fontSpacing.toDouble() }.toFloat() + padding * 2
        val bitmap = Bitmap.createBitmap(max(1, width.toInt() + 1), max(1, height.toInt() + 1), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        var top = padding
        for ((text, paint) in lines) {
            canvas.drawText(text, bitmap.width / 2f, top - paint.ascent(), paint)
            top += paint.fontSpacing
        }
        return bitmap
    }

    private fun renderRound(design: StampDesign, dateText: String): Bitmap {
        val bitmap = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val centre = SIZE / 2f
        val outer = centre - 14f
        val inner = outer - 150f
        canvas.drawCircle(centre, centre, outer, linePaint(design.color, 14f))
        canvas.drawCircle(centre, centre, outer - 22f, linePaint(design.color, 4f))
        canvas.drawCircle(centre, centre, inner, linePaint(design.color, 6f))

        // The institution runs over the top of the ring, the ID number under the bottom.
        val ringMiddle = (outer - 22f + inner) / 2f
        val hasId = design.idNumber.isNotBlank()
        drawArcText(canvas, design.institution.uppercase(), design.color, ringMiddle, if (hasId) 215f else 290f, top = true)
        if (hasId) drawArcText(canvas, design.idNumber, design.color, ringMiddle, 105f, top = false)

        val lines = buildList {
            // A long name reads better on two rows than shrunk below the role under it.
            val nameRows = splitLongName(design.holderName)
            nameRows.forEach { add(Line(it, if (nameRows.size > 1) 56f else 84f, bold = true)) }
            if (design.designation.isNotBlank()) add(Line(design.designation, 60f, bold = false))
            if (design.showDate) add(Line(dateText, 56f, bold = true))
        }
        drawCentredLines(canvas, lines, design.color, centre, centre) { distanceFromCentre ->
            // Width of the inner circle at this height.
            val r = inner - 26f
            2f * sqrt(max(0f, r * r - distanceFromCentre * distanceFromCentre))
        }
        return bitmap
    }

    private fun renderRectangle(design: StampDesign, dateText: String): Bitmap {
        val lines = buildList {
            add(Line(design.institution.uppercase(), 76f, bold = true))
            add(Line(design.holderName, 70f, bold = true))
            if (design.designation.isNotBlank()) add(Line(design.designation, 56f, bold = false))
            if (design.idNumber.isNotBlank()) add(Line(design.idNumber, 48f, bold = false))
            if (design.showDate) add(Line(dateText, 54f, bold = true))
        }
        val height = (lines.sumOf { it.size * 1.25 } + 110).toInt()
        val bitmap = Bitmap.createBitmap(SIZE, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val frame = RectF(10f, 10f, SIZE - 10f, height - 10f)
        canvas.drawRoundRect(frame, 28f, 28f, linePaint(design.color, 14f))
        frame.inset(20f, 20f)
        canvas.drawRoundRect(frame, 18f, 18f, linePaint(design.color, 4f))
        drawCentredLines(canvas, lines, design.color, SIZE / 2f, height / 2f) { SIZE - 100f }
        return bitmap
    }

    internal fun splitLongName(name: String): List<String> {
        val text = name.trim()
        if (text.length <= 18) return listOf(text)
        val space = text.indices.filter { text[it] == ' ' }
            .minByOrNull { kotlin.math.abs(it - text.length / 2) } ?: return listOf(text)
        return listOf(text.substring(0, space).trim(), text.substring(space).trim())
    }

    private class Line(val text: String, val size: Float, val bold: Boolean)

    private fun drawCentredLines(
        canvas: Canvas,
        lines: List<Line>,
        color: StampColor,
        centreX: Float,
        centreY: Float,
        widthAt: (Float) -> Float,
    ) {
        val spacing = 1.25f
        var top = centreY - lines.sumOf { (it.size * spacing).toDouble() }.toFloat() / 2f
        for (line in lines) {
            val rowHeight = line.size * spacing
            // The row's far edge is where a circle is narrowest.
            val distance = max(kotlin.math.abs(top - centreY), kotlin.math.abs(top + rowHeight - centreY))
            val paint = textPaint(color, line.size, line.bold)
            shrinkToFit(paint, line.text, widthAt(distance))
            val baseline = top + rowHeight / 2f - (paint.ascent() + paint.descent()) / 2f
            canvas.drawText(line.text, centreX, baseline, paint)
            top += rowHeight
        }
    }

    private fun drawArcText(
        canvas: Canvas,
        text: String,
        color: StampColor,
        radius: Float,
        maxSweepDegrees: Float,
        top: Boolean,
    ) {
        val paint = textPaint(color, 78f, bold = true)
        paint.letterSpacing = 0.06f
        val available = (2 * PI * radius * maxSweepDegrees / 360.0).toFloat()
        shrinkToFit(paint, text, available)
        // Put the middle of the letters, not their baseline, on the ring's centre line.
        val halfLetter = -(paint.ascent() + paint.descent()) / 2f
        val baselineRadius = if (top) radius - halfLetter else radius + halfLetter
        val centre = SIZE / 2f
        val oval = RectF(centre - baselineRadius, centre - baselineRadius, centre + baselineRadius, centre + baselineRadius)
        // Start opposite the text so centred text never crosses the ends of the path.
        val path = Path().apply { addArc(oval, if (top) 90f else 270f, if (top) 359.9f else -359.9f) }
        canvas.drawTextOnPath(text, path, 0f, 0f, paint)
    }

    private fun shrinkToFit(paint: Paint, text: String, maxWidth: Float) {
        val width = paint.measureText(text)
        if (width > maxWidth) paint.textSize = max(MIN_TEXT, paint.textSize * maxWidth / width * 0.98f)
    }

    private fun linePaint(color: StampColor, thickness: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = thickness
        this.color = opaque(color)
    }

    private fun textPaint(color: StampColor, size: Float, bold: Boolean) =
        Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            textSize = size
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.SANS_SERIF, if (bold) Typeface.BOLD else Typeface.NORMAL)
            this.color = opaque(color)
        }

    private fun opaque(color: StampColor) = Color.rgb(color.rgb shr 16 and 0xFF, color.rgb shr 8 and 0xFF, color.rgb and 0xFF)
}
