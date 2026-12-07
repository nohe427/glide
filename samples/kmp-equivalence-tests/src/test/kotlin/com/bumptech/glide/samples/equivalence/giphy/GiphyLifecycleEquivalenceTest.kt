@file:OptIn(ExperimentalTestApi::class)

package com.bumptech.glide.samples.equivalence.giphy

import android.content.Context
import android.content.ContextWrapper
import android.graphics.drawable.Drawable
import android.os.Looper
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import androidx.vectordrawable.graphics.drawable.Animatable2Compat
import com.bumptech.glide.Glide
import com.bumptech.glide.compose.AnimatedImagePainter
import com.bumptech.glide.compose.CoreGifFrameSource
import com.bumptech.glide.compose.DisplayedImageKey
import com.bumptech.glide.compose.GlideLifecycleState
import com.bumptech.glide.compose.GlideLifecycleStatus
import com.bumptech.glide.compose.GlideRequestStateKey
import com.bumptech.glide.compose.RequestState
import com.bumptech.glide.load.resource.gif.GifDrawable
import com.bumptech.glide.samples.equivalence.EquivalenceGlide
import com.bumptech.glide.samples.kmpgiphy.KmpGiphyApp
import com.bumptech.glide.samples.kmpgiphy.KmpGiphyTestTags
import com.bumptech.glide.samples.kmpgiphy.data.GiphyApi
import com.bumptech.glide.samples.kmpgiphy.data.GiphyGifBytes
import com.bumptech.glide.samples.kmpgiphy.data.GiphyResult
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * Side-by-side Robolectric equivalence tests comparing legacy `:library` ([GifDrawable],
 * `RequestManager.onStop`) against KMP `:samples:kmp-giphy` / `:glide-compose`
 * ([AnimatedImagePainter], [GlideLifecycleState], [KmpGiphyApp]) for pause/resume, finite loop
 * termination, and `clearOnStop` lifecycle handling.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GiphyLifecycleEquivalenceTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @AfterTest
    fun tearDown() {
        EquivalenceGlide.tearDownLegacyGlide(context)
    }

    @Test
    fun animationPauseAndResume_freezesAndResumesInBothLegacyAndKmp() = runComposeUiTest {
        mainClock.autoAdvance = false
        val gifBytes =
            assertNotNull(GiphyGifBytes.payloadForUrlPath("/gifs/neon-pulse/original.gif")).first

        verifyLegacyGifPauseResume(gifBytes)
        verifyKmpPainterPauseResume(gifBytes)
    }

    @Test
    fun kmpFullscreenGifPlayerPauseResume_matchesLegacyToggleBehavior() = runComposeUiTest {
        mainClock.autoAdvance = false
        val neon = GiphyApi.defaultTrendingCatalog().first { it.id == "neon-pulse" }
        val harness = createKmpGiphyHarness(context)
        try {
            setContent {
                KmpGiphyApp(
                    requestManager = harness.requestManager,
                    tracker = harness.tracker,
                    initialFeed = listOf(neon),
                )
            }

            awaitComposeCondition { harness.tracker.totalRequests > 0 }
            onNodeWithTag(KmpGiphyTestTags.feedItem(neon.id)).performClick()
            awaitComposeCondition {
                onAllNodesWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_SUCCESS)
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }

            onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_ANIMATION_STATUS)
                .assertIsDisplayed()
                .assertTextContains("Playing", substring = true)

            onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_PAUSE_RESUME_BUTTON).performClick()
            mainClock.advanceTimeByFrame()
            waitForIdle()
            onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_ANIMATION_STATUS)
                .assertTextContains("Paused", substring = true)

            onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_PAUSE_RESUME_BUTTON).performClick()
            mainClock.advanceTimeByFrame()
            waitForIdle()
            onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_ANIMATION_STATUS)
                .assertTextContains("Playing", substring = true)
        } finally {
            harness.close()
        }
    }

    @Test
    fun finiteNetscapeLoopTermination_matchesWithLoopIntrinsicAndDocumentsDefault() =
        runComposeUiTest {
            mainClock.autoAdvance = false
            // amber-orbit: 3 frames, 120ms/frame, netscapeLoopCount = 1 -> totalIterationCount = 2.
            val amberBytes =
                assertNotNull(GiphyGifBytes.payloadForUrlPath("/gifs/amber-orbit/original.gif"))
                    .first

            EquivalenceGlide.initLegacyGlide(context)
            verifyLegacyIntrinsicLoopTermination(amberBytes)
            verifyKmpFiniteLoopTermination(amberBytes)
            verifyLegacyDefaultLoopForever(amberBytes)
        }

    @Test
    fun lifecycleStopAndClearOnStop_pauseLegacyAndClearKmpFeedWhenEnabled() = runComposeUiTest {
        val neon = GiphyApi.defaultTrendingCatalog().first { it.id == "neon-pulse" }
        val neonBytes =
            assertNotNull(GiphyGifBytes.payloadForUrlPath("/gifs/neon-pulse/original.gif")).first

        verifyLegacyRequestManagerStopStart(neonBytes)
        verifyKmpClearOnStopLifecycle(neon)
    }

    private fun verifyLegacyGifPauseResume(gifBytes: ByteArray) {
        EquivalenceGlide.initLegacyGlide(context)
        val (activity, imageView) = createAttachedImageView(VIEW_SIZE_PX)
        try {
            Glide.with(activity)
                .asGif()
                .load(gifBytes)
                .override(VIEW_SIZE_PX, VIEW_SIZE_PX)
                .into(imageView)

            awaitWallCondition(failureMessage = "Timed out loading legacy GifDrawable") {
                imageView.drawable is GifDrawable
            }
            val gifDrawable = assertIs<GifDrawable>(imageView.drawable)
            assertNotNull(gifDrawable.callback)
            // Robolectric headless windows report View.GONE (8), marking drawables invisible.
            gifDrawable.setVisible(true, true)
            assertTrue(gifDrawable.isRunning)

            advanceLegacyAnimation(frameDelayMs = NEON_DELAY_MS) { gifDrawable.frameIndex > 0 }
            assertTrue(gifDrawable.frameIndex > 0)

            gifDrawable.stop()
            assertFalse(gifDrawable.isRunning)
            val legacyPausedIdx = gifDrawable.frameIndex
            pumpLegacyLooperSteps(steps = PAUSE_PUMP_STEPS, stepMs = NEON_DELAY_MS)
            assertEquals(legacyPausedIdx, gifDrawable.frameIndex)

            gifDrawable.start()
            assertTrue(gifDrawable.isRunning)
            advanceLegacyAnimation(frameDelayMs = NEON_DELAY_MS) {
                gifDrawable.frameIndex != legacyPausedIdx
            }
        } finally {
            activity.finish()
        }
    }

    private fun ComposeUiTest.verifyKmpPainterPauseResume(gifBytes: ByteArray) {
        val frameSource = assertNotNull(CoreGifFrameSource.fromBytes(gifBytes))
        val lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED)
        var painter: AnimatedImagePainter? = null
        try {
            setContent {
                val scope = rememberCoroutineScope()
                val created =
                    remember(frameSource, scope, lifecycleState) {
                        AnimatedImagePainter(
                            frameSource = frameSource,
                            scope = scope,
                            lifecycleState = lifecycleState,
                        )
                    }
                painter = created
                Image(
                    painter = created,
                    contentDescription = "Neon Pulse",
                    modifier = Modifier.size(VIEW_SIZE_PX.dp),
                )
            }

            val activePainter = assertNotNull(painter)
            assertTrue(activePainter.isAnimationRunning)
            assertEquals(0, activePainter.currentFrameIndex)

            mainClock.advanceTimeByFrame()
            waitForIdle()
            mainClock.advanceTimeBy(STEP_ADVANCE_MS)
            waitForIdle()
            assertTrue(activePainter.currentFrameIndex > 0)

            lifecycleState.stop()
            mainClock.advanceTimeByFrame()
            waitForIdle()
            assertFalse(activePainter.isAnimationRunning)
            val kmpPausedIdx = activePainter.currentFrameIndex
            mainClock.advanceTimeBy(PAUSED_FREEZE_MS)
            waitForIdle()
            assertEquals(kmpPausedIdx, activePainter.currentFrameIndex)

            lifecycleState.start()
            mainClock.advanceTimeByFrame()
            waitForIdle()
            assertTrue(activePainter.isAnimationRunning)
            mainClock.advanceTimeBy(STEP_ADVANCE_MS)
            waitForIdle()
            assertNotEquals(kmpPausedIdx, activePainter.currentFrameIndex)
        } finally {
            frameSource.dispose()
        }
    }

    private fun verifyLegacyIntrinsicLoopTermination(amberBytes: ByteArray) {
        val (activity, imageView) = createAttachedImageView(VIEW_SIZE_PX)
        try {
            Glide.with(activity)
                .asGif()
                .load(amberBytes)
                .override(VIEW_SIZE_PX, VIEW_SIZE_PX)
                .into(imageView)
            awaitWallCondition(failureMessage = "Timed out loading amber-orbit GifDrawable") {
                imageView.drawable is GifDrawable
            }
            val gifDrawable = assertIs<GifDrawable>(imageView.drawable)
            gifDrawable.setVisible(true, true)

            val legacyEndedCount = AtomicInteger(0)
            gifDrawable.setLoopCount(GifDrawable.LOOP_INTRINSIC)
            gifDrawable.registerAnimationCallback(
                object : Animatable2Compat.AnimationCallback() {
                    override fun onAnimationEnd(drawable: Drawable) {
                        legacyEndedCount.incrementAndGet()
                    }
                }
            )
            advanceLegacyAnimation(frameDelayMs = NEON_DELAY_MS, maxSteps = MAX_LOOP_PUMP_STEPS) {
                !gifDrawable.isRunning && legacyEndedCount.get() == 1
            }
            assertFalse(gifDrawable.isRunning)
            assertEquals(1, legacyEndedCount.get())
        } finally {
            activity.finish()
        }
    }

    private fun ComposeUiTest.verifyKmpFiniteLoopTermination(amberBytes: ByteArray) {
        val frameSource = assertNotNull(CoreGifFrameSource.fromBytes(amberBytes))
        assertEquals(EXPECTED_FINITE_ITERATIONS, frameSource.totalIterationCount)
        val kmpEndedCount = AtomicInteger(0)
        var painter: AnimatedImagePainter? = null
        try {
            setContent {
                val scope = rememberCoroutineScope()
                val created =
                    remember(frameSource, scope) {
                        AnimatedImagePainter(
                            frameSource = frameSource,
                            scope = scope,
                            onAnimationEnd = { kmpEndedCount.incrementAndGet() },
                        )
                    }
                painter = created
                Image(
                    painter = created,
                    contentDescription = "Amber Orbit",
                    modifier = Modifier.size(VIEW_SIZE_PX.dp),
                )
            }

            val activePainter = assertNotNull(painter)
            mainClock.advanceTimeByFrame()
            waitForIdle()
            mainClock.advanceTimeBy(FINITE_COMPLETION_ADVANCE_MS)
            waitForIdle()

            assertFalse(activePainter.isAnimationRunning)
            assertEquals(EXPECTED_FINITE_ITERATIONS, activePainter.completedLoops)
            assertEquals(1, kmpEndedCount.get())
        } finally {
            frameSource.dispose()
        }
    }

    private fun verifyLegacyDefaultLoopForever(amberBytes: ByteArray) {
        // Without setLoopCount(LOOP_INTRINSIC), GifDrawable defaults to LOOP_FOREVER.
        val (activity, defaultView) = createAttachedImageView(VIEW_SIZE_PX)
        try {
            val defaultEndedCount = AtomicInteger(0)
            Glide.with(activity)
                .asGif()
                .load(amberBytes)
                .override(VIEW_SIZE_PX, VIEW_SIZE_PX)
                .into(defaultView)
            awaitWallCondition(failureMessage = "Timed out loading default-loop GifDrawable") {
                defaultView.drawable is GifDrawable
            }
            val defaultLoopDrawable = assertIs<GifDrawable>(defaultView.drawable)
            defaultLoopDrawable.setVisible(true, true)
            defaultLoopDrawable.registerAnimationCallback(
                object : Animatable2Compat.AnimationCallback() {
                    override fun onAnimationEnd(drawable: Drawable) {
                        defaultEndedCount.incrementAndGet()
                    }
                }
            )
            pumpLegacyLooperSteps(steps = DEFAULT_LOOP_PUMP_STEPS, stepMs = NEON_DELAY_MS)
            assertTrue(defaultLoopDrawable.isRunning)
            assertEquals(0, defaultEndedCount.get())
        } finally {
            activity.finish()
        }
    }

    private fun verifyLegacyRequestManagerStopStart(neonBytes: ByteArray) {
        EquivalenceGlide.initLegacyGlide(context)
        val (activity, imageView) = createAttachedImageView(VIEW_SIZE_PX)
        try {
            val requestManager = Glide.with(activity)
            requestManager
                .asGif()
                .load(neonBytes)
                .override(VIEW_SIZE_PX, VIEW_SIZE_PX)
                .into(imageView)
            awaitWallCondition(failureMessage = "Timed out loading neon-pulse GifDrawable") {
                imageView.drawable is GifDrawable
            }
            val gifDrawable = assertIs<GifDrawable>(imageView.drawable)
            gifDrawable.setVisible(true, true)
            assertTrue(gifDrawable.isRunning)

            requestManager.onStop()
            assertFalse(gifDrawable.isRunning)
            requestManager.onStart()
            assertTrue(gifDrawable.isRunning)
        } finally {
            activity.finish()
        }
    }

    private suspend fun ComposeUiTest.verifyKmpClearOnStopLifecycle(neon: GiphyResult) {
        val harness = createKmpGiphyHarness(context)
        val lifecycleDriver = RobolectricLifecycleDriver()
        val imageTag = KmpGiphyTestTags.feedItemImage(neon.id)
        try {
            setContent {
                lifecycleDriver.Provide {
                    KmpGiphyApp(
                        requestManager = harness.requestManager,
                        tracker = harness.tracker,
                        initialFeed = listOf(neon),
                    )
                }
            }

            awaitFeedImageState(imageTag, expectLoaded = true)
            lifecycleDriver.stop()
            waitForIdle()
            awaitFeedImageState(imageTag, expectLoaded = false)

            lifecycleDriver.start()
            waitForIdle()
            awaitFeedImageState(imageTag, expectLoaded = true)

            onNodeWithTag(KmpGiphyTestTags.CLEAR_ON_STOP_TOGGLE).performClick()
            waitForIdle()
            lifecycleDriver.stop()
            waitForIdle()
            val retained =
                onAllNodesWithTag(imageTag, useUnmergedTree = true).fetchSemanticsNodes().single()
            assertTrue(retained.config[GlideRequestStateKey].value is RequestState.Success)
            assertNotNull(retained.config[DisplayedImageKey].value)
        } finally {
            harness.close()
        }
    }

    private fun ComposeUiTest.awaitFeedImageState(imageTag: String, expectLoaded: Boolean) {
        waitUntil(timeoutMillis = DEFAULT_WAIT_TIMEOUT_MS) {
            val node =
                onAllNodesWithTag(imageTag, useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .firstOrNull()
            val state = node?.config?.getOrNull(GlideRequestStateKey)?.value
            val image = node?.config?.getOrNull(DisplayedImageKey)?.value
            if (expectLoaded) {
                state is RequestState.Success && image != null
            } else {
                state == RequestState.Loading && image == null
            }
        }
    }

    private fun advanceLegacyAnimation(
        frameDelayMs: Long,
        maxSteps: Int = DEFAULT_ANIM_MAX_STEPS,
        condition: () -> Boolean,
    ) {
        val mainShadow = Shadows.shadowOf(Looper.getMainLooper())
        repeat(maxSteps) {
            EquivalenceGlide.drainMainLooper()
            if (condition()) {
                return
            }
            mainShadow.idleFor(frameDelayMs, TimeUnit.MILLISECONDS)
            Thread.sleep(ANIM_STEP_SLEEP_MS)
        }
        EquivalenceGlide.drainMainLooper()
        assertTrue(condition(), "Timed out advancing legacy GifDrawable animation")
    }

    private fun pumpLegacyLooperSteps(steps: Int, stepMs: Long) {
        val mainShadow = Shadows.shadowOf(Looper.getMainLooper())
        repeat(steps) {
            mainShadow.idleFor(stepMs, TimeUnit.MILLISECONDS)
            EquivalenceGlide.drainMainLooper()
        }
    }

    private class RobolectricLifecycleDriver : LifecycleOwner {
        private val registry =
            LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.STARTED }

        override val lifecycle: Lifecycle
            get() = registry

        fun stop() {
            registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        }

        fun start() {
            registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        }

        @Composable
        fun Provide(content: @Composable () -> Unit) {
            val baseContext = LocalContext.current
            val wrapper =
                remember(baseContext, this) {
                    object :
                        ContextWrapper(baseContext),
                        LifecycleOwner by this@RobolectricLifecycleDriver {}
                }
            CompositionLocalProvider(
                LocalLifecycleOwner provides this,
                LocalContext provides wrapper,
                content = content,
            )
        }
    }

    private companion object {
        private const val VIEW_SIZE_PX = 96
        private const val NEON_DELAY_MS = 120L
        private const val PAUSE_PUMP_STEPS = 5
        private const val STEP_ADVANCE_MS = 500L
        private const val PAUSED_FREEZE_MS = 1_000L
        private const val MAX_LOOP_PUMP_STEPS = 40
        private const val DEFAULT_ANIM_MAX_STEPS = 25
        private const val ANIM_STEP_SLEEP_MS = 5L
        private const val EXPECTED_FINITE_ITERATIONS = 2
        private const val FINITE_COMPLETION_ADVANCE_MS = 1_000L
        private const val DEFAULT_LOOP_PUMP_STEPS = 12
    }
}
