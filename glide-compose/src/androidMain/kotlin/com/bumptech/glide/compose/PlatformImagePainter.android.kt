package com.bumptech.glide.compose

import android.graphics.Bitmap
import android.graphics.ColorFilter as AndroidColorFilter
import android.graphics.drawable.Animatable
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.LayoutDirection
import com.bumptech.glide.core.AndroidPlatformImage
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.gifdecoder.AndroidGifBitmapBridge
import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.gifdecoder.GifFrameBuffer
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope

private const val MAX_ALPHA = 255

@Suppress("UNUSED_PARAMETER")
internal actual fun PlatformImage.platformToPainter(
    filterQuality: FilterQuality,
    scope: CoroutineScope?,
    lifecycleState: GlideLifecycleState?,
): Painter =
    when (this) {
        is AndroidPlatformImage.BitmapImage ->
            if (bitmap.isRenderableBitmap()) {
                // Pass directly to BitmapPainter (including API 26+ HARDWARE bitmaps) with zero
                // intermediate Bitmap.copy(), getPixels(), or software Canvas draws.
                BitmapPainter(bitmap.asImageBitmap(), filterQuality = filterQuality)
            } else {
                EmptyPlatformImagePainter(width, height)
            }
        is AndroidPlatformImage.DrawableImage ->
            AndroidDrawablePainter.resolvePainterDrawable(drawable)
                .toAndroidPainter(width, height, filterQuality)
        else -> EmptyPlatformImagePainter(width, height)
    }

internal actual fun CoreGifDecoder.toPlatformAnimatedGifFrameSource(
    ownsDecoder: Boolean
): AnimatedImageFrameSource = CoreGifFrameSource(decoder = this, ownsDecoder = ownsDecoder)

internal actual fun gifFrameBufferToImageBitmap(frame: GifFrameBuffer): ImageBitmap? {
    val pixelCount = frame.width.toLong() * frame.height.toLong()
    if (frame.width <= 0 || frame.height <= 0 || frame.pixels.size.toLong() < pixelCount) {
        return null
    }
    return AndroidGifBitmapBridge.toBitmap(frame).asImageBitmap()
}

internal fun CoreGifDecoder.toAnimatedImagePainter(
    scope: CoroutineScope,
    lifecycleState: GlideLifecycleState? = null,
    filterQuality: FilterQuality = DrawScope.DefaultFilterQuality,
    ownsDecoder: Boolean = true,
    onAnimationEnd: (() -> Unit)? = null,
): AnimatedImagePainter =
    AnimatedImagePainter(
        frameSource = CoreGifFrameSource(decoder = this, ownsDecoder = ownsDecoder),
        scope = scope,
        lifecycleState = lifecycleState,
        filterQuality = filterQuality,
        onAnimationEnd = onAnimationEnd,
    )

@Suppress("LongParameterList")
internal fun ByteArray.toGifAnimatedImagePainter(
    scope: CoroutineScope,
    lifecycleState: GlideLifecycleState? = null,
    filterQuality: FilterQuality = DrawScope.DefaultFilterQuality,
    sampleSize: Int = 1,
    arrayPool: CoreLruArrayPool = CoreLruArrayPool(),
    onAnimationEnd: (() -> Unit)? = null,
): AnimatedImagePainter? {
    val frameSource =
        CoreGifFrameSource.fromBytes(
            gifBytes = this,
            sampleSize = sampleSize,
            arrayPool = arrayPool,
        ) ?: return null
    return AnimatedImagePainter(
        frameSource = frameSource,
        scope = scope,
        lifecycleState = lifecycleState,
        filterQuality = filterQuality,
        onAnimationEnd = onAnimationEnd,
    )
}

internal fun Drawable.toAndroidPainter(
    fallbackWidth: Int,
    fallbackHeight: Int,
    filterQuality: FilterQuality = DrawScope.DefaultFilterQuality,
): Painter =
    when (this) {
        is ColorDrawable -> ColorPainter(Color(color))
        is BitmapDrawable -> {
            val bmp = bitmap
            if (bmp != null && bmp.isRenderableBitmap()) {
                // Route BitmapDrawable (including HARDWARE-backed bitmaps) to BitmapPainter rather
                // than AndroidDrawablePainter so Compose draws via ImageBitmap without software
                // Canvas copies.
                BitmapPainter(bmp.asImageBitmap(), filterQuality = filterQuality)
            } else {
                EmptyPlatformImagePainter(fallbackWidth, fallbackHeight)
            }
        }
        else -> AndroidDrawablePainter(mutate(), filterQuality)
    }

internal fun Bitmap.isRenderableBitmap(): Boolean = !isRecycled && width > 0 && height > 0

internal fun Bitmap.isHardwareConfig(): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && config == Bitmap.Config.HARDWARE

/**
 * Internal Android [Painter] rendering any [Drawable] onto a Compose [DrawScope] with zero
 * third-party dependencies, supporting invalidation callbacks, alpha, color filters, layout
 * direction, [FilterQuality] bitmap filtering, and [Animatable] pause/resume via
 * [GlideAnimatablePainter].
 */
