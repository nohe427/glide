@file:OptIn(ExperimentalForeignApi::class)
@file:Suppress("TooManyFunctions")

package com.bumptech.glide.compose

import androidx.compose.runtime.RememberObserver
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.DefaultAlpha
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.IntSize
import com.bumptech.glide.core.ApplePlatformImage
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.gifdecoder.CoreGifHeader
import com.bumptech.glide.core.gifdecoder.CoreGifHeaderParser
import com.bumptech.glide.core.gifdecoder.GifFrameBuffer
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.DoubleVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.LongVar
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.plus
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.CoroutineScope
import okio.Buffer
import okio.FileSystem
import okio.IOException
import okio.Path
import org.jetbrains.skia.Bitmap as SkiaBitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorSpace as SkiaColorSpace
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import platform.CoreFoundation.CFDataCreate
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFDataRef
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionaryGetTypeID
import platform.CoreFoundation.CFDictionaryGetValue
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFDictionarySetValue
import platform.CoreFoundation.CFGetTypeID
import platform.CoreFoundation.CFMutableDictionaryRef
import platform.CoreFoundation.CFNumberGetTypeID
import platform.CoreFoundation.CFNumberGetValue
import platform.CoreFoundation.CFNumberRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringCompare
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.CFURLCreateFromFileSystemRepresentation
import platform.CoreFoundation.CFURLRef
import platform.CoreFoundation.kCFAllocatorDefault
import platform.CoreFoundation.kCFBooleanFalse
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFNumberFloat64Type
import platform.CoreFoundation.kCFNumberSInt64Type
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.CoreGraphics.CGBitmapContextCreate
import platform.CoreGraphics.CGColorSpaceCopyName
import platform.CoreGraphics.CGColorSpaceCreateDeviceRGB
import platform.CoreGraphics.CGColorSpaceCreateWithName
import platform.CoreGraphics.CGColorSpaceGetModel
import platform.CoreGraphics.CGColorSpaceGetName
import platform.CoreGraphics.CGColorSpaceRef
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGContextClearRect
import platform.CoreGraphics.CGContextDrawImage
import platform.CoreGraphics.CGContextRelease
import platform.CoreGraphics.CGDataProviderCopyData
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGImageGetAlphaInfo
import platform.CoreGraphics.CGImageGetBitmapInfo
import platform.CoreGraphics.CGImageGetBitsPerComponent
import platform.CoreGraphics.CGImageGetBitsPerPixel
import platform.CoreGraphics.CGImageGetBytesPerRow
import platform.CoreGraphics.CGImageGetColorSpace
import platform.CoreGraphics.CGImageGetDataProvider
import platform.CoreGraphics.CGImageGetHeight
import platform.CoreGraphics.CGImageGetWidth
import platform.CoreGraphics.CGImageRef
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.kCGBitmapByteOrder32Big
import platform.CoreGraphics.kCGBitmapByteOrder32Little
import platform.CoreGraphics.kCGBitmapByteOrderDefault
import platform.CoreGraphics.kCGBitmapByteOrderMask
import platform.CoreGraphics.kCGBitmapFloatComponents
import platform.CoreGraphics.kCGColorSpaceDisplayP3
import platform.CoreGraphics.kCGColorSpaceModelRGB
import platform.CoreGraphics.kCGColorSpaceSRGB
import platform.ImageIO.CGImageSourceCopyProperties
import platform.ImageIO.CGImageSourceCopyPropertiesAtIndex
import platform.ImageIO.CGImageSourceCreateImageAtIndex
import platform.ImageIO.CGImageSourceCreateWithData
import platform.ImageIO.CGImageSourceCreateWithURL
import platform.ImageIO.CGImageSourceGetCount
import platform.ImageIO.CGImageSourceRef
import platform.ImageIO.kCGImagePropertyGIFCanvasPixelHeight
import platform.ImageIO.kCGImagePropertyGIFCanvasPixelWidth
import platform.ImageIO.kCGImagePropertyGIFDelayTime
import platform.ImageIO.kCGImagePropertyGIFDictionary
import platform.ImageIO.kCGImagePropertyGIFLoopCount
import platform.ImageIO.kCGImagePropertyGIFUnclampedDelayTime
import platform.ImageIO.kCGImagePropertyPixelHeight
import platform.ImageIO.kCGImagePropertyPixelWidth
import platform.ImageIO.kCGImagePropertyWebPCanvasPixelHeight
import platform.ImageIO.kCGImagePropertyWebPCanvasPixelWidth
import platform.ImageIO.kCGImagePropertyWebPDelayTime
import platform.ImageIO.kCGImagePropertyWebPDictionary
import platform.ImageIO.kCGImagePropertyWebPLoopCount
import platform.ImageIO.kCGImagePropertyWebPUnclampedDelayTime
import platform.ImageIO.kCGImageSourceShouldCache
import platform.ImageIO.kCGImageSourceShouldCacheImmediately
import platform.posix.memcpy

private const val RGBA_BYTES_PER_PIXEL = 4
private const val BITS_PER_COMPONENT = 8uL
private const val BITS_PER_PIXEL = 32uL
private const val MILLIS_PER_SECOND = 1000.0
private const val DECODE_OPTIONS_CAPACITY = 2L
private const val CF_COMPARE_EQUAL_TO = 0L
private const val SHIFT_ALPHA = 24
private const val SHIFT_RED = 16
private const val SHIFT_GREEN = 8
private const val CHANNEL_MASK = 0xFF
private const val OFFSET_GREEN = 1
private const val OFFSET_BLUE = 2
private const val OFFSET_ALPHA = 3
private const val MAX_SCRATCH_BUFFER_SIZE_MULTIPLIER = 2L
private const val SMALL_SCRATCH_THRESHOLD = 4096

internal expect fun ensurePlatformPainterMemoryWarningRegistered()

internal expect fun imageIoGifLoopCountIncludesInitialPlay(): Boolean

