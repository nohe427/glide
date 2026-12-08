package com.bumptech.glide.core

import com.bumptech.glide.core.gifdecoder.CoreGifDecodeSupport
import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.gifdecoder.CoreGifHeaderParser
import com.bumptech.glide.core.gifdecoder.GifBytesTestUtil
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.core.request.target.CoreTarget
import java.awt.image.BufferedImage
import java.io.File
import java.lang.management.ManagementFactory
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import okio.BufferedSource
import okio.Path.Companion.toOkioPath

class JvmGifAndByteArrayEndToEndTest {
    @Test
    fun withJvmDefaultsDecodesAnimatedGifAndSkipsStaticPngResourceFlattening() = runBlocking {
        val tempDir = Files.createTempDirectory("glide-jvm-gif-e2e-").toFile()
        val server = MockWebServer()
        server.start()
        val gifBytes = loadGifFixture("transparent_disposal_background.gif")
        val localGifFile = File(tempDir, "local.gif")
        localGifFile.writeBytes(gifBytes)

        val core =
            GlideCore.Builder()
                .withJvmDefaults(
                    cacheDirectory = File(tempDir, "cache").toOkioPath(),
                    diskCacheMaxSize = DISK_CACHE_BYTES,
                )
                .build()
        try {
            server.enqueue(gifResponse(gifBytes))
            val url = server.url("/anim.gif").toString()
            verifyRemoteAndDiskAnimatedGif(core, server, url)
            verifyDisableAnimation(core, localGifFile)
        } finally {
            core.clearDiskCache()
            core.shutdown()
            server.shutdown()
            tempDir.deleteRecursively()
        }
    }

    private suspend fun verifyRemoteAndDiskAnimatedGif(
        core: GlideCore,
        server: MockWebServer,
        url: String,
    ) {
        val remoteSuccess =
            assertIs<GlideResult.Success<PlatformImage>>(
                core.execute(ImageRequest.Builder(url, PlatformImage::class).build())
            )
        assertEquals(CoreDataSource.REMOTE, remoteSuccess.dataSource)
        val jvmImage = assertIs<JvmPlatformImage>(remoteSuccess.value)
        assertTrue(jvmImage.isAnimated)
        assertTrue(jvmImage.byteSize > getBufferedImageByteSize(jvmImage.toBufferedImage()))
        val decoder = assertNotNull(CoreGifDecoder.fromPlatformImage(jvmImage))
        assertTrue(decoder.frameCount > 1)
        decoder.clear()
        remoteSuccess.release()

        core.clearMemory()
        val diskHit =
            assertIs<GlideResult.Success<PlatformImage>>(
                core.execute(ImageRequest.Builder(url, PlatformImage::class).build())
            )
        assertEquals(CoreDataSource.DATA_DISK_CACHE, diskHit.dataSource)
        assertTrue(assertIs<JvmPlatformImage>(diskHit.value).isAnimated)
        assertEquals(1, server.requestCount)
        diskHit.release()
    }

    private suspend fun verifyDisableAnimation(core: GlideCore, localGifFile: File) {
        val staticConfig =
            RequestConfig.Builder()
                .option(CoreGifDecoder.DISABLE_ANIMATION_OPTION, true)
                .skipMemoryCache(true)
                .build()
        val staticResult =
            assertIs<GlideResult.Success<PlatformImage>>(
                core.execute(
                    ImageRequest.Builder(localGifFile.toOkioPath(), PlatformImage::class)
                        .config(staticConfig)
                        .build()
                )
            )
        assertFalse(staticResult.value.isAnimated)
        assertNull(CoreGifDecoder.fromPlatformImage(staticResult.value))
        staticResult.release()
    }

