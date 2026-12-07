@file:OptIn(ExperimentalForeignApi::class)
@file:Suppress("MagicNumber")

package com.bumptech.glide.compose

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.Vertices
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import com.bumptech.glide.core.ApplePlatformImage
import com.bumptech.glide.core.gifdecoder.GifFrameBuffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.Path as OkioPath
import okio.Path.Companion.toPath
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorSpace as SkiaColorSpace
import platform.CoreFoundation.CFDataCreate
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.kCFAllocatorDefault
import platform.CoreGraphics.CGColorRenderingIntent
import platform.CoreGraphics.CGColorSpaceCreateDeviceGray
import platform.CoreGraphics.CGColorSpaceCreateWithName
import platform.CoreGraphics.CGColorSpaceRef
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGDataProviderCreateWithCFData
import platform.CoreGraphics.CGDataProviderRelease
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGImageCreate
import platform.CoreGraphics.CGImageRef
import platform.CoreGraphics.kCGBitmapByteOrder32Big
import platform.CoreGraphics.kCGBitmapByteOrder32Little
import platform.CoreGraphics.kCGColorSpaceDisplayP3
import platform.CoreGraphics.kCGColorSpaceSRGB
import platform.Foundation.NSFileManager
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID

@OptIn(ExperimentalCoroutinesApi::class)
class ApplePlatformImagePainterTest {
    @Test
    fun directFastPathBgraLittlePaddedStridePreservesPixelsAndPremul() {
        val bgraBytes = ByteArray(28 * 2)
        writeBytes4(bgraBytes, 0, 0x00, 0x00, 0xFF, 0xFF)
        writeBytes4(bgraBytes, 4, 0x00, 0xFF, 0x00, 0xFF)
        writeBytes4(bgraBytes, 8, 0xFF, 0x00, 0x00, 0xFF)
        writeBytes4(bgraBytes, 28, 0x00, 0x00, 0x80, 0x80)
        writeBytes4(bgraBytes, 32, 0xFF, 0xFF, 0xFF, 0xFF)
        writeBytes4(bgraBytes, 36, 0x10, 0x20, 0x30, 0xFF)

        val bgraImage =
            ApplePlatformImage(
                createTestCgImage(
                    width = 3,
                    height = 2,
                    bytesPerRow = 28,
                    bitsPerComponent = 8,
                    bitsPerPixel = 32,
                    bitmapInfo =
                        CGImageAlphaInfo.kCGImageAlphaPremultipliedFirst.value or
                            kCGBitmapByteOrder32Little,
                    colorSpaceName = kCGColorSpaceSRGB,
                    rawBytes = bgraBytes,
                )
            )
        try {
            val painter = assertIs<AppleBitmapPainter>(bgraImage.toPainter())
            assertEquals(Size(3f, 2f), painter.intrinsicSize)
            assertEquals(ColorSpaces.Srgb, painter.imageBitmap.colorSpace)
            assertEquals(ColorAlphaType.PREMUL, painter.imageBitmap.asSkiaBitmap().alphaType)

            val readBack = IntArray(6)
            painter.imageBitmap.readPixels(readBack)
            assertEquals(0xFFFF0000.toInt(), readBack[0])
            assertEquals(0xFF00FF00.toInt(), readBack[1])
            assertEquals(0xFF0000FF.toInt(), readBack[2])
            assertEquals(0x80, (readBack[3] ushr 24) and 0xFF)
            assertTrue(((readBack[3] ushr 16) and 0xFF) >= 0xFE)
            assertEquals(0, (readBack[3] ushr 8) and 0xFF)
            assertEquals(0, readBack[3] and 0xFF)
            assertEquals(0xFFFFFFFF.toInt(), readBack[4])
            assertEquals(0xFF302010.toInt(), readBack[5])
            painter.onForgotten()
        } finally {
            bgraImage.recycle()
        }
    }

