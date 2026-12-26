package app.signown.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.signown.BuildConfig
import app.signown.crypto.AuthorizationMethod
import app.signown.crypto.BiometricSigner
import app.signown.crypto.ProfileKind
import app.signown.crypto.SecureVault
import app.signown.crypto.SessionStore
import app.signown.crypto.SignOwnKeystore
import app.signown.crypto.SignerProfile
import app.signown.crypto.VaultItem
import app.signown.crypto.profileScope
import app.signown.cv.BitmapSignatureProcessor.Subject
import app.signown.cv.PhotoDecoder
import app.signown.cv.StampDesign
import app.signown.cv.StampRenderer
import app.signown.cv.toPng
import app.signown.data.ApiException
import app.signown.data.ClerkAuth
import app.signown.data.HistoryRecord
import app.signown.data.RegisteredKey
import app.signown.data.SignOwnApiClient
import app.signown.data.SignedEntry
import app.signown.data.addToSigningLog
import app.signown.data.readSigningLog
import app.signown.data.readStampDesign
import app.signown.data.writeStampDesign
import app.signown.pdf.CmsSignatureConfig
import app.signown.pdf.EmbedRequest
import app.signown.pdf.EmbedResult
import app.signown.pdf.NormalizedPlacement
import app.signown.pdf.PdfBoxSigner
import app.signown.pdf.PdfInspection
import app.signown.pdf.PdfInspector
import app.signown.pdf.PlacedImage
import app.signown.pdf.QrStamp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/** A picture waiting for the owner to crop and check it before anything is saved. */
class PhotoDraft(val subject: Subject, val photo: Bitmap)

class OpenedPdf(val file: File, val name: String, val inspection: PdfInspection)

class SignedPdf(val file: File, val name: String, val verifyUrl: String?)

/** What the owner arranged on screen; drawn exactly like this into the PDF. */
class SigningPlan(
    val images: List<Pair<Bitmap, NormalizedPlacement>>,
    /** Null when no public QR record is wanted. */
    val qrPlacement: NormalizedPlacement?,
    val reason: String,
)

data class SignOwnUiState(
    val profile: SignerProfile? = null,
    val keyReady: Boolean = false,
    val authorizationMethod: AuthorizationMethod = AuthorizationMethod.BIOMETRIC,
    /** Signed in with an account and a verification server is configured. */
    val ledgerAvailable: Boolean = false,
    val signature: Bitmap? = null,
    /** Either a photo of a real stamp or the design rendered with today's date. */
    val stamp: Bitmap? = null,
    val stampDesign: StampDesign? = null,
    val photoDraft: PhotoDraft? = null,
    val openedPdf: OpenedPdf? = null,
    val signedPdf: SignedPdf? = null,
    val signingLog: List<SignedEntry> = emptyList(),
    val keys: List<RegisteredKey> = emptyList(),
    val records: List<HistoryRecord> = emptyList(),
    val isBusy: Boolean = false,
    val message: String? = null,
    val error: String? = null,
)

fun todayText(): String = SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(Date())

class SignOwnViewModel(app: Application) : AndroidViewModel(app) {
    /** Everything belonging to one person. Replaced as a whole when the profile changes. */
    private class Workspace(app: Application, val profile: SignerProfile) {
        val scope = profileScope(profile.id)
        val vault = SecureVault(app, scope)
        val keystore = SignOwnKeystore(scope)
    }

    /** An expected stop, already worded for the user. */
    private class StoppedException(message: String) : Exception(message)

    private val session = SessionStore(app)
    private val pdfSigner = PdfBoxSigner(app)
    private val api = SignOwnApiClient(BuildConfig.API_BASE_URL)
    private val inputDir = File(app.cacheDir, "input")
    private val signedDir = File(app.cacheDir, "signed")

    private var workspace: Workspace? = null

    private val _state = MutableStateFlow(SignOwnUiState())
    val state: StateFlow<SignOwnUiState> = _state.asStateFlow()

    init {
        session.profile?.let(::openWorkspace)
    }

    // region Profile

    fun useOnThisPhone(name: String) {
        val cleaned = name.trim()
        if (cleaned.length < 2) {
            _state.update { it.copy(error = "Enter your full name.") }
            return
        }
        // The same name returns to the same signature after signing out.
        val id = "local:" + cleaned.lowercase(Locale.ROOT)
        startProfile(SignerProfile(id, cleaned, ProfileKind.LOCAL))
    }

