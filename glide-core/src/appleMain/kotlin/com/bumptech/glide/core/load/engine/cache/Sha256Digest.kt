@file:OptIn(ExperimentalForeignApi::class)

package com.bumptech.glide.core.load.engine.cache

import com.bumptech.glide.core.load.KeyDigest
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import platform.CoreCrypto.CC_SHA256_CTX
import platform.CoreCrypto.CC_SHA256_DIGEST_LENGTH
import platform.CoreCrypto.CC_SHA256_Final
import platform.CoreCrypto.CC_SHA256_Init
import platform.CoreCrypto.CC_SHA256_Update

/**
 * Apple [Sha256Digest] backed by CommonCrypto (`CC_SHA256_Init`, `CC_SHA256_Update`,
 * `CC_SHA256_Final`).
 *
 * The native `CC_SHA256_CTX` state is stored inside a GC-managed, 8-byte-aligned [LongArray] pinned
 * only for the duration of each C call, avoiding manual `nativeHeap` allocations and eliminating
 * native memory leaks if an instance is garbage-collected.
 */
@Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING")
public actual class Sha256Digest actual constructor() : KeyDigest {
    private val contextWords =
        LongArray(((sizeOf<CC_SHA256_CTX>() + Long.SIZE_BYTES - 1L) / Long.SIZE_BYTES).toInt())
    private val singleByte = ByteArray(1)
    private val intBytes = ByteArray(INT_BYTE_COUNT)

    init {
        reset()
    }

    actual override fun update(bytes: ByteArray, offset: Int, length: Int) {
        require(offset >= 0 && length >= 0 && offset <= bytes.size - length) {
            "Invalid range: offset=$offset, length=$length, size=${bytes.size}"
        }
        if (length == 0) {
            return
        }
        contextWords.usePinned { ctxPinned ->
            bytes.usePinned { dataPinned ->
                CC_SHA256_Update(
                    ctxPinned.addressOf(0).reinterpret(),
                    dataPinned.addressOf(offset),
                    length.convert(),
                )
            }
        }
    }

    actual override fun updateByte(b: Byte) {
        singleByte[0] = b
        update(singleByte, 0, 1)
    }

    actual override fun updateInt(v: Int) {
        intBytes[0] = (v ushr SHIFT_24).toByte()
        intBytes[1] = (v ushr SHIFT_16).toByte()
        intBytes[2] = (v ushr SHIFT_8).toByte()
        intBytes[BYTE_INDEX_3] = v.toByte()
        update(intBytes, 0, INT_BYTE_COUNT)
    }

    public actual fun digest(): ByteArray {
        val output = ByteArray(CC_SHA256_DIGEST_LENGTH)
        contextWords.usePinned { ctxPinned ->
            output.usePinned { outPinned ->
                CC_SHA256_Final(
                    outPinned.addressOf(0).reinterpret(),
                    ctxPinned.addressOf(0).reinterpret(),
                )
            }
        }
        reset()
        return output
    }

    public actual fun reset() {
        contextWords.fill(0L)
        contextWords.usePinned { ctxPinned -> CC_SHA256_Init(ctxPinned.addressOf(0).reinterpret()) }
    }

    private companion object {
        private const val INT_BYTE_COUNT = 4
        private const val BYTE_INDEX_3 = 3
        private const val SHIFT_24 = 24
        private const val SHIFT_16 = 16
        private const val SHIFT_8 = 8
    }
}
