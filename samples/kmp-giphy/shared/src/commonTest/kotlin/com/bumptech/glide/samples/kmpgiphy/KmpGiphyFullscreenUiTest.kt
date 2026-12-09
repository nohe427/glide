@file:OptIn(ExperimentalTestApi::class)
@file:Suppress("TooManyFunctions")

package com.bumptech.glide.samples.kmpgiphy

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import com.bumptech.glide.compose.AnimatedImagePainter
import com.bumptech.glide.compose.DisplayedImageKey
import com.bumptech.glide.compose.GlideLifecycleStatus
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.gifdecoder.CoreGifFrame
import com.bumptech.glide.core.gifdecoder.CoreGifHeader
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.samples.kmpgiphy.data.GiphyApi
import com.bumptech.glide.samples.kmpgiphy.data.GiphyGifBytes
import com.bumptech.glide.samples.kmpgiphy.data.GiphyImage
import com.bumptech.glide.samples.kmpgiphy.data.GiphyPlatformContext
import com.bumptech.glide.samples.kmpgiphy.data.GiphyResult
import com.bumptech.glide.samples.kmpgiphy.data.GiphyUrlSet
import io.ktor.client.HttpClient
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import okio.Buffer

/**
 * Shared Compose Multiplatform UI regression suite verifying progressive `.thumbnail(...)` loading,
 * single-pass downsampled animated GIF playback, static/single-frame fallback, and
 * `clearOnStopEnabled` lifecycle handling in `FullscreenGifPlayer`.
 */
abstract class KmpGiphyFullscreenUiTest {
    protected abstract fun createPlatformContext(): GiphyPlatformContext

    protected open fun cleanupPlatformContext(context: GiphyPlatformContext) = Unit