    fun signInWithClerk() = launchBusy("Sign-in failed.") {
        val identity = ClerkAuth.signIn() ?: return@launchBusy
        startProfile(SignerProfile("clerk:${identity.userId}", identity.name, ProfileKind.CLERK))
    }

    fun signOut() = launchBusy("Could not sign out.") {
        val wasClerk = workspace?.profile?.kind == ProfileKind.CLERK
        closeWorkspace()
        // Signs out on this phone even when the network request fails.
        if (wasClerk) ClerkAuth.signOut()
    }

    /** Erases this profile's signature, stamp, log and signing key from the phone. */
    fun eraseProfile() = launchBusy("Could not erase everything.") {
        val current = requireWorkspace()
        withContext(Dispatchers.IO) {
            VaultItem.entries.forEach(current.vault::delete)
            if (current.keystore.hasKey()) current.keystore.deleteKey()
            session.setLedgerKeyId(current.scope, null)
        }
        closeWorkspace()
        if (current.profile.kind == ProfileKind.CLERK) ClerkAuth.signOut()
        _state.update { it.copy(message = "Your signature, stamp and key were erased from this phone.") }
    }

    private fun startProfile(profile: SignerProfile) {
        session.clearSession()
        session.profile = profile
        openWorkspace(profile)
    }

    private fun openWorkspace(profile: SignerProfile) {
        val opened = Workspace(getApplication(), profile)
        workspace = opened
        _state.update {
            SignOwnUiState(
                profile = profile,
                keyReady = opened.keystore.hasKey(),
                authorizationMethod = opened.keystore.authorizationMethod(),
                ledgerAvailable = BuildConfig.API_BASE_URL.isNotBlank() && profile.kind == ProfileKind.CLERK,
                isBusy = it.isBusy,
            )
        }
        viewModelScope.launch {
            try {
                loadVault(opened)
            } catch (err: CancellationException) {
                throw err
            } catch (err: Exception) {
                _state.update { it.copy(error = err.message ?: "Could not open your saved items.") }
            }
        }
        refreshRecords()
    }

    private fun closeWorkspace() {
        workspace = null
        session.clearSession()
        inputDir.deleteRecursively()
        signedDir.deleteRecursively()
        _state.update { SignOwnUiState(isBusy = it.isBusy) }
    }

    private suspend fun loadVault(from: Workspace) = withContext(Dispatchers.IO) {
        val signature = from.vault.read(VaultItem.SIGNATURE)?.decodeBitmap()
        val design = from.vault.readStampDesign()
        val stamp = from.vault.read(VaultItem.STAMP_IMAGE)?.decodeBitmap()
            ?: design?.let { StampRenderer.render(it, todayText()) }
        val log = from.vault.readSigningLog()
        if (workspace === from) {
            _state.update { it.copy(signature = signature, stamp = stamp, stampDesign = design, signingLog = log) }
        }
    }

    private fun ByteArray.decodeBitmap(): Bitmap? = BitmapFactory.decodeByteArray(this, 0, size)

    // endregion
    // region Signing key

    fun createSigningKey(activity: FragmentActivity, method: AuthorizationMethod) =
        launchBusy("Could not create your signing key.") {
            val current = requireWorkspace()
            if (!BiometricSigner.isAvailable(activity, method)) {
                throw StoppedException(
                    if (method == AuthorizationMethod.BIOMETRIC) {
                        "Add a fingerprint in your phone's settings first, or choose the screen lock option."
                    } else {
                        "Set a PIN, pattern or password in your phone's settings first."
                    },
                )
            }
            withContext(Dispatchers.IO) { current.keystore.generateSigningKey(current.profile.name, method) }
            session.setLedgerKeyId(current.scope, null)
            _state.update {
                it.copy(keyReady = true, authorizationMethod = method, message = "You are ready to sign.")
            }
            if (state.value.ledgerAvailable) ensureLedgerKey(activity, current)
        }

    private fun forgetSigningKey(current: Workspace) {
        if (current.keystore.hasKey()) current.keystore.deleteKey()
        session.setLedgerKeyId(current.scope, null)
        _state.update { it.copy(keyReady = false) }
    }

    /** Shows the fingerprint / screen lock prompt and returns the signature in DER form. */
    private suspend fun authorize(
        activity: FragmentActivity,
        current: Workspace,
        bytes: ByteArray,
        title: String,
        subtitle: String,
    ): ByteArray = when (
        val result = BiometricSigner.signBytesWithBiometric(activity, current.keystore, bytes, title, subtitle)
    ) {
        is BiometricSigner.BytesResult.Signed -> result.derBytes
        is BiometricSigner.BytesResult.Cancelled -> throw StoppedException(result.message)
        BiometricSigner.BytesResult.KeyInvalidated -> {
            forgetSigningKey(current)
            throw StoppedException("The fingerprints on this phone changed, so the old key was retired. Set up a new one.")
        }
    }

