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

    private companion object {
        private const val RANDOM_SEED = 0x5EED1234
        private const val MAX_BOUNDARY_LENGTH = 260
        private const val LARGE_PAYLOAD_SIZE = 8192
        private const val MAX_CHUNK_STEP = 131
        private const val HTTP_AGENT_PROPERTY = "http.agent"
    }
}
