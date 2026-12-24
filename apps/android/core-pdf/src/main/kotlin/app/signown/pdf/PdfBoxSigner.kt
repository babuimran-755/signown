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
 * Dual-layer PdfSigner implementation powered by PdfBox-Android (Apache 2.0) + BouncyCastle:
 * - Layer 1 (`embedAndFinalize`): embeds transparent signature PNG + QR code + caption,
 *   saves the final PDF, and returns the SHA-256 digest over the FINAL saved file bytes.
 * - Layer 2 (`prepareEmbeddedSignature` + `finalizeEmbeddedSignature`): additionally embeds
 *   a detached PAdES-B-B (`ETSI.CAdES.detached`) `/Type /Sig` dictionary via incremental update
 *   before computing `finalSha256Hex` over the entire final PDF file.
 */
class PdfBoxSigner(context: Context) : PdfSigner {
    init {
        PDFBoxResourceLoader.init(context.applicationContext)
    }

    override fun embedAndFinalize(request: EmbedRequest): EmbedResult {
        val pageCount = stampVisualElements(request, request.outputPdf)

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

    /**
     * Phase 3b step 1: stamps visual signature + QR onto a temporary PDF, reloads it cleanly,
     * reserves a /Type /Sig placeholder (ETSI.CAdES.detached), and returns the exact DER
     * SignedAttributes bytes to sign via BiometricPrompt.CryptoObject.
     */
    fun prepareEmbeddedSignature(
        request: EmbedRequest,
        cmsConfig: CmsSignatureConfig,
        signerName: String,
    ): PreparedPdfSignature {
        request.outputPdf.parentFile?.mkdirs()
        val tempStamped = File(
            request.outputPdf.parentFile,
            ".tmp_stamped_${System.nanoTime()}.pdf",
        )
        try {
            stampVisualElements(request, tempStamped)
            return PdfBoxCmsEmbedder.prepare(
                inputPdf = tempStamped,
                outputPdf = request.outputPdf,
                cmsConfig = cmsConfig,
                signerName = signerName,
                reason = "Signed with SignOwn hardware key · Verify: ${request.verifyUrl}",
                tempFileToDelete = tempStamped,
            )
        } catch (err: Throwable) {
            if (tempStamped.exists()) tempStamped.delete()
            throw err
        }
    }

    /**
     * Phase 3b step 2: embeds the hardware-generated ASN.1 DER ECDSA signature into the CMS
     * container, populates /Contents in the PDF, and computes finalSha256Hex over the final file.
     */
    fun finalizeEmbeddedSignature(
        prepared: PreparedPdfSignature,
        signatureDer: ByteArray,
    ): EmbedResult = PdfBoxCmsEmbedder.finalize(prepared, signatureDer)

    private fun stampVisualElements(request: EmbedRequest, destination: File): Int {
        destination.parentFile?.mkdirs()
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
            drawImageOnPage(
                doc,
                request.qrPlacement,
                qrImage,
                caption = "Verify: ${request.verifyUrl.substringAfterLast('/')}",
            )

            doc.save(destination)
        }
        return pageCount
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