    // endregion
    // region Signature and stamp

    /** @param temporaryFile deleted once read, so no unencrypted photo stays behind. */
    fun loadPhoto(uri: Uri, subject: Subject, temporaryFile: File? = null) = launchBusy("Could not read the picture.") {
        val photo = withContext(Dispatchers.IO) {
            try {
                PhotoDecoder.decode(getApplication<Application>().contentResolver, uri)
            } finally {
                temporaryFile?.delete()
            }
        }
        _state.update { it.copy(photoDraft = PhotoDraft(subject, photo)) }
    }

    fun discardPhoto() = _state.update { it.copy(photoDraft = null) }

    fun saveSignature(image: Bitmap) = launchBusy("Could not save your signature.") {
        val vault = requireWorkspace().vault
        withContext(Dispatchers.IO) { vault.write(VaultItem.SIGNATURE, image.toPng()) }
        _state.update { it.copy(signature = image, photoDraft = null, message = "Signature encrypted and saved.") }
    }

    fun saveStampImage(image: Bitmap) = launchBusy("Could not save your stamp.") {
        val vault = requireWorkspace().vault
        withContext(Dispatchers.IO) { vault.write(VaultItem.STAMP_IMAGE, image.toPng()) }
        _state.update { it.copy(stamp = image, photoDraft = null, message = "Stamp encrypted and saved.") }
    }

    fun saveStampDesign(design: StampDesign) = launchBusy("Could not save your stamp.") {
        val vault = requireWorkspace().vault
        val rendered = withContext(Dispatchers.IO) {
            vault.writeStampDesign(design)
            vault.delete(VaultItem.STAMP_IMAGE)
            StampRenderer.render(design, todayText())
        }
        _state.update { it.copy(stamp = rendered, stampDesign = design, message = "Stamp encrypted and saved.") }
    }

    fun deleteSignature() = launchBusy("Could not delete your signature.") {
        val vault = requireWorkspace().vault
        withContext(Dispatchers.IO) { vault.delete(VaultItem.SIGNATURE) }
        _state.update { it.copy(signature = null) }
    }

    fun deleteStamp() = launchBusy("Could not delete your stamp.") {
        val vault = requireWorkspace().vault
        withContext(Dispatchers.IO) {
            vault.delete(VaultItem.STAMP_IMAGE)
            vault.delete(VaultItem.STAMP_DESIGN)
        }
        _state.update { it.copy(stamp = null, stampDesign = null) }
    }

    // endregion
    // region Signing PDFs

    fun openPdf(uri: Uri) = launchBusy("Could not open this PDF.") {
        val app = getApplication<Application>()
        val opened = withContext(Dispatchers.IO) {
            inputDir.deleteRecursively()
            inputDir.mkdirs()
            val file = File(inputDir, "${UUID.randomUUID()}.pdf")
            val input = app.contentResolver.openInputStream(uri) ?: throw IOException("Could not open this PDF.")
            input.use { source -> file.outputStream().use(source::copyTo) }
            val name = app.contentResolver
                .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
                ?: "document.pdf"
            val role = state.value.stampDesign?.designation.orEmpty()
            OpenedPdf(file, name, PdfInspector.inspect(file, role))
        }
        // A saved stamp design carries the date, which may have changed since the app was opened.
        val current = requireWorkspace()
        loadVault(current)
        _state.update { it.copy(openedPdf = opened, signedPdf = null) }
    }

