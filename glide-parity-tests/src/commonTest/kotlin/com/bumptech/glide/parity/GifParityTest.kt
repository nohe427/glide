package com.bumptech.glide.parity

import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.gifdecoder.CoreGifFrame
import com.bumptech.glide.core.gifdecoder.CoreGifHeader
import com.bumptech.glide.core.gifdecoder.CoreGifHeaderParser
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.parity.fixtures.ParityFixtures
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import okio.Buffer

/**
 * Cross-platform GIF decoding parity suite exercising all 11 real GIF fixtures from
 * `third_party/gif_decoder/src/test/resources/` both via `CoreGifHeaderParser`/`CoreGifDecoder` and
 * end-to-end through `GlideCore.execute` (including Android `DrawableImage(CoreGifDrawable)` pixel
 * extraction, `DISABLE_ANIMATION_OPTION`, and `DATA_DISK_CACHE` preservation).
 */
internal class GifParityTest : PlatformParityTestBase() {
    @Test
    fun parsesNetscapeLoopIterationCountsIdenticallyAcrossAllSixNetscapeFixtures() {
        val cases =
            listOf(
                NetscapeExpectation(
                    fileName = "gif_netscape_iteration_0.gif",
                    expectedLoopCount = CoreGifHeader.NETSCAPE_LOOP_COUNT_FOREVER,
                    expectedTotalIterations = CoreGifDecoder.TOTAL_ITERATION_COUNT_FOREVER,
                ),
                NetscapeExpectation(
                    fileName = "gif_netscape_iteration_1.gif",
                    expectedLoopCount = 1,
                    expectedTotalIterations = 2,
                ),
                NetscapeExpectation(
                    fileName = "gif_netscape_iteration_255.gif",
                    expectedLoopCount = 255,
                    expectedTotalIterations = 256,
                ),
                NetscapeExpectation(
                    fileName = "gif_netscape_iteration_256.gif",
                    expectedLoopCount = 256,
                    expectedTotalIterations = 257,
                ),
                NetscapeExpectation(
                    fileName = "gif_netscape_iteration_65535.gif",
                    expectedLoopCount = 65535,
                    expectedTotalIterations = 65536,
                ),
                NetscapeExpectation(
                    fileName = "gif_without_netscape_iteration.gif",
                    expectedLoopCount = CoreGifHeader.NETSCAPE_LOOP_COUNT_DOES_NOT_EXIST,
                    expectedTotalIterations = 1,
                ),
            )

        for (c in cases) {
            val bytes = ParityFixtures.loadGif(c.fileName)
            val header = CoreGifHeaderParser().setData(bytes).parseHeader()
            assertEquals(CoreGifDecoder.STATUS_OK, header.status, "${c.fileName} status")
            assertTrue(header.frameCount >= 1, "${c.fileName} must have at least 1 frame")
            assertEquals(c.expectedLoopCount, header.loopCount, "${c.fileName} header.loopCount")

            val decoder = CoreGifDecoder(header, bytes, arrayPool = CoreLruArrayPool())
            assertEquals(
                c.expectedLoopCount,
                decoder.getNetscapeLoopCount(),
                "${c.fileName} netscapeLoopCount",
            )
            assertEquals(
                c.expectedTotalIterations,
                decoder.getTotalIterationCount(),
                "${c.fileName} totalIterationCount",
            )
            decoder.advance()
            val frame = assertNotNull(decoder.getNextFrame(), "${c.fileName} frame 0")
            assertEquals(header.width, frame.width)
            assertEquals(header.height, frame.height)
            decoder.clear()
        }
    }