    @Test
    fun directFastPathRgbaBigPreservesPixelsAndPremul() {
        val rgbaBytes =
            byteArrayOf(
                0x11.toByte(),
                0x22.toByte(),
                0x33.toByte(),
                0xFF.toByte(),
                0x00.toByte(),
                0x80.toByte(),
                0x00.toByte(),
                0x80.toByte(),
            )
        val rgbaImage =
            ApplePlatformImage(
                createTestCgImage(
                    width = 2,
                    height = 1,
                    bytesPerRow = 8,
                    bitsPerComponent = 8,
                    bitsPerPixel = 32,
                    bitmapInfo =
                        CGImageAlphaInfo.kCGImageAlphaPremultipliedLast.value or
                            kCGBitmapByteOrder32Big,
                    colorSpaceName = kCGColorSpaceSRGB,
                    rawBytes = rgbaBytes,
                )
            )
        try {
            val painter = assertIs<AppleBitmapPainter>(rgbaImage.toPainter())
            assertEquals(ColorSpaces.Srgb, painter.imageBitmap.colorSpace)
            assertEquals(ColorAlphaType.PREMUL, painter.imageBitmap.asSkiaBitmap().alphaType)
            val readBack = IntArray(2)
            painter.imageBitmap.readPixels(readBack)
            assertEquals(0xFF112233.toInt(), readBack[0])
            assertEquals(0x80, (readBack[1] ushr 24) and 0xFF)
            assertTrue(((readBack[1] ushr 8) and 0xFF) >= 0xFE)
            painter.onForgotten()
        } finally {
            rgbaImage.recycle()
        }
    }

    @Test
    fun displayP3ColorSpacePreservedAcrossFastPathAndFallback() {
        val p3Direct =
            ApplePlatformImage(
                createTestCgImage(
                    width = 1,
                    height = 1,
                    bytesPerRow = 4,
                    bitsPerComponent = 8,
                    bitsPerPixel = 32,
                    bitmapInfo =
                        CGImageAlphaInfo.kCGImageAlphaPremultipliedFirst.value or
                            kCGBitmapByteOrder32Little,
                    colorSpaceName = kCGColorSpaceDisplayP3,
                    rawBytes = byteArrayOf(0x00, 0x00, 0xFF.toByte(), 0xFF.toByte()),
                )
            )
        try {
            val painter = assertIs<AppleBitmapPainter>(p3Direct.toPainter())
            assertEquals(ColorSpaces.DisplayP3, painter.imageBitmap.colorSpace)
            assertEquals(SkiaColorSpace.displayP3, painter.imageBitmap.asSkiaBitmap().colorSpace)
            assertEquals(ColorAlphaType.PREMUL, painter.imageBitmap.asSkiaBitmap().alphaType)
            painter.onForgotten()
        } finally {
            p3Direct.recycle()
        }

        val p3Fallback =
            ApplePlatformImage(
                createTestCgImage(
                    width = 1,
                    height = 1,
                    bytesPerRow = 4,
                    bitsPerComponent = 8,
                    bitsPerPixel = 32,
                    bitmapInfo =
                        CGImageAlphaInfo.kCGImageAlphaNoneSkipLast.value or kCGBitmapByteOrder32Big,
                    colorSpaceName = kCGColorSpaceDisplayP3,
                    rawBytes = byteArrayOf(0xFF.toByte(), 0x00, 0x00, 0x00),
                )
            )
        try {
            val painter = assertIs<AppleBitmapPainter>(p3Fallback.toPainter())
            assertEquals(ColorSpaces.DisplayP3, painter.imageBitmap.colorSpace)
            assertEquals(SkiaColorSpace.displayP3, painter.imageBitmap.asSkiaBitmap().colorSpace)
            assertEquals(ColorAlphaType.PREMUL, painter.imageBitmap.asSkiaBitmap().alphaType)
            painter.onForgotten()
        } finally {
            p3Fallback.recycle()
        }
    }

