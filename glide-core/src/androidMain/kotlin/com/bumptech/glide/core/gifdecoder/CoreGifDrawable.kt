package com.bumptech.glide.core.gifdecoder

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * Pure-Kotlin [Drawable] + [Animatable] driving multi-frame GIF playback via [CoreGifDecoder]
 * across all Android API levels (23+) and Robolectric graphics modes (`LEGACY` and `NATIVE`).
 */
@Suppress("TooManyFunctions")
internal class CoreGifDrawable
private constructor(
    private val gifState: GifState,
    @Volatile private var decoder: CoreGifDecoder?,
) : Drawable(), Animatable {
    internal constructor(
        decoded: DecodedGifFirstFrame,
        firstFrameBitmap: Bitmap,
    ) : this(
        gifState =
            GifState(
                bytes = decoded.bytes,
                sampleSize = decoded.sampleSize,
                frameCount = decoded.header.frameCount,
                firstFrame = firstFrameBitmap,
                width = firstFrameBitmap.width,
                height = firstFrameBitmap.height,
            ),
        decoder = decoded.decoder,
    ) {
        if (gifState.frameCount <= 1) {
            decoder?.clear()
            decoder = null
        }
    }

    private val paint: Paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var currentBitmap: Bitmap = gifState.firstFrame
    @Volatile private var isRunningState: Boolean = false
    @Volatile private var isRecycled: Boolean = false
    private var completedLoops: Int = 0
    private val frameTickRunnable = Runnable { onFrameTick() }

    internal val gifBytes: ByteArray
        get() = gifState.bytes

    internal val gifSampleSize: Int
        get() = gifState.sampleSize

    internal val firstFrame: Bitmap
        get() = gifState.firstFrame

    internal val frameCount: Int
        get() = gifState.frameCount

    internal val isAnimated: Boolean
        get() = gifState.frameCount > 1

    internal val currentFrameIndex: Int
        get() = decoder?.currentFrameIndex ?: 0

    override fun getIntrinsicWidth(): Int = gifState.width

    override fun getIntrinsicHeight(): Int = gifState.height

    override fun getConstantState(): ConstantState = gifState

    override fun isRunning(): Boolean = isRunningState

    override fun start() {
        val activeDecoder = startLocked()
        if (!isRecycled) {
            invalidateSelf()
            if (activeDecoder != null) {
                scheduleNextTick(activeDecoder)
            }
        }
    }

    @Synchronized
    private fun startLocked(): CoreGifDecoder? {
        var startedDecoder: CoreGifDecoder? = null
        if (!isRecycled && gifState.frameCount > 1 && !isRunningState) {
            val activeDecoder =
                decoder
                    ?: CoreGifDecodeSupport.createDecoderAtFirstFrame(
                            gifState.bytes,
                            gifState.sampleSize,
                        )
                        .also { decoder = it }
            if (activeDecoder != null) {
                completedLoops = 0
                isRunningState = true
                if (activeDecoder.currentFrameIndex >= gifState.frameCount - 1) {
                    activeDecoder.resetFrameIndex()
                    activeDecoder.advance()
                    activeDecoder.getNextFrame()
                    swapBitmapLocked(gifState.firstFrame)
                }
                startedDecoder = activeDecoder
            }
        }
        return startedDecoder
    }

    override fun stop() {
        isRunningState = false
        unscheduleSelf(frameTickRunnable)
        mainHandler.removeCallbacksAndMessages(this)
    }

    @Synchronized
    override fun draw(canvas: Canvas) {
        val bitmapToDraw =
            when {
                isRecycled -> null
                !currentBitmap.isRecycled -> currentBitmap
                !gifState.firstFrame.isRecycled -> gifState.firstFrame
                else -> null
            }
        if (bitmapToDraw != null) {
            canvas.drawBitmap(bitmapToDraw, null, bounds, paint)
        }
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    override fun setFilterBitmap(filter: Boolean) {
        paint.isFilterBitmap = filter
        invalidateSelf()
    }

    override fun isFilterBitmap(): Boolean = paint.isFilterBitmap

    @Deprecated("Deprecated in Java") override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    internal fun recycle() {
        if (recycleLocked()) {
            stop()
        }
    }

    @Synchronized
    private fun recycleLocked(): Boolean {
        if (isRecycled) {
            return false
        }
        isRecycled = true
        isRunningState = false
        decoder?.clear()
        decoder = null
        swapBitmapLocked(gifState.firstFrame)
        gifState.accessFirstFrame(recycle = true)
        return true
    }

    private fun swapBitmapLocked(nextBitmap: Bitmap) {
        val previous = currentBitmap
        currentBitmap = nextBitmap
        if (previous !== gifState.firstFrame && !previous.isRecycled) {
            previous.recycle()
        }
    }

    private fun scheduleNextTick(activeDecoder: CoreGifDecoder) {
        if (!isRunningState || isRecycled) {
            return
        }
        val delayMs = maxOf(MIN_FRAME_DELAY_MS, activeDecoder.getNextDelay().toLong())
        val triggerAt = SystemClock.uptimeMillis() + delayMs
        if (callback != null) {
            scheduleSelf(frameTickRunnable, triggerAt)
        } else {
            mainHandler.postAtTime(frameTickRunnable, this, triggerAt)
        }
        if (!isRunningState || isRecycled) {
            stop()
        }
    }

    private fun onFrameTick() {
        val activeDecoder = advanceFrameLocked()
        if (activeDecoder != null && !isRecycled) {
            invalidateSelf()
            scheduleNextTick(activeDecoder)
        }
    }

    @Synchronized
    private fun advanceFrameLocked(): CoreGifDecoder? {
        var nextDecoder: CoreGifDecoder? = null
        val activeDecoder = if (isRunningState && !isRecycled) decoder else null
        if (activeDecoder == null || hasFinishedLoopsLocked(activeDecoder)) {
            isRunningState = false
        } else {
            activeDecoder.advance()
            val nextFrame = activeDecoder.getNextFrame()
            if (
                nextFrame == null || !CoreGifDecodeSupport.isUsableFrameStatus(activeDecoder.status)
            ) {
                isRunningState = false
            } else {
                swapBitmapLocked(AndroidGifBitmapBridge.toBitmap(nextFrame))
                nextDecoder = activeDecoder
            }
        }
        return nextDecoder
    }

    private fun hasFinishedLoopsLocked(activeDecoder: CoreGifDecoder): Boolean {
        if (activeDecoder.currentFrameIndex != gifState.frameCount - 1) {
            return false
        }
        completedLoops++
        val totalIterations = activeDecoder.getTotalIterationCount()
        return totalIterations > 0 && completedLoops >= totalIterations
    }

    private class GifState(
        val bytes: ByteArray,
        val sampleSize: Int,
        val frameCount: Int,
        val firstFrame: Bitmap,
        val width: Int,
        val height: Int,
    ) : ConstantState() {
        @Synchronized
        fun accessFirstFrame(recycle: Boolean): Bitmap? =
            when {
                firstFrame.isRecycled -> null
                recycle -> {
                    firstFrame.recycle()
                    null
                }
                else -> firstFrame.copy(Bitmap.Config.ARGB_8888, false)
            }

        override fun newDrawable(): Drawable {
            val copiedFirst = accessFirstFrame(recycle = false)
            if (copiedFirst != null) {
                return CoreGifDrawable(
                    gifState =
                        GifState(
                            bytes = bytes,
                            sampleSize = sampleSize,
                            frameCount = frameCount,
                            firstFrame = copiedFirst,
                            width = width,
                            height = height,
                        ),
                    decoder = null,
                )
            }
            val decoded = CoreGifDecodeSupport.decodeFirstFrame(bytes, sampleSize)
            val fallbackBitmap =
                if (decoded != null) {
                    AndroidGifBitmapBridge.toBitmap(decoded.firstFrame)
                } else {
                    Bitmap.createBitmap(maxOf(1, width), maxOf(1, height), Bitmap.Config.ARGB_8888)
                }
            return CoreGifDrawable(
                gifState =
                    GifState(
                        bytes = bytes,
                        sampleSize = sampleSize,
                        frameCount =
                            decoded?.header?.frameCount?.coerceAtLeast(frameCount) ?: frameCount,
                        firstFrame = fallbackBitmap,
                        width = fallbackBitmap.width,
                        height = fallbackBitmap.height,
                    ),
                decoder = decoded?.decoder,
            )
        }

        override fun newDrawable(res: Resources?): Drawable = newDrawable()

        override fun getChangingConfigurations(): Int = 0
    }

    private companion object {
        private const val MIN_FRAME_DELAY_MS = 16L
        private val mainHandler: Handler = Handler(Looper.getMainLooper())
    }
}
