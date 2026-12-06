package com.bumptech.glide.core.load.engine.cache

import com.bumptech.glide.core.util.sha256BytesToHex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class AppleSha256DigestTest {
    @Test
    fun commonCryptoSha256MatchesNistTestVectorsAndAutoResets() {
        val digest = Sha256Digest()

        assertEquals(EMPTY_SHA256, sha256BytesToHex(digest.digest()))

        digest.update("abc".encodeToByteArray())
        assertEquals(ABC_SHA256, sha256BytesToHex(digest.digest()))

        // Post-digest auto-reset must yield empty SHA-256.
        assertEquals(EMPTY_SHA256, sha256BytesToHex(digest.digest()))
    }

    @Test
    fun chunkedUpdatesUpdateByteUpdateIntAndResetMatchPureKotlinDigest() {
        val apple = Sha256Digest()
        val pure = PureKotlinSha256Digest()

        apple.update("dirty".encodeToByteArray())
        apple.reset()

        val slice = "00_glide-apple_99".encodeToByteArray()
        apple.update(slice, offset = SLICE_OFFSET, length = SLICE_LENGTH)
        pure.update(slice, offset = SLICE_OFFSET, length = SLICE_LENGTH)

        apple.updateByte(':'.code.toByte())
        pure.updateByte(':'.code.toByte())

        apple.updateInt(SAMPLE_INT)
        pure.updateInt(SAMPLE_INT)

        assertEquals(sha256BytesToHex(pure.digest()), sha256BytesToHex(apple.digest()))

        // Zero-length update on empty array must not fail.
        apple.update(ByteArray(0), offset = 0, length = 0)
        assertEquals(EMPTY_SHA256, sha256BytesToHex(apple.digest()))
    }

    @Test
    fun rejectsOutOfBoundsSlices() {
        val digest = Sha256Digest()
        val data = ByteArray(SLICE_LENGTH)
        assertFailsWith<IllegalArgumentException> { digest.update(data, offset = -1, length = 1) }
        assertFailsWith<IllegalArgumentException> { digest.update(data, offset = 0, length = -1) }
        assertFailsWith<IllegalArgumentException> {
            digest.update(data, offset = 2, length = SLICE_LENGTH)
        }
    }

    private companion object {
        private const val EMPTY_SHA256 =
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        private const val ABC_SHA256 =
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        private const val SLICE_OFFSET = 3
        private const val SLICE_LENGTH = 11
        private const val SAMPLE_INT = 0x12345678
    }
}
