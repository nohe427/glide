package com.bumptech.glide.core

import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.CoreTransformation
import com.bumptech.glide.core.load.KeyDigest
import com.bumptech.glide.core.load.engine.CoreDataCacheKey
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.CoreResourceCacheKey
import com.bumptech.glide.core.load.engine.cache.CoreDiskCache
import com.bumptech.glide.core.load.model.CoreGlideUrl
import com.bumptech.glide.core.load.resource.CoreUnitTransformation
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.core.signature.CoreEmptySignature
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import okio.Path.Companion.toOkioPath

class JvmResourceDiskCacheEndToEndTest {
    private data class CustomUiBitmap(val width: Int, val height: Int, val topLeftArgb: Int)

    @Test
    fun resourceStrategyEncodesTransformedPngAndHitsResourceDiskCache() = runBlocking {
        val tempDir = Files.createTempDirectory("glide-jvm-res-e2e-").toFile()
        val server = MockWebServer()
        server.start()
        val glideCore = createJvmCore(tempDir)
        try {
            server.enqueue(pngResponse(createSolidPngBytes(COLOR_ALPHA_RED)))
            var transformCalls = 0
            val transform = createGreenTintTransform { transformCalls++ }
            val url = server.url("/resource.png").toString()
            val request = buildTransformedResourceRequest(url, transform)

            assertTransformedLoad(glideCore, request, CoreDataSource.REMOTE)
            assertEquals(1, transformCalls)

            val dataKey = CoreDataCacheKey(CoreGlideUrl(url), CoreEmptySignature)
            assertNull(glideCore.diskCache.get(dataKey))

            val resKey =
                CoreResourceCacheKey(
                    sourceKey = CoreGlideUrl(url),
                    signature = CoreEmptySignature,
                    width = TRANSFORMED_WIDTH,
                    height = TRANSFORMED_HEIGHT,
                    transformation = transform,
                    decodedResourceClass = JvmPlatformImage::class,
                    options = request.config.internalOptions,
                )
            awaitDiskCacheSnapshot(glideCore.diskCache, resKey).also {
                assertNotNull(it, "Expected RESOURCE disk cache entry")
                it.close()
            }

            glideCore.clearMemory()
            assertTransformedLoad(glideCore, request, CoreDataSource.RESOURCE_DISK_CACHE)
            assertEquals(1, transformCalls)
            assertEquals(1, server.requestCount)
        } finally {
            glideCore.clearDiskCache()
            glideCore.shutdown()
            server.shutdown()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun allStrategyCachesBothResourceAndSourceDataForExifJpegAcrossTranscodes() = runBlocking {
        val tempDir = Files.createTempDirectory("glide-jvm-all-e2e-").toFile()
        val server = MockWebServer()
        server.start()
        val glideCore = createJvmCore(tempDir)
        try {
            val exifBytes = loadRepoFixture("exifsamples/Landscape_6.jpg")
            server.enqueue(
                MockResponse()
                    .setResponseCode(HTTP_OK)
                    .addHeader("Content-Type", "image/jpeg")
                    .setBody(Buffer().write(exifBytes))
            )
            val url = server.url("/landscape6.jpg").toString()
            val allConfig =
                RequestConfig.Builder()
                    .diskCacheStrategy(CoreDiskCacheStrategy.ALL)
                    .override(TRANSFORMED_WIDTH, TRANSFORMED_HEIGHT)
                    .build()

            val first =
                glideCore.execute(
                    ImageRequest.Builder(url, PlatformImage::class).config(allConfig).build()
                ) as GlideResult.Success<PlatformImage>
            assertEquals(CoreDataSource.REMOTE, first.dataSource)
            assertTrue(first.value.width > first.value.height)
            first.release()

            val allResourceKey =
                CoreResourceCacheKey(
                    sourceKey = CoreGlideUrl(url),
                    signature = CoreEmptySignature,
                    width = TRANSFORMED_WIDTH,
                    height = TRANSFORMED_HEIGHT,
                    transformation = CoreUnitTransformation.get<JvmPlatformImage>(),
                    decodedResourceClass = JvmPlatformImage::class,
                    options = allConfig.internalOptions,
                )
            awaitDiskCacheSnapshot(glideCore.diskCache, allResourceKey).also {
                assertNotNull(it, "Expected ALL resource disk cache entry")
                it.close()
            }

            verifyAllStrategyCacheHits(glideCore, server, url, allConfig)
        } finally {
            glideCore.clearDiskCache()
            glideCore.shutdown()
            server.shutdown()
            tempDir.deleteRecursively()
        }
    }

    private suspend fun verifyAllStrategyCacheHits(
        glideCore: GlideCore,
        server: MockWebServer,
        url: String,
        allConfig: RequestConfig,
    ) {
        glideCore.clearMemory()
        val bufferedHit =
            glideCore.execute(
                ImageRequest.Builder(url, BufferedImage::class).config(allConfig).build()
            ) as GlideResult.Success<BufferedImage>
        assertEquals(CoreDataSource.RESOURCE_DISK_CACHE, bufferedHit.dataSource)
        assertTrue(bufferedHit.value.width > bufferedHit.value.height)
        bufferedHit.release()

        glideCore.clearMemory()
        val customHit =
            glideCore.execute(
                ImageRequest.Builder(url, CustomUiBitmap::class).config(allConfig).build()
            ) as GlideResult.Success<CustomUiBitmap>
        assertEquals(CoreDataSource.RESOURCE_DISK_CACHE, customHit.dataSource)
        assertTrue(customHit.value.width > customHit.value.height)
        customHit.release()

        glideCore.clearMemory()
        val dataHit =
            glideCore.execute(
                ImageRequest.Builder(url, JvmPlatformImage::class)
                    .config(
                        RequestConfig.Builder()
                            .diskCacheStrategy(CoreDiskCacheStrategy.DATA)
                            .override(TRANSFORMED_WIDTH, TRANSFORMED_HEIGHT)
                            .build()
                    )
                    .build()
            ) as GlideResult.Success<JvmPlatformImage>
        assertEquals(CoreDataSource.DATA_DISK_CACHE, dataHit.dataSource)
        dataHit.release()
        assertEquals(1, server.requestCount)
    }

    private fun createJvmCore(tempDir: File): GlideCore =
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

    private fun buildTransformedResourceRequest(
        url: String,
        transform: CoreTransformation<JvmPlatformImage>,
    ): ImageRequest<JvmPlatformImage> =
        ImageRequest.Builder(url, JvmPlatformImage::class)
            .config(
                RequestConfig.Builder()
                    .diskCacheStrategy(CoreDiskCacheStrategy.RESOURCE)
                    .override(TRANSFORMED_WIDTH, TRANSFORMED_HEIGHT)
                    .transform(JvmPlatformImage::class, transform)
                    .build()
            )
            .build()

    private suspend fun assertTransformedLoad(
        glideCore: GlideCore,
        request: ImageRequest<JvmPlatformImage>,
        expectedSource: CoreDataSource,
    ) {
        val res = glideCore.execute(request) as GlideResult.Success<JvmPlatformImage>
        assertEquals(expectedSource, res.dataSource)
        assertEquals(TRANSFORMED_WIDTH, res.value.width)
        assertEquals(TRANSFORMED_HEIGHT, res.value.height)
        assertEquals(COLOR_ALPHA_GREEN, res.value.toBufferedImage().getRGB(0, 0))
        res.release()
    }

    private fun createGreenTintTransform(
        onTransform: () -> Unit
    ): CoreTransformation<JvmPlatformImage> =
        object : CoreTransformation<JvmPlatformImage> {
            override fun transform(
                resource: CoreResource<JvmPlatformImage>,
                outWidth: Int,
                outHeight: Int,
            ): CoreResource<JvmPlatformImage> {
                onTransform()
                val w = outWidth.coerceAtLeast(1)
                val h = outHeight.coerceAtLeast(1)
                val outImg = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
                for (y in 0 until h) {
                    for (x in 0 until w) {
                        outImg.setRGB(x, y, COLOR_ALPHA_GREEN)
                    }
                }
                return JvmPlatformImageResource(JvmPlatformImage(outImg))
            }

            override fun updateDiskCacheKey(digest: KeyDigest) {
                digest.updateUtf8("jvm-green-tint")
            }

            override fun equals(other: Any?): Boolean = other === this

            override fun hashCode(): Int = HASH_SEED
        }

    private suspend fun awaitDiskCacheSnapshot(
        diskCache: CoreDiskCache,
        key: CoreKey,
    ): CoreDiskCache.Snapshot? {
        repeat(DISK_CACHE_POLL_ATTEMPTS) {
            val snap = diskCache.get(key)
            if (snap != null) {
                return snap
            }
            delay(DISK_CACHE_POLL_MILLIS)
        }
        return null
    }

    private fun pngResponse(pngBytes: ByteArray): MockResponse =
        MockResponse()
            .setResponseCode(HTTP_OK)
            .addHeader("Content-Type", "image/png")
            .setBody(Buffer().write(pngBytes))

    private fun createSolidPngBytes(argb: Int): ByteArray {
        val image = BufferedImage(IMAGE_WIDTH, IMAGE_HEIGHT, BufferedImage.TYPE_INT_ARGB)
        for (y in 0 until IMAGE_HEIGHT) {
            for (x in 0 until IMAGE_WIDTH) {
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
        private const val TRANSFORMED_WIDTH = 16
        private const val TRANSFORMED_HEIGHT = 10
        private const val COLOR_ALPHA_RED = 0x80FF0000.toInt()
        private const val COLOR_ALPHA_GREEN = 0x8000FF44.toInt()
        private const val DISK_CACHE_POLL_ATTEMPTS = 200
        private const val DISK_CACHE_POLL_MILLIS = 10L
        private const val HASH_SEED = 73
    }
}
