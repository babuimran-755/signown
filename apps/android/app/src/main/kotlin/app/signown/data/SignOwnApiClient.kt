package app.signown.data

import app.signown.crypto.HardwareLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

data class ApiException(
    val status: Int,
    val code: String,
    override val message: String,
) : IOException(message)

data class AuthResult(
    val accessToken: String,
    val userId: String,
    val displayName: String,
    val publicPreviewName: String,
    val publicPreviewEmail: String?,
)

data class KeyChallenge(val challengeId: String, val nonce: String, val expiresAt: Long)

data class RegisteredKey(
    val keyId: String,
    val deviceLabel: String,
    val fingerprint: String,
    val hardwareBacked: String,
    val status: String,
    val revokedAt: Long?,
)

data class SignChallenge(
    val recordId: String,
    val nonce: String,
    val expiresAt: Long,
    val verifyUrl: String,
)

data class CommittedRecord(
    val recordId: String,
    val verifyUrl: String,
    val signedAt: Long,
    val status: String,
)

data class HistoryRecord(
    val recordId: String,
    val docLabel: String?,
    val status: String,
    val signedAt: Long,
    val deviceLabel: String,
    val keyStatus: String,
)

/**
 * Lightweight HTTPS client talking exclusively to the hash-only SignOwn Worker API.
 * Never transmits private keys, signature PNG images, or PDF bytes.
 */
