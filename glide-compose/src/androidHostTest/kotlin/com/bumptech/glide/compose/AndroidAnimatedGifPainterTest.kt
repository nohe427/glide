@file:OptIn(ExperimentalCoroutinesApi::class)
@file:Suppress("MagicNumber")

package com.bumptech.glide.compose

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Animatable
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.DefaultAlpha
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.core.AndroidPlatformImage
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.core.withAndroidDefaults
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AndroidAnimatedGifPainterTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun androidGifPlatformImageConvertsToAnimatableDrawablePainterAndIsolatesCallbacks() = runTest {
        val core =
            GlideCore.Builder()
                .withAndroidDefaults(
                    context = context,
                    diskCacheDirectoryName = "android_gif_painter_${System.nanoTime()}",
                    registerMemoryPressureBridge = false,
                )
                .build()
        try {
            val gifBytes = createRedBlueTwoFrameGifBytes()
            val result =
                core.execute(ImageRequest(model = gifBytes, transcodeClass = PlatformImage::class))
            val success = assertIs<GlideResult.Success<PlatformImage>>(result)
            try {
                val drawableImage = assertIs<AndroidPlatformImage.DrawableImage>(success.value)
                assertTrue(drawableImage.isAnimated)
                assertIs<Animatable>(drawableImage.drawable)

                val firstPainter =
                    assertIs<AndroidDrawablePainter>(drawableImage.toPainter(FilterQuality.High))
                assertEquals(Size(2f, 2f), firstPainter.intrinsicSize)
                firstPainter.onRemembered()
                val firstAnimatable = assertIs<Animatable>(firstPainter.drawable)
                assertTrue(firstAnimatable.isRunning)

                // Second painter for the same DrawableImage must not detach the first callback.
                val secondPainter =
                    assertIs<AndroidDrawablePainter>(drawableImage.toPainter(FilterQuality.Low))
                secondPainter.onRemembered()
                assertNotSame(firstPainter.drawable, secondPainter.drawable)
                assertNotNull(firstPainter.drawable.callback)
                assertNotNull(secondPainter.drawable.callback)

                val surfaceBitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
                CanvasDrawScope().draw(
                    density = Density(1f),
                    layoutDirection = LayoutDirection.Ltr,
                    canvas = Canvas(surfaceBitmap.asImageBitmap()),
                    size = Size(2f, 2f),
                ) {
                    with(firstPainter) { draw(size = size) }
                }
                assertEquals(0xFFFF0000.toInt(), surfaceBitmap.getPixel(0, 0))

                secondPainter.onForgotten()
                firstPainter.onForgotten()
                assertFalse(firstAnimatable.isRunning)
            } finally {
                success.release()
            }
        } finally {
            core.clearDiskCache()
            core.shutdown()
        }
    }

    @Test
    fun preRememberCoreGifDrawableClonesAcrossPaintersWhilePreservingSingleConsumerPath() =
        runTest {
            val core =
                GlideCore.Builder()
                    .withAndroidDefaults(
                        context = context,
                        diskCacheDirectoryName = "android_gif_preremember_${System.nanoTime()}",
                        registerMemoryPressureBridge = false,
                    )
                    .build()
            try {
                val gifBytes = createRedBlueTwoFrameGifBytes()
                val result =
                    core.execute(
                        ImageRequest(model = gifBytes, transcodeClass = PlatformImage::class)
                    )
                val success = assertIs<GlideResult.Success<PlatformImage>>(result)
                try {
                    val drawableImage = assertIs<AndroidPlatformImage.DrawableImage>(success.value)
                    // First conversion uses the decoded CoreGifDrawable directly (#321 lazy path);
                    // second conversion before onRemembered() still isolates via GifState clone.
                    val firstPainter =
                        assertIs<AndroidDrawablePainter>(
                            drawableImage.toPainter(FilterQuality.High)
                        )
                    val secondPainter =
                        assertIs<AndroidDrawablePainter>(drawableImage.toPainter(FilterQuality.Low))
                    assertSame(drawableImage.drawable, firstPainter.drawable)
                    assertNotSame(firstPainter.drawable, secondPainter.drawable)

                    verifyPreRememberGifPainterIsolation(
                        drawableImage = drawableImage,
                        firstPainter = firstPainter,
                        secondPainter = secondPainter,
                    )
                } finally {
                    success.release()
                }
            } finally {
                core.clearDiskCache()
                core.shutdown()
            }
        }

    private fun verifyPreRememberGifPainterIsolation(
        drawableImage: AndroidPlatformImage.DrawableImage,
        firstPainter: AndroidDrawablePainter,
        secondPainter: AndroidDrawablePainter,
    ) {
        firstPainter.onRemembered()
        secondPainter.onRemembered()
        assertNotSame(firstPainter.drawable.callback, secondPainter.drawable.callback)
        assertTrue(firstPainter.isAnimationRunning)
        assertTrue(secondPainter.isAnimationRunning)

        val surfaceOne = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        CanvasDrawScope().draw(
            density = Density(1f),
            layoutDirection = LayoutDirection.Rtl,
            canvas = Canvas(surfaceOne.asImageBitmap()),
            size = Size(2f, 2f),
        ) {
            with(firstPainter) {
                draw(size = size, alpha = 0.25f, colorFilter = ColorFilter.tint(Color.Green))
            }
        }

        val surfaceTwo = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        CanvasDrawScope().draw(
            density = Density(1f),
            layoutDirection = LayoutDirection.Ltr,
            canvas = Canvas(surfaceTwo.asImageBitmap()),
            size = Size(2f, 2f),
        ) {
            with(secondPainter) { draw(size = size, alpha = DefaultAlpha, colorFilter = null) }
        }
        assertEquals(0xFFFF0000.toInt(), surfaceTwo.getPixel(0, 0))

        firstPainter.onForgotten()
        assertFalse(firstPainter.isAnimationRunning)
        assertTrue(secondPainter.isAnimationRunning)
        assertNotNull(secondPainter.drawable.callback)

        val thirdPainter = assertIs<AndroidDrawablePainter>(drawableImage.toPainter())
        assertNotSame(firstPainter.drawable, thirdPainter.drawable)
        assertNotSame(secondPainter.drawable, thirdPainter.drawable)
        thirdPainter.onRemembered()
        assertTrue(thirdPainter.isAnimationRunning)

        secondPainter.onForgotten()
        thirdPainter.onForgotten()
        assertFalse(secondPainter.isAnimationRunning)
        assertFalse(thirdPainter.isAnimationRunning)
    }

    @Test
    fun androidGifWithDisableAnimationOptionDecodesStaticBitmapPainter() = runTest {
        val core =
            GlideCore.Builder()
                .withAndroidDefaults(
                    context = context,
                    diskCacheDirectoryName = "android_gif_static_${System.nanoTime()}",
                    registerMemoryPressureBridge = false,
                )
                .build()
        try {
            val gifBytes = createRedBlueTwoFrameGifBytes()
            val staticConfig =
                RequestConfig.builder()
                    .option(CoreGifDecoder.DISABLE_ANIMATION_OPTION, true)
                    .build()
            val result =
                core.execute(
                    ImageRequest(
                        model = gifBytes,
                        transcodeClass = PlatformImage::class,
                        config = staticConfig,
                    )
                )
            val success = assertIs<GlideResult.Success<PlatformImage>>(result)
            try {
                assertFalse(success.value.isAnimated)
                assertNotEquals(AndroidPlatformImage.DrawableImage::class, success.value::class)
                assertIs<BitmapPainter>(success.value.toPainter())
            } finally {
                success.release()
            }
        } finally {
            core.clearDiskCache()
            core.shutdown()
        }
    }
}
