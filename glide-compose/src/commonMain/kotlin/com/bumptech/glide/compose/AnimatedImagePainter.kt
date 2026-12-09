@file:Suppress("TooManyFunctions")

package com.bumptech.glide.compose

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.neverEqualPolicy
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.MutableSnapshot
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.DefaultAlpha
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.InfiniteAnimationPolicy
import androidx.compose.ui.unit.IntSize
import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.gifdecoder.CoreGifHeaderParser
import com.bumptech.glide.core.gifdecoder.GifFrameBuffer
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import kotlin.concurrent.Volatile
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Abstraction supplying decoded frames, frame delays, and Netscape loop counts to
 * [AnimatedImagePainter] across all KMP targets without platform dependencies.
 *
 * @sample com.bumptech.glide.compose.samples.animatedImagePainterSample
 */
public interface AnimatedImageFrameSource {
    /** Intrinsic width of the animation canvas in pixels. */
    public val intrinsicWidth: Int

    /** Intrinsic height of the animation canvas in pixels. */
    public val intrinsicHeight: Int

    /** Total number of frames in the animation sequence. */
    public val frameCount: Int

    /**
     * Total number of times the animation sequence should play (`0` for
     * [CoreGifDecoder.TOTAL_ITERATION_COUNT_FOREVER], or a positive finite iteration count).
     */
    public val totalIterationCount: Int

    /** Zero-based index of the active frame, or `-1` before the first [advance]. */
    public val currentFrameIndex: Int

    /** Advances the frame pointer to the next frame, wrapping back to frame `0`. */
    public fun advance()

    /** Display duration of the current frame in milliseconds. */
    public fun nextDelayMillis(): Long

    /** Decodes the current frame into a Compose [ImageBitmap], or returns `null` if unavailable. */
    public fun decodeCurrentFrameBitmap(): ImageBitmap?

    /** Resets the frame cursor back to before frame `0`. */
    public fun reset()

    /** Releases source-owned scratch buffers and decoder state. Must be idempotent. */
    public fun dispose()
}

/**
 * [AnimatedImageFrameSource] backed by `:glide-core`'s pure multiplatform [CoreGifDecoder],
 * preserving GIF disposal modes (`DISPOSAL_NONE`, `DISPOSAL_BACKGROUND`, `DISPOSAL_PREVIOUS`) and
 * Netscape loop iteration semantics.
 *
 * @sample com.bumptech.glide.compose.samples.animatedImagePainterSample
 */