    @Test
    fun decodesWhiteBlackRowAndNoGceAndPartialGifFixturesWithIdenticalSemantics() {
        // 1. gif_without_graphical_control_extension.gif
        val noGceBytes = ParityFixtures.loadGif("gif_without_graphical_control_extension.gif")
        val noGceHeader = CoreGifHeaderParser().setData(noGceBytes).parseHeader()
        assertEquals(CoreGifDecoder.STATUS_OK, noGceHeader.status)
        assertEquals(1, noGceHeader.frameCount)
        val noGceDecoder = CoreGifDecoder(noGceHeader, noGceBytes)
        noGceDecoder.advance()
        val noGceFrame = assertNotNull(noGceDecoder.getNextFrame())
        assertTrue(noGceFrame.width > 0 && noGceFrame.height > 0)
        noGceDecoder.clear()

        // 2. white_black_row.gif (exact alternating pixel pattern parity with GifDecoderTest)
        val rowBytes = ParityFixtures.loadGif("white_black_row.gif")
        val rowHeader = CoreGifHeaderParser().setData(rowBytes).parseHeader()
        assertEquals(CoreGifDecoder.STATUS_OK, rowHeader.status)
        assertTrue(rowHeader.frameCount >= 1)
        val rowDecoder = CoreGifDecoder(rowHeader, rowBytes)
        rowDecoder.advance()
        val rowFrame = assertNotNull(rowDecoder.getNextFrame())
        assertTrue(rowFrame.width >= MIN_ROW_WIDTH)
        val p0 = rowFrame.pixels[0]
        val p1 = rowFrame.pixels[1]
        val p2 = rowFrame.pixels[2]
        val p3 = rowFrame.pixels[3]
        assertEquals(p0, p2, "white_black_row.gif pixel(2,0) must match pixel(0,0)")
        assertEquals(p1, p3, "white_black_row.gif pixel(3,0) must match pixel(1,0)")
        assertNotEquals(p0, p1, "white_black_row.gif alternating columns must differ")
        rowDecoder.clear()

        // 3. partial_gif_decode.gif (resilient decoding without crashing)
        val partialBytes = ParityFixtures.loadGif("partial_gif_decode.gif")
        val partialHeader = CoreGifHeaderParser().setData(partialBytes).parseHeader()
        assertTrue(partialHeader.frameCount >= 1, "partial_gif_decode.gif must parse >= 1 frame")
        val partialDecoder = CoreGifDecoder(partialHeader, partialBytes)
        partialDecoder.advance()
        val firstPartialFrame = assertNotNull(partialDecoder.getNextFrame())
        assertEquals(CoreGifDecoder.STATUS_OK, partialDecoder.status)
        assertEquals(partialHeader.width, firstPartialFrame.width)
        assertEquals(partialHeader.height, firstPartialFrame.height)
        for (idx in 1 until partialHeader.frameCount) {
            partialDecoder.advance()
            val frame = assertNotNull(partialDecoder.getNextFrame(), "partial frame $idx")
            assertEquals(partialHeader.width, frame.width)
            assertEquals(partialHeader.height, frame.height)
        }
        partialDecoder.clear()
    }

    @Test
    fun disposalBackgroundAndDisposalNoneClearFirstFrameDeterministicallyOnLoopWrap() {
        verifyDisposalWrapAndTransparency(
            fileName = "transparent_disposal_background.gif",
            expectedDisposal = CoreGifFrame.DISPOSAL_BACKGROUND,
        )
        verifyDisposalWrapAndTransparency(
            fileName = "transparent_disposal_none.gif",
            expectedDisposal = CoreGifFrame.DISPOSAL_NONE,
        )
    }

    @Test
    fun clampsSubMinimumFrameDelaysToDefault100MsAndPreservesValidDelays() {
        val delayCases =
            listOf(
                0 to DEFAULT_DELAY_MS,
                1 to DEFAULT_DELAY_MS,
                MIN_VALID_DELAY_CS to MIN_VALID_DELAY_CS * DELAY_UNIT_MS,
                5 to 5 * DELAY_UNIT_MS,
                50 to 50 * DELAY_UNIT_MS,
            )

        for ((rawDelayCentiseconds, expectedMs) in delayCases) {
            val gifBytes = buildSinglePixelGif89a(delayCentiseconds = rawDelayCentiseconds)
            val header = CoreGifHeaderParser().setData(gifBytes).parseHeader()
            assertEquals(CoreGifDecoder.STATUS_OK, header.status)
            assertEquals(1, header.frameCount)
            assertEquals(
                expectedMs,
                header.frames[0].delay,
                "raw delay=$rawDelayCentiseconds cs must decode to ${expectedMs}ms",
            )

            val decoder = CoreGifDecoder(header, gifBytes)
            assertEquals(expectedMs, decoder.getDelay(0))
            decoder.advance()
            assertEquals(expectedMs, decoder.getNextDelay())
            val frame = assertNotNull(decoder.getNextFrame())
            assertEquals(1, frame.width)
            assertEquals(1, frame.height)
            decoder.clear()
        }
    }

