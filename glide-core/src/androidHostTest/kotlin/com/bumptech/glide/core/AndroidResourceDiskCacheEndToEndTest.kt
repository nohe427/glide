package com.bumptech.glide.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.Drawable
import androidx.test.core.app.ApplicationProvider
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
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AndroidResourceDiskCacheEndToEndTest {
    @Test
    fun resourceStrategyEncodesTransformedPngAndHitsResourceDiskCache() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val server = MockWebServer()
        server.start()
        val glideCore = createAndroidCore(context)
        try {
            val pngBytes = createSolidPngBytes(Color.argb(HALF_ALPHA, CHANNEL_MAX, 0, 0))
            server.enqueue(pngResponse(pngBytes))
            var transformCalls = 0
            val transform = createGreenTintTransform { transformCalls++ }
            val url = server.url("/resource-only.png").toString()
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
                    decodedResourceClass = AndroidPlatformImage::class,
                    options = request.config.internalOptions,
                )
            awaitDiskCacheSnapshot(glideCore.diskCache, resKey).also {
                assertNotNull("Expected RESOURCE disk cache entry", it)
                it?.close()
            }

            glideCore.clearMemory()
            assertTransformedLoad(glideCore, request, CoreDataSource.RESOURCE_DISK_CACHE)
            assertEquals(1, transformCalls)
            assertEquals(1, server.requestCount)
        } finally {
            glideCore.clearDiskCache()
            glideCore.shutdown()
            server.shutdown()
        }
    }

    @Test
    fun allStrategyCachesBothResourceAndSourceDataForExifJpegAcrossTranscodes() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val server = MockWebServer()
        server.start()
        val glideCore = createAndroidCore(context)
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
                    transformation = CoreUnitTransformation.get<AndroidPlatformImage>(),
                    decodedResourceClass = AndroidPlatformImage::class,
                    options = allConfig.internalOptions,
                )
            awaitDiskCacheSnapshot(glideCore.diskCache, allResourceKey).also {
                assertNotNull("Expected ALL resource disk cache entry", it)
                it?.close()
            }

            verifyAllStrategyCacheHits(glideCore, server, url, allConfig)
        } finally {
            glideCore.clearDiskCache()
            glideCore.shutdown()
            server.shutdown()
        }
    }

    private suspend fun verifyAllStrategyCacheHits(
        glideCore: GlideCore,
        server: MockWebServer,
        url: String,
        allConfig: RequestConfig,
    ) {
        glideCore.clearMemory()
        val bitmapHit =
            glideCore.execute(ImageRequest.Builder(url, Bitmap::class).config(allConfig).build())
                as GlideResult.Success<Bitmap>
        assertEquals(CoreDataSource.RESOURCE_DISK_CACHE, bitmapHit.dataSource)
        assertTrue(bitmapHit.value.width > bitmapHit.value.height)
        bitmapHit.release()

        glideCore.clearMemory()
        val drawableHit =
            glideCore.execute(ImageRequest.Builder(url, Drawable::class).config(allConfig).build())
                as GlideResult.Success<Drawable>
        assertEquals(CoreDataSource.RESOURCE_DISK_CACHE, drawableHit.dataSource)
        drawableHit.release()

        glideCore.clearMemory()
        val dataHit =
            glideCore.execute(
                ImageRequest.Builder(url, PlatformImage::class)
                    .config(
                        RequestConfig.Builder()
                            .diskCacheStrategy(CoreDiskCacheStrategy.DATA)
                            .override(TRANSFORMED_WIDTH, TRANSFORMED_HEIGHT)
                            .build()
                    )
                    .build()
            ) as GlideResult.Success<PlatformImage>
        assertEquals(CoreDataSource.DATA_DISK_CACHE, dataHit.dataSource)
        dataHit.release()
        assertEquals(1, server.requestCount)
    }

    private fun createAndroidCore(context: Context): GlideCore =
        GlideCore.Builder()
            .withAndroidDefaults(
                context = context,
                diskCacheDirectoryName = "res_e2e_cache_${System.nanoTime()}",
                diskCacheMaxSize = CACHE_MAX_BYTES,
            )
            .build()

    private fun buildTransformedResourceRequest(
        url: String,
        transform: CoreTransformation<AndroidPlatformImage>,
    ): ImageRequest<AndroidPlatformImage> =
        ImageRequest.Builder(url, AndroidPlatformImage::class)
            .config(
                RequestConfig.Builder()
                    .diskCacheStrategy(CoreDiskCacheStrategy.RESOURCE)
                    .override(TRANSFORMED_WIDTH, TRANSFORMED_HEIGHT)
                    .transform(AndroidPlatformImage::class, transform)
                    .build()
            )
            .build()

    private suspend fun assertTransformedLoad(
        glideCore: GlideCore,
        request: ImageRequest<AndroidPlatformImage>,
        expectedSource: CoreDataSource,
    ) {
        val result = glideCore.execute(request) as GlideResult.Success<AndroidPlatformImage>
        assertEquals(expectedSource, result.dataSource)
        val bmp = (result.value as AndroidPlatformImage.BitmapImage).bitmap
        assertEquals(TRANSFORMED_WIDTH, bmp.width)
        assertEquals(TRANSFORMED_HEIGHT, bmp.height)
        assertEquals(Color.argb(HALF_ALPHA, 0, CHANNEL_MAX, 0), bmp.getPixel(0, 0))
        result.release()
    }

    private fun createGreenTintTransform(
        onTransform: () -> Unit
    ): CoreTransformation<AndroidPlatformImage> =
        object : CoreTransformation<AndroidPlatformImage> {
            override fun transform(
                resource: CoreResource<AndroidPlatformImage>,
                outWidth: Int,
                outHeight: Int,
            ): CoreResource<AndroidPlatformImage> {
                onTransform()
                val bmp =
                    Bitmap.createBitmap(
                        outWidth.coerceAtLeast(1),
                        outHeight.coerceAtLeast(1),
                        Bitmap.Config.ARGB_8888,
                    )
                bmp.setHasAlpha(true)
                bmp.eraseColor(Color.argb(HALF_ALPHA, 0, CHANNEL_MAX, 0))
                return AndroidPlatformImageResource(AndroidPlatformImage.BitmapImage(bmp))
            }

            override fun updateDiskCacheKey(digest: KeyDigest) {
                digest.updateUtf8("android-tint-green")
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

    private fun createSolidPngBytes(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(IMAGE_WIDTH, IMAGE_HEIGHT, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, out)
        bitmap.recycle()
        return out.toByteArray()
    }

    private companion object {
        private const val CACHE_MAX_BYTES = 4L * 1024L * 1024L
        private const val HTTP_OK = 200
        private const val IMAGE_WIDTH = 12
        private const val IMAGE_HEIGHT = 8
        private const val TRANSFORMED_WIDTH = 16
        private const val TRANSFORMED_HEIGHT = 10
        private const val PNG_QUALITY = 100
        private const val HALF_ALPHA = 128
        private const val CHANNEL_MAX = 255
        private const val DISK_CACHE_POLL_ATTEMPTS = 200
        private const val DISK_CACHE_POLL_MILLIS = 10L
        private const val HASH_SEED = 31
    }
}
