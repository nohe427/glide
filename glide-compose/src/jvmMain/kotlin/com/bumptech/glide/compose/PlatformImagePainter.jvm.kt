package com.bumptech.glide.compose

import androidx.compose.runtime.RememberObserver
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.DefaultAlpha
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.skiaCanvas
import androidx.compose.ui.graphics.skiaPaint
import androidx.compose.ui.unit.IntSize
import com.bumptech.glide.core.JvmPlatformImage
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.gifdecoder.GifFrameBuffer
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import java.awt.color.ColorSpace as AwtColorSpace
import java.awt.image.BufferedImage
import java.awt.image.ComponentSampleModel
import java.awt.image.DataBufferByte
import java.awt.image.DataBufferInt
import java.awt.image.SinglePixelPackedSampleModel
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import org.jetbrains.skia.AnimationDisposalMode
import org.jetbrains.skia.AnimationFrameInfo
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas as SkiaCanvas
import org.jetbrains.skia.Codec
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorSpace
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.CubicResampler
import org.jetbrains.skia.Data
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Image as SkiaImage
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.impl.Managed

private const val BYTES_PER_BGRA_PIXEL = 4
private const val SHIFT_ALPHA = 24
private const val SHIFT_RED = 16
private const val SHIFT_GREEN = 8
private const val BYTE_MASK = 0xFF
private const val OPAQUE_ALPHA_BYTE: Byte = (-1).toByte()
private const val OFFSET_BLUE = 0
private const val OFFSET_GREEN = 1
private const val OFFSET_RED = 2
private const val OFFSET_ALPHA = 3
private const val BAND_INDEX_RED = 0
private const val BAND_INDEX_GREEN = 1
private const val BAND_INDEX_BLUE = 2
private const val BAND_INDEX_ALPHA = 3
private const val SAMPLES_PER_BGR = 3
private const val SAMPLES_PER_ABGR = 4
private const val SAMPLES_PER_GRAY = 1
private const val CUBIC_MITCHELL_B = 1f / 3f
private const val CUBIC_MITCHELL_C = 1f / 3f
private const val NO_PRIOR_FRAME = -1
private const val UNINITIALIZED_FRAME_INDEX = -1
private const val SKIA_BACKED_CANVAS_CLASS = "androidx.compose.ui.graphics.SkiaBackedCanvas"

internal actual fun PlatformImage.platformToPainter(
    filterQuality: FilterQuality,
    scope: CoroutineScope?,
    lifecycleState: GlideLifecycleState?,
): Painter =
    when (this) {
        is JvmPlatformImage ->
            toAnimatedGifPainterOrNull(filterQuality, scope, lifecycleState)
                ?: if (width > 0 && height > 0) {
                    BitmapPainter(
                        JvmBufferedImageConverter.toImageBitmap(toBufferedImage()),
                        filterQuality = filterQuality,
                    )
                } else {
                    EmptyPlatformImagePainter(width, height)
                }
        else -> EmptyPlatformImagePainter(width, height)
    }

internal actual fun CoreGifDecoder.toPlatformAnimatedGifFrameSource(
    ownsDecoder: Boolean
): AnimatedImageFrameSource = toAnimatedImageFrameSource(ownsDecoder = ownsDecoder)

internal actual fun gifFrameBufferToImageBitmap(frame: GifFrameBuffer): ImageBitmap? =
    JvmSkiaBitmapFactory.gifFrameBufferToImageBitmap(frame)

internal fun bufferedImageToImageBitmap(image: BufferedImage): ImageBitmap =
    JvmBufferedImageConverter.toImageBitmap(image)

/**
 * Idempotently closes any Skia [Managed] resource (such as [SkiaImage], [Bitmap], or [Codec]) if
 * non-null and not already closed.
 */
internal fun closeSkiaManagedSafely(managed: Managed?) {
    if (managed != null && !managed.isClosed) {
        managed.close()
    }
}

/**
 * Fast path converting a Skia [SkiaImage] into an immutable Compose [ImageBitmap] without closing
 * the source [SkiaImage].
 */
internal fun SkiaImage.toComposeImageBitmapFast(): ImageBitmap? =
    JvmSkiaImageSupport.toComposeBitmap(this)?.asComposeImageBitmap()

/**
 * Converts this Skia [SkiaImage] into a Compose [Painter] using [filterQuality].
 *
 * When [ownsImage] is `false` (the default for `:glide-core` memory-cached or borrowed images),
 * `onForgotten()` and `onAbandoned()` never close the underlying [SkiaImage]. When [ownsImage] is
 * `true`, the painter deterministically and idempotently closes the [SkiaImage] on cleanup.
 */
internal fun SkiaImage.toPainter(
    filterQuality: FilterQuality = DrawScope.DefaultFilterQuality,
    ownsImage: Boolean = false,
): Painter =
    if (isClosed || width <= 0 || height <= 0) {
        EmptyPlatformImagePainter(0, 0)
    } else {
        JvmSkiaImagePainter(image = this, ownsImage = ownsImage, filterQuality = filterQuality)
    }

internal fun CoreGifDecoder.toAnimatedImageFrameSource(
    ownsDecoder: Boolean = false
): AnimatedImageFrameSource {
    val tracker = JvmOwnedFrameBitmapTracker()
    val coreSource =
        CoreGifFrameSource(
            decoder = this,
            ownsDecoder = ownsDecoder,
            frameToImageBitmap = { frame ->
                gifFrameBufferToImageBitmap(frame)?.let { tracker.track(it) }
            },
        )
    return JvmTrackedAnimatedFrameSource(coreSource, tracker)
}