    @Test
    fun withJvmDefaultsDecodesByteArrayTargetAndEnforcesByteArrayCacheDefaults() = runBlocking {
        val tempDir = Files.createTempDirectory("glide-jvm-bytes-e2e-").toFile()
        val server = MockWebServer()
        server.start()
        val gifBytes = loadGifFixture("white_black_row.gif")
        val localFile = File(tempDir, "raw.gif")
        localFile.writeBytes(gifBytes)

        val core =
            GlideCore.Builder()
                .withJvmDefaults(
                    cacheDirectory = File(tempDir, "cache").toOkioPath(),
                    diskCacheMaxSize = DISK_CACHE_BYTES,
                )
                .build()
        try {
            server.enqueue(gifResponse(gifBytes))
            val url = server.url("/raw.gif").toString()
            verifyByteArrayTargetsAndDefaults(core, url, localFile, gifBytes)
        } finally {
            core.clearDiskCache()
            core.shutdown()
            server.shutdown()
            tempDir.deleteRecursively()
        }
    }

    private suspend fun verifyByteArrayTargetsAndDefaults(
        core: GlideCore,
        url: String,
        localFile: File,
        gifBytes: ByteArray,
    ) {
        val remoteBytes =
            assertIs<GlideResult.Success<ByteArray>>(
                core.execute(ImageRequest.Builder(url, ByteArray::class).build())
            )
        assertContentEquals(gifBytes, remoteBytes.value)
        remoteBytes.release()

        val pathBytes =
            assertIs<GlideResult.Success<ByteArray>>(
                core.execute(ImageRequest.Builder(localFile.toOkioPath(), ByteArray::class).build())
            )
        assertContentEquals(gifBytes, pathBytes.value)
        pathBytes.release()

        repeat(2) {
            val direct =
                assertIs<GlideResult.Success<PlatformImage>>(
                    core.execute(ImageRequest.Builder(gifBytes, PlatformImage::class).build())
                )
            assertEquals(CoreDataSource.LOCAL, direct.dataSource)
            direct.release()
        }

        val diskConfig =
            RequestConfig.Builder()
                .diskCacheStrategy(CoreDiskCacheStrategy.ALL)
                .skipMemoryCache(false)
                .build()
        val overrideFirst =
            assertIs<GlideResult.Success<PlatformImage>>(
                core.execute(
                    ImageRequest.Builder(gifBytes, PlatformImage::class).config(diskConfig).build()
                )
            )
        assertEquals(CoreDataSource.LOCAL, overrideFirst.dataSource)
        overrideFirst.release()

        val overrideSecond =
            assertIs<GlideResult.Success<PlatformImage>>(
                core.execute(
                    ImageRequest.Builder(gifBytes, PlatformImage::class).config(diskConfig).build()
                )
            )
        assertEquals(CoreDataSource.MEMORY_CACHE, overrideSecond.dataSource)
        overrideSecond.release()
    }

