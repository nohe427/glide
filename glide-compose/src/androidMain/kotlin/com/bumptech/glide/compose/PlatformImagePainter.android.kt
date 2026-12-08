package com.bumptech.glide.compose

import android.graphics.Bitmap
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
        is AndroidPlatformImage.DrawableImage -> {
            val resolvedDrawable =
                if (drawable is Animatable && drawable.callback != null) {
                    drawable.constantState?.newDrawable() ?: drawable
                } else {
                    drawable
                }
            resolvedDrawable.toAndroidPainter(width, height, filterQuality)
        }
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
internal class AndroidDrawablePainter(
    internal val drawable: Drawable,
    internal val filterQuality: FilterQuality = DrawScope.DefaultFilterQuality,
) : Painter(), RememberObserver, GlideAnimatablePainter {
    private var drawInvalidateTick by mutableIntStateOf(0)
    private var drawableIntrinsicSize by mutableStateOf(drawable.composeIntrinsicSize)
    private var mainHandler: Handler? = null

    private fun ensureMainHandler(): Handler =
        mainHandler ?: Handler(Looper.getMainLooper()).also { mainHandler = it }

    private val callback: Drawable.Callback =
        object : Drawable.Callback {
            override fun invalidateDrawable(d: Drawable) {
                drawInvalidateTick++
                drawableIntrinsicSize = drawable.composeIntrinsicSize
            }

            override fun scheduleDrawable(d: Drawable, what: Runnable, time: Long) {
                ensureMainHandler().postAtTime(what, drawable, time)
            }

            override fun unscheduleDrawable(d: Drawable, what: Runnable) {
                mainHandler?.removeCallbacks(what, drawable)
            }
        }

    init {
        drawable.setFilterBitmap(filterQuality != FilterQuality.None)
        if (drawable.intrinsicWidth >= 0 && drawable.intrinsicHeight >= 0) {
            drawable.setBounds(0, 0, drawable.intrinsicWidth, drawable.intrinsicHeight)
        }
    }

    override val intrinsicSize: Size
        get() = drawableIntrinsicSize

    override val isAnimationRunning: Boolean
        get() = (drawable as? Animatable)?.isRunning == true

    override fun startAnimation() {
        val animatable = drawable as? Animatable ?: return
        if (!drawable.isUninitializedAnimatedImageDrawable()) {
            animatable.start()
        }
    }

    override fun stopAnimation() {
        val animatable = drawable as? Animatable ?: return
        if (!drawable.isUninitializedAnimatedImageDrawable()) {
            animatable.stop()
        }
    }

    override fun onRemembered() {
        drawable.callback = callback
        drawable.setVisible(true, true)
        startAnimation()
    }

    override fun onAbandoned() = onForgotten()

    override fun onForgotten() {
        stopAnimation()
        drawable.setVisible(false, false)
        drawable.callback = null
        mainHandler?.removeCallbacksAndMessages(drawable)
    }

    override fun applyAlpha(alpha: Float): Boolean {
        drawable.alpha =
            if (alpha.isFinite()) {
                (alpha * MAX_ALPHA).roundToInt().coerceIn(0, MAX_ALPHA)
            } else {
                MAX_ALPHA
            }
        return true
    }

    override fun applyColorFilter(colorFilter: ColorFilter?): Boolean {
        drawable.colorFilter = colorFilter?.asAndroidColorFilter()
        return true
    }

    override fun applyLayoutDirection(layoutDirection: LayoutDirection): Boolean =
        drawable.setLayoutDirection(
            if (layoutDirection == LayoutDirection.Rtl) {
                View.LAYOUT_DIRECTION_RTL
            } else {
                View.LAYOUT_DIRECTION_LTR
            }
        )

    internal fun drawForTest(scope: DrawScope) {
        with(scope) { onDraw() }
    }

    override fun DrawScope.onDraw() {
        drawIntoCanvas { canvas ->
            // Read tick state so Compose redraws whenever invalidateDrawable() fires.
            drawInvalidateTick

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
