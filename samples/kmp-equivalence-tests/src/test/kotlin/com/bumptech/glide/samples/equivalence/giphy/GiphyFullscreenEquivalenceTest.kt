@file:OptIn(ExperimentalTestApi::class)

package com.bumptech.glide.samples.equivalence.giphy

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Animatable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.Glide
import com.bumptech.glide.compose.DisplayedImageKey
import com.bumptech.glide.core.AndroidPlatformImage
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.gifdecoder.CoreGifFrame
import com.bumptech.glide.core.gifdecoder.CoreGifHeader
import com.bumptech.glide.core.gifdecoder.toAndroidBitmap
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.load.resource.gif.GifDrawable
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import com.bumptech.glide.samples.equivalence.EquivalenceColors
import com.bumptech.glide.samples.equivalence.EquivalenceGlide
import com.bumptech.glide.samples.equivalence.EquivalencePixels
import com.bumptech.glide.samples.equivalence.EquivalencePixels.renderToBitmap
import com.bumptech.glide.samples.equivalence.EquivalencePixels.toPixelBuffer
import com.bumptech.glide.samples.equivalence.HttpFixtureResponse
import com.bumptech.glide.samples.equivalence.PixelBuffer
import com.bumptech.glide.samples.giphy.Api
import com.bumptech.glide.samples.kmpgiphy.KmpGiphyApp
import com.bumptech.glide.samples.kmpgiphy.KmpGiphyTestTags
import com.bumptech.glide.samples.kmpgiphy.data.GiphyApi
import com.bumptech.glide.samples.kmpgiphy.data.GiphyGifBytes
import com.bumptech.glide.samples.kmpgiphy.data.GiphyImage
import com.bumptech.glide.samples.kmpgiphy.data.GiphyRequestTracker
import com.bumptech.glide.samples.kmpgiphy.data.GiphyResult
import com.bumptech.glide.samples.kmpgiphy.data.GiphyUrlSet
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Side-by-side Robolectric equivalence tests for issue #146 comparing legacy `FullscreenActivity`
 * behavior against KMP `KmpGiphyApp` / `FullscreenGifPlayer` for progressive `.thumbnail(...)`
 * loading, single-pass downsampled decoding (`360x360`), target-size pixel parity,
 * `clearOnStopEnabled` lifecycle handling, pause/resume/restart controls, and error states.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [TEST_SDK], qualifiers = "w400dp-h720dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GiphyFullscreenEquivalenceTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @AfterTest
    fun tearDown() {
        EquivalenceGlide.tearDownLegacyGlide(context)
    }

    @Test
    fun progressiveThumbnail_matchesFullscreenActivityStaticPreviewThenAnimatedGif() =
        runComposeUiTest {
            mainClock.autoAdvance = false
            val fixture =
                FullscreenTestFixtures.createFixture(
                    id = "prog-gif",
                    originalSize = FULLSCREEN_PX,
                    thumbPalette = THUMB_CYAN_PALETTE,
                    originalPalette = PRIMARY_GREEN_RED_BLUE_PALETTE,
                )
            val legacyResult = LegacyFullscreenRunner.verifyGatedProgressive(context, fixture)
            KmpFullscreenRunner.verifyGatedProgressive(
                test = this,
                context = context,
                fixture = fixture,
                expectedThumbColor = legacyResult.thumbnailColor,
            )
        }

    @Test
    fun singlePassDownsampledFullscreen_matchesLegacy360x360DimensionsAndFramesWithoutPreProbe() =
        runComposeUiTest {
            mainClock.autoAdvance = false
            val largeFixture =
                FullscreenTestFixtures.createFixture(
                    id = "large-720-gif",
                    originalSize = LARGE_SOURCE_PX,
                    thumbPalette = THUMB_CYAN_PALETTE,
                    originalPalette = PRIMARY_BLUE_RED_YELLOW_PALETTE,
                )
            val legacyFrames =
                LegacyFullscreenRunner.captureDownsampledFrames(context, largeFixture)
            assertEquals(EXPECTED_FRAME_COUNT, legacyFrames.size)
            for (frame in legacyFrames) {
                assertEquals(FULLSCREEN_PX, frame.width)
                assertEquals(FULLSCREEN_PX, frame.height)
            }

            KmpFullscreenRunner.verifyCoreDownsampledParity(context, largeFixture, legacyFrames)
            KmpFullscreenRunner.verifyUiSinglePassFrames(this, context, largeFixture, legacyFrames)
        }

    @Test
    fun fullscreenPauseResumeAndRestart_matchLegacyGifDrawableAndResetToFrameZero() =
        runComposeUiTest {
            mainClock.autoAdvance = false
            val fixture =
                FullscreenTestFixtures.createFixture(
                    id = "controls-gif",
                    originalSize = FULLSCREEN_PX,
                    thumbPalette = THUMB_CYAN_PALETTE,
                    originalPalette = PRIMARY_GREEN_RED_BLUE_PALETTE,
                )
            val legacyFrame0 = LegacyFullscreenRunner.verifyPauseResumeRestart(context, fixture)
            KmpFullscreenRunner.verifyPauseResumeRestart(this, context, fixture, legacyFrame0)
        }

    @Test
    fun fullscreenClearOnStopEnabledAndDisabled_matchLegacyLifecycleBehavior() = runComposeUiTest {
        mainClock.autoAdvance = false
        val neon = GiphyApi.defaultTrendingCatalog().first { it.id == "neon-pulse" }
        val neonBytes =
            assertNotNull(GiphyGifBytes.payloadForUrlPath("/gifs/neon-pulse/original.gif")).first

        LegacyFullscreenRunner.verifyStopStartRetention(context, neonBytes)
        KmpFullscreenRunner.verifyClearOnStop(this, context, neon)
    }

    @Test
    fun fullscreenBrokenAndHttpErrorGifs_failCleanlyMatchingLegacy() = runComposeUiTest {
        val catalog = GiphyApi.defaultTrendingCatalog()
        val broken = catalog.first { it.id == GiphyApi.BROKEN_GIF_ID }
        val httpError = catalog.first { it.id == GiphyApi.HTTP_ERROR_GIF_ID }

        LegacyFullscreenRunner.verifyFailures(context, broken, httpError)
        KmpFullscreenRunner.verifyFailures(this, context, catalog, broken, httpError)
    }

    @Test
    fun fullscreenPrimaryFailureBeforeThumb_staysFailedMatchingLegacy() = runComposeUiTest {
        mainClock.autoAdvance = false
        val fixture =
            FullscreenTestFixtures.createFixture(
                id = "primary-fail-thumb-gated",
                originalSize = FULLSCREEN_PX,
                thumbPalette = THUMB_CYAN_PALETTE,
                originalPalette = PRIMARY_GREEN_RED_BLUE_PALETTE,
            )
        LegacyFullscreenRunner.verifyPrimaryFailureBeforeThumb(context, fixture)
        KmpFullscreenRunner.verifyPrimaryFailureBeforeThumb(this, context, fixture)
    }

    @Test
    fun missingOriginalFullscreen_fallsBackToFixedWidthThenFixedHeightMatchingLegacy() {
        val fwFallbackFixture =
            FullscreenTestFixtures.createMissingOriginalFallbackFixture(
                id = "fallback-fw-gif",
                fixedWidthPalette = PRIMARY_GREEN_RED_BLUE_PALETTE,
                fixedHeightPalette = THUMB_CYAN_PALETTE,
            )
        verifyMissingOriginalFallbackParity(
            fixture = fwFallbackFixture,
            expectedUrlSelector = { it.images.fixedWidth.url },
            expectedCenterColor = EquivalenceColors.GREEN,
            labelPrefix = "fixedWidth fallback",
        )

        val fhFallbackFixture = fwFallbackFixture.withoutFixedWidth("fallback-fh-gif")
        verifyMissingOriginalFallbackParity(
            fixture = fhFallbackFixture,
            expectedUrlSelector = { it.images.fixedHeight.url },
            expectedCenterColor = EquivalenceColors.CYAN,
            labelPrefix = "fixedHeight fallback",
        )

        val allEmptyItem = FullscreenTestFixtures.createAllEmptyItem("all-empty-fallback-gif")
        assertNull(
            LegacyApiFallbackBridge.getOriginalOrFallbackUrl(toLegacyGifResult(allEmptyItem))
        )
        assertNull(GiphyApi.getOriginalOrFallbackUrl(allEmptyItem))
        runComposeUiTest {
            mainClock.autoAdvance = false
            KmpFullscreenRunner.verifyAllEmptyUrlsFailure(this, context, allEmptyItem)
        }
    }

    private fun verifyMissingOriginalFallbackParity(
        fixture: FullscreenGifFixture,
        expectedUrlSelector: (GiphyResult) -> String,
        expectedCenterColor: Int,
        labelPrefix: String,
    ) {
        val legacyFrame0 =
            LegacyFullscreenRunner.verifyMissingOriginalFallback(
                context = context,
                fixture = fixture,
                expectedResolvedUrlSelector = expectedUrlSelector,
                expectedCenterColor = expectedCenterColor,
                label = "Legacy $labelPrefix frame 0",
            )
        runComposeUiTest {
            mainClock.autoAdvance = false
            KmpFullscreenRunner.verifyMissingOriginalFallback(
                test = this,
                context = context,
                fixture = fixture,
                expectedUrl = expectedUrlSelector(fixture.item),
                expectedLegacyFrame0 = legacyFrame0,
                label = "KMP $labelPrefix frame 0",
            )
        }
    }

    private companion object {
        private const val FULLSCREEN_PX = 360
        private const val LARGE_SOURCE_PX = 720
        private const val EXPECTED_FRAME_COUNT = 3

        private val THUMB_CYAN_PALETTE =
            intArrayOf(
                EquivalenceColors.BLACK,
                EquivalenceColors.CYAN,
                EquivalenceColors.YELLOW,
                EquivalenceColors.MAGENTA,
            )

        private val PRIMARY_GREEN_RED_BLUE_PALETTE =
            intArrayOf(
                EquivalenceColors.BLACK,
                EquivalenceColors.GREEN,
                EquivalenceColors.RED,
                EquivalenceColors.BLUE,
            )

        private val PRIMARY_BLUE_RED_YELLOW_PALETTE =
            intArrayOf(
                EquivalenceColors.BLACK,
                EquivalenceColors.BLUE,
                EquivalenceColors.RED,
                EquivalenceColors.YELLOW,
            )
    }
}

