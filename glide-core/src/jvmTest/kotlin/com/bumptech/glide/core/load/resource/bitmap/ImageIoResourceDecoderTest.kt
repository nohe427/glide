package com.bumptech.glide.core.load.resource.bitmap

import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.core.loadRepoFixture
import com.bumptech.glide.core.request.target.CoreTarget
import java.awt.GraphicsEnvironment
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import okio.Buffer
import okio.Path.Companion.toOkioPath

@Suppress("TooManyFunctions")
class ImageIoResourceDecoderTest {
    private val headerParsers = listOf(CoreDefaultImageHeaderParser())
    private val arrayPool = CoreLruArrayPool()
    private val sourceDecoder = ImageIoResourceDecoder(headerParsers, arrayPool)
    private val byteArrayDecoder = ImageIoByteArrayDecoder(headerParsers, arrayPool)
    private val pathDecoder = ImageIoPathDecoder(headerParsers, arrayPool)

    @Test
    fun runsInHeadlessMode() {
        assertTrue(
            GraphicsEnvironment.isHeadless(),
            "jvmTest must execute with -Djava.awt.headless=true",
        )
    }

    @Test
    fun decodesAndOrientsAllEightLandscapeExifSamplesIdenticallyToNormal() {
        val referenceResource =
            assertNotNull(
                byteArrayDecoder.decode(
                    loadRepoFixture("exifsamples/Landscape_1.jpg"),
                    CoreTarget.SIZE_ORIGINAL,
                    CoreTarget.SIZE_ORIGINAL,
                    CoreOptions(),
                )
            )
        val reference = referenceResource.get().toBufferedImage()
        assertTrue(
            reference.width > reference.height,
            "Landscape_1 must be wider than tall: ${reference.width}x${reference.height}",
        )

        for (orientation in EXIF_ORIENTATION_MIN..EXIF_ORIENTATION_MAX) {
            val bytes = loadRepoFixture("exifsamples/Landscape_$orientation.jpg")
            val decodedRes =
                assertNotNull(
                    sourceDecoder.decode(
                        Buffer().write(bytes),
                        CoreTarget.SIZE_ORIGINAL,
                        CoreTarget.SIZE_ORIGINAL,
                        CoreOptions(),
                    ),
                    "Failed to decode Landscape_$orientation.jpg",
                )
            val actual = decodedRes.get().toBufferedImage()
            assertEquals(
                reference.width,
                actual.width,
                "Width mismatch for Landscape_$orientation.jpg",
            )
            assertEquals(
                reference.height,
                actual.height,
                "Height mismatch for Landscape_$orientation.jpg",
            )
            val meanDiff = computeMeanChannelDiff(reference, actual)
            assertTrue(
                meanDiff < MAX_EXIF_MEAN_CHANNEL_DIFF,
                "Landscape_$orientation.jpg pixels diverged from Landscape_1.jpg " +
                    "(meanDiff=$meanDiff)",
            )
            decodedRes.recycle()
        }

        // Verify orientation 0 (unspecified) also decodes cleanly.
        val zeroRes =
            assertNotNull(
                byteArrayDecoder.decode(
                    loadRepoFixture("exifsamples/Landscape_0.jpg"),
                    CoreTarget.SIZE_ORIGINAL,
                    CoreTarget.SIZE_ORIGINAL,
                    CoreOptions(),
                )
            )
        assertEquals(reference.width, zeroRes.get().width)
        assertEquals(reference.height, zeroRes.get().height)
        zeroRes.recycle()
        referenceResource.recycle()
    }

