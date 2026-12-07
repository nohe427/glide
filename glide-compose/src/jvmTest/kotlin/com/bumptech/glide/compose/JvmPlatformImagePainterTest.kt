package com.bumptech.glide.compose

import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.Composition
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.Vertices
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.JvmPlatformImage
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.gifdecoder.CoreGifHeaderParser
import com.bumptech.glide.core.gifdecoder.GifFrameBuffer
import com.bumptech.glide.core.withJvmDefaults
import java.awt.Color as AwtColor
import java.awt.GraphicsEnvironment
import java.awt.Transparency
import java.awt.color.ColorSpace as AwtColorSpace
import java.awt.image.BufferedImage
import java.awt.image.ComponentColorModel
import java.awt.image.DataBuffer
import java.awt.image.DataBufferInt
import java.awt.image.Raster
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas as SkiaCanvas
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorSpace
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image as SkiaImage
import org.jetbrains.skia.ImageInfo

class JvmPlatformImagePainterTest {
    @Test
    fun jvmEnvironment_runsHeadlessAndConvertsZeroBoundsToEmptyPainter() {
        assertTrue(
            GraphicsEnvironment.isHeadless(),
            "jvmTest must execute under -Djava.awt.headless=true",
        )
        val nonJvmPlatformImage =
            object : PlatformImage {
                override val width: Int = 10
                override val height: Int = 6
                override val byteSize: Int = 240
            }
        val empty = nonJvmPlatformImage.toPainter()
        assertIs<EmptyPlatformImagePainter>(empty)
        assertEquals(Size(10f, 6f), empty.intrinsicSize)
    }

    @Test
    fun jvmPlatformImage_convertsArgbAndRgbBufferedImagesToBitmapPainter() {
        val argb = BufferedImage(24, 16, BufferedImage.TYPE_INT_ARGB)
        argb.setRGB(0, 0, AwtColor(0x11, 0x22, 0x33, 0xFF).rgb)
        val argbPainter = JvmPlatformImage(argb).toPainter()
        assertIs<BitmapPainter>(argbPainter)
        assertEquals(Size(24f, 16f), argbPainter.intrinsicSize)

        val rgb = BufferedImage(12, 8, BufferedImage.TYPE_INT_RGB)
        rgb.setRGB(0, 0, AwtColor(0xAA, 0xBB, 0xCC).rgb)
        val rgbPainter = JvmPlatformImage(rgb).toPainter()
        assertIs<BitmapPainter>(rgbPainter)
        assertEquals(Size(12f, 8f), rgbPainter.intrinsicSize)
    }

    @Test
    fun jvmPlatformImage_propagatesFilterQualityAndDoesNotFlushCachedImageOnForgotten() {
        val buffered = BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB)
        buffered.setRGB(0, 0, AwtColor.CYAN.rgb)
        val platformImage = JvmPlatformImage(buffered)

        for (quality in
            listOf(
                FilterQuality.None,
                FilterQuality.Low,
                FilterQuality.Medium,
                FilterQuality.High,
            )) {
            val painter = platformImage.toPainter(quality)
            assertIs<BitmapPainter>(painter)
            val canvas = JvmRecordingCanvas()
            drawJvmPainter(painter, canvas, Size(16f, 16f))
            assertEquals(1, canvas.drawImageRectCount)
            assertEquals(quality, canvas.lastFilterQuality)
            notifyLifecycleCleanup(painter)
        }

