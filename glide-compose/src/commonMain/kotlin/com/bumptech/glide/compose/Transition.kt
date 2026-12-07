package com.bumptech.glide.compose

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.DefaultAlpha
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import com.bumptech.glide.core.load.CoreDataSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Pure-Compose visual transition applied when a [GlidePainter] transitions from an optional
 * placeholder [Painter] to a newly loaded target [Painter].
 *
 * @sample com.bumptech.glide.compose.samples.customTransitionSample
 */
public interface Transition {
    /**
     * Produces a [Painter] rendering the transition from [placeholder] (if any) to [target] for an
     * image retrieved from [dataSource], launching any animation coroutines on [scope].
     */
    public fun createPainter(
        placeholder: Painter?,
        target: Painter,
        dataSource: CoreDataSource,
        scope: CoroutineScope,
    ): Painter

    /**
     * Factory that constructs [Transition] instances for completed image loads.
     *
     * @sample com.bumptech.glide.compose.samples.customTransitionSample
     */
    @Stable
    public interface Factory {
        /** Creates a [Transition] instance. */
        public fun build(): Transition
    }
}

/**
 * A no-op [Transition.Factory] that snaps directly to the loaded image without animating.
 *
 * @sample com.bumptech.glide.compose.samples.doNotTransitionSample
 */
@Immutable
public object DoNotTransition : Transition.Factory {
    private val transition: Transition =
        object : Transition {
            override fun createPainter(
                placeholder: Painter?,
                target: Painter,
                dataSource: CoreDataSource,
                scope: CoroutineScope,
            ): Painter = target
        }

    override fun build(): Transition = transition
}

/**
 * Pure-Compose cross-fade [Transition.Factory] powered by [Animatable]`<Float>` in `commonMain`.
 *
 * Loads served from [CoreDataSource.MEMORY_CACHE] snap immediately to full opacity with zero
 * animation coroutine and zero 1-frame placeholder flicker. Loads served from
 * [CoreDataSource.LOCAL], [CoreDataSource.REMOTE], [CoreDataSource.DATA_DISK_CACHE], or
 * [CoreDataSource.RESOURCE_DISK_CACHE] animate smoothly from `0f` to `1f` using [animationSpec].
 *
 * @sample com.bumptech.glide.compose.samples.crossFadeSample
 */
@Immutable
public class CrossFade(
    /** Default fade duration in milliseconds (must be non-negative). */
    public val durationMillis: Int = DEFAULT_DURATION_MILLIS,
    /** [AnimationSpec] driving the `0f -> 1f` fade progress. */
    public val animationSpec: AnimationSpec<Float> = tween(durationMillis),
) : Transition.Factory {
    private val cachedTransition: Transition = CrossFadeTransition(animationSpec)

    init {
        require(durationMillis >= 0) {
            "CrossFade durationMillis must be non-negative, got $durationMillis"
        }
    }

    override fun build(): Transition = cachedTransition

    override fun equals(other: Any?): Boolean =
        this === other ||
            (other is CrossFade &&
                durationMillis == other.durationMillis &&
                animationSpec == other.animationSpec)

    override fun hashCode(): Int {
        var result = durationMillis
        result = HASH_MULTIPLIER * result + animationSpec.hashCode()
        return result
    }

    override fun toString(): String =
        "CrossFade(durationMillis=$durationMillis, animationSpec=$animationSpec)"

    public companion object {
        /** Default cross-fade duration in milliseconds (`250ms`). */
        public const val DEFAULT_DURATION_MILLIS: Int = 250

        private const val HASH_MULTIPLIER = 31
    }
}

private class CrossFadeTransition(private val animationSpec: AnimationSpec<Float>) : Transition {
    override fun createPainter(
        placeholder: Painter?,
        target: Painter,
        dataSource: CoreDataSource,
        scope: CoroutineScope,
    ): Painter =
        CrossFadePainter(
            placeholder = placeholder,
            target = target,
            dataSource = dataSource,
            scope = scope,
            animationSpec = animationSpec,
        )
}

/**
 * Pure-Compose [Painter] that cross-fades from an optional [placeholder] to [target] using
 * [Animatable]`<Float>` without extra layout passes.
 *
 * When [dataSource] is [CoreDataSource.MEMORY_CACHE], [progress] starts at `1f` immediately,
 * [isRunning] remains `false`, no animation coroutine is spawned, and [placeholder] is never
 * drawn—eliminating any 1-frame transparent flicker.
 *
 * @sample com.bumptech.glide.compose.samples.crossFadeSample
 */