    @Test
    fun decodesAndOrientsAllEightPortraitExifSamplesIdenticallyToNormal() {
        val referenceResource =
            assertNotNull(
                byteArrayDecoder.decode(
                    loadRepoFixture("exifsamples/Portrait_1.jpg"),
                    CoreTarget.SIZE_ORIGINAL,
                    CoreTarget.SIZE_ORIGINAL,
                    CoreOptions(),
                )
            )
        val reference = referenceResource.get().toBufferedImage()
        assertTrue(
            reference.height > reference.width,
            "Portrait_1 must be taller than wide: ${reference.width}x${reference.height}",
        )

        for (orientation in EXIF_ORIENTATION_MIN..EXIF_ORIENTATION_MAX) {
            val bytes = loadRepoFixture("exifsamples/Portrait_$orientation.jpg")
            val decodedRes =
                assertNotNull(
                    sourceDecoder.decode(
                        Buffer().write(bytes),
                        CoreTarget.SIZE_ORIGINAL,
                        CoreTarget.SIZE_ORIGINAL,
                        CoreOptions(),
                    ),
                    "Failed to decode Portrait_$orientation.jpg",
                )
            val actual = decodedRes.get().toBufferedImage()
            assertEquals(
                reference.width,
                actual.width,
                "Width mismatch for Portrait_$orientation.jpg",
            )
            assertEquals(
                reference.height,
                actual.height,
                "Height mismatch for Portrait_$orientation.jpg",
            )
            val meanDiff = computeMeanChannelDiff(reference, actual)
            assertTrue(
                meanDiff < MAX_EXIF_MEAN_CHANNEL_DIFF,
                "Portrait_$orientation.jpg pixels diverged from Portrait_1.jpg " +
                    "(meanDiff=$meanDiff)",
            )
            decodedRes.recycle()
        }

        val zeroRes =
            assertNotNull(
                byteArrayDecoder.decode(
                    loadRepoFixture("exifsamples/Portrait_0.jpg"),
                    CoreTarget.SIZE_ORIGINAL,
                    CoreTarget.SIZE_ORIGINAL,
                    CoreOptions(),
                )
            )
        assertEquals(reference.width, zeroRes.get().width)
        assertEquals(reference.height, zeroRes.get().height)
        zeroRes.recycle()
        referenceResource.recycle()
    }

    @Test
    fun subsamplesRotatedExifImagesUsingOrientedDimensionsAndDownsampleStrategy() {
        val rotatedLandscapeBytes = loadRepoFixture("exifsamples/Landscape_6.jpg")
        val fullRes =
            assertNotNull(
                byteArrayDecoder.decode(
                    rotatedLandscapeBytes,
                    CoreTarget.SIZE_ORIGINAL,
                    CoreTarget.SIZE_ORIGINAL,
                    CoreOptions(),
                )
            )
        val fullW = fullRes.get().width
        val fullH = fullRes.get().height
        assertTrue(fullW > fullH)
        fullRes.recycle()

        val atMostOptions =
            CoreOptions().set(CoreDownsampleStrategy.OPTION, CoreDownsampleStrategy.AT_MOST)
        val subsampledRes =
            assertNotNull(
                byteArrayDecoder.decode(
                    rotatedLandscapeBytes,
                    SUBSAMPLE_TARGET_W,
                    SUBSAMPLE_TARGET_H,
                    atMostOptions,
                )
            )
        val subW = subsampledRes.get().width
        val subH = subsampledRes.get().height
        assertTrue(subW > subH, "Rotated landscape must remain landscape after subsampling")
        assertTrue(subW < fullW && subH < fullH, "Expected downsampled size, got ${subW}x$subH")
        assertTrue(subW <= SUBSAMPLE_TARGET_W, "AT_MOST width $subW exceeded $SUBSAMPLE_TARGET_W")
        subsampledRes.recycle()

        val noneOptions =
            CoreOptions().set(CoreDownsampleStrategy.OPTION, CoreDownsampleStrategy.NONE)
        val noneRes =
            assertNotNull(
                byteArrayDecoder.decode(
                    rotatedLandscapeBytes,
                    SUBSAMPLE_TARGET_W,
                    SUBSAMPLE_TARGET_H,
                    noneOptions,
                )
            )
        assertEquals(fullW, noneRes.get().width)
        assertEquals(fullH, noneRes.get().height)
        noneRes.recycle()
    }

