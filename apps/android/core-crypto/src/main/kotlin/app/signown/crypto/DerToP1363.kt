package app.signown.crypto

/**
 * Converts ASN.1 DER ECDSA P-256 signatures emitted by Android Keystore
 * into raw 64-byte IEEE P1363 format (r || s) expected by WebCrypto.
 */
object DerToP1363 {
    fun convert(der: ByteArray, partLength: Int = 32): ByteArray {
        require(der.size >= 8 && der[0] == 0x30.toByte()) { "Invalid DER sequence" }

        var offset = 1
        var seqLen = der[offset++].toInt() and 0xFF
        if ((seqLen and 0x80) != 0) {
            val lenBytes = seqLen and 0x7F
            require(lenBytes in 1..2 && offset + lenBytes <= der.size) { "Invalid DER length" }
            seqLen = 0
            repeat(lenBytes) {
                seqLen = (seqLen shl 8) or (der[offset++].toInt() and 0xFF)
            }
        }
        require(offset + seqLen == der.size) { "DER sequence length mismatch" }

        fun readInt(): ByteArray {
            require(offset + 2 <= der.size && der[offset++] == 0x02.toByte()) { "Expected DER INTEGER" }
            val len = der[offset++].toInt() and 0xFF
            require(len > 0 && offset + len <= der.size) { "Invalid DER INTEGER length" }
            var slice = der.copyOfRange(offset, offset + len)
            offset += len
            while (slice.size > partLength && slice[0] == 0x00.toByte()) {
                slice = slice.copyOfRange(1, slice.size)
            }
            require(slice.size <= partLength) { "DER INTEGER exceeds $partLength bytes" }
            return ByteArray(partLength).also { out ->
                slice.copyInto(out, destinationOffset = partLength - slice.size)
            }
        }

        val r = readInt()
        val s = readInt()
        require(offset == der.size) { "Trailing bytes in DER signature" }
        return r + s
    }
}