internal actual fun PlatformImage.platformToPainter(
    filterQuality: FilterQuality,
    scope: CoroutineScope?,
    lifecycleState: GlideLifecycleState?,
): Painter {
    ensurePlatformPainterMemoryWarningRegistered()
    return when (this) {
        is ApplePlatformImage -> {
            val animated = toAnimatedGifPainterOrNull(filterQuality, scope, lifecycleState)
            if (animated != null) {
                animated
            } else {
                val bitmap =
                    if (!isRecycled && width > 0 && height > 0) {
                        cgImageToComposeImageBitmap(cgImage)
                    } else {
                        null
                    }
                if (bitmap != null) {
                    AppleBitmapPainter(bitmap, filterQuality = filterQuality)
                } else {
                    EmptyPlatformImagePainter(width, height)
                }
            }
        }
        else -> EmptyPlatformImagePainter(width, height)
    }
}

internal actual fun CoreGifDecoder.toPlatformAnimatedGifFrameSource(
    ownsDecoder: Boolean
): AnimatedImageFrameSource =
    DisposableAnimatedFrameSourceWrapper(
        CoreGifFrameSource(decoder = this, ownsDecoder = ownsDecoder)
    )

internal actual fun gifFrameBufferToImageBitmap(frame: GifFrameBuffer): ImageBitmap? {
    ensurePlatformPainterMemoryWarningRegistered()
    return ApplePixelConverter.convertGifFrameBuffer(frame)
}

internal fun cgImageToComposeImageBitmap(cgImage: CGImageRef): ImageBitmap? {
    ensurePlatformPainterMemoryWarningRegistered()
    return ApplePixelConverter.convertCgImage(cgImage)
}

internal fun closeImageBitmapSafely(imageBitmap: ImageBitmap?) {
    val skiaBitmap = imageBitmap?.asSkiaBitmapOrNull() ?: return
    if (!skiaBitmap.isClosed) {
        skiaBitmap.close()
    }
}

internal fun ImageBitmap.isSkiaBitmapClosed(): Boolean = asSkiaBitmapOrNull()?.isClosed == true

private fun ImageBitmap.asSkiaBitmapOrNull(): SkiaBitmap? =
    try {
        asSkiaBitmap()
    } catch (_: UnsupportedOperationException) {
        null
    }

internal fun purgeApplePainterScratchBuffers(): Int = ApplePainterScratchPool.purge()

internal fun createAppleAnimatedImageFrameSource(
    bytes: ByteArray,
    preferCoreGifDecoder: Boolean = true,
): AnimatedImageFrameSource? {
    ensurePlatformPainterMemoryWarningRegistered()
    val gifSource =
        if (bytes.isNotEmpty() && preferCoreGifDecoder) {
            CoreGifFrameSource.fromBytes(bytes)?.let(::DisposableAnimatedFrameSourceWrapper)
        } else {
            null
        }
    return gifSource
        ?: if (bytes.isNotEmpty()) AppleImageIoAnimatedFrameSource.fromBytes(bytes) else null
}

@Suppress("LongParameterList")
internal fun animatedImageBytesToPainter(
    bytes: ByteArray,
    scope: CoroutineScope,
    lifecycleState: GlideLifecycleState? = null,
    filterQuality: FilterQuality = DrawScope.DefaultFilterQuality,
    onAnimationEnd: (() -> Unit)? = null,
    preferCoreGifDecoder: Boolean = true,
): Painter? {
    val frameSource =
        createAppleAnimatedImageFrameSource(bytes, preferCoreGifDecoder = preferCoreGifDecoder)
            ?: return null
    return AnimatedImagePainter(
        frameSource = frameSource,
        scope = scope,
        lifecycleState = lifecycleState,
        filterQuality = filterQuality,
        onAnimationEnd = onAnimationEnd,
    )
}

@Suppress("TooManyFunctions")
private object ApplePixelConverter {
    private class ColorSpaceMatch(
        val skiaColorSpace: SkiaColorSpace,
        val targetCgColorSpaceName: CFStringRef?,
        val isDirectFastPathEligible: Boolean,
    )

    fun convertGifFrameBuffer(frame: GifFrameBuffer): ImageBitmap? {
        val pixelCountLong = frame.width.toLong() * frame.height.toLong()
        val totalBytesLong = pixelCountLong * RGBA_BYTES_PER_PIXEL.toLong()
        val valid =
            frame.width > 0 &&
                frame.height > 0 &&
                pixelCountLong > 0L &&
                totalBytesLong in 1L..Int.MAX_VALUE.toLong() &&
                frame.pixels.size.toLong() >= pixelCountLong
        if (!valid) {
            return null
        }
        val rowBytes = frame.width * RGBA_BYTES_PER_PIXEL
        val scratch = ApplePainterScratchPool.acquire(totalBytesLong.toInt())
        return try {
            writeArgbPixelsToRgbaScratch(frame.pixels, pixelCountLong.toInt(), scratch)
            val alphaType = if (frame.hasAlpha) ColorAlphaType.UNPREMUL else ColorAlphaType.OPAQUE
            installSkiaBitmap(
                width = frame.width,
                height = frame.height,
                colorType = ColorType.RGBA_8888,
                alphaType = alphaType,
                colorSpace = SkiaColorSpace.sRGB,
                pixelBytes = scratch,
                rowBytes = rowBytes,
            )
        } finally {
            ApplePainterScratchPool.release(scratch)
        }
    }

    private fun writeArgbPixelsToRgbaScratch(pixels: IntArray, pixelCount: Int, dest: ByteArray) {
        for (i in 0 until pixelCount) {
            val argb = pixels[i]
            val offset = i * RGBA_BYTES_PER_PIXEL
            dest[offset] = ((argb ushr SHIFT_RED) and CHANNEL_MASK).toByte()
            dest[offset + OFFSET_GREEN] = ((argb ushr SHIFT_GREEN) and CHANNEL_MASK).toByte()
            dest[offset + OFFSET_BLUE] = (argb and CHANNEL_MASK).toByte()
            dest[offset + OFFSET_ALPHA] = ((argb ushr SHIFT_ALPHA) and CHANNEL_MASK).toByte()
        }
    }