    @Test
    fun fullscreenProgressiveThumbnailRendersPreviewWhileOriginalIsGated() = runComposeUiTest {
        mainClock.autoAdvance = false
        val item = firstValidGiphyItem(GiphyApi.defaultTrendingCatalog())
        val thumbGate = CompletableDeferred<Unit>()
        val originalGate = CompletableDeferred<Unit>()
        val thumbBytes = giphyPayloadBytesForUrl(item.images.fixedWidth.url)
        val originalBytes = giphyPayloadBytesForUrl(item.images.original.url)
        var thumbFetchCount = 0
        var originalFetchCount = 0
        val client = createRouteGifClient { url ->
            when (url) {
                item.images.fixedWidth.url,
                item.images.fixedHeight.url -> {
                    thumbFetchCount++
                    thumbGate.await()
                    thumbBytes
                }
                item.images.original.url -> {
                    originalFetchCount++
                    originalGate.await()
                    originalBytes
                }
                else -> null
            }
        }
        val harness = createHarness(httpClient = client)
        var observedPainter: AnimatedImagePainter? = null
        try {
            setFullscreenContent(harness, item) { observedPainter = it }

            onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_LOADING).assertIsDisplayed()
            assertTrue(nodesWithTag(KmpGiphyTestTags.FULLSCREEN_THUMBNAIL_PREVIEW).isEmpty())
            assertNull(observedPainter)

            thumbGate.complete(Unit)
            awaitManualClockReady {
                nodesWithTag(KmpGiphyTestTags.FULLSCREEN_THUMBNAIL_PREVIEW).isNotEmpty()
            }
            onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_THUMBNAIL_PREVIEW).assertIsDisplayed()
            onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_LOADING).assertIsDisplayed()
            assertTrue(nodesWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_SUCCESS).isEmpty())
            assertEquals(1, thumbFetchCount)
            assertNull(observedPainter)

            originalGate.complete(Unit)
            awaitManualClockReady {
                observedPainter != null &&
                    nodesWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_SUCCESS).isNotEmpty()
            }
            assertFullscreenSuccessViewsDisplayed()
            assertTrue(nodesWithTag(KmpGiphyTestTags.FULLSCREEN_THUMBNAIL_PREVIEW).isEmpty())
            assertTrue(nodesWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_LOADING).isEmpty())
            assertEquals(1, originalFetchCount)
        } finally {
            thumbGate.complete(Unit)
            originalGate.complete(Unit)
            harness.shutdown()
        }
    }

    @Test
    fun fullscreenPrimaryFailureBeforeThumbnailCompletesPreservesFailureState() = runComposeUiTest {
        mainClock.autoAdvance = false
        val item = firstValidGiphyItem(GiphyApi.defaultTrendingCatalog())
        val thumbBytes = giphyPayloadBytesForUrl(item.images.fixedWidth.url)
        val thumbStarted = CompletableDeferred<Unit>()
        val thumbGate = CompletableDeferred<Unit>()
        val thumbSettled = CompletableDeferred<Unit>()
        val client = createRouteGifClient { url ->
            when (url) {
                item.images.original.url -> null
                item.images.fixedWidth.url,
                item.images.fixedHeight.url -> {
                    thumbStarted.complete(Unit)
                    try {
                        thumbGate.await()
                    } finally {
                        thumbSettled.complete(Unit)
                    }
                    thumbBytes
                }
                else -> null
            }
        }
        val harness = createHarness(httpClient = client)
        var observedPainter: AnimatedImagePainter? = null
        try {
            setFullscreenContent(harness, item) { observedPainter = it }

            awaitManualClockReady {
                thumbStarted.isCompleted &&
                    nodesWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_FAILURE).isNotEmpty()
            }
            onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_FAILURE).assertIsDisplayed()

            thumbGate.complete(Unit)
            awaitManualClockReady { thumbSettled.isCompleted }
            repeat(POST_FAILURE_SETTLE_FRAMES) {
                mainClock.advanceTimeByFrame()
                waitForIdle()
            }

            onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_FAILURE).assertIsDisplayed()
            assertTrue(nodesWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_LOADING).isEmpty())
            assertTrue(nodesWithTag(KmpGiphyTestTags.FULLSCREEN_THUMBNAIL_PREVIEW).isEmpty())
            assertTrue(nodesWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_SUCCESS).isEmpty())
            assertNull(observedPainter)
        } finally {
            thumbGate.complete(Unit)
            harness.shutdown()
        }
    }

    @Test
    fun fullscreenDownsamplesLargeGifToTargetSizeWithoutExtraByteArrayRequest() = runComposeUiTest {
        mainClock.autoAdvance = false
        val largeItem = createLargeDownsampleTestItem()
        val largeOriginalBytes = buildLargeGifBytes()
        val thumbUrl = firstValidGiphyItem(GiphyApi.defaultTrendingCatalog()).images.fixedWidth.url
        val thumbBytes = giphyPayloadBytesForUrl(thumbUrl)
        var originalFetchCount = 0
        var thumbFetchCount = 0
        val client = createRouteGifClient { url ->
            when (url) {
                largeItem.images.original.url -> {
                    originalFetchCount++
                    largeOriginalBytes
                }
                largeItem.images.fixedWidth.url,
                largeItem.images.fixedHeight.url -> {
                    thumbFetchCount++
                    thumbBytes
                }
                else -> null
            }
        }
        val harness = createHarness(httpClient = client)
        var observedPainter: AnimatedImagePainter? = null
        try {
            setFullscreenContent(harness, largeItem) { observedPainter = it }

            awaitManualClockReady {
                observedPainter != null &&
                    nodesWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_SUCCESS).isNotEmpty()
            }
            val painter = assertNotNull(observedPainter)
            val expectedSize = Size(FULLSCREEN_TARGET_PX.toFloat(), FULLSCREEN_TARGET_PX.toFloat())
            assertEquals(expectedSize, painter.intrinsicSize)

            mainClock.advanceTimeByFrame()
            waitForIdle()
            mainClock.advanceTimeBy(SINGLE_FRAME_STEP_ADVANCE_MS)
            waitForIdle()
            assertEquals(1, painter.currentFrameIndex)
            assertEquals(expectedSize, painter.intrinsicSize)
            assertEquals(1, originalFetchCount)
            assertEquals(1, thumbFetchCount)
        } finally {
            harness.shutdown()
        }
    }

    @Test
    fun coreGifDecoderFromPlatformImagePreservesDownsampledDimensions() = runTest {
        val largeOriginalBytes = buildLargeGifBytes()
        val harness = createHarness()
        try {
            val config =
                RequestConfig.builder().override(FULLSCREEN_TARGET_PX, FULLSCREEN_TARGET_PX).build()
            val result =
                harness.core.execute(
                    ImageRequest(
                        model = largeOriginalBytes,
                        transcodeClass = PlatformImage::class,
                        config = config,
                    )
                )
            val success = assertIs<GlideResult.Success<PlatformImage>>(result)
            success.use {
                val image = it.value
                assertEquals(FULLSCREEN_TARGET_PX, image.width)
                assertEquals(FULLSCREEN_TARGET_PX, image.height)
                val decoder = assertNotNull(CoreGifDecoder.fromPlatformImage(image))
                try {
                    decoder.advance()
                    val frame0 = assertNotNull(decoder.getNextFrame())
                    assertEquals(FULLSCREEN_TARGET_PX, frame0.width)
                    assertEquals(FULLSCREEN_TARGET_PX, frame0.height)
                } finally {
                    decoder.clear()
                }
            }
        } finally {
            harness.shutdown()
        }
    }

    @Test
    fun fullscreenStaticSingleFrameImageRendersFallbackWithoutAnimatedPainter() = runComposeUiTest {
        val staticItem = createStaticSingleFrameTestItem()
        val singleFrameBytes = createSingleFrameGifBytes()
        val client = createRouteGifClient { url ->
            when (url) {
                staticItem.images.original.url,
                staticItem.images.fixedWidth.url,
                staticItem.images.fixedHeight.url -> singleFrameBytes
                else -> null
            }
        }
        val harness = createHarness(httpClient = client)
        var observedPainter: AnimatedImagePainter? = null
        try {
            setFullscreenContent(harness, staticItem) { observedPainter = it }

            awaitGiphyUiCondition(timeoutMillis = GIPHY_WAIT_TIMEOUT_MS) {
                nodesWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_SUCCESS).isNotEmpty()
            }
            onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_ANIMATED_IMAGE).assertIsDisplayed()
            onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_ANIMATION_STATUS)
                .assertIsDisplayed()
                .assertTextContains("Static | Source:", substring = true)
            onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_FRAME_INDICATOR)
                .assertIsDisplayed()
                .assertTextContains("Frame 1 / 1")
            assertTrue(nodesWithTag(KmpGiphyTestTags.FULLSCREEN_RESTART_BUTTON).isEmpty())
            assertNull(observedPainter)
        } finally {
            harness.shutdown()
        }
    }

    @Test
    fun fullscreenClearOnStopEnabledClearsAndReloadsAnimatedPlayer() = runComposeUiTest {
        mainClock.autoAdvance = false
        val harness = createHarness()
        val lifecycleDriver = GiphyLifecycleTestDriver()
        val item = firstValidGiphyItem(GiphyApi.defaultTrendingCatalog())
        var observedPainter: AnimatedImagePainter? = null
        try {
            setFullscreenContent(
                harness = harness,
                item = item,
                clearOnStopEnabled = true,
                lifecycleDriver = lifecycleDriver,
            ) {
                observedPainter = it
            }

            awaitManualClockReady {
                observedPainter?.isAnimationRunning == true &&
                    nodesWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_SUCCESS).isNotEmpty()
            }
            assertNotNull(displayedFullscreenImage())

            lifecycleDriver.stop()
            awaitManualClockReady {
                observedPainter == null &&
                    nodesWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_LOADING).isNotEmpty() &&
                    nodesWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_SUCCESS).isEmpty()
            }
            onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_LOADING).assertIsDisplayed()

            lifecycleDriver.start()
            awaitManualClockReady {
                observedPainter?.isAnimationRunning == true &&
                    nodesWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_SUCCESS).isNotEmpty()
            }
            assertFullscreenSuccessViewsDisplayed()
            assertNotNull(displayedFullscreenImage())
        } finally {
            lifecycleDriver.tearDown()
            harness.shutdown()
        }
    }

    @Test
    fun fullscreenClearOnStopDisabledRetainsAndPausesAnimatedPlayer() = runComposeUiTest {
        mainClock.autoAdvance = false
        val harness = createHarness()
        val lifecycleDriver = GiphyLifecycleTestDriver()
        val item = firstValidGiphyItem(GiphyApi.defaultTrendingCatalog())
        var observedPainter: AnimatedImagePainter? = null
        try {
            setFullscreenContent(
                harness = harness,
                item = item,
                clearOnStopEnabled = false,
                lifecycleDriver = lifecycleDriver,
            ) {
                observedPainter = it
            }

            awaitManualClockReady {
                observedPainter?.isAnimationRunning == true &&
                    nodesWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_SUCCESS).isNotEmpty()
            }
            val painterBeforeStop = assertNotNull(observedPainter)
            assertNotNull(displayedFullscreenImage())

            lifecycleDriver.stop()
            awaitManualClockReady {
                observedPainter?.isAnimationRunning == false &&
                    nodesWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_SUCCESS).isNotEmpty()
            }
            assertSame(painterBeforeStop, observedPainter)
            assertNotNull(displayedFullscreenImage())
            assertTrue(nodesWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_LOADING).isEmpty())
            onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_ANIMATION_STATUS)
                .assertTextContains("Paused", substring = true)

            val pausedFrameIndex = painterBeforeStop.currentFrameIndex
            mainClock.advanceTimeBy(PAUSED_IDLE_ADVANCE_MS)
            waitForIdle()
            assertEquals(pausedFrameIndex, painterBeforeStop.currentFrameIndex)

            lifecycleDriver.start()
            awaitManualClockReady { observedPainter?.isAnimationRunning == true }
            assertSame(painterBeforeStop, observedPainter)
            onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_ANIMATION_STATUS)
                .assertTextContains("Playing", substring = true)
            mainClock.advanceTimeBy(SINGLE_FRAME_STEP_ADVANCE_MS)
            waitForIdle()
            assertNotEquals(pausedFrameIndex, painterBeforeStop.currentFrameIndex)
        } finally {
            lifecycleDriver.tearDown()
            harness.shutdown()
        }
    }

    @Test
    fun fullscreenInitializesPlaybackPausedWhenHostStartsStopped() = runComposeUiTest {
        mainClock.autoAdvance = false
        val harness = createHarness()
        val lifecycleDriver = GiphyLifecycleTestDriver(initialStatus = GlideLifecycleStatus.STOPPED)
        val item = firstValidGiphyItem(GiphyApi.defaultTrendingCatalog())
        var observedPainter: AnimatedImagePainter? = null
        try {
            setFullscreenContent(
                harness = harness,
                item = item,
                clearOnStopEnabled = false,
                lifecycleDriver = lifecycleDriver,
            ) {
                observedPainter = it
            }

            awaitManualClockReady {
                observedPainter != null &&
                    nodesWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_SUCCESS).isNotEmpty()
            }
            val painter = assertNotNull(observedPainter)
            assertFalse(painter.isAnimationRunning)
            assertEquals(0, painter.currentFrameIndex)
            onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_ANIMATION_STATUS)
                .assertTextContains("Paused", substring = true)

            mainClock.advanceTimeBy(PAUSED_IDLE_ADVANCE_MS)
            waitForIdle()
            assertFalse(painter.isAnimationRunning)
            assertEquals(0, painter.currentFrameIndex)

            lifecycleDriver.start()
            awaitManualClockReady { painter.isAnimationRunning }
            onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_ANIMATION_STATUS)
                .assertTextContains("Playing", substring = true)
            mainClock.advanceTimeBy(SINGLE_FRAME_STEP_ADVANCE_MS)
            waitForIdle()
            assertTrue(painter.currentFrameIndex > 0)
        } finally {
            lifecycleDriver.tearDown()
            harness.shutdown()
        }
    }

    @Test
    fun fullscreenFiniteLoopCompletionShowsCompletedAndReplayRestartsPlayback() = runComposeUiTest {
        mainClock.autoAdvance = false
        val harness = createHarness()
        val lifecycleDriver = GiphyLifecycleTestDriver()
        val finiteItem = GiphyApi.defaultTrendingCatalog().first { it.id == FINITE_LOOP_ITEM_ID }
        var observedPainter: AnimatedImagePainter? = null
        try {
            setFullscreenContent(
                harness = harness,
                item = finiteItem,
                clearOnStopEnabled = false,
                lifecycleDriver = lifecycleDriver,
            ) {
                observedPainter = it
            }

            awaitManualClockReady {
                observedPainter?.isAnimationRunning == true &&
                    nodesWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_SUCCESS).isNotEmpty()
            }
            val painter = assertNotNull(observedPainter)
            advanceFiniteLoopToCompletion(painter)

            assertCompletedFiniteLoopState(painter)

            // Retaining while stopped/restarted must keep completed state rather than auto-playing.
            lifecycleDriver.stop()
            mainClock.advanceTimeByFrame()
            waitForIdle()
            lifecycleDriver.start()
            mainClock.advanceTimeByFrame()
            waitForIdle()
            assertCompletedFiniteLoopState(painter)

            // Tapping Replay resets loop/frame state and restarts animation cleanly.
            onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_PAUSE_RESUME_BUTTON).performClick()
            mainClock.advanceTimeByFrame()
            waitForIdle()
            assertReplayRestarted(painter)

            // Complete a second time and verify Restart button also recovers from completion.
            advanceFiniteLoopToCompletion(painter)
            assertCompletedFiniteLoopState(painter)
            onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_RESTART_BUTTON).performClick()
            mainClock.advanceTimeByFrame()
            waitForIdle()
            assertReplayRestarted(painter)
        } finally {
            lifecycleDriver.tearDown()
            harness.shutdown()
        }
    }

    private fun ComposeUiTest.displayedFullscreenImage(): PlatformImage? =
        nodesWithTag(KmpGiphyTestTags.FULLSCREEN_ANIMATED_IMAGE)
            .firstOrNull()
            ?.config
            ?.getOrNull(DisplayedImageKey)
            ?.value

    private fun ComposeUiTest.advanceFiniteLoopToCompletion(painter: AnimatedImagePainter) {
        var steps = 0
        while (
            (painter.isAnimationRunning || painter.completedLoops < FINITE_EXPECTED_LOOPS) &&
                steps < MAX_FINITE_CLOCK_STEPS
        ) {
            mainClock.advanceTimeBy(FINITE_CLOCK_STEP_MS)
            waitForIdle()
            steps++
        }
        assertFalse(painter.isAnimationRunning)
        assertEquals(FINITE_EXPECTED_LOOPS, painter.completedLoops)
    }

    private fun ComposeUiTest.assertCompletedFiniteLoopState(painter: AnimatedImagePainter) {
        assertFalse(painter.isAnimationRunning)
        onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_ANIMATION_STATUS)
            .assertTextContains("Completed", substring = true)
            .assertTextContains("Loops: $FINITE_EXPECTED_LOOPS", substring = true)
        onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_PAUSE_RESUME_BUTTON)
            .assertTextContains("Replay", substring = true)
        onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_RESTART_BUTTON).assertIsDisplayed()
    }

    private fun ComposeUiTest.assertReplayRestarted(painter: AnimatedImagePainter) {
        assertTrue(painter.isAnimationRunning)
        assertEquals(0, painter.currentFrameIndex)
        assertEquals(0, painter.completedLoops)
        onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_ANIMATION_STATUS)
            .assertTextContains("Playing", substring = true)
            .assertTextContains("Loops: 0", substring = true)
        onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_PAUSE_RESUME_BUTTON)
            .assertTextContains("Pause", substring = true)
        mainClock.advanceTimeBy(SINGLE_FRAME_STEP_ADVANCE_MS)
        waitForIdle()
        assertTrue(painter.currentFrameIndex > 0)
    }

    private fun createHarness(httpClient: HttpClient? = null): GiphyTestHarness =
        createGiphyTestHarness(
            createContext = ::createPlatformContext,
            cleanupContext = ::cleanupPlatformContext,
            httpClient = httpClient,
        )

    private fun buildLargeGifBytes(): ByteArray =
        GiphyGifBytes.buildAnimatedGif(
            width = LARGE_GIF_PX,
            height = LARGE_GIF_PX,
            palette = LARGE_GIF_PALETTE,
            disposalMethod = CoreGifFrame.DISPOSAL_NONE,
            netscapeLoopCount = CoreGifHeader.NETSCAPE_LOOP_COUNT_FOREVER,
            frameCount = TWO_FRAMES,
        )

    private fun createLargeDownsampleTestItem(): GiphyResult =
        GiphyResult(
            id = "large-downsample-gif",
            title = "Large Downsample GIF",
            tags = listOf("large", "downsample"),
            images =
                GiphyUrlSet(
                    original =
                        GiphyImage(
                            url = "${GiphyGifBytes.OFFLINE_HOST}/gifs/large/original.gif",
                            width = LARGE_GIF_PX,
                            height = LARGE_GIF_PX,
                        ),
                    fixedWidth =
                        GiphyImage(
                            url = "${GiphyGifBytes.OFFLINE_HOST}/gifs/large/fixed_width.gif",
                            width = THUMB_WIDE_PX,
                            height = THUMB_NARROW_PX,
                        ),
                    fixedHeight =
                        GiphyImage(
                            url = "${GiphyGifBytes.OFFLINE_HOST}/gifs/large/fixed_height.gif",
                            width = THUMB_NARROW_PX,
                            height = THUMB_WIDE_PX,
                        ),
                ),
        )

    private fun createStaticSingleFrameTestItem(): GiphyResult =
        GiphyResult(
            id = "static-single-frame-gif",
            title = "Static Single Frame",
            tags = listOf("static"),
            images =
                GiphyUrlSet(
                    original =
                        GiphyImage(
                            url = "${GiphyGifBytes.OFFLINE_HOST}/gifs/static/original.gif",
                            width = 2,
                            height = 2,
                        ),
                    fixedWidth =
                        GiphyImage(
                            url = "${GiphyGifBytes.OFFLINE_HOST}/gifs/static/fixed_width.gif",
                            width = 2,
                            height = 2,
                        ),
                    fixedHeight =
                        GiphyImage(
                            url = "${GiphyGifBytes.OFFLINE_HOST}/gifs/static/fixed_height.gif",
                            width = 2,
                            height = 2,
                        ),
                ),
        )

    @Suppress("MagicNumber")
    private fun createSingleFrameGifBytes(): ByteArray {
        val out = Buffer()
        out.writeUtf8("GIF89a")
        out.writeShortLe(2)
        out.writeShortLe(2)
        out.writeByte(0xA1)
        out.writeByte(0)
        out.writeByte(0)
        for (rgb in intArrayOf(0x000000, 0x38BDF8, 0xF43F5E, 0x000000)) {
            out.writeByte((rgb shr 16) and 0xFF)
            out.writeByte((rgb shr 8) and 0xFF)
            out.writeByte(rgb and 0xFF)
        }
        out.writeByte(0x21)
        out.writeByte(0xF9)
        out.writeByte(0x04)
        out.writeByte(0x00)
        out.writeShortLe(10)
        out.writeByte(0)
        out.writeByte(0)
        out.writeByte(0x2C)
        out.writeShortLe(0)
        out.writeShortLe(0)
        out.writeShortLe(2)
        out.writeShortLe(2)
        out.writeByte(0)
        out.writeByte(2)
        val codes = intArrayOf(4, 1, 1, 4, 1, 1, 5)
        var bitAcc = 0
        var bitCount = 0
        val encoded = Buffer()
        for (code in codes) {
            bitAcc = bitAcc or (code shl bitCount)
            bitCount += 3
            while (bitCount >= 8) {
                encoded.writeByte(bitAcc and 0xFF)
                bitAcc = bitAcc ushr 8
                bitCount -= 8
            }
        }
        if (bitCount > 0) {
            encoded.writeByte(bitAcc and 0xFF)
        }
        val payload = encoded.readByteArray()
        out.writeByte(payload.size)
        out.write(payload)
        out.writeByte(0)
        out.writeByte(0x3B)
        return out.readByteArray()
    }

    private companion object {
        private const val SINGLE_FRAME_STEP_ADVANCE_MS = 150L
        private const val POST_FAILURE_SETTLE_FRAMES = 5
        private const val PAUSED_IDLE_ADVANCE_MS = 500L
        private const val FINITE_LOOP_ITEM_ID = "amber-orbit"
        private const val FINITE_EXPECTED_LOOPS = 2
        private const val FINITE_CLOCK_STEP_MS = 120L
        private const val MAX_FINITE_CLOCK_STEPS = 20
        private const val FULLSCREEN_TARGET_PX = 360
        private const val LARGE_GIF_PX = 720
        private const val THUMB_WIDE_PX = 180
        private const val THUMB_NARROW_PX = 135
        private const val TWO_FRAMES = 2
        private val LARGE_GIF_PALETTE =
            intArrayOf(
                0xFF0F172A.toInt(),
                0xFF38BDF8.toInt(),
                0xFFF43F5E.toInt(),
                0xFF22C55E.toInt(),
            )
    }
}
