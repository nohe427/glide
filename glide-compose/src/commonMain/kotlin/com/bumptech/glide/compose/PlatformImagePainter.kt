package com.bumptech.glide.compose

import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.DefaultAlpha
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.gifdecoder.GifFrameBuffer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Optional playback control interface implemented by animated [Painter]s so [GlidePainter] can
 * pause and resume animations in response to [GlideLifecycleState] changes without platform imports
 * in `commonMain`.
 *
 * @sample com.bumptech.glide.compose.samples.animatedFramesPainterSample
 */
public interface GlideAnimatablePainter {
    /** Starts or resumes animation playback. */
    public fun startAnimation()

    /** Pauses or stops animation playback. */
    public fun stopAnimation()

    /** Returns `true` if animation playback is currently active. */
    public val isAnimationRunning: Boolean
}

/**
 * Single frame entry for [AnimatedFramesPainter], pairing a [painter] with its display
 * [durationMillis].
 *
 * @sample com.bumptech.glide.compose.samples.animatedFramesPainterSample
 */
@Stable
public data class AnimatedImageFrame(
    /** The [Painter] rendered for this animation frame. */
    public val painter: Painter,
    /** How long this frame should remain visible in milliseconds. */
    public val durationMillis: Long,
) {
    init {
        require(durationMillis >= 0L) {
            "Frame durationMillis must be non-negative, got $durationMillis"
        }
    }
}

/**
 * Pure multiplatform tick-driven animated [Painter] that cycles through [frames] on [scope],
 * supporting [RememberObserver] cleanup and [GlideAnimatablePainter] pause/resume control.
 *
 * @sample com.bumptech.glide.compose.samples.animatedFramesPainterSample
 */
@Stable
public class AnimatedFramesPainter(
    private val frames: List<AnimatedImageFrame>,
    private val scope: CoroutineScope,
    private val loopCount: Int = LOOP_FOREVER,
) : Painter(), RememberObserver, GlideAnimatablePainter {
    private var frameIndex by mutableIntStateOf(0)
    private var alpha by mutableFloatStateOf(DefaultAlpha)
    private var colorFilter by mutableStateOf<ColorFilter?>(null)
    private var animationJob: Job? = null
    private var running: Boolean by mutableStateOf(false)

    override val isAnimationRunning: Boolean
        get() = running

    /** Zero-based index of the currently active frame in [frames]. */
    public val currentFrameIndex: Int
        get() = frameIndex

    override val intrinsicSize: Size
        get() = frames.getOrNull(frameIndex)?.painter?.intrinsicSize ?: Size.Unspecified

    override fun DrawScope.onDraw() {
        val current = frames.getOrNull(frameIndex)?.painter ?: return
        with(current) { draw(size, alpha, colorFilter) }
    }

    override fun applyAlpha(alpha: Float): Boolean {
        this.alpha = alpha
        return true
    }

    override fun applyColorFilter(colorFilter: ColorFilter?): Boolean {
        this.colorFilter = colorFilter
        return true
    }

    override fun onRemembered() {
        startAnimation()
    }

    override fun onForgotten() {
        stopAnimation()
    }

    override fun onAbandoned() {
        stopAnimation()
    }

    override fun startAnimation() {
        if (frames.size <= 1 || running) {
            return
        }
        running = true
        animationJob =
            scope.launch {
                var completedLoops = 0
                while (isActive && running) {
                    val delayMs =
                        frames[frameIndex].durationMillis.coerceAtLeast(MIN_FRAME_DELAY_MS)
                    delay(delayMs)
                    if (running) {
                        val nextIndex = frameIndex + 1
                        if (nextIndex >= frames.size) {
                            completedLoops++
                            if (loopCount != LOOP_FOREVER && completedLoops >= loopCount) {
                                running = false
                            } else {
                                frameIndex = 0
                            }
                        } else {
                            frameIndex = nextIndex
                        }
                    }
                }
            }
    }

    override fun stopAnimation() {
        running = false
        animationJob?.cancel()
        animationJob = null
    }

    public companion object {
        /** Loop count indicating infinite animation playback. */
        public const val LOOP_FOREVER: Int = -1

        private const val MIN_FRAME_DELAY_MS = 16L
    }
}

/**
 * Converts this platform-decoded [PlatformImage] into a Compose [Painter] using
 * [DrawScope.DefaultFilterQuality]:
 * - On Android: converts `AndroidPlatformImage.BitmapImage` to `BitmapPainter` and
 *   `AndroidPlatformImage.DrawableImage` to `ColorPainter`, `BitmapPainter`, or an internal
 *   `Drawable`-backed [Painter] supporting `Animatable` lifecycle control.
 * - On JVM: converts `JvmPlatformImage` (`BufferedImage`) to `BitmapPainter`.
 * - On Apple (iOS/macOS): converts `ApplePlatformImage` (`CGImageRef`) to `BitmapPainter`.
 * - On WasmJs: converts `WasmPlatformImage` (pixel buffer or `ImageBitmap`) to a [Painter].
 *
 * **Resource ownership:** `toPainter()` bridges a `:glide-core` [PlatformImage] into Compose
 * rendering without taking ownership away from `:glide-core`'s memory caches or active resources.
 * Returned painters must never dispose or recycle `:glide-core`-cached backing buffers inside
 * `RememberObserver.onForgotten()` or `onAbandoned()`.
 *
 * @sample com.bumptech.glide.compose.samples.platformImageToPainterSample
 */
public fun PlatformImage.toPainter(): Painter = platformToPainter(DrawScope.DefaultFilterQuality)

/**
 * Converts this platform-decoded [PlatformImage] into a Compose [Painter] using the specified
 * [filterQuality] for bitmap sampling.
 *
 * **Resource ownership:** `toPainter(...)` bridges a `:glide-core` [PlatformImage] into Compose
 * rendering without taking ownership away from `:glide-core`'s memory caches or active resources.
 * Returned painters must never dispose or recycle `:glide-core`-cached backing buffers inside
 * `RememberObserver.onForgotten()` or `onAbandoned()`.
 *
 * @sample com.bumptech.glide.compose.samples.platformImageToPainterSample
 */
public fun PlatformImage.toPainter(filterQuality: FilterQuality): Painter =
    platformToPainter(filterQuality)

internal expect fun PlatformImage.platformToPainter(filterQuality: FilterQuality): Painter

internal expect fun gifFrameBufferToImageBitmap(frame: GifFrameBuffer): ImageBitmap?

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

internal class EmptyPlatformImagePainter(width: Int, height: Int) : Painter() {
    override val intrinsicSize: Size =
        if (width > 0 && height > 0) {
            Size(width.toFloat(), height.toFloat())
        } else {
            Size.Unspecified
        }

    override fun DrawScope.onDraw() = Unit
}