    fun convertCgImage(cgImage: CGImageRef): ImageBitmap? {
        val widthLong = CGImageGetWidth(cgImage).toLong()
        val heightLong = CGImageGetHeight(cgImage).toLong()
        val rowBytesLong = widthLong * RGBA_BYTES_PER_PIXEL.toLong()
        val totalBytesLong = rowBytesLong * heightLong
        val valid =
            widthLong in 1L..Int.MAX_VALUE.toLong() &&
                heightLong in 1L..Int.MAX_VALUE.toLong() &&
                rowBytesLong in 1L..Int.MAX_VALUE.toLong() &&
                totalBytesLong in 1L..Int.MAX_VALUE.toLong()
        if (!valid) {
            return null
        }

        val width = widthLong.toInt()
        val height = heightLong.toInt()
        val rowBytes = rowBytesLong.toInt()
        val totalBytes = totalBytesLong.toInt()
        val colorMatch = classifyCgColorSpace(CGImageGetColorSpace(cgImage))

        val directColorType =
            if (colorMatch.isDirectFastPathEligible) detectDirectSkiaColorType(cgImage) else null
        val directBitmap =
            if (directColorType != null) {
                tryDirectCgImageToImageBitmap(
                    cgImage = cgImage,
                    width = width,
                    height = height,
                    dstRowBytes = rowBytes,
                    totalBytes = totalBytes,
                    colorType = directColorType,
                    skiaColorSpace = colorMatch.skiaColorSpace,
                )
            } else {
                null
            }
        return directBitmap
            ?: drawFallbackCgImageToImageBitmap(
                cgImage = cgImage,
                width = width,
                height = height,
                rowBytes = rowBytes,
                totalBytes = totalBytes,
                colorMatch = colorMatch,
            )
    }

    private fun classifyCgColorSpace(cgColorSpace: CGColorSpaceRef?): ColorSpaceMatch =
        if (cgColorSpace == null || CGColorSpaceGetModel(cgColorSpace) != kCGColorSpaceModelRGB) {
            ColorSpaceMatch(
                skiaColorSpace = SkiaColorSpace.sRGB,
                targetCgColorSpaceName = kCGColorSpaceSRGB,
                isDirectFastPathEligible = false,
            )
        } else {
            when {
                matchesColorSpaceName(cgColorSpace, kCGColorSpaceDisplayP3) ->
                    ColorSpaceMatch(
                        skiaColorSpace = SkiaColorSpace.displayP3,
                        targetCgColorSpaceName = kCGColorSpaceDisplayP3,
                        isDirectFastPathEligible = true,
                    )
                matchesColorSpaceName(cgColorSpace, kCGColorSpaceSRGB) ||
                    isDeviceRgbColorSpace(cgColorSpace) ->
                    ColorSpaceMatch(
                        skiaColorSpace = SkiaColorSpace.sRGB,
                        targetCgColorSpaceName = kCGColorSpaceSRGB,
                        isDirectFastPathEligible = true,
                    )
                else ->
                    ColorSpaceMatch(
                        skiaColorSpace = SkiaColorSpace.sRGB,
                        targetCgColorSpaceName = kCGColorSpaceSRGB,
                        isDirectFastPathEligible = false,
                    )
            }
        }

    private fun matchesColorSpaceName(
        cgColorSpace: CGColorSpaceRef,
        targetName: CFStringRef?,
    ): Boolean {
        if (targetName == null) {
            return false
        }
        val directName = CGColorSpaceGetName(cgColorSpace)
        return if (directName != null) {
            CFStringCompare(directName, targetName, 0u) == CF_COMPARE_EQUAL_TO
        } else {
            val copiedName = CGColorSpaceCopyName(cgColorSpace)
            if (copiedName != null) {
                try {
                    CFStringCompare(copiedName, targetName, 0u) == CF_COMPARE_EQUAL_TO
                } finally {
                    CFRelease(copiedName)
                }
            } else {
                false
            }
        }
    }

    private fun isDeviceRgbColorSpace(cgColorSpace: CGColorSpaceRef): Boolean {
        val deviceRgb = CGColorSpaceCreateDeviceRGB() ?: return false
        return try {
            val deviceName = CGColorSpaceGetName(deviceRgb)
            cgColorSpace == deviceRgb ||
                (deviceName != null && matchesColorSpaceName(cgColorSpace, deviceName))
        } finally {
            CGColorSpaceRelease(deviceRgb)
        }
    }

    private fun detectDirectSkiaColorType(cgImage: CGImageRef): ColorType? {
        val bitmapInfo = CGImageGetBitmapInfo(cgImage)
        val isEightBitRgba =
            CGImageGetBitsPerComponent(cgImage) == BITS_PER_COMPONENT &&
                CGImageGetBitsPerPixel(cgImage) == BITS_PER_PIXEL &&
                (bitmapInfo and kCGBitmapFloatComponents) == 0u
        return if (!isEightBitRgba) {
            null
        } else {
            val byteOrder = bitmapInfo and kCGBitmapByteOrderMask
            val alphaInfo = CGImageGetAlphaInfo(cgImage)
            when {
                byteOrder == kCGBitmapByteOrder32Little &&
                    alphaInfo == CGImageAlphaInfo.kCGImageAlphaPremultipliedFirst ->
                    ColorType.BGRA_8888
                (byteOrder == kCGBitmapByteOrder32Big || byteOrder == kCGBitmapByteOrderDefault) &&
                    alphaInfo == CGImageAlphaInfo.kCGImageAlphaPremultipliedLast ->
                    ColorType.RGBA_8888
                else -> null
            }
        }
    }

