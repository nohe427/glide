@file:OptIn(ExperimentalWasmJsInterop::class)
@file:Suppress("TooManyFunctions")

package com.bumptech.glide.compose

import androidx.compose.runtime.RememberObserver
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.DefaultAlpha
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.IntSize
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.WasmPlatformImage
import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.gifdecoder.GifFrameBuffer
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import org.jetbrains.skia.AnimationDisposalMode
import org.jetbrains.skia.AnimationFrameInfo
import org.jetbrains.skia.Bitmap as SkiaBitmap
import org.jetbrains.skia.Codec
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.Data
import org.jetbrains.skia.Image as SkiaImage
import org.jetbrains.skia.ImageInfo

private val GIF87A_HEADER = "GIF87a".encodeToByteArray()
private val GIF89A_HEADER = "GIF89a".encodeToByteArray()
private const val RGBA_BYTES_PER_PIXEL = 4
private const val SHIFT_ALPHA = 24
private const val SHIFT_RED = 16
private const val SHIFT_GREEN = 8
private const val BYTE_MASK = 0xFF
private const val OFFSET_GREEN = 1
private const val OFFSET_BLUE = 2
private const val OFFSET_ALPHA = 3

internal fun argbPixelsToRgbaBytes(pixels: IntArray, width: Int, height: Int): ByteArray? {
    val pixelCountLong = width.toLong() * height.toLong()
    val byteCountLong = pixelCountLong * RGBA_BYTES_PER_PIXEL.toLong()
    val isInvalid =
        pixelCountLong <= 0L ||
            byteCountLong > Int.MAX_VALUE.toLong() ||
            pixels.size.toLong() < pixelCountLong
    return if (isInvalid) {
        null
    } else {
        val pixelCount = pixelCountLong.toInt()
        val rgba = ByteArray(byteCountLong.toInt())
        for (i in 0 until pixelCount) {
            val argb = pixels[i]
            val offset = i * RGBA_BYTES_PER_PIXEL
            rgba[offset] = ((argb ushr SHIFT_RED) and BYTE_MASK).toByte()
            rgba[offset + OFFSET_GREEN] = ((argb ushr SHIFT_GREEN) and BYTE_MASK).toByte()
            rgba[offset + OFFSET_BLUE] = (argb and BYTE_MASK).toByte()
            rgba[offset + OFFSET_ALPHA] = ((argb ushr SHIFT_ALPHA) and BYTE_MASK).toByte()
        }
        rgba
    }
}

internal actual fun PlatformImage.platformToPainter(
    filterQuality: FilterQuality,
    scope: CoroutineScope?,
    lifecycleState: GlideLifecycleState?,
): Painter =
    when (this) {
        is WasmPlatformImage ->
            if (isRecycled) {
                EmptyPlatformImagePainter(width, height)
            } else {
                toAnimatedGifPainterOrNull(filterQuality, scope, lifecycleState)
                    ?: wasmImageToPainter(this, filterQuality)
            }
        else -> EmptyPlatformImagePainter(width, height)
    }

internal actual fun CoreGifDecoder.toPlatformAnimatedGifFrameSource(
    ownsDecoder: Boolean
): AnimatedImageFrameSource = createWasmGifFrameSource(decoder = this, ownsDecoder = ownsDecoder)

internal actual fun gifFrameBufferToImageBitmap(frame: GifFrameBuffer): ImageBitmap? {
    val rgbaBytes = argbPixelsToRgbaBytes(frame.pixels, frame.width, frame.height) ?: return null
    return rgbaBytesToComposeImageBitmap(
        rgbaBytes = rgbaBytes,
        width = frame.width,
        height = frame.height,
        hasAlpha = frame.hasAlpha,
    )
}