internal fun CoreGifDecoder.toAnimatedImagePainter(
    scope: CoroutineScope,
    lifecycleState: GlideLifecycleState? = null,
    filterQuality: FilterQuality = DrawScope.DefaultFilterQuality,
    ownsDecoder: Boolean = false,
    onAnimationEnd: (() -> Unit)? = null,
): AnimatedImagePainter =
    AnimatedImagePainter(
        frameSource = toAnimatedImageFrameSource(ownsDecoder = ownsDecoder),
        scope = scope,
        lifecycleState = lifecycleState,
        filterQuality = filterQuality,
        onAnimationEnd = onAnimationEnd,
    )

internal fun createJvmAnimatedFrameSource(
    encodedBytes: ByteArray,
    sampleSize: Int = 1,
    arrayPool: CoreLruArrayPool = CoreLruArrayPool(),
): AnimatedImageFrameSource? {
    if (encodedBytes.isEmpty()) {
        return null
    }
    val tracker = JvmOwnedFrameBitmapTracker()
    val gifSource =
        CoreGifFrameSource.fromBytesInternal(
            gifBytes = encodedBytes,
            sampleSize = sampleSize,
            arrayPool = arrayPool,
            frameToImageBitmap = { frame ->
                gifFrameBufferToImageBitmap(frame)?.let { tracker.track(it) }
            },
        )
    return if (gifSource != null) {
        JvmTrackedAnimatedFrameSource(gifSource, tracker)
    } else {
        SkikoCodecFrameSource.fromBytes(encodedBytes)
    }
}

@Suppress("LongParameterList")
internal fun animatedBytesToPainter(
    encodedBytes: ByteArray,
    scope: CoroutineScope,
    lifecycleState: GlideLifecycleState? = null,
    filterQuality: FilterQuality = DrawScope.DefaultFilterQuality,
    sampleSize: Int = 1,
    arrayPool: CoreLruArrayPool = CoreLruArrayPool(),
    onAnimationEnd: (() -> Unit)? = null,
): Painter {
    val source =
        createJvmAnimatedFrameSource(
            encodedBytes = encodedBytes,
            sampleSize = sampleSize,
            arrayPool = arrayPool,
        ) ?: return EmptyPlatformImagePainter(0, 0)
    return AnimatedImagePainter(
        frameSource = source,
        scope = scope,
        lifecycleState = lifecycleState,
        filterQuality = filterQuality,
        onAnimationEnd = onAnimationEnd,
    )
}

private object JvmSkiaImageSupport {
    fun toComposeBitmap(image: SkiaImage): Bitmap? {
        val canConvert = !image.isClosed && image.width > 0 && image.height > 0
        var result: Bitmap? = null
        if (canConvert) {
            val targetInfo =
                if (image.colorType != ColorType.UNKNOWN) {
                    image.imageInfo
                } else {
                    ImageInfo.makeN32Premul(image.width, image.height)
                }
            val bitmap = Bitmap()
            if (bitmap.allocPixels(targetInfo)) {
                if (!image.readPixels(bitmap)) {
                    SkiaCanvas(bitmap).use { skiaCanvas -> skiaCanvas.drawImage(image, 0f, 0f) }
                }
                bitmap.setImmutable()
                result = bitmap
            } else {
                closeSkiaManagedSafely(bitmap)
            }
        }
        return result
    }

    fun toSamplingMode(quality: FilterQuality): SamplingMode =
        when (quality) {
            FilterQuality.Low -> FilterMipmap(FilterMode.LINEAR, MipmapMode.NONE)
            FilterQuality.Medium -> FilterMipmap(FilterMode.LINEAR, MipmapMode.NEAREST)
            FilterQuality.High -> CubicResampler(CUBIC_MITCHELL_B, CUBIC_MITCHELL_C)
            else -> FilterMipmap(FilterMode.NEAREST, MipmapMode.NONE)
        }
}

private object JvmSkiaBitmapFactory {
    fun gifFrameBufferToImageBitmap(frame: GifFrameBuffer): ImageBitmap? {
        val pixelCount = frame.width.toLong() * frame.height.toLong()
        val byteCount = pixelCount * BYTES_PER_BGRA_PIXEL.toLong()
        val isInvalid =
            frame.width <= 0 ||
                frame.height <= 0 ||
                byteCount > Int.MAX_VALUE.toLong() ||
                frame.pixels.size.toLong() < pixelCount
        if (isInvalid) {
            return null
        }
        val alphaType = if (frame.hasAlpha) ColorAlphaType.UNPREMUL else ColorAlphaType.OPAQUE
        val bgraBytes =
            packIntPixelsToBgraBytes(
                src = frame.pixels,
                width = frame.width,
                height = frame.height,
                scanlineStride = frame.width,
                baseOffset = 0,
                forceOpaqueAlpha = !frame.hasAlpha,
            )
        val info =
            ImageInfo(frame.width, frame.height, ColorType.BGRA_8888, alphaType, ColorSpace.sRGB)
        return buildImmutableImageBitmap(info, bgraBytes, frame.width * BYTES_PER_BGRA_PIXEL)
    }

