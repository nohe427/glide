package com.bumptech.glide.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.Drawable
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.engine.CoreDataCacheKey
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.model.CoreGlideUrl
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.core.signature.CoreEmptySignature
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AndroidGlideCoreEndToEndTest {
    @Test
    fun withAndroidDefaultsLoadsPngFromMockWebServerAndServesFromCaches() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val server = MockWebServer()
        server.start()
        val glideCore = createAndroidCore(context)

        try {
            val pngBytes = createSolidPngBytes(IMAGE_WIDTH, IMAGE_HEIGHT, Color.BLUE)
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
            verifyBitmapAndDrawableTranscoding(glideCore, server, imageUrl)
        } finally {
            glideCore.clearDiskCache()
            glideCore.shutdown()
            server.shutdown()
        }
    }

    private fun createAndroidCore(context: Context): GlideCore =
        GlideCore.Builder()
            .withAndroidDefaults(
                context = context,
                diskCacheDirectoryName = "e2e_disk_cache_${System.nanoTime()}",
                diskCacheMaxSize = CACHE_MAX_BYTES,
            )
            .build()

    private fun buildPlatformImageRequest(imageUrl: String): ImageRequest<AndroidPlatformImage> =
        ImageRequest.Builder(imageUrl, AndroidPlatformImage::class)
            .config(RequestConfig.Builder().diskCacheStrategy(CoreDiskCacheStrategy.DATA).build())
            .build()

    private suspend fun verifyRemoteLoadAndDiskCache(
        glideCore: GlideCore,
        server: MockWebServer,
        request: ImageRequest<AndroidPlatformImage>,
        imageUrl: String,
        expectedBytes: Int,
    ) {
        val firstResult = glideCore.execute(request)
        assertTrue("Expected Success but got $firstResult", firstResult is GlideResult.Success)
        val firstSuccess = firstResult as GlideResult.Success<AndroidPlatformImage>
        assertEquals(CoreDataSource.REMOTE, firstSuccess.dataSource)
        val firstImage = firstSuccess.value as AndroidPlatformImage.BitmapImage
        assertEquals(IMAGE_WIDTH, firstImage.width)
        assertEquals(IMAGE_HEIGHT, firstImage.height)
        assertEquals(Color.BLUE, firstImage.bitmap.getPixel(0, 0))
        assertEquals(1, server.requestCount)

        val diskKey = CoreDataCacheKey(CoreGlideUrl(imageUrl), CoreEmptySignature)
        val snapshot = glideCore.diskCache.get(diskKey)
        assertNotNull("Disk cache entry must be populated after remote load", snapshot)
        snapshot!!.use { snap ->
            assertNotNull(snap.filePath)
            assertTrue(snap.filePath!!.toFile().isFile)
            assertEquals(expectedBytes.toLong(), snap.filePath!!.toFile().length())
        }
        firstSuccess.release()
    }

    private suspend fun verifyMemoryCacheHit(
        glideCore: GlideCore,
        server: MockWebServer,
        request: ImageRequest<AndroidPlatformImage>,
    ) {
        val memoryHit = glideCore.execute(request)
        assertTrue(memoryHit is GlideResult.Success)
        val memorySuccess = memoryHit as GlideResult.Success<AndroidPlatformImage>
        assertEquals(CoreDataSource.MEMORY_CACHE, memorySuccess.dataSource)
        assertEquals(IMAGE_WIDTH, memorySuccess.value.width)
        assertEquals(IMAGE_HEIGHT, memorySuccess.value.height)
        assertEquals(1, server.requestCount)
        memorySuccess.release()
    }

    private suspend fun verifyDiskCacheHit(
        glideCore: GlideCore,
        server: MockWebServer,
        request: ImageRequest<AndroidPlatformImage>,
    ) {
        glideCore.clearMemory()
        val diskHit = glideCore.execute(request)
        assertTrue("Expected disk cache Success but got $diskHit", diskHit is GlideResult.Success)
        val diskSuccess = diskHit as GlideResult.Success<AndroidPlatformImage>
        assertEquals(CoreDataSource.DATA_DISK_CACHE, diskSuccess.dataSource)
        val diskImage = diskSuccess.value as AndroidPlatformImage.BitmapImage
        assertEquals(IMAGE_WIDTH, diskImage.width)
        assertEquals(IMAGE_HEIGHT, diskImage.height)
        assertEquals(Color.BLUE, diskImage.bitmap.getPixel(SAMPLE_PIXEL_X, SAMPLE_PIXEL_Y))
        assertEquals(1, server.requestCount)
        diskSuccess.release()
    }

    private suspend fun verifyBitmapAndDrawableTranscoding(
        glideCore: GlideCore,
        server: MockWebServer,
        imageUrl: String,
    ) {
        glideCore.clearMemory()
        val config = RequestConfig.Builder().diskCacheStrategy(CoreDiskCacheStrategy.DATA).build()
        val bitmapResult =
            glideCore.execute(ImageRequest.Builder(imageUrl, Bitmap::class).config(config).build())
        assertTrue(bitmapResult is GlideResult.Success)
        val bitmapSuccess = bitmapResult as GlideResult.Success<Bitmap>
        assertEquals(IMAGE_WIDTH, bitmapSuccess.value.width)
        assertEquals(IMAGE_HEIGHT, bitmapSuccess.value.height)
        bitmapSuccess.release()

        val drawableResult =
            glideCore.execute(
                ImageRequest.Builder(imageUrl, Drawable::class).config(config).build()
            )
        assertTrue(drawableResult is GlideResult.Success)
        (drawableResult as GlideResult.Success<Drawable>).release()
        assertEquals(1, server.requestCount)
    }

    private fun createSolidPngBytes(width: Int, height: Int, color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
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
        private const val SAMPLE_PIXEL_X = 6
        private const val SAMPLE_PIXEL_Y = 4
        private const val PNG_QUALITY = 100
    }
}
