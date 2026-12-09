package com.bumptech.glide.integration.compose

import android.graphics.drawable.Animatable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.DefaultAlpha
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.bumptech.glide.RequestBuilder
import com.bumptech.glide.integration.ktx.ExperimentGlideFlows
import com.bumptech.glide.integration.ktx.InternalGlideApi
import com.bumptech.glide.integration.ktx.Placeholder
import com.bumptech.glide.integration.ktx.ResolvableGlideSize
import com.bumptech.glide.integration.ktx.Resource
import com.bumptech.glide.integration.ktx.Status
import com.bumptech.glide.integration.ktx.flowResolvable
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine

// This class is inspired by a similar implementation in the excellent Coil library
// (https://github.com/coil-kt/coil), specifically:
// https://github.com/coil-kt/coil/blob/main/coil-compose-base/src/main/java/coil/compose/AsyncImagePainter.kt
@Stable
internal class GlidePainter
@OptIn(InternalGlideApi::class)
constructor(
    private val requestBuilder: RequestBuilder<Drawable>,
    private val size: ResolvableGlideSize,
    scope: CoroutineScope,
    private val lifecycleOwner: LifecycleOwner,
    private val clearOnStopLifecycleOwner: LifecycleOwner = lifecycleOwner,
) : Painter(), RememberObserver {
    private val clearOnStop: Boolean = requestBuilder.isClearGlidePainterOnStopEnabled
    @OptIn(ExperimentGlideFlows::class)
    internal var status: Status by mutableStateOf(Status.CLEARED)
    internal val currentDrawable: MutableState<Drawable?> = mutableStateOf(null)
    private var alpha: Float by mutableFloatStateOf(DefaultAlpha)
    private var colorFilter: ColorFilter? by mutableStateOf(null)
    private var delegate: Painter? by mutableStateOf(null)
    private val parentScope: CoroutineScope = scope
    private var scopeJob: CompletableJob? = null
    private var activeScope: CoroutineScope? = null
    private var currentJob: Job? = null
    private var animationLifecycleJob: Job? = null
    private var clearHook: (() -> Unit)? = null

    private suspend fun collectAnimatableLifecycle() {
        // If the Lifecycle state is at least STARTED, start the animation. Otherwise, stop the
        // animation.
        lifecycleOwner.lifecycle.currentStateFlow.collect { state ->
            setAnimatableRunning(state.isAtLeast(Lifecycle.State.STARTED))
        }
    }

    override val intrinsicSize: Size
        get() = delegate?.intrinsicSize ?: Size.Unspecified

    override fun DrawScope.onDraw() {
        delegate?.apply { draw(size, alpha, colorFilter) }
    }

    override fun onAbandoned() {
        cancelAndClear(notifyAbandoned = true)
    }

    override fun onForgotten() {
        cancelAndClear(notifyAbandoned = false)
    }

    override fun onRemembered() {
        val existingDelegate = synchronized(this) { delegate }
        (existingDelegate as? RememberObserver)?.onRemembered()
        val rememberedScope = ensureScope()
        if (clearOnStop) {
            if (currentJob?.isActive != true) {
                currentJob = rememberedScope.launch { collectWhileStarted() }
            }
            if (
                clearOnStopLifecycleOwner !== lifecycleOwner &&
                    animationLifecycleJob?.isActive != true
            ) {
                animationLifecycleJob = rememberedScope.launch { collectAnimatableLifecycle() }
            }
            if (
                !clearOnStopLifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            ) {
                clearDrawableAndDelegate(notifyAbandoned = false)
            } else if (!lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                setAnimatableRunning(false)
            }
            return
        }
        if (animationLifecycleJob?.isActive != true) {
            animationLifecycleJob = rememberedScope.launch { collectAnimatableLifecycle() }
        }
        if (currentJob?.isActive != true) {
            currentJob = launchRequest(rememberedScope)
        }
        // In case the onRemembered is called after the lifecycle onStop, it will start the
        // animation,
        // stop it here again.
        if (!lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            setAnimatableRunning(false)
        }
    }

    private fun ensureScope(): CoroutineScope {
        val existingScope = activeScope
        if (existingScope != null && scopeJob?.isActive == true) {
            return existingScope
        }
        val job = SupervisorJob(parent = parentScope.coroutineContext[Job])
        val baseContext = parentScope.coroutineContext
        val scopedContext =
            if (baseContext[ContinuationInterceptor] === Dispatchers.Main.immediate) {
                baseContext + job
            } else {
                baseContext + job + Dispatchers.Main.immediate
            }
        return CoroutineScope(scopedContext).also {
            scopeJob = job
            activeScope = it
        }
    }

    private fun cancelAndClear(notifyAbandoned: Boolean) {
        // Clear Compose state and stop/forget delegates before cancelling jobs so awaitClose clears
        // and releases Glide resources only after Compose has detached them.
        clearDrawableAndDelegate(notifyAbandoned = notifyAbandoned)
        currentJob = null
        animationLifecycleJob = null
        scopeJob?.cancel()
        scopeJob = null
        activeScope = null
    }

    @OptIn(ExperimentGlideFlows::class)
    private fun clearDrawableAndDelegate(notifyAbandoned: Boolean) {
        synchronized(this) {
            val oldDelegate = delegate
            val oldDrawable = currentDrawable.value
            if (oldDelegate === null && oldDrawable === null && status == Status.CLEARED) {
                return
            }
            if (oldDelegate !== null) {
                delegate = null
            }
            if (oldDrawable !== null) {
                currentDrawable.value = null
            }
            if (status != Status.CLEARED) {
                status = Status.CLEARED
            }
            releaseOldDelegateLocked(
                oldDelegate = oldDelegate,
                oldDrawable = oldDrawable,
                replacementDrawable = null,
                notifyAbandoned = notifyAbandoned,
            )
        }
    }

    private suspend fun collectWhileStarted() {
        val lifecycle = clearOnStopLifecycleOwner.lifecycle
        if (lifecycle.currentState == Lifecycle.State.DESTROYED) {
            clearDrawableAndDelegate(notifyAbandoned = false)
            return
        }
        coroutineScope {
            var collectJob: Job? = null
            var destroyed = false
            var continuation: CancellableContinuation<Unit>? = null
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> {
                        if (collectJob?.isActive != true) {
                            collectJob = launch { collectRequest() }
                        }
                    }
                    Lifecycle.Event.ON_STOP -> {
                        clearDrawableAndDelegate(notifyAbandoned = false)
                        collectJob?.cancel()
                        collectJob = null
                    }
                    Lifecycle.Event.ON_DESTROY -> {
                        clearDrawableAndDelegate(notifyAbandoned = false)
                        collectJob?.cancel()
                        collectJob = null
                        destroyed = true
                        val pending = continuation
                        continuation = null
                        if (pending != null && pending.isActive) {
                            pending.resume(Unit)
                        }
                    }
                    else -> Unit
                }
            }
            try {
                suspendCancellableCoroutine { cont ->
                    continuation = cont
                    lifecycle.addObserver(observer)
                    if (destroyed && cont.isActive) {
                        continuation = null
                        cont.resume(Unit)
                    }
                }
            } finally {
                continuation = null
                lifecycle.removeObserver(observer)
                clearDrawableAndDelegate(notifyAbandoned = false)
                collectJob?.cancel()
                collectJob = null
            }
        }
    }

    @OptIn(ExperimentGlideFlows::class, InternalGlideApi::class)
    private suspend fun collectRequest() {
        val onCleared =
            clearHook
                ?: { clearDrawableAndDelegate(notifyAbandoned = false) }.also { clearHook = it }
        requestBuilder.flowResolvable(size, onCleared).collect {
            updateDelegate(
                when (it) {
                    is Resource -> it.resource
                    is Placeholder -> it.placeholder
                }
            )
            if (status != it.status) {
                status = it.status
            }
        }
    }

    private fun launchRequest(targetScope: CoroutineScope) = targetScope.launch { collectRequest() }

    private fun Drawable.toPainter(): Painter? =
        when (this) {
            is BitmapDrawable ->
                bitmap?.takeUnless { it.isRecycled }?.let { BitmapPainter(it.asImageBitmap()) }
            is ColorDrawable -> ColorPainter(Color(color))
            else -> GlideDrawablePainter(mutate())
        }

    private fun updateDelegate(drawable: Drawable?) {
        val newDelegate = drawable?.toPainter()
        synchronized(this) {
            val oldDelegate = delegate
            val oldDrawable = currentDrawable.value
            if (newDelegate !== oldDelegate || oldDrawable !== drawable) {
                delegate = newDelegate
                currentDrawable.value = drawable
                releaseOldDelegateLocked(
                    oldDelegate = oldDelegate,
                    oldDrawable = oldDrawable,
                    replacementDrawable = drawable,
                    notifyAbandoned = false,
                )
                (newDelegate as? RememberObserver)?.onRemembered()
                if (
                    drawable !== null &&
                        !lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                ) {
                    setAnimatableRunningLocked(false)
                }
            }
        }
    }

    private fun releaseOldDelegateLocked(
        oldDelegate: Painter?,
        oldDrawable: Drawable?,
        replacementDrawable: Drawable?,
        notifyAbandoned: Boolean,
    ) {
        if (oldDelegate is RememberObserver) {
            if (notifyAbandoned) {
                oldDelegate.onAbandoned()
            } else {
                oldDelegate.onForgotten()
            }
        }
        val delegateDrawable = (oldDelegate as? GlideDrawablePainter)?.drawable
        if (
            oldDrawable is Animatable &&
                oldDrawable !== replacementDrawable &&
                oldDrawable !== delegateDrawable
        ) {
            oldDrawable.stop()
        }
    }

    private fun setAnimatableRunning(running: Boolean) {
        synchronized(this) { setAnimatableRunningLocked(running) }
    }

    private fun setAnimatableRunningLocked(running: Boolean) {
        val current = currentDrawable.value
        val delegateDrawable = (delegate as? GlideDrawablePainter)?.drawable
        (current as? Animatable)?.let { if (running) it.start() else it.stop() }
        if (delegateDrawable !== current) {
            (delegateDrawable as? Animatable)?.let { if (running) it.start() else it.stop() }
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
}