    @Suppress("LongParameterList")
    fun packIntPixelsToBgraBytes(
        src: IntArray,
        width: Int,
        height: Int,
        scanlineStride: Int,
        baseOffset: Int,
        forceOpaqueAlpha: Boolean,
    ): ByteArray {
        val out = ByteArray(width * height * BYTES_PER_BGRA_PIXEL)
        if (!forceOpaqueAlpha) {
            val intBuffer = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer()
            if (baseOffset == 0 && scanlineStride == width) {
                intBuffer.put(src, 0, width * height)
            } else {
                for (y in 0 until height) {
                    intBuffer.put(src, baseOffset + y * scanlineStride, width)
                }
            }
        } else {
            var dst = 0
            for (y in 0 until height) {
                var srcIdx = baseOffset + y * scanlineStride
                val rowEnd = srcIdx + width
                while (srcIdx < rowEnd) {
                    val pixel = src[srcIdx++]
                    out[dst + OFFSET_BLUE] = (pixel and BYTE_MASK).toByte()
                    out[dst + OFFSET_GREEN] = ((pixel ushr SHIFT_GREEN) and BYTE_MASK).toByte()
                    out[dst + OFFSET_RED] = ((pixel ushr SHIFT_RED) and BYTE_MASK).toByte()
                    out[dst + OFFSET_ALPHA] = OPAQUE_ALPHA_BYTE
                    dst += BYTES_PER_BGRA_PIXEL
                }
            }
        }
        return out
    }

    fun buildImmutableImageBitmap(
        info: ImageInfo,
        pixelBytes: ByteArray,
        rowBytes: Int,
    ): ImageBitmap {
        val bitmap = Bitmap()
        val installed = bitmap.installPixels(info, pixelBytes, rowBytes)
        if (!installed) {
            closeSkiaManagedSafely(bitmap)
            error(
                "Failed to install pixels into Skia Bitmap " +
                    "(${info.width}x${info.height}, ${info.colorType})"
            )
        }
        bitmap.setImmutable()
        return bitmap.asComposeImageBitmap()
    }
}

private object JvmBufferedImageConverter {
    private class GrayRasterSpec(
        val data: ByteArray,
        val colorSpace: ColorSpace,
        val pixelStride: Int,
        val scanlineStride: Int,
        val baseOffset: Int,
    )

    private class ByteInterleavedSpec(
        val data: ByteArray,
        val pixelStride: Int,
        val scanlineStride: Int,
        val baseOffset: Int,
        val bandOffsets: IntArray,
    )

    fun toImageBitmap(image: BufferedImage): ImageBitmap {
        val width = image.width
        val height = image.height
        require(width > 0 && height > 0) {
            "BufferedImage dimensions must be positive: ${width}x$height"
        }
        val totalBgraBytes = width.toLong() * height.toLong() * BYTES_PER_BGRA_PIXEL.toLong()
        require(totalBgraBytes <= Int.MAX_VALUE.toLong()) {
            "BufferedImage dimensions exceed Skia byte capacity: ${width}x$height"
        }

        val fastPath =
            when (image.type) {
                BufferedImage.TYPE_INT_ARGB ->
                    tryIntRaster(image, ColorAlphaType.UNPREMUL, forceOpaqueAlpha = false)
                BufferedImage.TYPE_INT_ARGB_PRE ->
                    tryIntRaster(image, ColorAlphaType.PREMUL, forceOpaqueAlpha = false)
                BufferedImage.TYPE_INT_RGB ->
                    tryIntRaster(image, ColorAlphaType.OPAQUE, forceOpaqueAlpha = true)
                BufferedImage.TYPE_3BYTE_BGR ->
                    tryByteInterleavedRaster(image, SAMPLES_PER_BGR, ColorAlphaType.OPAQUE)
                BufferedImage.TYPE_4BYTE_ABGR ->
                    tryByteInterleavedRaster(image, SAMPLES_PER_ABGR, ColorAlphaType.UNPREMUL)
                BufferedImage.TYPE_4BYTE_ABGR_PRE ->
                    tryByteInterleavedRaster(image, SAMPLES_PER_ABGR, ColorAlphaType.PREMUL)
                BufferedImage.TYPE_BYTE_GRAY -> tryByteGrayRaster(image)
                else -> null
            }
        return fastPath ?: exoticBufferedImage(image)
    }

    private fun tryIntRaster(
        image: BufferedImage,
        alphaType: ColorAlphaType,
        forceOpaqueAlpha: Boolean,
    ): ImageBitmap? {
        val raster = image.raster
        val dataBuffer = raster.dataBuffer as? DataBufferInt
        val sampleModel = raster.sampleModel as? SinglePixelPackedSampleModel
        var result: ImageBitmap? = null
        if (image.colorModel.colorSpace.isCS_sRGB && dataBuffer != null && sampleModel != null) {
            val width = image.width
            val height = image.height
            val scanlineStride = sampleModel.scanlineStride
            val baseOffset =
                dataBuffer.offset -
                    raster.sampleModelTranslateY * scanlineStride -
                    raster.sampleModelTranslateX
            val lastIndex =
                baseOffset.toLong() +
                    (height - 1).toLong() * scanlineStride.toLong() +
                    width.toLong()
            val isValid =
                dataBuffer.numBanks == 1 &&
                    scanlineStride >= width &&
                    baseOffset >= 0 &&
                    lastIndex <= dataBuffer.data.size.toLong()
            if (isValid) {
                val bgraBytes =
                    JvmSkiaBitmapFactory.packIntPixelsToBgraBytes(
                        src = dataBuffer.data,
                        width = width,
                        height = height,
                        scanlineStride = scanlineStride,
                        baseOffset = baseOffset,
                        forceOpaqueAlpha = forceOpaqueAlpha,
                    )
                val info = ImageInfo(width, height, ColorType.BGRA_8888, alphaType, ColorSpace.sRGB)
                result =
                    JvmSkiaBitmapFactory.buildImmutableImageBitmap(
                        info,
                        bgraBytes,
                        width * BYTES_PER_BGRA_PIXEL,
                    )
            }
        }
        return result
    }