        // Default 0-arg overload uses DrawScope.DefaultFilterQuality (Low).
        val defaultPainter = platformImage.toPainter()
        val defaultCanvas = JvmRecordingCanvas()
        drawJvmPainter(defaultPainter, defaultCanvas, Size(8f, 8f))
        assertEquals(FilterQuality.Low, defaultCanvas.lastFilterQuality)
        // Cached BufferedImage remains intact after painter lifecycle callbacks.
        assertEquals(AwtColor.CYAN.rgb, buffered.getRGB(0, 0))
    }

    @Test
    fun jvmGifFrameBufferToImageBitmap_convertsPixelsAccuratelyAndGuardsInvalidInputs() {
        val pixels =
            intArrayOf(
                0xFFFF0000.toInt(),
                0xFF00FF00.toInt(),
                0xFF0000FF.toInt(),
                0x80112233.toInt(),
            )
        val bitmap =
            assertNotNull(
                gifFrameBufferToImageBitmap(
                    GifFrameBuffer(width = 2, height = 2, pixels = pixels, hasAlpha = true)
                )
            )
        assertTrue(bitmap.asSkiaBitmap().isImmutable)
        assertEquals(ColorType.BGRA_8888, bitmap.asSkiaBitmap().colorType)
        assertEquals(ColorAlphaType.UNPREMUL, bitmap.asSkiaBitmap().alphaType)
        assertExactReadPixels(bitmap, pixels)

        val opaquePixels = intArrayOf(0x00123456, 0x00654321)
        val opaqueBitmap =
            assertNotNull(
                gifFrameBufferToImageBitmap(
                    GifFrameBuffer(width = 2, height = 1, pixels = opaquePixels, hasAlpha = false)
                )
            )
        assertFalse(opaqueBitmap.hasAlpha)
        assertTrue(opaqueBitmap.asSkiaBitmap().isImmutable)
        assertEquals(ColorAlphaType.OPAQUE, opaqueBitmap.asSkiaBitmap().alphaType)
        assertExactReadPixels(opaqueBitmap, intArrayOf(0xFF123456.toInt(), 0xFF654321.toInt()))

        assertNull(gifFrameBufferToImageBitmap(GifFrameBuffer(0, 2, pixels, hasAlpha = true)))
        assertNull(gifFrameBufferToImageBitmap(GifFrameBuffer(2, 0, pixels, hasAlpha = true)))
        assertNull(gifFrameBufferToImageBitmap(GifFrameBuffer(-2, 2, pixels, hasAlpha = true)))
        assertNull(gifFrameBufferToImageBitmap(GifFrameBuffer(3, 2, pixels, hasAlpha = true)))
    }

    @Test
    fun skiaImageOwnership_borrowedImageNotClosedWhileOwnedClosedWithoutUseAfterFree() {
        val borrowedSkia = createSolidSkiaImage(4, 4, 0xFF336699.toInt())
        val fastBitmap = assertNotNull(borrowedSkia.toComposeImageBitmapFast())
        assertTrue(fastBitmap.asSkiaBitmap().isImmutable)
        assertExactReadPixels(fastBitmap, IntArray(16) { 0xFF336699.toInt() })
        assertFalse(borrowedSkia.isClosed)

        val borrowedPainter =
            assertIs<JvmSkiaImagePainter>(
                borrowedSkia.toPainter(filterQuality = FilterQuality.High, ownsImage = false)
            )
        assertEquals(Size(4f, 4f), borrowedPainter.intrinsicSize)
        verifySkiaCanvasDirectDraw(borrowedPainter, 0xFF336699.toInt())
        verifySkiaCanvasDirectDrawWithTintAndAlpha(borrowedPainter)

        val recording = JvmRecordingCanvas()
        drawJvmPainter(borrowedPainter, recording, Size(4f, 4f))
        assertEquals(1, recording.drawImageRectCount)
        assertEquals(FilterQuality.High, recording.lastFilterQuality)

        // Borrowed Skia Image owned by :glide-core MemoryCache must NEVER be closed on onForgotten.
        borrowedPainter.onForgotten()
        borrowedPainter.onAbandoned()
        assertTrue(borrowedPainter.isDisposed)
        assertFalse(borrowedSkia.isClosed)
        // Draw after disposal is a safe no-op (zero use-after-free).
        drawJvmPainter(borrowedPainter, recording, Size(4f, 4f))
        assertEquals(1, recording.drawImageRectCount)
        borrowedSkia.close()
    }

    @Test
    fun skiaImageOwnership_ownedEphemeralImageClosedDeterministicallyOnForgottenAndAbandoned() {
        val ownedSkia = createSolidSkiaImage(3, 3, 0xFFCC4422.toInt())
        val ownedPainter =
            assertIs<JvmSkiaImagePainter>(
                ownedSkia.toPainter(filterQuality = FilterQuality.Medium, ownsImage = true)
            )
        ownedPainter.onForgotten()
        ownedPainter.onForgotten() // idempotent, no double-close
        ownedPainter.onAbandoned()
        assertTrue(ownedPainter.isDisposed)
        assertTrue(ownedSkia.isClosed)

        val abandonedSkia = createSolidSkiaImage(3, 3, 0xFF112233.toInt())
        val abandonedPainter =
            assertIs<JvmSkiaImagePainter>(abandonedSkia.toPainter(ownsImage = true))
        abandonedPainter.onAbandoned()
        assertTrue(abandonedPainter.isDisposed)
        assertTrue(abandonedSkia.isClosed)
    }

    @Test
    fun glideRequestManager_endToEndDataUriLoadsIntoBitmapPainter() = runTest {
        val source = BufferedImage(10, 6, BufferedImage.TYPE_INT_ARGB)
        source.setRGB(0, 0, AwtColor.MAGENTA.rgb)
        val pngBytes =
            ByteArrayOutputStream().use { out ->
                ImageIO.write(source, "png", out)
                out.toByteArray()
            }
        val dataUrl = "data:image/png;base64," + Base64.getEncoder().encodeToString(pngBytes)

        val core = GlideCore.builder().withJvmDefaults().build()
        try {
            val request = GlideRequestManager(core).load(dataUrl).buildImageRequest()
            val result = core.execute(request)
            val success = assertIs<GlideResult.Success<PlatformImage>>(result)
            success.use {
                val painter = it.value.toPainter()
                assertIs<BitmapPainter>(painter)
                assertEquals(Size(10f, 6f), painter.intrinsicSize)
            }
        } finally {
            core.shutdown()
        }
    }

    private fun notifyLifecycleCleanup(painter: Painter) {
        (painter as? RememberObserver)?.onForgotten()
        (painter as? RememberObserver)?.onAbandoned()
    }

    private fun verifySkiaCanvasDirectDraw(painter: Painter, expectedArgb: Int) {
        val targetBitmap = Bitmap()
        targetBitmap.allocPixels(ImageInfo.makeN32Premul(4, 4))
        SkiaCanvas(targetBitmap).use { skiaCanvas ->
            drawJvmPainter(painter, skiaCanvas.asComposeCanvas(), Size(4f, 4f))
        }
        val rendered = IntArray(16)
        targetBitmap.setImmutable()
        targetBitmap.asComposeImageBitmap().readPixels(rendered)
        assertEquals(expectedArgb, rendered[0])
        targetBitmap.close()
    }

    private fun verifySkiaCanvasDirectDrawWithTintAndAlpha(painter: Painter) {
        val targetBitmap = Bitmap()
        targetBitmap.allocPixels(ImageInfo.makeN32Premul(4, 4))
        SkiaCanvas(targetBitmap).use { skiaCanvas ->
            CanvasDrawScope().draw(
                density = Density(1f),
                layoutDirection = LayoutDirection.Ltr,
                canvas = skiaCanvas.asComposeCanvas(),
                size = Size(4f, 4f),
            ) {
                with(painter) {
                    draw(size = size, alpha = 0.5f, colorFilter = ColorFilter.tint(Color.Red))
                }
            }
        }
        val rendered = IntArray(16)
        targetBitmap.setImmutable()
        targetBitmap.asComposeImageBitmap().readPixels(rendered)
        val alpha = (rendered[0] ushr 24) and 0xFF
        val red = (rendered[0] ushr 16) and 0xFF
        val blue = rendered[0] and 0xFF
        assertTrue(alpha in 126..129, "Expected ~50% alpha, got $alpha")
        assertTrue(
            red > 200 && blue < 10,
            "Expected red-tinted output, got 0x${rendered[0].toUInt().toString(16)}",
        )
        targetBitmap.close()
    }
}