private const val TEST_SDK = 34
private const val FULLSCREEN_TARGET_SIZE_PX = 360
private const val HOST_WIDTH_DP = 400
private const val HOST_HEIGHT_DP = 720
private const val THUMB_DEFAULT_W = 180
private const val THUMB_DEFAULT_H = 135
private const val FRAME_STEP_COUNT = 3
private const val FRAME_DELAY_CS = 12
private const val FRAME_DELAY_MS = 120L
private const val PAUSE_PUMP_STEPS = 5
private const val PAUSED_FREEZE_MS = 1_000L
private const val CROSSFADE_SETTLE_MS = 250L
private const val CLOCK_STEP_MS = 40L
private const val MAX_FRAME_WAIT_STEPS = 80
private const val FITTED_PIXEL_TOLERANCE = 6
private const val NORM_CENTER = 0.50f
private const val NORM_Q1 = 0.25f
private const val NORM_Q3 = 0.75f
private const val HALF_DIVISOR = 2f
private const val HTTP_OK = 200
private const val HTTP_ERROR = 500
private const val HTTP_NOT_FOUND = 404

private val QUADRANT_SAMPLE_POINTS =
    listOf(NORM_Q1 to NORM_Q1, NORM_Q3 to NORM_Q1, NORM_Q1 to NORM_Q3, NORM_Q3 to NORM_Q3)

private data class LegacyProgressiveResult(val thumbnailColor: Int, val frame0: PixelBuffer)

private class FullscreenGifFixture(
    val item: GiphyResult,
    val thumbBytes: ByteArray,
    val originalBytes: ByteArray,
    val thumbWidth: Int,
    val thumbHeight: Int,
    val originalSize: Int,
    val fixedWidthBytes: ByteArray = thumbBytes,
    val fixedHeightBytes: ByteArray = thumbBytes,
) {
    fun routes(): Map<String, HttpFixtureResponse> = buildMap {
        if (item.images.original.url.isNotEmpty()) {
            put(item.images.original.url, HttpFixtureResponse(originalBytes, "image/gif"))
        }
        if (item.images.fixedWidth.url.isNotEmpty()) {
            put(item.images.fixedWidth.url, HttpFixtureResponse(fixedWidthBytes, "image/gif"))
        }
        if (item.images.fixedHeight.url.isNotEmpty()) {
            put(item.images.fixedHeight.url, HttpFixtureResponse(fixedHeightBytes, "image/gif"))
        }
    }

    fun withBaseUrl(baseUrl: String): GiphyResult =
        GiphyResult(
            id = item.id,
            title = item.title,
            tags = item.tags,
            images =
                GiphyUrlSet(
                    original =
                        item.images.original.copy(
                            url =
                                if (item.images.original.url.isEmpty()) {
                                    ""
                                } else {
                                    "$baseUrl/gifs/${item.id}/original.gif"
                                }
                        ),
                    fixedWidth =
                        item.images.fixedWidth.copy(
                            url =
                                if (item.images.fixedWidth.url.isEmpty()) {
                                    ""
                                } else {
                                    "$baseUrl/gifs/${item.id}/fixed_width.gif"
                                }
                        ),
                    fixedHeight =
                        item.images.fixedHeight.copy(
                            url =
                                if (item.images.fixedHeight.url.isEmpty()) {
                                    ""
                                } else {
                                    "$baseUrl/gifs/${item.id}/fixed_height.gif"
                                }
                        ),
                ),
        )

    fun withoutFixedWidth(newId: String): FullscreenGifFixture =
        FullscreenGifFixture(
            item =
                GiphyResult(
                    id = newId,
                    title = item.title,
                    tags = item.tags,
                    images = item.images.copy(fixedWidth = item.images.fixedWidth.copy(url = "")),
                ),
            thumbBytes = thumbBytes,
            originalBytes = originalBytes,
            thumbWidth = thumbWidth,
            thumbHeight = thumbHeight,
            originalSize = originalSize,
            fixedWidthBytes = fixedWidthBytes,
            fixedHeightBytes = fixedHeightBytes,
        )
}

private const val FALLBACK_FW_W = 240
private const val FALLBACK_FW_H = 180
private const val FALLBACK_FH_W = 200
private const val FALLBACK_FH_H = 260

private object FullscreenTestFixtures {
    fun createFixture(
        id: String,
        originalSize: Int,
        thumbPalette: IntArray,
        originalPalette: IntArray,
    ): FullscreenGifFixture {
        val thumbBytes =
            GiphyGifBytes.buildAnimatedGif(
                width = THUMB_DEFAULT_W,
                height = THUMB_DEFAULT_H,
                palette = thumbPalette,
                disposalMethod = CoreGifFrame.DISPOSAL_NONE,
                netscapeLoopCount = CoreGifHeader.NETSCAPE_LOOP_COUNT_FOREVER,
                frameCount = FRAME_STEP_COUNT,
                frameDelayHundredths = FRAME_DELAY_CS,
            )
        val originalBytes =
            GiphyGifBytes.buildAnimatedGif(
                width = originalSize,
                height = originalSize,
                palette = originalPalette,
                disposalMethod = CoreGifFrame.DISPOSAL_NONE,
                netscapeLoopCount = CoreGifHeader.NETSCAPE_LOOP_COUNT_FOREVER,
                frameCount = FRAME_STEP_COUNT,
                frameDelayHundredths = FRAME_DELAY_CS,
            )
        val item =
            GiphyResult(
                id = id,
                title = "Fullscreen $id",
                tags = listOf("fullscreen", "equivalence"),
                images =
                    GiphyUrlSet(
                        original =
                            GiphyImage(
                                url = "${GiphyGifBytes.OFFLINE_HOST}/gifs/$id/original.gif",
                                width = originalSize,
                                height = originalSize,
                            ),
                        fixedWidth =
                            GiphyImage(
                                url = "${GiphyGifBytes.OFFLINE_HOST}/gifs/$id/fixed_width.gif",
                                width = THUMB_DEFAULT_W,
                                height = THUMB_DEFAULT_H,
                            ),
                        fixedHeight =
                            GiphyImage(
                                url = "${GiphyGifBytes.OFFLINE_HOST}/gifs/$id/fixed_height.gif",
                                width = THUMB_DEFAULT_H,
                                height = THUMB_DEFAULT_W,
                            ),
                    ),
            )
        return FullscreenGifFixture(
            item = item,
            thumbBytes = thumbBytes,
            originalBytes = originalBytes,
            thumbWidth = THUMB_DEFAULT_W,
            thumbHeight = THUMB_DEFAULT_H,
            originalSize = originalSize,
        )
    }