    private fun tryByteInterleavedRaster(
        image: BufferedImage,
        expectedBands: Int,
        alphaType: ColorAlphaType,
    ): ImageBitmap? {
        val spec = resolveByteInterleavedSpec(image, expectedBands) ?: return null
        val bgraBytes =
            packByteInterleavedToBgraBytes(
                spec = spec,
                width = image.width,
                height = image.height,
                hasAlphaBand = expectedBands == SAMPLES_PER_ABGR,
            )
        val info =
            ImageInfo(image.width, image.height, ColorType.BGRA_8888, alphaType, ColorSpace.sRGB)
        return JvmSkiaBitmapFactory.buildImmutableImageBitmap(
            info,
            bgraBytes,
            image.width * BYTES_PER_BGRA_PIXEL,
        )
    }

    private fun resolveByteInterleavedSpec(
        image: BufferedImage,
        expectedBands: Int,
    ): ByteInterleavedSpec? {
        val raster = image.raster
        val dataBuffer = raster.dataBuffer as? DataBufferByte
        val sampleModel = raster.sampleModel as? ComponentSampleModel
        var spec: ByteInterleavedSpec? = null
        if (image.colorModel.colorSpace.isCS_sRGB && dataBuffer != null && sampleModel != null) {
            val pixelStride = sampleModel.pixelStride
            val scanlineStride = sampleModel.scanlineStride
            val bandOffsets = sampleModel.bandOffsets
            val baseOffset =
                dataBuffer.offset -
                    raster.sampleModelTranslateY * scanlineStride -
                    raster.sampleModelTranslateX * pixelStride
            val maxBandOffset = bandOffsets.maxOrNull() ?: -1
            val lastElementOffset =
                baseOffset.toLong() +
                    (image.height - 1).toLong() * scanlineStride.toLong() +
                    (image.width - 1).toLong() * pixelStride.toLong() +
                    maxBandOffset.toLong()
            val isValid =
                dataBuffer.numBanks == 1 &&
                    sampleModel.numBands == expectedBands &&
                    sampleModel.bankIndices.all { it == 0 } &&
                    pixelStride >= expectedBands &&
                    scanlineStride >= image.width * pixelStride &&
                    baseOffset >= 0 &&
                    maxBandOffset >= 0 &&
                    bandOffsets.all { it in 0 until pixelStride } &&
                    lastElementOffset < dataBuffer.data.size.toLong()
            if (isValid) {
                spec =
                    ByteInterleavedSpec(
                        data = dataBuffer.data,
                        pixelStride = pixelStride,
                        scanlineStride = scanlineStride,
                        baseOffset = baseOffset,
                        bandOffsets = bandOffsets,
                    )
            }
        }
        return spec
    }

    private fun tryByteGrayRaster(image: BufferedImage): ImageBitmap? {
        val spec = resolveGrayRasterSpec(image) ?: return null
        val width = image.width
        val height = image.height
        val grayBytes = extractCompactGrayBytes(spec, width, height)
        val info =
            ImageInfo(width, height, ColorType.GRAY_8, ColorAlphaType.OPAQUE, spec.colorSpace)
        return JvmSkiaBitmapFactory.buildImmutableImageBitmap(info, grayBytes, width)
    }

    private fun resolveGrayRasterSpec(image: BufferedImage): GrayRasterSpec? {
        val raster = image.raster
        val dataBuffer = raster.dataBuffer as? DataBufferByte
        val sampleModel = raster.sampleModel as? ComponentSampleModel
        val skiaColorSpace = resolveGrayColorSpace(image.colorModel.colorSpace)
        var spec: GrayRasterSpec? = null
        if (dataBuffer != null && sampleModel != null && skiaColorSpace != null) {
            val bandOffset = sampleModel.bandOffsets.firstOrNull() ?: -1
            val pixelStride = sampleModel.pixelStride
            val scanlineStride = sampleModel.scanlineStride
            val baseOffset =
                dataBuffer.offset -
                    raster.sampleModelTranslateY * scanlineStride -
                    raster.sampleModelTranslateX * pixelStride + bandOffset
            val lastElementOffset =
                baseOffset.toLong() +
                    (image.height - 1).toLong() * scanlineStride.toLong() +
                    (image.width - 1).toLong() * pixelStride.toLong()
            val isValid =
                bandOffset >= 0 &&
                    dataBuffer.numBanks == 1 &&
                    sampleModel.numBands == SAMPLES_PER_GRAY &&
                    sampleModel.bankIndices.all { it == 0 } &&
                    pixelStride >= 1 &&
                    scanlineStride >= image.width * pixelStride &&
                    baseOffset >= 0 &&
                    lastElementOffset < dataBuffer.data.size.toLong()
            if (isValid) {
                spec =
                    GrayRasterSpec(
                        data = dataBuffer.data,
                        colorSpace = skiaColorSpace,
                        pixelStride = pixelStride,
                        scanlineStride = scanlineStride,
                        baseOffset = baseOffset,
                    )
            }
        }
        return spec
    }