    @Test
    fun glideCoreExecutesAnimatedAndStaticGifPipelinesEndToEndAcrossAllPlatforms() =
        runTest(timeout = EXECUTE_TIMEOUT) {
            val glideCore = ParityPlatformHarness.createGlideCore()
            try {
                verifyEndToEndAnimatedGif(glideCore, "transparent_disposal_background.gif")
                verifyEndToEndAnimatedGif(glideCore, "transparent_disposal_none.gif")

                val rowBytes = ParityFixtures.loadGif("white_black_row.gif")
                val rowHeader = CoreGifHeaderParser().setData(rowBytes).parseHeader()
                val rowResult =
                    glideCore.execute(
                        ImageRequest.Builder(
                                ParityBytePayload("gif/e2e/white_black_row.gif", rowBytes),
                                PlatformImage::class,
                            )
                            .build()
                    )
                val rowSuccess = assertIs<GlideResult.Success<PlatformImage>>(rowResult)
                try {
                    assertEquals(rowHeader.frameCount > 1, rowSuccess.value.isAnimated)
                    val pixels = ParityPlatformHarness.extractRgbaPixels(rowSuccess.value)
                    assertEquals(rowHeader.width, pixels.width)
                    assertEquals(rowHeader.height, pixels.height)
                    assertEquals(pixels.pixel(0, 0), pixels.pixel(2, 0))
                    assertEquals(pixels.pixel(1, 0), pixels.pixel(3, 0))
                    assertNotEquals(pixels.pixel(0, 0), pixels.pixel(1, 0))
                } finally {
                    rowSuccess.release()
                }
            } finally {
                ParityPlatformHarness.shutdown(glideCore)
            }
        }

