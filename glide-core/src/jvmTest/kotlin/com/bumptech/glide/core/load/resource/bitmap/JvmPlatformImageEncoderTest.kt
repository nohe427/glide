package com.bumptech.glide.core.load.resource.bitmap

import com.bumptech.glide.core.JvmPlatformImage
import com.bumptech.glide.core.JvmPlatformImageResource
import com.bumptech.glide.core.load.CoreEncodeStrategy
import com.bumptech.glide.core.load.CoreImageType
import com.bumptech.glide.core.load.CoreOptions
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import okio.Buffer

class JvmPlatformImageEncoderTest {
    private val encoder = JvmPlatformImageEncoder()
    private val headerParser = CoreDefaultImageHeaderParser()

    @Test
    fun encodeStrategyIsTransformed() {
        assertEquals(CoreEncodeStrategy.TRANSFORMED, encoder.getEncodeStrategy(CoreOptions()))
    }

    @Test
    fun encodesAlphaBufferedImagesAsPngAndPreservesPixels() {
        for (imageType in listOf(BufferedImage.TYPE_INT_ARGB, BufferedImage.TYPE_4BYTE_ABGR)) {
            val image = solidBufferedImage(DIM, DIM, imageType, ALPHA_RED)
            val buffer = Buffer()
            assertTrue(
                encoder.encode(
                    JvmPlatformImageResource(JvmPlatformImage(image)),
                    buffer,
                    CoreOptions(),
                )
            )
            assertTrue(buffer.isOpen)
            val bytes = buffer.readByteArray()
            assertEquals(CoreImageType.PNG_A, headerParser.getType(bytes))

            val decoded = ImageIO.read(ByteArrayInputStream(bytes))
            assertNotNull(decoded)
            assertEquals(DIM, decoded.width)
            assertEquals(DIM, decoded.height)
            assertEquals(ALPHA_RED, decoded.getRGB(0, 0))
            image.flush()
            decoded.flush()
        }
    }

    @Test
    fun encodesOpaqueAndExoticBufferedImagesAsJpegCleanly() {
        val opaqueTypes =
            listOf(
                BufferedImage.TYPE_INT_RGB,
                BufferedImage.TYPE_3BYTE_BGR,
                BufferedImage.TYPE_BYTE_GRAY,
                BufferedImage.TYPE_USHORT_565_RGB,
            )
        for (imageType in opaqueTypes) {
            val image = solidBufferedImage(DIM, DIM, imageType, OPAQUE_BLUE)
            val buffer = Buffer()
            assertTrue(
                encoder.encode(
                    JvmPlatformImageResource(JvmPlatformImage(image)),
                    buffer,
                    CoreOptions(),
                ),
                "Failed to encode imageType=$imageType",
            )
            assertTrue(buffer.isOpen)
            val bytes = buffer.readByteArray()
            assertEquals(CoreImageType.JPEG, headerParser.getType(bytes))

            val decoded = ImageIO.read(ByteArrayInputStream(bytes))
            assertNotNull(decoded)
            assertEquals(DIM, decoded.width)
            assertEquals(DIM, decoded.height)
            image.flush()
            decoded.flush()
        }
    }

    @Test
    fun honorsFormatAndQualityOptionsAndHandlesUnsupportedFormatSafely() {
        val alphaImg =
            solidBufferedImage(GRADIENT_DIM, GRADIENT_DIM, BufferedImage.TYPE_INT_ARGB, 0)
        for (y in 0 until GRADIENT_DIM) {
            for (x in 0 until GRADIENT_DIM) {
                val argb = (OPAQUE_ALPHA shl SHIFT_24) or ((x * STEP) shl SHIFT_16) or (y * STEP)
                alphaImg.setRGB(x, y, argb)
            }
        }

        // Explicit JPEG on alpha ARGB image must convert to RGB and write valid JPEG.
        val highQualityOpts =
            CoreOptions()
                .set(JvmPlatformImageEncoder.COMPRESSION_FORMAT, "jpeg")
                .set(JvmPlatformImageEncoder.COMPRESSION_QUALITY, HIGH_QUALITY)
        val highBuffer = Buffer()
        assertTrue(
            encoder.encode(
                JvmPlatformImageResource(JvmPlatformImage(alphaImg)),
                highBuffer,
                highQualityOpts,
            )
        )
        val highBytes = highBuffer.readByteArray()
        assertEquals(CoreImageType.JPEG, headerParser.getType(highBytes))

        val lowQualityOpts =
            CoreOptions()
                .set(JvmPlatformImageEncoder.COMPRESSION_FORMAT, "jpeg")
                .set(JvmPlatformImageEncoder.COMPRESSION_QUALITY, LOW_QUALITY)
        val lowBuffer = Buffer()
        assertTrue(
            encoder.encode(
                JvmPlatformImageResource(JvmPlatformImage(alphaImg)),
                lowBuffer,
                lowQualityOpts,
            )
        )
        val lowBytes = lowBuffer.readByteArray()
        assertEquals(CoreImageType.JPEG, headerParser.getType(lowBytes))
        assertTrue(
            lowBytes.size < highBytes.size,
            "Expected low-quality JPEG (${lowBytes.size}) < high-quality JPEG (${highBytes.size})",
        )

        // Unsupported format returns false without closing sink.
        val unknownFormatOpts =
            CoreOptions().set(JvmPlatformImageEncoder.COMPRESSION_FORMAT, "nonexistent-format")
        val invalidBuffer = Buffer()
        assertFalse(
            encoder.encode(
                JvmPlatformImageResource(JvmPlatformImage(alphaImg)),
                invalidBuffer,
                unknownFormatOpts,
            )
        )
        assertTrue(invalidBuffer.isOpen)
        assertEquals(0L, invalidBuffer.size)
        alphaImg.flush()
    }

    private fun solidBufferedImage(
        width: Int,
        height: Int,
        imageType: Int,
        argb: Int,
    ): BufferedImage =
        BufferedImage(width, height, imageType).apply {
            for (y in 0 until height) {
                for (x in 0 until width) {
                    setRGB(x, y, argb)
                }
            }
        }

    private companion object {
        private const val DIM = 8
        private const val GRADIENT_DIM = 32
        private const val ALPHA_RED = 0x80FF0000.toInt()
        private const val OPAQUE_BLUE = 0xFF0044EE.toInt()
        private const val OPAQUE_ALPHA = 0xFF
        private const val SHIFT_24 = 24
        private const val SHIFT_16 = 16
        private const val STEP = 7
        private const val HIGH_QUALITY = 95
        private const val LOW_QUALITY = 10
    }
}
