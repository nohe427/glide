package com.bumptech.glide.core.load.engine.cache

import com.bumptech.glide.core.load.KeyDigest
import java.security.MessageDigest

@Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING")
public actual class Sha256Digest actual constructor() : KeyDigest {
    private val messageDigest: MessageDigest = MessageDigest.getInstance("SHA-256")

    actual override fun update(bytes: ByteArray, offset: Int, length: Int) {
        require(offset >= 0 && length >= 0 && offset <= bytes.size - length) {
            "Invalid range: offset=$offset, length=$length, size=${bytes.size}"
        }
        if (length > 0) {
            messageDigest.update(bytes, offset, length)
        }
    }

    actual override fun updateByte(b: Byte) {
        messageDigest.update(b)
    }

    actual override fun updateInt(v: Int) {
        messageDigest.update((v ushr SHIFT_BYTE_3).toByte())
        messageDigest.update((v ushr SHIFT_BYTE_2).toByte())
        messageDigest.update((v ushr SHIFT_BYTE_1).toByte())
        messageDigest.update(v.toByte())
    }

    public actual fun digest(): ByteArray = messageDigest.digest()

    public actual fun reset() {
        messageDigest.reset()
    }

    private companion object {
        private const val SHIFT_BYTE_3 = 24
        private const val SHIFT_BYTE_2 = 16
        private const val SHIFT_BYTE_1 = 8
    }
}