    @Test
    fun decodesPngAndBmpViaSourceAndByteArray() {
        val pngBytes = encodeTestImage("png", BufferedImage.TYPE_INT_ARGB, ALPHA_RED)
        val bmpBytes = encodeTestImage("bmp", BufferedImage.TYPE_INT_RGB, OPAQUE_GREEN)

        val pngRes =
            assertNotNull(
                sourceDecoder.decode(
                    Buffer().write(pngBytes),
                    CoreTarget.SIZE_ORIGINAL,
                    CoreTarget.SIZE_ORIGINAL,
                    CoreOptions(),
                )
            )
        assertEquals(SYNTH_W, pngRes.get().width)
        assertEquals(SYNTH_H, pngRes.get().height)
        assertEquals(ALPHA_RED, pngRes.get().toBufferedImage().getRGB(0, 0))
        pngRes.recycle()

        val bmpRes =
            assertNotNull(
                byteArrayDecoder.decode(
                    bmpBytes,
                    CoreTarget.SIZE_ORIGINAL,
                    CoreTarget.SIZE_ORIGINAL,
                    CoreOptions(),
                )
            )
        assertEquals(SYNTH_W, bmpRes.get().width)
        assertEquals(SYNTH_H, bmpRes.get().height)
        assertEquals(OPAQUE_GREEN, bmpRes.get().toBufferedImage().getRGB(0, 0))
        bmpRes.recycle()
    }

    @Test
    fun decodesJpegViaFilePathAndGifViaSource() {
        val jpegBytes = encodeTestImage("jpg", BufferedImage.TYPE_INT_RGB, OPAQUE_BLUE)
        val gifBytes = loadRepoFixture("library/test/src/test/resources/test.gif")

        val tempFile = File.createTempFile("glide-imageio-test-", ".jpg")
        try {
            tempFile.writeBytes(jpegBytes)
            val path = tempFile.toOkioPath()
            assertTrue(pathDecoder.handles(path, CoreOptions()))
            val jpegRes =
                assertNotNull(
                    pathDecoder.decode(
                        path,
                        CoreTarget.SIZE_ORIGINAL,
                        CoreTarget.SIZE_ORIGINAL,
                        CoreOptions(),
                    )
                )
            assertEquals(SYNTH_W, jpegRes.get().width)
            assertEquals(SYNTH_H, jpegRes.get().height)
            jpegRes.recycle()
        } finally {
            tempFile.delete()
        }

        val gifRes =
            assertNotNull(
                sourceDecoder.decode(
                    Buffer().write(gifBytes),
                    CoreTarget.SIZE_ORIGINAL,
                    CoreTarget.SIZE_ORIGINAL,
                    CoreOptions(),
                )
            )
        assertTrue(gifRes.get().width > 0 && gifRes.get().height > 0)
        gifRes.recycle()
    }

    @Test
    fun applyExifOrientationMapsExactCornerPixelsAndHandlesIndexedImages() {
        val src = createCornerTaggedImage(BufferedImage.TYPE_INT_ARGB)

        // 1: identity
        val o1 = ImageIoResourceDecoder.applyExifOrientation(src, EXIF_NORMAL)
        assertCorners(o1, CORNER_TL, CORNER_TR, CORNER_BL, CORNER_BR)

        // 2: flip horizontal
        val o2 = ImageIoResourceDecoder.applyExifOrientation(src, EXIF_FLIP_H)
        assertCorners(o2, CORNER_TR, CORNER_TL, CORNER_BR, CORNER_BL)

        // 3: rotate 180
        val o3 = ImageIoResourceDecoder.applyExifOrientation(src, EXIF_ROTATE_180)
        assertCorners(o3, CORNER_BR, CORNER_BL, CORNER_TR, CORNER_TL)

        // 4: flip vertical
        val o4 = ImageIoResourceDecoder.applyExifOrientation(src, EXIF_FLIP_V)
        assertCorners(o4, CORNER_BL, CORNER_BR, CORNER_TL, CORNER_TR)

        // 5: transpose (swap x, y)
        val o5 = ImageIoResourceDecoder.applyExifOrientation(src, EXIF_TRANSPOSE)
        assertEquals(CORNER_IMG_H, o5.width)
        assertEquals(CORNER_IMG_W, o5.height)
        assertCorners(o5, CORNER_TL, CORNER_BL, CORNER_TR, CORNER_BR)

        // 6: rotate 90 CW
        val o6 = ImageIoResourceDecoder.applyExifOrientation(src, EXIF_ROTATE_90)
        assertEquals(CORNER_IMG_H, o6.width)
        assertEquals(CORNER_IMG_W, o6.height)
        assertCorners(o6, CORNER_BL, CORNER_TL, CORNER_BR, CORNER_TR)

        // 7: transverse (rotate 270 CW + flip H)
        val o7 = ImageIoResourceDecoder.applyExifOrientation(src, EXIF_TRANSVERSE)
        assertEquals(CORNER_IMG_H, o7.width)
        assertEquals(CORNER_IMG_W, o7.height)
        assertCorners(o7, CORNER_BR, CORNER_TR, CORNER_BL, CORNER_TL)

        // 8: rotate 270 CW (90 CCW)
        val o8 = ImageIoResourceDecoder.applyExifOrientation(src, EXIF_ROTATE_270)
        assertEquals(CORNER_IMG_H, o8.width)
        assertEquals(CORNER_IMG_W, o8.height)
        assertCorners(o8, CORNER_TR, CORNER_BR, CORNER_TL, CORNER_BL)

        // Indexed image type must transform cleanly without ImagingOpException
        val indexed = BufferedImage(CORNER_IMG_W, CORNER_IMG_H, BufferedImage.TYPE_BYTE_INDEXED)
        val rotatedIndexed = ImageIoResourceDecoder.applyExifOrientation(indexed, EXIF_ROTATE_90)
        assertEquals(CORNER_IMG_H, rotatedIndexed.width)
        assertEquals(CORNER_IMG_W, rotatedIndexed.height)
    }

