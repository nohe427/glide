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
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.cinterop.ExperimentalForeignApi
import platform.AppKit.NSImage
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.kCGBitmapByteOrder32Little
import platform.CoreGraphics.kCGColorSpaceDisplayP3
import platform.CoreGraphics.kCGColorSpaceSRGB
import platform.Foundation.NSMakeSize

class MacosPlatformImagePainterTest {
    @Test
    fun nsImageToPainter1xAndZeroSizeReturnBitmapPainterWithFilterQuality() {
        val cg20x10 =
            createTestCgImage(
                width = 20,
                height = 10,
                bytesPerRow = 80,
                bitsPerComponent = 8,
                bitsPerPixel = 32,
                bitmapInfo =
                    CGImageAlphaInfo.kCGImageAlphaPremultipliedFirst.value or
                        kCGBitmapByteOrder32Little,
                colorSpaceName = kCGColorSpaceSRGB,
                rawBytes = ByteArray(80 * 10) { 0xFF.toByte() },
            )
        try {
            val ns1x = NSImage(cGImage = cg20x10, size = NSMakeSize(20.0, 10.0))
            val painter1x = ns1x.toPainter(FilterQuality.Medium)
            assertIs<BitmapPainter>(painter1x)
            assertEquals(Size(20f, 10f), painter1x.intrinsicSize)
            val canvas1x = AppleRecordingCanvas()
            drawWithCanvas(painter1x, canvas1x, Size(20f, 10f))
            assertEquals(1, canvas1x.drawImageRectCount)
            assertEquals(FilterQuality.Medium, canvas1x.lastFilterQuality)

            val nsZeroSize = NSImage(cGImage = cg20x10, size = NSMakeSize(0.0, 0.0))
            val zeroSizePainter = nsZeroSize.toPainter()
            assertIs<BitmapPainter>(zeroSizePainter)
            assertEquals(Size(20f, 10f), zeroSizePainter.intrinsicSize)
        } finally {
            CGImageRelease(cg20x10)
        }

        assertIs<EmptyPlatformImagePainter>(NSImage().toPainter())
    }

    @Test
    fun nsImageToPainter2xComputesLogicalScaleAndDisposesSafely() {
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
            val ns2x = NSImage(cGImage = cg40x20, size = NSMakeSize(20.0, 10.0))
            val painter2x = assertIs<RetinaScaledPainter>(ns2x.toPainter(FilterQuality.High))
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
            assertTrue(ns2x.isValid())
        } finally {
            CGImageRelease(cg40x20)
        }
    }

    @Test
    fun nsImageToPainter3xPreservesDisplayP3AndDisposesOnAbandoned() {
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
            val ns3x = NSImage(cGImage = cg90x60P3, size = NSMakeSize(30.0, 20.0))
            val painter3x = assertIs<RetinaScaledPainter>(ns3x.toPainter())
            assertEquals(90, painter3x.imageBitmap.width)
            assertEquals(60, painter3x.imageBitmap.height)
            assertEquals(3.0f, painter3x.scale)
            assertEquals(Size(30f, 20f), painter3x.intrinsicSize)
            assertEquals(ColorSpaces.DisplayP3, painter3x.imageBitmap.colorSpace)
            painter3x.onAbandoned()
            assertTrue(painter3x.imageBitmap.asSkiaBitmap().isClosed)
        } finally {
            CGImageRelease(cg90x60P3)
        }
    }
}
