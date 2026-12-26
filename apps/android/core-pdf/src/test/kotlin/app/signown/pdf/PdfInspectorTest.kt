package app.signown.pdf

import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDSignatureField
import com.tom_roush.pdfbox.util.Matrix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PdfInspectorTest {
    @get:Rule
    val tempDir = TemporaryFolder()

    @Before
    fun loadPdfFonts() {
        PDFBoxResourceLoader.init(RuntimeEnvironment.getApplication())
    }

    private val a4 = PDRectangle.A4

    /** Lines are (x, y from the top, text) in points on an A4 page. */
    private fun pdf(vararg lines: Triple<Float, Float, String>, edit: (PDDocument) -> Unit = {}): File {
        val file = tempDir.newFile()
        PDDocument().use { doc ->
            val page = PDPage(a4)
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                for ((x, y, text) in lines) {
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 11f)
                    cs.newLineAtOffset(x, a4.height - y)
                    cs.showText(text)
                    cs.endText()
                }
            }
            edit(doc)
            doc.save(file)
        }
        return file
    }

    private fun NormalizedPlacement.centreX() = (left + width / 2) * a4.width
    private fun NormalizedPlacement.bottomY() = (top + height) * a4.height

    @Test
    fun placesSignatureOnTheLineBesideItsLabel() {
        val spot = PdfInspector.inspect(pdf(Triple(60f, 700f, "Teacher Signature:____________________"))).spots.single()
        assertEquals(SpotKind.SIGNATURE, spot.kind)
        assertEquals("Teacher Signature", spot.label)
        assertEquals(702f, spot.placement.bottomY(), 3f)
        assertTrue("sits right of the label", spot.placement.left * a4.width > 150f)
    }

    @Test
    fun prefersTheSignersOwnColumnAndSeparatesStampFromSignature() {
        val file = pdf(
            Triple(50f, 680f, "____________________"),
            Triple(50f, 696f, "Parent's Signature"),
            Triple(230f, 680f, "____________________"),
            Triple(230f, 696f, "Principal's Signature"),
            Triple(410f, 680f, "____________________"),
            Triple(410f, 696f, "Class Teacher's Signature"),
            Triple(60f, 560f, "Official Stamp:"),
        )
        val spots = PdfInspector.inspect(file, signerRole = "Class Teacher").spots
        val signatures = spots.filter { it.kind == SpotKind.SIGNATURE }
        assertEquals(
            listOf("Class Teacher's Signature", "Principal's Signature", "Parent's Signature"),
            signatures.map { it.label },
        )
        assertEquals(682f, signatures.first().placement.bottomY(), 3f)
        assertEquals(471f, signatures.first().placement.centreX(), 8f)
        assertEquals("Official Stamp", spots.single { it.kind == SpotKind.STAMP }.label)
        assertEquals("Principal's Signature", PdfInspector.inspect(file, "Principal").spots.first().label)
    }

    @Test
    fun ignoresSentencesThatMerelyMentionSignatures() {
        val file = pdf(
            Triple(50f, 200f, "The signature of a parent must be provided before the trip."),
            Triple(50f, 220f, "Please design your seal carefully and return the paper form."),
        )
        val result = PdfInspector.inspect(file)
        assertEquals(emptyList<SignatureSpot>(), result.spots)
        val blank = result.blankArea!!
        assertTrue("falls back to the empty bottom right", blank.top > 0.8f && blank.left > 0.6f)
    }

    @Test
    fun followsPageRotation() {
        val file = pdf { doc ->
            val page = doc.getPage(0)
            page.rotation = 90
            PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                // Upright, 100pt from the left and 500pt from the top of the displayed landscape page.
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 11f)
                cs.setTextMatrix(Matrix.getRotateInstance(Math.PI / 2, 500f, 100f))
                cs.showText("Signature: ______________________")
                cs.endText()
            }
        }
        val placement = PdfInspector.inspect(file).spots.single().placement
        val displayedWidth = a4.height
        val displayedHeight = a4.width
        assertEquals(502f, (placement.top + placement.height) * displayedHeight, 3f)
        assertTrue(placement.left * displayedWidth in 140f..200f)
    }

    @Test
    fun emptySignatureFieldsWinAndUseTheirOwnRectangle() {
        val file = pdf(Triple(60f, 700f, "Signature:")) { doc ->
            val form = PDAcroForm(doc).also { doc.documentCatalog.acroForm = it }
            val field = PDSignatureField(form)
            val widget = field.widgets.first()
            widget.rectangle = PDRectangle(300f, 100f, 150f, 50f)
            widget.page = doc.getPage(0)
            doc.getPage(0).annotations.add(widget)
            form.fields.add(field)
        }
        val result = PdfInspector.inspect(file)
        val best = result.spots.first().placement
        assertEquals(300f, best.left * a4.width, 1f)
        assertEquals(a4.height - 100f, best.bottomY(), 1f)
        assertEquals(2, result.spots.size)
        assertFalse(result.alreadySigned)
    }

    @Test
    fun refusesProtectedPdfs() {
        for (userPassword in listOf("", "secret")) {
            val file = pdf(Triple(60f, 700f, "Signature:")) { doc ->
                doc.protect(StandardProtectionPolicy("owner", userPassword, AccessPermission()))
            }
            assertThrows(ProtectedPdfException::class.java) { PdfInspector.inspect(file) }
        }
    }

    @Test
    fun handlesPagesWithoutText() {
        val result = PdfInspector.inspect(pdf())
        assertTrue(result.spots.isEmpty())
        assertNotNull(result.blankArea)
    }
}