    fun createMissingOriginalFallbackFixture(
        id: String,
        fixedWidthPalette: IntArray,
        fixedHeightPalette: IntArray,
    ): FullscreenGifFixture {
        val fixedWidthBytes =
            GiphyGifBytes.buildAnimatedGif(
                width = FALLBACK_FW_W,
                height = FALLBACK_FW_H,
                palette = fixedWidthPalette,
                disposalMethod = CoreGifFrame.DISPOSAL_NONE,
                netscapeLoopCount = CoreGifHeader.NETSCAPE_LOOP_COUNT_FOREVER,
                frameCount = FRAME_STEP_COUNT,
                frameDelayHundredths = FRAME_DELAY_CS,
            )
        val fixedHeightBytes =
            GiphyGifBytes.buildAnimatedGif(
                width = FALLBACK_FH_W,
                height = FALLBACK_FH_H,
                palette = fixedHeightPalette,
                disposalMethod = CoreGifFrame.DISPOSAL_NONE,
                netscapeLoopCount = CoreGifHeader.NETSCAPE_LOOP_COUNT_FOREVER,
                frameCount = FRAME_STEP_COUNT,
                frameDelayHundredths = FRAME_DELAY_CS,
            )
        val item =
            GiphyResult(
                id = id,
                title = "Fallback $id",
                tags = listOf("fullscreen", "fallback", "equivalence"),
                images =
                    GiphyUrlSet(
                        original = GiphyImage(url = "", width = 0, height = 0),
                        fixedWidth =
                            GiphyImage(
                                url = "${GiphyGifBytes.OFFLINE_HOST}/gifs/$id/fixed_width.gif",
                                width = FALLBACK_FW_W,
                                height = FALLBACK_FW_H,
                            ),
                        fixedHeight =
                            GiphyImage(
                                url = "${GiphyGifBytes.OFFLINE_HOST}/gifs/$id/fixed_height.gif",
                                width = FALLBACK_FH_W,
                                height = FALLBACK_FH_H,
                            ),
                    ),
            )
        return FullscreenGifFixture(
            item = item,
            thumbBytes = fixedHeightBytes,
            originalBytes = fixedWidthBytes,
            fixedWidthBytes = fixedWidthBytes,
            fixedHeightBytes = fixedHeightBytes,
            thumbWidth = FALLBACK_FH_W,
            thumbHeight = FALLBACK_FH_H,
            originalSize = FULLSCREEN_TARGET_SIZE_PX,
        )
    }

    fun createAllEmptyItem(id: String): GiphyResult =
        GiphyResult(
            id = id,
            title = "All Empty Fallback",
            tags = listOf("empty"),
            images =
                GiphyUrlSet(
                    original = GiphyImage("", 0, 0),
                    fixedWidth = GiphyImage("", 0, 0),
                    fixedHeight = GiphyImage("", 0, 0),
                ),
        )
}

private object LegacyFullscreenRunner {
    fun verifyGatedProgressive(
        context: Context,
        fixture: FullscreenGifFixture,
    ): LegacyProgressiveResult {
        val thumbGate = CountDownLatch(1)
        val originalGate = CountDownLatch(1)
        val server = LegacyFullscreenServer.start(fixture, thumbGate, originalGate)
        createLegacyGiphyGlide(context)
        val (activity, imageView) = createAttachedImageView(FULLSCREEN_TARGET_SIZE_PX)
        val hostedItem = fixture.withBaseUrl(server.baseUrl)
        val legacyItem = toLegacyGifResult(hostedItem)
        val activeGif = AtomicReference<GifDrawable?>(null)
        try {
            val thumbRequest = Glide.with(activity).load(legacyItem).decode(Bitmap::class.java)
            Glide.with(activity)
                .load(hostedItem.images.original.url)
                .thumbnail(thumbRequest)
                .listener(createFullscreenListener(activeGif))
                .into(imageView)

            EquivalenceGlide.drainMainLooper()
            assertNull(imageView.drawable)
            assertNull(activeGif.get())

            thumbGate.countDown()
            awaitWallCondition(failureMessage = "Legacy thumbnail did not resolve while gated") {
                imageView.drawable is BitmapDrawable
            }
            val thumbDrawable = assertIs<BitmapDrawable>(imageView.drawable)
            assertFalse(thumbDrawable is Animatable)
            assertNull(activeGif.get())
            val thumbColor =
                EquivalencePixels.sampleNormalized(
                    thumbDrawable.bitmap.toPixelBuffer(),
                    NORM_CENTER,
                    NORM_CENTER,
                )
            EquivalencePixels.assertColorNear(
                expectedArgb = EquivalenceColors.CYAN,
                actualArgb = thumbColor,
                tolerance = FITTED_PIXEL_TOLERANCE,
                label = "Legacy progressive thumbnail",
            )

            originalGate.countDown()
            awaitWallCondition(failureMessage = "Legacy primary GifDrawable did not resolve") {
                imageView.drawable is GifDrawable && activeGif.get() != null
            }
            val gifDrawable = assertIs<GifDrawable>(imageView.drawable)
            val frame0 = gifDrawable.firstFrame.copy(Bitmap.Config.ARGB_8888, false).toPixelBuffer()
            EquivalencePixels.assertColorNear(
                expectedArgb = EquivalenceColors.GREEN,
                actualArgb = EquivalencePixels.sampleNormalized(frame0, NORM_CENTER, NORM_CENTER),
                tolerance = FITTED_PIXEL_TOLERANCE,
                label = "Legacy primary frame 0",
            )
            return LegacyProgressiveResult(thumbnailColor = thumbColor, frame0 = frame0)
        } finally {
            thumbGate.countDown()
            originalGate.countDown()
            activity.finish()
            server.close()
        }
    }

    fun captureDownsampledFrames(
        context: Context,
        fixture: FullscreenGifFixture,
    ): List<PixelBuffer> {
        val server = LegacyFullscreenServer.start(fixture)
        createLegacyGiphyGlide(context)
        val (activity, imageView) = createAttachedImageView(FULLSCREEN_TARGET_SIZE_PX)
        val hostedItem = fixture.withBaseUrl(server.baseUrl)
        val legacyItem = toLegacyGifResult(hostedItem)
        try {
            val thumbRequest = Glide.with(activity).load(legacyItem).decode(Bitmap::class.java)
            Glide.with(activity)
                .load(hostedItem.images.original.url)
                .thumbnail(thumbRequest)
                .into(imageView)
            awaitWallCondition(failureMessage = "Legacy downsampled GifDrawable timed out") {
                imageView.drawable is GifDrawable
            }
            val gifDrawable = assertIs<GifDrawable>(imageView.drawable)
            assertEquals(FULLSCREEN_TARGET_SIZE_PX, gifDrawable.intrinsicWidth)
            assertEquals(FULLSCREEN_TARGET_SIZE_PX, gifDrawable.intrinsicHeight)
            gifDrawable.setVisible(true, true)

            val frames = ArrayList<PixelBuffer>(FRAME_STEP_COUNT)
            frames.add(gifDrawable.firstFrame.copy(Bitmap.Config.ARGB_8888, false).toPixelBuffer())
            for (expectedIdx in 1 until FRAME_STEP_COUNT) {
                advanceLegacyAnimation(frameDelayMs = FRAME_DELAY_MS) {
                    gifDrawable.frameIndex == expectedIdx
                }
                frames.add(
                    gifDrawable
                        .renderToBitmap(FULLSCREEN_TARGET_SIZE_PX, FULLSCREEN_TARGET_SIZE_PX)
                        .toPixelBuffer()
                )
            }
            return frames
        } finally {
            activity.finish()
            server.close()
        }
    }

