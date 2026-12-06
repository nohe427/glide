package com.bumptech.glide.compose

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.ColorFilter as AndroidColorFilter
import android.graphics.PixelFormat
import android.graphics.drawable.Animatable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas as ComposeCanvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.testing.TestLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.core.AndroidPlatformImage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidPlatformImagePainterAndLifecycleTest {
    @Test
    fun bitmapImageConvertsToBitmapPainterAndHandlesRecycledSafely() {
        val bitmap = Bitmap.createBitmap(BITMAP_WIDTH, BITMAP_HEIGHT, Bitmap.Config.ARGB_8888)
        val painter = AndroidPlatformImage.BitmapImage(bitmap).toPainter()
        assertIs<BitmapPainter>(painter)
        assertEquals(Size(BITMAP_WIDTH.toFloat(), BITMAP_HEIGHT.toFloat()), painter.intrinsicSize)

        bitmap.recycle()
        val recycledPainter = AndroidPlatformImage.BitmapImage(bitmap).toPainter()
        assertFalse(recycledPainter is BitmapPainter)
    }

    @Test
    fun drawableImageConvertsColorBitmapAndAnimatableDrawables() {
        val colorPainter =
            AndroidPlatformImage.DrawableImage(ColorDrawable(AndroidColor.GREEN)).toPainter()
        assertIs<ColorPainter>(colorPainter)

        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val bmp = Bitmap.createBitmap(DRAWABLE_BMP_W, DRAWABLE_BMP_H, Bitmap.Config.ARGB_8888)
        val bitmapDrawable = BitmapDrawable(context.resources, bmp)
        val bitmapPainter = AndroidPlatformImage.DrawableImage(bitmapDrawable).toPainter()
        assertIs<BitmapPainter>(bitmapPainter)
        assertEquals(
            Size(DRAWABLE_BMP_W.toFloat(), DRAWABLE_BMP_H.toFloat()),
            bitmapPainter.intrinsicSize,
        )

        val animDrawable = FakeAnimatableDrawable(width = ANIM_WIDTH, height = ANIM_HEIGHT)
        val animatedPainter = AndroidPlatformImage.DrawableImage(animDrawable).toPainter()
        val drawablePainter = assertIs<AndroidDrawablePainter>(animatedPainter)
        assertEquals(
            Size(ANIM_WIDTH.toFloat(), ANIM_HEIGHT.toFloat()),
            drawablePainter.intrinsicSize,
        )
        assertFalse(drawablePainter.isAnimationRunning)

        drawablePainter.onRemembered()
        assertTrue(drawablePainter.isAnimationRunning)
        assertNotNull(drawablePainter.drawable.callback)

        drawablePainter.stopAnimation()
        assertFalse(drawablePainter.isAnimationRunning)

        drawablePainter.startAnimation()
        assertTrue(drawablePainter.isAnimationRunning)

        val targetBitmap = Bitmap.createBitmap(ANIM_WIDTH, ANIM_HEIGHT, Bitmap.Config.ARGB_8888)
        val drawScope = CanvasDrawScope()
        drawScope.draw(
            density = Density(1f),
            layoutDirection = LayoutDirection.Rtl,
            canvas = ComposeCanvas(Canvas(targetBitmap)),
            size = Size(ANIM_WIDTH.toFloat(), ANIM_HEIGHT.toFloat()),
        ) {
            with(drawablePainter) {
                draw(size = size, alpha = HALF_ALPHA, colorFilter = ColorFilter.tint(Color.Blue))
            }
        }
        val fakeDrawable = drawablePainter.drawable as FakeAnimatableDrawable
        assertEquals(EXPECTED_HALF_ALPHA_INT, fakeDrawable.lastAlpha)
        assertNotNull(fakeDrawable.lastColorFilter)
        assertTrue(fakeDrawable.drawCount > 0)

        drawablePainter.onForgotten()
        assertFalse(drawablePainter.isAnimationRunning)
        assertNull(drawablePainter.drawable.callback)
    }

    @Test
    fun androidLifecycleObserverMapsLifecycleTransitionsAccurately() {
        val owner =
            TestLifecycleOwner(
                initialState = Lifecycle.State.CREATED,
                coroutineDispatcher = Dispatchers.Unconfined,
            )
        val state = GlideLifecycleState(GlideLifecycleStatus.STARTED)
        val observer = attachAndroidLifecycleObserver(owner.lifecycle, state)
        try {
            assertEquals(GlideLifecycleStatus.STOPPED, state.status)
            assertFalse(state.isStarted)
            assertFalse(state.isStartedFlow.value)

            owner.handleLifecycleEvent(Lifecycle.Event.ON_START)
            assertEquals(GlideLifecycleStatus.STARTED, state.status)
            assertTrue(state.isStarted)
            assertTrue(state.isStartedFlow.value)

            owner.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            assertTrue(state.isStarted)

            owner.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            assertTrue(state.isStarted)

            owner.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            assertEquals(GlideLifecycleStatus.STOPPED, state.status)
            assertFalse(state.isStarted)
            assertFalse(state.isStartedFlow.value)
        } finally {
            owner.lifecycle.removeObserver(observer)
        }
    }

    private class FakeAnimatableDrawable(private val width: Int, private val height: Int) :
        Drawable(), Animatable {
        private var running: Boolean = false
        var lastAlpha: Int = 255
        var lastColorFilter: AndroidColorFilter? = null
        var drawCount: Int = 0

        override fun getIntrinsicWidth(): Int = width

        override fun getIntrinsicHeight(): Int = height

        override fun draw(canvas: Canvas) {
            drawCount++
        }

        override fun setAlpha(alpha: Int) {
            lastAlpha = alpha
        }

        override fun setColorFilter(colorFilter: AndroidColorFilter?) {
            lastColorFilter = colorFilter
        }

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
        private const val BITMAP_WIDTH = 32
        private const val BITMAP_HEIGHT = 18
        private const val DRAWABLE_BMP_W = 16
        private const val DRAWABLE_BMP_H = 12
        private const val ANIM_WIDTH = 48
        private const val ANIM_HEIGHT = 24
        private const val HALF_ALPHA = 0.5f
        private const val EXPECTED_HALF_ALPHA_INT = 128
    }
}
