package com.bumptech.glide.core

import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.request.RequestConfig
import java.io.File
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

    private fun gifResponse(bytes: ByteArray): MockResponse =
        MockResponse()
            .setResponseCode(HTTP_OK)
            .addHeader("Content-Type", "image/gif")
            .setBody(Buffer().write(bytes))

    private companion object {
        private const val DISK_CACHE_BYTES = 4L * 1024L * 1024L
        private const val HTTP_OK = 200
    }
}
