package app.signown.pdf

import org.bouncycastle.asn1.ASN1EncodableVector
import org.bouncycastle.asn1.ASN1Integer
import org.bouncycastle.asn1.DERSet
import org.bouncycastle.asn1.cms.Attribute
import org.bouncycastle.asn1.cms.AttributeTable
import org.bouncycastle.asn1.ess.ESSCertIDv2
import org.bouncycastle.asn1.ess.SigningCertificateV2
import org.bouncycastle.asn1.nist.NISTObjectIdentifiers
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.AlgorithmIdentifier
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.asn1.x509.IssuerSerial
import org.bouncycastle.cert.X509CertificateHolder
import org.bouncycastle.cert.jcajce.JcaCertStore
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cms.CMSProcessableByteArray
import org.bouncycastle.cms.CMSSignedData
import org.bouncycastle.cms.CMSSignedDataGenerator
import org.bouncycastle.cms.DefaultSignedAttributeTableGenerator
import org.bouncycastle.cms.SignerInfoGeneratorBuilder
import org.bouncycastle.cms.jcajce.JcaSimpleSignerInfoVerifierBuilder
import org.bouncycastle.operator.ContentSigner
import org.bouncycastle.operator.DefaultSignatureAlgorithmIdentifierFinder
import org.bouncycastle.operator.jcajce.JcaDigestCalculatorProviderBuilder
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.Date

data class CmsSignatureConfig(
    val certificate: X509Certificate,
    val certificateChain: List<X509Certificate> = listOf(certificate),
    val signingTime: Date = Date(),
)

/**
 * Holds the exact DER-encoded CMS SignedAttributes bytes waiting for a hardware ECDSA signature.
 * Calling assemble() verifies the exact signed-attributes bytes match byte-for-byte before emitting CMS DER.
 */
class PreparedCmsSignature internal constructor(
    val bytesToSign: ByteArray,
    private val contentBytes: ByteArray,
    private val config: CmsSignatureConfig,
) {
    /**
     * Assembles the final detached CMS SignedData (ETSI.CAdES.detached / PAdES-B-B) DER bytes
     * from an ASN.1 DER ECDSA-with-SHA256 signature over [bytesToSign].
     */
    fun assemble(signatureDer: ByteArray): ByteArray {
        return CmsSignatureBuilder.generateDetachedCms(contentBytes, config) { derAttrs ->
            check(derAttrs.contentEquals(bytesToSign)) {
                "CMS SignedAttributes changed between prepare and assemble"
            }
            signatureDer
        }
    }
}

data class VerifiedCmsResult(
    val valid: Boolean,
    val hasSigningCertificateV2: Boolean,
    val signerSubject: String,
    val signingTime: Date?,
)

/**
 * Builds and verifies detached CMS/PAdES-B-B (ETSI.CAdES.detached) signatures using BouncyCastle.
 * Uses only the platform default JCA SHA-256 digest provider plus a caller-supplied ECDSA signer callback,
 * avoiding Android's stripped system "BC" JCA provider while keeping private keys non-exportable.
 */
object CmsSignatureBuilder {
    private val ecdsaSha256AlgId: AlgorithmIdentifier =
        DefaultSignatureAlgorithmIdentifierFinder().find("SHA256withECDSA")

    private val sha256AlgId: AlgorithmIdentifier = AlgorithmIdentifier(NISTObjectIdentifiers.id_sha256)

    /**
     * Two-phase API for BiometricPrompt:
     * 1. Call prepare() off the main thread to produce exact DER SignedAttributes bytes.
     * 2. Authenticate via BiometricPrompt.CryptoObject and sign prepared.bytesToSign.
     * 3. Call prepared.assemble(derSignature) to build final detached CMS bytes.
     */
    fun prepare(contentBytes: ByteArray, config: CmsSignatureConfig): PreparedCmsSignature {
        var captured: ByteArray? = null
        // Abort after capturing exact DER SignedAttributes without needing a real signature yet.
        val captureToken = CaptureCompleteException()
        try {
            generateDetachedCms(contentBytes, config) { derAttrs ->
                captured = derAttrs.copyOf()
                throw captureToken
            }
        } catch (ex: RuntimeException) {
            if (ex !== captureToken && ex.cause !== captureToken) {
                throw ex
            }
        }
        val toSign = captured ?: error("Failed to capture CMS SignedAttributes bytes")
        return PreparedCmsSignature(
            bytesToSign = toSign,
            contentBytes = contentBytes.copyOf(),
            config = config,
        )
    }

