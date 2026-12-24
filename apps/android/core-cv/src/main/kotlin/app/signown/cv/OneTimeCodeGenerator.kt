package app.signown.cv

import java.security.SecureRandom

/**
 * Generates a fresh 6-character unambiguous code displayed beside the paper signature
 * during capture as local freshness friction (never uploaded to the server).
 */
object OneTimeCodeGenerator {
    private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    private val random = SecureRandom()

    fun generate(length: Int = 6): String {
        val sb = StringBuilder(length)
        repeat(length) {
            sb.append(ALPHABET[random.nextInt(ALPHABET.length)])
        }
        return sb.toString()
    }
}