    @Suppress("LongParameterList")
    private fun tryDirectCgImageToImageBitmap(
        cgImage: CGImageRef,
        width: Int,
        height: Int,
        dstRowBytes: Int,
        totalBytes: Int,
        colorType: ColorType,
        skiaColorSpace: SkiaColorSpace,
    ): ImageBitmap? {
        val srcBytesPerRowLong = CGImageGetBytesPerRow(cgImage).toLong()
        val dstRowBytesLong = dstRowBytes.toLong()
        val provider =
            if (srcBytesPerRowLong in dstRowBytesLong..Int.MAX_VALUE.toLong()) {
                CGImageGetDataProvider(cgImage)
            } else {
                null
            }
        val cfData: CFDataRef? = if (provider != null) CGDataProviderCopyData(provider) else null
        return if (cfData == null) {
            null
        } else {
            try {
                copyCfDataToSkiaBitmap(
                    cfData = cfData,
                    srcBytesPerRow = srcBytesPerRowLong.toInt(),
                    dstRowBytes = dstRowBytes,
                    width = width,
                    height = height,
                    totalBytes = totalBytes,
                    colorType = colorType,
                    skiaColorSpace = skiaColorSpace,
                )
            } finally {
                CFRelease(cfData)
            }
        }
    }

    @Suppress("LongParameterList")
    private fun copyCfDataToSkiaBitmap(
        cfData: CFDataRef,
        srcBytesPerRow: Int,
        dstRowBytes: Int,
        width: Int,
        height: Int,
        totalBytes: Int,
        colorType: ColorType,
        skiaColorSpace: SkiaColorSpace,
    ): ImageBitmap? {
        val dataPtr: CPointer<UByteVar>? = CFDataGetBytePtr(cfData)
        val dataLen = CFDataGetLength(cfData)
        val minRequiredBytes =
            (height.toLong() - 1L) * srcBytesPerRow.toLong() + dstRowBytes.toLong()
        if (dataPtr == null || dataLen < minRequiredBytes) {
            return null
        }
        val scratch = ApplePainterScratchPool.acquire(totalBytes)
        return try {
            copyStridedPixelsToScratch(
                srcPtr = dataPtr,
                srcBytesPerRow = srcBytesPerRow,
                dstRowBytes = dstRowBytes,
                height = height,
                totalBytes = totalBytes,
                scratch = scratch,
            )
            installSkiaBitmap(
                width = width,
                height = height,
                colorType = colorType,
                alphaType = ColorAlphaType.PREMUL,
                colorSpace = skiaColorSpace,
                pixelBytes = scratch,
                rowBytes = dstRowBytes,
            )
        } finally {
            ApplePainterScratchPool.release(scratch)
        }
    }

    @Suppress("LongParameterList")
    private fun copyStridedPixelsToScratch(
        srcPtr: CPointer<UByteVar>,
        srcBytesPerRow: Int,
        dstRowBytes: Int,
        height: Int,
        totalBytes: Int,
        scratch: ByteArray,
    ) {
        scratch.usePinned { pinned ->
            if (srcBytesPerRow == dstRowBytes) {
                memcpy(pinned.addressOf(0), srcPtr, totalBytes.convert())
            } else {
                for (row in 0 until height) {
                    val srcRowOffset = row * srcBytesPerRow
                    val dstRowOffset = row * dstRowBytes
                    memcpy(
                        pinned.addressOf(dstRowOffset),
                        srcPtr + srcRowOffset,
                        dstRowBytes.convert(),
                    )
                }
            }
        }
    }

    @Suppress("LongParameterList")
    private fun drawFallbackCgImageToImageBitmap(
        cgImage: CGImageRef,
        width: Int,
        height: Int,
        rowBytes: Int,
        totalBytes: Int,
        colorMatch: ColorSpaceMatch,
    ): ImageBitmap? {
        val targetNamedColorSpace =
            colorMatch.targetCgColorSpaceName?.let(::CGColorSpaceCreateWithName)
        val cgColorSpace = targetNamedColorSpace ?: CGColorSpaceCreateDeviceRGB() ?: return null
        val effectiveSkiaColorSpace =
            if (targetNamedColorSpace != null) colorMatch.skiaColorSpace else SkiaColorSpace.sRGB
        return try {
            val scratch = ApplePainterScratchPool.acquire(totalBytes)
            try {
                if (!drawCgImageToRgba(cgImage, width, height, rowBytes, scratch, cgColorSpace)) {
                    null
                } else {
                    installSkiaBitmap(
                        width = width,
                        height = height,
                        colorType = ColorType.RGBA_8888,
                        alphaType = ColorAlphaType.PREMUL,
                        colorSpace = effectiveSkiaColorSpace,
                        pixelBytes = scratch,
                        rowBytes = rowBytes,
                    )
                }
            } finally {
                ApplePainterScratchPool.release(scratch)
            }
        } finally {
            CGColorSpaceRelease(cgColorSpace)
        }
    }

    @Suppress("LongParameterList")
    private fun drawCgImageToRgba(
        cgImage: CGImageRef,
        width: Int,
        height: Int,
        bytesPerRow: Int,
        rgbaBytes: ByteArray,
        colorSpace: CGColorSpaceRef,
    ): Boolean {
        val bitmapInfo =
            CGImageAlphaInfo.kCGImageAlphaPremultipliedLast.value or kCGBitmapByteOrder32Big
        return rgbaBytes.usePinned { pinned ->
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
                    val rect = CGRectMake(0.0, 0.0, width.toDouble(), height.toDouble())
                    CGContextClearRect(context, rect)
                    CGContextDrawImage(context, rect, cgImage)
                    true
                } finally {
                    CGContextRelease(context)
                }
            }
        }
    }

    @Suppress("LongParameterList")
    private fun installSkiaBitmap(
        width: Int,
        height: Int,
        colorType: ColorType,
        alphaType: ColorAlphaType,
        colorSpace: SkiaColorSpace,
        pixelBytes: ByteArray,
        rowBytes: Int,
    ): ImageBitmap? {
        val skiaBitmap = SkiaBitmap()
        var installed = false
        return try {
            val imageInfo =
                ImageInfo(
                    width = width,
                    height = height,
                    colorType = colorType,
                    alphaType = alphaType,
                    colorSpace = colorSpace,
                )
            installed = skiaBitmap.installPixels(imageInfo, pixelBytes, rowBytes)
            if (!installed) {
                null
            } else {
                skiaBitmap.setImmutable()
                skiaBitmap.asComposeImageBitmap()
            }
        } finally {
            if (!installed) {
                skiaBitmap.close()
            }
        }
    }
}