    fun signPdf(activity: FragmentActivity, plan: SigningPlan, embedCertificate: Boolean) =
        launchBusy("Signing failed.") {
            val current = requireWorkspace()
            val source = state.value.openedPdf ?: throw StoppedException("Pick a PDF first.")
            withContext(Dispatchers.IO) {
                signedDir.deleteRecursively()
                signedDir.mkdirs()
            }

            val output = File(signedDir, signedName(source.name))
            var verifyUrl: String? = null
            var recordId: String? = null
            val result: EmbedResult
            try {
                if (plan.qrPlacement == null) {
                    // Without a server record the embedded certificate is the only protection.
                    result = stampAndSeal(activity, current, source.file, output, plan, null, embedCertificate = true)
                } else {
                    val keyId = ensureLedgerKey(activity, current)
                    val challenge = withLedger { token -> api.requestSignChallenge(token, keyId) }
                    val qr = QrStamp(challenge.verifyUrl, plan.qrPlacement)
                    result = stampAndSeal(activity, current, source.file, output, plan, qr, embedCertificate)

                    val message = current.keystore.buildSigningRecordMessage(
                        recordId = challenge.recordId,
                        nonce = challenge.nonce,
                        finalSha256Hex = result.finalSha256Hex,
                        keyId = keyId,
                        expiresAtMs = challenge.expiresAt,
                    )
                    val signature = authorizeText(
                        activity,
                        current,
                        message,
                        title = if (embedCertificate) "Publish QR record (2 of 2)" else "Sign and publish QR record",
                        subtitle = source.name,
                    )
                    val idempotencyKey = UUID.randomUUID().toString()
                    val commit: suspend () -> Unit = {
                        withLedger { token ->
                            api.commitRecord(
                                token = token,
                                recordId = challenge.recordId,
                                keyId = keyId,
                                finalSha256Hex = result.finalSha256Hex,
                                signatureBase64Url = signature,
                                idempotencyKey = idempotencyKey,
                                fileSizeBytes = result.fileSizeBytes,
                                pageCount = result.pageCount,
                                cmsEmbedded = result.cmsEmbedded,
                            )
                        }
                    }
                    try {
                        commit()
                    } catch (_: ApiException) {
                        throw StoppedException("The server did not accept the QR record, so nothing was signed.")
                    } catch (_: IOException) {
                        commit() // The reply may have been lost; the same key makes a repeat harmless.
                    }
                    verifyUrl = challenge.verifyUrl
                    recordId = challenge.recordId
                }
            } catch (err: Throwable) {
                output.delete() // Never leave a half-signed file that looks finished.
                throw err
            }

            val entry = SignedEntry(System.currentTimeMillis(), source.name, result.finalSha256Hex, plan.reason, recordId)
            _state.update {
                it.copy(
                    openedPdf = null,
                    signedPdf = SignedPdf(output, output.name, verifyUrl),
                    message = "Signed. Save or share it below.",
                )
            }
            val log = withContext(Dispatchers.IO) {
                source.file.delete()
                current.vault.addToSigningLog(entry)
            }
            _state.update { it.copy(signingLog = log) }
            refreshRecords()
        }

    private suspend fun stampAndSeal(
        activity: FragmentActivity,
        current: Workspace,
        source: File,
        output: File,
        plan: SigningPlan,
        qr: QrStamp?,
        embedCertificate: Boolean,
    ): EmbedResult {
        val request = withContext(Dispatchers.IO) {
            EmbedRequest(
                sourcePdf = source,
                outputPdf = output,
                images = plan.images.map { (bitmap, placement) -> PlacedImage(bitmap.toPng(), placement) },
                qr = qr,
                reason = plan.reason,
            )
        }
        if (!embedCertificate) return withContext(Dispatchers.IO) { pdfSigner.embedAndFinalize(request) }

        val prepared = withContext(Dispatchers.IO) {
            val config = CmsSignatureConfig(
                certificate = current.keystore.getCertificate(),
                certificateChain = current.keystore.getCertificateChain(),
            )
            pdfSigner.prepareEmbeddedSignature(request, config, current.profile.name)
        }
        return prepared.use {
            val signature = authorize(
                activity,
                current,
                it.bytesToSign,
                title = if (qr == null) "Sign document" else "Sign document (1 of 2)",
                subtitle = plan.reason,
            )
            withContext(Dispatchers.IO) { pdfSigner.finalizeEmbeddedSignature(it, signature) }
        }
    }

    fun exportSigned(destination: Uri) = launchBusy("Could not save the file.") {
        val signed = state.value.signedPdf ?: return@launchBusy
        withContext(Dispatchers.IO) {
            val out = getApplication<Application>().contentResolver.openOutputStream(destination, "wt")
                ?: throw IOException("Could not save the file.")
            out.use { target -> signed.file.inputStream().use { it.copyTo(target) } }
        }
        _state.update { it.copy(message = "Saved.") }
    }

    private fun signedName(original: String): String {
        val base = original.removeSuffix(".pdf").removeSuffix(".PDF")
            .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim('.', ' ').take(80).ifBlank { "document" }
        return "$base-signed.pdf"
    }

    // endregion
    // region Verification server (optional)

