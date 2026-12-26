package app.signown.data

import app.signown.crypto.SecureVault
import app.signown.crypto.VaultItem
import app.signown.cv.StampColor
import app.signown.cv.StampDesign
import app.signown.cv.StampShape
import org.json.JSONArray
import org.json.JSONObject

/** One document signed on this phone. Kept only here, encrypted. */
data class SignedEntry(
    val signedAt: Long,
    val documentName: String,
    val sha256: String,
    val reason: String,
    val recordId: String?,
)

private const val MAX_LOG_ENTRIES = 500

fun SecureVault.readSigningLog(): List<SignedEntry> {
    val array = JSONArray(read(VaultItem.SIGNING_LOG)?.decodeToString() ?: return emptyList())
    return List(array.length()) { i ->
        val o = array.getJSONObject(i)
        SignedEntry(
            signedAt = o.getLong("at"),
            documentName = o.getString("name"),
            sha256 = o.getString("sha256"),
            reason = o.getString("reason"),
            recordId = o.optString("record").ifEmpty { null },
        )
    }
}

fun SecureVault.addToSigningLog(entry: SignedEntry): List<SignedEntry> {
    val entries = (listOf(entry) + readSigningLog()).take(MAX_LOG_ENTRIES)
    val array = JSONArray()
    for (e in entries) {
        array.put(
            JSONObject()
                .put("at", e.signedAt)
                .put("name", e.documentName)
                .put("sha256", e.sha256)
                .put("reason", e.reason)
                .put("record", e.recordId.orEmpty()),
        )
    }
    write(VaultItem.SIGNING_LOG, array.toString().encodeToByteArray())
    return entries
}

fun SecureVault.readStampDesign(): StampDesign? {
    val o = JSONObject(read(VaultItem.STAMP_DESIGN)?.decodeToString() ?: return null)
    return StampDesign(
        institution = o.optString("institution"),
        holderName = o.optString("holder"),
        designation = o.optString("designation"),
        idNumber = o.optString("id"),
        shape = StampShape.entries.firstOrNull { it.name == o.optString("shape") } ?: StampShape.ROUND,
        color = StampColor.entries.firstOrNull { it.name == o.optString("color") } ?: StampColor.BLUE,
        showDate = o.optBoolean("date", true),
    )
}

fun SecureVault.writeStampDesign(design: StampDesign) {
    val json = JSONObject()
        .put("institution", design.institution)
        .put("holder", design.holderName)
        .put("designation", design.designation)
        .put("id", design.idNumber)
        .put("shape", design.shape.name)
        .put("color", design.color.name)
        .put("date", design.showDate)
    write(VaultItem.STAMP_DESIGN, json.toString().encodeToByteArray())
}
