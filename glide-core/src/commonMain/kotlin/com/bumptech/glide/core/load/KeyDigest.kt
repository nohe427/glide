package com.bumptech.glide.core.load

/**
 * Platform-independent sink for updating a cryptographic digest when constructing disk cache keys.
 */
public interface KeyDigest {
    /**
     * Updates the digest using [length] bytes from [bytes] starting at [offset].
     *
     * @param bytes Source byte array.
     * @param offset Starting index in [bytes] (default `0`).
     * @param length Number of bytes to consume (default `bytes.size - offset`).
     */
    public fun update(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset)

    /** Updates the digest with a single byte [b]. */
    public fun updateByte(b: Byte)

    /** Updates the digest with the 4 big-endian bytes of [v]. */
    public fun updateInt(v: Int) {
        updateByte((v ushr SHIFT_BYTE_3).toByte())
        updateByte((v ushr SHIFT_BYTE_2).toByte())
        updateByte((v ushr SHIFT_BYTE_1).toByte())
        updateByte(v.toByte())
    }

    /** Updates the digest with the UTF-8 encoded bytes of [s]. */
    public fun updateUtf8(s: String) {
        update(s.encodeToByteArray())
    }

    private companion object {
        private const val SHIFT_BYTE_3 = 24
        private const val SHIFT_BYTE_2 = 16
        private const val SHIFT_BYTE_1 = 8
    }
}