    @Test
    fun invalidAndEmptyInputsReturnNullCleanly() {
        assertFalse(byteArrayDecoder.handles(ByteArray(0), CoreOptions()))
        assertFalse(sourceDecoder.handles(Buffer(), CoreOptions()))
        assertNull(
            byteArrayDecoder.decode(
                ByteArray(0),
                CoreTarget.SIZE_ORIGINAL,
                CoreTarget.SIZE_ORIGINAL,
                CoreOptions(),
            )
        )
        assertNull(
            byteArrayDecoder.decode(
                "not-an-image".encodeToByteArray(),
                CoreTarget.SIZE_ORIGINAL,
                CoreTarget.SIZE_ORIGINAL,
                CoreOptions(),
            )
        )
        val missingPath = File("/nonexistent-glide-path-${System.nanoTime()}.png").toOkioPath()
        assertFalse(pathDecoder.handles(missingPath, CoreOptions()))
        assertNull(
            pathDecoder.decode(
                missingPath,
                CoreTarget.SIZE_ORIGINAL,
                CoreTarget.SIZE_ORIGINAL,
                CoreOptions(),
            )
        )
    }

    @Test
    fun subPow2DownscalingProducesExactTargetDimensionsAcrossDecodersAndAlpha() {
        val quadrant256 = encodeQuadrantPng(SOURCE_256, SOURCE_256)
        val quadrant127 = encodeQuadrantPng(SOURCE_127, SOURCE_127)
        val fitCenterOpts =
            CoreOptions().set(CoreDownsampleStrategy.OPTION, CoreDownsampleStrategy.FIT_CENTER)

        val res90 =
            assertNotNull(byteArrayDecoder.decode(quadrant256, TARGET_90, TARGET_90, fitCenterOpts))
        val img90 = res90.get().toBufferedImage()
        assertEquals(TARGET_90, img90.width)
        assertEquals(TARGET_90, img90.height)
        assertQuadrantRgb(img90)
        res90.recycle()

        val sourceRes90 =
            assertNotNull(
                sourceDecoder.decode(
                    Buffer().write(quadrant256),
                    TARGET_90,
                    TARGET_90,
                    fitCenterOpts,
                )
            )
        assertEquals(TARGET_90, sourceRes90.get().width)
        assertEquals(TARGET_90, sourceRes90.get().height)
        sourceRes90.recycle()

        val tempFile = File.createTempFile("glide-imageio-subpow2-", ".png")
        try {
            tempFile.writeBytes(quadrant127)
            val pathRes64 =
                assertNotNull(
                    pathDecoder.decode(tempFile.toOkioPath(), TARGET_64, TARGET_64, fitCenterOpts)
                )
            assertEquals(TARGET_64, pathRes64.get().width)
            assertEquals(TARGET_64, pathRes64.get().height)
            pathRes64.recycle()
        } finally {
            tempFile.delete()
        }

        val alphaPng =
            encodeSolidImage(SOURCE_256, SOURCE_256, "png", BufferedImage.TYPE_INT_ARGB, ALPHA_RED)
        val alphaScaled =
            assertNotNull(byteArrayDecoder.decode(alphaPng, TARGET_90, TARGET_90, fitCenterOpts))
        val alphaImg = alphaScaled.get().toBufferedImage()
        assertEquals(TARGET_90, alphaImg.width)
        assertEquals(TARGET_90, alphaImg.height)
        assertEquals(ALPHA_RED, alphaImg.getRGB(TARGET_90 / 2, TARGET_90 / 2))
        alphaScaled.recycle()
    }

