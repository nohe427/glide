package com.bumptech.glide.core.load.engine.cache

import com.bumptech.glide.core.load.KeyDigest

/**
 * Pure-Kotlin synchronous FIPS 180-4 SHA-256 implementation.
 *
 * Used directly on WasmJs (where WebCrypto is asynchronous) and Apple targets, and verified
 * byte-for-byte against `java.security.MessageDigest("SHA-256")` in `jvmCommonTest`.
 */
@Suppress("MagicNumber")
internal class PureKotlinSha256Digest : KeyDigest {
    private val block = ByteArray(BLOCK_SIZE_BYTES)
    private val w = IntArray(ROUND_COUNT)
    private var bufferOffset: Int = 0
    private var totalBytes: Long = 0L

    private var h0: Int = H0_INIT
    private var h1: Int = H1_INIT
    private var h2: Int = H2_INIT
    private var h3: Int = H3_INIT
    private var h4: Int = H4_INIT
    private var h5: Int = H5_INIT
    private var h6: Int = H6_INIT
    private var h7: Int = H7_INIT

    override fun update(bytes: ByteArray, offset: Int, length: Int) {
        require(offset >= 0 && length >= 0 && offset <= bytes.size - length) {
            "Invalid range: offset=$offset, length=$length, size=${bytes.size}"
        }
        if (length == 0) return

        totalBytes += length.toLong()
        var pos = offset
        var remaining = length

        if (bufferOffset > 0) {
            val space = BLOCK_SIZE_BYTES - bufferOffset
            val toCopy = minOf(space, remaining)
            bytes.copyInto(
                block,
                destinationOffset = bufferOffset,
                startIndex = pos,
                endIndex = pos + toCopy,
            )
            bufferOffset += toCopy
            pos += toCopy
            remaining -= toCopy
            if (bufferOffset == BLOCK_SIZE_BYTES) {
                compressBlock(block, 0)
                bufferOffset = 0
            }
        }

        while (remaining >= BLOCK_SIZE_BYTES) {
            compressBlock(bytes, pos)
            pos += BLOCK_SIZE_BYTES
            remaining -= BLOCK_SIZE_BYTES
        }

        if (remaining > 0) {
            bytes.copyInto(
                block,
                destinationOffset = 0,
                startIndex = pos,
                endIndex = pos + remaining,
            )
            bufferOffset = remaining
        }
    }

    override fun updateByte(b: Byte) {
        totalBytes += 1L
        block[bufferOffset++] = b
        if (bufferOffset == BLOCK_SIZE_BYTES) {
            compressBlock(block, 0)
            bufferOffset = 0
        }
    }

    override fun updateInt(v: Int) {
        updateByte((v ushr 24).toByte())
        updateByte((v ushr 16).toByte())
        updateByte((v ushr 8).toByte())
        updateByte(v.toByte())
    }

    fun digest(): ByteArray {
        val totalBits = totalBytes shl 3
        block[bufferOffset++] = 0x80.toByte()

        if (bufferOffset > PADDING_LENGTH_OFFSET) {
            block.fill(0, bufferOffset, BLOCK_SIZE_BYTES)
            compressBlock(block, 0)
            bufferOffset = 0
        }

        block.fill(0, bufferOffset, PADDING_LENGTH_OFFSET)
        writeLongBigEndian(block, PADDING_LENGTH_OFFSET, totalBits)
        compressBlock(block, 0)

        val output = ByteArray(DIGEST_SIZE_BYTES)
        writeIntBigEndian(output, 0, h0)
        writeIntBigEndian(output, 4, h1)
        writeIntBigEndian(output, 8, h2)
        writeIntBigEndian(output, 12, h3)
        writeIntBigEndian(output, 16, h4)
        writeIntBigEndian(output, 20, h5)
        writeIntBigEndian(output, 24, h6)
        writeIntBigEndian(output, 28, h7)
        reset()
        return output
    }

    fun reset() {
        h0 = H0_INIT
        h1 = H1_INIT
        h2 = H2_INIT
        h3 = H3_INIT
        h4 = H4_INIT
        h5 = H5_INIT
        h6 = H6_INIT
        h7 = H7_INIT
        bufferOffset = 0
        totalBytes = 0L
    }

