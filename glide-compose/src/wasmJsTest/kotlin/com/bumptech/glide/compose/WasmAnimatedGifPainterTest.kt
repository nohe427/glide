@file:OptIn(ExperimentalCoroutinesApi::class)
@file:Suppress("MagicNumber")

package com.bumptech.glide.compose

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.WasmPlatformImage
import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.core.withWasmDefaults
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest

class WasmAnimatedGifPainterTest {
    @Test
    fun wasmGifPlatformImageConvertsToManagedAnimatedPainterAndSupportsDisableAnimation() =
        runTest {
            val core = createWasmTestCore()
            try {
                val gifBytes = createRedBlueTwoFrameGifBytes()
                verifyAnimatedWasmPainter(core, gifBytes)
                verifyDisabledAnimationFallback(core, gifBytes)
            } finally {
                core.shutdown()
            }
        }

    private suspend fun verifyAnimatedWasmPainter(core: GlideCore, gifBytes: ByteArray) {
        val result =
            core.execute(ImageRequest(model = gifBytes, transcodeClass = PlatformImage::class))
        val success = assertIs<GlideResult.Success<PlatformImage>>(result)
        try {
            val wasmImage = assertIs<WasmPlatformImage>(success.value)
            assertTrue(wasmImage.isAnimated)
            val painter =
                assertIs<ManagedAnimatedImagePainter>(wasmImage.toPainter(FilterQuality.Low))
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
            painter.onForgotten()
            assertTrue(painter.isDisposed)
        } finally {
            success.release()
        }
    }

    private suspend fun verifyDisabledAnimationFallback(core: GlideCore, gifBytes: ByteArray) {
        val staticConfig =
            RequestConfig.builder().option(CoreGifDecoder.DISABLE_ANIMATION_OPTION, true).build()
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
            assertIs<WasmSkiaBitmapPainter>(success.value.toPainter())
        } finally {
            success.release()
        }
    }

    private fun createWasmTestCore(): GlideCore =
        GlideCore.Builder()
            .withWasmDefaults()
            .components {
                append(
                    ByteArray::class,
                    WasmPlatformImage::class,
                    object : CoreResourceDecoder<ByteArray, WasmPlatformImage> {
                        override fun handles(source: ByteArray, options: CoreOptions): Boolean =
                            options.get(CoreGifDecoder.DISABLE_ANIMATION_OPTION) == true

                        override fun decode(
                            source: ByteArray,
                            width: Int,
                            height: Int,
                            options: CoreOptions,
                        ): CoreResource<WasmPlatformImage> {
                            val staticImage =
                                WasmPlatformImage.fromPixels(
                                    width = 2,
                                    height = 2,
                                    pixels = IntArray(4) { 0xFFFF0000.toInt() },
                                    hasAlpha = false,
                                )
                            return object : CoreResource<WasmPlatformImage> {
                                override val resourceClass: KClass<WasmPlatformImage> =
                                    WasmPlatformImage::class
                                override val size: Int = staticImage.byteSize

                                override fun get(): WasmPlatformImage = staticImage

                                override fun recycle() = staticImage.recycle()
                            }
                        }
                    },
                )
            }
            .build()
}
