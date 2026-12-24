package app.signown.pdf

import android.content.Context
import android.graphics.BitmapFactory
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.util.Matrix
import java.io.File
import kotlin.math.PI

/**
 * Layer 1 PdfSigner implementation powered by PdfBox-Android (Apache 2.0).
 * Embeds the transparent signature PNG, a crisp verification QR code, and a compact
 * caption onto the chosen PDF page(s), saves the final PDF, and returns the SHA-256
 * digest computed strictly over the FINAL saved file bytes.
 *
 * Layer 2 (embedded CMS/PAdES /Type /Sig dictionary) plugs cleanly into this class
 * behind the same PdfSigner interface without changing UI callers.
 */
class PdfBoxSigner(context: Context) : PdfSigner {
    init {
        PDFBoxResourceLoader.init(context.applicationContext)
    }

    override fun embedAndFinalize(request: EmbedRequest): EmbedResult {
        request.outputPdf.parentFile?.mkdirs()

        var pageCount = 0
        PDDocument.load(request.sourcePdf).use { doc ->
            pageCount = doc.numberOfPages
            require(pageCount > 0) { "PDF has no pages" }

            val sigBitmap = BitmapFactory.decodeByteArray(
                request.signaturePng,
                0,
                request.signaturePng.size,
            ) ?: error("Could not decode transparent signature PNG")
            val sigImage = LosslessFactory.createFromImage(doc, sigBitmap)

            val qrBitmap = QrCodeGenerator.generateBitmap(request.verifyUrl, sizePx = 512)
            val qrImage = LosslessFactory.createFromImage(doc, qrBitmap)

            // Draw visual signature
            drawImageOnPage(doc, request.signaturePlacement, sigImage)

            // Draw QR code + subtle verification ID caption underneath
            drawImageOnPage(doc, request.qrPlacement, qrImage, caption = "Verify: ${request.verifyUrl.substringAfterLast('/')}")

            doc.save(request.outputPdf)
        }

        // Compute SHA-256 strictly over the FINAL written PDF bytes!
        val finalHash = sha256FileHex(request.outputPdf)
        return EmbedResult(
            outputPdf = request.outputPdf,
            finalSha256Hex = finalHash,
            fileSizeBytes = request.outputPdf.length(),
            pageCount = pageCount,
            cmsEmbedded = false,
        )
    }

    private fun drawImageOnPage(
        doc: PDDocument,
        placement: NormalizedPlacement,
        image: com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject,
        caption: String? = null,
    ) {
        val pageIndex = placement.pageIndex.coerceIn(0, doc.numberOfPages - 1)
        val page = doc.getPage(pageIndex)
        val box = page.cropBox ?: page.mediaBox
        val rot = ((page.rotation % 360) + 360) % 360

        val rect = CoordinateMapper.toPdfRect(
            placement = placement,
            boxLowerLeftX = box.lowerLeftX,
            boxLowerLeftY = box.lowerLeftY,
            boxWidth = box.width,
            boxHeight = box.height,
            pageRotationDeg = rot,
        )

        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
            cs.saveGraphicsState()
            // Apply rotation matrix so image appears upright on rotated pages too.
            when (rot) {
                90 -> {
                    cs.transform(Matrix.getRotateInstance(PI / 2.0, rect.x + rect.width, rect.y))
                    cs.drawImage(image, 0f, 0f, rect.height, rect.width)
                }
                180 -> {
                    cs.transform(Matrix.getRotateInstance(PI, rect.x + rect.width, rect.y + rect.height))
                    cs.drawImage(image, 0f, 0f, rect.width, rect.height)
                }
                270 -> {
                    cs.transform(Matrix.getRotateInstance(-PI / 2.0, rect.x, rect.y + rect.height))
                    cs.drawImage(image, 0f, 0f, rect.height, rect.width)
                }
                else -> {
                    cs.drawImage(image, rect.x, rect.y, rect.width, rect.height)
                    if (caption != null) {
                        cs.beginText()
                        cs.setFont(PDType1Font.HELVETICA, 6.5f)
                        cs.setNonStrokingColor(0.28f, 0.33f, 0.39f)
                        cs.newLineAtOffset(rect.x, (rect.y - 8f).coerceAtLeast(box.lowerLeftY + 2f))
                        cs.showText(caption)
                        cs.endText()
                    }
                }
            }
            cs.restoreGraphicsState()
        }
    }
}
