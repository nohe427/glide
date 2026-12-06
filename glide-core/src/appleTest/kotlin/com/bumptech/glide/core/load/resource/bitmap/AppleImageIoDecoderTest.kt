@file:OptIn(ExperimentalForeignApi::class)

package com.bumptech.glide.core.load.resource.bitmap

import com.bumptech.glide.core.ApplePlatformImage
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.loadRepoFixture
import com.bumptech.glide.core.request.target.CoreTarget
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.cinterop.ExperimentalForeignApi
import okio.Buffer
import okio.FileSystem
import okio.Path.Companion.toPath
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID

class AppleImageIoDecoderTest {
    private val sourceDecoder = AppleImageIoDecoder()
    private val byteArrayDecoder = AppleImageIoByteArrayDecoder()
    private val pathDecoder = AppleImageIoPathDecoder()

    @Test
    fun decodesAndNormalizesAllEightLandscapeExifSamples() {
        val landscapeRefRes =
            assertNotNull(
                byteArrayDecoder.decode(
                    loadRepoFixture("exifsamples/Landscape_1.jpg"),
                    CoreTarget.SIZE_ORIGINAL,
                    CoreTarget.SIZE_ORIGINAL,
                    CoreOptions(),
                )
            )
        val landscapeRef = landscapeRefRes.get()
        assertTrue(landscapeRef.width > landscapeRef.height)

        for (orientation in EXIF_MIN..EXIF_MAX) {
            val bytes = loadRepoFixture("exifsamples/Landscape_$orientation.jpg")
            val res =
                assertNotNull(
                    sourceDecoder.decode(
                        Buffer().write(bytes),
                        CoreTarget.SIZE_ORIGINAL,
                        CoreTarget.SIZE_ORIGINAL,
                        CoreOptions(),
                    ),
                    "Failed to decode Landscape_$orientation.jpg",
                )
            val image = res.get()
            assertEquals(landscapeRef.width, image.width, "Landscape_$orientation width")
            assertEquals(landscapeRef.height, image.height, "Landscape_$orientation height")
            assertTrue(image.byteSize > 0)
            res.recycle()
        }
        landscapeRefRes.recycle()
    }

    @Test
    fun decodesAndNormalizesAllEightPortraitExifSamples() {
        val portraitRefRes =
            assertNotNull(
                byteArrayDecoder.decode(
                    loadRepoFixture("exifsamples/Portrait_1.jpg"),
                    CoreTarget.SIZE_ORIGINAL,
                    CoreTarget.SIZE_ORIGINAL,
                    CoreOptions(),
                )
            )
        val portraitRef = portraitRefRes.get()
        assertTrue(portraitRef.height > portraitRef.width)

        for (orientation in EXIF_MIN..EXIF_MAX) {
            val bytes = loadRepoFixture("exifsamples/Portrait_$orientation.jpg")
            val res =
                assertNotNull(
                    byteArrayDecoder.decode(
                        bytes,
                        CoreTarget.SIZE_ORIGINAL,
                        CoreTarget.SIZE_ORIGINAL,
                        CoreOptions(),
                    ),
                    "Failed to decode Portrait_$orientation.jpg",
                )
            val image = res.get()
            assertEquals(portraitRef.width, image.width, "Portrait_$orientation width")
            assertEquals(portraitRef.height, image.height, "Portrait_$orientation height")
            res.recycle()
        }
        portraitRefRes.recycle()
    }

    @Test
    fun downsamplesWithCoreDownsampleStrategyAndDecodesFromFilePath() {
        val jpegBytes = loadRepoFixture("exifsamples/Landscape_6.jpg")
        val options =
            CoreOptions().set(CoreDownsampleStrategy.OPTION, CoreDownsampleStrategy.FIT_CENTER)
        val downsampledRes =
            assertNotNull(byteArrayDecoder.decode(jpegBytes, TARGET_DIM, TARGET_DIM, options))
        val downsampled = downsampledRes.get()
        assertTrue(maxOf(downsampled.width, downsampled.height) <= TARGET_DIM)
        assertTrue(downsampled.width > downsampled.height)
        downsampledRes.recycle()

        val tempDir = NSTemporaryDirectory().toPath() / "glide-apple-imageio-${NSUUID().UUIDString}"
        FileSystem.SYSTEM.createDirectories(tempDir)
        val filePath = tempDir / "sample.jpg"
        try {
            FileSystem.SYSTEM.write(filePath) { write(jpegBytes) }
            assertTrue(pathDecoder.handles(filePath, CoreOptions()))
            val pathRes =
                assertNotNull(pathDecoder.decode(filePath, TARGET_DIM, TARGET_DIM, options))
            val fromPath = pathRes.get()
            assertTrue(maxOf(fromPath.width, fromPath.height) <= TARGET_DIM)
            assertTrue(fromPath.width > fromPath.height)
            pathRes.recycle()
        } finally {
            FileSystem.SYSTEM.deleteRecursively(tempDir, mustExist = false)
        }
    }

    @Test
    fun byteSizeRemainsStableAfterIdempotentRecycleAndInvalidPayloadsReturnNull() {
        val bytes = loadRepoFixture("exifsamples/Landscape_1.jpg")
        val resource =
            assertNotNull(byteArrayDecoder.decode(bytes, TARGET_DIM, TARGET_DIM, CoreOptions()))
        val image = resource.get()
        val initialByteSize = image.byteSize
        assertTrue(initialByteSize > 0)
        assertFalse(image.isRecycled)

        val retainedCopy = ApplePlatformImage.retaining(image.cgImage)
        assertEquals(image.width, retainedCopy.width)
        assertEquals(image.height, retainedCopy.height)

        resource.recycle()
        resource.recycle()
        image.recycle()
        assertTrue(image.isRecycled)
        assertEquals(initialByteSize, image.byteSize)
        assertFailsWith<IllegalStateException> { image.cgImage }

        // Independent retained copy remains valid until recycled itself.
        assertFalse(retainedCopy.isRecycled)
        retainedCopy.recycle()
        assertTrue(retainedCopy.isRecycled)

        assertNull(byteArrayDecoder.decode(ByteArray(0), TARGET_DIM, TARGET_DIM, CoreOptions()))
        assertNull(
            byteArrayDecoder.decode(
                "not-an-image".encodeToByteArray(),
                TARGET_DIM,
                TARGET_DIM,
                CoreOptions(),
            )
        )
    }

    private companion object {
        private const val EXIF_MIN = 1
        private const val EXIF_MAX = 8
        private const val TARGET_DIM = 128
    }
}
