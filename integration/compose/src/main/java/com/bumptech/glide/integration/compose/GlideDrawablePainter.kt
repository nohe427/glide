package com.bumptech.glide.integration.compose

import android.graphics.drawable.Animatable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asAndroidColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.roundToInt

private const val MAX_ALPHA = 255

/**
 * Internal [Painter] that draws an Android [Drawable] onto a Compose [DrawScope], supporting
 * intrinsic sizing, alpha, color filters, layout direction, [Drawable.Callback] invalidation and
 * scheduling, and [Animatable] lifecycle management.
 */
internal class GlideDrawablePainter(internal val drawable: Drawable) : Painter(), RememberObserver {
    private var drawInvalidateTick by mutableIntStateOf(0)
    private var drawableIntrinsicSize by mutableStateOf(drawable.intrinsicSize)
    private val mainHandlerLazy: Lazy<Handler> = lazy { Handler(Looper.getMainLooper()) }

    private val callback: Drawable.Callback by lazy {
        object : Drawable.Callback {
            override fun invalidateDrawable(d: Drawable) {
                drawInvalidateTick++
                drawableIntrinsicSize = drawable.intrinsicSize
            }

            override fun scheduleDrawable(d: Drawable, what: Runnable, time: Long) {
                mainHandlerLazy.value.postAtTime(what, drawable, time)
            }

            override fun unscheduleDrawable(d: Drawable, what: Runnable) {
                if (mainHandlerLazy.isInitialized()) {
                    mainHandlerLazy.value.removeCallbacks(what, drawable)
                }
            }
        }
    }

    init {
        if (drawable.intrinsicWidth >= 0 && drawable.intrinsicHeight >= 0) {
            drawable.setBounds(0, 0, drawable.intrinsicWidth, drawable.intrinsicHeight)
        }
    }

    override val intrinsicSize: Size
        get() = drawableIntrinsicSize

    override fun onRemembered() {
        drawable.callback = callback
        drawable.setVisible(true, true)
        (drawable as? Animatable)?.start()
    }

    override fun onAbandoned() = onForgotten()

    override fun onForgotten() {
        (drawable as? Animatable)?.stop()
        drawable.setVisible(false, false)
        drawable.callback = null
        if (mainHandlerLazy.isInitialized()) {
            mainHandlerLazy.value.removeCallbacksAndMessages(drawable)
        }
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

    override fun applyLayoutDirection(layoutDirection: LayoutDirection): Boolean {
        val androidLayoutDirection =
            when (layoutDirection) {
                LayoutDirection.Ltr -> View.LAYOUT_DIRECTION_LTR
                LayoutDirection.Rtl -> View.LAYOUT_DIRECTION_RTL
            }
        return drawable.setLayoutDirection(androidLayoutDirection)
    }

    override fun DrawScope.onDraw() {
        drawDrawable()
    }

    internal fun DrawScope.drawDrawable() {
        drawIntoCanvas { canvas ->
            // Observe the tick state so Compose re-draws whenever invalidateDrawable() is called.
            drawInvalidateTick

            val width = if (size.width.isFinite()) size.width.roundToInt().coerceAtLeast(0) else 0
            val height =
                if (size.height.isFinite()) size.height.roundToInt().coerceAtLeast(0) else 0
            drawable.setBounds(0, 0, width, height)

            canvas.save()
            try {
                drawable.draw(canvas.nativeCanvas)
            } finally {
                canvas.restore()
            }
        }
    }
}

@Composable
internal fun rememberGlideDrawablePainter(drawable: Drawable?): Painter =
    remember(drawable) {
        when (drawable) {
            null -> EmptyPainter
            is ColorDrawable -> ColorPainter(Color(drawable.color))
            is BitmapDrawable ->
                drawable.bitmap?.let { BitmapPainter(it.asImageBitmap()) } ?: EmptyPainter
            else -> GlideDrawablePainter(drawable.mutate())
        }
    }

private object EmptyPainter : Painter() {
    override val intrinsicSize: Size
        get() = Size.Unspecified

    override fun DrawScope.onDraw() = Unit
}

private val Drawable.intrinsicSize: Size
    get() =
        if (intrinsicWidth > 0 && intrinsicHeight > 0) {
            Size(width = intrinsicWidth.toFloat(), height = intrinsicHeight.toFloat())
        } else {
            Size.Unspecified
        }