    @Test
    fun subPow2DownscalingMatchesAllSixStrategies() {
        val landscapeJpeg = loadRepoFixture("exifsamples/Landscape_1.jpg")
        val expectedByStrategy =
            listOf(
                CoreDownsampleStrategy.FIT_CENTER to (TARGET_100 to FIT_CENTER_LANDSCAPE_H),
                CoreDownsampleStrategy.CENTER_INSIDE to (TARGET_100 to FIT_CENTER_LANDSCAPE_H),
                CoreDownsampleStrategy.CENTER_OUTSIDE to (CENTER_OUTSIDE_LANDSCAPE_W to TARGET_100),
                CoreDownsampleStrategy.AT_LEAST to (HALF_LANDSCAPE_W to HALF_LANDSCAPE_H),
                CoreDownsampleStrategy.AT_MOST to (QUARTER_LANDSCAPE_W to QUARTER_LANDSCAPE_H),
                CoreDownsampleStrategy.NONE to (LANDSCAPE_W to LANDSCAPE_H),
            )
        for ((strategy, expected) in expectedByStrategy) {
            val opts = CoreOptions().set(CoreDownsampleStrategy.OPTION, strategy)
            val res =
                assertNotNull(byteArrayDecoder.decode(landscapeJpeg, TARGET_100, TARGET_100, opts))
            assertEquals(expected.first, res.get().width, "$strategy width mismatch")
            assertEquals(expected.second, res.get().height, "$strategy height mismatch")
            res.recycle()
        }
    }

    @Test
    fun subPow2DownscalingPreservesExifOrientationAndSizeOriginal() {
        val quadrant256 = encodeQuadrantPng(SOURCE_256, SOURCE_256)
        val fitCenterOpts =
            CoreOptions().set(CoreDownsampleStrategy.OPTION, CoreDownsampleStrategy.FIT_CENTER)
        val centerOutsideOpts =
            CoreOptions().set(CoreDownsampleStrategy.OPTION, CoreDownsampleStrategy.CENTER_OUTSIDE)

        val landRes =
            assertNotNull(
                byteArrayDecoder.decode(
                    loadRepoFixture("exifsamples/Landscape_6.jpg"),
                    TARGET_100,
                    TARGET_100,
                    fitCenterOpts,
                )
            )
        assertEquals(TARGET_100, landRes.get().width)
        assertEquals(FIT_CENTER_LANDSCAPE_H, landRes.get().height)
        landRes.recycle()

        val portRes =
            assertNotNull(
                byteArrayDecoder.decode(
                    loadRepoFixture("exifsamples/Portrait_6.jpg"),
                    TARGET_100,
                    TARGET_100,
                    fitCenterOpts,
                )
            )
        assertEquals(FIT_CENTER_LANDSCAPE_H, portRes.get().width)
        assertEquals(TARGET_100, portRes.get().height)
        portRes.recycle()

        val singleFitRes =
            assertNotNull(
                byteArrayDecoder.decode(
                    quadrant256,
                    TARGET_90,
                    CoreTarget.SIZE_ORIGINAL,
                    fitCenterOpts,
                )
            )
        assertEquals(TARGET_90, singleFitRes.get().width)
        assertEquals(TARGET_90, singleFitRes.get().height)
        singleFitRes.recycle()

        val singleOutsideRes =
            assertNotNull(
                byteArrayDecoder.decode(
                    quadrant256,
                    TARGET_90,
                    CoreTarget.SIZE_ORIGINAL,
                    centerOutsideOpts,
                )
            )
        assertEquals(SOURCE_256, singleOutsideRes.get().width)
        assertEquals(SOURCE_256, singleOutsideRes.get().height)
        singleOutsideRes.recycle()
    }

