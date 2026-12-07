package com.bumptech.glide.samples.equivalence.giphy

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Animatable
import android.graphics.drawable.BitmapDrawable
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.Glide
import com.bumptech.glide.compose.CoreGifFrameSource
import com.bumptech.glide.core.AndroidPlatformImage
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.gifdecoder.CoreGifFrame
import com.bumptech.glide.core.gifdecoder.CoreGifHeaderParser
import com.bumptech.glide.core.gifdecoder.toAndroidBitmap
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.core.withAndroidDefaults
import com.bumptech.glide.gifdecoder.GifDecoder
import com.bumptech.glide.gifdecoder.GifHeaderParser
import com.bumptech.glide.gifdecoder.StandardGifDecoder
import com.bumptech.glide.load.Options
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPoolAdapter
import com.bumptech.glide.load.engine.bitmap_recycle.LruArrayPool
import com.bumptech.glide.load.resource.gif.ByteBufferGifDecoder
import com.bumptech.glide.load.resource.gif.GifBitmapProvider
import com.bumptech.glide.load.resource.gif.GifDrawable
import com.bumptech.glide.load.resource.gif.GifOptions
import com.bumptech.glide.samples.equivalence.EquivalenceColors
import com.bumptech.glide.samples.equivalence.EquivalenceFixtures
import com.bumptech.glide.samples.equivalence.EquivalenceGlide
import com.bumptech.glide.samples.equivalence.EquivalencePixels
import com.bumptech.glide.samples.equivalence.EquivalencePixels.asAndroidBitmap
import com.bumptech.glide.samples.equivalence.EquivalencePixels.toPixelBuffer
import com.bumptech.glide.samples.kmpgiphy.data.GiphyApi
import com.bumptech.glide.samples.kmpgiphy.data.GiphyGifBytes
import java.io.File
import java.nio.ByteBuffer
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okio.Buffer
import okio.Path.Companion.toOkioPath
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Side-by-side Robolectric equivalence tests comparing legacy `:third_party:gif_decoder` +
 * `:library` ([GifHeaderParser], [StandardGifDecoder], [ByteBufferGifDecoder], [GifDrawable])
 * against KMP `:glide-core` + `:glide-compose` ([CoreGifHeaderParser], [CoreGifDecoder],
 * [CoreGifFrameSource]) across all real and synthetic GIF89a fixtures.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Gif89aDecoderEquivalenceTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @AfterTest
    fun tearDown() {
        EquivalenceGlide.tearDownLegacyGlide(context)
    }

    @Test
    fun allElevenOfficialGifFixtures_matchHeadersDelaysLoopCountsAndEveryFramePixels() {
        val fixtures =
            listOf(
                "gif_netscape_iteration_0.gif",
                "gif_netscape_iteration_1.gif",
                "gif_netscape_iteration_255.gif",
                "gif_netscape_iteration_256.gif",
                "gif_netscape_iteration_65535.gif",
                "gif_without_graphical_control_extension.gif",
                "gif_without_netscape_iteration.gif",
                "partial_gif_decode.gif",
                "transparent_disposal_background.gif",
                "transparent_disposal_none.gif",
                "white_black_row.gif",
            )

        for (fixtureName in fixtures) {
            val bytes = EquivalenceFixtures.loadResourceBytes(fixtureName)
            assertFullGifParity(gifBytes = bytes, sampleSize = 1, label = fixtureName)
        }
    }

    @Test
    fun largeGiphyLogoGif_matchesEveryFrameAtFullAndDownsampledResolutions() {
        val logoBytes = EquivalenceFixtures.loadResourceBytes("large_giphy_logo.gif")
        assertFullGifParity(gifBytes = logoBytes, sampleSize = 1, label = "large_giphy_logo_s1")
        assertFullGifParity(
            gifBytes = logoBytes,
            sampleSize = SAMPLE_SIZE_TWO,
            label = "large_giphy_logo_s2",
        )
        assertFullGifParity(
            gifBytes = logoBytes,
            sampleSize = SAMPLE_SIZE_FOUR,
            label = "large_giphy_logo_s4",
        )
    }

    @Test
    fun kmpGiphyCatalogAnimatedFixtures_matchAcrossAllDisposalModesAndLoops() {
        val validItems =
            GiphyApi.defaultTrendingCatalog().filter {
                !it.isBroken && it.id != GiphyApi.HTTP_ERROR_GIF_ID
            }
        assertEquals(EXPECTED_VALID_CATALOG_COUNT, validItems.size)

        for (item in validItems) {
            val origPath = item.images.original.url.removePrefix(GiphyGifBytes.OFFLINE_HOST)
            val payload = assertNotNull(GiphyGifBytes.payloadForUrlPath(origPath))
            assertFullGifParity(
                gifBytes = payload.first,
                sampleSize = 1,
                label = "${item.id}_original",
            )
            assertFullGifParity(
                gifBytes = payload.first,
                sampleSize = SAMPLE_SIZE_TWO,
                label = "${item.id}_sample2",
            )
        }
    }

    @Test
    fun syntheticDisposalPreviousInterlacedAndDelayClamping_matchPixelForPixel() {
        // 1. Delay clamping: 0 cs -> 100ms, 1 cs -> 100ms, 2 cs -> 20ms, 5 cs -> 50ms.
        val delayCases =
            listOf(
                0 to CLAMPED_DELAY_MS,
                1 to CLAMPED_DELAY_MS,
                MIN_VALID_DELAY_CS to MIN_VALID_DELAY_CS * DELAY_MS_PER_CS,
                DELAY_5_CS to DELAY_5_CS * DELAY_MS_PER_CS,
            )
        for ((rawDelayCs, expectedMs) in delayCases) {
            val singleFrameGif = buildSinglePixelGif(delayCentiseconds = rawDelayCs)
            assertFullGifParity(
                gifBytes = singleFrameGif,
                sampleSize = 1,
                label = "delay_${rawDelayCs}cs",
            )
            val coreHeader = CoreGifHeaderParser().setData(singleFrameGif).parseHeader()
            assertEquals(expectedMs, coreHeader.frames[0].delay)
        }

        // 2. Interlaced 8x8 GIF at sampleSize=1 and sampleSize=2.
        val interlacedGif = buildInterlacedEightByEightGif()
        assertFullGifParity(gifBytes = interlacedGif, sampleSize = 1, label = "interlaced_s1")
        assertFullGifParity(
            gifBytes = interlacedGif,
            sampleSize = SAMPLE_SIZE_TWO,
            label = "interlaced_s2",
        )

        // 3. Consecutive DISPOSAL_PREVIOUS frames after DISPOSAL_NONE snapshot.
        val multiPreviousGif = buildConsecutiveDisposalPreviousGif()
        assertFullGifParity(
            gifBytes = multiPreviousGif,
            sampleSize = 1,
            label = "consecutive_disposal_previous",
        )
    }

    @Test
    fun byteBufferGifDecoder_matchesCoreGifFrameSourceFirstFramePixels() {
        val logoBytes = EquivalenceFixtures.loadResourceBytes("large_giphy_logo.gif")
        val glide = EquivalenceGlide.initLegacyGlide(context)
        val byteBufferDecoder =
            ByteBufferGifDecoder(
                context,
                glide.registry.imageHeaderParsers,
                glide.bitmapPool,
                glide.arrayPool,
            )
        val options = Options()
        assertTrue(byteBufferDecoder.handles(ByteBuffer.wrap(logoBytes), options))
        val gifDrawableRes =
            assertNotNull(
                byteBufferDecoder.decode(
                    ByteBuffer.wrap(logoBytes),
                    TARGET_DECODE_SIZE,
                    TARGET_DECODE_SIZE,
                    options,
                )
            )
        val gifDrawable = gifDrawableRes.get()
        assertTrue(gifDrawable.frameCount > 1)

        val legacyHeader = GifHeaderParser().setData(logoBytes).parseHeader()
        val expectedSampleSize =
            computeLegacySampleSize(
                width = legacyHeader.width,
                height = legacyHeader.height,
                targetWidth = TARGET_DECODE_SIZE,
                targetHeight = TARGET_DECODE_SIZE,
            )
        val kmpFrameSource =
            assertNotNull(
                CoreGifFrameSource.fromBytes(
                    gifBytes = logoBytes,
                    sampleSize = expectedSampleSize,
                    arrayPool = CoreLruArrayPool(),
                )
            )
        try {
            assertEquals(gifDrawable.frameCount, kmpFrameSource.frameCount)
            kmpFrameSource.advance()
            val kmpFirstBitmap = assertNotNull(kmpFrameSource.decodeCurrentFrameBitmap())
            val legacyFirstBuffer =
                gifDrawable.firstFrame.copy(Bitmap.Config.ARGB_8888, false).toPixelBuffer()
            EquivalencePixels.assertBitmapParity(
                expected = legacyFirstBuffer,
                actual = kmpFirstBitmap.toPixelBuffer(),
                label = "ByteBufferGifDecoder vs CoreGifFrameSource frame 0",
            )
        } finally {
            kmpFrameSource.dispose()
            gifDrawableRes.recycle()
        }
    }

    @Test
    fun asDrawable_matchesLegacyAnimatedGifDrawableAndFrameParity() = runBlocking {
        // Strict #142 & #145 parity: GlideCore.withAndroidDefaults() supports ByteArray natively
        // (without installComposeResources) and returns an animated DrawableImage matching
        // legacy GifDrawable in frame count, Animatable contract, first frame, and frame advance.
        val neonBytes =
            assertNotNull(GiphyGifBytes.payloadForUrlPath("/gifs/neon-pulse/original.gif")).first
        val legacyDrawableOutcome =
            EquivalenceGlide.awaitLegacyLoad(Glide.with(context).asDrawable().load(neonBytes))
        val legacyAnimated = assertIs<GifDrawable>(legacyDrawableOutcome.value)

        val kmpCore =
            GlideCore.Builder()
                .withAndroidDefaults(
                    context = context,
                    diskCacheDirectoryName = "equiv_gif_parity_${System.nanoTime()}",
                    registerMemoryPressureBridge = false,
                )
                .build()
        try {
            val kmpResult =
                kmpCore.execute(
                    ImageRequest(model = neonBytes, transcodeClass = PlatformImage::class)
                )
            val kmpSuccess = assertIs<GlideResult.Success<PlatformImage>>(kmpResult)
            kmpSuccess.use { success ->
                val drawableImage = assertIs<AndroidPlatformImage.DrawableImage>(success.value)
                assertTrue(drawableImage.isAnimated)
                assertIs<Animatable>(drawableImage.drawable)
                val kmpDecoder = assertNotNull(CoreGifDecoder.fromPlatformImage(drawableImage))
                try {
                    assertEquals(legacyAnimated.frameCount, kmpDecoder.frameCount)
                    kmpDecoder.advance()
                    val kmpFrame0 = assertNotNull(kmpDecoder.getNextFrame()).toAndroidBitmap()
                    val legacyFirst =
                        legacyAnimated.firstFrame
                            .copy(Bitmap.Config.ARGB_8888, false)
                            .toPixelBuffer()
                    EquivalencePixels.assertBitmapParity(
                        expected = legacyFirst,
                        actual = kmpFrame0.toPixelBuffer(),
                        label = "asDrawable vs GlideCore animated frame 0",
                    )
                    EquivalencePixels.assertBitmapParity(
                        expected = legacyFirst,
                        actual = drawableImage.asAndroidBitmap().toPixelBuffer(),
                        label = "asDrawable vs asAndroidBitmap frame 0",
                    )
                } finally {
                    kmpDecoder.clear()
                }
            }
        } finally {
            kmpCore.clearDiskCache()
            kmpCore.shutdown()
        }
    }

    @Test
    fun asDrawable_disableAnimation_matchesLegacyStaticBitmapDrawableParity() = runBlocking {
        val neonBytes =
            assertNotNull(GiphyGifBytes.payloadForUrlPath("/gifs/neon-pulse/original.gif")).first
        val kmpCore = createDefaultAndroidCore("equiv_gif_disable")
        try {
            val legacyStaticOutcome =
                EquivalenceGlide.awaitLegacyLoad(
                    Glide.with(context)
                        .asDrawable()
                        .set(GifOptions.DISABLE_ANIMATION, true)
                        .load(neonBytes)
                )
            assertFalse(legacyStaticOutcome.value is Animatable)
            val legacyStaticDrawable = assertIs<BitmapDrawable>(legacyStaticOutcome.value)
            val kmpStatic =
                assertIs<GlideResult.Success<PlatformImage>>(
                    kmpCore.execute(
                        ImageRequest(
                            model = neonBytes,
                            transcodeClass = PlatformImage::class,
                            config =
                                RequestConfig.builder()
                                    .option(CoreGifDecoder.DISABLE_ANIMATION_OPTION, true)
                                    .build(),
                        )
                    )
                )
            kmpStatic.use { staticSuccess ->
                assertFalse(staticSuccess.value.isAnimated)
                assertIs<AndroidPlatformImage.BitmapImage>(staticSuccess.value)
                EquivalencePixels.assertBitmapParity(
                    expected =
                        legacyStaticDrawable.bitmap
                            .copy(Bitmap.Config.ARGB_8888, false)
                            .toPixelBuffer(),
                    actual = staticSuccess.value.asAndroidBitmap().toPixelBuffer(),
                    label = "DISABLE_ANIMATION parity",
                )
            }
        } finally {
            kmpCore.clearDiskCache()
            kmpCore.shutdown()
        }
    }

    @Test
    fun asDrawable_okioPathGif_matchesLegacyFileParity() = runBlocking {
        val neonBytes =
            assertNotNull(GiphyGifBytes.payloadForUrlPath("/gifs/neon-pulse/original.gif")).first
        val tempGifFile = File.createTempFile("equiv_gif_path_", ".gif", context.cacheDir)
        tempGifFile.writeBytes(neonBytes)
        val kmpCore = createDefaultAndroidCore("equiv_gif_path")
        try {
            val legacyPathOutcome =
                EquivalenceGlide.awaitLegacyLoad(Glide.with(context).asDrawable().load(tempGifFile))
            val legacyPathGif = assertIs<GifDrawable>(legacyPathOutcome.value)
            val kmpPath =
                assertIs<GlideResult.Success<PlatformImage>>(
                    kmpCore.execute(
                        ImageRequest(
                            model = tempGifFile.toOkioPath(),
                            transcodeClass = PlatformImage::class,
                        )
                    )
                )
            kmpPath.use { pathSuccess ->
                assertTrue(pathSuccess.value.isAnimated)
                assertIs<AndroidPlatformImage.DrawableImage>(pathSuccess.value)
                EquivalencePixels.assertBitmapParity(
                    expected =
                        legacyPathGif.firstFrame
                            .copy(Bitmap.Config.ARGB_8888, false)
                            .toPixelBuffer(),
                    actual = pathSuccess.value.asAndroidBitmap().toPixelBuffer(),
                    label = "okio.Path GIF parity",
                )
            }
        } finally {
            tempGifFile.delete()
            kmpCore.clearDiskCache()
            kmpCore.shutdown()
        }
    }

    @Test
    fun asBitmap_gifBytes_matchesLegacyBitmapTranscodeParity() = runBlocking {
        val neonBytes =
            assertNotNull(GiphyGifBytes.payloadForUrlPath("/gifs/neon-pulse/original.gif")).first
        val kmpCore = createDefaultAndroidCore("equiv_gif_bmp")
        try {
            val legacyBitmap =
                assertIs<Bitmap>(
                    EquivalenceGlide.awaitLegacyLoad(Glide.with(context).asBitmap().load(neonBytes))
                        .value
                )
            val kmpBitmap =
                assertIs<GlideResult.Success<Bitmap>>(
                    kmpCore.execute(ImageRequest(model = neonBytes, transcodeClass = Bitmap::class))
                )
            kmpBitmap.use { bitmapSuccess ->
                EquivalencePixels.assertBitmapParity(
                    expected = legacyBitmap.copy(Bitmap.Config.ARGB_8888, false).toPixelBuffer(),
                    actual =
                        bitmapSuccess.value.copy(Bitmap.Config.ARGB_8888, false).toPixelBuffer(),
                    label = "asBitmap vs Bitmap::class GIF transcode parity",
                )
            }
        } finally {
            kmpCore.clearDiskCache()
            kmpCore.shutdown()
        }
    }

    private fun createDefaultAndroidCore(prefix: String): GlideCore =
        GlideCore.Builder()
            .withAndroidDefaults(
                context = context,
                diskCacheDirectoryName = "${prefix}_${System.nanoTime()}",
                registerMemoryPressureBridge = false,
            )
            .build()

    @Test
    fun corruptGif_failsCleanlyInHeadersAndDecodersWithParity() {
        val glide = EquivalenceGlide.initLegacyGlide(context)
        val byteBufferDecoder =
            ByteBufferGifDecoder(
                context,
                glide.registry.imageHeaderParsers,
                glide.bitmapPool,
                glide.arrayPool,
            )
        val corruptBytes = GiphyGifBytes.corruptGifBytes
        val corruptLegacyHeader = GifHeaderParser().setData(corruptBytes).parseHeader()
        val corruptCoreHeader = CoreGifHeaderParser().setData(corruptBytes).parseHeader()
        assertEquals(GifDecoder.STATUS_FORMAT_ERROR, corruptLegacyHeader.status)
        assertEquals(CoreGifDecoder.STATUS_FORMAT_ERROR, corruptCoreHeader.status)
        assertEquals(0, corruptLegacyHeader.numFrames)
        assertEquals(0, corruptCoreHeader.frameCount)
        assertNull(
            byteBufferDecoder.decode(
                ByteBuffer.wrap(corruptBytes),
                TARGET_DECODE_SIZE,
                TARGET_DECODE_SIZE,
                Options(),
            )
        )
        assertNull(CoreGifFrameSource.fromBytes(corruptBytes))

        // Both CoreGifDecoder.read() and StandardGifDecoder.read() preserve STATUS_FORMAT_ERROR
        // immediately, and advance() safely no-ops when frameCount <= 0.
        val legacyCorruptDecoder =
            StandardGifDecoder(GifBitmapProvider(BitmapPoolAdapter(), LruArrayPool()))
        val coreCorruptDecoder = CoreGifDecoder(CoreLruArrayPool())
        try {
            assertEquals(GifDecoder.STATUS_FORMAT_ERROR, legacyCorruptDecoder.read(corruptBytes))
            assertEquals(CoreGifDecoder.STATUS_FORMAT_ERROR, coreCorruptDecoder.read(corruptBytes))
            assertEquals(-1, legacyCorruptDecoder.currentFrameIndex)
            assertEquals(-1, coreCorruptDecoder.currentFrameIndex)
            legacyCorruptDecoder.advance()
            coreCorruptDecoder.advance()
            assertEquals(-1, legacyCorruptDecoder.currentFrameIndex)
            assertEquals(-1, coreCorruptDecoder.currentFrameIndex)
            assertNull(legacyCorruptDecoder.nextFrame)
            assertNull(coreCorruptDecoder.getNextFrame())
            assertEquals(GifDecoder.STATUS_FORMAT_ERROR, legacyCorruptDecoder.status)
            assertEquals(CoreGifDecoder.STATUS_FORMAT_ERROR, coreCorruptDecoder.status)
        } finally {
            legacyCorruptDecoder.clear()
            coreCorruptDecoder.clear()
        }
    }

    private fun assertFullGifParity(gifBytes: ByteArray, sampleSize: Int, label: String) {
        val session = GifParitySession.open(gifBytes, sampleSize, label)
        try {
            session.assertMetadataParity(label)
            val totalFrames = session.legacyDecoder.frameCount
            var firstPassFrame0Pixels: IntArray? = null
            // Decode every frame + 1 wrap frame to verify loop-back canvas reset parity.
            for (step in 0..totalFrames) {
                val framePixels =
                    session.decodeAndCompareStep(
                        step = step,
                        totalFrames = totalFrames,
                        firstPassFrame0Pixels = firstPassFrame0Pixels,
                        label = label,
                    )
                if (step == 0) {
                    firstPassFrame0Pixels = framePixels
                }
            }
        } finally {
            session.close()
        }
    }

    private class GifParitySession(
        val legacyDecoder: StandardGifDecoder,
        private val coreDecoder: CoreGifDecoder,
        private val frameSource: CoreGifFrameSource,
        private val legacyHeaderParser: GifHeaderParser,
        private val coreHeaderParser: CoreGifHeaderParser,
    ) {
        fun assertMetadataParity(label: String) {
            assertEquals(legacyDecoder.frameCount, coreDecoder.frameCount, "$label frameCount")
            assertEquals(legacyDecoder.frameCount, frameSource.frameCount, "$label src frameCount")
            assertEquals(
                legacyDecoder.netscapeLoopCount,
                coreDecoder.getNetscapeLoopCount(),
                "$label netscapeLoopCount",
            )
            assertEquals(
                legacyDecoder.totalIterationCount,
                coreDecoder.getTotalIterationCount(),
                "$label totalIterationCount",
            )
            assertEquals(
                legacyDecoder.totalIterationCount,
                frameSource.totalIterationCount,
                "$label frameSource totalIterationCount",
            )
            assertEquals(-1, legacyDecoder.currentFrameIndex, "$label initial index")
            assertEquals(-1, coreDecoder.currentFrameIndex, "$label core initial index")
            assertEquals(-1, frameSource.currentFrameIndex, "$label frameSource initial index")
        }

        fun decodeAndCompareStep(
            step: Int,
            totalFrames: Int,
            firstPassFrame0Pixels: IntArray?,
            label: String,
        ): IntArray {
            val expectedIndex = step % totalFrames
            assertEquals(
                legacyDecoder.getDelay(expectedIndex),
                coreDecoder.getDelay(expectedIndex),
                "$label delay[$expectedIndex]",
            )
            legacyDecoder.advance()
            coreDecoder.advance()
            frameSource.advance()
            assertEquals(expectedIndex, legacyDecoder.currentFrameIndex, "$label legacy index")
            assertEquals(expectedIndex, coreDecoder.currentFrameIndex, "$label core index")
            assertEquals(expectedIndex, frameSource.currentFrameIndex, "$label source index")
            assertEquals(legacyDecoder.nextDelay, coreDecoder.getNextDelay(), "$label nextDelay")
            assertEquals(
                legacyDecoder.nextDelay.toLong(),
                frameSource.nextDelayMillis(),
                "$label source nextDelay",
            )
            return compareStepFrames(step, expectedIndex, firstPassFrame0Pixels, label)
        }

        private fun compareStepFrames(
            step: Int,
            expectedIndex: Int,
            firstPassFrame0Pixels: IntArray?,
            label: String,
        ): IntArray {
            val legacyBitmap =
                assertNotNull(legacyDecoder.nextFrame, "$label legacy frame at step $step")
            val coreFrame =
                assertNotNull(coreDecoder.getNextFrame(), "$label core frame at step $step")
            val sourceBitmap =
                assertNotNull(
                    frameSource.decodeCurrentFrameBitmap(),
                    "$label frameSource bitmap at step $step",
                )
            assertEquals(legacyDecoder.status, coreDecoder.status, "$label status at step $step")

            val legacyPixels = legacyBitmap.toPixelBuffer()
            val coreBitmap = coreFrame.toAndroidBitmap()
            val corePixels = coreBitmap.toPixelBuffer()
            EquivalencePixels.assertBitmapParity(
                expected = legacyPixels,
                actual = corePixels,
                maxChannelDiff = 0,
                label = "$label frame $expectedIndex (step $step) CoreGifDecoder",
            )
            EquivalencePixels.assertBitmapParity(
                expected = legacyPixels,
                actual = sourceBitmap.toPixelBuffer(),
                maxChannelDiff = 0,
                label = "$label frame $expectedIndex (step $step) CoreGifFrameSource",
            )
            if (firstPassFrame0Pixels != null && step > 0 && expectedIndex == 0) {
                assertTrue(
                    firstPassFrame0Pixels.contentEquals(corePixels.pixels),
                    "$label loop-wrap frame 0 must match pass 1 frame 0",
                )
            }
            coreBitmap.recycle()
            return legacyPixels.pixels
        }

        fun close() {
            legacyDecoder.clear()
            coreDecoder.clear()
            frameSource.dispose()
            legacyHeaderParser.clear()
            coreHeaderParser.clear()
        }

        companion object {
            fun open(gifBytes: ByteArray, sampleSize: Int, label: String): GifParitySession {
                val legacyHeaderParser = GifHeaderParser().setData(gifBytes)
                val coreHeaderParser = CoreGifHeaderParser().setData(gifBytes)
                val legacyHeader = legacyHeaderParser.parseHeader()
                val coreHeader = coreHeaderParser.parseHeader()
                assertEquals(legacyHeader.status, coreHeader.status, "$label status")
                assertEquals(GifDecoder.STATUS_OK, legacyHeader.status, "$label expected STATUS_OK")
                assertEquals(legacyHeader.width, coreHeader.width, "$label width")
                assertEquals(legacyHeader.height, coreHeader.height, "$label height")
                assertEquals(legacyHeader.numFrames, coreHeader.frameCount, "$label frameCount")

                val provider = GifBitmapProvider(BitmapPoolAdapter(), LruArrayPool())
                val legacyDecoder =
                    StandardGifDecoder(
                        provider,
                        legacyHeader,
                        ByteBuffer.wrap(gifBytes),
                        sampleSize,
                    )
                val coreDecoder =
                    CoreGifDecoder(coreHeader, gifBytes, sampleSize, CoreLruArrayPool())
                val frameSource =
                    assertNotNull(
                        CoreGifFrameSource.fromBytes(gifBytes, sampleSize, CoreLruArrayPool()),
                        "$label CoreGifFrameSource.fromBytes",
                    )
                return GifParitySession(
                    legacyDecoder = legacyDecoder,
                    coreDecoder = coreDecoder,
                    frameSource = frameSource,
                    legacyHeaderParser = legacyHeaderParser,
                    coreHeaderParser = coreHeaderParser,
                )
            }
        }
    }

    private fun computeLegacySampleSize(
        width: Int,
        height: Int,
        targetWidth: Int,
        targetHeight: Int,
    ): Int {
        val exact = minOf(height / targetHeight, width / targetWidth)
        val powerOfTwo = if (exact == 0) 0 else Integer.highestOneBit(exact)
        return maxOf(1, powerOfTwo)
    }

    private fun buildSinglePixelGif(delayCentiseconds: Int): ByteArray {
        val out = Buffer()
        out.writeUtf8("GIF89a")
        out.writeShortLe(1)
        out.writeShortLe(1)
        out.writeByte(LSD_TWO_COLOR_GCT)
        out.writeByte(0)
        out.writeByte(0)
        out.write(byteArrayOf(BYTE_MAX, 0x00, 0x00, 0x00, 0x00, BYTE_MAX))
        writeGce(out, delayCentiseconds = delayCentiseconds, disposal = CoreGifFrame.DISPOSAL_NONE)
        writeDescriptor(out, GifFrameRect(left = 0, top = 0, width = 1, height = 1))
        // minCodeSize=2, sub-block [0x44, 0x01] encodes clear(4), idx(0), eoi(5)
        out.writeByte(LZW_MIN_CODE_SIZE)
        out.writeByte(2)
        out.writeByte(SINGLE_PIXEL_CODE_0)
        out.writeByte(SINGLE_PIXEL_CODE_1)
        out.writeByte(0)
        out.writeByte(GIF_TRAILER)
        return out.readByteArray()
    }

    private fun buildInterlacedEightByEightGif(): ByteArray {
        val palette =
            intArrayOf(
                EquivalenceColors.RED,
                EquivalenceColors.GREEN,
                EquivalenceColors.BLUE,
                EquivalenceColors.WHITE,
            )
        val passRows = intArrayOf(0, 4, 2, 6, 1, 3, 5, 7)
        val colorByRow = intArrayOf(0, 1, 2, 3, 1, 2, 3, 0)
        val pixels = ByteArray(INTERLACED_DIM * INTERLACED_DIM)
        for (passIdx in passRows.indices) {
            val rowColor = colorByRow[passRows[passIdx]].toByte()
            for (x in 0 until INTERLACED_DIM) {
                pixels[passIdx * INTERLACED_DIM + x] = rowColor
            }
        }
        val out = Buffer()
        out.writeUtf8("GIF89a")
        out.writeShortLe(INTERLACED_DIM)
        out.writeShortLe(INTERLACED_DIM)
        out.writeByte(LSD_FOUR_COLOR_GCT)
        out.writeByte(0)
        out.writeByte(0)
        writeColorTable(out, palette)
        writeGce(out, delayCentiseconds = DELAY_5_CS, disposal = CoreGifFrame.DISPOSAL_NONE)
        writeDescriptor(
            out,
            GifFrameRect(left = 0, top = 0, width = INTERLACED_DIM, height = INTERLACED_DIM),
            interlace = true,
        )
        writeUncompressedLzw(out, pixels)
        out.writeByte(GIF_TRAILER)
        return out.readByteArray()
    }

    private fun buildConsecutiveDisposalPreviousGif(): ByteArray {
        val palette =
            intArrayOf(
                EquivalenceColors.RED,
                EquivalenceColors.GREEN,
                EquivalenceColors.BLUE,
                EquivalenceColors.YELLOW,
            )
        val out = Buffer()
        out.writeUtf8("GIF89a")
        out.writeShortLe(DISPOSAL_DIM)
        out.writeShortLe(DISPOSAL_DIM)
        out.writeByte(LSD_FOUR_COLOR_GCT)
        out.writeByte(0)
        out.writeByte(0)
        writeColorTable(out, palette)

        // Frame 0: full 4x4 RED, DISPOSAL_NONE (becomes previous snapshot).
        writeGce(out, delayCentiseconds = DELAY_5_CS, disposal = CoreGifFrame.DISPOSAL_NONE)
        writeDescriptor(out, GifFrameRect(0, 0, DISPOSAL_DIM, DISPOSAL_DIM))
        writeUncompressedLzw(out, ByteArray(DISPOSAL_DIM * DISPOSAL_DIM) { 0 })

        // Frame 1: 2x2 center (1,1..2,2) GREEN, DISPOSAL_PREVIOUS.
        writeGce(out, delayCentiseconds = DELAY_5_CS, disposal = CoreGifFrame.DISPOSAL_PREVIOUS)
        writeDescriptor(out, GifFrameRect(1, 1, 2, 2))
        writeUncompressedLzw(out, ByteArray(DISPOSAL_SUB_PIXELS) { 1 })

        // Frame 2: 2x2 center (1,1..2,2) BLUE, DISPOSAL_PREVIOUS (still restores Frame 0!).
        writeGce(out, delayCentiseconds = DELAY_5_CS, disposal = CoreGifFrame.DISPOSAL_PREVIOUS)
        writeDescriptor(out, GifFrameRect(1, 1, 2, 2))
        writeUncompressedLzw(out, ByteArray(DISPOSAL_SUB_PIXELS) { 2 })

        // Frame 3: 1x1 top-left YELLOW, DISPOSAL_NONE -> center restored back to RED!
        writeGce(out, delayCentiseconds = DELAY_5_CS, disposal = CoreGifFrame.DISPOSAL_NONE)
        writeDescriptor(out, GifFrameRect(0, 0, 1, 1))
        writeUncompressedLzw(out, byteArrayOf(3))

        out.writeByte(GIF_TRAILER)
        return out.readByteArray()
    }

    private fun writeColorTable(out: Buffer, palette: IntArray) {
        for (color in palette) {
            out.writeByte((color shr SHIFT_RED) and BYTE_MASK)
            out.writeByte((color shr SHIFT_GREEN) and BYTE_MASK)
            out.writeByte(color and BYTE_MASK)
        }
    }

    private fun writeGce(out: Buffer, delayCentiseconds: Int, disposal: Int) {
        out.writeByte(GIF_EXT_INTRODUCER)
        out.writeByte(GIF_GCE_LABEL)
        out.writeByte(GCE_BLOCK_SIZE)
        out.writeByte((disposal and DISPOSAL_MASK) shl DISPOSAL_SHIFT)
        out.writeShortLe(delayCentiseconds)
        out.writeByte(0)
        out.writeByte(0)
    }

    private data class GifFrameRect(val left: Int, val top: Int, val width: Int, val height: Int)

    private fun writeDescriptor(out: Buffer, rect: GifFrameRect, interlace: Boolean = false) {
        out.writeByte(GIF_IMAGE_SEPARATOR)
        out.writeShortLe(rect.left)
        out.writeShortLe(rect.top)
        out.writeShortLe(rect.width)
        out.writeShortLe(rect.height)
        out.writeByte(if (interlace) INTERLACE_FLAG else 0)
    }

    private fun writeUncompressedLzw(out: Buffer, pixelIndices: ByteArray) {
        out.writeByte(LZW_MIN_CODE_SIZE)
        val clearCode = 1 shl LZW_MIN_CODE_SIZE
        val eoiCode = clearCode + 1
        val codeSize = LZW_MIN_CODE_SIZE + 1
        val maxEntriesBeforeReset = (1 shl codeSize) - (clearCode + 2)
        val encoded = ArrayList<Byte>()
        var bitBuffer = 0
        var bitCount = 0

        fun emit(code: Int) {
            bitBuffer = bitBuffer or (code shl bitCount)
            bitCount += codeSize
            while (bitCount >= BITS_PER_BYTE) {
                encoded.add((bitBuffer and BYTE_MASK).toByte())
                bitBuffer = bitBuffer ushr BITS_PER_BYTE
                bitCount -= BITS_PER_BYTE
            }
        }

        emit(clearCode)
        var countSinceClear = 0
        for (pixel in pixelIndices) {
            emit(pixel.toInt() and BYTE_MASK)
            countSinceClear++
            if (countSinceClear >= maxEntriesBeforeReset) {
                emit(clearCode)
                countSinceClear = 0
            }
        }
        emit(eoiCode)
        if (bitCount > 0) {
            encoded.add((bitBuffer and BYTE_MASK).toByte())
        }

        var offset = 0
        while (offset < encoded.size) {
            val chunk = minOf(MAX_SUB_BLOCK, encoded.size - offset)
            out.writeByte(chunk)
            for (i in 0 until chunk) {
                out.writeByte(encoded[offset + i].toInt() and BYTE_MASK)
            }
            offset += chunk
        }
        out.writeByte(0)
    }

    private companion object {
        private const val SAMPLE_SIZE_TWO = 2
        private const val SAMPLE_SIZE_FOUR = 4
        private const val EXPECTED_VALID_CATALOG_COUNT = 6
        private const val CLAMPED_DELAY_MS = 100
        private const val MIN_VALID_DELAY_CS = 2
        private const val DELAY_5_CS = 5
        private const val DELAY_MS_PER_CS = 10
        private const val TARGET_DECODE_SIZE = 32
        private const val INTERLACED_DIM = 8
        private const val DISPOSAL_DIM = 4
        private const val DISPOSAL_SUB_PIXELS = 4
        private const val LSD_TWO_COLOR_GCT = 0x80
        private const val LSD_FOUR_COLOR_GCT = 0xA1
        private const val BYTE_MAX = 0xFF.toByte()
        private const val BYTE_MASK = 0xFF
        private const val SHIFT_RED = 16
        private const val SHIFT_GREEN = 8
        private const val GIF_EXT_INTRODUCER = 0x21
        private const val GIF_GCE_LABEL = 0xF9
        private const val GCE_BLOCK_SIZE = 0x04
        private const val DISPOSAL_MASK = 0x07
        private const val DISPOSAL_SHIFT = 2
        private const val GIF_IMAGE_SEPARATOR = 0x2C
        private const val INTERLACE_FLAG = 0x40
        private const val LZW_MIN_CODE_SIZE = 2
        private const val SINGLE_PIXEL_CODE_0 = 0x44
        private const val SINGLE_PIXEL_CODE_1 = 0x01
        private const val GIF_TRAILER = 0x3B
        private const val BITS_PER_BYTE = 8
        private const val MAX_SUB_BLOCK = 255
    }
}
