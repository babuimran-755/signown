package app.signown.pdf

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.interactive.digitalsignature.PDSignature
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Date

class CmsSignatureBuilderTest {
    @get:Rule
    val tempDir = TemporaryFolder()

    private fun generateSelfSignedEcCert(): Pair<KeyPair, X509Certificate> {
        val kp = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()
        val now = System.currentTimeMillis()
        val subject = X500Name("CN=Test Signer (SignOwn), O=SignOwn")
        val builder = JcaX509v3CertificateBuilder(
            subject,
            BigInteger.valueOf(now),
            Date(now - 60_000),
            Date(now + 365L * 24 * 60 * 60 * 1000),
            subject,
            kp.public,
        )
        val signer = JcaContentSignerBuilder("SHA256withECDSA").build(kp.private)
        val cert = JcaX509CertificateConverter().getCertificate(builder.build(signer))
        return kp to cert
    }

    private fun signDer(kp: KeyPair, bytes: ByteArray): ByteArray =
        Signature.getInstance("SHA256withECDSA").run {
            initSign(kp.private)
            update(bytes)
            sign()
        }

    @Test
    fun twoPhasePadesCmsVerifiesAndDetectsTampering() {
        val (kp, cert) = generateSelfSignedEcCert()
        val content = "Sample PDF ByteRange content".toByteArray()
        val config = CmsSignatureConfig(certificate = cert, signingTime = Date())

        val prepared = CmsSignatureBuilder.prepare(content, config)
        val derSig = signDer(kp, prepared.bytesToSign)
        val cmsBytes = prepared.assemble(derSig)

        val verified = CmsSignatureBuilder.verifyDetachedCms(content, cmsBytes)
        assertTrue("Expected valid CMS signature", verified.valid)
        assertTrue("Expected ESSCertIDv2 signing-certificate-v2 attribute for PAdES-B-B", verified.hasSigningCertificateV2)
        assertNotNull(verified.signingTime)

        val tampered = content.copyOf().also { it[0] = (it[0].toInt() xor 0x01).toByte() }
        val invalid = CmsSignatureBuilder.verifyDetachedCms(tampered, cmsBytes)
        assertFalse("Tampered content must fail CMS verification", invalid.valid)
    }

    @Test
    fun embedsValidEtisCadesDetachedSignatureInsideRealPdf() {
        val (kp, cert) = generateSelfSignedEcCert()
        val sourcePdf = tempDir.newFile("source.pdf")
        val signedPdf = tempDir.newFile("signed.pdf")

        PDDocument().use { doc ->
            doc.addPage(PDPage())
            doc.save(sourcePdf)
        }

        val prepared = PdfBoxCmsEmbedder.prepare(
            inputPdf = sourcePdf,
            outputPdf = signedPdf,
            cmsConfig = CmsSignatureConfig(certificate = cert, signingTime = Date()),
            signerName = "Muhammad I. (SignOwn test)",
            reason = "Signed with SignOwn hardware key",
        )
        val derSig = signDer(kp, prepared.bytesToSign)
        val result = PdfBoxCmsEmbedder.finalize(prepared, derSig)

        assertTrue(result.cmsEmbedded)
        assertEquals(64, result.finalSha256Hex.length)
        assertEquals(sha256FileHex(signedPdf), result.finalSha256Hex)
        assertEquals(signedPdf.length(), result.fileSizeBytes)

        // Reopen the final signed PDF with PDFBox and cryptographically verify the embedded ByteRange signature.
        val rawPdfBytes = signedPdf.readBytes()
        PDDocument.load(rawPdfBytes).use { doc ->
            val sigs = doc.signatureDictionaries
            assertEquals(1, sigs.size)
            val sig = sigs.first()
            assertEquals(PDSignature.FILTER_ADOBE_PPKLITE.name, sig.filter)
            assertEquals(PDSignature.SUBFILTER_ETSI_CADES_DETACHED.name, sig.subFilter)
            assertEquals("Muhammad I. (SignOwn test)", sig.name)

            val signedContent = sig.getSignedContent(rawPdfBytes)
            val cmsBytes = sig.getContents(rawPdfBytes)
            val verified = CmsSignatureBuilder.verifyDetachedCms(signedContent, cmsBytes)
            assertTrue("Embedded PDF CMS signature must verify", verified.valid)
            assertTrue("Embedded PDF signature must carry ESSCertIDv2", verified.hasSigningCertificateV2)

            // Flip 1 byte in the signed ByteRange region and confirm verification fails.
            val tamperedPdf = rawPdfBytes.copyOf()
            tamperedPdf[10] = (tamperedPdf[10].toInt() xor 0x01).toByte()
            val tamperedContent = sig.getSignedContent(tamperedPdf)
            val tamperedResult = CmsSignatureBuilder.verifyDetachedCms(tamperedContent, cmsBytes)
            assertFalse("1-byte PDF edit must break embedded CMS verification", tamperedResult.valid)
        }
    }
}
