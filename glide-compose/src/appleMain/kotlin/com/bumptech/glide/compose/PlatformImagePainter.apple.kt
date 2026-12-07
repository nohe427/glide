@file:OptIn(ExperimentalForeignApi::class)

package com.bumptech.glide.compose

import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.bumptech.glide.core.ApplePlatformImage
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.gifdecoder.GifFrameBuffer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image as SkiaImage
import org.jetbrains.skia.ImageInfo
import platform.CoreGraphics.CGBitmapContextCreate
import platform.CoreGraphics.CGColorSpaceCreateDeviceRGB
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGContextDrawImage
import platform.CoreGraphics.CGContextRelease
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGImageRef
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.kCGBitmapByteOrder32Big

private const val RGBA_BYTES_PER_PIXEL = 4
private const val BITS_PER_COMPONENT = 8uL

internal actual fun PlatformImage.platformToPainter(filterQuality: FilterQuality): Painter =
    when (this) {
        is ApplePlatformImage -> {
            val bitmap =
                if (!isRecycled && width > 0 && height > 0) {
                    cgImageToComposeImageBitmap(cgImage, width, height)
                } else {
                    null
                }
            if (bitmap != null) {
                BitmapPainter(bitmap, filterQuality = filterQuality)
            } else {
                EmptyPlatformImagePainter(width, height)
            }
        }
        else -> EmptyPlatformImagePainter(width, height)
    }

internal actual fun gifFrameBufferToImageBitmap(frame: GifFrameBuffer): ImageBitmap? {
    val rgbaBytes = argbPixelsToRgbaBytes(frame.pixels, frame.width, frame.height) ?: return null
    val alphaType = if (frame.hasAlpha) ColorAlphaType.UNPREMUL else ColorAlphaType.OPAQUE
    val imageInfo =
        ImageInfo(
            width = frame.width,
            height = frame.height,
            colorType = ColorType.RGBA_8888,
            alphaType = alphaType,
        )
    return SkiaImage.makeRaster(imageInfo, rgbaBytes, frame.width * RGBA_BYTES_PER_PIXEL)
        .toComposeImageBitmap()
}

private fun cgImageToComposeImageBitmap(
    cgImage: CGImageRef,
    width: Int,
    height: Int,
): ImageBitmap? {
    val bytesPerRowLong = width.toLong() * RGBA_BYTES_PER_PIXEL.toLong()
    val totalBytesLong = bytesPerRowLong * height.toLong()
    val isValidSize = totalBytesLong in 1L..Int.MAX_VALUE.toLong()
    val result =
        if (isValidSize) {
            val bytesPerRow = bytesPerRowLong.toInt()
            val rgbaBytes = ByteArray(totalBytesLong.toInt())
            if (drawCgImageToRgba(cgImage, width, height, bytesPerRow, rgbaBytes)) {
                val imageInfo =
                    ImageInfo(
                        width = width,
                        height = height,
                        colorType = ColorType.RGBA_8888,
                        alphaType = ColorAlphaType.PREMUL,
                    )
                SkiaImage.makeRaster(imageInfo, rgbaBytes, bytesPerRow).toComposeImageBitmap()
            } else {
                null
            }
        } else {
            null
        }
    return result
}

private fun drawCgImageToRgba(
    cgImage: CGImageRef,
    width: Int,
    height: Int,
    bytesPerRow: Int,
    rgbaBytes: ByteArray,
): Boolean {
    val colorSpace = CGColorSpaceCreateDeviceRGB() ?: return false
    return try {
        val bitmapInfo =
            CGImageAlphaInfo.kCGImageAlphaPremultipliedLast.value or kCGBitmapByteOrder32Big
        rgbaBytes.usePinned { pinned ->
            val context =
                CGBitmapContextCreate(
                    data = pinned.addressOf(0),
                    width = width.toULong(),
                    height = height.toULong(),
                    bitsPerComponent = BITS_PER_COMPONENT,
                    bytesPerRow = bytesPerRow.toULong(),
                    space = colorSpace,
                    bitmapInfo = bitmapInfo,
                )
            if (context == null) {
                false
            } else {
                try {
                    CGContextDrawImage(
                        context,
                        CGRectMake(0.0, 0.0, width.toDouble(), height.toDouble()),
                        cgImage,
                    )
                    true
                } finally {
                    CGContextRelease(context)
                }
            }
        }
    } finally {
        CGColorSpaceRelease(colorSpace)
    }
}