    @Test
    fun fallbackPathHandlesStraightAlphaAndNoneSkipAccurately() {
        val straightImage =
            ApplePlatformImage(
                createTestCgImage(
                    width = 1,
                    height = 1,
                    bytesPerRow = 4,
                    bitsPerComponent = 8,
                    bitsPerPixel = 32,
                    bitmapInfo =
                        CGImageAlphaInfo.kCGImageAlphaLast.value or kCGBitmapByteOrder32Big,
                    colorSpaceName = kCGColorSpaceSRGB,
                    rawBytes = byteArrayOf(200.toByte(), 100.toByte(), 50.toByte(), 128.toByte()),
                )
            )
        try {
            val painter = assertIs<AppleBitmapPainter>(straightImage.toPainter())
            assertEquals(ColorAlphaType.PREMUL, painter.imageBitmap.asSkiaBitmap().alphaType)
            val px = IntArray(1)
            painter.imageBitmap.readPixels(px)
            assertEquals(128, (px[0] ushr 24) and 0xFF)
            assertTrue(((px[0] ushr 16) and 0xFF) in 195..205)
            painter.onForgotten()
        } finally {
            straightImage.recycle()
        }

        val noneSkipImage =
            ApplePlatformImage(
                createTestCgImage(
                    width = 1,
                    height = 1,
                    bytesPerRow = 4,
                    bitsPerComponent = 8,
                    bitsPerPixel = 32,
                    bitmapInfo =
                        CGImageAlphaInfo.kCGImageAlphaNoneSkipLast.value or kCGBitmapByteOrder32Big,
                    colorSpaceName = kCGColorSpaceSRGB,
                    rawBytes = byteArrayOf(0x11, 0x22, 0x33, 0x00),
                )
            )
        try {
            val painter = assertIs<AppleBitmapPainter>(noneSkipImage.toPainter())
            val px = IntArray(1)
            painter.imageBitmap.readPixels(px)
            assertEquals(0xFF112233.toInt(), px[0])
            painter.onForgotten()
        } finally {
            noneSkipImage.recycle()
        }
    }

    @Test
    fun fallbackPathHandlesDeviceGrayColorSpaceAccurately() {
        val grayCs = assertNotNull(CGColorSpaceCreateDeviceGray())
        val grayCgImage =
            try {
                createTestCgImageWithColorSpace(
                    width = 2,
                    height = 1,
                    bytesPerRow = 2,
                    bitsPerComponent = 8,
                    bitsPerPixel = 8,
                    bitmapInfo = CGImageAlphaInfo.kCGImageAlphaNone.value,
                    colorSpace = grayCs,
                    rawBytes = byteArrayOf(0x00, 0xFF.toByte()),
                )
            } finally {
                CGColorSpaceRelease(grayCs)
            }
        val grayImage = ApplePlatformImage(grayCgImage)
        try {
            val painter = assertIs<AppleBitmapPainter>(grayImage.toPainter())
            assertEquals(ColorSpaces.Srgb, painter.imageBitmap.colorSpace)
            assertEquals(ColorAlphaType.PREMUL, painter.imageBitmap.asSkiaBitmap().alphaType)
            val px = IntArray(2)
            painter.imageBitmap.readPixels(px)
            assertEquals(0xFF000000.toInt(), px[0])
            assertEquals(0xFFFFFFFF.toInt(), px[1])
            painter.onForgotten()
        } finally {
            grayImage.recycle()
        }
    }

