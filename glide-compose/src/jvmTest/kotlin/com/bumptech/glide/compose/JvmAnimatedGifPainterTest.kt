@file:OptIn(ExperimentalCoroutinesApi::class)
@file:Suppress("MagicNumber")

package com.bumptech.glide.compose

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.JvmPlatformImage
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.core.withJvmDefaults
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.Path.Companion.toPath

class JvmAnimatedGifPainterTest {
    @Test
    fun jvmGifPlatformImage_convertsToManagedAnimatedImagePainterAndRendersFrameZero() = runTest {
        val cacheDir =
            "${FileSystem.SYSTEM_TEMPORARY_DIRECTORY}/glide_jvm_anim_${System.nanoTime()}".toPath()
        val core = GlideCore.Builder().withJvmDefaults(cacheDirectory = cacheDir).build()
        try {
            val gifBytes = createRedBlueTwoFrameGifBytes()
            val result =
                core.execute(ImageRequest(model = gifBytes, transcodeClass = PlatformImage::class))
            val success = assertIs<GlideResult.Success<PlatformImage>>(result)
            try {
                val jvmImage = assertIs<JvmPlatformImage>(success.value)
                assertTrue(jvmImage.isAnimated)

                val painter =
                    assertIs<ManagedAnimatedImagePainter>(jvmImage.toPainter(FilterQuality.Medium))
                assertEquals(Size(2f, 2f), painter.intrinsicSize)

                val targetBitmap = ImageBitmap(2, 2)
                CanvasDrawScope().draw(
                    density = Density(1f),
                    layoutDirection = LayoutDirection.Ltr,
                    canvas = Canvas(targetBitmap),
                    size = Size(2f, 2f),
                ) {
                    with(painter) { draw(size = size) }
                }
                val pixels = IntArray(4)
                targetBitmap.readPixels(pixels)
                assertEquals(0xFFFF0000.toInt(), pixels[0])

                painter.onRemembered()
                assertTrue(painter.isAnimationRunning)
                painter.stopAnimation()
                assertFalse(painter.isAnimationRunning)
                painter.startAnimation()
                assertTrue(painter.isAnimationRunning)
                painter.onForgotten()
                assertTrue(painter.isDisposed)
            } finally {
                success.release()
            }
        } finally {
            core.clearDiskCache()
            core.shutdown()
            FileSystem.SYSTEM.deleteRecursively(cacheDir)
        }
    }

    @Test
    fun jvmGifWithDisableAnimationOption_producesStaticBitmapPainter() = runTest {
        val cacheDir =
            "${FileSystem.SYSTEM_TEMPORARY_DIRECTORY}/glide_jvm_static_${System.nanoTime()}"
                .toPath()
        val core = GlideCore.Builder().withJvmDefaults(cacheDirectory = cacheDir).build()
        try {
            val gifBytes = createRedBlueTwoFrameGifBytes()
            val config =
                RequestConfig.builder()
                    .option(CoreGifDecoder.DISABLE_ANIMATION_OPTION, true)
                    .build()
            val result =
                core.execute(
                    ImageRequest(
                        model = gifBytes,
                        transcodeClass = PlatformImage::class,
                        config = config,
                    )
                )
            val success = assertIs<GlideResult.Success<PlatformImage>>(result)
            try {
                assertFalse(success.value.isAnimated)
                assertIs<BitmapPainter>(success.value.toPainter())
            } finally {
                success.release()
            }
        } finally {
            core.clearDiskCache()
            core.shutdown()
            FileSystem.SYSTEM.deleteRecursively(cacheDir)
        }
    }
}
