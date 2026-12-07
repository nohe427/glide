package com.bumptech.glide.core

import com.bumptech.glide.core.load.engine.cache.PureKotlinSha256Digest
import com.bumptech.glide.core.load.engine.cache.Sha256Digest
import com.bumptech.glide.core.load.model.CoreGlideUrl
import com.bumptech.glide.core.load.model.CoreLazyHeaders
import com.bumptech.glide.core.util.sha256BytesToHex
import java.net.URI
import java.security.MessageDigest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

public class JvmParityTest {
    @Test
    public fun pureKotlinSha256MatchesJvmMessageDigestAcrossBoundaryAndRandomInputs() {
        val jvmDigest = MessageDigest.getInstance("SHA-256")
        val pureDigest = PureKotlinSha256Digest()
        val platformDigest = Sha256Digest()
        val random = Random(RANDOM_SEED)

        for (length in 0..MAX_BOUNDARY_LENGTH) {
            val data = random.nextBytes(length)
            jvmDigest.reset()
            val expected = jvmDigest.digest(data)

            pureDigest.update(data)
            val actualPure = pureDigest.digest()

            platformDigest.update(data)
            val actualPlatform = platformDigest.digest()

            assertContentEquals(expected, actualPure, "Pure SHA-256 mismatch for length $length")
            assertContentEquals(
                expected,
                actualPlatform,
                "Platform SHA-256 mismatch for length $length",
            )
            assertEquals(sha256BytesToHex(expected), sha256BytesToHex(actualPure))
        }

        // Verify chunked streaming across multiple random splits.
        val large = random.nextBytes(LARGE_PAYLOAD_SIZE)
        jvmDigest.reset()
        val expectedLarge = jvmDigest.digest(large)

        var offset = 0
        while (offset < large.size) {
            val step = minOf(random.nextInt(1, MAX_CHUNK_STEP), large.size - offset)
            pureDigest.update(large, offset, step)
            offset += step
        }
        assertContentEquals(expectedLarge, pureDigest.digest())
    }

    @Test
    public fun glideUrlProducesValidJavaUrlForEncodedUnicodeAndBrackets() {
        val cases =
            listOf(
                "http://www.commitstrip.com/wp-content/uploads/2014/07/" +
                    "Excel-\u00E0-toutes-les-sauces-650-finalenglish.jpg" to
                    "http://www.commitstrip.com/wp-content/uploads/2014/07/" +
                        "Excel-%C3%A0-toutes-les-sauces-650-finalenglish.jpg",
                "https://example.com/hello world/\u4E2D\u6587.png?k=v" to
                    "https://example.com/hello%20world/%E4%B8%AD%E6%96%87.png?k=v",
                "https://example.com/\uD83D\uDE00.png" to "https://example.com/%F0%9F%98%80.png",
                "http://[2600:1f13:37c:1400:ba21:7165:5fc7:736e]/" to
                    "http://[2600:1f13:37c:1400:ba21:7165:5fc7:736e]/",
            )
        for ((input, expected) in cases) {
            val encoded = CoreGlideUrl(input).toStringUrl()
            assertEquals(expected, encoded)
            assertEquals(expected, URI(encoded).toURL().toString())
        }
    }

    @Test
    public fun lazyHeadersReadsAndSanitizesJvmHttpAgentProperty() {
        val original = System.getProperty(HTTP_AGENT_PROPERTY)
        try {
            System.clearProperty(HTTP_AGENT_PROPERTY)
            assertNull(CoreLazyHeaders.Builder.getSanitizedUserAgent())

            System.setProperty(
                HTTP_AGENT_PROPERTY,
                "Dalvik/2.1.0 (Linux; U; Android 5.0; P98 4G八核版(A8H8) Build/LRX21M)",
            )
            assertEquals(
                "Dalvik/2.1.0 (Linux; U; Android 5.0; P98 4G???(A8H8) Build/LRX21M)",
                CoreLazyHeaders.Builder.getSanitizedUserAgent(),
            )
        } finally {
            if (original != null) {
                System.setProperty(HTTP_AGENT_PROPERTY, original)
            } else {
                System.clearProperty(HTTP_AGENT_PROPERTY)
            }
        }
    }