    private fun extractCompactGrayBytes(spec: GrayRasterSpec, width: Int, height: Int): ByteArray =
        if (spec.pixelStride == 1 && spec.scanlineStride == width && spec.baseOffset == 0) {
            spec.data
        } else {
            ByteArray(width * height).also { out ->
                var dst = 0
                for (y in 0 until height) {
                    var px = spec.baseOffset + y * spec.scanlineStride
                    for (x in 0 until width) {
                        out[dst++] = spec.data[px]
                        px += spec.pixelStride
                    }
                }
            }
        }

    private fun resolveGrayColorSpace(awtColorSpace: AwtColorSpace): ColorSpace? =
        when {
            awtColorSpace.isCS_sRGB -> ColorSpace.sRGB
            awtColorSpace == AwtColorSpace.getInstance(AwtColorSpace.CS_GRAY) ->
                ColorSpace.sRGBLinear
            else -> null
        }

    private fun exoticBufferedImage(image: BufferedImage): ImageBitmap {
        val width = image.width
        val height = image.height
        val hasAlpha = image.colorModel.hasAlpha()
        val alphaType = if (hasAlpha) ColorAlphaType.UNPREMUL else ColorAlphaType.OPAQUE
        val rowBuffer = IntArray(width)
        val bgraBytes = ByteArray(width * height * BYTES_PER_BGRA_PIXEL)
        var dst = 0
        for (y in 0 until height) {
            image.getRGB(0, y, width, 1, rowBuffer, 0, width)
            for (x in 0 until width) {
                val pixel = rowBuffer[x]
                bgraBytes[dst + OFFSET_BLUE] = (pixel and BYTE_MASK).toByte()
                bgraBytes[dst + OFFSET_GREEN] = ((pixel ushr SHIFT_GREEN) and BYTE_MASK).toByte()
                bgraBytes[dst + OFFSET_RED] = ((pixel ushr SHIFT_RED) and BYTE_MASK).toByte()
                bgraBytes[dst + OFFSET_ALPHA] =
                    if (hasAlpha) {
                        ((pixel ushr SHIFT_ALPHA) and BYTE_MASK).toByte()
                    } else {
                        OPAQUE_ALPHA_BYTE
                    }
                dst += BYTES_PER_BGRA_PIXEL
            }
        }
        val info = ImageInfo(width, height, ColorType.BGRA_8888, alphaType, ColorSpace.sRGB)
        return JvmSkiaBitmapFactory.buildImmutableImageBitmap(
            info,
            bgraBytes,
            width * BYTES_PER_BGRA_PIXEL,
        )
    }

    private fun packByteInterleavedToBgraBytes(
        spec: ByteInterleavedSpec,
        width: Int,
        height: Int,
        hasAlphaBand: Boolean,
    ): ByteArray {
        val rOff = spec.bandOffsets[BAND_INDEX_RED]
        val gOff = spec.bandOffsets[BAND_INDEX_GREEN]
        val bOff = spec.bandOffsets[BAND_INDEX_BLUE]
        val aOff = if (hasAlphaBand) spec.bandOffsets[BAND_INDEX_ALPHA] else -1
        val out = ByteArray(width * height * BYTES_PER_BGRA_PIXEL)
        var dst = 0
        for (y in 0 until height) {
            var px = spec.baseOffset + y * spec.scanlineStride
            for (x in 0 until width) {
                out[dst + OFFSET_BLUE] = spec.data[px + bOff]
                out[dst + OFFSET_GREEN] = spec.data[px + gOff]
                out[dst + OFFSET_RED] = spec.data[px + rOff]
                out[dst + OFFSET_ALPHA] = if (aOff >= 0) spec.data[px + aOff] else OPAQUE_ALPHA_BYTE
                px += spec.pixelStride
                dst += BYTES_PER_BGRA_PIXEL
            }
        }
        return out
    }
}

/**
 * Compose [Painter] and [RememberObserver] rendering a Skia [SkiaImage] directly onto
 * [SkiaBackedCanvas] (with a lazy immutable [ImageBitmap] fallback for non-Skia `Canvas`es) while
 * enforcing [ownsImage] disposal rules without double-close or use-after-free.
 */