    @Test
    fun filterQualityPropagatesIntoAppleBitmapPainterAndDefaultsToLow() {
        val image = createSolidSrgbAppleImage(width = 4, height = 4)
        try {
            val defaultPainter = assertIs<AppleBitmapPainter>(image.toPainter())
            val defaultCanvas = AppleRecordingCanvas()
            drawWithCanvas(defaultPainter, defaultCanvas, Size(4f, 4f))
            assertEquals(1, defaultCanvas.drawImageRectCount)
            assertEquals(FilterQuality.Low, defaultCanvas.lastFilterQuality)
            defaultPainter.onForgotten()

            for (quality in
                listOf(
                    FilterQuality.None,
                    FilterQuality.Low,
                    FilterQuality.Medium,
                    FilterQuality.High,
                )) {
                val painter = assertIs<AppleBitmapPainter>(image.toPainter(quality))
                val canvas = AppleRecordingCanvas()
                drawWithCanvas(painter, canvas, Size(8f, 8f))
                assertEquals(1, canvas.drawImageRectCount)
                assertEquals(quality, canvas.lastFilterQuality)
                painter.onForgotten()
            }
        } finally {
            image.recycle()
        }
    }

    @Test
    fun rememberObserverDisposalClosesOwnedSkiaBitmapWithoutRecyclingCoreImage() {
        val image = createSolidSrgbAppleImage(width = 4, height = 4)
        try {
            val painterA = assertIs<AppleBitmapPainter>(image.toPainter())
            val painterB = assertIs<AppleBitmapPainter>(image.toPainter())
            painterA.onRemembered()
            painterB.onRemembered()

            painterA.onForgotten()
            painterA.onForgotten()
            assertTrue(painterA.isDisposed)
            assertTrue(painterA.imageBitmap.asSkiaBitmap().isClosed)
            assertFalse(image.isRecycled)

            val disposedCanvas = AppleRecordingCanvas()
            drawWithCanvas(painterA, disposedCanvas, Size(4f, 4f))
            assertEquals(0, disposedCanvas.drawImageRectCount)

            assertFalse(painterB.isDisposed)
            assertFalse(painterB.imageBitmap.asSkiaBitmap().isClosed)
            val activeCanvas = AppleRecordingCanvas()
            drawWithCanvas(painterB, activeCanvas, Size(4f, 4f))
            assertEquals(1, activeCanvas.drawImageRectCount)

            painterB.onAbandoned()
            assertTrue(painterB.isDisposed)
            assertTrue(painterB.imageBitmap.asSkiaBitmap().isClosed)
            assertFalse(image.isRecycled)
        } finally {
            image.recycle()
        }

        assertIs<EmptyPlatformImagePainter>(image.toPainter())
    }

    @Test
    fun gifFrameBufferToImageBitmapConvertsPixelsAndRejectsInvalidBuffers() {
        val pixels =
            intArrayOf(
                0xFFFF0000.toInt(),
                0xFF00FF00.toInt(),
                0xFF0000FF.toInt(),
                0x80FFFFFF.toInt(),
            )
        val bitmap =
            assertNotNull(
                gifFrameBufferToImageBitmap(
                    GifFrameBuffer(width = 2, height = 2, pixels = pixels, hasAlpha = true)
                )
            )
        assertEquals(2, bitmap.width)
        assertEquals(2, bitmap.height)
        val readBack = IntArray(4)
        bitmap.readPixels(readBack)
        assertEquals(pixels[0], readBack[0])
        assertEquals(pixels[1], readBack[1])
        assertEquals(pixels[2], readBack[2])
        assertEquals(pixels[3], readBack[3])
        closeImageBitmapSafely(bitmap)

        assertNull(gifFrameBufferToImageBitmap(GifFrameBuffer(0, 2, pixels, false)))
        assertNull(gifFrameBufferToImageBitmap(GifFrameBuffer(2, 0, pixels, false)))
        assertNull(gifFrameBufferToImageBitmap(GifFrameBuffer(2, 2, IntArray(3), false)))
    }

