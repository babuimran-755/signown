package app.signown.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.signown.BuildConfig
import app.signown.crypto.BiometricSigner
import app.signown.crypto.SessionStore
import app.signown.crypto.SignOwnKeystore
import app.signown.crypto.SignatureVault
import app.signown.cv.BitmapSignatureProcessor
import app.signown.cv.InkPreset
import app.signown.cv.OneTimeCodeGenerator
import app.signown.data.HistoryRecord
import app.signown.data.RegisteredKey
import app.signown.data.SignOwnApiClient
import app.signown.pdf.CmsSignatureConfig
import app.signown.pdf.EmbedRequest
import app.signown.pdf.EmbedResult
import app.signown.pdf.NormalizedPlacement
import app.signown.pdf.PdfBoxSigner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

data class SignOwnUiState(
    val isSignedIn: Boolean = false,
    val displayName: String = "",
    val publicPreview: String = "",
    val activeKeyId: String? = null,
    val hasSavedSignature: Boolean = false,
    val signaturePreview: Bitmap? = null,
    val captureCode: String = OneTimeCodeGenerator.generate(),
    val selectedInk: InkPreset = InkPreset.FOUNTAIN_BLUE,
    val keys: List<RegisteredKey> = emptyList(),
    val history: List<HistoryRecord> = emptyList(),
    val lastSignedPdf: File? = null,
    val lastVerifyUrl: String? = null,
    val isBusy: Boolean = false,
    val message: String? = null,
    val error: String? = null,
)

class SignOwnViewModel(app: Application) : AndroidViewModel(app) {
    private val session = SessionStore(app)
    private val keystore = SignOwnKeystore()
    private val vault = SignatureVault(app)
    private val pdfSigner = PdfBoxSigner(app)
    private val api = SignOwnApiClient(BuildConfig.API_BASE_URL)

    private val _state = MutableStateFlow(
        SignOwnUiState(
            isSignedIn = session.accessToken != null,
            displayName = session.userDisplayName.orEmpty(),
            publicPreview = session.publicPreview.orEmpty(),
            activeKeyId = session.activeKeyId,
        ),
    )
    val state: StateFlow<SignOwnUiState> = _state.asStateFlow()

    private var currentUserId: String? = session.userId

    init {
        loadSavedSignature()
    }

    fun clearNotices() {
        _state.update { it.copy(message = null, error = null) }
    }

    fun refreshCaptureCode() {
        _state.update { it.copy(captureCode = OneTimeCodeGenerator.generate()) }
    }

    fun selectInkPreset(preset: InkPreset) {
        _state.update { it.copy(selectedInk = preset) }
    }

    fun loadSavedSignature() {
        viewModelScope.launch(Dispatchers.IO) {
            val bytes = vault.loadSignaturePng()
            val bmp = bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
            _state.update { it.copy(hasSavedSignature = bytes != null, signaturePreview = bmp) }
        }
    }

    fun signInWithGoogleIdToken(idToken: String) {
        viewModelScope.launch {
            _state.update { it.copy(isBusy = true, error = null, message = null) }
            runCatching {
                val auth = api.signInWithGoogle(idToken)
                currentUserId = auth.userId
                val preview = if (auth.publicPreviewEmail != null) {
                    "${auth.publicPreviewName} (${auth.publicPreviewEmail})"
                } else {
                    auth.publicPreviewName
                }
                session.accessToken = auth.accessToken
                session.userId = auth.userId
                session.userDisplayName = auth.displayName
                session.publicPreview = preview
                _state.update {
                    it.copy(
                        isSignedIn = true,
                        displayName = auth.displayName,
                        publicPreview = preview,
                        isBusy = false,
                        message = "Signed in as ${auth.displayName}.",
                    )
                }
                refreshAccountData()
            }.onFailure { err ->
                _state.update { it.copy(isBusy = false, error = err.message ?: "Sign-in failed.") }
            }
        }
    }

