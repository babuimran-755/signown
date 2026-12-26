package app.signown.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.GeneralSecurityException
import javax.crypto.KeyGenerator
import javax.security.auth.x500.X500Principal

class EnvelopeCipherTest {
    private fun newKey() = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @Test
    fun roundTripsAndNeverRepeatsCiphertext() {
        val key = newKey()
        val png = ByteArray(200_000) { (it * 31).toByte() }
        val first = EnvelopeCipher.seal(key, "signature", png)
        val second = EnvelopeCipher.seal(key, "signature", png)
        assertArrayEquals(png, EnvelopeCipher.open(key, "signature", first))
        assertArrayEquals(ByteArray(0), EnvelopeCipher.open(key, "x", EnvelopeCipher.seal(key, "x", ByteArray(0))))
        assertFalse(first.contentEquals(second))
    }

    @Test
    fun rejectsWrongKeyWrongLabelTruncationAndEveryFlippedByte() {
        val key = newKey()
        val sealed = EnvelopeCipher.seal(key, "signature", "ink".toByteArray())
        fun rejects(k: javax.crypto.SecretKey, label: String, data: ByteArray) {
            assertThrows(GeneralSecurityException::class.java) { EnvelopeCipher.open(k, label, data) }
        }
        rejects(newKey(), "signature", sealed)
        rejects(key, "stamp-image", sealed)
        for (i in sealed.indices) {
            rejects(key, "signature", sealed.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() })
            rejects(key, "signature", sealed.copyOf(i))
        }
    }

    @Test
    fun scopesAreStableDistinctAndPathSafe() {
        assertEquals(profileScope("user_1"), profileScope("user_1"))
        assertNotEquals(profileScope("user_1"), profileScope("user_2"))
        assertEquals(16, profileScope("../../etc").length)
    }

    @Test
    fun certificateNameKeepsSpecialCharactersInsideTheCommonName() {
        for (name in listOf("Ayesha Khan", "Khan, A. O=Ministry", "Dr \"AK\" \\ Khan", "عائشہ خان")) {
            // The encoded certificate name must hold the whole name as one value, nothing split off.
            val encoded = X500Principal(signerDistinguishedName(name)).encoded.toString(Charsets.ISO_8859_1)
            assertTrue(name, encoded.contains(name.toByteArray().toString(Charsets.ISO_8859_1)))
            assertEquals(2, Regex("\u0006\u0003\u0055\u0004").findAll(encoded).count())
        }
        assertEquals("CN=\"SignOwn Signer\", O=SignOwn", signerDistinguishedName("  "))
    }
}