@Suppress("TooManyFunctions")
internal class AndroidDrawablePainter(
    internal val drawable: Drawable,
    internal val filterQuality: FilterQuality = DrawScope.DefaultFilterQuality,
) : Painter(), RememberObserver, GlideAnimatablePainter {
    private val state: DrawableAttachmentState = stateFor(drawable)
    private var drawInvalidateTick by mutableIntStateOf(0)
    private var drawableIntrinsicSize by mutableStateOf(drawable.composeIntrinsicSize)
    internal var currentAlpha: Int = state.initialAlpha
    internal var activeAndroidColorFilter: AndroidColorFilter? = state.initialColorFilter
    internal var currentLayoutDirection: Int = state.initialLayoutDirection

    init {
        if (!state.isEmptyAnimatedImage) {
            drawable.setFilterBitmap(filterQuality != FilterQuality.None)
        }
        if (drawable.intrinsicWidth >= 0 && drawable.intrinsicHeight >= 0) {
            drawable.setBounds(0, 0, drawable.intrinsicWidth, drawable.intrinsicHeight)
        }
        state.onPainterInitialized(this)
    }

    override val intrinsicSize: Size
        get() = drawableIntrinsicSize

    override val isAnimationRunning: Boolean
        get() = (drawable as? Animatable)?.isRunning == true && state.isAnimationActive(this)

    override fun startAnimation() = state.setAnimationRequested(this, drawable, running = true)

    override fun stopAnimation() = state.setAnimationRequested(this, drawable, running = false)

    override fun onRemembered() = state.attach(this, drawable)

    override fun onAbandoned() = onForgotten()

    override fun onForgotten() = state.detach(this, drawable)

    internal fun onDrawableInvalidated() {
        drawInvalidateTick++
        drawableIntrinsicSize = drawable.composeIntrinsicSize
    }

    override fun applyAlpha(alpha: Float): Boolean {
        val resolved =
            if (alpha.isFinite()) {
                (alpha * MAX_ALPHA).roundToInt().coerceIn(0, MAX_ALPHA)
            } else {
                MAX_ALPHA
            }
        currentAlpha = resolved
        if (!state.isEmptyAnimatedImage) {
            drawable.alpha = resolved
        }
        return true
    }

    override fun applyColorFilter(colorFilter: ColorFilter?): Boolean {
        val androidFilter = colorFilter?.asAndroidColorFilter()
        activeAndroidColorFilter = androidFilter
        if (!state.isEmptyAnimatedImage) {
            drawable.colorFilter = androidFilter
        }
        return true
    }

    override fun applyLayoutDirection(layoutDirection: LayoutDirection): Boolean {
        val resolved =
            if (layoutDirection == LayoutDirection.Rtl) {
                View.LAYOUT_DIRECTION_RTL
            } else {
                View.LAYOUT_DIRECTION_LTR
            }
        currentLayoutDirection = resolved
        return drawable.setLayoutDirection(resolved)
    }

    internal fun drawForTest(scope: DrawScope) {
        with(scope) { onDraw() }
    }

    override fun DrawScope.onDraw() {
        drawIntoCanvas { canvas ->
            // Read tick state so Compose redraws whenever invalidateDrawable() fires.
            drawInvalidateTick
            state.syncStateForDraw(this@AndroidDrawablePainter, drawable)

            drawable.setBounds(
                0,
                0,
                size.width.toFinitePixelSize(),
                size.height.toFinitePixelSize(),
            )

            canvas.save()
            try {
                drawable.draw(canvas.nativeCanvas)
            } finally {
                canvas.restore()
            }
        }
    }

    internal companion object {
        private val states = WeakHashMap<Drawable, DrawableAttachmentState>()

        @Synchronized
        private fun stateFor(drawable: Drawable): DrawableAttachmentState =
            states.getOrPut(drawable) { DrawableAttachmentState(drawable) }

        @Synchronized
        fun resolvePainterDrawable(drawable: Drawable): Drawable =
            when {
                drawable is ColorDrawable || drawable is BitmapDrawable -> drawable
                drawable is Animatable -> resolveAnimatableDrawable(drawable)
                else -> cloneStatefulDrawable(drawable)
            }

        private fun resolveAnimatableDrawable(drawable: Drawable): Drawable {
            val existing = stateFor(drawable)
            val canUseDirectly = drawable.callback == null && !existing.claimed
            existing.claimed = true
            if (canUseDirectly) {
                return drawable
            }
            val cloned = drawable.constantState?.newDrawable()?.mutate() ?: drawable
            if (cloned !== drawable) {
                if (cloned.alpha != existing.initialAlpha) cloned.alpha = existing.initialAlpha
                if (cloned.colorFilter != existing.initialColorFilter) {
                    cloned.colorFilter = existing.initialColorFilter
                }
                if (cloned.layoutDirection != existing.initialLayoutDirection) {
                    cloned.setLayoutDirection(existing.initialLayoutDirection)
                }
            }
            return cloned
        }

        private fun cloneStatefulDrawable(drawable: Drawable): Drawable {
            val state = drawable.constantState ?: return drawable
            val cloned = state.newDrawable().mutate()
            if (cloned !== drawable) {
                if (drawable.level != 0) cloned.level = drawable.level
                if (drawable.alpha != MAX_ALPHA) cloned.alpha = drawable.alpha
                drawable.colorFilter?.let { cloned.colorFilter = it }
            }
            return cloned
        }
    }
}