/**
 * Internal [Painter] and [RememberObserver] rendering an owned [imageBitmap] with [filterQuality]
 * and optional logical [logicalScale] (`1f` for pixel-matched bitmaps, `2f`/`3f` for Retina),
 * deterministically closing the painter-owned Skia `Bitmap` in [onForgotten] and [onAbandoned]
 * without touching `:glide-core`-owned `ApplePlatformImage.cgImage`.
 */
internal open class AppleBitmapPainter(
    internal val imageBitmap: ImageBitmap,
    internal val filterQuality: FilterQuality = DrawScope.DefaultFilterQuality,
    private val logicalScale: Float = 1f,
) : Painter(), RememberObserver {
    init {
        require(logicalScale > 0f && logicalScale.isFinite()) {
            "logicalScale must be positive and finite, got $logicalScale"
        }
    }

    internal var isDisposed: Boolean = false
        private set

    private var currentAlpha: Float = DefaultAlpha
    private var currentColorFilter: ColorFilter? = null

    override val intrinsicSize: Size
        get() =
            if (imageBitmap.width > 0 && imageBitmap.height > 0) {
                Size(imageBitmap.width / logicalScale, imageBitmap.height / logicalScale)
            } else {
                Size.Unspecified
            }

    override fun applyAlpha(alpha: Float): Boolean {
        currentAlpha = alpha
        return true
    }

    override fun applyColorFilter(colorFilter: ColorFilter?): Boolean {
        currentColorFilter = colorFilter
        return true
    }

    override fun DrawScope.onDraw() {
        if (isDisposed || imageBitmap.isSkiaBitmapClosed()) {
            return
        }
        val dstWidth = if (size.width.isFinite()) size.width.roundToInt().coerceAtLeast(0) else 0
        val dstHeight = if (size.height.isFinite()) size.height.roundToInt().coerceAtLeast(0) else 0
        if (dstWidth <= 0 || dstHeight <= 0) {
            return
        }
        drawImage(
            image = imageBitmap,
            dstSize = IntSize(dstWidth, dstHeight),
            alpha = currentAlpha,
            colorFilter = currentColorFilter,
            filterQuality = filterQuality,
        )
    }

    override fun onRemembered() = Unit

    override fun onForgotten() = dispose()

    override fun onAbandoned() = dispose()

    private fun dispose() {
        if (isDisposed) {
            return
        }
        isDisposed = true
        closeImageBitmapSafely(imageBitmap)
    }
}

/**
 * Retina-scaled [AppleBitmapPainter] preserving full physical pixel resolution in [imageBitmap]
 * while reporting logical `intrinsicSize = Size(width / scale, height / scale)` for `@2x`/`@3x`
 * `UIImage` and `NSImage` assets.
 */
internal class RetinaScaledPainter(
    imageBitmap: ImageBitmap,
    internal val scale: Float,
    filterQuality: FilterQuality = DrawScope.DefaultFilterQuality,
) :
    AppleBitmapPainter(
        imageBitmap = imageBitmap,
        filterQuality = filterQuality,
        logicalScale = scale,
    )

/**
 * Bounded, thread-safe pool of idle pixel-conversion scratch [ByteArray]s used by Apple painters.
 *
 * Buffers actively checked out during conversion are never stored here; [purge] only drops idle
 * cached buffers so active Compose painters never suffer use-after-free on memory warnings.
 */
internal object ApplePainterScratchPool {
    private const val MAX_POOLED_BUFFERS = 4
    private const val MAX_SINGLE_BUFFER_BYTES = 2 * 1024 * 1024
    private const val MAX_POOL_BYTES = 4 * 1024 * 1024

    private val lock = ReentrantLock()
    private val buffers = ArrayList<ByteArray>(MAX_POOLED_BUFFERS)
    private var totalBytes: Int = 0

    internal val idleBufferCount: Int
        get() = lock.withLock { buffers.size }

    internal val idleByteSize: Int
        get() = lock.withLock { totalBytes }

    internal fun acquire(minSize: Int): ByteArray {
        require(minSize > 0) { "minSize must be positive, got $minSize" }
        lock.withLock {
            var bestIdx = -1
            var bestSize = Int.MAX_VALUE
            val maxAcceptable =
                if (minSize <= SMALL_SCRATCH_THRESHOLD) {
                    SMALL_SCRATCH_THRESHOLD * 2
                } else {
                    (minSize.toLong() * MAX_SCRATCH_BUFFER_SIZE_MULTIPLIER)
                        .coerceAtMost(Int.MAX_VALUE.toLong())
                        .toInt()
                }
            for (i in buffers.indices) {
                val size = buffers[i].size
                if (size in minSize..maxAcceptable && size < bestSize) {
                    bestSize = size
                    bestIdx = i
                }
            }
            if (bestIdx >= 0) {
                val reused = buffers.removeAt(bestIdx)
                totalBytes -= reused.size
                return reused
            }
        }
        return ByteArray(minSize)
    }

    internal fun release(buffer: ByteArray) {
        if (buffer.size !in 1..MAX_SINGLE_BUFFER_BYTES) {
            return
        }
        lock.withLock {
            if (
                buffers.size < MAX_POOLED_BUFFERS &&
                    totalBytes.toLong() + buffer.size.toLong() <= MAX_POOL_BYTES.toLong()
            ) {
                buffers.add(buffer)
                totalBytes += buffer.size
            }
        }
    }

    internal fun purge(): Int =
        lock.withLock {
            val count = buffers.size
            buffers.clear()
            totalBytes = 0
            count
        }
}