    /**
     * Single-shot helper for synchronous signers (e.g. JVM tests).
     */
    fun buildDetachedCms(
        contentBytes: ByteArray,
        config: CmsSignatureConfig,
        signDer: (ByteArray) -> ByteArray,
    ): ByteArray = generateDetachedCms(contentBytes, config, signDer)

    internal fun generateDetachedCms(
        contentBytes: ByteArray,
        config: CmsSignatureConfig,
        signDer: (ByteArray) -> ByteArray,
    ): ByteArray {
        val certList = if (config.certificateChain.isNotEmpty()) {
            config.certificateChain
        } else {
            listOf(config.certificate)
        }

        val certHash = MessageDigest.getInstance("SHA-256").digest(config.certificate.encoded)
        val issuerX500 = X500Name.getInstance(config.certificate.issuerX500Principal.encoded)
        val issuerSerial = IssuerSerial(
            GeneralNames(GeneralName(issuerX500)),
            ASN1Integer(config.certificate.serialNumber),
        )
        val signingCertV2 = SigningCertificateV2(
            arrayOf(ESSCertIDv2(sha256AlgId, certHash, issuerSerial)),
        )

        val attrsVector = ASN1EncodableVector().apply {
            add(Attribute(PKCSObjectIdentifiers.id_aa_signingCertificateV2, DERSet(signingCertV2)))
            add(Attribute(PKCSObjectIdentifiers.pkcs_9_at_signingTime, DERSet(org.bouncycastle.asn1.cms.Time(config.signingTime))))
        }
        val signedAttrGen = DefaultSignedAttributeTableGenerator(AttributeTable(attrsVector))

        val contentSigner = CallbackContentSigner(ecdsaSha256AlgId, signDer)
        val digestProvider = JcaDigestCalculatorProviderBuilder().build()
        val signerInfoGen = SignerInfoGeneratorBuilder(digestProvider)
            .setSignedAttributeGenerator(signedAttrGen)
            .build(contentSigner, X509CertificateHolder(config.certificate.encoded))

        val cmsGen = CMSSignedDataGenerator().apply {
            addCertificates(JcaCertStore(certList))
            addSignerInfoGenerator(signerInfoGen)
        }

        // Detached CMS (encapsulate = false) per PDF ByteRange specification.
        val cms = cmsGen.generate(CMSProcessableByteArray(contentBytes), false)
        return cms.encoded
    }

    /**
     * Verifies a detached CMS signature against the raw PDF ByteRange content bytes.
     * Uses the platform default JCA provider (works cleanly on both JVM and Android).
     */
    fun verifyDetachedCms(contentBytes: ByteArray, cmsBytes: ByteArray): VerifiedCmsResult {
        val signedData = CMSSignedData(CMSProcessableByteArray(contentBytes), cmsBytes)
        val certsStore = signedData.certificates
        val signer = signedData.signerInfos.signers.firstOrNull()
            ?: error("CMS SignedData contains no SignerInfo")

        @Suppress("UNCHECKED_CAST")
        val matches = certsStore.getMatches(signer.sid as org.bouncycastle.util.Selector<X509CertificateHolder>)
        val certHolder = matches.firstOrNull()
            ?: error("Signing certificate not found in CMS certificate store")
        val x509 = JcaX509CertificateConverter().getCertificate(certHolder)

        val verifier = JcaSimpleSignerInfoVerifierBuilder().build(x509)
        val valid = try {
            signer.verify(verifier)
        } catch (_: org.bouncycastle.cms.CMSSignerDigestMismatchException) {
            false
        }

        val signedAttrs = signer.signedAttributes
        val hasSigningCertV2 = signedAttrs?.get(PKCSObjectIdentifiers.id_aa_signingCertificateV2) != null
        val signingTimeAttr = signedAttrs?.get(PKCSObjectIdentifiers.pkcs_9_at_signingTime)
        val signingTime = signingTimeAttr?.attrValues?.getObjectAt(0)?.let {
            org.bouncycastle.asn1.cms.Time.getInstance(it).date
        }

        return VerifiedCmsResult(
            valid = valid,
            hasSigningCertificateV2 = hasSigningCertV2,
            signerSubject = x509.subjectX500Principal.name,
            signingTime = signingTime,
        )
    }

    private class CaptureCompleteException : RuntimeException(null, null, false, false)

    private class CallbackContentSigner(
        private val algId: AlgorithmIdentifier,
        private val signDer: (ByteArray) -> ByteArray,
    ) : ContentSigner {
        private val buffer = ByteArrayOutputStream()

        override fun getAlgorithmIdentifier(): AlgorithmIdentifier = algId
        override fun getOutputStream(): OutputStream = buffer
        override fun getSignature(): ByteArray = signDer(buffer.toByteArray())
    }
}
