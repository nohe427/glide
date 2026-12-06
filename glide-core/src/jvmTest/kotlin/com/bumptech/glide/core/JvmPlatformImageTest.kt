package com.bumptech.glide.core

import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.engine.cache.LruCoreMemoryCache
import com.bumptech.glide.core.signature.CoreObjectKey
import java.awt.image.BufferedImage
import java.awt.image.DataBuffer
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class JvmPlatformImageTest {
    private data class FakeSkikoBitmap(val width: Int, val height: Int, val firstPixel: Int)

    @Test
    fun byteSizeMatchesUnderlyingDataBufferAcrossBufferedImageTypes() {
        val argb = BufferedImage(IMG_WIDTH, IMG_HEIGHT, BufferedImage.TYPE_INT_ARGB)
        assertEquals(IMG_WIDTH * IMG_HEIGHT * BYTES_4, JvmPlatformImage(argb).byteSize)

        val rgb = BufferedImage(IMG_WIDTH, IMG_HEIGHT, BufferedImage.TYPE_INT_RGB)
        assertEquals(IMG_WIDTH * IMG_HEIGHT * BYTES_4, JvmPlatformImage(rgb).byteSize)

        val bgr = BufferedImage(IMG_WIDTH, IMG_HEIGHT, BufferedImage.TYPE_3BYTE_BGR)
        assertEquals(IMG_WIDTH * IMG_HEIGHT * BYTES_3, JvmPlatformImage(bgr).byteSize)

        val abgr = BufferedImage(IMG_WIDTH, IMG_HEIGHT, BufferedImage.TYPE_4BYTE_ABGR)
        assertEquals(IMG_WIDTH * IMG_HEIGHT * BYTES_4, JvmPlatformImage(abgr).byteSize)

        val byteGray = BufferedImage(IMG_WIDTH, IMG_HEIGHT, BufferedImage.TYPE_BYTE_GRAY)
        assertEquals(IMG_WIDTH * IMG_HEIGHT * BYTES_1, JvmPlatformImage(byteGray).byteSize)

        val ushortGray = BufferedImage(IMG_WIDTH, IMG_HEIGHT, BufferedImage.TYPE_USHORT_GRAY)
        assertEquals(IMG_WIDTH * IMG_HEIGHT * BYTES_2, JvmPlatformImage(ushortGray).byteSize)

        val rgb565 = BufferedImage(IMG_WIDTH, IMG_HEIGHT, BufferedImage.TYPE_USHORT_565_RGB)
        assertEquals(IMG_WIDTH * IMG_HEIGHT * BYTES_2, JvmPlatformImage(rgb565).byteSize)
    }

    @Test
    fun getDataBufferElementByteSizeHandlesAllDataBufferTypesAndFallback() {
        assertEquals(BYTES_1, getDataBufferElementByteSize(DataBuffer.TYPE_BYTE))
        assertEquals(BYTES_2, getDataBufferElementByteSize(DataBuffer.TYPE_USHORT))
        assertEquals(BYTES_2, getDataBufferElementByteSize(DataBuffer.TYPE_SHORT))
        assertEquals(BYTES_4, getDataBufferElementByteSize(DataBuffer.TYPE_INT))
        assertEquals(BYTES_4, getDataBufferElementByteSize(DataBuffer.TYPE_FLOAT))
        assertEquals(BYTES_8, getDataBufferElementByteSize(DataBuffer.TYPE_DOUBLE))
        assertTrue(getDataBufferElementByteSize(DataBuffer.TYPE_UNDEFINED) >= 1)
    }

    @Test
    fun platformImageMetricsStayStableInMemoryCacheAfterFlush() {
        val buffered = BufferedImage(IMG_WIDTH, IMG_HEIGHT, BufferedImage.TYPE_INT_ARGB)
        val image = JvmPlatformImage(buffered)
        assertEquals(IMG_WIDTH, image.width)
        assertEquals(IMG_HEIGHT, image.height)
        assertSame(buffered, image.toBufferedImage())
        assertSame(buffered, image.image)
        assertEquals(image, JvmPlatformImage(buffered))
        assertNotEquals(
            image,
            JvmPlatformImage(BufferedImage(IMG_WIDTH, IMG_HEIGHT, BufferedImage.TYPE_INT_ARGB)),
        )

        val expectedBytes = IMG_WIDTH * IMG_HEIGHT * BYTES_4
        val cache = LruCoreMemoryCache(CACHE_CAPACITY_BYTES)
        val key = CoreObjectKey("jvm-img-key")
        val resource = JvmPlatformImageResource(image)
        cache.put(key, resource)
        assertEquals(expectedBytes.toLong(), cache.currentSize)

        buffered.flush()
        assertEquals(expectedBytes, image.byteSize)
        assertEquals(expectedBytes, resource.size)

        val removed = cache.remove(key)
        assertSame(resource, removed)
        assertEquals(0L, cache.currentSize)
    }

    @Test
    fun resourcesRecycleIdempotentlyAndTranscoderDelegatesRecycle() {
        val buffered = BufferedImage(TINY_DIM, TINY_DIM, BufferedImage.TYPE_INT_ARGB)
        val defaultRes = JvmPlatformImageResource(JvmPlatformImage(buffered))
        defaultRes.recycle()
        defaultRes.recycle()

        var platformRecycleCount = 0
        val trackedRes =
            JvmPlatformImageResource(JvmPlatformImage(buffered)) { platformRecycleCount++ }
        val transcoder = JvmPlatformImageToBufferedImageTranscoder()
        val transcoded = transcoder.transcode(trackedRes, CoreOptions())

        assertEquals(BufferedImage::class, transcoded.resourceClass)
        assertSame(buffered, transcoded.get())
        assertEquals(trackedRes.size, transcoded.size)

        transcoded.recycle()
        transcoded.recycle()
        assertEquals(1, platformRecycleCount)

        var bufferedRecycleCount = 0
        val directRes = BufferedImageResource(buffered) { bufferedRecycleCount++ }
        directRes.recycle()
        directRes.recycle()
        assertEquals(1, bufferedRecycleCount)
    }

    @Test
    fun pluggableJvmImageConverterSpiConvertsAndRecyclesThroughRegistry() {
        val buffered = BufferedImage(TINY_DIM, TINY_DIM, BufferedImage.TYPE_INT_ARGB)
        buffered.setRGB(0, 0, SAMPLE_ARGB_COLOR)
        val platformImage = JvmPlatformImage(buffered)

        var converterRecycledCount = 0
        var underlyingRecycledCount = 0
        val converter =
            object : JvmImageConverter<FakeSkikoBitmap> {
                override val targetClass: KClass<FakeSkikoBitmap> = FakeSkikoBitmap::class

                override fun convert(image: JvmPlatformImage): FakeSkikoBitmap =
                    FakeSkikoBitmap(
                        width = image.width,
                        height = image.height,
                        firstPixel = image.toBufferedImage().getRGB(0, 0),
                    )

                override fun recycle(converted: FakeSkikoBitmap) {
                    converterRecycledCount++
                }
            }

        val directConverted = platformImage.convertWith(converter)
        assertEquals(FakeSkikoBitmap(TINY_DIM, TINY_DIM, SAMPLE_ARGB_COLOR), directConverted)

        val registry = CoreRegistry()
        registry.registerJvmImageConverter(converter)

        val transcoder = JvmImageConverterTranscoder(converter)
        val baseResource = JvmPlatformImageResource(platformImage) { underlyingRecycledCount++ }
        val transcoded = transcoder.transcode(baseResource, CoreOptions())
        assertEquals(FakeSkikoBitmap::class, transcoded.resourceClass)
        assertEquals(baseResource.size, transcoded.size)
        assertEquals(directConverted, transcoded.get())

        transcoded.recycle()
        transcoded.recycle()
        assertEquals(1, converterRecycledCount)
        assertEquals(1, underlyingRecycledCount)
    }

    private companion object {
        private const val CACHE_CAPACITY_BYTES = 1024L * 1024L
        private const val IMG_WIDTH = 16
        private const val IMG_HEIGHT = 10
        private const val TINY_DIM = 4
        private const val BYTES_1 = 1
        private const val BYTES_2 = 2
        private const val BYTES_3 = 3
        private const val BYTES_4 = 4
        private const val BYTES_8 = 8
        private const val SAMPLE_ARGB_COLOR = 0xFF112233.toInt()
    }
}
