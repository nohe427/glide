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
private constructor(private val gifState: GifState, private var decoder: CoreGifDecoder?) :
    Drawable(), Animatable {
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
    )

    private val paint: Paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var currentBitmap: Bitmap = gifState.firstFrame
    private var isRunningState: Boolean = false
    private var isRecycled: Boolean = false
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
        if (!isRecycled) {
            invalidateSelf()
            if (gifState.frameCount > 1 && !isRunningState) {
                completedLoops = 0
                isRunningState = true
                val activeDecoder = ensureDecoder()
                if (activeDecoder != null) {
                    scheduleNextTick(activeDecoder)
                } else {
                    isRunningState = false
                }
            }
        }
    }

    override fun stop() {
        isRunningState = false
        unscheduleSelf(frameTickRunnable)
        mainHandler.removeCallbacksAndMessages(this)
    }

    override fun draw(canvas: Canvas) {
        if (isRecycled) {
            return
        }
        val bitmapToDraw =
            when {
                !currentBitmap.isRecycled -> currentBitmap
                !gifState.firstFrame.isRecycled -> gifState.firstFrame
                else -> return
            }
        canvas.drawBitmap(bitmapToDraw, null, bounds, paint)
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
        if (isRecycled) {
            return
        }
        isRecycled = true
        stop()
        decoder?.clear()
        decoder = null
        if (currentBitmap !== gifState.firstFrame && !currentBitmap.isRecycled) {
            currentBitmap.recycle()
        }
        if (!gifState.firstFrame.isRecycled) {
            gifState.firstFrame.recycle()
        }
    }

    private fun ensureDecoder(): CoreGifDecoder? {
        decoder?.let { existing ->
            return existing
        }
        val created =
            CoreGifDecodeSupport.createDecoderAtFirstFrame(gifState.bytes, gifState.sampleSize)
        decoder = created
        return created
    }

    private fun scheduleNextTick(activeDecoder: CoreGifDecoder) {
        val delayMs = maxOf(MIN_FRAME_DELAY_MS, activeDecoder.getNextDelay().toLong())
        val triggerAt = SystemClock.uptimeMillis() + delayMs
        if (callback != null) {
            scheduleSelf(frameTickRunnable, triggerAt)
        } else {
            mainHandler.postAtTime(frameTickRunnable, this, triggerAt)
        }
    }

    private fun onFrameTick() {
        val activeDecoder = if (isRunningState && !isRecycled) ensureDecoder() else null
        if (activeDecoder == null || hasFinishedLoops(activeDecoder)) {
            isRunningState = false
            return
        }
        activeDecoder.advance()
        val nextFrame = activeDecoder.getNextFrame()
        if (nextFrame != null && activeDecoder.status == CoreGifDecoder.STATUS_OK) {
            val newBitmap = AndroidGifBitmapBridge.toBitmap(nextFrame)
            val previous = currentBitmap
            currentBitmap = newBitmap
            if (previous !== gifState.firstFrame && !previous.isRecycled) {
                previous.recycle()
            }
            invalidateSelf()
            scheduleNextTick(activeDecoder)
        } else {
            isRunningState = false
        }
    }

    private fun hasFinishedLoops(activeDecoder: CoreGifDecoder): Boolean {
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
        override fun newDrawable(): Drawable {
            val copiedFirst =
                if (!firstFrame.isRecycled) {
                    firstFrame.copy(Bitmap.Config.ARGB_8888, false)
                } else {
                    null
                }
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
            val freshDecoder = CoreGifDecodeSupport.createDecoderAtFirstFrame(bytes, sampleSize)
            val freshFrame = freshDecoder?.getNextFrame()
            val fallbackBitmap =
                if (freshFrame != null) {
                    AndroidGifBitmapBridge.toBitmap(freshFrame)
                } else {
                    freshDecoder?.clear()
                    Bitmap.createBitmap(maxOf(1, width), maxOf(1, height), Bitmap.Config.ARGB_8888)
                }
            return CoreGifDrawable(
                gifState =
                    GifState(
                        bytes = bytes,
                        sampleSize = sampleSize,
                        frameCount =
                            freshDecoder?.frameCount?.coerceAtLeast(frameCount) ?: frameCount,
                        firstFrame = fallbackBitmap,
                        width = fallbackBitmap.width,
                        height = fallbackBitmap.height,
                    ),
                decoder = if (freshFrame != null) freshDecoder else null,
            )
        }

        override fun newDrawable(res: Resources?): Drawable = newDrawable()

        override fun getChangingConfigurations(): Int = 0
    }

    private companion object {
        private const val MIN_FRAME_DELAY_MS = 16L
        private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }
    }
}