    fun verifyPauseResumeRestart(context: Context, fixture: FullscreenGifFixture): PixelBuffer {
        val server = LegacyFullscreenServer.start(fixture)
        createLegacyGiphyGlide(context)
        val (activity, imageView) = createAttachedImageView(FULLSCREEN_TARGET_SIZE_PX)
        val hostedItem = fixture.withBaseUrl(server.baseUrl)
        try {
            Glide.with(activity).load(hostedItem.images.original.url).into(imageView)
            awaitWallCondition(failureMessage = "Legacy GifDrawable for controls timed out") {
                imageView.drawable is GifDrawable
            }
            val gifDrawable = assertIs<GifDrawable>(imageView.drawable)
            gifDrawable.setVisible(true, true)
            val frame0 = gifDrawable.firstFrame.copy(Bitmap.Config.ARGB_8888, false).toPixelBuffer()

            advanceLegacyAnimation(frameDelayMs = FRAME_DELAY_MS) { gifDrawable.frameIndex > 0 }
            gifDrawable.stop()
            assertFalse(gifDrawable.isRunning)
            val pausedIndex = gifDrawable.frameIndex
            pumpLegacyLooperSteps(steps = PAUSE_PUMP_STEPS, stepMs = FRAME_DELAY_MS)
            assertEquals(pausedIndex, gifDrawable.frameIndex)

            gifDrawable.start()
            assertTrue(gifDrawable.isRunning)
            advanceLegacyAnimation(frameDelayMs = FRAME_DELAY_MS) {
                gifDrawable.frameIndex != pausedIndex
            }

            gifDrawable.stop()
            gifDrawable.startFromFirstFrame()
            advanceLegacyAnimation(frameDelayMs = FRAME_DELAY_MS) { gifDrawable.frameIndex == 0 }
            EquivalencePixels.assertBitmapParity(
                expected = frame0,
                actual =
                    gifDrawable
                        .renderToBitmap(FULLSCREEN_TARGET_SIZE_PX, FULLSCREEN_TARGET_SIZE_PX)
                        .toPixelBuffer(),
                maxChannelDiff = FITTED_PIXEL_TOLERANCE,
                label = "Legacy startFromFirstFrame matches frame 0",
            )
            return frame0
        } finally {
            activity.finish()
            server.close()
        }
    }

    fun verifyStopStartRetention(context: Context, neonBytes: ByteArray) {
        EquivalenceGlide.initLegacyGlide(context)
        val (activity, imageView) = createAttachedImageView(FULLSCREEN_TARGET_SIZE_PX)
        try {
            val requestManager = Glide.with(activity)
            requestManager
                .load(neonBytes)
                .override(FULLSCREEN_TARGET_SIZE_PX, FULLSCREEN_TARGET_SIZE_PX)
                .into(imageView)
            awaitWallCondition(failureMessage = "Legacy neon GifDrawable timed out") {
                imageView.drawable is GifDrawable
            }
            val gifDrawable = assertIs<GifDrawable>(imageView.drawable)
            gifDrawable.setVisible(true, true)
            assertTrue(gifDrawable.isRunning)

            requestManager.onStop()
            assertFalse(gifDrawable.isRunning)
            assertIs<GifDrawable>(imageView.drawable)

            requestManager.onStart()
            assertTrue(gifDrawable.isRunning)
        } finally {
            activity.finish()
        }
    }

    fun verifyFailures(context: Context, broken: GiphyResult, httpError: GiphyResult) {
        val servedCodes = Collections.synchronizedList(mutableListOf<Pair<String, Int>>())
        val server = LegacyErrorServer.start(GiphyGifBytes.corruptGifBytes, servedCodes)
        EquivalenceGlide.initLegacyGlide(context)
        val (activity, imageView) = createAttachedImageView(FULLSCREEN_TARGET_SIZE_PX)
        try {
            assertLegacyLoadFails(
                activity,
                imageView,
                server.url("/gifs/${broken.id}/original.gif").toString(),
            )
            assertLegacyLoadFails(
                activity,
                imageView,
                server.url("/gifs/${httpError.id}/original.gif").toString(),
            )
            assertTrue(
                servedCodes.any { (path, code) ->
                    path.contains(GiphyApi.HTTP_ERROR_GIF_ID) && code == HTTP_ERROR
                },
                "Expected legacy error server to return HTTP $HTTP_ERROR, got $servedCodes",
            )
        } finally {
            activity.finish()
            server.shutdown()
        }
    }

    fun verifyPrimaryFailureBeforeThumb(context: Context, fixture: FullscreenGifFixture) {
        val thumbGate = CountDownLatch(1)
        val server =
            LegacyFullscreenServer.start(
                fixture = fixture,
                thumbGate = thumbGate,
                originalStatus = HTTP_ERROR,
            )
        createLegacyGiphyGlide(context)
        val (activity, imageView) = createAttachedImageView(FULLSCREEN_TARGET_SIZE_PX)
        val hostedItem = fixture.withBaseUrl(server.baseUrl)
        val legacyItem = toLegacyGifResult(hostedItem)
        val failed = AtomicBoolean(false)
        try {
            val thumbRequest = Glide.with(activity).load(legacyItem).decode(Bitmap::class.java)
            Glide.with(activity)
                .load(hostedItem.images.original.url)
                .thumbnail(thumbRequest)
                .listener(
                    object : RequestListener<Drawable> {
                        override fun onLoadFailed(
                            e: GlideException?,
                            model: Any?,
                            target: Target<Drawable>,
                            isFirstResource: Boolean,
                        ): Boolean {
                            failed.set(true)
                            return false
                        }

                        override fun onResourceReady(
                            resource: Drawable,
                            model: Any,
                            target: Target<Drawable>,
                            dataSource: DataSource,
                            isFirstResource: Boolean,
                        ): Boolean = false
                    }
                )
                .into(imageView)
            awaitWallCondition(failureMessage = "Legacy failure did not fire while thumb gated") {
                failed.get()
            }
        } finally {
            thumbGate.countDown()
            activity.finish()
            server.close()
        }
    }

    fun verifyMissingOriginalFallback(
        context: Context,
        fixture: FullscreenGifFixture,
        expectedResolvedUrlSelector: (GiphyResult) -> String,
        expectedCenterColor: Int,
        label: String,
    ): PixelBuffer {
        val server = LegacyFullscreenServer.start(fixture)
        createLegacyGiphyGlide(context)
        val (activity, imageView) = createAttachedImageView(FULLSCREEN_TARGET_SIZE_PX)
        val hostedItem = fixture.withBaseUrl(server.baseUrl)
        val legacyItem = toLegacyGifResult(hostedItem)
        val expectedUrl = expectedResolvedUrlSelector(hostedItem)
        val resolvedLegacyUrl = LegacyApiFallbackBridge.getOriginalOrFallbackUrl(legacyItem)
        val resolvedKmpUrl = GiphyApi.getOriginalOrFallbackUrl(hostedItem)
        assertEquals(expectedUrl, resolvedLegacyUrl)
        assertEquals(expectedUrl, resolvedKmpUrl)
        try {
            val thumbRequest = Glide.with(activity).load(legacyItem).decode(Bitmap::class.java)
            Glide.with(activity).load(resolvedLegacyUrl).thumbnail(thumbRequest).into(imageView)
            awaitWallCondition(failureMessage = "Legacy fallback GifDrawable timed out") {
                imageView.drawable is GifDrawable
            }
            val gifDrawable = assertIs<GifDrawable>(imageView.drawable)
            val frame0 = gifDrawable.firstFrame.copy(Bitmap.Config.ARGB_8888, false).toPixelBuffer()
            EquivalencePixels.assertColorNear(
                expectedArgb = expectedCenterColor,
                actualArgb = EquivalencePixels.sampleNormalized(frame0, NORM_CENTER, NORM_CENTER),
                tolerance = FITTED_PIXEL_TOLERANCE,
                label = label,
            )
            return frame0
        } finally {
            activity.finish()
            server.close()
        }
    }

    private fun createFullscreenListener(
        activeGif: AtomicReference<GifDrawable?>
    ): RequestListener<Drawable> =
        object : RequestListener<Drawable> {
            override fun onLoadFailed(
                e: GlideException?,
                model: Any?,
                target: Target<Drawable>,
                isFirstResource: Boolean,
            ): Boolean = false

            override fun onResourceReady(
                resource: Drawable,
                model: Any,
                target: Target<Drawable>,
                dataSource: DataSource,
                isFirstResource: Boolean,
            ): Boolean {
                activeGif.set(resource as? GifDrawable)
                return false
            }
        }

