package app.signown.pdf

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class SpotKind { SIGNATURE, STAMP }

/** A place on the page that looks meant for a signature or stamp. Best candidates score highest. */
data class SignatureSpot(
    val kind: SpotKind,
    val label: String,
    val placement: NormalizedPlacement,
    val score: Int,
)

/** A word as displayed: top-left origin, in points. [bottom] is the text baseline. */
data class PageWord(
    val text: String,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
)

/**
 * Finds signature and stamp places from the text printed on a page, such as
 * "Class Teacher's Signature: ________" or a line of underscores above "Principal".
 *
 * Works on text only. Scanned pages have none, so callers must offer manual placement as well.
 */
object SignatureSpotDetector {
    private const val SIGNATURE_WIDTH = 140f
    private const val SIGNATURE_HEIGHT = 42f
    private const val STAMP_SIZE = 90f
    private const val MAX_LABEL_WORDS = 6

    private val signatureLabel = Regex(
        "\\b(signature|signatures|signatory|sign here|signed by|(authori[sz]ed|approved|verified|checked|attested) by)\\b" +
            "|^sign(ed)?\\s*:?$",
        RegexOption.IGNORE_CASE,
    )
    private val stampLabel = Regex("\\b(stamp|seal)\\b", RegexOption.IGNORE_CASE)
    private val otherPeople = Regex("\\b(parent|guardian|father|mother|student|candidate|applicant|witness)", RegexOption.IGNORE_CASE)
    private val blankLine = Regex("[_.…\\-–—]{4,}|…{2,}")