    @Test
    fun scratchPoolPurgesOnlyIdleBuffersAndNeverAffectsActivePainters() {
        purgeApplePainterScratchBuffers()
        assertEquals(0, ApplePainterScratchPool.idleBufferCount)

        val image = createSolidSrgbAppleImage(width = 4, height = 4)
        try {
            val activePainter = assertIs<AppleBitmapPainter>(image.toPainter())
            activePainter.onRemembered()
            assertTrue(ApplePainterScratchPool.idleBufferCount >= 1)
            assertTrue(ApplePainterScratchPool.idleByteSize >= 64)

            val purged = purgeApplePainterScratchBuffers()
            assertTrue(purged >= 1)
            assertEquals(0, ApplePainterScratchPool.idleBufferCount)
            assertEquals(0, ApplePainterScratchPool.idleByteSize)

            assertFalse(activePainter.isDisposed)
            assertFalse(activePainter.imageBitmap.asSkiaBitmap().isClosed)
            val canvas = AppleRecordingCanvas()
            drawWithCanvas(activePainter, canvas, Size(4f, 4f))
            assertEquals(1, canvas.drawImageRectCount)

            activePainter.onForgotten()
        } finally {
            image.recycle()
        }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class AppleAnimatedImagePainterTest {
    @Test
    fun coreGifFrameSourceAnimatesThroughAnimatedImagePainterWithLifecycle() = runTest {
        val gifBytes =
            loadAppleTestFixture(
                "third_party/gif_decoder/src/test/resources/gif_netscape_iteration_1.gif"
            )
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = AppleManualFrameClock()
        val scope = CoroutineScope(dispatcher + SupervisorJob() + clock)
        val lifecycle = GlideLifecycleState(GlideLifecycleStatus.STARTED)
        try {
            val frameSource =
                assertNotNull(
                    createAppleAnimatedImageFrameSource(gifBytes, preferCoreGifDecoder = true)
                )
            assertEquals(4, frameSource.frameCount)
            assertEquals(2, frameSource.totalIterationCount)
            val painter =
                AnimatedImagePainter(
                    frameSource = frameSource,
                    scope = scope,
                    lifecycleState = lifecycle,
                    filterQuality = FilterQuality.Medium,
                )
            painter.onRemembered()
            testScheduler.runCurrent()

            val canvas = AppleRecordingCanvas()
            drawWithCanvas(painter, canvas, Size(32f, 32f))
            assertEquals(1, canvas.drawImageRectCount)
            assertEquals(FilterQuality.Medium, canvas.lastFilterQuality)

            assertTrue(painter.isAnimationRunning)
            clock.sendFrame()
            testScheduler.runCurrent()
            clock.advanceByMillis(frameSource.nextDelayMillis().coerceAtLeast(16L))
            testScheduler.runCurrent()
            assertEquals(1, painter.currentFrameIndex)

            lifecycle.stop()
            testScheduler.runCurrent()
            assertFalse(painter.isAnimationRunning)

            lifecycle.start()
            testScheduler.runCurrent()
            assertTrue(painter.isAnimationRunning)

            painter.onForgotten()
            testScheduler.runCurrent()
            assertTrue(painter.isDisposed)
            assertEquals(-1, frameSource.currentFrameIndex)
        } finally {
            scope.coroutineContext[Job]?.cancel()
        }
    }

    @Test
    fun imageIoAnimatedFrameSourceLazilyDecodesAnimatedWebpAndDisposesCleanly() = runTest {
        val webpBytes = loadAppleTestFixture("library/test/src/test/resources/animated_webp.webp")
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = AppleManualFrameClock()
        val scope = CoroutineScope(dispatcher + SupervisorJob() + clock)
        try {
            val source = assertNotNull(AppleImageIoAnimatedFrameSource.fromBytes(webpBytes))
            assertEquals(4, source.frameCount)
            assertTrue(source.intrinsicWidth > 0 && source.intrinsicHeight > 0)
            assertEquals(
                AnimatedImagePainter.TOTAL_ITERATION_COUNT_FOREVER,
                source.totalIterationCount,
            )
            assertEquals(0, source.decodeCount)

            val painter =
                AnimatedImagePainter(
                    frameSource = source,
                    scope = scope,
                    filterQuality = FilterQuality.High,
                )
            assertEquals(1, source.decodeCount)
            assertEquals(0, painter.currentFrameIndex)

            painter.onRemembered()
            testScheduler.runCurrent()
            clock.sendFrame()
            testScheduler.runCurrent()

            clock.advanceByMillis(source.nextDelayMillis().coerceAtLeast(16L))
            testScheduler.runCurrent()
            assertEquals(1, painter.currentFrameIndex)
            assertEquals(2, source.decodeCount)

            clock.advanceByMillis(source.nextDelayMillis().coerceAtLeast(16L))
            testScheduler.runCurrent()
            assertEquals(2, painter.currentFrameIndex)
            assertEquals(3, source.decodeCount)

            val canvas = AppleRecordingCanvas()
            drawWithCanvas(painter, canvas, Size(64f, 64f))
            assertEquals(1, canvas.drawImageRectCount)
            assertEquals(FilterQuality.High, canvas.lastFilterQuality)

            painter.onForgotten()
            testScheduler.runCurrent()
            assertTrue(painter.isDisposed)
            assertEquals(-1, source.currentFrameIndex)
            assertNull(source.decodeCurrentFrameBitmap())
            source.dispose()
        } finally {
            scope.coroutineContext[Job]?.cancel()
        }
    }

    @Test
    fun imageIoAnimatedFrameSourceReadsFiniteLoopGifFromPathAndClosesOnDispose() {
        val finiteGifBytes =
            loadAppleTestFixture(
                "third_party/gif_decoder/src/test/resources/gif_netscape_iteration_1.gif"
            )
        val bytesSource =
            assertNotNull(
                AppleImageIoAnimatedFrameSource.fromBytes(finiteGifBytes),
                "Expected ImageIO bytes frame source for gif_netscape_iteration_1.gif",
            )
        assertEquals(4, bytesSource.frameCount, "Unexpected GIF frameCount from bytes")
        assertEquals(
            2,
            bytesSource.totalIterationCount,
            "Unexpected GIF totalIterationCount from bytes",
        )
        bytesSource.dispose()

        val tempDir = NSTemporaryDirectory().toPath() / "glide-compose-anim-${NSUUID().UUIDString}"
        FileSystem.SYSTEM.createDirectories(tempDir)
        val gifPath: OkioPath = tempDir / "sample.gif"
        try {
            FileSystem.SYSTEM.write(gifPath) { write(finiteGifBytes) }
            val pathSource =
                assertNotNull(
                    AppleImageIoAnimatedFrameSource.fromPath(gifPath),
                    "Expected ImageIO path frame source at $gifPath",
                )
            assertEquals(4, pathSource.frameCount, "Unexpected GIF frameCount from path")
            assertEquals(
                2,
                pathSource.totalIterationCount,
                "Unexpected GIF totalIterationCount from path",
            )
            val decodedFrames =
                List(4) { frameIdx ->
                    pathSource.advance()
                    val bitmap =
                        assertNotNull(
                            pathSource.decodeCurrentFrameBitmap(),
                            "Expected decoded GIF frame $frameIdx",
                        )
                    assertFalse(
                        bitmap.asSkiaBitmap().isClosed,
                        "Expected GIF frame $frameIdx to remain open immediately after decode",
                    )
                    bitmap
                }
            assertTrue(
                decodedFrames[0].asSkiaBitmap().isClosed,
                "Expected earlier GIF frame 0 to be closed once transition window moved on",
            )
            pathSource.dispose()
            assertTrue(
                decodedFrames.last().asSkiaBitmap().isClosed,
                "Expected last decoded GIF frame to be closed after source dispose()",
            )
        } finally {
            FileSystem.SYSTEM.deleteRecursively(tempDir, mustExist = false)
        }
    }

    @Test
    fun imageIoGifLoopCountNormalizesNetscapeModesAcrossOsVersions() {
        val parse = ImageIoMetadataReader::parseLoopCount
        assertEquals(1, parse(null, false))
        assertEquals(1, parse(null, true))
        assertEquals(AnimatedImagePainter.TOTAL_ITERATION_COUNT_FOREVER, parse(0, false))
        assertEquals(AnimatedImagePainter.TOTAL_ITERATION_COUNT_FOREVER, parse(0, true))
        assertEquals(2, parse(2, false))
        assertEquals(2, parse(1, true))

        val foreverGif =
            loadAppleTestFixture(
                "third_party/gif_decoder/src/test/resources/gif_netscape_iteration_0.gif"
            )
        val singleGif =
            loadAppleTestFixture(
                "third_party/gif_decoder/src/test/resources/gif_without_netscape_iteration.gif"
            )
        val foreverSource = assertNotNull(AppleImageIoAnimatedFrameSource.fromBytes(foreverGif))
        val singleSource = assertNotNull(AppleImageIoAnimatedFrameSource.fromBytes(singleGif))
        try {
            assertEquals(
                AnimatedImagePainter.TOTAL_ITERATION_COUNT_FOREVER,
                foreverSource.totalIterationCount,
                "Expected infinite iteration count for gif_netscape_iteration_0.gif, " +
                    "was ${foreverSource.totalIterationCount}",
            )
            assertEquals(
                1,
                singleSource.totalIterationCount,
                "Expected single iteration count for gif_without_netscape_iteration.gif, " +
                    "was ${singleSource.totalIterationCount}",
            )
        } finally {
            foreverSource.dispose()
            singleSource.dispose()
        }
    }

    @Test
    fun animatedImageBytesToPainterSelectsAnimatedPainterForGifAndWebpAndNullOnInvalid() = runTest {
        val gifBytes = loadAppleTestFixture("library/test/src/test/resources/test.gif")
        val webpBytes = loadAppleTestFixture("library/test/src/test/resources/animated_webp.webp")
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = AppleManualFrameClock()
        val scope = CoroutineScope(dispatcher + SupervisorJob() + clock)
        try {
            val gifPainter =
                assertIs<AnimatedImagePainter>(animatedImageBytesToPainter(gifBytes, scope))
            val webpPainter =
                assertIs<AnimatedImagePainter>(animatedImageBytesToPainter(webpBytes, scope))
            assertTrue(gifPainter.intrinsicSize != Size.Unspecified)
            assertTrue(webpPainter.intrinsicSize != Size.Unspecified)
            assertNull(animatedImageBytesToPainter(ByteArray(0), scope))
            assertNull(animatedImageBytesToPainter("invalid".encodeToByteArray(), scope))
            gifPainter.onAbandoned()
            webpPainter.onAbandoned()
        } finally {
            scope.coroutineContext[Job]?.cancel()
        }
    }
}

private fun createSolidSrgbAppleImage(width: Int, height: Int): ApplePlatformImage =
    ApplePlatformImage(
        createTestCgImage(
            width = width,
            height = height,
            bytesPerRow = width * 4,
            bitsPerComponent = 8,
            bitsPerPixel = 32,
            bitmapInfo =
                CGImageAlphaInfo.kCGImageAlphaPremultipliedFirst.value or
                    kCGBitmapByteOrder32Little,
            colorSpaceName = kCGColorSpaceSRGB,
            rawBytes = ByteArray(width * height * 4) { 0xFF.toByte() },
        )
    )

private fun writeBytes4(dst: ByteArray, offset: Int, b0: Int, b1: Int, b2: Int, b3: Int) {
    dst[offset] = b0.toByte()
    dst[offset + 1] = b1.toByte()
    dst[offset + 2] = b2.toByte()
    dst[offset + 3] = b3.toByte()
}

@Suppress("LongParameterList")
internal fun createTestCgImage(
    width: Int,
    height: Int,
    bytesPerRow: Int,
    bitsPerComponent: Int,
    bitsPerPixel: Int,
    bitmapInfo: UInt,
    colorSpaceName: CFStringRef?,
    rawBytes: ByteArray,
): CGImageRef {
    val colorSpace = checkNotNull(CGColorSpaceCreateWithName(colorSpaceName))
    return try {
        createTestCgImageWithColorSpace(
            width = width,
            height = height,
            bytesPerRow = bytesPerRow,
            bitsPerComponent = bitsPerComponent,
            bitsPerPixel = bitsPerPixel,
            bitmapInfo = bitmapInfo,
            colorSpace = colorSpace,
            rawBytes = rawBytes,
        )
    } finally {
        CGColorSpaceRelease(colorSpace)
    }
}

@Suppress("LongParameterList")
internal fun createTestCgImageWithColorSpace(
    width: Int,
    height: Int,
    bytesPerRow: Int,
    bitsPerComponent: Int,
    bitsPerPixel: Int,
    bitmapInfo: UInt,
    colorSpace: CGColorSpaceRef,
    rawBytes: ByteArray,
): CGImageRef {
    val cfData =
        checkNotNull(
            rawBytes.usePinned { pinned ->
                CFDataCreate(
                    kCFAllocatorDefault,
                    pinned.addressOf(0).reinterpret(),
                    rawBytes.size.convert(),
                )
            }
        )
    return try {
        val provider = checkNotNull(CGDataProviderCreateWithCFData(cfData))
        try {
            checkNotNull(
                CGImageCreate(
                    width = width.convert(),
                    height = height.convert(),
                    bitsPerComponent = bitsPerComponent.convert(),
                    bitsPerPixel = bitsPerPixel.convert(),
                    bytesPerRow = bytesPerRow.convert(),
                    space = colorSpace,
                    bitmapInfo = bitmapInfo,
                    provider = provider,
                    decode = null,
                    shouldInterpolate = false,
                    intent = CGColorRenderingIntent.kCGRenderingIntentDefault,
                )
            )
        } finally {
            CGDataProviderRelease(provider)
        }
    } finally {
        CFRelease(cfData)
    }
}

internal fun drawWithCanvas(painter: Painter, canvas: Canvas, size: Size) {
    CanvasDrawScope().draw(
        density = Density(1f),
        layoutDirection = LayoutDirection.Ltr,
        canvas = canvas,
        size = size,
    ) {
        with(painter) { draw(size = size) }
    }
}

internal fun loadAppleTestFixture(relativePath: String): ByteArray {
    val startDirs = buildList {
        val currentDir = NSFileManager.defaultManager.currentDirectoryPath
        if (currentDir.isNotEmpty()) {
            add(currentDir.toPath())
        }
        val executable = NSProcessInfo.processInfo.arguments.firstOrNull() as? String
        if (!executable.isNullOrEmpty()) {
            executable.toPath().parent?.let(::add)
        }
    }
    for (startDir in startDirs) {
        var dir: OkioPath? = startDir
        while (dir != null) {
            val candidate = dir / relativePath
            if (FileSystem.SYSTEM.exists(candidate)) {
                return FileSystem.SYSTEM.read(candidate) { readByteArray() }
            }
            dir = dir.parent
        }
    }
    error("Test fixture not found: $relativePath (searched from $startDirs)")
}

private class AppleManualFrameClock : MonotonicFrameClock {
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
        val snapshot = waiters.toList()
        waiters.clear()
        for ((cont, cb) in snapshot) {
            if (cont.isActive) {
                cont.resumeWith(runCatching { cb(nanos) })
            }
        }
    }

    fun advanceByMillis(millis: Long) {
        sendFrame(timeNanos + millis * 1_000_000L)
    }
}

@Suppress("TooManyFunctions")
internal class AppleRecordingCanvas : Canvas {
    var drawImageRectCount: Int = 0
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
        lastFilterQuality = paint.filterQuality
    }

    override fun drawPoints(pointMode: PointMode, points: List<Offset>, paint: Paint) = Unit

    override fun drawRawPoints(pointMode: PointMode, points: FloatArray, paint: Paint) = Unit

    override fun drawVertices(vertices: Vertices, blendMode: BlendMode, paint: Paint) = Unit

    override fun enableZ() = Unit

    override fun disableZ() = Unit
}