    @Test
    fun upscalingGuardPreventsUpscalingAcrossAllStrategies() {
        val quadrant100 = encodeQuadrantPng(TARGET_100, TARGET_100)
        val quadrant200x100 = encodeQuadrantPng(WIDE_200, TARGET_100)
        val allStrategies =
            listOf(
                CoreDownsampleStrategy.FIT_CENTER,
                CoreDownsampleStrategy.CENTER_INSIDE,
                CoreDownsampleStrategy.CENTER_OUTSIDE,
                CoreDownsampleStrategy.AT_LEAST,
                CoreDownsampleStrategy.AT_MOST,
                CoreDownsampleStrategy.NONE,
            )
        for (strategy in allStrategies) {
            val opts = CoreOptions().set(CoreDownsampleStrategy.OPTION, strategy)
            val res =
                assertNotNull(byteArrayDecoder.decode(quadrant100, TARGET_300, TARGET_300, opts))
            assertEquals(TARGET_100, res.get().width, "$strategy must not upscale width")
            assertEquals(TARGET_100, res.get().height, "$strategy must not upscale height")
            res.recycle()
        }

        val centerOutsideOpts =
            CoreOptions().set(CoreDownsampleStrategy.OPTION, CoreDownsampleStrategy.CENTER_OUTSIDE)
        val asymmetricRes =
            assertNotNull(
                byteArrayDecoder.decode(quadrant200x100, TARGET_150, TARGET_150, centerOutsideOpts)
            )
        assertEquals(WIDE_200, asymmetricRes.get().width)
        assertEquals(TARGET_100, asymmetricRes.get().height)
        asymmetricRes.recycle()
    }

    private fun encodeQuadrantPng(width: Int, height: Int): ByteArray {
        val img = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val halfW = width / 2
        val halfH = height / 2
        for (y in 0 until height) {
            for (x in 0 until width) {
                val color =
                    when {
                        x < halfW && y < halfH -> CORNER_TL
                        x >= halfW && y < halfH -> CORNER_TR
                        x < halfW && y >= halfH -> CORNER_BL
                        else -> CORNER_BR
                    }
                img.setRGB(x, y, color)
            }
        }
        val out = ByteArrayOutputStream()
        assertTrue(ImageIO.write(img, "png", out), "Failed to encode quadrant PNG")
        return out.toByteArray()
    }

    private fun encodeSolidImage(
        width: Int,
        height: Int,
        format: String,
        imageType: Int,
        argb: Int,
    ): ByteArray {
        val img = BufferedImage(width, height, imageType)
        for (y in 0 until height) {
            for (x in 0 until width) {
                img.setRGB(x, y, argb)
            }
        }
        val out = ByteArrayOutputStream()
        assertTrue(ImageIO.write(img, format, out), "Failed to encode $format")
        return out.toByteArray()
    }

    private fun assertQuadrantRgb(img: BufferedImage) {
        val q1 = img.width / QUARTER_DIVISOR
        val q3 = (img.width * THREE_QUARTERS_NUMERATOR) / QUARTER_DIVISOR
        assertEquals(CORNER_TL, img.getRGB(q1, q1))
        assertEquals(CORNER_TR, img.getRGB(q3, q1))
        assertEquals(CORNER_BL, img.getRGB(q1, q3))
        assertEquals(CORNER_BR, img.getRGB(q3, q3))
    }

    private fun encodeTestImage(format: String, imageType: Int, argb: Int): ByteArray =
        encodeSolidImage(SYNTH_W, SYNTH_H, format, imageType, argb)

    private fun createCornerTaggedImage(imageType: Int): BufferedImage =
        BufferedImage(CORNER_IMG_W, CORNER_IMG_H, imageType).apply {
            setRGB(0, 0, CORNER_TL)
            setRGB(CORNER_IMG_W - 1, 0, CORNER_TR)
            setRGB(0, CORNER_IMG_H - 1, CORNER_BL)
            setRGB(CORNER_IMG_W - 1, CORNER_IMG_H - 1, CORNER_BR)
        }

