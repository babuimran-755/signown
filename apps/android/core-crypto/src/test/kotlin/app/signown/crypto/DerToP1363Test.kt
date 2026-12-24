package app.signown.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec

class DerToP1363Test {
    private fun derEncode(r: ByteArray, s: ByteArray): ByteArray {
        val body = byteArrayOf(0x02, r.size.toByte()) + r + byteArrayOf(0x02, s.size.toByte()) + s
        return byteArrayOf(0x30, body.size.toByte()) + body
    }

    @Test
    fun convertsStandard32ByteIntegers() {
        val r = ByteArray(32) { (it + 1).toByte() }
        val s = ByteArray(32) { (it + 0x21).toByte() }
        val p1363 = DerToP1363.convert(derEncode(r, s))
        assertEquals(64, p1363.size)
        assertArrayEquals(r, p1363.copyOfRange(0, 32))
        assertArrayEquals(s, p1363.copyOfRange(32, 64))
    }

    @Test
    fun stripsLeadingZeroPaddingFrom33ByteIntegers() {
        val rRaw = ByteArray(32) { 0xAB.toByte() }
        val sRaw = ByteArray(32) { 0xCD.toByte() }
        val der = derEncode(byteArrayOf(0x00) + rRaw, byteArrayOf(0x00) + sRaw)
        val p1363 = DerToP1363.convert(der)
        assertEquals(64, p1363.size)
        assertArrayEquals(rRaw, p1363.copyOfRange(0, 32))
        assertArrayEquals(sRaw, p1363.copyOfRange(32, 64))
    }

    @Test
    fun leftPadsShortIntegersTo32Bytes() {
        val rShort = ByteArray(30) { 0x11.toByte() }
        val sShort = ByteArray(31) { 0x22.toByte() }
        val p1363 = DerToP1363.convert(derEncode(rShort, sShort))
        assertEquals(64, p1363.size)
        assertArrayEquals(byteArrayOf(0x00, 0x00) + rShort, p1363.copyOfRange(0, 32))
        assertArrayEquals(byteArrayOf(0x00) + sShort, p1363.copyOfRange(32, 64))
    }

    @Test
    fun convertsRealP256KeySignature() {
        val kp = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()
        val sig = Signature.getInstance("SHA256withECDSA").apply {
            initSign(kp.private)
            update("SignOwn:v1|TEST|nonce|hash|key|123".toByteArray())
        }
        val p1363 = DerToP1363.convert(sig.sign())
        assertEquals(64, p1363.size)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsMalformedSequence() {
        DerToP1363.convert(byteArrayOf(0x31, 0x06, 0x02, 0x01, 0x01, 0x02, 0x01, 0x02))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsTrailingBytes() {
        val r = ByteArray(32) { 0x01 }
        val s = ByteArray(32) { 0x02 }
        DerToP1363.convert(derEncode(r, s) + byteArrayOf(0xFF.toByte()))
    }
}