class JvmBufferedImageConversionTest {
    @Test
    fun intRasterTypes_preserveExactArgbParityAndAlphaTypes() {
        val translucent = 0x80123456.toInt()
        val c1 = 0xFF1A2B3C.toInt()
        val c2 = 0xFFD1E2F3.toInt()
        val c3 = 0xFF774411.toInt()

        val intArgb =
            createTwoByTwoBufferedImage(BufferedImage.TYPE_INT_ARGB, translucent, c1, c2, c3)
        val intArgbBitmap =
            assertBitmapConverted(intArgb, ColorType.BGRA_8888, ColorAlphaType.UNPREMUL)
        assertExactReadPixels(intArgbBitmap, intArrayOf(translucent, c1, c2, c3))

        val intArgbPre =
            createTwoByTwoBufferedImage(BufferedImage.TYPE_INT_ARGB_PRE, translucent, c1, c2, c3)
        val intArgbPreBitmap =
            assertBitmapConverted(intArgbPre, ColorType.BGRA_8888, ColorAlphaType.PREMUL)
        assertChannelToleranceReadPixels(
            intArgbPreBitmap,
            readAwtTwoByTwo(intArgbPre),
            maxChannelDelta = 1,
        )

        val intRgb = BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB)
        val rgbRaw = (intRgb.raster.dataBuffer as DataBufferInt).data
        rgbRaw[0] = 0x00112233
        rgbRaw[1] = 0x00445566
        rgbRaw[2] = 0x12778899
        rgbRaw[3] = 0x00AABBCC
        val intRgbBitmap = assertBitmapConverted(intRgb, ColorType.BGRA_8888, ColorAlphaType.OPAQUE)
        assertFalse(intRgbBitmap.hasAlpha)
        assertExactReadPixels(
            intRgbBitmap,
            intArrayOf(
                0xFF112233.toInt(),
                0xFF445566.toInt(),
                0xFF778899.toInt(),
                0xFFAABBCC.toInt(),
            ),
        )
    }

    @Test
    fun byteAndGrayRasterTypes_preserveExactArgbParityAndAlphaTypes() {
        val translucent = 0x80123456.toInt()
        val c1 = 0xFF1A2B3C.toInt()
        val c2 = 0xFFD1E2F3.toInt()
        val c3 = 0xFF774411.toInt()
        val c4 = 0xFF0988FF.toInt()

        val bgr = createTwoByTwoBufferedImage(BufferedImage.TYPE_3BYTE_BGR, c1, c2, c3, c4)
        val bgrBitmap = assertBitmapConverted(bgr, ColorType.BGRA_8888, ColorAlphaType.OPAQUE)
        assertFalse(bgrBitmap.hasAlpha)
        assertExactReadPixels(bgrBitmap, intArrayOf(c1, c2, c3, c4))

        val abgr =
            createTwoByTwoBufferedImage(BufferedImage.TYPE_4BYTE_ABGR, translucent, c1, c2, c4)
        val abgrBitmap = assertBitmapConverted(abgr, ColorType.BGRA_8888, ColorAlphaType.UNPREMUL)
        assertTrue(abgrBitmap.hasAlpha)
        assertExactReadPixels(abgrBitmap, intArrayOf(translucent, c1, c2, c4))

        val abgrPre =
            createTwoByTwoBufferedImage(BufferedImage.TYPE_4BYTE_ABGR_PRE, translucent, c1, c2, c4)
        val abgrPreBitmap =
            assertBitmapConverted(abgrPre, ColorType.BGRA_8888, ColorAlphaType.PREMUL)
        assertChannelToleranceReadPixels(
            abgrPreBitmap,
            readAwtTwoByTwo(abgrPre),
            maxChannelDelta = 1,
        )

        val gray =
            createTwoByTwoBufferedImage(
                BufferedImage.TYPE_BYTE_GRAY,
                0xFF000000.toInt(),
                0xFF404040.toInt(),
                0xFF808080.toInt(),
                0xFFFFFFFF.toInt(),
            )
        val grayBitmap = assertBitmapConverted(gray, ColorType.GRAY_8, ColorAlphaType.OPAQUE)
        assertFalse(grayBitmap.hasAlpha)
        assertChannelToleranceReadPixels(grayBitmap, readAwtTwoByTwo(gray), maxChannelDelta = 1)
    }

    @Test
    fun subimagesAndExoticSampleModels_convertViaDirectOrGetRgbFallbackWithParity() {
        for (type in
            listOf(
                BufferedImage.TYPE_INT_ARGB,
                BufferedImage.TYPE_INT_RGB,
                BufferedImage.TYPE_3BYTE_BGR,
                BufferedImage.TYPE_4BYTE_ABGR,
                BufferedImage.TYPE_BYTE_GRAY,
            )) {
            val isGray = type == BufferedImage.TYPE_BYTE_GRAY
            val parent = BufferedImage(6, 5, type)
            parent.setRGB(2, 1, if (isGray) 0xFF333333.toInt() else 0xFF123456.toInt())
            parent.setRGB(3, 1, if (isGray) 0xFF777777.toInt() else 0xFF789ABC.toInt())
            parent.setRGB(2, 2, if (isGray) 0xFFAAAAAA.toInt() else 0xFFCC2244.toInt())
            parent.setRGB(3, 2, if (isGray) 0xFFEEEEEE.toInt() else 0xFF11EE99.toInt())
            val sub = parent.getSubimage(2, 1, 2, 2)
            val bitmap = bufferedImageToImageBitmap(sub)
            assertTrue(bitmap.asSkiaBitmap().isImmutable)
            if (isGray) {
                assertChannelToleranceReadPixels(bitmap, readAwtTwoByTwo(sub), maxChannelDelta = 1)
            } else {
                assertExactReadPixels(bitmap, readAwtTwoByTwo(sub))
            }
        }

        for (exoticType in
            listOf(
                BufferedImage.TYPE_INT_BGR,
                BufferedImage.TYPE_USHORT_565_RGB,
                BufferedImage.TYPE_USHORT_GRAY,
                BufferedImage.TYPE_BYTE_INDEXED,
            )) {
            val exotic =
                createTwoByTwoBufferedImage(
                    exoticType,
                    0xFFFF0000.toInt(),
                    0xFF00FF00.toInt(),
                    0xFF0000FF.toInt(),
                    0xFFFFFFFF.toInt(),
                )
            val bitmap = bufferedImageToImageBitmap(exotic)
            assertTrue(bitmap.asSkiaBitmap().isImmutable)
            assertExactReadPixels(bitmap, readAwtTwoByTwo(exotic))
        }

        val custom = createBandedCustomBufferedImage()
        val customBitmap = bufferedImageToImageBitmap(custom)
        assertTrue(customBitmap.asSkiaBitmap().isImmutable)
        assertExactReadPixels(customBitmap, readAwtTwoByTwo(custom))
    }

    private fun createBandedCustomBufferedImage(): BufferedImage {
        val srgb = AwtColorSpace.getInstance(AwtColorSpace.CS_sRGB)
        val cm =
            ComponentColorModel(
                srgb,
                intArrayOf(8, 8, 8, 8),
                true,
                false,
                Transparency.TRANSLUCENT,
                DataBuffer.TYPE_BYTE,
            )
        val bandedRaster = Raster.createBandedRaster(DataBuffer.TYPE_BYTE, 2, 2, 4, null)
        return BufferedImage(cm, bandedRaster, false, null).apply {
            setRGB(0, 0, 0x802468AC.toInt())
            setRGB(1, 0, 0xFF13579B.toInt())
            setRGB(0, 1, 0xFFDEADBE.toInt())
            setRGB(1, 1, 0x40FEDCBA)
        }
    }

    private fun createTwoByTwoBufferedImage(
        imageType: Int,
        p00: Int,
        p10: Int,
        p01: Int,
        p11: Int,
    ): BufferedImage =
        BufferedImage(2, 2, imageType).apply {
            setRGB(0, 0, p00)
            setRGB(1, 0, p10)
            setRGB(0, 1, p01)
            setRGB(1, 1, p11)
        }

    private fun readAwtTwoByTwo(img: BufferedImage): IntArray =
        intArrayOf(img.getRGB(0, 0), img.getRGB(1, 0), img.getRGB(0, 1), img.getRGB(1, 1))

    private fun assertBitmapConverted(
        source: BufferedImage,
        expectedColorType: ColorType,
        expectedAlphaType: ColorAlphaType,
    ): ImageBitmap {
        val painter = JvmPlatformImage(source).toPainter()
        assertIs<BitmapPainter>(painter)
        val canvas = JvmRecordingCanvas()
        drawJvmPainter(painter, canvas, Size(source.width.toFloat(), source.height.toFloat()))
        val imageBitmap = assertNotNull(canvas.lastImage)
        val skiaBitmap = imageBitmap.asSkiaBitmap()
        assertTrue(skiaBitmap.isImmutable, "Converted Skia Bitmap must be immutable")
        assertEquals(expectedColorType, skiaBitmap.colorType)
        assertEquals(expectedAlphaType, skiaBitmap.alphaType)
        return imageBitmap
    }
}

