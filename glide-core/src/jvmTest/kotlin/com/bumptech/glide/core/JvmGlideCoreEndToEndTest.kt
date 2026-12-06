package com.bumptech.glide.core

import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.engine.CoreDataCacheKey
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.model.CoreGlideUrl
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.core.signature.CoreEmptySignature
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import okio.Path.Companion.toOkioPath

class JvmGlideCoreEndToEndTest {
    private data class CustomUiBitmap(val width: Int, val height: Int, val topLeftArgb: Int)

    @Test
    fun withJvmDefaultsLoadsPngOverHttpServesFromMemoryAndDiskAndTranscodes() = runBlocking {
        val tempDir = Files.createTempDirectory("glide-jvm-e2e-").toFile()
        val server = MockWebServer()
        server.start()
        val glideCore =
            GlideCore.Builder()
                .withJvmDefaults(
                    cacheDirectory = tempDir.toOkioPath(),
                    diskCacheMaxSize = CACHE_MAX_BYTES,
                )
                .components {
                    registerJvmImageConverter(
                        object : JvmImageConverter<CustomUiBitmap> {
                            override val targetClass: KClass<CustomUiBitmap> = CustomUiBitmap::class

                            override fun convert(image: JvmPlatformImage): CustomUiBitmap =
                                CustomUiBitmap(
                                    width = image.width,
                                    height = image.height,
                                    topLeftArgb = image.toBufferedImage().getRGB(0, 0),
                                )
                        }
                    )
                }
                .build()

        try {
            val pngBytes = createSolidPngBytes(IMAGE_WIDTH, IMAGE_HEIGHT, COLOR_BLUE)
            server.enqueue(
                MockResponse()
                    .setResponseCode(HTTP_OK)
                    .addHeader("Content-Type", "image/png")
                    .setBody(Buffer().write(pngBytes))
            )

            val imageUrl = server.url("/sample.png").toString()
            val request = buildPlatformImageRequest(imageUrl)

            verifyRemoteLoadAndDiskCache(glideCore, server, request, imageUrl, pngBytes.size)
            verifyMemoryCacheHit(glideCore, server, request)
            verifyDiskCacheHit(glideCore, server, request)
            verifyBufferedImageAndCustomSpiTranscoding(glideCore, server, imageUrl)
            verifyActiveResourceGcReclamation(glideCore, server, request)
        } finally {
            glideCore.clearDiskCache()
            glideCore.shutdown()
            server.shutdown()
            tempDir.deleteRecursively()
        }
    }

    private fun buildPlatformImageRequest(imageUrl: String): ImageRequest<JvmPlatformImage> =
        ImageRequest.Builder(imageUrl, JvmPlatformImage::class)
            .config(RequestConfig.Builder().diskCacheStrategy(CoreDiskCacheStrategy.DATA).build())
            .build()

    private suspend fun verifyRemoteLoadAndDiskCache(
        glideCore: GlideCore,
        server: MockWebServer,
        request: ImageRequest<JvmPlatformImage>,
        imageUrl: String,
        expectedBytes: Int,
    ) {
        val firstResult = glideCore.execute(request)
        assertTrue(firstResult is GlideResult.Success, "Expected Success but got $firstResult")
        assertEquals(CoreDataSource.REMOTE, firstResult.dataSource)
        assertEquals(IMAGE_WIDTH, firstResult.value.width)
        assertEquals(IMAGE_HEIGHT, firstResult.value.height)
        assertEquals(COLOR_BLUE, firstResult.value.toBufferedImage().getRGB(0, 0))
        assertEquals(1, server.requestCount)

        val diskKey = CoreDataCacheKey(CoreGlideUrl(imageUrl), CoreEmptySignature)
        val snapshot = glideCore.diskCache.get(diskKey)
        assertNotNull(snapshot, "Disk cache entry must be populated after remote load")
        snapshot.use { snap ->
            val filePath = assertNotNull(snap.filePath)
            assertTrue(filePath.toFile().isFile)
            assertEquals(expectedBytes.toLong(), filePath.toFile().length())
        }
        firstResult.release()
    }

    private suspend fun verifyMemoryCacheHit(
        glideCore: GlideCore,
        server: MockWebServer,
        request: ImageRequest<JvmPlatformImage>,
    ) {
        val memoryHit = glideCore.execute(request)
        assertTrue(memoryHit is GlideResult.Success)
        assertEquals(CoreDataSource.MEMORY_CACHE, memoryHit.dataSource)
        assertEquals(IMAGE_WIDTH, memoryHit.value.width)
        assertEquals(IMAGE_HEIGHT, memoryHit.value.height)
        assertEquals(1, server.requestCount)
        memoryHit.release()
    }