    private fun assertLegacyLoadFails(
        activity: FragmentActivity,
        imageView: android.widget.ImageView,
        url: String,
    ) {
        val failed = AtomicBoolean(false)
        Glide.with(activity)
            .load(url)
            .listener(
                object : RequestListener<Drawable> {
                    override fun onLoadFailed(
                        e: GlideException?,
                        model: Any?,
                        target: Target<Drawable>,
                        isFirstResource: Boolean,
                    ): Boolean {
                        failed.set(true)
                        return false
                    }

                    override fun onResourceReady(
                        resource: Drawable,
                        model: Any,
                        target: Target<Drawable>,
                        dataSource: DataSource,
                        isFirstResource: Boolean,
                    ): Boolean = false
                }
            )
            .into(imageView)
        awaitWallCondition(failureMessage = "Legacy failure did not fire for $url") { failed.get() }
    }
}

private object KmpFullscreenRunner {
    suspend fun verifyGatedProgressive(
        test: ComposeUiTest,
        context: Context,
        fixture: FullscreenGifFixture,
        expectedThumbColor: Int,
    ) =
        with(test) {
            val tracker = GiphyRequestTracker()
            val controller = GatedKmpController(fixture, tracker)
            val harness = createKmpGiphyHarness(context, controller.createHttpClient(), tracker)
            try {
                setFullscreenHostContent(harness = harness, initialFeed = listOf(fixture.item))
                awaitKmpFeedLoadedAndClearCaches(harness, fixture.item.id)
                controller.gateFullscreen = true

                onNodeWithTag(KmpGiphyTestTags.feedItem(fixture.item.id)).performClick()
                awaitComposeCondition {
                    hasNode(KmpGiphyTestTags.FULLSCREEN_STATE_LOADING) &&
                        controller.thumbRequested.get()
                }
                assertTrue(nodes(KmpGiphyTestTags.FULLSCREEN_THUMBNAIL_PREVIEW).isEmpty())
                assertTrue(nodes(KmpGiphyTestTags.FULLSCREEN_STATE_SUCCESS).isEmpty())

                controller.thumbGate.complete(Unit)
                assertGatedThumbnailPreview(
                    test = test,
                    fixture = fixture,
                    controller = controller,
                    expectedThumbColor = expectedThumbColor,
                )

                controller.originalGate.complete(Unit)
                assertProgressiveAnimatedSuccess(
                    test = test,
                    fixture = fixture,
                    tracker = harness.tracker,
                )
            } finally {
                controller.releaseAll()
                harness.close()
            }
        }