class JvmAnimatedImagePainterTest {
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun animatedGif_playsViaCoreGifDecoderHonorsFilterQualityLifecycleAndDisposes() = runTest {
        val gifBytes = loadRepoFixtureBytes("instrumentation/src/main/res/raw/dl_world_anim.gif")
        val header = CoreGifHeaderParser().setData(gifBytes).parseHeader()
        assertEquals(CoreGifDecoder.STATUS_OK, header.status)
        assertTrue(header.frameCount > 1)

        val sharedDecoder = CoreGifDecoder(header, gifBytes)
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = JvmTestFrameClock()
        val scope = CoroutineScope(dispatcher + SupervisorJob() + clock)
        val lifecycle = GlideLifecycleState(GlideLifecycleStatus.STARTED)
        try {
            val painter =
                sharedDecoder.toAnimatedImagePainter(
                    scope = scope,
                    lifecycleState = lifecycle,
                    filterQuality = FilterQuality.Medium,
                    ownsDecoder = false,
                )
            assertEquals(0, painter.currentFrameIndex)
            painter.onRemembered()
            testScheduler.runCurrent()
            clock.sendFrame()
            testScheduler.runCurrent()

            val firstDelay = sharedDecoder.getDelay(0).toLong().coerceAtLeast(16L)
            clock.advanceByMillis(firstDelay)
            testScheduler.runCurrent()
            assertTrue(painter.currentFrameIndex >= 1)

            val pausedFrame = painter.currentFrameIndex
            lifecycle.stop()
            testScheduler.runCurrent()
            assertFalse(painter.isAnimationRunning)
            clock.advanceByMillis(500L)
            testScheduler.runCurrent()
            assertEquals(pausedFrame, painter.currentFrameIndex)

            lifecycle.start()
            testScheduler.runCurrent()
            assertTrue(painter.isAnimationRunning)
            clock.sendFrame()
            testScheduler.runCurrent()
            clock.advanceByMillis(sharedDecoder.getDelay(pausedFrame).toLong().coerceAtLeast(16L))
            testScheduler.runCurrent()
            assertNotEquals(pausedFrame, painter.currentFrameIndex)

            val canvas = JvmRecordingCanvas()
            drawJvmPainter(painter, canvas, Size(32f, 32f))
            assertEquals(1, canvas.drawImageRectCount)
            assertEquals(FilterQuality.Medium, canvas.lastFilterQuality)
            val skiaBmp = assertNotNull(canvas.lastImage).asSkiaBitmap()
            assertTrue(skiaBmp.isImmutable)
            assertFalse(skiaBmp.isClosed)

            painter.onForgotten()
            testScheduler.runCurrent()
            assertTrue(painter.isDisposed)
            assertTrue(skiaBmp.isClosed)
            assertEquals(header.frameCount, sharedDecoder.frameCount)
        } finally {
            sharedDecoder.clear()
            scope.coroutineContext[Job]?.cancel()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun animatedWebp_playsViaSkikoCodecFrameSourceHonorsFilterQualityLifecycleAndDisposes() =
        runTest {
            val webpBytes =
                loadRepoFixtureBytes("library/test/src/test/resources/animated_webp.webp")
            val source = assertNotNull(SkikoCodecFrameSource.fromBytes(webpBytes))
            assertTrue(source.frameCount > 1, "Expected multi-frame WebP fixture")
            assertTrue(source.intrinsicWidth > 0 && source.intrinsicHeight > 0)

            val dispatcher = StandardTestDispatcher(testScheduler)
            val clock = JvmTestFrameClock()
            val scope = CoroutineScope(dispatcher + SupervisorJob() + clock)
            val lifecycle = GlideLifecycleState(GlideLifecycleStatus.STARTED)
            try {
                val painter =
                    AnimatedImagePainter(
                        frameSource = source,
                        scope = scope,
                        lifecycleState = lifecycle,
                        filterQuality = FilterQuality.High,
                    )
                val intrinsic =
                    Size(source.intrinsicWidth.toFloat(), source.intrinsicHeight.toFloat())
                assertEquals(intrinsic, painter.intrinsicSize)

                val recording = JvmRecordingCanvas()
                drawJvmPainter(painter, recording, intrinsic)
                val frame0Skia = assertNotNull(recording.lastImage).asSkiaBitmap()
                assertTrue(frame0Skia.isImmutable)
                assertEquals(FilterQuality.High, recording.lastFilterQuality)

                painter.onRemembered()
                testScheduler.runCurrent()
                clock.sendFrame()
                testScheduler.runCurrent()

                clock.advanceByMillis(source.nextDelayMillis().coerceAtLeast(16L))
                testScheduler.runCurrent()
                assertEquals(1, painter.currentFrameIndex)
                drawJvmPainter(painter, recording, intrinsic)
                val frame1Skia = assertNotNull(recording.lastImage).asSkiaBitmap()
                assertNotEquals(frame0Skia, frame1Skia)

                clock.advanceByMillis(source.nextDelayMillis().coerceAtLeast(16L))
                testScheduler.runCurrent()
                assertTrue(frame0Skia.isClosed, "Retired frame 0 Bitmap should be closed")
                assertFalse(frame1Skia.isClosed)

                val indexBeforePause = painter.currentFrameIndex
                lifecycle.stop()
                testScheduler.runCurrent()
                assertFalse(painter.isAnimationRunning)
                clock.advanceByMillis(1_000L)
                testScheduler.runCurrent()
                assertEquals(indexBeforePause, painter.currentFrameIndex)

                lifecycle.start()
                testScheduler.runCurrent()
                assertTrue(painter.isAnimationRunning)

                painter.onForgotten()
                painter.onForgotten()
                testScheduler.runCurrent()
                assertTrue(painter.isDisposed)
                assertTrue(source.isDisposed)
                assertTrue(frame1Skia.isClosed)
            } finally {
                scope.coroutineContext[Job]?.cancel()
            }
        }

    @Test
    fun skikoCodecFrameSource_honorsFiniteRepetitionCountAndRestartAndInvalidInputs() {
        val finiteGif =
            loadRepoFixtureBytes(
                "third_party/gif_decoder/src/test/resources/gif_netscape_iteration_1.gif"
            )
        val finiteSource = assertNotNull(SkikoCodecFrameSource.fromBytes(finiteGif))
        assertEquals(2, finiteSource.totalIterationCount)
        finiteSource.advance()
        val f0 = assertNotNull(finiteSource.decodeCurrentFrameBitmap())
        val f0Skia = f0.asSkiaBitmap()
        finiteSource.reset()
        assertTrue(f0Skia.isClosed, "reset() should deterministically close cached frame Bitmap")
        finiteSource.dispose()
        assertTrue(finiteSource.isDisposed)

        assertNull(SkikoCodecFrameSource.fromBytes(ByteArray(0)))
        assertNull(SkikoCodecFrameSource.fromBytes("not-a-webp".encodeToByteArray()))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun animatedBytesToPainter_routesBothGifAndWebpUnderHeadlessJvm() = runTest {
        val gifBytes = loadRepoFixtureBytes("instrumentation/src/main/res/raw/dl_world_anim.gif")
        val webpBytes =
            loadRepoFixtureBytes("instrumentation/src/main/res/raw/dl_world_anim_webp.webp")
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(dispatcher + SupervisorJob())
        try {
            val gifPainter =
                assertIs<AnimatedImagePainter>(
                    animatedBytesToPainter(
                        encodedBytes = gifBytes,
                        scope = scope,
                        filterQuality = FilterQuality.None,
                    )
                )
            val webpPainter =
                assertIs<AnimatedImagePainter>(
                    animatedBytesToPainter(
                        encodedBytes = webpBytes,
                        scope = scope,
                        filterQuality = FilterQuality.High,
                    )
                )
            val invalidPainter =
                animatedBytesToPainter(encodedBytes = byteArrayOf(1, 2, 3), scope = scope)
            assertIs<EmptyPlatformImagePainter>(invalidPainter)

            gifPainter.onAbandoned()
            webpPainter.onForgotten()
            assertTrue(gifPainter.isDisposed)
            assertTrue(webpPainter.isDisposed)
        } finally {
            scope.coroutineContext[Job]?.cancel()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun animatedImagePainter_jvmCompositionStaysAtOneAcrossFrameAdvances() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = JvmTestFrameClock()
        val scope = CoroutineScope(dispatcher + SupervisorJob() + clock)
        val recomposer = Recomposer(scope.coroutineContext)
        val composition = Composition(JvmUnitApplier(), recomposer)
        val recomposerJob = scope.launch { recomposer.runRecomposeAndApplyChanges() }
        testScheduler.runCurrent()
        try {
            val painter =
                AnimatedImagePainter(
                    frameSource = createTwoColorFrameSource(),
                    scope = scope,
                    filterQuality = FilterQuality.High,
                )
            var compositionCount = 0
            composition.setContent {
                compositionCount++
                val remembered = remember { painter }
                assertEquals(Size(4f, 4f), remembered.intrinsicSize)
            }
            testScheduler.runCurrent()
            assertEquals(1, compositionCount)

            clock.sendFrame()
            testScheduler.runCurrent()
            repeat(4) {
                clock.advanceByMillis(50L)
                Snapshot.sendApplyNotifications()
                testScheduler.runCurrent()
            }
            assertEquals(1, compositionCount)

            val canvas = JvmRecordingCanvas()
            drawJvmPainter(painter, canvas, Size(8f, 8f))
            assertEquals(1, canvas.drawImageRectCount)
            assertEquals(FilterQuality.High, canvas.lastFilterQuality)
        } finally {
            composition.dispose()
            recomposer.cancel()
            recomposerJob.cancel()
            scope.coroutineContext[Job]?.cancel()
        }
    }

    private fun createTwoColorFrameSource(): AnimatedImageFrameSource {
        val frame0 =
            assertNotNull(
                gifFrameBufferToImageBitmap(
                    GifFrameBuffer(4, 4, IntArray(16) { 0xFFFF0000.toInt() }, hasAlpha = false)
                )
            )
        val frame1 =
            assertNotNull(
                gifFrameBufferToImageBitmap(
                    GifFrameBuffer(4, 4, IntArray(16) { 0xFF00FF00.toInt() }, hasAlpha = false)
                )
            )
        return object : AnimatedImageFrameSource {
            private var idx = -1
            override val intrinsicWidth: Int = 4
            override val intrinsicHeight: Int = 4
            override val frameCount: Int = 2
            override val totalIterationCount: Int = 0
            override val currentFrameIndex: Int
                get() = idx

            override fun advance() {
                idx = (idx + 1) % 2
            }

            override fun nextDelayMillis(): Long = 50L

            override fun decodeCurrentFrameBitmap(): ImageBitmap = if (idx == 0) frame0 else frame1

            override fun reset() {
                idx = -1
            }

            override fun dispose() = Unit
        }
    }
}

private fun drawJvmPainter(painter: Painter, canvas: Canvas, size: Size) {
    CanvasDrawScope().draw(
        density = Density(1f),
        layoutDirection = LayoutDirection.Ltr,
        canvas = canvas,
        size = size,
    ) {
        with(painter) { draw(size = size) }
    }
}

private fun assertExactReadPixels(bitmap: ImageBitmap, expectedArgb: IntArray) {
    val actual = IntArray(bitmap.width * bitmap.height)
    bitmap.readPixels(actual)
    for (i in expectedArgb.indices) {
        assertEquals(
            expectedArgb[i],
            actual[i],
            "Pixel $i mismatch: expected 0x${expectedArgb[i].toUInt().toString(16)} " +
                "but got 0x${actual[i].toUInt().toString(16)}",
        )
    }
}

private fun assertChannelToleranceReadPixels(
    bitmap: ImageBitmap,
    expectedArgb: IntArray,
    maxChannelDelta: Int,
) {
    val actual = IntArray(bitmap.width * bitmap.height)
    bitmap.readPixels(actual)
    for (i in expectedArgb.indices) {
        val exp = expectedArgb[i]
        val act = actual[i]
        for (shift in intArrayOf(24, 16, 8, 0)) {
            val eCh = (exp ushr shift) and 0xFF
            val aCh = (act ushr shift) and 0xFF
            assertTrue(
                abs(eCh - aCh) <= maxChannelDelta,
                "Pixel $i shift $shift mismatch: expected $eCh vs actual $aCh " +
                    "(exp=0x${exp.toUInt().toString(16)} act=0x${act.toUInt().toString(16)})",
            )
        }
    }
}

private fun createSolidSkiaImage(width: Int, height: Int, argb: Int): SkiaImage {
    val bytes = ByteArray(width * height * 4)
    for (i in 0 until width * height) {
        val off = i * 4
        bytes[off] = (argb and 0xFF).toByte()
        bytes[off + 1] = ((argb ushr 8) and 0xFF).toByte()
        bytes[off + 2] = ((argb ushr 16) and 0xFF).toByte()
        bytes[off + 3] = ((argb ushr 24) and 0xFF).toByte()
    }
    val info =
        ImageInfo(width, height, ColorType.BGRA_8888, ColorAlphaType.UNPREMUL, ColorSpace.sRGB)
    return SkiaImage.makeRaster(info, bytes, width * 4)
}

private fun loadRepoFixtureBytes(relativePath: String): ByteArray {
    var dir: File? = File(".").canonicalFile
    while (dir != null) {
        val candidate = File(dir, relativePath)
        if (candidate.isFile) {
            return candidate.readBytes()
        }
        dir = dir.parentFile
    }
    error("Fixture not found: $relativePath (cwd=${File(".").canonicalPath})")
}

private class JvmTestFrameClock : MonotonicFrameClock {
    private var timeNanos: Long = 0L
    private val waiters = mutableListOf<Pair<CancellableContinuation<Any?>, (Long) -> Any?>>()

    @Suppress("UNCHECKED_CAST")
    override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R =
        suspendCancellableCoroutine { cont ->
            val entry = (cont as CancellableContinuation<Any?>) to (onFrame as (Long) -> Any?)
            waiters.add(entry)
            cont.invokeOnCancellation { waiters.remove(entry) }
        }

    fun sendFrame(nanos: Long = timeNanos) {
        timeNanos = nanos
        val current = waiters.toList()
        waiters.clear()
        for ((cont, cb) in current) {
            if (cont.isActive) {
                cont.resumeWith(runCatching { cb(nanos) })
            }
        }
    }

    fun advanceByMillis(millis: Long) {
        sendFrame(timeNanos + millis * 1_000_000L)
    }
}

private class JvmUnitApplier : AbstractApplier<Unit>(Unit) {
    override fun insertTopDown(index: Int, instance: Unit) = Unit

    override fun insertBottomUp(index: Int, instance: Unit) = Unit

    override fun remove(index: Int, count: Int) = Unit

    override fun move(from: Int, to: Int, count: Int) = Unit

    override fun onClear() = Unit
}

@Suppress("TooManyFunctions")
private class JvmRecordingCanvas : Canvas {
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

    override fun concat(matrix: androidx.compose.ui.graphics.Matrix) = Unit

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
