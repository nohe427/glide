@file:OptIn(ExperimentalForeignApi::class)
@file:Suppress("MagicNumber")

package com.bumptech.glide.compose

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.painter.BitmapPainter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.cinterop.ExperimentalForeignApi
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.kCGBitmapByteOrder32Little
import platform.CoreGraphics.kCGColorSpaceDisplayP3
import platform.CoreGraphics.kCGColorSpaceSRGB
import platform.Foundation.NSNotificationCenter
import platform.UIKit.UIApplicationDidReceiveMemoryWarningNotification
import platform.UIKit.UIImage
import platform.UIKit.UIImageOrientation

class IosPlatformImagePainterTest {
    @Test
    fun uiImageToPainter1xReturnsBitmapPainterAnd2xReturnsRetinaScaledPainter() {
        val cg40x20 =
            createTestCgImage(
                width = 40,
                height = 20,
                bytesPerRow = 160,
                bitsPerComponent = 8,
                bitsPerPixel = 32,
                bitmapInfo =
                    CGImageAlphaInfo.kCGImageAlphaPremultipliedFirst.value or
                        kCGBitmapByteOrder32Little,
                colorSpaceName = kCGColorSpaceSRGB,
                rawBytes = ByteArray(160 * 20) { 0xFF.toByte() },
            )
        try {
            val ui1x =
                UIImage.imageWithCGImage(
                    cg40x20,
                    scale = 1.0,
                    orientation = UIImageOrientation.UIImageOrientationUp,
                )
            val painter1x = ui1x.toPainter(FilterQuality.Medium)
            assertIs<BitmapPainter>(painter1x)
            assertEquals(Size(40f, 20f), painter1x.intrinsicSize)
            val canvas1x = AppleRecordingCanvas()
            drawWithCanvas(painter1x, canvas1x, Size(40f, 20f))
            assertEquals(1, canvas1x.drawImageRectCount)
            assertEquals(FilterQuality.Medium, canvas1x.lastFilterQuality)

            val ui2x =
                UIImage.imageWithCGImage(
                    cg40x20,
                    scale = 2.0,
                    orientation = UIImageOrientation.UIImageOrientationUp,
                )
            val painter2x = assertIs<RetinaScaledPainter>(ui2x.toPainter(FilterQuality.High))
            assertEquals(40, painter2x.imageBitmap.width)
            assertEquals(20, painter2x.imageBitmap.height)
            assertEquals(2.0f, painter2x.scale)
            assertEquals(Size(20f, 10f), painter2x.intrinsicSize)
            val canvas2x = AppleRecordingCanvas()
            drawWithCanvas(painter2x, canvas2x, Size(20f, 10f))
            assertEquals(1, canvas2x.drawImageRectCount)
            assertEquals(FilterQuality.High, canvas2x.lastFilterQuality)
            painter2x.onForgotten()
            assertTrue(painter2x.isDisposed)
            assertTrue(painter2x.imageBitmap.asSkiaBitmap().isClosed)
            assertTrue(ui2x.CGImage != null)
        } finally {
            CGImageRelease(cg40x20)
        }
    }

    @Test
    fun uiImageToPainter3xDisplayP3AndEmptyUiImageHandledSafely() {
        val cg90x60P3 =
            createTestCgImage(
                width = 90,
                height = 60,
                bytesPerRow = 360,
                bitsPerComponent = 8,
                bitsPerPixel = 32,
                bitmapInfo =
                    CGImageAlphaInfo.kCGImageAlphaPremultipliedFirst.value or
                        kCGBitmapByteOrder32Little,
                colorSpaceName = kCGColorSpaceDisplayP3,
                rawBytes = ByteArray(360 * 60) { 0xFF.toByte() },
            )
        try {
            val ui3x =
                UIImage.imageWithCGImage(
                    cg90x60P3,
                    scale = 3.0,
                    orientation = UIImageOrientation.UIImageOrientationUp,
                )
            val painter3x = assertIs<RetinaScaledPainter>(ui3x.toPainter())
            assertEquals(90, painter3x.imageBitmap.width)
            assertEquals(60, painter3x.imageBitmap.height)
            assertEquals(Size(30f, 20f), painter3x.intrinsicSize)
            assertEquals(3.0f, painter3x.scale)
            assertEquals(ColorSpaces.DisplayP3, painter3x.imageBitmap.colorSpace)
            painter3x.onAbandoned()
            assertTrue(painter3x.imageBitmap.asSkiaBitmap().isClosed)
        } finally {
            CGImageRelease(cg90x60P3)
        }

        assertIs<EmptyPlatformImagePainter>(UIImage().toPainter())
    }

    @Test
    fun iosMemoryWarningNotificationPurgesIdleScratchWithoutFreeingActiveBitmaps() {
        purgeApplePainterScratchBuffers()

        val cgImage =
            createTestCgImage(
                width = 8,
                height = 8,
                bytesPerRow = 32,
                bitsPerComponent = 8,
                bitsPerPixel = 32,
                bitmapInfo =
                    CGImageAlphaInfo.kCGImageAlphaPremultipliedFirst.value or
                        kCGBitmapByteOrder32Little,
                colorSpaceName = kCGColorSpaceSRGB,
                rawBytes = ByteArray(32 * 8) { 0xFF.toByte() },
            )
        val ui2x =
            UIImage.imageWithCGImage(
                cgImage,
                scale = 2.0,
                orientation = UIImageOrientation.UIImageOrientationUp,
            )
        try {
            val activeRetinaPainter = assertIs<RetinaScaledPainter>(ui2x.toPainter())
            activeRetinaPainter.onRemembered()
            assertTrue(ApplePainterScratchPool.idleBufferCount >= 1)

            NSNotificationCenter.defaultCenter.postNotificationName(
                UIApplicationDidReceiveMemoryWarningNotification,
                `object` = null,
            )

            assertEquals(0, ApplePainterScratchPool.idleBufferCount)
            assertEquals(0, ApplePainterScratchPool.idleByteSize)
            assertFalse(activeRetinaPainter.isDisposed)
            assertFalse(activeRetinaPainter.imageBitmap.asSkiaBitmap().isClosed)

            val canvas = AppleRecordingCanvas()
            drawWithCanvas(activeRetinaPainter, canvas, Size(4f, 4f))
            assertEquals(1, canvas.drawImageRectCount)
            activeRetinaPainter.onForgotten()
        } finally {
            CGImageRelease(cgImage)
        }
    }

    @Test
    fun iosPainterMemoryWarningObserverRegisterAndUnregisterAreIdempotent() {
        val isolatedCenter = NSNotificationCenter()
        val warningName = "com.bumptech.glide.compose.test.MemoryWarning"
        var notifications = 0
        val observer =
            IosPainterMemoryWarningObserver(
                notificationCenter = isolatedCenter,
                notificationName = warningName,
                onMemoryWarning = { notifications++ },
            )
        try {
            assertFalse(observer.isRegistered)
            observer.register()
            observer.register()
            assertTrue(observer.isRegistered)

            isolatedCenter.postNotificationName(warningName, `object` = null)
            assertEquals(1, notifications)

            observer.unregister()
            observer.unregister()
            assertFalse(observer.isRegistered)
            isolatedCenter.postNotificationName(warningName, `object` = null)
            assertEquals(1, notifications)
        } finally {
            observer.unregister()
        }
    }
}
