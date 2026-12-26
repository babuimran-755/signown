package app.signown.pdf

import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDSignatureField
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.io.File
import java.io.IOException
import java.io.Writer

class PdfInspection(
    /** Displayed width / height of every page. */
    val pageAspects: List<Float>,
    /** Best first. May include places on several pages. */
    val spots: List<SignatureSpot>,
    /** An empty area on the last page, for documents without a labelled place. */
    val blankArea: NormalizedPlacement?,
    /** Stamping rewrites the file, which breaks any digital signature already inside it. */
    val alreadySigned: Boolean,
)

class ProtectedPdfException :
    IOException("This PDF is password-protected. Save an unprotected copy and pick that instead.")

/** Reads a PDF once, on the device, to find out where to sign and whether signing is safe. */
object PdfInspector {
    /** Signature places are nearly always near the start or the end, so skip the middle of books. */
    private const val PAGES_FROM_EACH_END = 25

    fun inspect(file: File, signerRole: String = ""): PdfInspection {
        val document = try {
            PDDocument.load(file)
        } catch (_: InvalidPasswordException) {
            throw ProtectedPdfException()
        }
        document.use { doc ->
            if (doc.isEncrypted) throw ProtectedPdfException()
            val count = doc.numberOfPages
            val spots = formFieldSpots(doc).toMutableList()
            var lastPageWords = emptyList<PageWord>()
            for (index in 0 until count) {
                if (index in PAGES_FROM_EACH_END until count - PAGES_FROM_EACH_END) continue
                val words = pageWords(doc, index)
                val (width, height) = displayedSize(doc, index)
                spots += SignatureSpotDetector.detect(words, index, width, height, signerRole)
                if (index == count - 1) lastPageWords = words
            }
            val blankArea = if (count == 0) {
                null
            } else {
                val (width, height) = displayedSize(doc, count - 1)
                SignatureSpotDetector.findBlankArea(lastPageWords, count - 1, width, height)
            }
            return PdfInspection(
                pageAspects = List(count) { displayedSize(doc, it).let { (width, height) -> width / height } },
                spots = spots.sortedByDescending { it.score },
                blankArea = blankArea,
                alreadySigned = doc.signatureDictionaries.isNotEmpty(),
            )
        }
    }

    private fun displayedSize(doc: PDDocument, index: Int): Pair<Float, Float> {
        val page = doc.getPage(index)
        val box = page.cropBox
        return if (page.rotation % 180 == 0) box.width to box.height else box.height to box.width
    }

    /** Empty signature fields are an explicit instruction from the author, so they rank first. */
    private fun formFieldSpots(doc: PDDocument): List<SignatureSpot> {
        val form = doc.documentCatalog.acroForm ?: return emptyList()
        val pageOfWidget = HashMap<COSDictionary, Int>()
        doc.pages.forEachIndexed { index, page ->
            page.annotations.forEach { pageOfWidget[it.cosObject] = index }
        }
        return form.fieldTree.filterIsInstance<PDSignatureField>()
            .filter { it.signature == null }
            .flatMap { field ->
                field.widgets.mapNotNull { widget ->
                    val index = pageOfWidget[widget.cosObject] ?: return@mapNotNull null
                    val rect = widget.rectangle ?: return@mapNotNull null
                    if (rect.width < 10f || rect.height < 5f) return@mapNotNull null
                    val page = doc.getPage(index)
                    val box = page.cropBox
                    SignatureSpot(
                        kind = SpotKind.SIGNATURE,
                        label = field.alternateFieldName ?: "Signature field",
                        placement = CoordinateMapper.toPlacement(
                            PdfRectPoints(rect.lowerLeftX, rect.lowerLeftY, rect.width, rect.height),
                            index,
                            box.lowerLeftX,
                            box.lowerLeftY,
                            box.width,
                            box.height,
                            page.rotation,
                        ),
                        score = 30,
                    )
                }
            }
    }

    private fun pageWords(doc: PDDocument, index: Int): List<PageWord> {
        val words = mutableListOf<PageWord>()
        val stripper = object : PDFTextStripper() {
            override fun writeString(text: String, textPositions: List<TextPosition>) {
                words += splitWords(textPositions)
            }
        }
        stripper.sortByPosition = true
        stripper.startPage = index + 1
        stripper.endPage = index + 1
        stripper.writeText(doc, DiscardingWriter)
        return words
    }

    /** "Signature:______" arrives as one word; separate the label from the line. */
    private fun splitWords(positions: List<TextPosition>): List<PageWord> {
        val groups = mutableListOf<MutableList<TextPosition>>()
        var previousIsLine: Boolean? = null
        for (position in positions) {
            val text = position.unicode
            if (text.isNullOrBlank()) {
                previousIsLine = null
                continue
            }
            val isLine = text.all(SignatureSpotDetector::isLineCharacter)
            if (isLine != previousIsLine) groups += mutableListOf<TextPosition>()
            groups.last() += position
            previousIsLine = isLine
        }
        return groups.map { group ->
            // getX/getY are already in displayed orientation with a top-left origin.
            PageWord(
                text = group.joinToString("") { it.unicode },
                left = group.minOf { it.x },
                top = group.minOf { it.y - it.fontSizeInPt.coerceIn(4f, 40f) * 0.8f },
                right = group.maxOf { it.x + it.width },
                bottom = group.maxOf { it.y },
            )
        }
    }

    private object DiscardingWriter : Writer() {
        override fun write(buffer: CharArray, offset: Int, length: Int) = Unit
        override fun flush() = Unit
        override fun close() = Unit
    }
}