private class FrameBitmapLifecycleTracker {
    private var activeBitmap: ImageBitmap? = null
    private var previousBitmap: ImageBitmap? = null

    fun track(newBitmap: ImageBitmap) {
        if (newBitmap === activeBitmap) {
            return
        }
        val retired = previousBitmap
        previousBitmap = activeBitmap
        activeBitmap = newBitmap
        if (retired != null && retired !== activeBitmap && retired !== previousBitmap) {
            closeImageBitmapSafely(retired)
        }
    }

    fun disposeAll() {
        val prev = previousBitmap
        val curr = activeBitmap
        previousBitmap = null
        activeBitmap = null
        closeImageBitmapSafely(prev)
        if (curr !== prev) {
            closeImageBitmapSafely(curr)
        }
    }
}

/**
 * Lazy ImageIO-backed [AnimatedImageFrameSource] supporting multi-frame GIF and WebP payloads via
 * `CGImageSourceRef`.
 *
 * Decodes only the active frame on demand (`kCGImageSourceShouldCache = false`), maintains zero
 * unbounded full-frame caches (bounding live Skia frame bitmaps to at most two transition frames),
 * and deterministically closes Skia bitmaps plus releases `CGImageSourceRef` on [dispose].
 */
internal class AppleImageIoAnimatedFrameSource
private constructor(
    private val imageSource: CGImageSourceRef,
    override val intrinsicWidth: Int,
    override val intrinsicHeight: Int,
    override val frameCount: Int,
    override val totalIterationCount: Int,
) : AnimatedImageFrameSource {
    private var currentIndex: Int = -1
    private var cachedDelayIndex: Int = -1
    private var cachedDelayMillis: Long = 0L
    private var disposed: Boolean = false
    private val bitmapTracker = FrameBitmapLifecycleTracker()

    internal var decodeCount: Int = 0
        private set

    override val currentFrameIndex: Int
        get() = if (disposed) -1 else currentIndex

    override fun advance() {
        if (!disposed && frameCount > 0) {
            currentIndex = (currentIndex + 1) % frameCount
            cachedDelayIndex = -1
        }
    }

    override fun nextDelayMillis(): Long =
        if (disposed || currentIndex !in 0 until frameCount) {
            0L
        } else if (cachedDelayIndex == currentIndex) {
            cachedDelayMillis
        } else {
            val delayMs = ImageIoMetadataReader.readFrameDelayMillis(imageSource, currentIndex)
            cachedDelayIndex = currentIndex
            cachedDelayMillis = delayMs
            delayMs
        }

    override fun decodeCurrentFrameBitmap(): ImageBitmap? {
        if (disposed || currentIndex !in 0 until frameCount) {
            return null
        }
        val cgImage = decodeFrameCgImage(imageSource, currentIndex)
        val bitmap =
            if (cgImage != null) {
                try {
                    cgImageToComposeImageBitmap(cgImage)
                } finally {
                    CGImageRelease(cgImage)
                }
            } else {
                null
            }
        if (bitmap != null) {
            decodeCount++
            bitmapTracker.track(bitmap)
        }
        return bitmap
    }

    override fun reset() {
        if (!disposed) {
            currentIndex = -1
            cachedDelayIndex = -1
            cachedDelayMillis = 0L
        }
    }

    override fun dispose() {
        if (disposed) {
            return
        }
        disposed = true
        currentIndex = -1
        cachedDelayIndex = -1
        cachedDelayMillis = 0L
        bitmapTracker.disposeAll()
        CFRelease(imageSource)
    }

    internal companion object {
        fun fromBytes(bytes: ByteArray): AppleImageIoAnimatedFrameSource? {
            ensurePlatformPainterMemoryWarningRegistered()
            val gifIterationCount = GifHeaderLoopCountReader.resolveTotalIterationCount(bytes)
            val cfData: CFDataRef =
                if (bytes.isEmpty()) {
                    null
                } else {
                    bytes.usePinned { pinned ->
                        CFDataCreate(
                            kCFAllocatorDefault,
                            pinned.addressOf(0).reinterpret(),
                            bytes.size.convert(),
                        )
                    }
                } ?: return null
            return try {
                val imageSource = CGImageSourceCreateWithData(cfData, null)
                if (imageSource != null) {
                    createFromImageSource(
                        imageSource = imageSource,
                        gifIterationCountOverride = gifIterationCount,
                    )
                } else {
                    null
                }
            } finally {
                CFRelease(cfData)
            }
        }

        fun fromPath(path: Path): AppleImageIoAnimatedFrameSource? {
            ensurePlatformPainterMemoryWarningRegistered()
            val gifIterationCount = GifHeaderLoopCountReader.resolveTotalIterationCount(path)
            val pathBytes = path.toString().encodeToByteArray()
            val cfUrl: CFURLRef =
                if (pathBytes.isEmpty()) {
                    null
                } else {
                    pathBytes.usePinned { pinned ->
                        CFURLCreateFromFileSystemRepresentation(
                            kCFAllocatorDefault,
                            pinned.addressOf(0).reinterpret(),
                            pathBytes.size.convert(),
                            false,
                        )
                    }
                } ?: return null
            return try {
                val imageSource = CGImageSourceCreateWithURL(cfUrl, null)
                if (imageSource != null) {
                    createFromImageSource(
                        imageSource = imageSource,
                        gifIterationCountOverride = gifIterationCount,
                    )
                } else {
                    null
                }
            } finally {
                CFRelease(cfUrl)
            }
        }

        private fun createFromImageSource(
            imageSource: CGImageSourceRef,
            gifIterationCountOverride: Int? = null,
        ): AppleImageIoAnimatedFrameSource? {
            var adopted = false
            return try {
                val count = CGImageSourceGetCount(imageSource).toInt()
                val metadata =
                    if (count > 0) ImageIoMetadataReader.readContainerMetadata(imageSource)
                    else null
                if (metadata == null || metadata.width <= 0 || metadata.height <= 0) {
                    null
                } else {
                    adopted = true
                    AppleImageIoAnimatedFrameSource(
                        imageSource = imageSource,
                        intrinsicWidth = metadata.width,
                        intrinsicHeight = metadata.height,
                        frameCount = count,
                        totalIterationCount =
                            gifIterationCountOverride ?: metadata.totalIterationCount,
                    )
                }
            } finally {
                if (!adopted) {
                    CFRelease(imageSource)
                }
            }
        }

        private fun decodeFrameCgImage(imageSource: CGImageSourceRef, index: Int): CGImageRef? {
            val decodeOptions = ImageIoMetadataReader.createFrameDecodeOptions()
            val withOptions =
                if (decodeOptions != null) {
                    try {
                        CGImageSourceCreateImageAtIndex(imageSource, index.convert(), decodeOptions)
                    } finally {
                        CFRelease(decodeOptions)
                    }
                } else {
                    null
                }
            return withOptions
                ?: CGImageSourceCreateImageAtIndex(imageSource, index.convert(), null)
        }
    }
}