private fun wasmImageToPainter(image: WasmPlatformImage, filterQuality: FilterQuality): Painter {
    // Never call image.recycle() here: WasmPlatformImage may be shared in :glide-core caches.
    val rgbaBytes =
        if (image.isRecycled || image.width <= 0 || image.height <= 0) {
            null
        } else if (image.isImageBitmapBacked) {
            image.imageBitmap?.let { jsBitmap ->
                extractRgbaFromJsImageBitmap(jsBitmap, image.width, image.height)
            }
        } else {
            image.pixels?.let { argbPixels ->
                argbPixelsToRgbaBytes(argbPixels, image.width, image.height)
            }
        }
    val composeBitmap =
        rgbaBytes?.let { bytes ->
            rgbaBytesToComposeImageBitmap(
                rgbaBytes = bytes,
                width = image.width,
                height = image.height,
                hasAlpha = image.hasAlpha,
            )
        }
    return if (composeBitmap != null) {
        WasmSkiaBitmapPainter(imageBitmap = composeBitmap, filterQuality = filterQuality)
    } else {
        EmptyPlatformImagePainter(image.width, image.height)
    }
}

@Suppress("TooGenericExceptionCaught")
internal fun encodedBytesToComposeImageBitmap(bytes: ByteArray): ImageBitmap? {
    val skiaImage =
        if (bytes.isEmpty()) {
            null
        } else {
            try {
                SkiaImage.makeFromEncoded(bytes)
            } catch (_: Throwable) {
                null
            }
        }
    return skiaImage?.let { image -> skiaImageToComposeImageBitmap(image, closeSourceImage = true) }
}

internal fun encodedBytesToPainter(
    bytes: ByteArray,
    filterQuality: FilterQuality = DrawScope.DefaultFilterQuality,
): Painter {
    val composeBitmap = encodedBytesToComposeImageBitmap(bytes)
    return if (composeBitmap != null) {
        WasmSkiaBitmapPainter(imageBitmap = composeBitmap, filterQuality = filterQuality)
    } else {
        EmptyPlatformImagePainter(0, 0)
    }
}

internal fun SkiaImage.toWasmPainter(
    filterQuality: FilterQuality = DrawScope.DefaultFilterQuality,
    ownsSkiaImage: Boolean = true,
    onDispose: (() -> Unit)? = null,
): Painter {
    if (isClosed) {
        return EmptyPlatformImagePainter(0, 0)
    }
    val imageWidth = width.coerceAtLeast(0)
    val imageHeight = height.coerceAtLeast(0)
    val composeBitmap =
        if (imageWidth <= 0 || imageHeight <= 0) {
            null
        } else {
            skiaImageToComposeImageBitmap(this, closeSourceImage = false)
        }
    return if (composeBitmap == null) {
        if (ownsSkiaImage) {
            closeSkiaImageSafely(this)
        }
        EmptyPlatformImagePainter(imageWidth, imageHeight)
    } else {
        WasmSkiaBitmapPainter(
            imageBitmap = composeBitmap,
            filterQuality = filterQuality,
            ownedSkiaImage = if (ownsSkiaImage) this else null,
            onDispose = onDispose,
        )
    }
}

/**
 * Internal WasmJs [Painter] and [RememberObserver] wrapping a painter-owned Compose [ImageBitmap]
 * (and optional owned Skia [SkiaImage]) so CanvasKit/Skia WASM heap objects are closed
 * deterministically and idempotently on [onForgotten] and [onAbandoned] without ever recycling
 * shared `:glide-core` [WasmPlatformImage] instances.
 */
internal class WasmSkiaBitmapPainter(
    internal val imageBitmap: ImageBitmap,
    internal val filterQuality: FilterQuality = DrawScope.DefaultFilterQuality,
    private val ownedSkiaImage: SkiaImage? = null,
    private val onDispose: (() -> Unit)? = null,
) : Painter(), RememberObserver {
    private val cachedIntrinsicSize: Size =
        if (
            !isComposeImageBitmapClosed(imageBitmap) &&
                imageBitmap.width > 0 &&
                imageBitmap.height > 0
        ) {
            Size(imageBitmap.width.toFloat(), imageBitmap.height.toFloat())
        } else {
            Size.Unspecified
        }
    private var alpha: Float = DefaultAlpha
    private var colorFilter: ColorFilter? = null
    private var disposed: Boolean = false

    internal val isDisposed: Boolean
        get() = disposed

    override val intrinsicSize: Size
        get() = cachedIntrinsicSize

    override fun applyAlpha(alpha: Float): Boolean {
        this.alpha = alpha
        return true
    }

    override fun applyColorFilter(colorFilter: ColorFilter?): Boolean {
        this.colorFilter = colorFilter
        return true
    }

    override fun DrawScope.onDraw() {
        if (disposed || isComposeImageBitmapClosed(imageBitmap)) {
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
            alpha = alpha,
            colorFilter = colorFilter,
            filterQuality = filterQuality,
        )
    }

    override fun onRemembered() = Unit

    override fun onForgotten() = dispose()

    override fun onAbandoned() = dispose()

    internal fun dispose() {
        if (disposed) {
            return
        }
        disposed = true
        closeSkiaImageSafely(ownedSkiaImage)
        closeComposeImageBitmapSafely(imageBitmap)
        onDispose?.invoke()
    }
}