    fun enrollDeviceKey(activity: FragmentActivity) {
        val token = session.accessToken ?: return
        val userId = currentUserId ?: run {
            _state.update { it.copy(error = "Please sign in with Google again before enrolling this device.") }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(isBusy = true, error = null, message = null) }
            runCatching {
                val challenge = api.requestKeyChallenge(token)
                val (_, hardwareLevel) = withContext(Dispatchers.Default) {
                    keystore.generateSigningKey()
                }
                val spkiB64 = keystore.getPublicKeySpkiBase64Url()
                val fingerprint = keystore.getKeyFingerprintHex()
                val popMessage = keystore.buildKeyRegistrationMessage(
                    challengeId = challenge.challengeId,
                    nonce = challenge.nonce,
                    userId = userId,
                    keyFingerprintHex = fingerprint,
                )

                val signResult = BiometricSigner.signWithBiometric(
                    activity = activity,
                    keystore = keystore,
                    canonicalMessage = popMessage,
                    title = "Enroll This Device",
                    subtitle = "Verify your fingerprint to bind a hardware signing key",
                )
                when (signResult) {
                    is BiometricSigner.Result.Signed -> {
                        val registered = api.registerDeviceKey(
                            token = token,
                            challengeId = challenge.challengeId,
                            publicKeySpkiBase64Url = spkiB64,
                            popSignatureBase64Url = signResult.signatureBase64Url,
                            deviceLabel = "${Build.MANUFACTURER} ${Build.MODEL}",
                            hardwareLevel = hardwareLevel,
                        )
                        session.activeKeyId = registered.keyId
                        _state.update {
                            it.copy(
                                isBusy = false,
                                activeKeyId = registered.keyId,
                                message = "Device key enrolled (${registered.hardwareBacked}).",
                            )
                        }
                        refreshAccountData()
                    }
                    BiometricSigner.Result.KeyInvalidated -> {
                        _state.update { it.copy(isBusy = false, error = "Key invalidated. Please retry enrollment.") }
                    }
                    is BiometricSigner.Result.Cancelled -> {
                        _state.update { it.copy(isBusy = false, error = signResult.message) }
                    }
                }
            }.onFailure { err ->
                _state.update { it.copy(isBusy = false, error = err.message ?: "Key enrollment failed.") }
            }
        }
    }

    fun processAndSaveSignature(rawPhoto: Bitmap) {
        viewModelScope.launch {
            _state.update { it.copy(isBusy = true, error = null, message = null) }
            runCatching {
                val cleaned = withContext(Dispatchers.Default) {
                    BitmapSignatureProcessor.extractTransparentSignature(
                        source = rawPhoto,
                        inkPreset = _state.value.selectedInk,
                    )
                }
                withContext(Dispatchers.IO) {
                    vault.saveSignaturePng(cleaned.pngBytes)
                }
                _state.update {
                    it.copy(
                        isBusy = false,
                        hasSavedSignature = true,
                        signaturePreview = cleaned.bitmap,
                        captureCode = OneTimeCodeGenerator.generate(),
                        message = "Transparent signature saved and encrypted on this device.",
                    )
                }
            }.onFailure { err ->
                _state.update { it.copy(isBusy = false, error = err.message ?: "Failed to process image.") }
            }
        }
    }

    fun signPdf(
        activity: FragmentActivity,
        sourcePdf: File,
        signaturePlacement: NormalizedPlacement,
        qrPlacement: NormalizedPlacement,
        docLabel: String? = null,
        embedCms: Boolean = true,
    ) {
        val token = session.accessToken ?: run {
            _state.update { it.copy(error = "Please sign in first.") }
            return
        }
        val keyId = session.activeKeyId ?: run {
            _state.update { it.copy(error = "Enroll this device key before signing PDFs.") }
            return
        }

        viewModelScope.launch {
            _state.update { it.copy(isBusy = true, error = null, message = null) }
            runCatching {
                val sigPng = withContext(Dispatchers.IO) { vault.loadSignaturePng() }
                    ?: error("Capture your signature first.")

                val challenge = api.requestSignChallenge(token, keyId)
                val outFile = File(getApplication<Application>().cacheDir, "signed/signown_${challenge.recordId}.pdf")
                val embedRequest = EmbedRequest(
                    sourcePdf = sourcePdf,
                    outputPdf = outFile,
                    signaturePng = sigPng,
                    signaturePlacement = signaturePlacement,
                    verifyUrl = challenge.verifyUrl,
                    qrPlacement = qrPlacement,
                    embedCmsSignature = embedCms,
                )

                val embedded: EmbedResult = if (embedCms) {
                    val signerName = buildString {
                        append(_state.value.displayName.ifBlank { "SignOwn Signer" })
                        val fp = runCatching { keystore.getKeyFingerprintHex().take(8) }.getOrNull()
                        if (fp != null) append(" (SignOwn $fp)")
                    }
                    val cmsConfig = withContext(Dispatchers.IO) {
                        CmsSignatureConfig(
                            certificate = keystore.getCertificate(),
                            certificateChain = keystore.getCertificateChain(),
                        )
                    }
                    val prepared = withContext(Dispatchers.IO) {
                        pdfSigner.prepareEmbeddedSignature(embedRequest, cmsConfig, signerName)
                    }
                    try {
                        when (
                            val cmsSigned = BiometricSigner.signBytesWithBiometric(
                                activity = activity,
                                keystore = keystore,
                                bytesToSign = prepared.bytesToSign,
                                title = "Embed PDF Signature (1/2)",
                                subtitle = "Confirm fingerprint to sign embedded CMS/PAdES certificate",
                            )
                        ) {
                            is BiometricSigner.BytesResult.Signed -> {
                                withContext(Dispatchers.IO) {
                                    pdfSigner.finalizeEmbeddedSignature(prepared, cmsSigned.derBytes)
                                }
                            }
                            BiometricSigner.BytesResult.KeyInvalidated -> {
                                _state.update {
                                    it.copy(
                                        isBusy = false,
                                        error = "Signing key was invalidated because biometrics changed. Enroll a new key.",
                                    )
                                }
                                return@launch
                            }
                            is BiometricSigner.BytesResult.Cancelled -> {
                                _state.update { it.copy(isBusy = false, error = cmsSigned.message) }
                                return@launch
                            }
                        }
                    } finally {
                        prepared.close()
                    }
                } else {
                    withContext(Dispatchers.IO) {
                        pdfSigner.embedAndFinalize(embedRequest)
                    }
                }

                val canonical = keystore.buildSigningRecordMessage(
                    recordId = challenge.recordId,
                    nonce = challenge.nonce,
                    finalSha256Hex = embedded.finalSha256Hex,
                    keyId = keyId,
                    expiresAtMs = challenge.expiresAt,
                )

                val promptTitle = if (embedCms) "Record PDF Hash (2/2)" else "Sign PDF"
                when (
                    val signed = BiometricSigner.signWithBiometric(
                        activity = activity,
                        keystore = keystore,
                        canonicalMessage = canonical,
                        title = promptTitle,
                        subtitle = "Confirm fingerprint to lock hash ${embedded.finalSha256Hex.take(10)}…",
                    )
                ) {
                    is BiometricSigner.Result.Signed -> {
                        val committed = api.commitRecord(
                            token = token,
                            recordId = challenge.recordId,
                            keyId = keyId,
                            finalSha256Hex = embedded.finalSha256Hex,
                            signatureBase64Url = signed.signatureBase64Url,
                            idempotencyKey = UUID.randomUUID().toString(),
                            fileSizeBytes = embedded.fileSizeBytes,
                            pageCount = embedded.pageCount,
                            cmsEmbedded = embedded.cmsEmbedded,
                            docLabel = docLabel,
                        )
                        val modeLabel = if (embedded.cmsEmbedded) "CMS/PAdES + ledger" else "ledger"
                        _state.update {
                            it.copy(
                                isBusy = false,
                                lastSignedPdf = embedded.outputPdf,
                                lastVerifyUrl = committed.verifyUrl,
                                message = "PDF signed & recorded ($modeLabel · ${committed.recordId}).",
                            )
                        }
                        refreshAccountData()
                    }
                    BiometricSigner.Result.KeyInvalidated -> {
                        outFile.delete()
                        _state.update {
                            it.copy(
                                isBusy = false,
                                error = "Signing key was invalidated because biometrics changed. Enroll a new key.",
                            )
                        }
                    }
                    is BiometricSigner.Result.Cancelled -> {
                        outFile.delete()
                        _state.update { it.copy(isBusy = false, error = signed.message) }
                    }
                }
            }.onFailure { err ->
                _state.update { it.copy(isBusy = false, error = err.message ?: "Signing failed.") }
            }
        }
    }

    fun refreshAccountData() {
        val token = session.accessToken ?: return
        viewModelScope.launch {
            runCatching {
                val keys = api.listKeys(token)
                val history = api.listRecords(token)
                _state.update { it.copy(keys = keys, history = history) }
            }.onFailure { err ->
                _state.update { it.copy(error = err.message) }
            }
        }
    }

    fun revokeKey(keyId: String) {
        val token = session.accessToken ?: return
        viewModelScope.launch {
            runCatching {
                api.revokeKey(token, keyId, "LOST_DEVICE")
                if (session.activeKeyId == keyId) {
                    session.activeKeyId = null
                    _state.update { it.copy(activeKeyId = null) }
                }
                _state.update { it.copy(message = "Device key revoked.") }
                refreshAccountData()
            }.onFailure { err ->
                _state.update { it.copy(error = err.message ?: "Could not revoke key.") }
            }
        }
    }

    fun withdrawRecord(recordId: String, reason: String = "Signed wrong file") {
        val token = session.accessToken ?: return
        viewModelScope.launch {
            runCatching {
                api.withdrawRecord(token, recordId, reason)
                _state.update { it.copy(message = "Record withdrawn.") }
                refreshAccountData()
            }.onFailure { err ->
                _state.update { it.copy(error = err.message ?: "Could not withdraw record.") }
            }
        }
    }

    fun signOut() {
        session.clearSession()
        currentUserId = null
        _state.update {
            it.copy(
                isSignedIn = false,
                displayName = "",
                publicPreview = "",
                keys = emptyList(),
                history = emptyList(),
                message = "Signed out.",
            )
        }
    }
}