internal object ImageIoMetadataReader {
    internal class ContainerMetadata(val width: Int, val height: Int, val totalIterationCount: Int)

    private class FormatKeys(
        val dictKey: CFStringRef?,
        val widthKey: CFStringRef?,
        val heightKey: CFStringRef?,
        val loopKey: CFStringRef?,
        val addInitialIteration: Boolean,
    )

    internal fun readContainerMetadata(imageSource: CGImageSourceRef): ContainerMetadata? {
        val containerProps = CGImageSourceCopyProperties(imageSource, null)
        val frame0Props = CGImageSourceCopyPropertiesAtIndex(imageSource, 0u, null)
        return try {
            buildContainerMetadata(containerProps = containerProps, frame0Props = frame0Props)
        } finally {
            if (frame0Props != null) {
                CFRelease(frame0Props)
            }
            if (containerProps != null) {
                CFRelease(containerProps)
            }
        }
    }

    private fun buildContainerMetadata(
        containerProps: CFDictionaryRef?,
        frame0Props: CFDictionaryRef?,
    ): ContainerMetadata? {
        val gifKeys =
            FormatKeys(
                dictKey = kCGImagePropertyGIFDictionary,
                widthKey = kCGImagePropertyGIFCanvasPixelWidth,
                heightKey = kCGImagePropertyGIFCanvasPixelHeight,
                loopKey = kCGImagePropertyGIFLoopCount,
                addInitialIteration = !imageIoGifLoopCountIncludesInitialPlay(),
            )
        val webpKeys =
            FormatKeys(
                dictKey = kCGImagePropertyWebPDictionary,
                widthKey = kCGImagePropertyWebPCanvasPixelWidth,
                heightKey = kCGImagePropertyWebPCanvasPixelHeight,
                loopKey = kCGImagePropertyWebPLoopCount,
                addInitialIteration = false,
            )
        val formatMeta =
            readFormatContainerMetadata(containerProps, frame0Props, gifKeys)
                ?: readFormatContainerMetadata(containerProps, frame0Props, webpKeys)
        val width =
            formatMeta?.width?.takeIf { it > 0 }
                ?: readMergedInt(containerProps, frame0Props, kCGImagePropertyPixelWidth)
                ?: 0
        val height =
            formatMeta?.height?.takeIf { it > 0 }
                ?: readMergedInt(containerProps, frame0Props, kCGImagePropertyPixelHeight)
                ?: 0
        return if (width > 0 && height > 0) {
            ContainerMetadata(
                width = width,
                height = height,
                totalIterationCount = formatMeta?.totalIterationCount ?: 1,
            )
        } else {
            null
        }
    }

    private fun readFormatContainerMetadata(
        containerProps: CFDictionaryRef?,
        frame0Props: CFDictionaryRef?,
        keys: FormatKeys,
    ): ContainerMetadata? {
        val containerDict = readDictProperty(containerProps, keys.dictKey)
        val frameDict = readDictProperty(frame0Props, keys.dictKey)
        if (containerDict == null && frameDict == null) {
            return null
        }
        val width =
            readMergedInt(containerDict, frameDict, keys.widthKey)
                ?: readMergedInt(containerProps, frame0Props, kCGImagePropertyPixelWidth)
                ?: 0
        val height =
            readMergedInt(containerDict, frameDict, keys.heightKey)
                ?: readMergedInt(containerProps, frame0Props, kCGImagePropertyPixelHeight)
                ?: 0
        val rawLoop = readMergedInt(containerDict, frameDict, keys.loopKey)
        return ContainerMetadata(
            width = width,
            height = height,
            totalIterationCount = parseLoopCount(rawLoop, keys.addInitialIteration),
        )
    }

    internal fun parseLoopCount(rawLoop: Int?, addInitialIteration: Boolean): Int =
        when {
            rawLoop == null -> 1
            rawLoop == 0 -> AnimatedImagePainter.TOTAL_ITERATION_COUNT_FOREVER
            rawLoop > 0 -> if (addInitialIteration) rawLoop + 1 else rawLoop
            else -> 1
        }

    fun readFrameDelayMillis(imageSource: CGImageSourceRef, index: Int): Long {
        val props =
            CGImageSourceCopyPropertiesAtIndex(imageSource, index.convert(), null) ?: return 0L
        return try {
            val gifDict = readDictProperty(props, kCGImagePropertyGIFDictionary)
            val webpDict = readDictProperty(props, kCGImagePropertyWebPDictionary)
            val delaySeconds =
                when {
                    gifDict != null ->
                        readDoubleProperty(gifDict, kCGImagePropertyGIFUnclampedDelayTime)
                            ?: readDoubleProperty(gifDict, kCGImagePropertyGIFDelayTime)
                    webpDict != null ->
                        readDoubleProperty(webpDict, kCGImagePropertyWebPUnclampedDelayTime)
                            ?: readDoubleProperty(webpDict, kCGImagePropertyWebPDelayTime)
                    else -> null
                }
            if (delaySeconds != null && delaySeconds.isFinite() && delaySeconds >= 0.0) {
                (delaySeconds * MILLIS_PER_SECOND).roundToLong().coerceAtLeast(0L)
            } else {
                0L
            }
        } finally {
            CFRelease(props)
        }
    }