    private suspend fun assertGatedThumbnailPreview(
        test: ComposeUiTest,
        fixture: FullscreenGifFixture,
        controller: GatedKmpController,
        expectedThumbColor: Int,
    ) =
        with(test) {
            awaitComposeCondition { hasNode(KmpGiphyTestTags.FULLSCREEN_THUMBNAIL_PREVIEW) }
            mainClock.advanceTimeBy(CROSSFADE_SETTLE_MS)
            waitForIdle()
            onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_THUMBNAIL_PREVIEW).assertIsDisplayed()
            onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_LOADING).assertIsDisplayed()
            assertTrue(nodes(KmpGiphyTestTags.FULLSCREEN_STATE_SUCCESS).isEmpty())
            assertFalse(controller.originalCompleted.get())

            val previewBuffer =
                onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_THUMBNAIL_PREVIEW)
                    .captureToImage()
                    .toPixelBuffer()
            assertFittedImageColor(
                buffer = previewBuffer,
                srcSize = fixture.thumbWidth to fixture.thumbHeight,
                normPoint = NORM_CENTER to NORM_CENTER,
                expectedArgb = expectedThumbColor,
                label = "KMP progressive thumbnail preview",
            )
        }

    private suspend fun assertProgressiveAnimatedSuccess(
        test: ComposeUiTest,
        fixture: FullscreenGifFixture,
        tracker: GiphyRequestTracker,
    ) =
        with(test) {
            awaitComposeCondition { hasNode(KmpGiphyTestTags.FULLSCREEN_STATE_SUCCESS) }
            assertTrue(nodes(KmpGiphyTestTags.FULLSCREEN_THUMBNAIL_PREVIEW).isEmpty())
            assertTrue(nodes(KmpGiphyTestTags.FULLSCREEN_STATE_LOADING).isEmpty())
            onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_ANIMATED_IMAGE).assertIsDisplayed()
            onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_ANIMATION_STATUS)
                .assertTextContains("Playing", substring = true)
                .assertTextContains("Source: REMOTE", substring = true)
            assertEquals(1, tracker.requestedUrls.count { it == fixture.item.images.original.url })
            val animBuffer =
                onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_ANIMATED_IMAGE)
                    .captureToImage()
                    .toPixelBuffer()
            assertFittedImageColor(
                buffer = animBuffer,
                srcSize = fixture.originalSize to fixture.originalSize,
                normPoint = NORM_CENTER to NORM_CENTER,
                expectedArgb = EquivalenceColors.GREEN,
                label = "KMP primary frame 0 after progressive transition",
            )
        }

    suspend fun verifyCoreDownsampledParity(
        context: Context,
        fixture: FullscreenGifFixture,
        legacyFrames: List<PixelBuffer>,
    ) {
        val harness = createKmpGiphyHarness(context, fixture.routes())
        try {
            val request =
                ImageRequest(
                    model = fixture.item.images.original.url,
                    transcodeClass = PlatformImage::class,
                    config =
                        RequestConfig.DEFAULT.copy {
                            override(FULLSCREEN_TARGET_SIZE_PX, FULLSCREEN_TARGET_SIZE_PX)
                        },
                )
            val success =
                assertIs<GlideResult.Success<PlatformImage>>(harness.kmpCore.execute(request))
            success.use { result ->
                assertEquals(FULLSCREEN_TARGET_SIZE_PX, result.value.width)
                assertEquals(FULLSCREEN_TARGET_SIZE_PX, result.value.height)
                val decoder = assertNotNull(CoreGifDecoder.fromPlatformImage(result.value))
                try {
                    assertEquals(FRAME_STEP_COUNT, decoder.frameCount)
                    for (index in 0 until FRAME_STEP_COUNT) {
                        decoder.advance()
                        val kmpBitmap = assertNotNull(decoder.getNextFrame()).toAndroidBitmap()
                        assertEquals(FULLSCREEN_TARGET_SIZE_PX, kmpBitmap.width)
                        assertEquals(FULLSCREEN_TARGET_SIZE_PX, kmpBitmap.height)
                        EquivalencePixels.assertBitmapParity(
                            expected = legacyFrames[index],
                            actual = kmpBitmap.toPixelBuffer(),
                            maxChannelDiff = 0,
                            label = "Downsampled 360x360 frame $index parity",
                        )
                        kmpBitmap.recycle()
                    }
                } finally {
                    decoder.clear()
                }
            }
            assertEquals(
                1,
                harness.tracker.requestedUrls.count { it == fixture.item.images.original.url },
            )
        } finally {
            harness.close()
        }
    }

    suspend fun verifyUiSinglePassFrames(
        test: ComposeUiTest,
        context: Context,
        fixture: FullscreenGifFixture,
        legacyFrames: List<PixelBuffer>,
    ) =
        with(test) {
            val harness = createKmpGiphyHarness(context, fixture.routes())
            try {
                setFullscreenHostContent(harness = harness, initialFeed = listOf(fixture.item))
                awaitKmpFeedLoadedAndClearCaches(harness, fixture.item.id)

                onNodeWithTag(KmpGiphyTestTags.feedItem(fixture.item.id)).performClick()
                awaitComposeCondition { hasNode(KmpGiphyTestTags.FULLSCREEN_STATE_SUCCESS) }

                assertEquals(
                    1,
                    harness.tracker.requestedUrls.count { it == fixture.item.images.original.url },
                )
                assertNodeTextContains(KmpGiphyTestTags.FULLSCREEN_FRAME_INDICATOR, "Frame 1 / 3")
                assertFullscreenFrameRegionsMatch(legacyFrames[0], label = "360x360 UI frame 0")

                advanceKmpToFrameIndicator("Frame 2 / 3")
                assertFullscreenFrameRegionsMatch(legacyFrames[1], label = "360x360 UI frame 1")

                advanceKmpToFrameIndicator("Frame 3 / 3")
                assertFullscreenFrameRegionsMatch(legacyFrames[2], label = "360x360 UI frame 2")
            } finally {
                harness.close()
            }
        }

    suspend fun verifyPauseResumeRestart(
        test: ComposeUiTest,
        context: Context,
        fixture: FullscreenGifFixture,
        legacyFrame0: PixelBuffer,
    ) =
        with(test) {
            val harness = createKmpGiphyHarness(context, fixture.routes())
            try {
                setFullscreenHostContent(harness = harness, initialFeed = listOf(fixture.item))
                awaitComposeCondition { harness.tracker.totalRequests > 0 }
                onNodeWithTag(KmpGiphyTestTags.feedItem(fixture.item.id)).performClick()
                awaitComposeCondition { hasNode(KmpGiphyTestTags.FULLSCREEN_STATE_SUCCESS) }

                assertNodeTextContains(KmpGiphyTestTags.FULLSCREEN_ANIMATION_STATUS, "Playing")
                assertNodeTextContains(KmpGiphyTestTags.FULLSCREEN_FRAME_INDICATOR, "Frame 1 / 3")

                advanceKmpToFrameIndicator("Frame 2 / 3")
                onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_PAUSE_RESUME_BUTTON).performClick()
                mainClock.advanceTimeByFrame()
                waitForIdle()
                assertNodeTextContains(KmpGiphyTestTags.FULLSCREEN_ANIMATION_STATUS, "Paused")
                onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_RESTART_BUTTON).assertIsDisplayed()

                mainClock.advanceTimeBy(PAUSED_FREEZE_MS)
                waitForIdle()
                assertNodeTextContains(KmpGiphyTestTags.FULLSCREEN_FRAME_INDICATOR, "Frame 2 / 3")

                onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_PAUSE_RESUME_BUTTON).performClick()
                mainClock.advanceTimeByFrame()
                waitForIdle()
                assertNodeTextContains(KmpGiphyTestTags.FULLSCREEN_ANIMATION_STATUS, "Playing")
                advanceKmpToFrameIndicator("Frame 3 / 3")

                onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_RESTART_BUTTON).performClick()
                mainClock.advanceTimeByFrame()
                waitForIdle()
                mainClock.advanceTimeByFrame()
                waitForIdle()
                assertNodeTextContains(KmpGiphyTestTags.FULLSCREEN_FRAME_INDICATOR, "Frame 1 / 3")
                assertNodeTextContains(KmpGiphyTestTags.FULLSCREEN_ANIMATION_STATUS, "Loops: 0")
                assertFullscreenFrameRegionsMatch(
                    expectedFrame = legacyFrame0,
                    label = "KMP fullscreen Restart matches legacy frame 0",
                )
            } finally {
                harness.close()
            }
        }

    suspend fun verifyClearOnStop(test: ComposeUiTest, context: Context, neon: GiphyResult) =
        with(test) {
            val harness = createKmpGiphyHarness(context)
            val lifecycleDriver = RobolectricLifecycleDriver()
            try {
                setFullscreenHostContent(
                    harness = harness,
                    initialFeed = listOf(neon),
                    lifecycleDriver = lifecycleDriver,
                )
                awaitComposeCondition { harness.tracker.totalRequests > 0 }
                verifyClearOnStopEnabledCycle(neon, lifecycleDriver)
                verifyClearOnStopDisabledCycle(harness, neon, lifecycleDriver)
            } finally {
                harness.close()
            }
        }

    private fun ComposeUiTest.verifyClearOnStopEnabledCycle(
        neon: GiphyResult,
        lifecycleDriver: RobolectricLifecycleDriver,
    ) {
        onNodeWithTag(KmpGiphyTestTags.feedItem(neon.id)).performClick()
        awaitComposeCondition { hasNode(KmpGiphyTestTags.FULLSCREEN_STATE_SUCCESS) }
        assertNodeTextContains(KmpGiphyTestTags.FULLSCREEN_ANIMATION_STATUS, "Playing")
        assertNodeTextContains(KmpGiphyTestTags.FULLSCREEN_FRAME_INDICATOR, "Frame 1 / 3")

        val initialFrame0 =
            onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_ANIMATED_IMAGE)
                .captureToImage()
                .toPixelBuffer()
        advanceKmpToFrameIndicator("Frame 2 / 3")
        val initialFrame1 =
            onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_ANIMATED_IMAGE)
                .captureToImage()
                .toPixelBuffer()
        assertNotEquals(initialFrame0, initialFrame1)

        lifecycleDriver.stop()
        awaitComposeCondition {
            hasNode(KmpGiphyTestTags.FULLSCREEN_STATE_LOADING) &&
                nodes(KmpGiphyTestTags.FULLSCREEN_STATE_SUCCESS).isEmpty()
        }
        mainClock.advanceTimeBy(PAUSED_FREEZE_MS)
        waitForIdle()
        assertTrue(nodes(KmpGiphyTestTags.FULLSCREEN_STATE_SUCCESS).isEmpty())

        lifecycleDriver.start()
        awaitComposeCondition { hasNode(KmpGiphyTestTags.FULLSCREEN_STATE_SUCCESS) }
        assertNodeTextContains(KmpGiphyTestTags.FULLSCREEN_ANIMATION_STATUS, "Playing")
        assertNodeTextContains(KmpGiphyTestTags.FULLSCREEN_FRAME_INDICATOR, "Frame 1 / 3")
        advanceKmpToFrameIndicator("Frame 2 / 3")
        val reloadedFrame1 =
            onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_ANIMATED_IMAGE)
                .captureToImage()
                .toPixelBuffer()
        assertNotEquals(initialFrame0, reloadedFrame1)
    }

    private fun ComposeUiTest.verifyClearOnStopDisabledCycle(
        harness: KmpGiphyTestHarness,
        neon: GiphyResult,
        lifecycleDriver: RobolectricLifecycleDriver,
    ) {
        onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_BACK_BUTTON).performClick()
        awaitComposeCondition { hasNode(KmpGiphyTestTags.CLEAR_ON_STOP_TOGGLE) }
        onNodeWithTag(KmpGiphyTestTags.CLEAR_ON_STOP_TOGGLE).performClick()
        mainClock.advanceTimeByFrame()
        waitForIdle()
        onNodeWithTag(KmpGiphyTestTags.feedItem(neon.id)).performClick()
        awaitComposeCondition { hasNode(KmpGiphyTestTags.FULLSCREEN_STATE_SUCCESS) }
        assertNodeTextContains(KmpGiphyTestTags.FULLSCREEN_ANIMATION_STATUS, "Playing")
        assertNodeTextContains(KmpGiphyTestTags.FULLSCREEN_FRAME_INDICATOR, "Frame 1 / 3")

        advanceKmpToFrameIndicator("Frame 2 / 3")
        val pausedFrameBuffer =
            onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_ANIMATED_IMAGE)
                .captureToImage()
                .toPixelBuffer()
        val requestsBeforeStop = harness.tracker.totalRequests
        assertFullscreenAnimatableQuiescent()

        lifecycleDriver.stop()
        awaitComposeCondition { hasText(KmpGiphyTestTags.FULLSCREEN_ANIMATION_STATUS, "Paused") }
        assertTrue(nodes(KmpGiphyTestTags.FULLSCREEN_STATE_LOADING).isEmpty())
        onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_ANIMATED_IMAGE).assertIsDisplayed()
        assertNodeTextContains(KmpGiphyTestTags.FULLSCREEN_FRAME_INDICATOR, "Frame 2 / 3")
        mainClock.advanceTimeBy(PAUSED_FREEZE_MS)
        waitForIdle()
        assertNodeTextContains(KmpGiphyTestTags.FULLSCREEN_ANIMATION_STATUS, "Paused")
        assertNodeTextContains(KmpGiphyTestTags.FULLSCREEN_FRAME_INDICATOR, "Frame 2 / 3")
        assertEquals(
            pausedFrameBuffer,
            onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_ANIMATED_IMAGE)
                .captureToImage()
                .toPixelBuffer(),
        )
        assertFullscreenAnimatableQuiescent()

        lifecycleDriver.start()
        awaitComposeCondition { hasText(KmpGiphyTestTags.FULLSCREEN_ANIMATION_STATUS, "Playing") }
        assertEquals(requestsBeforeStop, harness.tracker.totalRequests)
        assertFullscreenAnimatableQuiescent()
        advanceKmpToFrameIndicator("Frame 3 / 3")
        val resumedFrameBuffer =
            onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_ANIMATED_IMAGE)
                .captureToImage()
                .toPixelBuffer()
        assertNotEquals(pausedFrameBuffer, resumedFrameBuffer)
        assertFullscreenAnimatableQuiescent()
    }

    suspend fun verifyFailures(
        test: ComposeUiTest,
        context: Context,
        catalog: List<GiphyResult>,
        broken: GiphyResult,
        httpError: GiphyResult,
    ) =
        with(test) {
            val observedStatuses =
                Collections.synchronizedList(mutableListOf<Pair<String, HttpStatusCode>>())
            val harness =
                createKmpGiphyHarness(context) { url, status ->
                    observedStatuses.add(url to status)
                }
            try {
                setFullscreenHostContent(harness = harness, initialFeed = catalog)
                onNodeWithTag(KmpGiphyTestTags.filterPill("Broken")).performClick()
                waitForIdle()
                onNodeWithTag(KmpGiphyTestTags.feedItem(broken.id)).performClick()
                awaitComposeCondition { hasNode(KmpGiphyTestTags.FULLSCREEN_STATE_FAILURE) }
                onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_FAILURE).assertIsDisplayed()

                onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_BACK_BUTTON).performClick()
                onNodeWithTag(KmpGiphyTestTags.filterPill("All")).performClick()
                waitForIdle()

                val httpErrorIdx = catalog.indexOfFirst { it.id == httpError.id }
                onNodeWithTag(KmpGiphyTestTags.FEED_LIST).performScrollToIndex(httpErrorIdx)
                waitForIdle()
                onNodeWithTag(KmpGiphyTestTags.feedItem(httpError.id)).performClick()
                awaitComposeCondition { hasNode(KmpGiphyTestTags.FULLSCREEN_STATE_FAILURE) }
                onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_FAILURE).assertIsDisplayed()
                assertTrue(harness.tracker.failedRequests > 0)
                assertTrue(
                    observedStatuses.any { (url, status) ->
                        url.contains(GiphyApi.HTTP_ERROR_GIF_ID) &&
                            status == HttpStatusCode.InternalServerError
                    },
                    "Expected HTTP 500 for ${GiphyApi.HTTP_ERROR_GIF_ID}, got $observedStatuses",
                )
                assertTrue(
                    observedStatuses.none { (_, status) -> status == HttpStatusCode.NotFound },
                    "Unexpected HTTP 404 in catalog routes: $observedStatuses",
                )
            } finally {
                harness.close()
            }
        }

    suspend fun verifyPrimaryFailureBeforeThumb(
        test: ComposeUiTest,
        context: Context,
        fixture: FullscreenGifFixture,
    ) =
        with(test) {
            val tracker = GiphyRequestTracker()
            val controller = GatedKmpController(fixture, tracker, failOriginal = true)
            val harness = createKmpGiphyHarness(context, controller.createHttpClient(), tracker)
            try {
                setFullscreenHostContent(harness = harness, initialFeed = listOf(fixture.item))
                awaitKmpFeedLoadedAndClearCaches(harness, fixture.item.id)
                controller.gateFullscreen = true

                onNodeWithTag(KmpGiphyTestTags.feedItem(fixture.item.id)).performClick()
                awaitComposeCondition {
                    controller.thumbRequested.get() &&
                        hasNode(KmpGiphyTestTags.FULLSCREEN_STATE_FAILURE)
                }
                onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_FAILURE).assertIsDisplayed()

                controller.thumbGate.complete(Unit)
                awaitComposeCondition { controller.thumbSettled.isCompleted }
                repeat(POST_FAIL_SETTLE_FRAMES) {
                    mainClock.advanceTimeByFrame()
                    waitForIdle()
                }
                onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_FAILURE).assertIsDisplayed()
                assertTrue(nodes(KmpGiphyTestTags.FULLSCREEN_STATE_LOADING).isEmpty())
                assertTrue(nodes(KmpGiphyTestTags.FULLSCREEN_THUMBNAIL_PREVIEW).isEmpty())
                assertTrue(nodes(KmpGiphyTestTags.FULLSCREEN_STATE_SUCCESS).isEmpty())
            } finally {
                controller.releaseAll()
                harness.close()
            }
        }

    suspend fun verifyMissingOriginalFallback(
        test: ComposeUiTest,
        context: Context,
        fixture: FullscreenGifFixture,
        expectedUrl: String,
        expectedLegacyFrame0: PixelBuffer,
        label: String,
    ) =
        with(test) {
            val harness = createKmpGiphyHarness(context, fixture.routes())
            try {
                setFullscreenHostContent(harness = harness, initialFeed = listOf(fixture.item))
                awaitKmpFeedLoadedAndClearCaches(harness, fixture.item.id)

                onNodeWithTag(KmpGiphyTestTags.feedItem(fixture.item.id)).performClick()
                awaitComposeCondition { hasNode(KmpGiphyTestTags.FULLSCREEN_STATE_SUCCESS) }

                assertTrue(nodes(KmpGiphyTestTags.FULLSCREEN_STATE_FAILURE).isEmpty())
                onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_ANIMATED_IMAGE).assertIsDisplayed()
                onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_ANIMATION_STATUS)
                    .assertTextContains("Playing", substring = true)
                assertNodeTextContains(KmpGiphyTestTags.FULLSCREEN_FRAME_INDICATOR, "Frame 1 / 3")
                assertTrue(
                    expectedUrl in harness.tracker.requestedUrls,
                    "Expected fallback URL $expectedUrl in ${harness.tracker.requestedUrls}",
                )
                assertFalse("" in harness.tracker.requestedUrls)

                val actualBuffer =
                    onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_ANIMATED_IMAGE)
                        .captureToImage()
                        .toPixelBuffer()
                val expectedCenterColor =
                    EquivalencePixels.sampleNormalized(
                        expectedLegacyFrame0,
                        NORM_CENTER,
                        NORM_CENTER,
                    )
                assertFittedImageColor(
                    buffer = actualBuffer,
                    srcSize = expectedLegacyFrame0.width to expectedLegacyFrame0.height,
                    normPoint = NORM_CENTER to NORM_CENTER,
                    expectedArgb = expectedCenterColor,
                    label = label,
                )
            } finally {
                harness.close()
            }
        }

    suspend fun verifyAllEmptyUrlsFailure(
        test: ComposeUiTest,
        context: Context,
        emptyItem: GiphyResult,
    ) =
        with(test) {
            val harness = createKmpGiphyHarness(context, emptyMap())
            try {
                setFullscreenHostContent(harness = harness, initialFeed = listOf(emptyItem))
                awaitComposeCondition { hasNode(KmpGiphyTestTags.feedItem(emptyItem.id)) }
                onNodeWithTag(KmpGiphyTestTags.feedItem(emptyItem.id)).performClick()
                awaitComposeCondition { hasNode(KmpGiphyTestTags.FULLSCREEN_STATE_FAILURE) }
                onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_FAILURE).assertIsDisplayed()
                assertTrue(nodes(KmpGiphyTestTags.FULLSCREEN_STATE_SUCCESS).isEmpty())
                assertTrue(harness.tracker.requestedUrls.isEmpty())
            } finally {
                harness.close()
            }
        }
}

