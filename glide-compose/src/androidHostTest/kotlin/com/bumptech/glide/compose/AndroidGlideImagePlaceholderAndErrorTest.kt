package com.bumptech.glide.compose

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.unit.dp
import com.bumptech.glide.compose.test.TestPlatformImageFactory
import com.bumptech.glide.compose.test.assertDisplaysImageSize
import com.bumptech.glide.compose.test.assertSuccessRequestState
import com.bumptech.glide.compose.test.onNodeWithDefaultContentDescription
import com.bumptech.glide.compose.test.runGlideComposeTest
import com.bumptech.glide.core.load.CoreDataSource
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.yield
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [PLACEHOLDER_ANDROID_ROBOLECTRIC_SDK])
class AndroidGlideImagePlaceholderAndErrorTest : GlideImagePlaceholderAndErrorTest() {
    // Robolectric runs in legacy graphics mode here (not GraphicsMode.Mode.NATIVE), so
    // captureToImage() returns transparent (0,0,0,0) on Android host tests without NATIVE mode.
    override val supportsLiveNodePixelCapture: Boolean = false

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun loadingParameterWithAndroidDrawableAndCrossFadeRetainsCallbackAndAnimation() =
        runGlideComposeTest(autoAdvanceClock = false) {
            val gate = fakeRequestManager.gate(MODEL_ANDROID_DRAWABLE_XFADE, CoreDataSource.REMOTE)
            val animDrawable = RecordingAnimatableDrawable(DRAWABLE_DIM, DRAWABLE_DIM)
            val transition =
                CrossFade(
                    durationMillis = ANDROID_XFADE_MS,
                    animationSpec = tween(ANDROID_XFADE_MS, easing = LinearEasing),
                )

            setContentWithDescription { description ->
                GlideImage(
                    model = MODEL_ANDROID_DRAWABLE_XFADE,
                    contentDescription = description,
                    modifier = Modifier.size(VIEW_SIZE_DP.dp),
                    loading = placeholder(animDrawable),
                    transition = transition,
                )
            }

            advanceUntilRequestIdle()
            gate.awaitStarted()
            assertNotNull(animDrawable.callback)
            assertTrue(animDrawable.isRunning)
            assertTrue(animDrawable.isVisible)

            gate.complete(
                TestPlatformImageFactory.createSolid(FULL_DIM, FULL_DIM, COLOR_BLUE),
                CoreDataSource.REMOTE,
            )
            repeat(ANDROID_PUMP_PASSES) {
                fakeRequestManager.awaitIdle()
                yield()
                awaitIdle()
            }

            // Frame 0 and mid-fade must retain AndroidDrawablePainter callback, visibility, and
            // running animation.
            assertNotNull(animDrawable.callback)
            assertTrue(animDrawable.isRunning)
            assertTrue(animDrawable.isVisible)

            mainClock.advanceTimeByFrame()
            awaitIdle()
            mainClock.advanceTimeBy(ANDROID_XFADE_HALF_MS)
            awaitIdle()
            assertNotNull(animDrawable.callback)
            assertTrue(animDrawable.isRunning)

            mainClock.advanceTimeBy(ANDROID_XFADE_SETTLE_MS)
            awaitIdle()
            assertNull(animDrawable.callback)
            assertFalse(animDrawable.isRunning)
            assertFalse(animDrawable.isVisible)
            onNodeWithDefaultContentDescription()
                .assertSuccessRequestState()
                .assertDisplaysImageSize(FULL_DIM, FULL_DIM)
        }

    private class RecordingAnimatableDrawable(private val width: Int, private val height: Int) :
        Drawable(), Animatable {
        private var running: Boolean = false

        override fun getIntrinsicWidth(): Int = width

        override fun getIntrinsicHeight(): Int = height

        override fun draw(canvas: Canvas) = Unit

        override fun setAlpha(alpha: Int) = Unit

        override fun setColorFilter(colorFilter: ColorFilter?) = Unit

        @Deprecated("Deprecated in Java") override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

        override fun start() {
            running = true
        }

        override fun stop() {
            running = false
        }

        override fun isRunning(): Boolean = running

        override fun mutate(): Drawable = this
    }

    private companion object {
        private const val VIEW_SIZE_DP = 40
        private const val DRAWABLE_DIM = 16
        private const val FULL_DIM = 64
        private const val COLOR_BLUE = 0xFF0000FF.toInt()
        private const val ANDROID_XFADE_MS = 200
        private const val ANDROID_XFADE_HALF_MS = 100L
        private const val ANDROID_XFADE_SETTLE_MS = 300L
        private const val ANDROID_PUMP_PASSES = 3
        private const val MODEL_ANDROID_DRAWABLE_XFADE = "android://drawable-xfade"
    }
}

private const val PLACEHOLDER_ANDROID_ROBOLECTRIC_SDK = 34