private class WasmActiveFrameOwner(private val onFrameDisposed: ((ImageBitmap) -> Unit)? = null) {
    var activeFrameBitmap: ImageBitmap? = null
        private set

    fun replaceActiveFrame(nextBitmap: ImageBitmap) {
        val previous = activeFrameBitmap
        activeFrameBitmap = nextBitmap
        if (previous != null && previous !== nextBitmap) {
            disposeBitmap(previous)
        }
    }

    fun clearActiveFrame() {
        val previous = activeFrameBitmap ?: return
        activeFrameBitmap = null
        disposeBitmap(previous)
    }

    private fun disposeBitmap(bitmap: ImageBitmap) {
        closeComposeImageBitmapSafely(bitmap)
        onFrameDisposed?.invoke(bitmap)
    }
}

/**
 * [AnimatedImageFrameSource] wrapper closing replaced and disposed ephemeral Skia frame
 * [ImageBitmap]s cleanly while keeping the currently displayed frame alive.
 */
internal class WasmTrackedFrameSource(
    private val delegate: AnimatedImageFrameSource,
    onFrameDisposed: ((ImageBitmap) -> Unit)? = null,
) : AnimatedImageFrameSource {
    private val frameOwner = WasmActiveFrameOwner(onFrameDisposed)
    private var disposed: Boolean = false

    internal val currentActiveFrameBitmap: ImageBitmap?
        get() = frameOwner.activeFrameBitmap

    internal val isDisposed: Boolean
        get() = disposed

    override val intrinsicWidth: Int
        get() = delegate.intrinsicWidth

    override val intrinsicHeight: Int
        get() = delegate.intrinsicHeight

    override val frameCount: Int
        get() = delegate.frameCount

    override val totalIterationCount: Int
        get() = delegate.totalIterationCount

    override val currentFrameIndex: Int
        get() = if (disposed) -1 else delegate.currentFrameIndex

    override fun advance() {
        if (!disposed) {
            delegate.advance()
        }
    }

    override fun nextDelayMillis(): Long = if (disposed) 0L else delegate.nextDelayMillis()

    override fun decodeCurrentFrameBitmap(): ImageBitmap? {
        val nextBitmap = if (disposed) null else delegate.decodeCurrentFrameBitmap()
        if (nextBitmap != null) {
            frameOwner.replaceActiveFrame(nextBitmap)
        }
        return nextBitmap
    }

    override fun reset() {
        if (disposed) {
            return
        }
        frameOwner.clearActiveFrame()
        delegate.reset()
    }

    override fun dispose() {
        if (disposed) {
            return
        }
        disposed = true
        frameOwner.clearActiveFrame()
        delegate.dispose()
    }
}

/**
 * [AnimatedImageFrameSource] backed by Skiko CanvasKit WASM's [org.jetbrains.skia.Codec] for
 * multi-frame animated WebP (and other multi-frame codec payloads).
 *
 * Maintains internal mutable canvas state (`workingBitmap` and `priorBackupBitmap`) separately from
 * immutable per-frame [ImageBitmap] snapshots so closing replaced frames never corrupts subsequent
 * `requiredFrame` blending or actively displayed frames.
 */
