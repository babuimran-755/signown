package app.signown.crypto

import java.security.MessageDigest

/**
 * Turns a profile ID into a short name that is safe in file paths and key aliases. Keys and vault
 * files carry it, so people sharing a phone never see or use each other's signature.
 */
fun profileScope(profileId: String): String =
    MessageDigest.getInstance("SHA-256")
        .digest(profileId.toByteArray(Charsets.UTF_8))
        .take(8)
        .joinToString("") { "%02x".format(it) }

/** X.500 name for the signing certificate. Quoting keeps commas and "=" in a name literal. */
fun signerDistinguishedName(displayName: String): String {
    val printable = displayName.filterNot(Char::isISOControl).trim().take(64).ifBlank { "SignOwn Signer" }
    val escaped = printable.replace("\\", "\\\\").replace("\"", "\\\"")
    return "CN=\"$escaped\", O=SignOwn"
}