internal class JvmSkiaImagePainter(
    private val image: SkiaImage,
    private val ownsImage: Boolean = false,
    private val filterQuality: FilterQuality = DrawScope.DefaultFilterQuality,
) : Painter(), RememberObserver {
    private val imageWidth: Int = if (!image.isClosed) image.width.coerceAtLeast(0) else 0
    private val imageHeight: Int = if (!image.isClosed) image.height.coerceAtLeast(0) else 0
    private val disposedFlag = AtomicBoolean(false)

    private var currentAlpha: Float = DefaultAlpha
    private var currentColorFilter: ColorFilter? = null
    private var fallbackBitmap: Bitmap? = null
    private var fallbackImageBitmap: ImageBitmap? = null

    internal val isDisposed: Boolean
        get() = disposedFlag.get()

    override val intrinsicSize: Size
        get() =
            if (imageWidth > 0 && imageHeight > 0) {
                Size(imageWidth.toFloat(), imageHeight.toFloat())
            } else {
                Size.Unspecified
            }

    override fun DrawScope.onDraw() {
        val isUnavailable = disposedFlag.get() || image.isClosed
        if (isUnavailable || imageWidth <= 0 || imageHeight <= 0) {
            return
        }
        val dstWidth = if (size.width.isFinite()) size.width.roundToInt().coerceAtLeast(0) else 0
        val dstHeight = if (size.height.isFinite()) size.height.roundToInt().coerceAtLeast(0) else 0
        if (dstWidth <= 0 || dstHeight <= 0) {
            return
        }
        drawIntoCanvas { canvas ->
            if (canvas.javaClass.name == SKIA_BACKED_CANVAS_CLASS) {
                drawOnSkiaCanvas(canvas.skiaCanvas)
            } else {
                val fallback = getOrCreateFallbackImageBitmap() ?: return@drawIntoCanvas
                drawImage(
                    image = fallback,
                    dstSize = IntSize(dstWidth, dstHeight),
                    alpha = currentAlpha,
                    colorFilter = currentColorFilter,
                    filterQuality = filterQuality,
                )
            }
        }
    }

    private fun DrawScope.drawOnSkiaCanvas(skiaCanvas: SkiaCanvas) {
        val skiaPaint =
            if (currentAlpha < 1f || currentColorFilter != null) {
                Paint()
                    .apply {
                        alpha = currentAlpha
                        colorFilter = currentColorFilter
                    }
                    .skiaPaint
            } else {
                null
            }
        try {
            skiaCanvas.drawImageRect(
                image,
                0f,
                0f,
                imageWidth.toFloat(),
                imageHeight.toFloat(),
                0f,
                0f,
                size.width,
                size.height,
                JvmSkiaImageSupport.toSamplingMode(filterQuality),
                skiaPaint,
                true,
            )
        } finally {
            closeSkiaManagedSafely(skiaPaint)
        }
    }

    override fun applyAlpha(alpha: Float): Boolean {
        currentAlpha = alpha
        return true
    }

    override fun applyColorFilter(colorFilter: ColorFilter?): Boolean {
        currentColorFilter = colorFilter
        return true
    }

    override fun onRemembered() = Unit

    override fun onForgotten() {
        disposeInternal()
    }

    override fun onAbandoned() {
        disposeInternal()
    }

    private fun getOrCreateFallbackImageBitmap(): ImageBitmap? {
        var result: ImageBitmap? = null
        if (!disposedFlag.get() && !image.isClosed) {
            val existing = fallbackImageBitmap
            if (existing != null) {
                result = existing
            } else {
                val bmp = JvmSkiaImageSupport.toComposeBitmap(image)
                if (bmp != null) {
                    fallbackBitmap = bmp
                    result = bmp.asComposeImageBitmap().also { fallbackImageBitmap = it }
                }
            }
        }
        return result
    }

    private fun disposeInternal() {
        if (!disposedFlag.compareAndSet(false, true)) {
            return
        }
        closeSkiaManagedSafely(fallbackBitmap)
        fallbackBitmap = null
        fallbackImageBitmap = null
        if (ownsImage) {
            closeSkiaManagedSafely(image)
        }
    }
}

/**
 * Deterministic lifecycle tracker for ephemeral Skia [Bitmap]s emitted by animated frame sources.
 *
 * Retains one frame grace (`pendingClose`) so a frame is never closed before `AnimatedImagePainter`
 * replaces `currentFrameState`, and closes all tracked bitmaps idempotently on [closeAll].
 */
internal class JvmOwnedFrameBitmapTracker {
    private var activeBitmap: Bitmap? = null
    private var pendingCloseBitmap: Bitmap? = null

    fun track(imageBitmap: ImageBitmap): ImageBitmap {
        val skiaBitmap = runCatching { imageBitmap.asSkiaBitmap() }.getOrNull()
        if (skiaBitmap != null && skiaBitmap !== activeBitmap) {
            val retired = pendingCloseBitmap
            pendingCloseBitmap = activeBitmap
            activeBitmap = skiaBitmap
            if (retired != null && retired !== pendingCloseBitmap && retired !== activeBitmap) {
                closeSkiaManagedSafely(retired)
            }
        }
        return imageBitmap
    }

    fun closeAll() {
        val pending = pendingCloseBitmap
        val active = activeBitmap
        pendingCloseBitmap = null
        activeBitmap = null
        closeSkiaManagedSafely(pending)
        if (active !== pending) {
            closeSkiaManagedSafely(active)
        }
    }
}

/**
 * [AnimatedImageFrameSource] backed by Skiko's [Codec] (supporting animated WebP and other
 * Skia-supported multi-frame formats) with deterministic frame-buffer and [Codec] disposal.
 */