class SignOwnApiClient(
    private val baseUrl: String,
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build(),
) {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val cleanBase = baseUrl.trimEnd('/')

    suspend fun signInWithGoogle(googleIdToken: String): AuthResult = withContext(Dispatchers.IO) {
        val body = JSONObject().put("id_token", googleIdToken)
        val json = postJson("/v1/auth/google", body, token = null)
        val user = json.getJSONObject("user")
        val preview = user.getJSONObject("public_preview")
        AuthResult(
            accessToken = json.getString("access_token"),
            userId = user.getString("id"),
            displayName = user.getString("display_name"),
            publicPreviewName = preview.getString("display_name"),
            publicPreviewEmail = preview.optString("masked_email").takeIf { it.isNotBlank() && it != "null" },
        )
    }

    suspend fun requestKeyChallenge(token: String): KeyChallenge = withContext(Dispatchers.IO) {
        val json = postJson("/v1/keys/challenge", JSONObject(), token)
        KeyChallenge(
            challengeId = json.getString("challenge_id"),
            nonce = json.getString("nonce"),
            expiresAt = json.getLong("expires_at"),
        )
    }

    suspend fun registerDeviceKey(
        token: String,
        challengeId: String,
        publicKeySpkiBase64Url: String,
        popSignatureBase64Url: String,
        deviceLabel: String,
        hardwareLevel: HardwareLevel,
    ): RegisteredKey = withContext(Dispatchers.IO) {
        val body = JSONObject()
            .put("challenge_id", challengeId)
            .put("public_key_spki", publicKeySpkiBase64Url)
            .put("pop_signature", popSignatureBase64Url)
            .put("device_label", deviceLabel)
            .put("hardware_backed", hardwareLevel.name)
        val json = postJson("/v1/keys", body, token)
        RegisteredKey(
            keyId = json.getString("key_id"),
            deviceLabel = json.getString("device_label"),
            fingerprint = json.getString("key_fingerprint"),
            hardwareBacked = json.getString("hardware_backed"),
            status = json.getString("status"),
            revokedAt = null,
        )
    }

    suspend fun listKeys(token: String): List<RegisteredKey> = withContext(Dispatchers.IO) {
        val json = getJson("/v1/keys", token)
        val arr = json.getJSONArray("keys")
        buildList {
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                add(
                    RegisteredKey(
                        keyId = o.getString("id"),
                        deviceLabel = o.getString("device_label"),
                        fingerprint = o.getString("key_fingerprint"),
                        hardwareBacked = o.getString("hardware_backed"),
                        status = o.getString("status"),
                        revokedAt = if (o.isNull("revoked_at")) null else o.getLong("revoked_at"),
                    ),
                )
            }
        }
    }

    suspend fun revokeKey(token: String, keyId: String, reason: String = "LOST_DEVICE") =
        withContext(Dispatchers.IO) {
            postJson("/v1/keys/$keyId/revoke", JSONObject().put("reason", reason), token)
        }

    suspend fun requestSignChallenge(token: String, keyId: String): SignChallenge =
        withContext(Dispatchers.IO) {
            val json = postJson("/v1/challenges", JSONObject().put("key_id", keyId), token)
            SignChallenge(
                recordId = json.getString("record_id"),
                nonce = json.getString("nonce"),
                expiresAt = json.getLong("expires_at"),
                verifyUrl = json.getString("verify_url"),
            )
        }

    suspend fun commitRecord(
        token: String,
        recordId: String,
        keyId: String,
        finalSha256Hex: String,
        signatureBase64Url: String,
        idempotencyKey: String,
        fileSizeBytes: Long,
        pageCount: Int,
        cmsEmbedded: Boolean,
        docLabel: String? = null,
    ): CommittedRecord = withContext(Dispatchers.IO) {
        val body = JSONObject()
            .put("record_id", recordId)
            .put("key_id", keyId)
            .put("final_sha256", finalSha256Hex)
            .put("signature", signatureBase64Url)
            .put("idempotency_key", idempotencyKey)
            .put("file_size_bytes", fileSizeBytes)
            .put("page_count", pageCount)
            .put("pdf_sig_embedded", cmsEmbedded)
        if (!docLabel.isNullOrBlank()) body.put("doc_label", docLabel)

        val json = postJson("/v1/records", body, token)
        CommittedRecord(
            recordId = json.getString("record_id"),
            verifyUrl = json.getString("verify_url"),
            signedAt = json.getLong("signed_at"),
            status = json.getString("status"),
        )
    }

    suspend fun listRecords(token: String, limit: Int = 20): List<HistoryRecord> =
        withContext(Dispatchers.IO) {
            val json = getJson("/v1/records?limit=$limit", token)
            val arr = json.getJSONArray("records")
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        HistoryRecord(
                            recordId = o.getString("record_id"),
                            docLabel = if (o.isNull("doc_label")) null else o.getString("doc_label"),
                            status = o.getString("status"),
                            signedAt = o.getLong("signed_at"),
                            deviceLabel = o.getString("device_label"),
                            keyStatus = o.getString("key_status"),
                        ),
                    )
                }
            }
        }

    suspend fun withdrawRecord(token: String, recordId: String, reason: String) =
        withContext(Dispatchers.IO) {
            postJson("/v1/records/$recordId/withdraw", JSONObject().put("reason", reason), token)
        }

    private fun getJson(path: String, token: String): JSONObject {
        val req = Request.Builder()
            .url("$cleanBase$path")
            .header("Authorization", "Bearer $token")
            .get()
            .build()
        return executeJson(req)
    }

    private fun postJson(path: String, payload: JSONObject, token: String?): JSONObject {
        val builder = Request.Builder()
            .url("$cleanBase$path")
            .post(payload.toString().toRequestBody(jsonMedia))
        if (token != null) builder.header("Authorization", "Bearer $token")
        return executeJson(builder.build())
    }

    private fun executeJson(request: Request): JSONObject {
        http.newCall(request).execute().use { res ->
            val raw = res.body?.string().orEmpty()
            val parsed = runCatching { JSONObject(raw) }.getOrElse { JSONObject() }
            if (!res.isSuccessful) {
                val errObj = parsed.optJSONObject("error")
                throw ApiException(
                    status = res.code,
                    code = errObj?.optString("code") ?: "HTTP_${res.code}",
                    message = errObj?.optString("message") ?: "Request failed (HTTP ${res.code})",
                )
            }
            return parsed
        }
    }
}