public class CoreGifFrameSource
internal constructor(
    private val decoder: CoreGifDecoder,
    private val ownsDecoder: Boolean,
    private val frameToImageBitmap: ((GifFrameBuffer) -> ImageBitmap?)?,
    resolvedWidth: Int = decoder.width,
    resolvedHeight: Int = decoder.height,
) : AnimatedImageFrameSource {
    /** Creates a [CoreGifFrameSource] wrapping [decoder]. */
    public constructor(
        decoder: CoreGifDecoder,
        ownsDecoder: Boolean = true,
    ) : this(decoder = decoder, ownsDecoder = ownsDecoder, frameToImageBitmap = null)

    private val cachedWidth: Int = resolvedWidth.coerceAtLeast(0)
    private val cachedHeight: Int = resolvedHeight.coerceAtLeast(0)
    private val cachedFrameCount: Int = decoder.frameCount.coerceAtLeast(0)
    private val cachedTotalIterationCount: Int = decoder.getTotalIterationCount()
    private var disposed: Boolean = false
    private var lastDecodedBuffer: GifFrameBuffer? = null

    override val intrinsicWidth: Int
        get() = lastDecodedBuffer?.width ?: cachedWidth

    override val intrinsicHeight: Int
        get() = lastDecodedBuffer?.height ?: cachedHeight

    override val frameCount: Int
        get() = cachedFrameCount

    override val totalIterationCount: Int
        get() = cachedTotalIterationCount

    override val currentFrameIndex: Int
        get() = if (disposed) -1 else decoder.currentFrameIndex

    override fun advance() {
        if (!disposed) {
            decoder.advance()
        }
    }

    override fun nextDelayMillis(): Long =
        if (disposed) 0L else decoder.getNextDelay().toLong().coerceAtLeast(0L)

    override fun decodeCurrentFrameBitmap(): ImageBitmap? {
        val buffer = decodeCurrentFrameBuffer() ?: return null
        return frameToImageBitmap?.invoke(buffer) ?: gifFrameBufferToImageBitmap(buffer)
    }

    internal fun decodeCurrentFrameBuffer(): GifFrameBuffer? {
        if (disposed) {
            return null
        }
        val frame = decoder.getNextFrame()
        lastDecodedBuffer = frame
        return frame
    }

    override fun reset() {
        if (!disposed) {
            decoder.resetFrameIndex()
            lastDecodedBuffer = null
        }
    }

    override fun dispose() {
        if (disposed) {
            return
        }
        disposed = true
        lastDecodedBuffer = null
        if (ownsDecoder) {
            decoder.clear()
        }
    }

    public companion object {
        /**
         * Parses [gifBytes] with [CoreGifHeaderParser] and returns a [CoreGifFrameSource] backed by
         * [CoreGifDecoder], or `null` if [gifBytes] is not a valid GIF with at least one frame.
         *
         * @sample com.bumptech.glide.compose.samples.animatedImagePainterSample
         */
        public fun fromBytes(
            gifBytes: ByteArray,
            sampleSize: Int = 1,
            arrayPool: CoreLruArrayPool = CoreLruArrayPool(),
        ): CoreGifFrameSource? =
            fromBytesInternal(
                gifBytes = gifBytes,
                sampleSize = sampleSize,
                arrayPool = arrayPool,
                frameToImageBitmap = null,
            )

        internal fun fromBytesInternal(
            gifBytes: ByteArray,
            sampleSize: Int = 1,
            arrayPool: CoreLruArrayPool = CoreLruArrayPool(),
            frameToImageBitmap: ((GifFrameBuffer) -> ImageBitmap?)? = null,
        ): CoreGifFrameSource? {
            val header =
                if (gifBytes.isNotEmpty() && sampleSize > 0) {
                    CoreGifHeaderParser().setData(gifBytes).parseHeader()
                } else {
                    null
                }
            return if (
                header == null ||
                    header.status != CoreGifDecoder.STATUS_OK ||
                    header.frameCount <= 0
            ) {
                null
            } else {
                val normalizedSampleSize = sampleSize.takeHighestOneBit().coerceAtLeast(1)
                val decoder = CoreGifDecoder(header, gifBytes, normalizedSampleSize, arrayPool)
                CoreGifFrameSource(
                    decoder = decoder,
                    ownsDecoder = true,
                    frameToImageBitmap = frameToImageBitmap,
                    resolvedWidth = header.width.coerceAtLeast(0) / normalizedSampleSize,
                    resolvedHeight = header.height.coerceAtLeast(0) / normalizedSampleSize,
                )
            }
        }
    }
}

internal fun interface AnimatedFrameDrawer {
    fun DrawScope.drawFrame(
        image: ImageBitmap,
        dstSize: IntSize,
        alpha: Float,
        colorFilter: ColorFilter?,
        filterQuality: FilterQuality,
    )
}

internal object DefaultAnimatedFrameDrawer : AnimatedFrameDrawer {
    override fun DrawScope.drawFrame(
        image: ImageBitmap,
        dstSize: IntSize,
        alpha: Float,
        colorFilter: ColorFilter?,
        filterQuality: FilterQuality,
    ) {
        drawImage(
            image = image,
            dstSize = dstSize,
            alpha = alpha,
            colorFilter = colorFilter,
            filterQuality = filterQuality,
        )
    }
}

/**
 * Pure multiplatform Compose [Painter] and [RememberObserver] rendering an
 * [AnimatedImageFrameSource] driven by Compose's [withFrameNanos] monotonic frame clock.
 * - Updates draw-phase snapshot state ONLY inside [DrawScope.onDraw] so advancing frames triggers
 *   zero parent recompositions.
 * - Uses a single-frame static fast path when `frameSource.frameCount <= 1` without launching a
 *   frame-clock coroutine.
 * - Enforces finite Netscape loop termination (invoking [onAnimationEnd] once on completion) as
 *   well as [GlideLifecycleState] pause/resume (including remembered-while-stopped).
 * - Deterministically cancels active jobs and disposes painter-owned buffers via
 *   [AnimatedImageFrameSource.dispose] on [onForgotten] and [onAbandoned] without touching shared
 *   `:glide-core` cache resources.
 *
 * @sample com.bumptech.glide.compose.samples.animatedImagePainterSample
 */