private object LegacyApiFallbackBridge {
    private val getOriginalOrFallbackUrlMethod =
        Api::class
            .java
            .getDeclaredMethod("getOriginalOrFallbackUrl", Api.GifResult::class.java)
            .apply { isAccessible = true }

    fun getOriginalOrFallbackUrl(result: Api.GifResult?): String? =
        getOriginalOrFallbackUrlMethod.invoke(null, result) as String?
}

private const val POST_FAIL_SETTLE_FRAMES = 5

private class LegacyFullscreenServer(private val server: MockWebServer) {
    val baseUrl: String = server.url("").toString().trimEnd('/')

    fun close() {
        server.shutdown()
    }

    companion object {
        fun start(
            fixture: FullscreenGifFixture,
            thumbGate: CountDownLatch? = null,
            originalGate: CountDownLatch? = null,
            originalStatus: Int = HTTP_OK,
        ): LegacyFullscreenServer {
            val server = MockWebServer()
            server.setDispatcher(
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.path ?: ""
                        return when {
                            path.endsWith("/original.gif") -> {
                                if (originalStatus != HTTP_OK) {
                                    MockResponse().setResponseCode(originalStatus)
                                } else {
                                    originalGate?.await()
                                    gifMockResponse(fixture.originalBytes)
                                }
                            }
                            path.endsWith("/fixed_width.gif") -> {
                                thumbGate?.await()
                                gifMockResponse(fixture.fixedWidthBytes)
                            }
                            path.endsWith("/fixed_height.gif") -> {
                                thumbGate?.await()
                                gifMockResponse(fixture.fixedHeightBytes)
                            }
                            else -> MockResponse().setResponseCode(HTTP_NOT_FOUND)
                        }
                    }
                }
            )
            server.start()
            return LegacyFullscreenServer(server)
        }

        private fun gifMockResponse(bytes: ByteArray): MockResponse =
            MockResponse()
                .setResponseCode(HTTP_OK)
                .addHeader("Content-Type", "image/gif")
                .setBody(Buffer().write(bytes))
    }
}