    @Test
    fun withJvmDefaultsFallbackReceivesUnconsumedBufferedSourceOnNullGifDecode() = runBlocking {
        val tempDir = Files.createTempDirectory("glide-jvm-gif-fallback-").toFile()
        val server = MockWebServer()
        server.start()
        val zeroFrameGif = buildZeroFrameGif()
        var fallbackBytes: ByteArray? = null
        val core =
            GlideCore.Builder()
                .withJvmDefaults(
                    cacheDirectory = File(tempDir, "cache").toOkioPath(),
                    diskCacheMaxSize = DISK_CACHE_BYTES,
                )
                .components {
                    append(
                        BufferedSource::class,
                        JvmPlatformImage::class,
                        object : CoreResourceDecoder<BufferedSource, JvmPlatformImage> {
                            override fun handles(
                                source: BufferedSource,
                                options: CoreOptions,
                            ): Boolean = !source.peek().exhausted()

                            override fun decode(
                                source: BufferedSource,
                                width: Int,
                                height: Int,
                                options: CoreOptions,
                            ): CoreResource<JvmPlatformImage> {
                                fallbackBytes = source.readByteArray()
                                val img = BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB)
                                return JvmPlatformImageResource(JvmPlatformImage(img))
                            }
                        },
                    )
                }
                .build()
        try {
            server.enqueue(gifResponse(zeroFrameGif))
            val url = server.url("/zero.gif").toString()
            val fallbackResult =
                assertIs<GlideResult.Success<PlatformImage>>(
                    core.execute(ImageRequest.Builder(url, PlatformImage::class).build())
                )
            assertContentEquals(zeroFrameGif, fallbackBytes)
            fallbackResult.release()
        } finally {
            core.clearDiskCache()
            core.shutdown()
            server.shutdown()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun withJvmDefaultsDecodesPartialFrameZeroGifAcrossByteArrayAndSource() = runBlocking {
        val tempDir = Files.createTempDirectory("glide-jvm-gif-partial-").toFile()
        val server = MockWebServer()
        server.start()
        val partialGif = buildPartialFrameZeroGif()
        val core =
            GlideCore.Builder()
                .withJvmDefaults(
                    cacheDirectory = File(tempDir, "cache").toOkioPath(),
                    diskCacheMaxSize = DISK_CACHE_BYTES,
                )
                .build()
        try {
            val byteResult =
                assertIs<GlideResult.Success<PlatformImage>>(
                    core.execute(ImageRequest.Builder(partialGif, PlatformImage::class).build())
                )
            val byteJvmImg = assertIs<JvmPlatformImage>(byteResult.value)
            assertEquals(OPAQUE_RED, byteJvmImg.toBufferedImage().getRGB(0, 0))
            assertTrue(byteJvmImg.isAnimated)
            byteResult.release()

            server.enqueue(gifResponse(partialGif))
            val url = server.url("/partial.gif").toString()
            val remotePartial =
                assertIs<GlideResult.Success<PlatformImage>>(
                    core.execute(ImageRequest.Builder(url, PlatformImage::class).build())
                )
            assertEquals(
                OPAQUE_RED,
                assertIs<JvmPlatformImage>(remotePartial.value).toBufferedImage().getRGB(0, 0),
            )
            remotePartial.release()
        } finally {
            core.clearDiskCache()
            core.shutdown()
            server.shutdown()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun decodeFirstFrameDecodesFrameZeroOnlyOnceWithoutDoubleAllocation() {
        val largeDim = ALLOC_CHECK_DIM
        val out = Buffer()
        GifBytesTestUtil.writeHeaderAndLsd(
            out,
            largeDim,
            largeDim,
            hasGct = true,
            gctSizeExponent = 0,
        )
        GifBytesTestUtil.writeRgbColorTable(out, intArrayOf(RGB_RED, RGB_BLUE))
        GifBytesTestUtil.writeGraphicsControlExtension(out, delayTime = FRAME_DELAY_CS)
        GifBytesTestUtil.writeImageDescriptor(out, 0, 0, largeDim, largeDim, false, 0)
        GifBytesTestUtil.writeLzwImageData(out, minCodeSize = 2, ByteArray(largeDim * largeDim))
        GifBytesTestUtil.writeGraphicsControlExtension(out, delayTime = FRAME_DELAY_CS)
        GifBytesTestUtil.writeImageDescriptor(out, 0, 0, largeDim, largeDim, false, 0)
        GifBytesTestUtil.writeLzwImageData(
            out,
            minCodeSize = 2,
            ByteArray(largeDim * largeDim) { 1 },
        )
        GifBytesTestUtil.writeTrailer(out)
        val gifBytes = out.readByteArray()

        fun decodeDirectSingleFrame(): Int {
            val header = CoreGifHeaderParser().setData(gifBytes).parseHeader()
            val decoder = CoreGifDecoder(header, gifBytes, 1, CoreLruArrayPool(0))
            decoder.advance()
            val frame = assertNotNull(decoder.getNextFrame())
            val w = frame.width
            decoder.clear()
            return w
        }

        fun decodeViaSupport(): Int {
            val decoded =
                assertNotNull(
                    CoreGifDecodeSupport.decodeFirstFrame(
                        rawBytes = gifBytes,
                        targetWidth = CoreTarget.SIZE_ORIGINAL,
                        targetHeight = CoreTarget.SIZE_ORIGINAL,
                        arrayPool = CoreLruArrayPool(0),
                        copyBytes = false,
                    )
                )
            val w = decoded.firstFrame.width
            decoded.decoder.clear()
            return w
        }

        // Warm up classloading/JIT outside measurement.
        assertEquals(largeDim, decodeDirectSingleFrame())
        assertEquals(largeDim, decodeViaSupport())

        val threadBean = ManagementFactory.getThreadMXBean()
        if (
            threadBean is com.sun.management.ThreadMXBean &&
                threadBean.isThreadAllocatedMemorySupported
        ) {
            val beforeDirect = threadBean.currentThreadAllocatedBytes
            assertEquals(largeDim, decodeDirectSingleFrame())
            val directBytes = threadBean.currentThreadAllocatedBytes - beforeDirect

            val beforeSupport = threadBean.currentThreadAllocatedBytes
            assertEquals(largeDim, decodeViaSupport())
            val supportBytes = threadBean.currentThreadAllocatedBytes - beforeSupport

            // A second frame-0 decode would allocate at least an extra 1 MiB IntArray(512*512).
            val framePixelBytes = largeDim.toLong() * largeDim.toLong() * Int.SIZE_BYTES
            assertTrue(
                supportBytes < directBytes + framePixelBytes / 2,
                "Expected single frame-0 decode (~$directBytes B), but allocated $supportBytes B",
            )
        }
    }

    private fun buildZeroFrameGif(): ByteArray {
        val out = Buffer()
        GifBytesTestUtil.writeHeaderAndLsd(out, 2, 2, hasGct = true, gctSizeExponent = 0)
        GifBytesTestUtil.writeRgbColorTable(out, intArrayOf(RGB_RED, RGB_BLUE))
        GifBytesTestUtil.writeTrailer(out)
        return out.readByteArray()
    }

    private fun buildPartialFrameZeroGif(): ByteArray {
        val out = Buffer()
        GifBytesTestUtil.writeHeaderAndLsd(out, 2, 2, hasGct = true, gctSizeExponent = 1)
        GifBytesTestUtil.writeRgbColorTable(out, intArrayOf(0x000000, RGB_RED, RGB_BLUE, 0x00FF00))
        GifBytesTestUtil.writeGraphicsControlExtension(
            out,
            delayTime = FRAME_DELAY_CS,
            hasTransparency = true,
            transparentIndex = 0,
        )
        GifBytesTestUtil.writeImageDescriptor(out, 0, 0, 2, 2, hasLct = false, numColors = 0)
        out.writeByte(2)
        out.writeByte(2)
        out.writeByte(PARTIAL_LZW_BYTE_0)
        out.writeByte(PARTIAL_LZW_BYTE_1)
        out.writeByte(0x00)
        GifBytesTestUtil.writeGraphicsControlExtension(
            out,
            delayTime = FRAME_DELAY_CS,
            hasTransparency = true,
            transparentIndex = 0,
        )
        GifBytesTestUtil.writeImageDescriptor(out, 0, 0, 2, 2, hasLct = false, numColors = 0)
        GifBytesTestUtil.writeLzwImageData(out, minCodeSize = 2, byteArrayOf(2, 2, 2, 2))
        GifBytesTestUtil.writeTrailer(out)
        return out.readByteArray()
    }

    private fun gifResponse(bytes: ByteArray): MockResponse =
        MockResponse()
            .setResponseCode(HTTP_OK)
            .addHeader("Content-Type", "image/gif")
            .setBody(Buffer().write(bytes))

    private companion object {
        private const val DISK_CACHE_BYTES = 4L * 1024L * 1024L
        private const val HTTP_OK = 200
        private const val ALLOC_CHECK_DIM = 512
        private const val FRAME_DELAY_CS = 5
        private const val PARTIAL_LZW_BYTE_0 = 0xCC
        private const val PARTIAL_LZW_BYTE_1 = 0x0B
        private const val RGB_RED = 0xFF0000
        private const val RGB_BLUE = 0x0000FF
        private const val OPAQUE_RED = 0xFFFF0000.toInt()
    }
}
