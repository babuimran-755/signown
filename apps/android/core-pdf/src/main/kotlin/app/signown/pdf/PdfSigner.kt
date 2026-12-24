package app.signown.pdf

import java.io.Closeable
import java.io.File
import java.security.MessageDigest

/**
 * Placement coordinates expressed in normalized page space [0f..1f] with top-left origin.
 * Implementations convert to PDF bottom-left point coordinates while honoring CropBox & /Rotate.
 */
data class NormalizedPlacement(
    val pageIndex: Int,
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
)

data class EmbedRequest(
    val sourcePdf: File,
    val outputPdf: File,
    val signaturePng: ByteArray,
    val signaturePlacement: NormalizedPlacement,
    val verifyUrl: String,
    val qrPlacement: NormalizedPlacement,
    /** Set true in Phase 3b when embedding an internal CMS/PAdES /Type /Sig dictionary. */
    val embedCmsSignature: Boolean = false,
)

data class EmbedResult(
    val outputPdf: File,
    val finalSha256Hex: String,
    val fileSizeBytes: Long,
    val pageCount: Int,
    val cmsEmbedded: Boolean,
)

/**
 * Holds an open PDF incremental-signing session waiting for the hardware ECDSA signature
 * over [bytesToSign] (the DER-encoded CMS SignedAttributes). Always close on cancel/error.
 */
interface PreparedPdfSignature : Closeable {
    val bytesToSign: ByteArray
    val pageCount: Int
    val outputPdf: File
}

/**
 * Isolates PDF manipulation library (e.g. PdfBox-Android Apache 2.0) behind a clean contract.
 * Guarantees that finalSha256Hex is always computed over the FINAL written PDF bytes.
 */
interface PdfSigner {
    fun embedAndFinalize(request: EmbedRequest): EmbedResult
}

fun sha256FileHex(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(16 * 1024)
        var read = input.read(buffer)
        while (read >= 0) {
            if (read > 0) digest.update(buffer, 0, read)
            read = input.read(buffer)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}