@Stable
public class CrossFadePainter(
    /** Optional placeholder [Painter] faded out while [progress] advances from `0f` to `1f`. */
    public val placeholder: Painter?,
    /** Target [Painter] faded in to full opacity. */
    public val target: Painter,
    /** [CoreDataSource] for [target]; [CoreDataSource.MEMORY_CACHE] skips animation immediately. */
    public val dataSource: CoreDataSource,
    private val scope: CoroutineScope,
    private val animationSpec: AnimationSpec<Float> = tween(CrossFade.DEFAULT_DURATION_MILLIS),
) : Painter(), RememberObserver, GlideAnimatablePainter {
    private val shouldAnimate: Boolean = dataSource != CoreDataSource.MEMORY_CACHE
    private val animatable: Animatable<Float, AnimationVector1D>? =
        if (shouldAnimate) Animatable(0f) else null

    private var alpha by mutableFloatStateOf(DefaultAlpha)
    private var colorFilter by mutableStateOf<ColorFilter?>(null)
    private var runningState by mutableStateOf(false)

    private var animationJob: Job? = null
    private var isRemembered: Boolean = false
    private var targetRemembered: Boolean = false
    private var placeholderRemembered: Boolean = false

    /** Current normalized cross-fade progress in `[0f, 1f]`. */
    public val progress: Float
        get() = (animatable?.value ?: 1f).coerceIn(0f, 1f)

    /** Returns `true` while the cross-fade animation is actively running. */
    public val isRunning: Boolean
        get() = runningState

    override val intrinsicSize: Size
        get() =
            if (target.intrinsicSize != Size.Unspecified) {
                target.intrinsicSize
            } else {
                placeholder?.intrinsicSize ?: Size.Unspecified
            }

    override val isAnimationRunning: Boolean
        get() =
            (target as? GlideAnimatablePainter)?.isAnimationRunning == true ||
                (placeholderRemembered &&
                    (placeholder as? GlideAnimatablePainter)?.isAnimationRunning == true)

    override fun DrawScope.onDraw() {
        val currentProgress = progress
        val currentAlpha = alpha
        val currentColorFilter = colorFilter
        val activePlaceholder = placeholder
        if (activePlaceholder != null && currentProgress < 1f) {
            val placeholderAlpha = (1f - currentProgress) * currentAlpha
            if (placeholderAlpha > 0f) {
                with(activePlaceholder) { draw(size, placeholderAlpha, currentColorFilter) }
            }
        }
        val targetAlpha = currentProgress * currentAlpha
        if (targetAlpha > 0f) {
            with(target) { draw(size, targetAlpha, currentColorFilter) }
        }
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
        if (isRemembered) {
            return
        }
        isRemembered = true

        if (!targetRemembered) {
            (target as? RememberObserver)?.onRemembered()
            targetRemembered = true
        }

        val activeAnimatable = animatable
        if (activeAnimatable == null || activeAnimatable.value >= 1f) {
            runningState = false
            return
        }

        val activePlaceholder = placeholder
        if (activePlaceholder != null && activePlaceholder !== target && !placeholderRemembered) {
            (activePlaceholder as? RememberObserver)?.onRemembered()
            placeholderRemembered = true
        }

        runningState = true
        animationJob =
            scope.launch {
                try {
                    if (coroutineContext[MonotonicFrameClock] != null) {
                        activeAnimatable.animateTo(targetValue = 1f, animationSpec = animationSpec)
                    } else {
                        activeAnimatable.snapTo(1f)
                    }
                } finally {
                    runningState = false
                    animationJob = null
                    if (activeAnimatable.value >= 1f) {
                        releasePlaceholder(abandoned = false)
                    }
                }
            }
    }

    override fun onForgotten() {
        teardown(abandoned = false)
    }

    override fun onAbandoned() {
        teardown(abandoned = true)
    }

    override fun startAnimation() {
        (target as? GlideAnimatablePainter)?.startAnimation()
        if (placeholderRemembered) {
            (placeholder as? GlideAnimatablePainter)?.startAnimation()
        }
    }

    override fun stopAnimation() {
        (target as? GlideAnimatablePainter)?.stopAnimation()
        (placeholder as? GlideAnimatablePainter)?.stopAnimation()
    }

    private fun teardown(abandoned: Boolean) {
        isRemembered = false
        runningState = false
        animationJob?.cancel()
        animationJob = null
        stopAnimation()
        releasePlaceholder(abandoned = abandoned)
        if (targetRemembered) {
            targetRemembered = false
            val observer = target as? RememberObserver
            if (abandoned) {
                observer?.onAbandoned()
            } else {
                observer?.onForgotten()
            }
        }
    }

    private fun releasePlaceholder(abandoned: Boolean) {
        if (!placeholderRemembered) {
            return
        }
        placeholderRemembered = false
        val activePlaceholder = placeholder
        if (activePlaceholder !== target) {
            (activePlaceholder as? GlideAnimatablePainter)?.stopAnimation()
            val observer = activePlaceholder as? RememberObserver
            if (abandoned) {
                observer?.onAbandoned()
            } else {
                observer?.onForgotten()
            }
        }
    }
}
