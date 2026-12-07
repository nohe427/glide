package com.bumptech.glide.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.gifdecoder.CoreGifDrawable
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.request.RequestConfig
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import okio.Path.Companion.toOkioPath
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows

@RunWith(RobolectricTestRunner::class)
class AndroidGifAndByteArrayEndToEndTest {
    @Test
    fun withAndroidDefaultsDecodesAnimatedGifAcrossSourcesAndCachesUnderAutomatic() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val server = MockWebServer()
        server.start()
        val gifBytes = loadGifFixture("transparent_disposal_background.gif")
        val tempFile = File.createTempFile("android-gif-e2e-", ".gif")
        val core =
            GlideCore.Builder()
                .withAndroidDefaults(
                    context = context,
                    diskCacheDirectoryName = "android_gif_e2e_${System.nanoTime()}",
                    diskCacheMaxSize = DISK_CACHE_BYTES,
                )
                .build()
        try {
            tempFile.writeBytes(gifBytes)
            server.enqueue(gifResponse(gifBytes))
            server.enqueue(gifResponse(gifBytes))
            val url = server.url("/anim.gif").toString()

            // 1. Remote GIF under AUTOMATIC decodes to animated DrawableImage and caches DATA.
            verifyRemoteAndDiskAnimatedGif(core, server, url)
            // 2. Transcodes & DISABLE_ANIMATION_OPTION work cleanly.
            verifyTranscodesAndDisableAnimation(core, server, tempFile)
        } finally {
            core.clearDiskCache()
            core.shutdown()
            server.shutdown()
            tempFile.delete()
        }
    }

    private suspend fun verifyRemoteAndDiskAnimatedGif(
        core: GlideCore,
        server: MockWebServer,
        url: String,
    ) {
        val firstSuccess =
            assertIs<GlideResult.Success<PlatformImage>>(
                core.execute(ImageRequest.Builder(url, PlatformImage::class).build())
            )
        assertEquals(CoreDataSource.REMOTE, firstSuccess.dataSource)
        val drawableImage = assertIs<AndroidPlatformImage.DrawableImage>(firstSuccess.value)
        assertTrue(drawableImage.isAnimated)
        val gifDrawable = assertIs<CoreGifDrawable>(drawableImage.drawable)
        assertIs<Animatable>(gifDrawable)
        assertTrue(gifDrawable.frameCount > 1)
        assertNotNull(CoreGifDecoder.fromPlatformImage(drawableImage)).clear()
        firstSuccess.release()

        core.clearMemory()
        val diskHit =
            assertIs<GlideResult.Success<PlatformImage>>(
                core.execute(ImageRequest.Builder(url, PlatformImage::class).build())
            )
        assertEquals(CoreDataSource.DATA_DISK_CACHE, diskHit.dataSource)
        assertTrue(assertIs<AndroidPlatformImage.DrawableImage>(diskHit.value).isAnimated)
        assertEquals(1, server.requestCount)
        diskHit.release()
    }

    private suspend fun verifyTranscodesAndDisableAnimation(
        core: GlideCore,
        server: MockWebServer,
        tempFile: File,
    ) {
        val drawableResult =
            assertIs<GlideResult.Success<Drawable>>(
                core.execute(ImageRequest.Builder(tempFile.toOkioPath(), Drawable::class).build())
            )
        assertIs<Animatable>(drawableResult.value)
        drawableResult.release()

        val bitmapResult =
            assertIs<GlideResult.Success<Bitmap>>(
                core.execute(ImageRequest.Builder(tempFile.toOkioPath(), Bitmap::class).build())
            )
        assertTrue(bitmapResult.value.width > 0 && bitmapResult.value.height > 0)
        bitmapResult.release()

        val resourceResult =
            assertIs<GlideResult.Success<PlatformImage>>(
                core.execute(
                    ImageRequest.Builder(
                            server.url("/resource-only.gif").toString(),
                            PlatformImage::class,
                        )
                        .config(
                            RequestConfig.Builder()
                                .diskCacheStrategy(CoreDiskCacheStrategy.RESOURCE)
                                .build()
                        )
                        .build()
                )
            )
        assertTrue(resourceResult.value.isAnimated)
        resourceResult.release()

        val staticConfig =
            RequestConfig.Builder()
                .option(CoreGifDecoder.DISABLE_ANIMATION_OPTION, true)
                .skipMemoryCache(true)
                .build()
        val staticResult =
            assertIs<GlideResult.Success<PlatformImage>>(
                core.execute(
                    ImageRequest.Builder(tempFile.toOkioPath(), PlatformImage::class)
                        .config(staticConfig)
                        .build()
                )
            )
        val staticImage = assertIs<AndroidPlatformImage.BitmapImage>(staticResult.value)
        assertFalse(staticImage.isAnimated)
        assertNull(CoreGifDecoder.fromPlatformImage(staticImage))
        staticResult.release()
    }

    @Test
    fun coreGifDrawableAdvancesFramesAndConstantStateProducesIsolatedClone() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val gifBytes = loadGifFixture("transparent_disposal_background.gif")
        val core =
            GlideCore.Builder()
                .withAndroidDefaults(
                    context = context,
                    diskCacheDirectoryName = "android_gif_anim_${System.nanoTime()}",
                )
                .build()
        try {
            val result =
                assertIs<GlideResult.Success<PlatformImage>>(
                    core.execute(ImageRequest.Builder(gifBytes, PlatformImage::class).build())
                )
            val drawableImage = assertIs<AndroidPlatformImage.DrawableImage>(result.value)
            val drawable = assertIs<CoreGifDrawable>(drawableImage.drawable)
            assertEquals(0, drawable.currentFrameIndex)
            val canvasBitmap =
                Bitmap.createBitmap(
                    drawable.intrinsicWidth,
                    drawable.intrinsicHeight,
                    Bitmap.Config.ARGB_8888,
                )
            drawable.setBounds(0, 0, canvasBitmap.width, canvasBitmap.height)
            drawable.draw(Canvas(canvasBitmap))

            val probeDecoder = assertNotNull(CoreGifDecoder.fromPlatformImage(drawableImage))
            val firstFrameDelayMs = maxOf(MIN_DELAY_MS, probeDecoder.getDelay(0).toLong())
            probeDecoder.clear()

            drawable.start()
            assertTrue(drawable.isRunning)
            Shadows.shadowOf(Looper.getMainLooper())
                .idleFor(firstFrameDelayMs + DELAY_MARGIN_MS, TimeUnit.MILLISECONDS)
            assertNotEquals(0, drawable.currentFrameIndex)
            drawable.stop()
            assertFalse(drawable.isRunning)

            val cloned = assertIs<CoreGifDrawable>(drawable.constantState.newDrawable())
            assertEquals(drawable.intrinsicWidth, cloned.intrinsicWidth)
            assertEquals(drawable.intrinsicHeight, cloned.intrinsicHeight)

            // Disposing clone leaves original intact, and releasing original cleans up cleanly.
            cloned.recycle()
            assertFalse(drawable.firstFrame.isRecycled)
            canvasBitmap.recycle()
            result.release()
        } finally {
            core.clearDiskCache()
            core.shutdown()
        }
    }

    @Test
    fun withAndroidDefaultsDecodesByteArrayTargetAndEnforcesByteArrayCacheDefaults() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val server = MockWebServer()
        server.start()
        val gifBytes = loadGifFixture("white_black_row.gif")
        val tempFile = File.createTempFile("android-bytes-e2e-", ".gif")
        val core =
            GlideCore.Builder()
                .withAndroidDefaults(
                    context = context,
                    diskCacheDirectoryName = "android_bytes_e2e_${System.nanoTime()}",
                    diskCacheMaxSize = DISK_CACHE_BYTES,
                )
                .build()
        try {
            tempFile.writeBytes(gifBytes)
            server.enqueue(gifResponse(gifBytes))
            val url = server.url("/raw.gif").toString()
            verifyByteArrayTargetsAndDefaults(core, url, tempFile, gifBytes)
        } finally {
            core.clearDiskCache()
            core.shutdown()
            server.shutdown()
            tempFile.delete()
        }
    }

    private suspend fun verifyByteArrayTargetsAndDefaults(
        core: GlideCore,
        url: String,
        tempFile: File,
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
                core.execute(ImageRequest.Builder(tempFile.toOkioPath(), ByteArray::class).build())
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

        val memConfig = RequestConfig.Builder().skipMemoryCache(false).build()
        val memFirst =
            assertIs<GlideResult.Success<PlatformImage>>(
                core.execute(
                    ImageRequest.Builder(gifBytes, PlatformImage::class).config(memConfig).build()
                )
            )
        assertEquals(CoreDataSource.LOCAL, memFirst.dataSource)
        memFirst.release()

        val memHit =
            assertIs<GlideResult.Success<PlatformImage>>(
                core.execute(
                    ImageRequest.Builder(gifBytes, PlatformImage::class).config(memConfig).build()
                )
            )
        assertEquals(CoreDataSource.MEMORY_CACHE, memHit.dataSource)
        memHit.release()
    }

    private fun gifResponse(bytes: ByteArray): MockResponse =
        MockResponse()
            .setResponseCode(HTTP_OK)
            .addHeader("Content-Type", "image/gif")
            .setBody(Buffer().write(bytes))

    private companion object {
        private const val DISK_CACHE_BYTES = 4L * 1024L * 1024L
        private const val HTTP_OK = 200
        private const val MIN_DELAY_MS = 16L
        private const val DELAY_MARGIN_MS = 50L
    }
}