@Stable
@Suppress("LongParameterList")
public class AnimatedImagePainter
internal constructor(
    private val frameSource: AnimatedImageFrameSource,
    private val scope: CoroutineScope,
    private val lifecycleState: GlideLifecycleState?,
    private val filterQuality: FilterQuality,
    private val onAnimationEnd: (() -> Unit)?,
    private val frameDrawer: AnimatedFrameDrawer,
    private val snapshotCommitRunner: (() -> Unit) -> Unit,
) : Painter(), RememberObserver, GlideAnimatablePainter {
    internal constructor(
        frameSource: AnimatedImageFrameSource,
        scope: CoroutineScope,
        lifecycleState: GlideLifecycleState?,
        filterQuality: FilterQuality,
        onAnimationEnd: (() -> Unit)?,
        frameDrawer: AnimatedFrameDrawer,
    ) : this(
        frameSource = frameSource,
        scope = scope,
        lifecycleState = lifecycleState,
        filterQuality = filterQuality,
        onAnimationEnd = onAnimationEnd,
        frameDrawer = frameDrawer,
        snapshotCommitRunner = DEFAULT_SNAPSHOT_COMMIT_RUNNER,
    )

    /** Creates an [AnimatedImagePainter] driven by [frameSource] and [scope]. */
    public constructor(
        frameSource: AnimatedImageFrameSource,
        scope: CoroutineScope,
        lifecycleState: GlideLifecycleState? = null,
        filterQuality: FilterQuality = DrawScope.DefaultFilterQuality,
        onAnimationEnd: (() -> Unit)? = null,
    ) : this(
        frameSource = frameSource,
        scope = scope,
        lifecycleState = lifecycleState,
        filterQuality = filterQuality,
        onAnimationEnd = onAnimationEnd,
        frameDrawer = DefaultAnimatedFrameDrawer,
        snapshotCommitRunner = DEFAULT_SNAPSHOT_COMMIT_RUNNER,
    )

    private val stateLock = ReentrantLock()
    private val commitWithMutableSnapshot: Boolean =
        scope.coroutineContext[MonotonicFrameClock] is PacingMonotonicFrameClock
    private val onAnimationFrameCallback: (Long) -> Unit = { frameTimeNanos ->
        onAnimationFrame(frameTimeNanos)
    }
    private var currentFrameState by mutableStateOf<ImageBitmap?>(null, neverEqualPolicy())
    private var lastDecodedBitmap: ImageBitmap? = null
    private var currentAlpha: Float = DefaultAlpha
    private var currentColorFilter: ColorFilter? = null

    private var animationJob: Job? = null
    private var lifecycleJob: Job? = null
    @Volatile private var running: Boolean = false
    @Volatile private var disposed: Boolean = false
    @Volatile private var completedIterations: Int = 0
    @Volatile private var animationCompleted: Boolean = false
    private var initialFrameLoaded: Boolean = false
    private var observedLifecycleStarted: Boolean = true
    private var lastFrameTimeNanos: Long = UNSET_TIME_NANOS
    private var accumulatedNanos: Long = 0L

    init {
        ensureInitialFrameLocked()
    }

    override val intrinsicSize: Size
        get() {
            val w = frameSource.intrinsicWidth
            val h = frameSource.intrinsicHeight
            return if (w > 0 && h > 0) {
                Size(w.toFloat(), h.toFloat())
            } else {
                Size.Unspecified
            }
        }

    override val isAnimationRunning: Boolean
        get() = running

    /** Zero-based index of the currently active frame, or `-1` if unavailable. */
    public val currentFrameIndex: Int
        get() = if (disposed) -1 else frameSource.currentFrameIndex

    /** Number of full animation passes completed so far. */
    public val completedLoops: Int
        get() = completedIterations

    /** Returns `true` if this painter has been disposed via [onForgotten] or [onAbandoned]. */
    public val isDisposed: Boolean
        get() = disposed

    override fun DrawScope.onDraw() {
        val dstWidth = size.width.toFinitePixelSize()
        val dstHeight = size.height.toFinitePixelSize()
        if (!disposed && dstWidth > 0 && dstHeight > 0) {
            // Read draw-phase state only inside onDraw() so frame advances trigger zero
            // recompositions.
            currentFrameState?.let { bitmap ->
                with(frameDrawer) {
                    drawFrame(
                        image = bitmap,
                        dstSize = IntSize(dstWidth, dstHeight),
                        alpha = currentAlpha,
                        colorFilter = currentColorFilter,
                        filterQuality = filterQuality,
                    )
                }
            }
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

    override fun onRemembered(): Unit = onRemembered(startIfAllowed = true)

    internal fun onRemembered(startIfAllowed: Boolean) {
        val state = lifecycleState
        var jobToStart: Job? = null
        stateLock.lock()
        try {
            if (!disposed) {
                ensureInitialFrameLocked()
                val initialStarted = state?.isAnimationStarted ?: true
                observedLifecycleStarted = initialStarted
                if (state != null && lifecycleJob?.isActive != true) {
                    lifecycleJob =
                        scope.launch {
                            state.isAnimationStartedFlow.collect { handleLifecycleChange(it) }
                        }
                }
                if (startIfAllowed && initialStarted) {
                    jobToStart = startAnimationLocked()
                } else {
                    stopAnimationLocked()
                }
            }
        } finally {
            stateLock.unlock()
        }
        jobToStart?.start()
    }

    private fun handleLifecycleChange(isStarted: Boolean) {
        var jobToStart: Job? = null
        stateLock.lock()
        try {
            if (!disposed && isStarted != observedLifecycleStarted) {
                observedLifecycleStarted = isStarted
                if (isStarted) {
                    jobToStart = startAnimationLocked()
                } else {
                    stopAnimationLocked()
                }
            }
        } finally {
            stateLock.unlock()
        }
        jobToStart?.start()
    }

    override fun onForgotten() {
        disposeInternal()
    }

    override fun onAbandoned() {
        disposeInternal()
    }

    override fun startAnimation() {
        var jobToStart: Job? = null
        stateLock.lock()
        try {
            jobToStart = startAnimationLocked()
        } finally {
            stateLock.unlock()
        }
        jobToStart?.start()
    }

    private fun startAnimationLocked(): Job? {
        var jobToStart: Job? = null
        val lifecycleAllowed = lifecycleState?.isAnimationStarted ?: true
        val canStart = !disposed && !animationCompleted && lifecycleAllowed
        if (canStart && frameSource.frameCount > 1 && !running) {
            ensureInitialFrameLocked()
            running = true
            lastFrameTimeNanos = UNSET_TIME_NANOS
            val job =
                scope.launch(start = CoroutineStart.LAZY) {
                    try {
                        runAnimationLoop()
                    } finally {
                        clearFinishedAnimationJob(coroutineContext[Job])
                    }
                }
            animationJob = job
            jobToStart = job
        }
        return jobToStart
    }

    private fun clearFinishedAnimationJob(job: Job?) {
        stateLock.lock()
        try {
            if (animationJob === job) {
                running = false
                animationJob = null
            }
        } finally {
            stateLock.unlock()
        }
    }

    private fun isActivePlaybackLocked(): Boolean = !disposed && !animationCompleted && running

    private suspend fun awaitNextFrame() {
        withFrameNanos(onAnimationFrameCallback)
    }

    private suspend fun runAnimationLoop() {
        val infinitePolicy =
            if (frameSource.totalIterationCount <= TOTAL_ITERATION_COUNT_FOREVER) {
                coroutineContext[InfiniteAnimationPolicy]
            } else {
                null
            }
        while (coroutineContext.isActive && isActivePlaybackLocked()) {
            if (infinitePolicy != null) {
                infinitePolicy.onInfiniteOperation(::awaitNextFrame)
            } else {
                awaitNextFrame()
            }
        }
    }

    override fun stopAnimation() {
        stateLock.lock()
        try {
            stopAnimationLocked()
        } finally {
            stateLock.unlock()
        }
    }

    private fun stopAnimationLocked() {
        running = false
        lastFrameTimeNanos = UNSET_TIME_NANOS
        animationJob?.cancel()
        animationJob = null
    }

    /**
     * Resets playback to frame `0` and restarts if lifecycle permits (no-op if already disposed).
     */
    public fun restart() {
        var jobToStart: Job? = null
        stateLock.lock()
        try {
            if (!disposed) {
                stopAnimationLocked()
                animationCompleted = false
                initialFrameLoaded = false
                completedIterations = 0
                accumulatedNanos = 0L
                lastDecodedBitmap = null
                frameSource.reset()
                if (!ensureInitialFrameLocked()) {
                    currentFrameState = null
                }
                if (lifecycleState?.isAnimationStarted != false) {
                    jobToStart = startAnimationLocked()
                }
            }
        } finally {
            stateLock.unlock()
        }
        jobToStart?.start()
    }

    private fun ensureInitialFrameLocked(): Boolean {
        if (!disposed && frameSource.frameCount > 0) {
            if (frameSource.currentFrameIndex < 0) {
                frameSource.advance()
            }
            if (!initialFrameLoaded) {
                initialFrameLoaded = true
                val bitmap = frameSource.decodeCurrentFrameBitmap()
                lastDecodedBitmap = bitmap
                currentFrameState = bitmap
                return true
            }
        }
        return false
    }

    private fun onAnimationFrame(frameTimeNanos: Long) {
        var endedCallback: (() -> Unit)? = null
        stateLock.lock()
        try {
            if (isActivePlaybackLocked()) {
                val previousTimeNanos = lastFrameTimeNanos
                lastFrameTimeNanos = frameTimeNanos
                if (previousTimeNanos != UNSET_TIME_NANOS) {
                    accumulatedNanos += (frameTimeNanos - previousTimeNanos).coerceAtLeast(0L)
                    endedCallback = advanceDueFramesLocked()
                }
            }
        } finally {
            stateLock.unlock()
        }
        endedCallback?.invoke()
    }

    private fun advanceDueFramesLocked(): (() -> Unit)? {
        var advanced = false
        var latestBitmap: ImageBitmap? = null
        var endedCallback: (() -> Unit)? = null
        val totalCount = frameSource.frameCount
        val maxIterations = frameSource.totalIterationCount
        var keepStepping = totalCount > 1
        while (keepStepping && isActivePlaybackLocked()) {
            val frameDelayNanos =
                frameSource.nextDelayMillis().coerceAtLeast(MIN_FRAME_DELAY_MS) * NANOS_PER_MILLI
            if (accumulatedNanos < frameDelayNanos) {
                keepStepping = false
            } else {
                accumulatedNanos -= frameDelayNanos
                val isLastFrame = frameSource.currentFrameIndex >= totalCount - 1
                if (isLastFrame && handleCompletedPassLocked(maxIterations)) {
                    endedCallback = onAnimationEnd
                    keepStepping = false
                } else {
                    frameSource.advance()
                    val nextBitmap = frameSource.decodeCurrentFrameBitmap()
                    if (nextBitmap != null) {
                        latestBitmap = nextBitmap
                    }
                    advanced = true
                }
            }
        }
        if (advanced && !disposed) {
            commitAnimationFrameLocked(latestBitmap)
        }
        return endedCallback
    }

    private fun handleCompletedPassLocked(maxIterations: Int): Boolean {
        completedIterations++
        val reachedLimit =
            maxIterations > TOTAL_ITERATION_COUNT_FOREVER && completedIterations >= maxIterations
        if (reachedLimit) {
            animationCompleted = true
            running = false
            accumulatedNanos = 0L
        }
        return reachedLimit
    }

    private fun commitAnimationFrameLocked(nextBitmap: ImageBitmap?) {
        if (commitWithMutableSnapshot && Snapshot.current is MutableSnapshot) {
            snapshotCommitRunner { applyFrameStateLocked(nextBitmap) }
        } else {
            applyFrameStateLocked(nextBitmap)
        }
    }

    private fun applyFrameStateLocked(nextBitmap: ImageBitmap?) {
        if (!disposed) {
            val resolved = nextBitmap ?: lastDecodedBitmap
            lastDecodedBitmap = resolved
            currentFrameState = resolved
        }
    }

    private fun disposeInternal() {
        stateLock.lock()
        try {
            if (!disposed) {
                disposed = true
                running = false
                lastFrameTimeNanos = UNSET_TIME_NANOS
                lifecycleJob?.cancel()
                lifecycleJob = null
                animationJob?.cancel()
                animationJob = null
                lastDecodedBitmap = null
                currentFrameState = null
                frameSource.dispose()
            }
        } finally {
            stateLock.unlock()
        }
    }

    public companion object {
        /**
         * Minimum frame delay floor in milliseconds applied when an animation frame reports `0..10`
         * ms (preventing tight spin loops).
         */
        public const val MIN_FRAME_DELAY_MS: Long = 16L

        /**
         * Iteration count indicating infinite animation playback, matching
         * [CoreGifDecoder.TOTAL_ITERATION_COUNT_FOREVER].
         */
        public const val TOTAL_ITERATION_COUNT_FOREVER: Int =
            CoreGifDecoder.TOTAL_ITERATION_COUNT_FOREVER

        private const val NANOS_PER_MILLI = 1_000_000L
        private const val UNSET_TIME_NANOS = Long.MIN_VALUE
        private val DEFAULT_SNAPSHOT_COMMIT_RUNNER: (() -> Unit) -> Unit = { block ->
            Snapshot.withMutableSnapshot(block)
        }
    }
}