    private data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        fun overlaps(o: Box) = left < o.right && o.left < right && top < o.bottom && o.top < bottom
    }

    private data class Segment(val words: List<PageWord>) {
        val box = Box(
            words.minOf { it.left },
            words.minOf { it.top },
            words.maxOf { it.right },
            words.maxOf { it.bottom },
        )
        val text = words.joinToString(" ") { it.text }
    }

    /** @param signerRole for example "Class Teacher"; labels naming this role are preferred. */
    fun detect(
        words: List<PageWord>,
        pageIndex: Int,
        pageWidth: Float,
        pageHeight: Float,
        signerRole: String = "",
    ): List<SignatureSpot> {
        val (rules, textWords) = words.partition { blankLine.matches(it.text) }
        val roleWords = signerRole.lowercase().split(Regex("\\W+")).filter { it.length > 2 }

        return segments(textWords, rules).flatMap { segment ->
            if (segment.words.size > MAX_LABEL_WORDS) return@flatMap emptyList()
            val kinds = buildList {
                if (signatureLabel.containsMatchIn(segment.text)) add(SpotKind.SIGNATURE)
                if (stampLabel.containsMatchIn(segment.text)) add(SpotKind.STAMP)
            }
            kinds.mapNotNull { kind ->
                val (box, onLine) = placeFor(segment, kind, textWords, rules, pageWidth, pageHeight)
                    ?: return@mapNotNull null
                var score = 10
                if (onLine) score += 4
                if (roleWords.any { segment.text.contains(it, ignoreCase = true) }) score += 6
                if (otherPeople.containsMatchIn(segment.text)) score -= 6
                SignatureSpot(
                    kind = kind,
                    label = segment.text.trimEnd(':', ' '),
                    placement = NormalizedPlacement(
                        pageIndex = pageIndex,
                        left = box.left / pageWidth,
                        top = box.top / pageHeight,
                        width = (box.right - box.left) / pageWidth,
                        height = (box.bottom - box.top) / pageHeight,
                    ),
                    score = score,
                )
            }
        }.sortedByDescending { it.score }
    }

    /** Fallback when nothing is labelled: the lowest empty area, preferring the right-hand side. */
    fun findBlankArea(
        words: List<PageWord>,
        pageIndex: Int,
        pageWidth: Float,
        pageHeight: Float,
    ): NormalizedPlacement? {
        val occupied = words.map { Box(it.left - 4f, it.top - 4f, it.right + 4f, it.bottom + 4f) }
        val margin = 36f
        var bottom = pageHeight - margin
        while (bottom - SIGNATURE_HEIGHT >= margin) {
            var left = pageWidth - margin - SIGNATURE_WIDTH
            while (left >= margin) {
                val box = Box(left, bottom - SIGNATURE_HEIGHT, left + SIGNATURE_WIDTH, bottom)
                if (occupied.none(box::overlaps)) {
                    return NormalizedPlacement(
                        pageIndex,
                        box.left / pageWidth,
                        box.top / pageHeight,
                        SIGNATURE_WIDTH / pageWidth,
                        SIGNATURE_HEIGHT / pageHeight,
                    )
                }
                left -= 24f
            }
            bottom -= 12f
        }
        return null
    }

    /** Splits each printed line into labels, so side-by-side signature columns stay separate. */
    private fun segments(textWords: List<PageWord>, rules: List<PageWord>): List<Segment> {
        val lines = mutableListOf<MutableList<PageWord>>()
        for (word in textWords.sortedBy { it.bottom }) {
            val line = lines.lastOrNull()
            if (line != null && sameLine(line.first(), word)) line += word else lines += mutableListOf(word)
        }
        return lines.flatMap { line ->
            val result = mutableListOf<MutableList<PageWord>>()
            for (word in line.sortedBy { it.left }) {
                val previous = result.lastOrNull()?.last()
                val split = previous == null ||
                    word.left - previous.right > 1.5f * (word.bottom - word.top) ||
                    rules.any { sameLine(it, word) && it.left >= previous.right - 1f && it.right <= word.left + 1f }
                if (split) result += mutableListOf(word) else result.last() += word
            }
            result.map(::Segment)
        }
    }

    private fun sameLine(a: PageWord, b: PageWord) =
        abs(a.bottom - b.bottom) <= 0.5f * max(a.bottom - a.top, b.bottom - b.top)

    /** Returns the chosen area and whether it rests on a printed line. */
    private fun placeFor(
        segment: Segment,
        kind: SpotKind,
        textWords: List<PageWord>,
        rules: List<PageWord>,
        pageWidth: Float,
        pageHeight: Float,
    ): Pair<Box, Boolean>? {
        val label = segment.box
        val lineHeight = label.bottom - label.top
        val w = if (kind == SpotKind.STAMP) STAMP_SIZE else SIGNATURE_WIDTH
        val h = if (kind == SpotKind.STAMP) STAMP_SIZE else SIGNATURE_HEIGHT

        fun onRule(rule: PageWord): Box {
            val width = min(max(rule.right - rule.left, 40f), w)
            val centre = (rule.left + rule.right) / 2f
            return Box(centre - width / 2f, rule.bottom + 2f - h, centre + width / 2f, rule.bottom + 2f)
        }

        val ruleBeside = rules
            .filter { sameLine(it, segment.words.last()) && it.left >= label.right - 1f }
            .minByOrNull { it.left }
            ?.takeIf { rule ->
                textWords.none { sameLine(it, rule) && it.left >= label.right && it.right <= rule.left }
            }
        val ruleAbove = rules
            .filter { it.left < label.right && label.left < it.right }
            .filter { label.bottom - it.bottom in lineHeight * 0.6f..lineHeight * 3.5f }
            .maxByOrNull { it.bottom }

        val centre = (label.left + label.right) / 2f
        val above = Box(centre - w / 2f, label.top - 3f - h, centre + w / 2f, label.top - 3f)
        val below = Box(centre - w / 2f, label.bottom + 5f, centre + w / 2f, label.bottom + 5f + h)
        val right = Box(label.right + 6f, label.bottom + 4f - h, label.right + 6f + w, label.bottom + 4f)

        val onLine = listOfNotNull(ruleBeside, ruleAbove).map { onRule(it) to true }
        val free = (if (segment.text.trimEnd().endsWith(":")) listOf(right, above, below) else listOf(above, right, below))
            .map { it to false }
        val candidates = (onLine + free).map { (box, line) -> shiftOntoPage(box, pageWidth, pageHeight) to line }

        // A little overlap with the line above is normal for handwriting, so ignore the top quarter.
        fun covers(box: Box) = textWords.count {
            val core = box.copy(top = box.top + (box.bottom - box.top) * 0.25f, bottom = box.bottom - 2f)
            core.overlaps(Box(it.left, it.top, it.right, it.bottom))
        }
        return candidates.firstOrNull { covers(it.first) == 0 } ?: candidates.minByOrNull { covers(it.first) }
    }

    private fun shiftOntoPage(box: Box, pageWidth: Float, pageHeight: Float): Box {
        val dx = max(0f, 4f - box.left) + min(0f, pageWidth - 4f - box.right)
        val dy = max(0f, 4f - box.top) + min(0f, pageHeight - 4f - box.bottom)
        return Box(box.left + dx, box.top + dy, box.right + dx, box.bottom + dy)
    }

    internal fun isLineCharacter(c: Char) = c in "_.…-–—"
}