    fun createFrameDecodeOptions(): CFMutableDictionaryRef? {
        val dict =
            CFDictionaryCreateMutable(
                kCFAllocatorDefault,
                DECODE_OPTIONS_CAPACITY.convert(),
                kCFTypeDictionaryKeyCallBacks.ptr,
                kCFTypeDictionaryValueCallBacks.ptr,
            ) ?: return null
        CFDictionarySetValue(dict, kCGImageSourceShouldCache, kCFBooleanFalse)
        CFDictionarySetValue(dict, kCGImageSourceShouldCacheImmediately, kCFBooleanTrue)
        return dict
    }

    private fun readMergedInt(
        primary: CFDictionaryRef?,
        fallback: CFDictionaryRef?,
        key: CFStringRef?,
    ): Int? =
        (if (primary != null) readIntProperty(primary, key) else null)
            ?: (if (fallback != null) readIntProperty(fallback, key) else null)

    private fun readDictProperty(dict: CFDictionaryRef?, key: CFStringRef?): CFDictionaryRef? {
        val raw = if (dict != null && key != null) CFDictionaryGetValue(dict, key) else null
        return if (raw != null && CFGetTypeID(raw) == CFDictionaryGetTypeID()) {
            raw.reinterpret()
        } else {
            null
        }
    }

    private fun readIntProperty(dict: CFDictionaryRef, key: CFStringRef?): Int? {
        val raw = if (key != null) CFDictionaryGetValue(dict, key) else null
        return if (raw != null && CFGetTypeID(raw) == CFNumberGetTypeID()) {
            val cfNumber: CFNumberRef = raw.reinterpret()
            memScoped {
                val out = alloc<LongVar>()
                if (
                    CFNumberGetValue(cfNumber, kCFNumberSInt64Type, out.ptr) &&
                        out.value in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()
                ) {
                    out.value.toInt()
                } else {
                    null
                }
            }
        } else {
            null
        }
    }

    private fun readDoubleProperty(dict: CFDictionaryRef, key: CFStringRef?): Double? {
        val raw = if (key != null) CFDictionaryGetValue(dict, key) else null
        return if (raw != null && CFGetTypeID(raw) == CFNumberGetTypeID()) {
            val cfNumber: CFNumberRef = raw.reinterpret()
            memScoped {
                val out = alloc<DoubleVar>()
                if (CFNumberGetValue(cfNumber, kCFNumberFloat64Type, out.ptr)) out.value else null
            }
        } else {
            null
        }
    }
}

private object GifHeaderLoopCountReader {
    private val gif87aPrefix = "GIF87a".encodeToByteArray()
    private val gif89aPrefix = "GIF89a".encodeToByteArray()
    private const val MAX_GIF_PROBE_BYTES: Long = 1048576L

    fun resolveTotalIterationCount(bytes: ByteArray): Int? {
        if (!hasGifPrefix(bytes)) {
            return null
        }
        val parser = CoreGifHeaderParser().setData(bytes)
        return try {
            val header = parser.parseHeader()
            when {
                header.loopCount != CoreGifHeader.NETSCAPE_LOOP_COUNT_DOES_NOT_EXIST ->
                    ImageIoMetadataReader.parseLoopCount(
                        rawLoop = header.loopCount,
                        addInitialIteration = true,
                    )
                header.status == CoreGifDecoder.STATUS_OK ->
                    ImageIoMetadataReader.parseLoopCount(
                        rawLoop = header.loopCount,
                        addInitialIteration = true,
                    )
                else -> null
            }
        } finally {
            parser.clear()
        }
    }

    fun resolveTotalIterationCount(path: Path): Int? {
        val probeBytes = readGifProbeBytes(path) ?: return null
        return resolveTotalIterationCount(probeBytes)
    }

    private fun readGifProbeBytes(path: Path): ByteArray? =
        try {
            FileSystem.SYSTEM.read(path) {
                val prefixLen = gif89aPrefix.size.toLong()
                val prefix = if (request(prefixLen)) peek().readByteArray(prefixLen) else null
                if (prefix != null && hasGifPrefix(prefix)) {
                    val probe = Buffer()
                    var remaining = MAX_GIF_PROBE_BYTES
                    while (remaining > 0L) {
                        val bytesRead = read(probe, remaining)
                        if (bytesRead < 0L) {
                            remaining = 0L
                        } else {
                            remaining -= bytesRead
                        }
                    }
                    probe.readByteArray()
                } else {
                    null
                }
            }
        } catch (_: IOException) {
            null
        }

    private fun hasGifPrefix(bytes: ByteArray): Boolean =
        matchesPrefix(bytes, gif89aPrefix) || matchesPrefix(bytes, gif87aPrefix)

    private fun matchesPrefix(bytes: ByteArray, prefix: ByteArray): Boolean {
        var matches = bytes.size >= prefix.size
        var index = 0
        while (matches && index < prefix.size) {
            matches = bytes[index] == prefix[index]
            index++
        }
        return matches
    }
}

private class DisposableAnimatedFrameSourceWrapper(private val delegate: AnimatedImageFrameSource) :
    AnimatedImageFrameSource by delegate {
    private val tracker = FrameBitmapLifecycleTracker()

    override fun decodeCurrentFrameBitmap(): ImageBitmap? {
        val bitmap = delegate.decodeCurrentFrameBitmap() ?: return null
        tracker.track(bitmap)
        return bitmap
    }

    override fun reset() {
        tracker.disposeAll()
        delegate.reset()
    }

    override fun dispose() {
        tracker.disposeAll()
        delegate.dispose()
    }
}