private class DrawableAttachmentState(initialDrawable: Drawable) : Drawable.Callback {
    val isEmptyAnimatedImage: Boolean = initialDrawable.isUninitializedAnimatedImageDrawable()
    val initialAlpha: Int = if (isEmptyAnimatedImage) MAX_ALPHA else initialDrawable.alpha
    val initialColorFilter: AndroidColorFilter? =
        if (isEmptyAnimatedImage) null else initialDrawable.colorFilter
    val initialLayoutDirection: Int = initialDrawable.layoutDirection

    var claimed: Boolean = false
    private var everInitialized: Boolean = false
    @Volatile private var lastConfiguredRef: WeakReference<AndroidDrawablePainter>? = null
    @Volatile private var syncingThread: Thread? = null
    private val attachedPainters = linkedSetOf<AndroidDrawablePainter>()
    private val animatingPainters = linkedSetOf<AndroidDrawablePainter>()
    private var mainHandler: Handler? = null

    @Synchronized
    override fun invalidateDrawable(d: Drawable) {
        if (syncingThread === Thread.currentThread()) {
            return
        }
        for (painter in attachedPainters) {
            painter.onDrawableInvalidated()
        }
    }

    @Synchronized
    override fun scheduleDrawable(d: Drawable, what: Runnable, time: Long) {
        val handler = mainHandler ?: Handler(Looper.getMainLooper()).also { mainHandler = it }
        handler.postAtTime(what, d, time)
    }

    @Synchronized
    override fun unscheduleDrawable(d: Drawable, what: Runnable) {
        mainHandler?.removeCallbacks(what, d)
    }

    @Synchronized
    fun onPainterInitialized(painter: AndroidDrawablePainter) {
        claimed = true
        lastConfiguredRef =
            if (!everInitialized) {
                everInitialized = true
                WeakReference(painter)
            } else {
                null
            }
    }

    fun syncStateForDraw(painter: AndroidDrawablePainter, drawable: Drawable) {
        if (lastConfiguredRef?.get() === painter) {
            return
        }
        syncingThread = Thread.currentThread()
        try {
            if (!isEmptyAnimatedImage) {
                drawable.setFilterBitmap(painter.filterQuality != FilterQuality.None)
                drawable.alpha = painter.currentAlpha
                drawable.colorFilter = painter.activeAndroidColorFilter
            }
            drawable.setLayoutDirection(painter.currentLayoutDirection)
        } finally {
            syncingThread = null
        }
        lastConfiguredRef = WeakReference(painter)
    }

    @Synchronized
    fun attach(painter: AndroidDrawablePainter, drawable: Drawable) {
        if (attachedPainters.add(painter) && attachedPainters.size == 1) {
            drawable.callback = this
            drawable.setVisible(true, true)
        }
        if (animatingPainters.add(painter) && animatingPainters.size == 1) {
            setDrawableRunning(drawable, running = true)
        }
    }

    @Synchronized
    fun detach(painter: AndroidDrawablePainter, drawable: Drawable) {
        attachedPainters.remove(painter)
        val wasAnimating = animatingPainters.remove(painter)
        val becomeEmpty = attachedPainters.isEmpty()
        if (animatingPainters.isEmpty() && (wasAnimating || becomeEmpty)) {
            setDrawableRunning(drawable, running = false)
        }
        if (becomeEmpty) {
            drawable.setVisible(false, false)
            drawable.callback = null
            mainHandler?.removeCallbacksAndMessages(drawable)
        }
    }

    @Synchronized
    fun setAnimationRequested(
        painter: AndroidDrawablePainter,
        drawable: Drawable,
        running: Boolean,
    ) {
        val changed =
            when {
                painter !in attachedPainters -> animatingPainters.isEmpty()
                running -> animatingPainters.add(painter) && animatingPainters.size == 1
                else -> animatingPainters.remove(painter) && animatingPainters.isEmpty()
            }
        if (changed) {
            setDrawableRunning(drawable, running)
        }
    }

    @Synchronized
    fun isAnimationActive(painter: AndroidDrawablePainter): Boolean =
        attachedPainters.size <= 1 || painter in animatingPainters

    private fun setDrawableRunning(drawable: Drawable, running: Boolean) {
        val animatable = drawable as? Animatable ?: return
        if (!isEmptyAnimatedImage) {
            if (running) animatable.start() else animatable.stop()
        }
    }
}

private val Drawable.composeIntrinsicSize: Size
    get() =
        if (intrinsicWidth > 0 && intrinsicHeight > 0) {
            Size(width = intrinsicWidth.toFloat(), height = intrinsicHeight.toFloat())
        } else {
            Size.Unspecified
        }

private fun Drawable.isUninitializedAnimatedImageDrawable(): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || this !is AnimatedImageDrawable) {
        return false
    }
    return intrinsicWidth <= 0 || intrinsicHeight <= 0
}
