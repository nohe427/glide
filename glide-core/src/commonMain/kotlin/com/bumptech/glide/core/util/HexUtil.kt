package com.bumptech.glide.core.util

private val HEX_CHAR_ARRAY = "0123456789abcdef".toCharArray()
private const val BYTE_MASK = 0xFF
private const val LOW_NIBBLE_MASK = 0x0F
private const val HIGH_NIBBLE_SHIFT = 4

/**
 * Converts [bytes] (typically a 32-byte SHA-256 digest) into a lowercase hexadecimal string without
 * using any shared mutable buffer or global lock.
 */
public fun sha256BytesToHex(bytes: ByteArray): String {
    val hexChars = CharArray(bytes.size * 2)
    for (j in bytes.indices) {
        val v = bytes[j].toInt() and BYTE_MASK
        hexChars[j * 2] = HEX_CHAR_ARRAY[v ushr HIGH_NIBBLE_SHIFT]
        hexChars[j * 2 + 1] = HEX_CHAR_ARRAY[v and LOW_NIBBLE_MASK]
    }
    return hexChars.concatToString()
}