private object LegacyErrorServer {
    fun start(
        corruptBytes: ByteArray,
        servedCodes: MutableList<Pair<String, Int>>? = null,
    ): MockWebServer =
        MockWebServer().apply {
            setDispatcher(
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.path ?: ""
                        return when {
                            path.contains(GiphyApi.BROKEN_GIF_ID) -> {
                                servedCodes?.add(path to HTTP_OK)
                                MockResponse()
                                    .setResponseCode(HTTP_OK)
                                    .addHeader("Content-Type", "image/gif")
                                    .setBody(Buffer().write(corruptBytes))
                            }
                            path.contains(GiphyApi.HTTP_ERROR_GIF_ID) -> {
                                servedCodes?.add(path to HTTP_ERROR)
                                MockResponse().setResponseCode(HTTP_ERROR)
                            }
                            else -> {
                                servedCodes?.add(path to HTTP_NOT_FOUND)
                                MockResponse().setResponseCode(HTTP_NOT_FOUND)
                            }
                        }
                    }
                }
            )
            start()
        }
}

private class GatedKmpController(
    private val fixture: FullscreenGifFixture,
    private val tracker: GiphyRequestTracker,
    private val failOriginal: Boolean = false,
) {
    @Volatile var gateFullscreen: Boolean = false
    val thumbGate = CompletableDeferred<Unit>()
    val originalGate = CompletableDeferred<Unit>()
    val thumbSettled = CompletableDeferred<Unit>()
    val thumbRequested = AtomicBoolean(false)
    val originalCompleted = AtomicBoolean(false)

    fun createHttpClient(): HttpClient =
        HttpClient(
            MockEngine { request ->
                val url = request.url.toString()
                when (url) {
                    fixture.item.images.fixedWidth.url,
                    fixture.item.images.fixedHeight.url -> {
                        if (gateFullscreen) {
                            thumbRequested.set(true)
                            try {
                                thumbGate.await()
                            } finally {
                                thumbSettled.complete(Unit)
                            }
                        }
                        tracker.record(url, succeeded = true)
                        respondGif(fixture.thumbBytes)
                    }
                    fixture.item.images.original.url -> {
                        if (gateFullscreen && failOriginal) {
                            tracker.record(url, succeeded = false)
                            respond(
                                content = "Simulated primary failure: $url",
                                status = HttpStatusCode.InternalServerError,
                                headers = headersOf(HttpHeaders.ContentType, "text/plain"),
                            )
                        } else {
                            if (gateFullscreen) {
                                originalGate.await()
                            }
                            originalCompleted.set(true)
                            tracker.record(url, succeeded = true)
                            respondGif(fixture.originalBytes)
                        }
                    }
                    else -> {
                        tracker.record(url, succeeded = false)
                        respond(
                            content = "Not found: $url",
                            status = HttpStatusCode.NotFound,
                            headers = headersOf(HttpHeaders.ContentType, "text/plain"),
                        )
                    }
                }
            }
        )

    fun releaseAll() {
        thumbGate.complete(Unit)
        originalGate.complete(Unit)
    }

    private fun MockRequestHandleScope.respondGif(bytes: ByteArray) =
        respond(
            content = bytes,
            status = HttpStatusCode.OK,
            headers = headersOf(HttpHeaders.ContentType, "image/gif"),
        )
}

private fun ComposeUiTest.setFullscreenHostContent(
    harness: KmpGiphyTestHarness,
    initialFeed: List<GiphyResult>,
    lifecycleDriver: RobolectricLifecycleDriver? = null,
) {
    setContent {
        val content: @Composable () -> Unit = {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                Box(modifier = Modifier.size(HOST_WIDTH_DP.dp, HOST_HEIGHT_DP.dp)) {
                    KmpGiphyApp(
                        requestManager = harness.requestManager,
                        tracker = harness.tracker,
                        initialFeed = initialFeed,
                    )
                }
            }
        }
        if (lifecycleDriver != null) {
            lifecycleDriver.Provide(content)
        } else {
            content()
        }
    }
}

private fun ComposeUiTest.nodes(tag: String): List<SemanticsNode> =
    onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes()

private fun ComposeUiTest.hasNode(tag: String): Boolean = nodes(tag).isNotEmpty()

private fun ComposeUiTest.hasText(tag: String, expectedSubstring: String): Boolean =
    nodes(tag).any { node ->
        node.config.getOrNull(SemanticsProperties.Text)?.any {
            it.text.contains(expectedSubstring)
        } == true
    }

private fun ComposeUiTest.assertNodeTextContains(tag: String, expected: String) {
    onNodeWithTag(tag, useUnmergedTree = true).assertTextContains(expected, substring = true)
}

private fun ComposeUiTest.assertFullscreenAnimatableQuiescent() {
    val node = assertNotNull(nodes(KmpGiphyTestTags.FULLSCREEN_ANIMATED_IMAGE).firstOrNull())
    val displayedImageState = node.config.getOrNull(DisplayedImageKey)
    if (displayedImageState != null) {
        val platformImage = assertNotNull(displayedImageState.value)
        val drawableImage = assertIs<AndroidPlatformImage.DrawableImage>(platformImage)
        val animatable = assertIs<Animatable>(drawableImage.drawable)
        assertFalse(
            animatable.isRunning,
            "Underlying CoreGifDrawable delegate must remain quiescent " +
                "while AnimatedImagePainter plays",
        )
    }
}

private fun ComposeUiTest.advanceKmpToFrameIndicator(expectedText: String) {
    var attempts = 0
    while (
        !hasText(KmpGiphyTestTags.FULLSCREEN_FRAME_INDICATOR, expectedText) &&
            attempts < MAX_FRAME_WAIT_STEPS
    ) {
        mainClock.advanceTimeBy(CLOCK_STEP_MS)
        waitForIdle()
        attempts++
    }
    assertTrue(
        hasText(KmpGiphyTestTags.FULLSCREEN_FRAME_INDICATOR, expectedText),
        "Timed out advancing Compose animation clock to '$expectedText'",
    )
}

private fun ComposeUiTest.assertFullscreenFrameRegionsMatch(
    expectedFrame: PixelBuffer,
    label: String,
) {
    val actualBuffer =
        onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_ANIMATED_IMAGE).captureToImage().toPixelBuffer()
    for ((normX, normY) in QUADRANT_SAMPLE_POINTS) {
        val expectedArgb = EquivalencePixels.sampleNormalized(expectedFrame, normX, normY)
        assertFittedImageColor(
            buffer = actualBuffer,
            srcSize = expectedFrame.width to expectedFrame.height,
            normPoint = normX to normY,
            expectedArgb = expectedArgb,
            label = "$label ($normX,$normY)",
        )
    }
}

private fun assertFittedImageColor(
    buffer: PixelBuffer,
    srcSize: Pair<Int, Int>,
    normPoint: Pair<Float, Float>,
    expectedArgb: Int,
    label: String,
) {
    val (srcW, srcH) = srcSize
    val (normX, normY) = normPoint
    val scale =
        minOf(buffer.width.toFloat() / srcW.toFloat(), buffer.height.toFloat() / srcH.toFloat())
    val drawnW = srcW * scale
    val drawnH = srcH * scale
    val left = (buffer.width - drawnW) / HALF_DIVISOR
    val top = (buffer.height - drawnH) / HALF_DIVISOR
    val px = (left + normX * drawnW).toInt().coerceIn(0, buffer.width - 1)
    val py = (top + normY * drawnH).toInt().coerceIn(0, buffer.height - 1)
    EquivalencePixels.assertColorNear(
        expectedArgb = expectedArgb,
        actualArgb = buffer.pixels[py * buffer.width + px],
        tolerance = FITTED_PIXEL_TOLERANCE,
        label = label,
    )
}