    private fun compressBlock(source: ByteArray, offset: Int) {
        for (i in 0 until 16) {
            val base = offset + (i shl 2)
            w[i] =
                ((source[base].toInt() and 0xFF) shl 24) or
                    ((source[base + 1].toInt() and 0xFF) shl 16) or
                    ((source[base + 2].toInt() and 0xFF) shl 8) or
                    (source[base + 3].toInt() and 0xFF)
        }
        for (i in 16 until ROUND_COUNT) {
            val w15 = w[i - 15]
            val s0 = w15.rotateRight(7) xor w15.rotateRight(18) xor (w15 ushr 3)
            val w2 = w[i - 2]
            val s1 = w2.rotateRight(17) xor w2.rotateRight(19) xor (w2 ushr 10)
            w[i] = w[i - 16] + s0 + w[i - 7] + s1
        }

        var a = h0
        var b = h1
        var c = h2
        var d = h3
        var e = h4
        var f = h5
        var g = h6
        var h = h7

        for (i in 0 until ROUND_COUNT) {
            val s1 = e.rotateRight(6) xor e.rotateRight(11) xor e.rotateRight(25)
            val ch = (e and f) xor (e.inv() and g)
            val temp1 = h + s1 + ch + K[i] + w[i]
            val s0 = a.rotateRight(2) xor a.rotateRight(13) xor a.rotateRight(22)
            val maj = (a and b) xor (a and c) xor (b and c)
            val temp2 = s0 + maj

            h = g
            g = f
            f = e
            e = d + temp1
            d = c
            c = b
            b = a
            a = temp1 + temp2
        }

        h0 += a
        h1 += b
        h2 += c
        h3 += d
        h4 += e
        h5 += f
        h6 += g
        h7 += h
    }

    private companion object {
        private const val BLOCK_SIZE_BYTES = 64
        private const val PADDING_LENGTH_OFFSET = 56
        private const val DIGEST_SIZE_BYTES = 32
        private const val ROUND_COUNT = 64

        private const val H0_INIT = 0x6a09e667
        private const val H1_INIT = 0xbb67ae85.toInt()
        private const val H2_INIT = 0x3c6ef372
        private const val H3_INIT = 0xa54ff53a.toInt()
        private const val H4_INIT = 0x510e527f
        private const val H5_INIT = 0x9b05688c.toInt()
        private const val H6_INIT = 0x1f83d9ab
        private const val H7_INIT = 0x5be0cd19

        private val K =
            intArrayOf(
                0x428a2f98,
                0x71374491,
                0xb5c0fbcf.toInt(),
                0xe9b5dba5.toInt(),
                0x3956c25b,
                0x59f111f1,
                0x923f82a4.toInt(),
                0xab1c5ed5.toInt(),
                0xd807aa98.toInt(),
                0x12835b01,
                0x243185be,
                0x550c7dc3,
                0x72be5d74,
                0x80deb1fe.toInt(),
                0x9bdc06a7.toInt(),
                0xc19bf174.toInt(),
                0xe49b69c1.toInt(),
                0xefbe4786.toInt(),
                0x0fc19dc6,
                0x240ca1cc,
                0x2de92c6f,
                0x4a7484aa,
                0x5cb0a9dc,
                0x76f988da,
                0x983e5152.toInt(),
                0xa831c66d.toInt(),
                0xb00327c8.toInt(),
                0xbf597fc7.toInt(),
                0xc6e00bf3.toInt(),
                0xd5a79147.toInt(),
                0x06ca6351,
                0x14292967,
                0x27b70a85,
                0x2e1b2138,
                0x4d2c6dfc,
                0x53380d13,
                0x650a7354,
                0x766a0abb,
                0x81c2c92e.toInt(),
                0x92722c85.toInt(),
                0xa2bfe8a1.toInt(),
                0xa81a664b.toInt(),
                0xc24b8b70.toInt(),
                0xc76c51a3.toInt(),
                0xd192e819.toInt(),
                0xd6990624.toInt(),
                0xf40e3585.toInt(),
                0x106aa070,
                0x19a4c116,
                0x1e376c08,
                0x2748774c,
                0x34b0bcb5,
                0x391c0cb3,
                0x4ed8aa4a,
                0x5b9cca4f,
                0x682e6ff3,
                0x748f82ee,
                0x78a5636f,
                0x84c87814.toInt(),
                0x8cc70208.toInt(),
                0x90befffa.toInt(),
                0xa4506ceb.toInt(),
                0xbef9a3f7.toInt(),
                0xc67178f2.toInt(),
            )

        private fun writeIntBigEndian(dest: ByteArray, offset: Int, value: Int) {
            dest[offset] = (value ushr 24).toByte()
            dest[offset + 1] = (value ushr 16).toByte()
            dest[offset + 2] = (value ushr 8).toByte()
            dest[offset + 3] = value.toByte()
        }

        private fun writeLongBigEndian(dest: ByteArray, offset: Int, value: Long) {
            dest[offset] = (value ushr 56).toByte()
            dest[offset + 1] = (value ushr 48).toByte()
            dest[offset + 2] = (value ushr 40).toByte()
            dest[offset + 3] = (value ushr 32).toByte()
            dest[offset + 4] = (value ushr 24).toByte()
            dest[offset + 5] = (value ushr 16).toByte()
            dest[offset + 6] = (value ushr 8).toByte()
            dest[offset + 7] = value.toByte()
        }
    }
}
