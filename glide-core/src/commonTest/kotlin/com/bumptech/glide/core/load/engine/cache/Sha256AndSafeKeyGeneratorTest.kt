package com.bumptech.glide.core.load.engine.cache

import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.KeyDigest
import com.bumptech.glide.core.util.sha256BytesToHex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

public class Sha256AndSafeKeyGeneratorTest {
    @Test
    public fun nistFips1804TestVectorsMatchBothPureAndPlatformDigest() {
        assertSha256("", EMPTY_SHA256)
        assertSha256("abc", ABC_SHA256)
        assertSha256(
            "abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq",
            VECTOR_448_BIT_SHA256,
        )
        assertSha256(
            "abcdefghbcdefghicdefghijdefghijkefghijklfghijklmghijklmnhijklmno" +
                "ijklmnopjklmnopqklmnopqrlmnopqrsmnopqrstnopqrstu",
            VECTOR_896_BIT_SHA256,
        )
    }

    @Test
    public fun boundaryBlockLengths55To65MatchBetweenPureAndPlatform() {
        val boundaryLengths = listOf(0, 1, 55, 56, 57, 63, 64, 65, 119, 120, 127, 128, 129)
        for (len in boundaryLengths) {
            val payload = ByteArray(len) { idx -> ((idx * PATTERN_STEP) and BYTE_MASK).toByte() }
            val pure = PureKotlinSha256Digest().apply { update(payload) }.digest()
            val platform = Sha256Digest().apply { update(payload) }.digest()
            assertEquals(
                sha256BytesToHex(platform),
                sha256BytesToHex(pure),
                "Mismatch at boundary length $len",
            )
        }
    }

    @Test
    public fun oneMillionAsMatchesNistVector() {
        val chunk = ByteArray(CHUNK_SIZE) { 'a'.code.toByte() }
        val pure = PureKotlinSha256Digest()
        val platform = Sha256Digest()
        repeat(ONE_MILLION / CHUNK_SIZE) {
            pure.update(chunk)
            platform.update(chunk)
        }
        assertEquals(MILLION_A_SHA256, sha256BytesToHex(pure.digest()))
        assertEquals(MILLION_A_SHA256, sha256BytesToHex(platform.digest()))
    }

    @Test
    public fun chunkedUpdateByteUpdateIntAndResetWorkIdentically() {
        val pure = PureKotlinSha256Digest()
        val platform = Sha256Digest()

        // Dirty then reset.
        pure.updateUtf8("discard-me")
        platform.updateUtf8("discard-me")
        pure.reset()
        platform.reset()

        val slice = "xx_hello_yy".encodeToByteArray()
        pure.update(slice, offset = SLICE_OFFSET, length = SLICE_LENGTH)
        platform.update(slice, offset = SLICE_OFFSET, length = SLICE_LENGTH)

        pure.updateByte(':'.code.toByte())
        platform.updateByte(':'.code.toByte())

        pure.updateInt(SAMPLE_INT)
        platform.updateInt(SAMPLE_INT)

        val expected = sha256BytesToHex(platform.digest())
        val actual = sha256BytesToHex(pure.digest())
        assertEquals(expected, actual)

        // Post-digest auto-reset should produce empty SHA-256.
        assertEquals(EMPTY_SHA256, sha256BytesToHex(pure.digest()))
        assertEquals(EMPTY_SHA256, sha256BytesToHex(platform.digest()))
    }

    @Test
    public fun safeKeyGeneratorProducesValid64CharHexKeysAndCachesResults() {
        val generator = CoreSafeKeyGenerator()
        val diskCacheRegex = Regex("[a-f0-9]{64}")
        val seen = HashSet<String>()

        for (i in 0 until KEY_COUNT) {
            val key = StringKey(i.toString())
            val safeKey = generator.getSafeKey(key)
            assertTrue(diskCacheRegex.matches(safeKey), "Invalid safe key: $safeKey")
            assertTrue(seen.add(safeKey), "Duplicate safe key for $i")
            assertEquals(safeKey, generator.getSafeKey(key))
        }
    }

    @Test
    public fun safeKeyGeneratorResetsPooledDigestAfterException() {
        val generator = CoreSafeKeyGenerator()
        val failingKey =
            object : CoreKey {
                override fun updateDiskCacheKey(digest: KeyDigest) {
                    digest.updateUtf8("partial-corrupt-data")
                    throw IllegalStateException("simulated failure")
                }

                override fun equals(other: Any?): Boolean = this === other

                override fun hashCode(): Int = 1
            }

        assertFailsWith<IllegalStateException> { generator.getSafeKey(failingKey) }

        val cleanKey = StringKey("abc")
        assertEquals(ABC_SHA256, generator.getSafeKey(cleanKey))
    }

    private fun assertSha256(input: String, expectedHex: String) {
        val bytes = input.encodeToByteArray()
        val pureDigest = PureKotlinSha256Digest()
        pureDigest.update(bytes)
        assertEquals(expectedHex, sha256BytesToHex(pureDigest.digest()))

        val platformDigest = Sha256Digest()
        platformDigest.update(bytes)
        assertEquals(expectedHex, sha256BytesToHex(platformDigest.digest()))
    }

    private class StringKey(private val id: String) : CoreKey {
        override fun updateDiskCacheKey(digest: KeyDigest) {
            digest.updateUtf8(id)
        }

        override fun equals(other: Any?): Boolean = other is StringKey && id == other.id

        override fun hashCode(): Int = id.hashCode()
    }

    private companion object {
        private const val EMPTY_SHA256 =
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        private const val ABC_SHA256 =
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        private const val VECTOR_448_BIT_SHA256 =
            "248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1"
        private const val VECTOR_896_BIT_SHA256 =
            "cf5b16a778af8380036ce59e7b0492370b249b11e8f07a51afac45037afee9d1"
        private const val MILLION_A_SHA256 =
            "cdc76e5c9914fb9281a1c7e284d73e67f1809a48a497200e046d39ccc7112cd0"
        private const val PATTERN_STEP = 37
        private const val BYTE_MASK = 0xFF
        private const val CHUNK_SIZE = 1000
        private const val ONE_MILLION = 1_000_000
        private const val SLICE_OFFSET = 3
        private const val SLICE_LENGTH = 5
        private const val SAMPLE_INT = 0x01020304
        private const val KEY_COUNT = 1000
    }
}