    fun refreshRecords() {
        if (!state.value.ledgerAvailable) return
        val current = workspace ?: return
        viewModelScope.launch {
            try {
                val (keys, records) = withLedger { token -> api.listKeys(token) to api.listRecords(token) }
                if (workspace === current) _state.update { it.copy(keys = keys, records = records) }
            } catch (err: CancellationException) {
                throw err
            } catch (err: Exception) {
                _state.update { it.copy(error = "QR records are unavailable: ${err.message}") }
            }
        }
    }

    fun revokeKey(keyId: String) = launchBusy("Could not revoke the key.") {
        val current = requireWorkspace()
        withLedger { token -> api.revokeKey(token, keyId, "LOST_DEVICE") }
        if (session.ledgerKeyId(current.scope) == keyId) forgetSigningKey(current)
        _state.update { it.copy(message = "Key revoked.") }
        refreshRecords()
    }

    fun withdrawRecord(recordId: String) = launchBusy("Could not withdraw the record.") {
        withLedger { token -> api.withdrawRecord(token, recordId, "Signed wrong file") }
        _state.update { it.copy(message = "Record withdrawn.") }
        refreshRecords()
    }

    /** Runs [block] with a valid token, signing in to the server again when needed. */
    private suspend fun <T> withLedger(block: suspend (String) -> T): T {
        val saved = session.ledgerToken?.takeIf { session.ledgerTokenExpiresAt > System.currentTimeMillis() + 60_000 }
        if (saved != null) {
            try {
                return block(saved)
            } catch (err: ApiException) {
                if (err.status != 401) throw err
            }
        }
        val auth = api.signInWithClerk(ClerkAuth.sessionToken())
        session.ledgerToken = auth.accessToken
        session.ledgerTokenExpiresAt = auth.expiresAt
        session.ledgerUserId = auth.userId
        return block(auth.accessToken)
    }

    /** Registers this phone's public key with the server once and returns its ID there. */
    private suspend fun ensureLedgerKey(activity: FragmentActivity, current: Workspace): String {
        session.ledgerKeyId(current.scope)?.let { return it }

        val fingerprint = current.keystore.getKeyFingerprintHex()
        val known = withLedger { token -> api.listKeys(token) }.firstOrNull { it.fingerprint == fingerprint }
        val keyId = if (known != null) {
            if (known.status != "ACTIVE") {
                forgetSigningKey(current)
                throw StoppedException("This phone's key was revoked. Set up a new one.")
            }
            known.keyId
        } else {
            val challenge = withLedger { token -> api.requestKeyChallenge(token) }
            val userId = session.ledgerUserId ?: throw StoppedException("Please sign in again.")
            val proof = authorizeText(
                activity,
                current,
                current.keystore.buildKeyRegistrationMessage(challenge.challengeId, challenge.nonce, userId, fingerprint),
                title = "Link this phone",
                subtitle = "Needed once for public QR records",
            )
            withLedger { token ->
                api.registerDeviceKey(
                    token = token,
                    challengeId = challenge.challengeId,
                    publicKeySpkiBase64Url = current.keystore.getPublicKeySpkiBase64Url(),
                    popSignatureBase64Url = proof,
                    deviceLabel = "${Build.MANUFACTURER} ${Build.MODEL}".take(64),
                    hardwareLevel = current.keystore.hardwareLevel(),
                )
            }.keyId
        }
        session.setLedgerKeyId(current.scope, keyId)
        return keyId
    }

    private suspend fun authorizeText(
        activity: FragmentActivity,
        current: Workspace,
        message: String,
        title: String,
        subtitle: String,
    ): String = BiometricSigner.toBase64Url(
        authorize(activity, current, message.toByteArray(Charsets.UTF_8), title, subtitle),
    )

    // endregion

    fun clearNotices() = _state.update { it.copy(message = null, error = null) }

    private fun requireWorkspace() = workspace ?: throw StoppedException("Please sign in first.")

    private fun launchBusy(fallbackError: String, block: suspend () -> Unit) {
        if (state.value.isBusy) return
        _state.update { it.copy(isBusy = true, message = null, error = null) }
        viewModelScope.launch {
            try {
                block()
            } catch (err: CancellationException) {
                throw err
            } catch (err: Exception) {
                if (err is ApiException && err.code == "KEY_REVOKED") workspace?.let(::forgetSigningKey)
                _state.update { it.copy(error = err.message ?: fallbackError) }
            } finally {
                _state.update { it.copy(isBusy = false) }
            }
        }
    }
}