    @Test
    fun glideCoreRespectsDisableAnimationOptionAndPreservesAnimationAcrossDiskCache() =
        runTest(timeout = EXECUTE_TIMEOUT) {
            val gifBytes = ParityFixtures.loadGif("transparent_disposal_background.gif")
            val header = CoreGifHeaderParser().setData(gifBytes).parseHeader()
            var httpCalls = 0
            val client =
                HttpClient(
                    MockEngine { _ ->
                        httpCalls++
                        respond(
                            content = gifBytes,
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, "image/gif"),
                        )
                    }
                )
            val glideCore = ParityPlatformHarness.createGlideCore(httpClient = client)
            try {
                verifyDisableAnimationOption(glideCore, gifBytes, header)
                if (ParityPlatformHarness.expectsRealDiskCache) {
                    verifyAnimatedGifDiskCacheRetention(glideCore, getHttpCalls = { httpCalls })
                }
            } finally {
                glideCore.clearDiskCache()
                ParityPlatformHarness.shutdown(glideCore)
                client.close()
            }
        }

    private suspend fun verifyDisableAnimationOption(
        glideCore: GlideCore,
        gifBytes: ByteArray,
        header: CoreGifHeader,
    ) {
        val staticRequest =
            ImageRequest.Builder(
                    ParityBytePayload("gif/disable-anim/bg.gif", gifBytes),
                    PlatformImage::class,
                )
                .config(
                    RequestConfig.Builder()
                        .option(CoreGifDecoder.DISABLE_ANIMATION_OPTION, true)
                        .build()
                )
                .build()
        val staticSuccess =
            assertIs<GlideResult.Success<PlatformImage>>(glideCore.execute(staticRequest))
        try {
            assertFalse(staticSuccess.value.isAnimated)
            assertNull(CoreGifDecoder.fromPlatformImage(staticSuccess.value))
            val staticPixels = ParityPlatformHarness.extractRgbaPixels(staticSuccess.value)
            assertEquals(header.width, staticPixels.width)
            assertEquals(header.height, staticPixels.height)
        } finally {
            staticSuccess.release()
        }
    }

    private suspend fun verifyAnimatedGifDiskCacheRetention(
        glideCore: GlideCore,
        getHttpCalls: () -> Int,
    ) {
        val remoteRequest =
            ImageRequest.Builder("https://parity.example/animated.gif", PlatformImage::class)
                .config(
                    RequestConfig.Builder().diskCacheStrategy(CoreDiskCacheStrategy.ALL).build()
                )
                .build()
        val remote = assertIs<GlideResult.Success<PlatformImage>>(glideCore.execute(remoteRequest))
        try {
            assertEquals(CoreDataSource.REMOTE, remote.dataSource)
            assertTrue(remote.value.isAnimated)
            assertEquals(1, getHttpCalls())
        } finally {
            remote.release()
        }

        val cached = awaitAnimatedDiskHit(glideCore, remoteRequest)
        try {
            assertEquals(CoreDataSource.DATA_DISK_CACHE, cached.dataSource)
            assertTrue(cached.value.isAnimated)
            assertEquals(1, getHttpCalls())
        } finally {
            cached.release()
        }
    }

    private suspend fun verifyEndToEndAnimatedGif(glideCore: GlideCore, fileName: String) {
        val bytes = ParityFixtures.loadGif(fileName)
        val header = CoreGifHeaderParser().setData(bytes).parseHeader()
        assertEquals(CoreGifDecoder.STATUS_OK, header.status, "$fileName header status")
        assertTrue(header.frameCount >= 2, "$fileName must be animated")

        val directDecoder = CoreGifDecoder(header, bytes)
        directDecoder.advance()
        val expectedFrame0 = assertNotNull(directDecoder.getNextFrame())
        directDecoder.advance()
        val expectedFrame1 = assertNotNull(directDecoder.getNextFrame())

        val result =
            glideCore.execute(
                ImageRequest.Builder(
                        ParityBytePayload("gif/e2e/$fileName", bytes),
                        PlatformImage::class,
                    )
                    .build()
            )
        val success = assertIs<GlideResult.Success<PlatformImage>>(result)
        try {
            assertTrue(success.value.isAnimated, "$fileName PlatformImage must be animated")
            assertEquals(header.width, success.value.width)
            assertEquals(header.height, success.value.height)

            // Exercises Android DrawableImage(CoreGifDrawable) pixel readback alongside
            // JVM/Apple/Wasm.
            val extracted = ParityPlatformHarness.extractRgbaPixels(success.value)
            assertEquals(expectedFrame0.width, extracted.width)
            assertEquals(expectedFrame0.height, extracted.height)
            assertTrue(extracted.argbPixels.any { it != 0 }, "$fileName frame 0 must have pixels")

            val platformDecoder =
                assertNotNull(
                    CoreGifDecoder.fromPlatformImage(success.value),
                    "Expected CoreGifDecoder.fromPlatformImage for $fileName",
                )
            try {
                assertEquals(header.frameCount, platformDecoder.frameCount)
                platformDecoder.advance()
                val actualFrame0 = assertNotNull(platformDecoder.getNextFrame())
                assertContentEquals(
                    expectedFrame0.pixels,
                    actualFrame0.pixels,
                    "$fileName frame 0 fromPlatformImage must match CoreGifDecoder",
                )
                platformDecoder.advance()
                val actualFrame1 = assertNotNull(platformDecoder.getNextFrame())
                assertContentEquals(
                    expectedFrame1.pixels,
                    actualFrame1.pixels,
                    "$fileName frame 1 fromPlatformImage must match CoreGifDecoder",
                )
            } finally {
                platformDecoder.clear()
            }
        } finally {
            success.release()
            directDecoder.clear()
        }
    }

    private suspend fun awaitAnimatedDiskHit(
        glideCore: GlideCore,
        request: ImageRequest<PlatformImage>,
    ): GlideResult.Success<PlatformImage> {
        val mark = TimeSource.Monotonic.markNow()
        var lastSource: CoreDataSource? = null
        while (mark.elapsedNow() < DISK_WAIT_TIMEOUT) {
            glideCore.clearMemory()
            val candidate = assertIs<GlideResult.Success<PlatformImage>>(glideCore.execute(request))
            if (candidate.dataSource == CoreDataSource.DATA_DISK_CACHE) {
                return candidate
            }
            lastSource = candidate.dataSource
            candidate.release()
            withContext(Dispatchers.Default) { delay(DISK_POLL_DELAY) }
        }
        error("Expected DATA_DISK_CACHE hit for animated GIF, last source was $lastSource")
    }

    private fun verifyDisposalWrapAndTransparency(fileName: String, expectedDisposal: Int) {
        val bytes = ParityFixtures.loadGif(fileName)
        val header = CoreGifHeaderParser().setData(bytes).parseHeader()
        assertEquals(CoreGifDecoder.STATUS_OK, header.status, "$fileName status")
        assertTrue(header.frameCount >= 2, "$fileName must have >= 2 frames")
        assertTrue(
            header.frames.any { it.dispose == expectedDisposal },
            "$fileName must contain frame with disposal=$expectedDisposal",
        )
        assertTrue(header.frames.any { it.transparency }, "$fileName must enable transparency")

        val decoder = CoreGifDecoder(header, bytes)
        decoder.advance()
        val firstPassFrame0 = assertNotNull(decoder.getNextFrame(), "$fileName frame 0 (pass 1)")
        assertTrue(firstPassFrame0.hasAlpha, "$fileName frame 0 must report alpha")

        // Advance through all remaining frames of the animation.
        val subsequentFrames = ArrayList<IntArray>()
        for (i in 1 until header.frameCount) {
            decoder.advance()
            val frame = assertNotNull(decoder.getNextFrame(), "$fileName frame $i")
            subsequentFrames.add(frame.pixels)
        }
        assertTrue(
            subsequentFrames.any { pixels -> pixels.any { (it ushr SHIFT_ALPHA) == 0 } } ||
                firstPassFrame0.pixels.any { (it ushr SHIFT_ALPHA) == 0 },
            "$fileName must produce transparent pixels",
        )

        // Wrap back to frame 0: canvas MUST be cleared so pass 2 frame 0 is bit-identical to
        // pass 1 frame 0 (Glide GifDecoderTest parity).
        decoder.advance()
        assertEquals(0, decoder.currentFrameIndex)
        val secondPassFrame0 = assertNotNull(decoder.getNextFrame(), "$fileName frame 0 (pass 2)")
        assertContentEquals(
            firstPassFrame0.pixels,
            secondPassFrame0.pixels,
            "$fileName wrapped frame 0 must match initial frame 0 bit-for-bit",
        )
        decoder.clear()
    }

    private fun buildSinglePixelGif89a(delayCentiseconds: Int): ByteArray {
        val out = Buffer()
        // GIF89a header
        out.writeUtf8("GIF89a")
        // Logical Screen Descriptor: 1x1, GCT flag = 1, GCT size = 2 entries (exponent 0)
        out.writeShortLe(1)
        out.writeShortLe(1)
        out.writeByte(LSD_PACKED_2_COLOR_GCT)
        out.writeByte(0) // background color index
        out.writeByte(0) // pixel aspect ratio
        // Global Color Table: 2 RGB entries (red, blue)
        out.write(byteArrayOf(0xFF.toByte(), 0x00, 0x00, 0x00, 0x00, 0xFF.toByte()))
        // Graphic Control Extension (0x21 0xF9 0x04 packed delayLo delayHi transIdx 0x00)
        out.writeByte(GIF_EXT_INTRODUCER)
        out.writeByte(GIF_GCE_LABEL)
        out.writeByte(GCE_BLOCK_SIZE)
        out.writeByte(0) // packed: disposal=0, transparency=0
        out.writeShortLe(delayCentiseconds)
        out.writeByte(0) // transparent color index
        out.writeByte(0) // block terminator
        // Image Descriptor (0x2C, left=0, top=0, w=1, h=1, packed=0)
        out.writeByte(GIF_IMAGE_SEPARATOR)
        out.writeShortLe(0)
        out.writeShortLe(0)
        out.writeShortLe(1)
        out.writeShortLe(1)
        out.writeByte(0)
        // LZW image data: minCodeSize=2; clear=4, pixel=0, EOI=5 packed into 3-bit codes
        // bits (LSB first): 100 (4), 000 (0), 101 (5) => 0b1_0100_0100 = [0x44, 0x01]
        out.writeByte(LZW_MIN_CODE_SIZE)
        out.writeByte(2) // sub-block length
        out.writeByte(LZW_SINGLE_PIXEL_BYTE_0)
        out.writeByte(LZW_SINGLE_PIXEL_BYTE_1)
        out.writeByte(0) // sub-block terminator
        // GIF Trailer
        out.writeByte(GIF_TRAILER)
        return out.readByteArray()
    }

    private data class NetscapeExpectation(
        val fileName: String,
        val expectedLoopCount: Int,
        val expectedTotalIterations: Int,
    )

    private companion object {
        private val EXECUTE_TIMEOUT = 60.seconds
        private val DISK_WAIT_TIMEOUT = 5.seconds
        private val DISK_POLL_DELAY = 20.milliseconds
        private const val MIN_ROW_WIDTH = 4
        private const val MIN_VALID_DELAY_CS = 2
        private const val DEFAULT_DELAY_MS = 100
        private const val DELAY_UNIT_MS = 10
        private const val SHIFT_ALPHA = 24
        private const val LSD_PACKED_2_COLOR_GCT = 0x80
        private const val GIF_EXT_INTRODUCER = 0x21
        private const val GIF_GCE_LABEL = 0xF9
        private const val GCE_BLOCK_SIZE = 0x04
        private const val GIF_IMAGE_SEPARATOR = 0x2C
        private const val LZW_MIN_CODE_SIZE = 2
        private const val LZW_SINGLE_PIXEL_BYTE_0 = 0x44
        private const val LZW_SINGLE_PIXEL_BYTE_1 = 0x01
        private const val GIF_TRAILER = 0x3B
    }
}