    @Test
    public fun downsampleStrategyMatchesJavaIntegerHighestOneBitAcrossAllInputs() {
        val sizes = intArrayOf(1, 2, 3, 4, 7, 8, 9, 100, 101, 150, 199, 200, 270, 300, 400, 1000)
        for (srcW in sizes) {
            for (reqW in sizes) {
                val minFactor = minOf(srcW / reqW, srcW / reqW)
                val expectedAtLeast =
                    if (minFactor == 0) 1f else 1f / Integer.highestOneBit(minFactor)
                assertEquals(
                    expectedAtLeast,
                    com.bumptech.glide.core.load.resource.bitmap.CoreDownsampleStrategy.AT_LEAST
                        .getScaleFactor(srcW, srcW, reqW, reqW),
                )

                val maxFactor = kotlin.math.ceil((srcW / reqW.toFloat()).toDouble()).toInt()
                val lesser = maxOf(1, Integer.highestOneBit(maxFactor))
                val greater = lesser shl (if (lesser < maxFactor) 1 else 0)
                val expectedAtMost = 1f / greater
                assertEquals(
                    expectedAtMost,
                    com.bumptech.glide.core.load.resource.bitmap.CoreDownsampleStrategy.AT_MOST
                        .getScaleFactor(srcW, srcW, reqW, reqW),
                )
            }
        }
    }

    @Test
    public fun gifHeaderUnsignedShortMatchesGif89aLittleEndian() {
        val raw =
            java.nio.ByteBuffer.allocate(GIF_HEADER_TEST_LENGTH)
                .order(java.nio.ByteOrder.LITTLE_ENDIAN)
                .put("GIF89a".encodeToByteArray())
                // Unsigned 0x8001 -> 32769 per GIF89a (must not sign-extend to -32767)
                .putShort(UNSIGNED_SHORT_RAW_BITS.toShort())
                .putShort(EXPECTED_GIF_HEIGHT.toShort())
                .put(0.toByte())
                .put(0.toByte())
                .put(0.toByte())
                .put(GIF_TRAILER_BYTE.toByte())
                .array()
        val expectedWidth =
            java.nio.ByteBuffer.wrap(raw, GIF_WIDTH_OFFSET, Short.SIZE_BYTES)
                .order(java.nio.ByteOrder.LITTLE_ENDIAN)
                .getShort()
                .toInt() and UNSIGNED_SHORT_MASK
        val header =
            com.bumptech.glide.core.gifdecoder.CoreGifHeaderParser().setData(raw).parseHeader()
        assertEquals(expectedWidth, header.width)
        assertEquals(EXPECTED_GIF_HEIGHT, header.height)
        assertEquals(com.bumptech.glide.core.gifdecoder.CoreGifDecoder.STATUS_OK, header.status)

        val oversized =
            java.nio.ByteBuffer.allocate(GIF_HEADER_TEST_LENGTH)
                .order(java.nio.ByteOrder.LITTLE_ENDIAN)
                .put("GIF89a".encodeToByteArray())
                .putShort(OVERSIZED_DIM.toShort())
                .putShort(OVERSIZED_DIM.toShort())
                .put(0.toByte())
                .put(0.toByte())
                .put(0.toByte())
                .put(GIF_TRAILER_BYTE.toByte())
                .array()
        val oversizedHeader =
            com.bumptech.glide.core.gifdecoder
                .CoreGifHeaderParser()
                .setData(oversized)
                .parseHeader()
        assertEquals(
            com.bumptech.glide.core.gifdecoder.CoreGifDecoder.STATUS_FORMAT_ERROR,
            oversizedHeader.status,
        )
    }

    private companion object {
        private const val RANDOM_SEED = 0x5EED1234
        private const val MAX_BOUNDARY_LENGTH = 260
        private const val LARGE_PAYLOAD_SIZE = 8192
        private const val MAX_CHUNK_STEP = 131
        private const val HTTP_AGENT_PROPERTY = "http.agent"
        private const val GIF_HEADER_TEST_LENGTH = 14
        private const val UNSIGNED_SHORT_RAW_BITS = 0x8001
        private const val UNSIGNED_SHORT_MASK = 0xFFFF
        private const val OVERSIZED_DIM = 32767
        private const val EXPECTED_GIF_HEIGHT = 320
        private const val GIF_TRAILER_BYTE = 0x3B
        private const val GIF_WIDTH_OFFSET = 6
    }
}