    private fun assertCorners(
        img: BufferedImage,
        expectedTl: Int,
        expectedTr: Int,
        expectedBl: Int,
        expectedBr: Int,
    ) {
        assertEquals(expectedTl, img.getRGB(0, 0), "top-left corner mismatch")
        assertEquals(expectedTr, img.getRGB(img.width - 1, 0), "top-right corner mismatch")
        assertEquals(expectedBl, img.getRGB(0, img.height - 1), "bottom-left corner mismatch")
        assertEquals(
            expectedBr,
            img.getRGB(img.width - 1, img.height - 1),
            "bottom-right corner mismatch",
        )
    }

    private fun computeMeanChannelDiff(a: BufferedImage, b: BufferedImage): Double {
        var totalDiff = 0L
        val pixelCount = a.width.toLong() * a.height.toLong()
        for (y in 0 until a.height) {
            for (x in 0 until a.width) {
                val rgbA = a.getRGB(x, y)
                val rgbB = b.getRGB(x, y)
                totalDiff +=
                    abs(
                        ((rgbA shr RED_SHIFT) and CHANNEL_MASK) -
                            ((rgbB shr RED_SHIFT) and CHANNEL_MASK)
                    )
                totalDiff +=
                    abs(
                        ((rgbA shr GREEN_SHIFT) and CHANNEL_MASK) -
                            ((rgbB shr GREEN_SHIFT) and CHANNEL_MASK)
                    )
                totalDiff += abs((rgbA and CHANNEL_MASK) - (rgbB and CHANNEL_MASK))
            }
        }
        return totalDiff.toDouble() / (pixelCount * CHANNELS_PER_RGB).toDouble()
    }

    private companion object {
        private const val EXIF_ORIENTATION_MIN = 1
        private const val EXIF_ORIENTATION_MAX = 8
        private const val EXIF_NORMAL = 1
        private const val EXIF_FLIP_H = 2
        private const val EXIF_ROTATE_180 = 3
        private const val EXIF_FLIP_V = 4
        private const val EXIF_TRANSPOSE = 5
        private const val EXIF_ROTATE_90 = 6
        private const val EXIF_TRANSVERSE = 7
        private const val EXIF_ROTATE_270 = 8
        private const val MAX_EXIF_MEAN_CHANNEL_DIFF = 5.0
        private const val SUBSAMPLE_TARGET_W = 200
        private const val SUBSAMPLE_TARGET_H = 150
        private const val SOURCE_256 = 256
        private const val SOURCE_127 = 127
        private const val LANDSCAPE_W = 320
        private const val LANDSCAPE_H = 240
        private const val HALF_LANDSCAPE_W = 160
        private const val HALF_LANDSCAPE_H = 120
        private const val QUARTER_LANDSCAPE_W = 80
        private const val QUARTER_LANDSCAPE_H = 60
        private const val FIT_CENTER_LANDSCAPE_H = 75
        private const val CENTER_OUTSIDE_LANDSCAPE_W = 133
        private const val WIDE_200 = 200
        private const val TARGET_64 = 64
        private const val TARGET_90 = 90
        private const val TARGET_100 = 100
        private const val TARGET_150 = 150
        private const val TARGET_300 = 300
        private const val SYNTH_W = 12
        private const val SYNTH_H = 8
        private const val CORNER_IMG_W = 4
        private const val CORNER_IMG_H = 3
        private const val ALPHA_RED = 0x80FF0000.toInt()
        private const val OPAQUE_GREEN = 0xFF00CC44.toInt()
        private const val OPAQUE_BLUE = 0xFF1133EE.toInt()
        private const val CORNER_TL = 0xFFFF0000.toInt()
        private const val CORNER_TR = 0xFF00FF00.toInt()
        private const val CORNER_BL = 0xFF0000FF.toInt()
        private const val CORNER_BR = 0xFFFFFF00.toInt()
        private const val RED_SHIFT = 16
        private const val GREEN_SHIFT = 8
        private const val CHANNEL_MASK = 0xFF
        private const val CHANNELS_PER_RGB = 3
        private const val QUARTER_DIVISOR = 4
        private const val THREE_QUARTERS_NUMERATOR = 3
    }
}
