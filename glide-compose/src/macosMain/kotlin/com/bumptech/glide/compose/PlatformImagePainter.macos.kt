@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package com.bumptech.glide.compose

import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import kotlin.math.roundToInt
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.autoreleasepool
import kotlinx.cinterop.cValue
import kotlinx.cinterop.convert
import kotlinx.cinterop.useContents
import platform.AppKit.NSImage
import platform.CoreGraphics.CGImageGetWidth
import platform.Foundation.NSOperatingSystemVersion
import platform.Foundation.NSProcessInfo

private const val MACOS_ACCURATE_GIF_LOOP_COUNT_MAJOR_VERSION = 11

internal actual fun ensurePlatformPainterMemoryWarningRegistered() = Unit

internal actual fun imageIoGifLoopCountIncludesInitialPlay(): Boolean =
    NSProcessInfo.processInfo.isOperatingSystemAtLeastVersion(
        cValue<NSOperatingSystemVersion> {
            majorVersion = MACOS_ACCURATE_GIF_LOOP_COUNT_MAJOR_VERSION.convert()
            minorVersion = 0.convert()
            patchVersion = 0.convert()
        }
    )

/**
 * Converts this AppKit [NSImage] into a Compose [Painter] by extracting its backing `CGImageRef`
 * via `CGImageForProposedRect` inside an `autoreleasepool` and computing logical scale from
 * `pixelWidth / NSImage.size.width` (returning [BitmapPainter] at `@1x`, or [RetinaScaledPainter]
 * when `scale > 1.0`).
 */
internal fun NSImage.toPainter(
    filterQuality: FilterQuality = DrawScope.DefaultFilterQuality
): Painter {
    ensurePlatformPainterMemoryWarningRegistered()
    val (logicalWidth, logicalHeight) = size.useContents { width to height }
    val fallbackWidth =
        if (logicalWidth.isFinite()) logicalWidth.roundToInt().coerceAtLeast(0) else 0
    val fallbackHeight =
        if (logicalHeight.isFinite()) logicalHeight.roundToInt().coerceAtLeast(0) else 0

    val extracted: Pair<ImageBitmap, Int>? = autoreleasepool {
        // CGImageForProposedRect returns an autoreleased/receiver-owned CGImageRef; never release.
        val cgImg = CGImageForProposedRect(proposedDestRect = null, context = null, hints = null)
        if (cgImg == null) {
            null
        } else {
            val bitmap = cgImageToComposeImageBitmap(cgImg)
            if (bitmap == null) {
                null
            } else {
                bitmap to CGImageGetWidth(cgImg).toInt()
            }
        }
    }
    if (extracted == null) {
        return EmptyPlatformImagePainter(fallbackWidth, fallbackHeight)
    }

    val (imageBitmap, pixelWidth) = extracted
    val scaleFactor =
        if (logicalWidth > 0.0 && logicalWidth.isFinite()) {
            (pixelWidth.toDouble() / logicalWidth).toFloat()
        } else {
            1.0f
        }
    return if (scaleFactor > 1.0f && scaleFactor.isFinite()) {
        RetinaScaledPainter(
            imageBitmap = imageBitmap,
            scale = scaleFactor,
            filterQuality = filterQuality,
        )
    } else {
        BitmapPainter(imageBitmap, filterQuality = filterQuality)
    }
}