internal class WasmAnimatedCodecFrameSource
private constructor(
    private val codec: Codec,
    private val frameInfos: Array<AnimationFrameInfo>,
    private val totalIterationCountValue: Int,
    private val ownsCodec: Boolean,
    onFrameDisposed: ((ImageBitmap) -> Unit)?,
) : AnimatedImageFrameSource {
    private val frameOwner = WasmActiveFrameOwner(onFrameDisposed)
    private val cachedWidth: Int = codec.width.coerceAtLeast(0)
    private val cachedHeight: Int = codec.height.coerceAtLeast(0)
    private val cachedFrameCount: Int = frameInfos.size
    private val decodeInfo: ImageInfo =
        ImageInfo.makeN32(
            cachedWidth,
            cachedHeight,
            if (!codec.isOpaque || frameInfos.any { it.alphaType != ColorAlphaType.OPAQUE }) {
                ColorAlphaType.PREMUL
            } else {
                ColorAlphaType.OPAQUE
            },
        )

    private var frameIndex: Int = -1
    private var workingBitmap: SkiaBitmap? = null
    private var workingFrameIndex: Int = -1
    private var priorBackupBitmap: SkiaBitmap? = null
    private var priorBackupFrameIndex: Int = -1
    private var disposed: Boolean = false

    internal val currentActiveFrameBitmap: ImageBitmap?
        get() = frameOwner.activeFrameBitmap

    internal val isDisposed: Boolean
        get() = disposed

    internal val isCodecClosed: Boolean
        get() = codec.isClosed

    override val intrinsicWidth: Int
        get() = cachedWidth

    override val intrinsicHeight: Int
        get() = cachedHeight

    override val frameCount: Int
        get() = cachedFrameCount

    override val totalIterationCount: Int
        get() = totalIterationCountValue

    override val currentFrameIndex: Int
        get() = if (disposed) -1 else frameIndex

    override fun advance() {
        if (!disposed && cachedFrameCount > 0) {
            frameIndex = (frameIndex + 1) % cachedFrameCount
        }
    }

    override fun nextDelayMillis(): Long {
        if (disposed || frameIndex !in frameInfos.indices) {
            return 0L
        }
        return frameInfos[frameIndex].duration.toLong().coerceAtLeast(0L)
    }

    override fun decodeCurrentFrameBitmap(): ImageBitmap? {
        val snapshot =
            if (disposed || codec.isClosed || frameIndex !in frameInfos.indices) {
                null
            } else {
                decodeFrameToSnapshot(frameIndex)
            }
        if (snapshot != null) {
            frameOwner.replaceActiveFrame(snapshot)
        }
        return snapshot
    }

    override fun reset() {
        if (disposed) {
            return
        }
        frameIndex = -1
        frameOwner.clearActiveFrame()
        resetWorkingState()
    }

    override fun dispose() {
        if (disposed) {
            return
        }
        disposed = true
        frameIndex = -1
        frameOwner.clearActiveFrame()
        resetWorkingState()
        closeSkiaBitmapSafely(workingBitmap)
        workingBitmap = null
        if (ownsCodec) {
            closeSkiaCodecSafely(codec)
        }
    }

    private fun resetWorkingState() {
        workingFrameIndex = -1
        priorBackupFrameIndex = -1
        closeSkiaBitmapSafely(priorBackupBitmap)
        priorBackupBitmap = null
    }

    @Suppress("TooGenericExceptionCaught")
    private fun decodeFrameToSnapshot(targetIndex: Int): ImageBitmap? {
        val working = decodeIntoWorkingBitmap(targetIndex) ?: return null
        var clone: SkiaBitmap? = null
        return try {
            clone = working.makeClone()
            clone.setImmutable()
            clone.asComposeImageBitmap()
        } catch (_: Throwable) {
            closeSkiaBitmapSafely(clone)
            null
        }
    }

    @Suppress("TooGenericExceptionCaught", "ReturnCount")
    private fun decodeIntoWorkingBitmap(targetIndex: Int): SkiaBitmap? {
        val working = ensureWorkingBitmap() ?: return null
        val chain = buildDependencyChain(targetIndex)
        val anchor = chain.anchorFrameIndex
        if (anchor == -1) {
            working.erase(0)
            workingFrameIndex = -1
        } else if (anchor == priorBackupFrameIndex && anchor != workingFrameIndex) {
            val restored = restoreFromPriorBackup() ?: return null
            return decodeChainSteps(restored, chain.steps)
        }
        return decodeChainSteps(working, chain.steps)
    }

    @Suppress("TooGenericExceptionCaught")
    private fun decodeChainSteps(initialWorking: SkiaBitmap, steps: List<Int>): SkiaBitmap? {
        var working = initialWorking
        for (i in steps.indices.reversed()) {
            val stepIndex = steps[i]
            val stepInfo = frameInfos[stepIndex]
            if (stepInfo.disposalMethod == AnimationDisposalMode.RESTORE_PREVIOUS) {
                savePriorBackup(working)
            }
            val priorParam =
                if (stepInfo.requiredFrame in 0 until stepIndex && workingFrameIndex >= 0) {
                    workingFrameIndex
                } else {
                    -1
                }
            val ok =
                try {
                    codec.readPixels(working, stepIndex, priorParam)
                    true
                } catch (_: Throwable) {
                    false
                }
            if (!ok) {
                resetWorkingState()
                return null
            }
            workingFrameIndex = stepIndex
        }
        return working
    }

    private fun buildDependencyChain(targetIndex: Int): DependencyChain {
        val steps = ArrayList<Int>()
        var cursor = targetIndex
        var anchor = -1
        while (
            cursor in frameInfos.indices &&
                cursor != workingFrameIndex &&
                cursor != priorBackupFrameIndex
        ) {
            steps.add(cursor)
            val req = frameInfos[cursor].requiredFrame
            if (req < 0 || req >= cursor) {
                cursor = -1
            } else {
                cursor = req
            }
        }
        if (cursor in frameInfos.indices) {
            anchor = cursor
        }
        return DependencyChain(anchorFrameIndex = anchor, steps = steps)
    }

    @Suppress("TooGenericExceptionCaught")
    private fun ensureWorkingBitmap(): SkiaBitmap? {
        val existing = workingBitmap
        if (existing != null && !existing.isClosed) {
            return existing
        }
        val created = SkiaBitmap()
        return try {
            if (!created.allocPixels(decodeInfo)) {
                closeSkiaBitmapSafely(created)
                null
            } else {
                workingBitmap = created
                workingFrameIndex = -1
                created
            }
        } catch (_: Throwable) {
            closeSkiaBitmapSafely(created)
            null
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun savePriorBackup(source: SkiaBitmap) {
        if (workingFrameIndex < 0) {
            return
        }
        closeSkiaBitmapSafely(priorBackupBitmap)
        priorBackupBitmap = null
        priorBackupFrameIndex = -1
        try {
            priorBackupBitmap = source.makeClone()
            priorBackupFrameIndex = workingFrameIndex
        } catch (_: Throwable) {
            closeSkiaBitmapSafely(priorBackupBitmap)
            priorBackupBitmap = null
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun restoreFromPriorBackup(): SkiaBitmap? {
        val backup = priorBackupBitmap
        return if (backup == null || backup.isClosed) {
            null
        } else {
            try {
                val restored = backup.makeClone()
                closeSkiaBitmapSafely(workingBitmap)
                workingBitmap = restored
                workingFrameIndex = priorBackupFrameIndex
                restored
            } catch (_: Throwable) {
                resetWorkingState()
                null
            }
        }
    }

    private data class DependencyChain(val anchorFrameIndex: Int, val steps: List<Int>)

    internal companion object {
        @Suppress("TooGenericExceptionCaught", "ReturnCount")
        fun fromBytes(
            bytes: ByteArray,
            onFrameDisposed: ((ImageBitmap) -> Unit)? = null,
        ): WasmAnimatedCodecFrameSource? {
            if (bytes.isEmpty()) {
                return null
            }
            val data =
                try {
                    Data.makeFromBytes(bytes)
                } catch (_: Throwable) {
                    return null
                }
            val codec =
                try {
                    Codec.makeFromData(data)
                } catch (_: Throwable) {
                    null
                } finally {
                    closeSkiaDataSafely(data)
                } ?: return null

            return fromCodec(codec, ownsCodec = true, onFrameDisposed = onFrameDisposed)
        }

        @Suppress("TooGenericExceptionCaught", "ReturnCount")
        fun fromCodec(
            codec: Codec,
            ownsCodec: Boolean = true,
            onFrameDisposed: ((ImageBitmap) -> Unit)? = null,
        ): WasmAnimatedCodecFrameSource? {
            if (!codec.hasValidFrameDimensions()) {
                if (ownsCodec) {
                    closeSkiaCodecSafely(codec)
                }
                return null
            }
            val infos =
                try {
                    Array(codec.frameCount) { idx -> codec.getFrameInfo(idx) }
                } catch (_: Throwable) {
                    if (ownsCodec) {
                        closeSkiaCodecSafely(codec)
                    }
                    return null
                }
            val repetition =
                try {
                    codec.repetitionCount
                } catch (_: Throwable) {
                    -1
                }
            val totalIterations =
                if (repetition < 0) {
                    AnimatedImagePainter.TOTAL_ITERATION_COUNT_FOREVER
                } else {
                    (repetition.toLong() + 1L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                }
            return WasmAnimatedCodecFrameSource(
                codec = codec,
                frameInfos = infos,
                totalIterationCountValue = totalIterations,
                ownsCodec = ownsCodec,
                onFrameDisposed = onFrameDisposed,
            )
        }

        private fun Codec.hasValidFrameDimensions(): Boolean =
            !isClosed && frameCount > 0 && width > 0 && height > 0
    }
}

internal fun createWasmGifFrameSource(
    gifBytes: ByteArray,
    sampleSize: Int = 1,
    arrayPool: CoreLruArrayPool = CoreLruArrayPool(),
    onFrameDisposed: ((ImageBitmap) -> Unit)? = null,
): WasmTrackedFrameSource? {
    val rawSource =
        CoreGifFrameSource.fromBytes(
            gifBytes = gifBytes,
            sampleSize = sampleSize,
            arrayPool = arrayPool,
        ) ?: return null
    return WasmTrackedFrameSource(rawSource, onFrameDisposed)
}

internal fun createWasmGifFrameSource(
    decoder: CoreGifDecoder,
    ownsDecoder: Boolean = true,
    onFrameDisposed: ((ImageBitmap) -> Unit)? = null,
): WasmTrackedFrameSource =
    WasmTrackedFrameSource(
        delegate = CoreGifFrameSource(decoder = decoder, ownsDecoder = ownsDecoder),
        onFrameDisposed = onFrameDisposed,
    )

@Suppress("LongParameterList")
internal fun createWasmAnimatedImagePainter(
    bytes: ByteArray,
    scope: CoroutineScope,
    lifecycleState: GlideLifecycleState? = null,
    filterQuality: FilterQuality = DrawScope.DefaultFilterQuality,
    onAnimationEnd: (() -> Unit)? = null,
    onFrameDisposed: ((ImageBitmap) -> Unit)? = null,
): Painter {
    val frameSource = resolveAnimatedFrameSource(bytes, onFrameDisposed)
    return if (frameSource != null) {
        AnimatedImagePainter(
            frameSource = frameSource,
            scope = scope,
            lifecycleState = lifecycleState,
            filterQuality = filterQuality,
            onAnimationEnd = onAnimationEnd,
        )
    } else if (bytes.isNotEmpty()) {
        encodedBytesToPainter(bytes, filterQuality)
    } else {
        EmptyPlatformImagePainter(0, 0)
    }
}

private fun resolveAnimatedFrameSource(
    bytes: ByteArray,
    onFrameDisposed: ((ImageBitmap) -> Unit)?,
): AnimatedImageFrameSource? {
    val gifSource =
        if (hasGifHeader(bytes)) {
            createWasmGifFrameSource(bytes, onFrameDisposed = onFrameDisposed)
        } else {
            null
        }
    return if (gifSource != null) {
        gifSource
    } else {
        val codecSource =
            if (bytes.isNotEmpty()) {
                WasmAnimatedCodecFrameSource.fromBytes(bytes, onFrameDisposed)
            } else {
                null
            }
        if (codecSource != null && codecSource.frameCount > 1) {
            codecSource
        } else {
            codecSource?.dispose()
            null
        }
    }
}

private fun hasGifHeader(bytes: ByteArray): Boolean =
    matchesPrefix(bytes, GIF87A_HEADER) || matchesPrefix(bytes, GIF89A_HEADER)

private fun matchesPrefix(bytes: ByteArray, prefix: ByteArray): Boolean =
    bytes.size >= prefix.size && prefix.indices.all { index -> bytes[index] == prefix[index] }