    private suspend fun verifyDiskCacheHit(
        glideCore: GlideCore,
        server: MockWebServer,
        request: ImageRequest<JvmPlatformImage>,
    ) {
        glideCore.clearMemory()
        val diskHit = glideCore.execute(request)
        assertTrue(diskHit is GlideResult.Success, "Expected disk cache Success but got $diskHit")
        assertEquals(CoreDataSource.DATA_DISK_CACHE, diskHit.dataSource)
        assertEquals(IMAGE_WIDTH, diskHit.value.width)
        assertEquals(IMAGE_HEIGHT, diskHit.value.height)
        assertEquals(
            COLOR_BLUE,
            diskHit.value.toBufferedImage().getRGB(SAMPLE_PIXEL_X, SAMPLE_PIXEL_Y),
        )
        assertEquals(1, server.requestCount)
        diskHit.release()
    }

    private suspend fun verifyBufferedImageAndCustomSpiTranscoding(
        glideCore: GlideCore,
        server: MockWebServer,
        imageUrl: String,
    ) {
        glideCore.clearMemory()
        val config = RequestConfig.Builder().diskCacheStrategy(CoreDiskCacheStrategy.DATA).build()

        val bufferedResult =
            glideCore.execute(
                ImageRequest.Builder(imageUrl, BufferedImage::class).config(config).build()
            )
        assertTrue(bufferedResult is GlideResult.Success)
        assertEquals(IMAGE_WIDTH, bufferedResult.value.width)
        assertEquals(IMAGE_HEIGHT, bufferedResult.value.height)
        assertEquals(COLOR_BLUE, bufferedResult.value.getRGB(0, 0))
        bufferedResult.release()

        val customResult =
            glideCore.execute(
                ImageRequest.Builder(imageUrl, CustomUiBitmap::class).config(config).build()
            )
        assertTrue(customResult is GlideResult.Success)
        assertEquals(CustomUiBitmap(IMAGE_WIDTH, IMAGE_HEIGHT, COLOR_BLUE), customResult.value)
        customResult.release()

        assertEquals(1, server.requestCount)
    }

    @Suppress("ExplicitGarbageCollectionCall")
    private fun verifyActiveResourceGcReclamation(
        glideCore: GlideCore,
        server: MockWebServer,
        request: ImageRequest<JvmPlatformImage>,
    ) {
        glideCore.clearMemory()
        assertEquals(0L, glideCore.memoryCache.currentSize)

        // Acquire from disk cache in an isolated runBlocking scope so the coroutine continuation
        // and GlideResult.Success handle leave the call stack before GC runs.
        fun loadAndLeakActiveHandle() {
            runBlocking {
                val result = glideCore.execute(request)
                assertTrue(result is GlideResult.Success)
                assertEquals(CoreDataSource.DATA_DISK_CACHE, result.dataSource)
            }
        }
        loadAndLeakActiveHandle()

        var reclaimedToMemoryCache = false
        for (attempt in 0 until GC_MAX_ATTEMPTS) {
            System.gc()
            if (glideCore.memoryCache.currentSize > 0L) {
                reclaimedToMemoryCache = true
                break
            }
            Thread.sleep(GC_POLL_MILLIS)
        }
        assertTrue(
            reclaimedToMemoryCache,
            "Expected CoreActiveResources reaper to reclaim GC'd active resource to memory cache",
        )

        runBlocking {
            val memoryHitAfterReclaim = glideCore.execute(request)
            assertTrue(memoryHitAfterReclaim is GlideResult.Success)
            assertEquals(CoreDataSource.MEMORY_CACHE, memoryHitAfterReclaim.dataSource)
            assertEquals(1, server.requestCount)
            memoryHitAfterReclaim.release()
        }
    }

    private fun createSolidPngBytes(width: Int, height: Int, argb: Int): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        for (y in 0 until height) {
            for (x in 0 until width) {
                image.setRGB(x, y, argb)
            }
        }
        val out = ByteArrayOutputStream()
        assertTrue(ImageIO.write(image, "png", out))
        return out.toByteArray()
    }

    private companion object {
        private const val CACHE_MAX_BYTES = 4L * 1024L * 1024L
        private const val HTTP_OK = 200
        private const val IMAGE_WIDTH = 12
        private const val IMAGE_HEIGHT = 8
        private const val SAMPLE_PIXEL_X = 6
        private const val SAMPLE_PIXEL_Y = 4
        private const val COLOR_BLUE = 0xFF0033FF.toInt()
        private const val GC_MAX_ATTEMPTS = 40
        private const val GC_POLL_MILLIS = 50L
    }
}
