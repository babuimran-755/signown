package app.signown.pdf

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.interactive.digitalsignature.ExternalSigningSupport
import com.tom_roush.pdfbox.pdmodel.interactive.digitalsignature.PDSignature
import com.tom_roush.pdfbox.pdmodel.interactive.digitalsignature.SignatureOptions
import java.io.File
import java.io.FileOutputStream
import java.util.Calendar
import java.util.TimeZone

/**
 * Pure PDFBox + BouncyCastle helper for embedding a detached PAdES-B-B (ETSI.CAdES.detached)
 * /Type /Sig dictionary into an existing PDF via incremental update.
 * Kept free of Android Context so it can be thoroughly unit-tested on the JVM.
 */
object PdfBoxCmsEmbedder {
    const val RESERVED_SIGNATURE_BYTES: Int = 16_384

    internal class Session(
        override val outputPdf: File,
        override val pageCount: Int,
        private val tempFileToDelete: File?,
        private val doc: PDDocument,
        private val signatureOptions: SignatureOptions,
        private val outputStream: FileOutputStream,
        private val externalSigning: ExternalSigningSupport,
        private val preparedCms: PreparedCmsSignature,
    ) : PreparedPdfSignature {
        override val bytesToSign: ByteArray
            get() = preparedCms.bytesToSign

        private var finalized = false
        private var closed = false

        fun finalizeWithDerSignature(signatureDer: ByteArray): EmbedResult {
            check(!closed) { "Signing session is already closed" }
            check(!finalized) { "Signing session was already finalized" }
            try {
                val cmsBytes = preparedCms.assemble(signatureDer)
                require(cmsBytes.size <= RESERVED_SIGNATURE_BYTES) {
                    "CMS signature size (${cmsBytes.size}) exceeds reserved slot ($RESERVED_SIGNATURE_BYTES)"
                }
                externalSigning.setSignature(cmsBytes)
                finalized = true
            } finally {
                closeResources()
            }

            // Compute SHA-256 strictly over the FINAL written PDF bytes after /Contents is populated.
            val finalHash = sha256FileHex(outputPdf)
            return EmbedResult(
                outputPdf = outputPdf,
                finalSha256Hex = finalHash,
                fileSizeBytes = outputPdf.length(),
                pageCount = pageCount,
                cmsEmbedded = true,
            )
        }

        override fun close() {
            closeResources()
            if (!finalized && outputPdf.exists()) {
                outputPdf.delete()
            }
        }

        private fun closeResources() {
            if (closed) return
            closed = true
            runCatching { outputStream.flush() }
            runCatching { outputStream.close() }
            runCatching { signatureOptions.close() }
            runCatching { doc.close() }
            tempFileToDelete?.let { runCatching { if (it.exists()) it.delete() } }
        }
    }

    fun prepare(
        inputPdf: File,
        outputPdf: File,
        cmsConfig: CmsSignatureConfig,
        signerName: String,
        reason: String,
        location: String = "SignOwn Android",
        tempFileToDelete: File? = null,
    ): PreparedPdfSignature {
        outputPdf.parentFile?.mkdirs()

        val doc = PDDocument.load(inputPdf)
        var options: SignatureOptions? = null
        var fos: FileOutputStream? = null
        try {
            val pageCount = doc.numberOfPages
            require(pageCount > 0) { "PDF has no pages" }

            val pdSig = PDSignature().apply {
                setFilter(PDSignature.FILTER_ADOBE_PPKLITE)
                setSubFilter(PDSignature.SUBFILTER_ETSI_CADES_DETACHED)
                name = signerName
                this.reason = reason
                this.location = location
                signDate = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                    time = cmsConfig.signingTime
                }
            }

            options = SignatureOptions().apply {
                preferredSignatureSize = RESERVED_SIGNATURE_BYTES
            }
            doc.addSignature(pdSig, options)

            fos = FileOutputStream(outputPdf)
            val externalSigning = doc.saveIncrementalForExternalSigning(fos)
            val byteRangeContent = externalSigning.content.readBytes()
            val preparedCms = CmsSignatureBuilder.prepare(byteRangeContent, cmsConfig)

            return Session(
                outputPdf = outputPdf,
                pageCount = pageCount,
                tempFileToDelete = tempFileToDelete,
                doc = doc,
                signatureOptions = options,
                outputStream = fos,
                externalSigning = externalSigning,
                preparedCms = preparedCms,
            )
        } catch (err: Throwable) {
            runCatching { fos?.close() }
            runCatching { options?.close() }
            runCatching { doc.close() }
            if (outputPdf.exists()) outputPdf.delete()
            tempFileToDelete?.let { runCatching { if (it.exists()) it.delete() } }
            throw err
        }
    }

    fun finalize(prepared: PreparedPdfSignature, signatureDer: ByteArray): EmbedResult {
        require(prepared is Session) { "Unsupported PreparedPdfSignature instance" }
        return prepared.finalizeWithDerSignature(signatureDer)
    }
}