internal class SkikoCodecFrameSource
internal constructor(private val codec: Codec, private val ownsCodec: Boolean = true) :
    AnimatedImageFrameSource {
    private val framesInfo: Array<AnimationFrameInfo> = codec.framesInfo
    private val cachedWidth: Int = codec.width.coerceAtLeast(0)
    private val cachedHeight: Int = codec.height.coerceAtLeast(0)
    private val cachedFrameCount: Int = codec.frameCount.coerceAtLeast(0)
    private val cachedTotalIterationCount: Int = resolveTotalIterationCount(codec.repetitionCount)
    private val decodeInfo: ImageInfo =
        resolveDecodeImageInfo(codec, framesInfo, cachedWidth, cachedHeight)
    private val frameTracker = JvmOwnedFrameBitmapTracker()
    private val disposedFlag = AtomicBoolean(false)

    private var frameIndex: Int = UNINITIALIZED_FRAME_INDEX
    private var lastDecodedFrameIndex: Int = UNINITIALIZED_FRAME_INDEX
    private var workBitmap: Bitmap? = null
    private var priorBackupPixels: ByteArray? = null
    private var priorBackupFrameIndex: Int = UNINITIALIZED_FRAME_INDEX

    internal val isDisposed: Boolean
        get() = disposedFlag.get()

    override val intrinsicWidth: Int
        get() = cachedWidth

    override val intrinsicHeight: Int
        get() = cachedHeight

    override val frameCount: Int
        get() = cachedFrameCount

    override val totalIterationCount: Int
        get() = cachedTotalIterationCount

    override val currentFrameIndex: Int
        get() = if (disposedFlag.get()) UNINITIALIZED_FRAME_INDEX else frameIndex

    override fun advance() {
        if (!disposedFlag.get() && cachedFrameCount > 0) {
            frameIndex = (frameIndex + 1) % cachedFrameCount
        }
    }

    override fun nextDelayMillis(): Long {
        if (disposedFlag.get() || frameIndex !in framesInfo.indices) {
            return 0L
        }
        return framesInfo[frameIndex].duration.toLong().coerceAtLeast(0L)
    }

    override fun decodeCurrentFrameBitmap(): ImageBitmap? =
        decodeCurrentFrameIntoWorkBuffer()
            ?.let { createImmutableSnapshot(it) }
            ?.let { frameTracker.track(it.asComposeImageBitmap()) }

    private fun decodeCurrentFrameIntoWorkBuffer(): Bitmap? {
        val activeIndex = frameIndex
        val canDecode =
            !disposedFlag.get() && !codec.isClosed && activeIndex in 0 until cachedFrameCount
        val buffer = if (canDecode) ensureWorkBitmap() else null
        var result: Bitmap? = null
        if (buffer != null) {
            val chain =
                buildDependencyChain(
                    targetIndex = activeIndex,
                    frameCount = cachedFrameCount,
                    framesInfo = framesInfo,
                    lastDecodedFrameIndex = lastDecodedFrameIndex,
                    priorBackupFrameIndex = priorBackupFrameIndex,
                )
            if (prepareWorkBufferForAnchor(buffer, chain.anchorFrame)) {
                var decodedAll = true
                var idx = chain.reverseSteps.lastIndex
                while (idx >= 0 && decodedAll) {
                    decodedAll = decodeStepIntoWorkBuffer(buffer, chain.reverseSteps[idx])
                    idx--
                }
                if (decodedAll) {
                    result = buffer
                } else {
                    resetWorkBufferState(eraseWorkBuffer = true)
                }
            }
        }
        return result
    }

    private fun prepareWorkBufferForAnchor(buffer: Bitmap, anchorFrame: Int): Boolean =
        when (anchorFrame) {
            UNINITIALIZED_FRAME_INDEX -> {
                buffer.erase(0)
                lastDecodedFrameIndex = UNINITIALIZED_FRAME_INDEX
                true
            }
            lastDecodedFrameIndex -> true
            priorBackupFrameIndex -> {
                val backup = priorBackupPixels
                val restored =
                    backup != null &&
                        buffer.installPixels(decodeInfo, backup, decodeInfo.minRowBytes)
                if (restored) {
                    lastDecodedFrameIndex = priorBackupFrameIndex
                } else {
                    resetWorkBufferState(eraseWorkBuffer = true)
                }
                restored
            }
            else -> false
        }

    private fun decodeStepIntoWorkBuffer(buffer: Bitmap, stepIndex: Int): Boolean {
        val stepInfo = framesInfo.getOrNull(stepIndex)
        if (
            stepInfo?.disposalMethod == AnimationDisposalMode.RESTORE_PREVIOUS &&
                lastDecodedFrameIndex >= 0 &&
                lastDecodedFrameIndex != priorBackupFrameIndex
        ) {
            val bytes = buffer.readPixels(decodeInfo, decodeInfo.minRowBytes, 0, 0)
            if (bytes != null) {
                priorBackupPixels = bytes
                priorBackupFrameIndex = lastDecodedFrameIndex
            }
        }
        val requiredFrame = stepInfo?.requiredFrame ?: NO_PRIOR_FRAME
        val priorFrame =
            if (requiredFrame in 0 until stepIndex && lastDecodedFrameIndex == requiredFrame) {
                requiredFrame
            } else {
                NO_PRIOR_FRAME
            }
        val decoded = runCatching { codec.readPixels(buffer, stepIndex, priorFrame) }.isSuccess
        if (decoded) {
            lastDecodedFrameIndex = stepIndex
        }
        return decoded
    }

    private fun resetWorkBufferState(eraseWorkBuffer: Boolean) {
        lastDecodedFrameIndex = UNINITIALIZED_FRAME_INDEX
        priorBackupPixels = null
        priorBackupFrameIndex = UNINITIALIZED_FRAME_INDEX
        if (eraseWorkBuffer) {
            val buffer = workBitmap
            if (buffer != null && !buffer.isClosed) {
                buffer.erase(0)
            }
        }
    }

    override fun reset() {
        if (disposedFlag.get()) {
            return
        }
        frameIndex = UNINITIALIZED_FRAME_INDEX
        resetWorkBufferState(eraseWorkBuffer = false)
        frameTracker.closeAll()
    }

    override fun dispose() {
        if (!disposedFlag.compareAndSet(false, true)) {
            return
        }
        frameIndex = UNINITIALIZED_FRAME_INDEX
        resetWorkBufferState(eraseWorkBuffer = false)
        frameTracker.closeAll()
        closeSkiaManagedSafely(workBitmap)
        workBitmap = null
        if (ownsCodec) {
            closeSkiaManagedSafely(codec)
        }
    }

    private fun ensureWorkBitmap(): Bitmap? {
        val existing = workBitmap
        var resolved: Bitmap? = null
        if (existing != null && !existing.isClosed) {
            resolved = existing
        } else if (cachedWidth > 0 && cachedHeight > 0 && !codec.isClosed) {
            val bitmap = Bitmap()
            if (bitmap.allocPixels(decodeInfo)) {
                bitmap.erase(0)
                workBitmap = bitmap
                lastDecodedFrameIndex = UNINITIALIZED_FRAME_INDEX
                resolved = bitmap
            } else {
                closeSkiaManagedSafely(bitmap)
            }
        }
        return resolved
    }

    private class DependencyChain(val anchorFrame: Int, val reverseSteps: List<Int>)

    companion object {
        fun fromBytes(bytes: ByteArray): SkikoCodecFrameSource? {
            var source: SkikoCodecFrameSource? = null
            if (bytes.isNotEmpty()) {
                val codec =
                    runCatching {
                            Data.makeFromBytes(bytes).use { data -> Codec.makeFromData(data) }
                        }
                        .getOrNull()
                if (codec != null) {
                    if (codec.width > 0 && codec.height > 0 && codec.frameCount > 0) {
                        source = SkikoCodecFrameSource(codec = codec, ownsCodec = true)
                    } else {
                        closeSkiaManagedSafely(codec)
                    }
                }
            }
            return source
        }

        private fun buildDependencyChain(
            targetIndex: Int,
            frameCount: Int,
            framesInfo: Array<AnimationFrameInfo>,
            lastDecodedFrameIndex: Int,
            priorBackupFrameIndex: Int,
        ): DependencyChain {
            val steps = ArrayList<Int>()
            var cursor = targetIndex
            var anchor = UNINITIALIZED_FRAME_INDEX
            while (cursor in 0 until frameCount) {
                if (cursor == lastDecodedFrameIndex || cursor == priorBackupFrameIndex) {
                    anchor = cursor
                    break
                }
                steps.add(cursor)
                val requiredFrame = framesInfo.getOrNull(cursor)?.requiredFrame ?: NO_PRIOR_FRAME
                cursor =
                    if (requiredFrame in 0 until cursor) requiredFrame
                    else UNINITIALIZED_FRAME_INDEX
            }
            return DependencyChain(anchorFrame = anchor, reverseSteps = steps)
        }

        private fun createImmutableSnapshot(buffer: Bitmap): Bitmap? {
            val info = buffer.imageInfo
            val rowBytes = info.minRowBytes
            val bytes = buffer.readPixels(info, rowBytes, 0, 0)
            var snapshot: Bitmap? = null
            if (bytes != null) {
                val candidate = Bitmap()
                if (candidate.installPixels(info, bytes, rowBytes)) {
                    candidate.setImmutable()
                    snapshot = candidate
                } else {
                    closeSkiaManagedSafely(candidate)
                }
            }
            return snapshot
        }

        private fun resolveDecodeImageInfo(
            codec: Codec,
            framesInfo: Array<AnimationFrameInfo>,
            width: Int,
            height: Int,
        ): ImageInfo =
            if (codec.isClosed || width <= 0 || height <= 0) {
                ImageInfo.makeUnknown(width, height)
            } else {
                val baseInfo = codec.imageInfo
                val hasAlpha =
                    !codec.isOpaque || framesInfo.any { it.alphaType != ColorAlphaType.OPAQUE }
                when {
                    !hasAlpha -> baseInfo
                    baseInfo.colorType.isAlwaysOpaque || baseInfo.colorType == ColorType.UNKNOWN ->
                        ImageInfo.makeN32Premul(width, height, baseInfo.colorSpace)
                    else -> baseInfo.withColorAlphaType(ColorAlphaType.PREMUL)
                }
            }

        private fun resolveTotalIterationCount(repetitionCount: Int): Int =
            if (repetitionCount < 0) {
                AnimatedImagePainter.TOTAL_ITERATION_COUNT_FOREVER
            } else {
                (repetitionCount.toLong() + 1L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            }
    }
}

internal class JvmTrackedAnimatedFrameSource(
    private val delegate: AnimatedImageFrameSource,
    private val tracker: JvmOwnedFrameBitmapTracker,
) : AnimatedImageFrameSource by delegate {
    override fun reset() {
        tracker.closeAll()
        delegate.reset()
    }

    override fun dispose() {
        tracker.closeAll()
        delegate.dispose()
    }
}
