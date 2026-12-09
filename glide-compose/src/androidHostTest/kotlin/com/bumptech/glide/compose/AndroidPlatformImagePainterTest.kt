package com.bumptech.glide.compose

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.ColorFilter as AndroidColorFilter
import android.graphics.ImageDecoder
import android.graphics.PixelFormat
import android.graphics.Rect as AndroidRect
import android.graphics.drawable.Animatable
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.VectorDrawable
import android.graphics.drawable.shapes.RectShape
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.RememberObserver
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas as ComposeCanvas
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.DefaultAlpha
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.Vertices
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.testing.TestLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.core.AndroidPlatformImage
import com.bumptech.glide.core.AndroidPlatformImageResource
import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.gifdecoder.CoreGifFrame
import com.bumptech.glide.core.gifdecoder.CoreGifHeaderParser
import com.bumptech.glide.core.gifdecoder.GifFrameBuffer
import com.bumptech.glide.core.load.engine.cache.LruCoreMemoryCache
import com.bumptech.glide.core.signature.CoreObjectKey
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import okio.Buffer
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidPlatformImagePainterTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun filterQualityPropagatesIntoBitmapImageBitmapDrawableAndAndroidDrawablePainter() {
        val bitmap = Bitmap.createBitmap(BMP_WIDTH, BMP_HEIGHT, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(AndroidColor.CYAN)
        val bitmapImage = AndroidPlatformImage.BitmapImage(bitmap)
        val bitmapDrawableImage =
            AndroidPlatformImage.DrawableImage(BitmapDrawable(context.resources, bitmap))
        val qualities =
            listOf(FilterQuality.None, FilterQuality.Low, FilterQuality.Medium, FilterQuality.High)

        for (quality in qualities) {
            val expectedFilterBitmap = quality != FilterQuality.None
            val expectedAndroidPaintQuality =
                if (quality == FilterQuality.None) FilterQuality.None else FilterQuality.Low

            val imagePainter = assertIs<BitmapPainter>(bitmapImage.toPainter(quality))
            val imageCanvas = RecordingComposeCanvas()
            AndroidPainterTestSupport.drawCompose(imagePainter, imageCanvas, Size(DRAW_W, DRAW_H))
            assertEquals(1, imageCanvas.drawImageRectCount)
            assertEquals(expectedAndroidPaintQuality, imageCanvas.lastFilterQuality)

            val drawablePainter = assertIs<BitmapPainter>(bitmapDrawableImage.toPainter(quality))
            val drawableCanvas = RecordingComposeCanvas()
            AndroidPainterTestSupport.drawCompose(
                drawablePainter,
                drawableCanvas,
                Size(DRAW_W, DRAW_H),
            )
            assertEquals(1, drawableCanvas.drawImageRectCount)
            assertEquals(expectedAndroidPaintQuality, drawableCanvas.lastFilterQuality)

            val customDrawable = RecordingCustomDrawable(BMP_WIDTH, BMP_HEIGHT)
            val customPainter =
                assertIs<AndroidDrawablePainter>(
                    AndroidPlatformImage.DrawableImage(customDrawable).toPainter(quality)
                )
            assertEquals(quality, customPainter.filterQuality)
            AndroidPainterTestSupport.drawDrawable(customPainter, Size(DRAW_W, DRAW_H))
            assertEquals(listOf(expectedFilterBitmap), customDrawable.filterBitmapCalls)
            assertEquals(expectedFilterBitmap, customDrawable.isFilterBitmap)
        }

        // Default 0-arg toPainter() uses DrawScope.DefaultFilterQuality (Low).
        val defaultCanvas = RecordingComposeCanvas()
        AndroidPainterTestSupport.drawCompose(
            bitmapImage.toPainter(),
            defaultCanvas,
            Size(DRAW_W, DRAW_H),
        )
        assertEquals(FilterQuality.Low, defaultCanvas.lastFilterQuality)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.LEGACY)
    fun hardwareBitmapOnApi28PlusPassesStraightToBitmapPainterWithoutCopiesOrSoftwareDraws() {
        assertTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
        val hardwareBitmap = Bitmap.createBitmap(BMP_WIDTH, BMP_HEIGHT, Bitmap.Config.HARDWARE)
        assertTrue(hardwareBitmap.isHardwareConfig())

        val bitmapPainter =
            assertIs<BitmapPainter>(
                AndroidPlatformImage.BitmapImage(hardwareBitmap).toPainter(FilterQuality.High)
            )
        assertEquals(Size(BMP_WIDTH.toFloat(), BMP_HEIGHT.toFloat()), bitmapPainter.intrinsicSize)

        val canvasA = RecordingComposeCanvas()
        AndroidPainterTestSupport.drawCompose(bitmapPainter, canvasA, Size(DRAW_W, DRAW_H))
        assertEquals(1, canvasA.drawImageRectCount)
        assertEquals(FilterQuality.Low, canvasA.lastFilterQuality)
        val drawnImageA = assertNotNull(canvasA.lastImage)
        assertEquals(ImageBitmapConfig.Gpu, drawnImageA.config)
        assertSame(hardwareBitmap, drawnImageA.asAndroidBitmap())

        // BitmapDrawable wrapping a HARDWARE bitmap routes straight to BitmapPainter.
        val hardwareDrawable = BitmapDrawable(context.resources, hardwareBitmap)
        val drawablePainter =
            assertIs<BitmapPainter>(
                AndroidPlatformImage.DrawableImage(hardwareDrawable).toPainter(FilterQuality.Medium)
            )
        val canvasB = RecordingComposeCanvas()
        AndroidPainterTestSupport.drawCompose(drawablePainter, canvasB, Size(DRAW_W, DRAW_H))
        assertEquals(1, canvasB.drawImageRectCount)
        assertEquals(FilterQuality.Low, canvasB.lastFilterQuality)
        val drawnImageB = assertNotNull(canvasB.lastImage)
        assertEquals(ImageBitmapConfig.Gpu, drawnImageB.config)
        assertSame(hardwareBitmap, drawnImageB.asAndroidBitmap())

        // Recycled HARDWARE bitmaps and null BitmapDrawable bitmaps degrade safely.
        hardwareBitmap.recycle()
        assertFalse(AndroidPlatformImage.BitmapImage(hardwareBitmap).toPainter() is BitmapPainter)
        assertFalse(
            AndroidPlatformImage.DrawableImage(hardwareDrawable).toPainter() is BitmapPainter
        )
        val emptyBitmapDrawable = BitmapDrawable(context.resources, null as Bitmap?)
        assertIs<EmptyPlatformImagePainter>(
            AndroidPlatformImage.DrawableImage(emptyBitmapDrawable).toPainter()
        )
    }

    @Test
    fun gifFrameBufferToImageBitmapRejectsInvalidSizesAndOverflow() {
        assertNull(
            gifFrameBufferToImageBitmap(
                GifFrameBuffer(width = 0, height = GIF_DIM, pixels = IntArray(0), hasAlpha = false)
            )
        )
        assertNull(
            gifFrameBufferToImageBitmap(
                GifFrameBuffer(width = GIF_DIM, height = 0, pixels = IntArray(0), hasAlpha = false)
            )
        )
        assertNull(
            gifFrameBufferToImageBitmap(
                GifFrameBuffer(width = -1, height = GIF_DIM, pixels = IntArray(0), hasAlpha = false)
            )
        )
        assertNull(
            gifFrameBufferToImageBitmap(
                GifFrameBuffer(
                    width = GIF_DIM,
                    height = GIF_DIM,
                    pixels = IntArray(UNDERSIZED_PIXELS),
                    hasAlpha = false,
                )
            )
        )
        assertNull(
            gifFrameBufferToImageBitmap(
                GifFrameBuffer(
                    width = LARGE_OVERFLOW_DIM,
                    height = LARGE_OVERFLOW_DIM,
                    pixels = IntArray(GIF_DIM * GIF_DIM),
                    hasAlpha = false,
                )
            )
        )
    }

    @Test
    fun gifFrameBufferToImageBitmapPreservesAlphaAndPixelAccuracy() {
        val alphaPixels =
            intArrayOf(
                AndroidColor.RED,
                AndroidColor.GREEN,
                AndroidColor.BLUE,
                AndroidColor.TRANSPARENT,
            )
        val alphaBitmap =
            assertNotNull(
                gifFrameBufferToImageBitmap(
                    GifFrameBuffer(
                        width = GIF_DIM,
                        height = GIF_DIM,
                        pixels = alphaPixels,
                        hasAlpha = true,
                    )
                )
            )
        assertEquals(GIF_DIM, alphaBitmap.width)
        assertEquals(GIF_DIM, alphaBitmap.height)
        assertTrue(alphaBitmap.hasAlpha)
        assertTrue(alphaBitmap.asAndroidBitmap().hasAlpha())
        val readAlpha = IntArray(GIF_DIM * GIF_DIM)
        alphaBitmap.readPixels(readAlpha)
        assertContentEquals(alphaPixels, readAlpha)
        assertEquals(AndroidColor.TRANSPARENT, alphaBitmap.asAndroidBitmap().getPixel(1, 1))

        val opaquePixels =
            intArrayOf(
                AndroidColor.YELLOW,
                AndroidColor.CYAN,
                AndroidColor.MAGENTA,
                AndroidColor.WHITE,
            )
        val opaqueBitmap =
            assertNotNull(
                gifFrameBufferToImageBitmap(
                    GifFrameBuffer(
                        width = GIF_DIM,
                        height = GIF_DIM,
                        pixels = opaquePixels + intArrayOf(AndroidColor.BLACK),
                        hasAlpha = false,
                    )
                )
            )
        assertFalse(opaqueBitmap.hasAlpha)
        assertFalse(opaqueBitmap.asAndroidBitmap().hasAlpha())
        val readOpaque = IntArray(GIF_DIM * GIF_DIM)
        opaqueBitmap.readPixels(readOpaque)
        assertContentEquals(opaquePixels, readOpaque)
    }

    @Test
    fun androidDrawablePainterClampsNegativeZeroAndNaNBoundsAndRendersFillBoundsSafely() {
        val negativeIntrinsic = RecordingCustomDrawable(width = -1, height = -1)
        val negativePainter =
            assertIs<AndroidDrawablePainter>(
                AndroidPlatformImage.DrawableImage(negativeIntrinsic).toPainter()
            )
        assertEquals(Size.Unspecified, negativePainter.intrinsicSize)
        assertEquals(AndroidRect(0, 0, 0, 0), negativeIntrinsic.bounds)

        val zeroIntrinsic = RecordingCustomDrawable(width = 0, height = 0)
        val zeroPainter =
            assertIs<AndroidDrawablePainter>(
                AndroidPlatformImage.DrawableImage(zeroIntrinsic).toPainter()
            )
        assertEquals(Size.Unspecified, zeroPainter.intrinsicSize)
        assertEquals(
            Size.Unspecified,
            AndroidPlatformImage.DrawableImage(RecordingCustomDrawable(BMP_WIDTH, 0))
                .toPainter()
                .intrinsicSize,
        )

        AndroidPainterTestSupport.drawDrawable(zeroPainter, Size(0f, DRAW_H))
        AndroidPainterTestSupport.drawDrawable(zeroPainter, Size(DRAW_W, 0f))
        AndroidPainterTestSupport.drawDrawable(zeroPainter, Size.Zero)
        assertEquals(0, zeroIntrinsic.drawCount)

        AndroidPainterTestSupport.drawDrawable(zeroPainter, Size(SUBPIXEL_SIZE, SUBPIXEL_SIZE))
        assertEquals(1, zeroIntrinsic.drawCount)
        assertEquals(AndroidRect(0, 0, 0, 0), zeroIntrinsic.bounds)

        AndroidPainterTestSupport.drawForTestWithSize(zeroPainter, Size(Float.NaN, Float.NaN))
        assertEquals(AndroidRect(0, 0, 0, 0), zeroIntrinsic.bounds)
        AndroidPainterTestSupport.drawForTestWithSize(
            zeroPainter,
            Size(Float.POSITIVE_INFINITY, NEGATIVE_DIM),
        )
        assertEquals(AndroidRect(0, 0, 0, 0), zeroIntrinsic.bounds)
        AndroidPainterTestSupport.drawForTestWithSize(zeroPainter, Size(NEGATIVE_DIM, POSITIVE_DIM))
        assertEquals(AndroidRect(0, 0, 0, POSITIVE_DIM.toInt()), zeroIntrinsic.bounds)

        val fillBoundsDrawable = RecordingCustomDrawable(width = 0, height = 0)
        AndroidPainterTestSupport.renderComposeView {
            Image(
                painter = AndroidPlatformImage.DrawableImage(fillBoundsDrawable).toPainter(),
                contentDescription = "fill-bounds-zero-intrinsic",
                modifier = Modifier.size(VIEW_SIZE_DP.dp),
                contentScale = ContentScale.FillBounds,
            )
        }
        assertTrue(fillBoundsDrawable.drawCount > 0)
        assertTrue(fillBoundsDrawable.bounds.width() > 0)
        assertTrue(fillBoundsDrawable.bounds.height() > 0)
    }

    @Test
    fun androidDrawablePainterPropagatesAlphaColorFilterAndLtrRtlLayoutDirection() {
        val drawable = RecordingCustomDrawable(BMP_WIDTH, BMP_HEIGHT)
        val painter =
            assertIs<AndroidDrawablePainter>(
                AndroidPlatformImage.DrawableImage(drawable).toPainter()
            )

        AndroidPainterTestSupport.drawDrawable(
            painter = painter,
            size = Size(DRAW_W, DRAW_H),
            alpha = HALF_ALPHA,
            colorFilter = ColorFilter.tint(Color.Red),
            layoutDirection = LayoutDirection.Rtl,
        )
        assertEquals(EXPECTED_HALF_ALPHA_INT, drawable.lastAlpha)
        assertNotNull(drawable.lastColorFilter)
        assertEquals(View.LAYOUT_DIRECTION_RTL, drawable.layoutDirection)

        AndroidPainterTestSupport.drawDrawable(
            painter = painter,
            size = Size(DRAW_W, DRAW_H),
            alpha = OVERSHOOT_ALPHA,
            colorFilter = null,
            layoutDirection = LayoutDirection.Ltr,
        )
        assertEquals(MAX_ALPHA_INT, drawable.lastAlpha)
        assertNull(drawable.lastColorFilter)
        assertEquals(View.LAYOUT_DIRECTION_LTR, drawable.layoutDirection)

        AndroidPainterTestSupport.drawDrawable(
            painter = painter,
            size = Size(DRAW_W, DRAW_H),
            alpha = Float.NaN,
            colorFilter = null,
            layoutDirection = LayoutDirection.Ltr,
        )
        assertEquals(MAX_ALPHA_INT, drawable.lastAlpha)

        AndroidPainterTestSupport.drawDrawable(
            painter = painter,
            size = Size(DRAW_W, DRAW_H),
            alpha = NEGATIVE_ALPHA,
            colorFilter = null,
            layoutDirection = LayoutDirection.Ltr,
        )
        assertEquals(0, drawable.lastAlpha)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidDrawableAndGifPainterBridgeTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun androidDrawablePainterTokenScopedHandlerCleansCallbacksWithoutTouchingOtherDrawables() {
        val drawableA = RecordingCustomDrawable(BMP_WIDTH, BMP_HEIGHT)
        val drawableB = RecordingCustomDrawable(BMP_WIDTH, BMP_HEIGHT)
        val drawableC = RecordingCustomDrawable(BMP_WIDTH, BMP_HEIGHT)
        val painterA = AndroidDrawablePainter(drawableA)
        val painterB = AndroidDrawablePainter(drawableB)
        val painterC = AndroidDrawablePainter(drawableC)

        painterA.onRemembered()
        painterB.onRemembered()
        painterC.onRemembered()

        var ranA1 = 0
        var ranA2 = 0
        var ranB = 0
        var ranC = 0
        var ranUnrelated = 0

        val rA1 = Runnable { ranA1++ }
        val rA2 = Runnable { ranA2++ }
        val rB = Runnable { ranB++ }
        val rC = Runnable { ranC++ }
        val rUnrelated = Runnable { ranUnrelated++ }
        val triggerTime = SystemClock.uptimeMillis() + HANDLER_DELAY_MS

        drawableA.scheduleSelf(rA1, triggerTime)
        drawableA.scheduleSelf(rA2, triggerTime)
        drawableB.scheduleSelf(rB, triggerTime)
        drawableC.scheduleSelf(rC, triggerTime)
        Handler(Looper.getMainLooper()).postAtTime(rUnrelated, triggerTime)

        drawableA.unscheduleSelf(rA1)
        painterA.onForgotten()
        painterC.onAbandoned()

        assertNull(drawableA.callback)
        assertNull(drawableC.callback)
        assertNotNull(drawableB.callback)
        assertFalse(drawableA.isVisible)
        assertFalse(drawableC.isVisible)

        shadowOf(Looper.getMainLooper()).idleFor(HANDLER_DELAY_MS * 2, TimeUnit.MILLISECONDS)

        assertEquals(0, ranA1)
        assertEquals(0, ranA2)
        assertEquals(0, ranC)
        assertEquals(1, ranB)
        assertEquals(1, ranUnrelated)

        drawableB.setIntrinsicDimensions(UPDATED_W, UPDATED_H)
        drawableB.invalidateSelf()
        assertEquals(Size(UPDATED_W.toFloat(), UPDATED_H.toFloat()), painterB.intrinsicSize)

        painterB.onForgotten()
        drawableB.setIntrinsicDimensions(BMP_WIDTH, BMP_HEIGHT)
        drawableB.invalidateSelf()
        assertEquals(Size(UPDATED_W.toFloat(), UPDATED_H.toFloat()), painterB.intrinsicSize)
    }

    @Test
    fun vectorAndAnimatedImageAndColorDrawablesConvertCleanlyWithZeroAccompanist() {
        assertFailsWith<ClassNotFoundException> {
            Class.forName(
                listOf("com", "google", "accompanist", "drawablepainter", "DrawablePainter")
                    .joinToString("."),
                false,
                AndroidDrawableAndGifPainterBridgeTest::class.java.classLoader,
            )
        }

        val vectorDrawable = VectorDrawable()
        val vectorPainter =
            assertIs<AndroidDrawablePainter>(
                AndroidPlatformImage.DrawableImage(vectorDrawable).toPainter(FilterQuality.High)
            )
        assertIs<VectorDrawable>(vectorPainter.drawable)
        vectorPainter.onRemembered()
        AndroidPainterTestSupport.drawDrawable(vectorPainter, Size(DRAW_W, DRAW_H))
        vectorPainter.onForgotten()

        val animatedImageDrawable = AnimatedImageDrawable()
        val animatedImagePainter =
            assertIs<AndroidDrawablePainter>(
                AndroidPlatformImage.DrawableImage(animatedImageDrawable).toPainter()
            )
        assertIs<AnimatedImageDrawable>(animatedImagePainter.drawable)
        animatedImagePainter.onRemembered()
        animatedImagePainter.stopAnimation()
        animatedImagePainter.onAbandoned()

        val colorPainter =
            assertIs<ColorPainter>(
                AndroidPlatformImage.DrawableImage(ColorDrawable(AndroidColor.MAGENTA)).toPainter()
            )
        assertEquals(Color.Magenta, colorPainter.color)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun nonAnimatableStatefulDrawablesIsolateMutatedStateAndCallbacksAcrossPainters() {
        val vectorDrawable = VectorDrawable()
        val gradientDrawable =
            GradientDrawable().apply {
                setColor(AndroidColor.GREEN)
                setSize(BMP_WIDTH, BMP_HEIGHT)
            }
        val shapeDrawable =
            ShapeDrawable(RectShape()).apply {
                intrinsicWidth = BMP_WIDTH
                intrinsicHeight = BMP_HEIGHT
                paint.color = AndroidColor.BLUE
            }
        val layerDrawable =
            LayerDrawable(arrayOf(ColorDrawable(AndroidColor.RED), GradientDrawable())).apply {
                setBounds(0, 0, BMP_WIDTH, BMP_HEIGHT)
            }

        for (sourceDrawable in
            listOf<Drawable>(vectorDrawable, gradientDrawable, shapeDrawable, layerDrawable)) {
            AndroidPainterTestSupport.verifyStatefulDrawableIsolation(sourceDrawable)
        }
        AndroidPainterTestSupport.verifyShapeDrawablePixelIsolation(shapeDrawable)
    }

    @Test
    fun uncloneableCustomDrawableIsolatesCallbacksAndDrawStateAcrossPainters() {
        val sharedDrawable = RecordingCustomDrawable(BMP_WIDTH, BMP_HEIGHT)
        val image = AndroidPlatformImage.DrawableImage(sharedDrawable)
        val p1 = assertIs<AndroidDrawablePainter>(image.toPainter(FilterQuality.High))
        val p2 = assertIs<AndroidDrawablePainter>(image.toPainter(FilterQuality.None))
        assertSame(sharedDrawable, p1.drawable)
        assertSame(sharedDrawable, p2.drawable)

        p1.onRemembered()
        p2.onRemembered()
        assertNotNull(sharedDrawable.callback)
        assertTrue(sharedDrawable.isVisible)

        // Draw p1 with non-default alpha/tint/RTL, then p2 with defaults (Compose skips apply*).
        AndroidPainterTestSupport.drawDrawable(
            painter = p1,
            size = Size(SMALL_DRAW_DIM, SMALL_DRAW_DIM),
            alpha = HALF_ALPHA,
            colorFilter = ColorFilter.tint(Color.Red),
            layoutDirection = LayoutDirection.Rtl,
        )
        assertEquals(EXPECTED_HALF_ALPHA_INT, sharedDrawable.lastAlpha)
        assertNotNull(sharedDrawable.lastColorFilter)
        assertEquals(View.LAYOUT_DIRECTION_RTL, sharedDrawable.layoutDirection)

        AndroidPainterTestSupport.drawDrawable(
            painter = p2,
            size = Size(DRAW_W, DRAW_H),
            alpha = DefaultAlpha,
            colorFilter = null,
            layoutDirection = LayoutDirection.Ltr,
        )
        assertEquals(MAX_ALPHA_INT, sharedDrawable.lastAlpha)
        assertNull(sharedDrawable.lastColorFilter)
        assertEquals(View.LAYOUT_DIRECTION_LTR, sharedDrawable.layoutDirection)
        assertFalse(sharedDrawable.isFilterBitmap)

        // Re-drawing p1 with its unchanged non-default attributes must restore p1's state.
        AndroidPainterTestSupport.drawDrawable(
            painter = p1,
            size = Size(SMALL_DRAW_DIM, SMALL_DRAW_DIM),
            alpha = HALF_ALPHA,
            colorFilter = ColorFilter.tint(Color.Red),
            layoutDirection = LayoutDirection.Rtl,
        )
        assertEquals(EXPECTED_HALF_ALPHA_INT, sharedDrawable.lastAlpha)
        assertNotNull(sharedDrawable.lastColorFilter)
        assertEquals(View.LAYOUT_DIRECTION_RTL, sharedDrawable.layoutDirection)
        assertTrue(sharedDrawable.isFilterBitmap)

        // Invalidation notifies both remembered painters, and forgetting p1 preserves p2.
        sharedDrawable.setIntrinsicDimensions(UPDATED_W, UPDATED_H)
        sharedDrawable.invalidateSelf()
        assertEquals(Size(UPDATED_W.toFloat(), UPDATED_H.toFloat()), p1.intrinsicSize)
        assertEquals(Size(UPDATED_W.toFloat(), UPDATED_H.toFloat()), p2.intrinsicSize)

        p1.onForgotten()
        assertNotNull(sharedDrawable.callback)
        assertTrue(sharedDrawable.isVisible)
        sharedDrawable.setIntrinsicDimensions(BMP_WIDTH, BMP_HEIGHT)
        sharedDrawable.invalidateSelf()
        assertEquals(Size(BMP_WIDTH.toFloat(), BMP_HEIGHT.toFloat()), p2.intrinsicSize)

        p2.onForgotten()
        assertNull(sharedDrawable.callback)
        assertFalse(sharedDrawable.isVisible)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun preRememberAnimatedImageDrawableIsolatesLifecycleAcrossTwoPainters() {
        val gifBytes = GifBytesTestBuilder.buildThreeFrameDisposalPreviousGif()
        val source = ImageDecoder.createSource(ByteBuffer.wrap(gifBytes))
        val animatedDrawable = assertIs<AnimatedImageDrawable>(ImageDecoder.decodeDrawable(source))
        val image = AndroidPlatformImage.DrawableImage(animatedDrawable)

        val p1 = assertIs<AndroidDrawablePainter>(image.toPainter(FilterQuality.High))
        val p2 = assertIs<AndroidDrawablePainter>(image.toPainter(FilterQuality.Low))
        p1.onRemembered()
        p2.onRemembered()
        assertTrue(p1.isAnimationRunning)
        assertTrue(p2.isAnimationRunning)
        assertNotNull(animatedDrawable.callback)

        p1.stopAnimation()
        assertFalse(p1.isAnimationRunning)
        assertTrue(p2.isAnimationRunning)
        assertTrue(animatedDrawable.isRunning)

        p1.onForgotten()
        assertTrue(p2.isAnimationRunning)
        assertTrue(animatedDrawable.isRunning)
        assertTrue(animatedDrawable.isVisible)
        assertNotNull(animatedDrawable.callback)

        p2.onForgotten()
        assertFalse(p2.isAnimationRunning)
        assertFalse(animatedDrawable.isRunning)
        assertFalse(animatedDrawable.isVisible)
        assertNull(animatedDrawable.callback)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun decodedAnimatedImageDrawableAnimatesThroughAndroidDrawablePainter() {
        val gifBytes = GifBytesTestBuilder.buildThreeFrameDisposalPreviousGif()
        val source = ImageDecoder.createSource(ByteBuffer.wrap(gifBytes))
        val decoded = ImageDecoder.decodeDrawable(source)
        val animatedDrawable = assertIs<AnimatedImageDrawable>(decoded)
        val painter =
            assertIs<AndroidDrawablePainter>(
                AndroidPlatformImage.DrawableImage(animatedDrawable).toPainter(FilterQuality.High)
            )
        assertEquals(Size(FOUR_DIM.toFloat(), FOUR_DIM.toFloat()), painter.intrinsicSize)
        painter.onRemembered()
        assertTrue(painter.isAnimationRunning)
        painter.stopAnimation()
        assertFalse(painter.isAnimationRunning)
        painter.onForgotten()
        assertNull(painter.drawable.callback)
    }

    @Test
    fun gifLikeDrawableAndCoreCachedBitmapsAreNeverRecycledOnForgottenOrAbandoned() {
        val cache = LruCoreMemoryCache(CACHE_CAPACITY_BYTES)
        val cachedBmp = Bitmap.createBitmap(BMP_WIDTH, BMP_HEIGHT, Bitmap.Config.ARGB_8888)
        val cachedDrawableBmp = Bitmap.createBitmap(BMP_WIDTH, BMP_HEIGHT, Bitmap.Config.ARGB_8888)
        val gifFrameBmp = Bitmap.createBitmap(BMP_WIDTH, BMP_HEIGHT, Bitmap.Config.ARGB_8888)

        val bmpImage = AndroidPlatformImage.BitmapImage(cachedBmp)
        val drawableBmpImage =
            AndroidPlatformImage.DrawableImage(BitmapDrawable(context.resources, cachedDrawableBmp))
        val gifDrawable = FakeGifLikeDrawable(gifFrameBmp)
        val gifImage = AndroidPlatformImage.DrawableImage(gifDrawable)

        cache.put(CoreObjectKey("bmp"), AndroidPlatformImageResource(bmpImage))
        cache.put(CoreObjectKey("drawable-bmp"), AndroidPlatformImageResource(drawableBmpImage))
        cache.put(CoreObjectKey("gif-like"), AndroidPlatformImageResource(gifImage))

        val p1 = bmpImage.toPainter()
        val p2 = drawableBmpImage.toPainter()
        val p3 = assertIs<AndroidDrawablePainter>(gifImage.toPainter(FilterQuality.Medium))

        p3.onRemembered()
        assertTrue(p3.isAnimationRunning)
        assertTrue(gifDrawable.isVisible)
        assertEquals(1, gifDrawable.startCount)
        assertTrue(gifDrawable.setVisibleHistory.contains(true to true))
        AndroidPainterTestSupport.drawDrawable(p3, Size(DRAW_W, DRAW_H))
        assertTrue(gifDrawable.drawCount > 0)

        (p1 as? RememberObserver)?.onForgotten()
        (p2 as? RememberObserver)?.onAbandoned()
        p3.onForgotten()

        assertFalse(p3.isAnimationRunning)
        assertFalse(gifDrawable.isVisible)
        assertNull(gifDrawable.callback)
        assertEquals(1, gifDrawable.stopCount)
        assertTrue(gifDrawable.setVisibleHistory.contains(false to false))
        assertFalse(cachedBmp.isRecycled)
        assertFalse(cachedDrawableBmp.isRecycled)
        assertFalse(gifFrameBmp.isRecycled)

        p3.onRemembered()
        assertTrue(p3.isAnimationRunning)
        p3.onAbandoned()
        assertFalse(p3.isAnimationRunning)
        assertFalse(gifFrameBmp.isRecycled)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun coreGifDecoderBytesBridgePlaysMultiFrameGifOnAndroidWithDisposalAndFilterQuality() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val frameClock = TestFrameClock()
            val scope = CoroutineScope(dispatcher + SupervisorJob() + frameClock)
            try {
                assertNull(ByteArray(0).toGifAnimatedImagePainter(scope))
                assertNull(byteArrayOf(1, 2, INVALID_GIF_BYTE).toGifAnimatedImagePainter(scope))

                val gifBytes = GifBytesTestBuilder.buildThreeFrameDisposalPreviousGif()
                var ended = 0
                val lifecycle = GlideLifecycleState(GlideLifecycleStatus.STARTED)
                val painter =
                    assertNotNull(
                        gifBytes.toGifAnimatedImagePainter(
                            scope = scope,
                            lifecycleState = lifecycle,
                            filterQuality = FilterQuality.High,
                            onAnimationEnd = { ended++ },
                        )
                    )
                assertEquals(Size(FOUR_DIM.toFloat(), FOUR_DIM.toFloat()), painter.intrinsicSize)
                assertFramePixel(painter, FilterQuality.High, 0, 0, AndroidColor.RED)

                painter.onRemembered()
                testScheduler.runCurrent()
                frameClock.sendFrame()
                testScheduler.runCurrent()

                AndroidPainterTestSupport.advanceAndRun(this, frameClock, GIF_DELAY_MS)
                assertEquals(1, painter.currentFrameIndex)
                assertFramePixel(painter, FilterQuality.High, 1, 1, AndroidColor.BLUE)

                AndroidPainterTestSupport.advanceAndRun(this, frameClock, GIF_DELAY_MS)
                assertEquals(2, painter.currentFrameIndex)
                assertFramePixel(painter, FilterQuality.High, 0, 0, AndroidColor.GREEN)
                assertFramePixel(painter, FilterQuality.High, 1, 1, AndroidColor.RED)

                lifecycle.stop()
                testScheduler.runCurrent()
                assertFalse(painter.isAnimationRunning)
                frameClock.advanceTimeOnly(PAUSE_TIME_MS * NANOS_PER_MS)
                testScheduler.runCurrent()
                assertEquals(2, painter.currentFrameIndex)

                lifecycle.start()
                testScheduler.runCurrent()
                frameClock.sendFrame()
                testScheduler.runCurrent()
                repeat(FOUR_FRAMES) {
                    AndroidPainterTestSupport.advanceAndRun(this, frameClock, GIF_DELAY_MS)
                }
                assertFalse(painter.isAnimationRunning)
                assertEquals(2, painter.completedLoops)
                assertEquals(1, ended)

                painter.onForgotten()
                assertTrue(painter.isDisposed)
            } finally {
                scope.coroutineContext[Job]?.cancel()
            }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun borrowedCoreGifDecoderBridgePreservesSharedDecoderOnAbandoned() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val frameClock = TestFrameClock()
        val scope = CoroutineScope(dispatcher + SupervisorJob() + frameClock)
        try {
            val gifBytes = GifBytesTestBuilder.buildThreeFrameDisposalPreviousGif()
            val header = CoreGifHeaderParser().setData(gifBytes).parseHeader()
            val sharedDecoder = CoreGifDecoder(header, gifBytes)
            val borrowedPainter =
                sharedDecoder.toAnimatedImagePainter(
                    scope = scope,
                    filterQuality = FilterQuality.None,
                    ownsDecoder = false,
                )
            borrowedPainter.onRemembered()
            testScheduler.runCurrent()
            borrowedPainter.onAbandoned()
            assertTrue(borrowedPainter.isDisposed)
            assertEquals(THREE_FRAMES, sharedDecoder.frameCount)
            sharedDecoder.clear()
        } finally {
            scope.coroutineContext[Job]?.cancel()
        }
    }

    private fun assertFramePixel(
        painter: AnimatedImagePainter,
        expectedQuality: FilterQuality,
        x: Int,
        y: Int,
        expectedArgb: Int,
    ) {
        val canvas = RecordingComposeCanvas()
        AndroidPainterTestSupport.drawCompose(painter, canvas, Size(DRAW_W, DRAW_H))
        val expectedAndroidPaintQuality =
            if (expectedQuality == FilterQuality.None) FilterQuality.None else FilterQuality.Low
        assertEquals(expectedAndroidPaintQuality, canvas.lastFilterQuality)
        assertEquals(expectedArgb, assertNotNull(canvas.lastImage).asAndroidBitmap().getPixel(x, y))
    }
}

private object AndroidPainterTestSupport {
    fun drawCompose(painter: Painter, canvas: ComposeCanvas, size: Size) {
        CanvasDrawScope().draw(
            density = Density(1f),
            layoutDirection = LayoutDirection.Ltr,
            canvas = canvas,
            size = size,
        ) {
            with(painter) { draw(size = size) }
        }
    }

    fun drawDrawable(
        painter: AndroidDrawablePainter,
        size: Size,
        alpha: Float = DefaultAlpha,
        colorFilter: ColorFilter? = null,
        layoutDirection: LayoutDirection = LayoutDirection.Ltr,
    ) {
        val backing =
            Bitmap.createBitmap(DRAW_BACKING_DIM, DRAW_BACKING_DIM, Bitmap.Config.ARGB_8888)
        CanvasDrawScope().draw(
            density = Density(1f),
            layoutDirection = layoutDirection,
            canvas = ComposeCanvas(AndroidCanvas(backing)),
            size = size,
        ) {
            with(painter) { draw(size = size, alpha = alpha, colorFilter = colorFilter) }
        }
    }

    fun drawDrawableToBitmap(
        painter: AndroidDrawablePainter,
        size: Size,
        alpha: Float = DefaultAlpha,
        colorFilter: ColorFilter? = null,
        layoutDirection: LayoutDirection = LayoutDirection.Ltr,
    ): Bitmap {
        val backing =
            Bitmap.createBitmap(size.width.toInt(), size.height.toInt(), Bitmap.Config.ARGB_8888)
        CanvasDrawScope().draw(
            density = Density(1f),
            layoutDirection = layoutDirection,
            canvas = ComposeCanvas(AndroidCanvas(backing)),
            size = size,
        ) {
            with(painter) { draw(size = size, alpha = alpha, colorFilter = colorFilter) }
        }
        return backing
    }

    fun verifyStatefulDrawableIsolation(sourceDrawable: Drawable) {
        val image = AndroidPlatformImage.DrawableImage(sourceDrawable)
        val p1 = assertIs<AndroidDrawablePainter>(image.toPainter(FilterQuality.High))
        val p2 = assertIs<AndroidDrawablePainter>(image.toPainter(FilterQuality.None))
        assertNotSame(sourceDrawable, p1.drawable)
        assertNotSame(sourceDrawable, p2.drawable)
        assertNotSame(p1.drawable, p2.drawable)

        p1.onRemembered()
        p2.onRemembered()
        assertNotNull(p1.drawable.callback)
        assertNotNull(p2.drawable.callback)
        assertNotSame(p1.drawable.callback, p2.drawable.callback)

        drawDrawable(
            painter = p1,
            size = Size(SMALL_DRAW_DIM, SMALL_DRAW_DIM),
            alpha = HALF_ALPHA,
            colorFilter = ColorFilter.tint(Color.Red),
            layoutDirection = LayoutDirection.Rtl,
        )
        drawDrawable(
            painter = p2,
            size = Size(DRAW_W, DRAW_H),
            alpha = DefaultAlpha,
            colorFilter = null,
            layoutDirection = LayoutDirection.Ltr,
        )

        assertEquals(MAX_ALPHA_INT, p2.drawable.alpha)
        assertNull(p2.drawable.colorFilter)
        assertEquals(View.LAYOUT_DIRECTION_LTR, p2.drawable.layoutDirection)
        assertEquals(AndroidRect(0, 0, DRAW_W.toInt(), DRAW_H.toInt()), p2.drawable.bounds)

        val p3 = assertIs<AndroidDrawablePainter>(image.toPainter())
        assertNotSame(p1.drawable, p3.drawable)
        assertEquals(MAX_ALPHA_INT, p3.drawable.alpha)
        assertNull(p3.drawable.colorFilter)

        p1.onForgotten()
        assertNull(p1.drawable.callback)
        assertNotNull(p2.drawable.callback)
        assertTrue(p2.drawable.isVisible)
        p2.onForgotten()
    }

    fun verifyShapeDrawablePixelIsolation(shapeDrawable: ShapeDrawable) {
        val shapeImage = AndroidPlatformImage.DrawableImage(shapeDrawable)
        val tintedPainter = assertIs<AndroidDrawablePainter>(shapeImage.toPainter())
        val cleanPainter = assertIs<AndroidDrawablePainter>(shapeImage.toPainter())
        tintedPainter.onRemembered()
        cleanPainter.onRemembered()
        drawDrawable(
            painter = tintedPainter,
            size = Size(DRAW_W, DRAW_H),
            alpha = HALF_ALPHA,
            colorFilter = ColorFilter.tint(Color.Red),
            layoutDirection = LayoutDirection.Rtl,
        )
        val cleanOutput = drawDrawableToBitmap(painter = cleanPainter, size = Size(DRAW_W, DRAW_H))
        assertEquals(AndroidColor.BLUE, cleanOutput.getPixel(1, 1))
        tintedPainter.onForgotten()
        cleanPainter.onForgotten()
    }

    fun renderComposeView(content: @Composable () -> Unit) {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val lifecycleOwner =
            TestLifecycleOwner(
                initialState = Lifecycle.State.INITIALIZED,
                coroutineDispatcher = Dispatchers.Unconfined,
            )
        val savedStateOwner =
            object : SavedStateRegistryOwner {
                override val lifecycle: Lifecycle
                    get() = lifecycleOwner.lifecycle

                private val reg =
                    SavedStateRegistryController.create(this).apply { performRestore(null) }

                override val savedStateRegistry: SavedStateRegistry = reg.savedStateRegistry
            }
        lifecycleOwner.currentState = Lifecycle.State.RESUMED
        activity.window.decorView.setViewTreeLifecycleOwner(lifecycleOwner)
        activity.window.decorView.setViewTreeSavedStateRegistryOwner(savedStateOwner)

        val composeView = ComposeView(activity)
        try {
            composeView.setContent(content)
            activity.setContentView(composeView)

            val spec =
                View.MeasureSpec.makeMeasureSpec(COMPOSE_CANVAS_DIM, View.MeasureSpec.EXACTLY)
            val bitmap =
                Bitmap.createBitmap(COMPOSE_CANVAS_DIM, COMPOSE_CANVAS_DIM, Bitmap.Config.ARGB_8888)
            composeView.measure(spec, spec)
            composeView.layout(0, 0, COMPOSE_CANVAS_DIM, COMPOSE_CANVAS_DIM)
            composeView.draw(AndroidCanvas(bitmap))
        } finally {
            composeView.disposeComposition()
            lifecycleOwner.currentState = Lifecycle.State.DESTROYED
            controller.pause().stop().destroy()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun advanceAndRun(scope: TestScope, clock: TestFrameClock, millis: Long) {
        clock.advanceByMillis(millis)
        scope.testScheduler.runCurrent()
    }

    fun drawForTestWithSize(painter: AndroidDrawablePainter, overrideSize: Size) {
        val backing =
            Bitmap.createBitmap(DRAW_BACKING_DIM, DRAW_BACKING_DIM, Bitmap.Config.ARGB_8888)
        CanvasDrawScope().draw(
            density = Density(1f),
            layoutDirection = LayoutDirection.Ltr,
            canvas = ComposeCanvas(AndroidCanvas(backing)),
            size = Size(1f, 1f),
        ) {
            val delegate = this
            val scoped =
                object : DrawScope by delegate {
                    override val size: Size = overrideSize
                }
            painter.drawForTest(scoped)
        }
    }
}

private open class RecordingCustomDrawable(private var width: Int, private var height: Int) :
    Drawable() {
    var drawCount: Int = 0
    var lastAlpha: Int = MAX_ALPHA_INT
    var lastColorFilter: AndroidColorFilter? = null
    var filterBitmapState: Boolean = false
    val filterBitmapCalls = mutableListOf<Boolean>()

    fun setIntrinsicDimensions(newWidth: Int, newHeight: Int) {
        width = newWidth
        height = newHeight
    }

    override fun getIntrinsicWidth(): Int = width

    override fun getIntrinsicHeight(): Int = height

    override fun setFilterBitmap(filter: Boolean) {
        filterBitmapState = filter
        filterBitmapCalls.add(filter)
    }

    override fun isFilterBitmap(): Boolean = filterBitmapState

    override fun draw(canvas: AndroidCanvas) {
        drawCount++
    }

    override fun setAlpha(alpha: Int) {
        lastAlpha = alpha
    }

    override fun setColorFilter(colorFilter: AndroidColorFilter?) {
        lastColorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java") override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun mutate(): Drawable = this
}

private class FakeGifLikeDrawable(private val cachedFrame: Bitmap) :
    RecordingCustomDrawable(cachedFrame.width, cachedFrame.height), Animatable {
    private var running: Boolean = false
    var startCount: Int = 0
    var stopCount: Int = 0
    val setVisibleHistory = mutableListOf<Pair<Boolean, Boolean>>()

    override fun setVisible(visible: Boolean, restart: Boolean): Boolean {
        setVisibleHistory.add(visible to restart)
        return super.setVisible(visible, restart)
    }

    override fun start() {
        running = true
        startCount++
    }

    override fun stop() {
        running = false
        stopCount++
    }

    override fun isRunning(): Boolean = running

    override fun draw(canvas: AndroidCanvas) {
        super.draw(canvas)
        canvas.drawBitmap(cachedFrame, 0f, 0f, null)
    }
}

@Suppress("TooManyFunctions")
private class RecordingComposeCanvas : ComposeCanvas {
    var drawImageRectCount: Int = 0
    var lastImage: ImageBitmap? = null
    var lastFilterQuality: FilterQuality? = null

    override fun save() = Unit

    override fun restore() = Unit

    override fun saveLayer(bounds: Rect, paint: Paint) = Unit

    override fun translate(dx: Float, dy: Float) = Unit

    override fun scale(sx: Float, sy: Float) = Unit

    override fun rotate(degrees: Float) = Unit

    override fun skew(sx: Float, sy: Float) = Unit

    override fun concat(matrix: Matrix) = Unit

    override fun clipRect(left: Float, top: Float, right: Float, bottom: Float, clipOp: ClipOp) =
        Unit

    override fun clipPath(path: Path, clipOp: ClipOp) = Unit

    override fun drawLine(p1: Offset, p2: Offset, paint: Paint) = Unit

    override fun drawRect(left: Float, top: Float, right: Float, bottom: Float, paint: Paint) = Unit

    override fun drawRoundRect(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        radiusX: Float,
        radiusY: Float,
        paint: Paint,
    ) = Unit

    override fun drawOval(left: Float, top: Float, right: Float, bottom: Float, paint: Paint) = Unit

    override fun drawCircle(center: Offset, radius: Float, paint: Paint) = Unit

    override fun drawArc(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        startAngle: Float,
        sweepAngle: Float,
        useCenter: Boolean,
        paint: Paint,
    ) = Unit

    override fun drawPath(path: Path, paint: Paint) = Unit

    override fun drawImage(image: ImageBitmap, topLeftOffset: Offset, paint: Paint) = Unit

    override fun drawImageRect(
        image: ImageBitmap,
        srcOffset: IntOffset,
        srcSize: IntSize,
        dstOffset: IntOffset,
        dstSize: IntSize,
        paint: Paint,
    ) {
        drawImageRectCount++
        lastImage = image
        lastFilterQuality = paint.filterQuality
    }

    override fun drawPoints(pointMode: PointMode, points: List<Offset>, paint: Paint) = Unit

    override fun drawRawPoints(pointMode: PointMode, points: FloatArray, paint: Paint) = Unit

    override fun drawVertices(
        vertices: Vertices,
        blendMode: androidx.compose.ui.graphics.BlendMode,
        paint: Paint,
    ) = Unit

    override fun enableZ() = Unit

    override fun disableZ() = Unit
}

private class TestFrameClock(initialTimeNanos: Long = 0L) : MonotonicFrameClock {
    private var currentTimeNanos: Long = initialTimeNanos
    private val waiters = mutableListOf<Pair<CancellableContinuation<Any?>, (Long) -> Any?>>()

    @Suppress("UNCHECKED_CAST")
    override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R =
        suspendCancellableCoroutine { cont ->
            val entry = (cont as CancellableContinuation<Any?>) to (onFrame as (Long) -> Any?)
            waiters.add(entry)
            cont.invokeOnCancellation { waiters.remove(entry) }
        }

    fun sendFrame(frameTimeNanos: Long = currentTimeNanos) {
        currentTimeNanos = frameTimeNanos
        val snapshot = waiters.toList()
        waiters.clear()
        for ((cont, onFrame) in snapshot) {
            if (cont.isActive) {
                cont.resumeWith(runCatching { onFrame(frameTimeNanos) })
            }
        }
    }

    fun advanceByMillis(millis: Long) {
        sendFrame(currentTimeNanos + millis * NANOS_PER_MS)
    }

    fun advanceTimeOnly(deltaNanos: Long) {
        currentTimeNanos += deltaNanos
    }
}

private object GifBytesTestBuilder {
    fun buildThreeFrameDisposalPreviousGif(
        red: Int = AndroidColor.RED,
        green: Int = AndroidColor.GREEN,
        blue: Int = AndroidColor.BLUE,
        black: Int = AndroidColor.BLACK,
        netscapeLoopCount: Int = 1,
    ): ByteArray {
        val buf = Buffer()
        writeHeaderAndLsd(buf, width = FOUR_DIM, height = FOUR_DIM, gctSizeExponent = 1)
        writeRgbColorTable(buf, intArrayOf(red, green, blue, black))
        writeNetscapeExtension(buf, netscapeLoopCount)

        writeGce(buf, delayCentiseconds = GIF_DELAY_CS, disposal = CoreGifFrame.DISPOSAL_NONE)
        writeImageDescriptor(buf, 0, 0, FOUR_DIM, FOUR_DIM)
        writeLzwImageData(buf, minCodeSize = 2, ByteArray(FOUR_DIM * FOUR_DIM) { 0 })

        writeGce(buf, delayCentiseconds = GIF_DELAY_CS, disposal = CoreGifFrame.DISPOSAL_PREVIOUS)
        writeImageDescriptor(buf, 1, 1, GIF_DIM, GIF_DIM)
        writeLzwImageData(buf, minCodeSize = 2, ByteArray(GIF_DIM * GIF_DIM) { 2 })

        writeGce(buf, delayCentiseconds = GIF_DELAY_CS, disposal = CoreGifFrame.DISPOSAL_NONE)
        writeImageDescriptor(buf, 0, 0, 1, 1)
        writeLzwImageData(buf, minCodeSize = 2, byteArrayOf(1))

        buf.writeByte(GIF_TRAILER)
        return buf.readByteArray()
    }

    private fun writeHeaderAndLsd(out: Buffer, width: Int, height: Int, gctSizeExponent: Int) {
        out.writeUtf8("GIF89a")
        out.writeShortLe(width)
        out.writeShortLe(height)
        val packed = LSD_GCT_FLAG or (1 shl COLOR_RES_SHIFT) or (gctSizeExponent and LOW_3_MASK)
        out.writeByte(packed)
        out.writeByte(0)
        out.writeByte(0)
    }

    private fun writeRgbColorTable(out: Buffer, rgbColors: IntArray) {
        for (color in rgbColors) {
            out.writeByte((color shr RED_SHIFT) and BYTE_MASK)
            out.writeByte((color shr GREEN_SHIFT) and BYTE_MASK)
            out.writeByte(color and BYTE_MASK)
        }
    }

    private fun writeNetscapeExtension(out: Buffer, loopCount: Int) {
        out.writeByte(EXT_INTRODUCER)
        out.writeByte(APP_EXT_LABEL)
        out.writeByte(NETSCAPE_BLOCK_SIZE)
        out.writeUtf8("NETSCAPE2.0")
        out.writeByte(THREE_FRAMES)
        out.writeByte(1)
        out.writeShortLe(loopCount)
        out.writeByte(0)
    }

    private fun writeGce(out: Buffer, delayCentiseconds: Int, disposal: Int) {
        out.writeByte(EXT_INTRODUCER)
        out.writeByte(GCE_LABEL)
        out.writeByte(FOUR_DIM)
        out.writeByte((disposal and LOW_3_MASK) shl 2)
        out.writeShortLe(delayCentiseconds)
        out.writeByte(0)
        out.writeByte(0)
    }

    private fun writeImageDescriptor(out: Buffer, left: Int, top: Int, width: Int, height: Int) {
        out.writeByte(IMAGE_SEPARATOR)
        out.writeShortLe(left)
        out.writeShortLe(top)
        out.writeShortLe(width)
        out.writeShortLe(height)
        out.writeByte(0)
    }

    private fun writeLzwImageData(out: Buffer, minCodeSize: Int, pixelIndices: ByteArray) {
        out.writeByte(minCodeSize)
        val clearCode = 1 shl minCodeSize
        val eoiCode = clearCode + 1
        val codeSize = minCodeSize + 1
        val maxEntriesBeforeResize = (1 shl codeSize) - (clearCode + 2)

        val bitStream = mutableListOf<Byte>()
        var bitBuffer = 0
        var bitCount = 0

        fun emitCode(code: Int) {
            bitBuffer = bitBuffer or (code shl bitCount)
            bitCount += codeSize
            while (bitCount >= BYTE_BITS) {
                bitStream.add((bitBuffer and BYTE_MASK).toByte())
                bitBuffer = bitBuffer ushr BYTE_BITS
                bitCount -= BYTE_BITS
            }
        }

        emitCode(clearCode)
        var emittedSinceClear = 0
        for (pixel in pixelIndices) {
            emitCode(pixel.toInt() and BYTE_MASK)
            emittedSinceClear++
            if (emittedSinceClear >= maxEntriesBeforeResize) {
                emitCode(clearCode)
                emittedSinceClear = 0
            }
        }
        emitCode(eoiCode)
        if (bitCount > 0) {
            bitStream.add((bitBuffer and BYTE_MASK).toByte())
        }

        var offset = 0
        while (offset < bitStream.size) {
            val chunk = minOf(MAX_SUB_BLOCK, bitStream.size - offset)
            out.writeByte(chunk)
            for (i in 0 until chunk) {
                out.writeByte(bitStream[offset + i].toInt() and BYTE_MASK)
            }
            offset += chunk
        }
        out.writeByte(0)
    }
}

private const val BMP_WIDTH = 24
private const val BMP_HEIGHT = 16
private const val SMALL_DRAW_DIM = 12f
private const val DRAW_W = 48f
private const val DRAW_H = 32f
private const val DRAW_BACKING_DIM = 64
private const val COMPOSE_CANVAS_DIM = 200
private const val VIEW_SIZE_DP = 40
private const val SUBPIXEL_SIZE = 0.3f
private const val NEGATIVE_DIM = -10f
private const val POSITIVE_DIM = 12f
private const val HALF_ALPHA = 0.5f
private const val EXPECTED_HALF_ALPHA_INT = 128
private const val OVERSHOOT_ALPHA = 1.8f
private const val NEGATIVE_ALPHA = -0.5f
private const val MAX_ALPHA_INT = 255
private const val HANDLER_DELAY_MS = 100L
private const val UPDATED_W = 60
private const val UPDATED_H = 30
private const val CACHE_CAPACITY_BYTES = 1024L * 1024L
private const val GIF_DIM = 2
private const val FOUR_DIM = 4
private const val UNDERSIZED_PIXELS = 3
private const val INVALID_GIF_BYTE: Byte = 3
private const val LARGE_OVERFLOW_DIM = 100_000
private const val GIF_DELAY_CS = 10
private const val GIF_DELAY_MS = 100L
private const val PAUSE_TIME_MS = 5_000L
private const val NANOS_PER_MS = 1_000_000L
private const val THREE_FRAMES = 3
private const val FOUR_FRAMES = 4
private const val GIF_TRAILER = 0x3B
private const val LSD_GCT_FLAG = 0x80
private const val COLOR_RES_SHIFT = 5
private const val LOW_3_MASK = 0x07
private const val RED_SHIFT = 16
private const val GREEN_SHIFT = 8
private const val BYTE_MASK = 0xFF
private const val BYTE_BITS = 8
private const val EXT_INTRODUCER = 0x21
private const val APP_EXT_LABEL = 0xFF
private const val GCE_LABEL = 0xF9
private const val NETSCAPE_BLOCK_SIZE = 11
private const val IMAGE_SEPARATOR = 0x2C
private const val MAX_SUB_BLOCK = 255
