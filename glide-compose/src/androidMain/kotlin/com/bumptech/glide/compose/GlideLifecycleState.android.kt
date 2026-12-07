package com.bumptech.glide.compose

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.IdentityHashMap

private const val MAX_CONTEXT_WRAPPER_HOPS = 64

@Composable
public actual fun rememberGlideLifecycleState(): GlideLifecycleState {
    val childOwner = LocalLifecycleOwner.current
    val context = LocalContext.current
    val activityOwner = remember(context) { context.findActivityLifecycleOwner() }
    val clearScopeLifecycle = (activityOwner ?: childOwner).lifecycle
    val animationLifecycle = childOwner.lifecycle
    return remember(clearScopeLifecycle, animationLifecycle) {
            AndroidGlideLifecycleObserver(
                clearScopeLifecycle = clearScopeLifecycle,
                animationLifecycle = animationLifecycle,
            )
        }
        .state
}

internal class AndroidGlideLifecycleObserver(
    private val clearScopeLifecycle: Lifecycle,
    private val animationLifecycle: Lifecycle,
    val state: GlideLifecycleState =
        GlideLifecycleState(animationLifecycle.currentState.toGlideStatus()).apply {
            setClearScopeStatus(clearScopeLifecycle.currentState.toGlideStatus())
        },
) : RememberObserver {
    private var clearScopeObserver: LifecycleEventObserver? = null
    private var animationObserver: LifecycleEventObserver? = null

    override fun onRemembered() {
        attach()
    }

    override fun onForgotten() {
        detach()
        state.stop()
    }

    override fun onAbandoned() {
        detach()
        state.stop()
    }

    internal fun attach() {
        detach()
        state.setClearScopeStatus(clearScopeLifecycle.currentState.toGlideStatus())
        state.setAnimationStatus(animationLifecycle.currentState.toGlideStatus())
        val clearObserver = LifecycleEventObserver { source, _ ->
            state.setClearScopeStatus(source.lifecycle.currentState.toGlideStatus())
        }
        val animObserver = LifecycleEventObserver { source, _ ->
            state.setAnimationStatus(source.lifecycle.currentState.toGlideStatus())
        }
        clearScopeObserver = clearObserver
        animationObserver = animObserver
        clearScopeLifecycle.addObserver(clearObserver)
        animationLifecycle.addObserver(animObserver)
    }

    internal fun detach() {
        clearScopeObserver?.let { observer ->
            clearScopeLifecycle.removeObserver(observer)
            clearScopeObserver = null
        }
        animationObserver?.let { observer ->
            animationLifecycle.removeObserver(observer)
            animationObserver = null
        }
    }
}

internal fun Context?.findActivityLifecycleOwner(): LifecycleOwner? {
    var current: Context? = this
    val visited = IdentityHashMap<Context, Boolean>()
    var hops = 0
    var resolvedOwner: LifecycleOwner? = null
    while (current != null && hops < MAX_CONTEXT_WRAPPER_HOPS && resolvedOwner == null) {
        if (visited.put(current, true) != null) {
            current = null
        } else if (current is Activity) {
            resolvedOwner = current as? LifecycleOwner
            current = null
        } else if (current is LifecycleOwner) {
            resolvedOwner = current
        } else {
            current =
                if (current is ContextWrapper) {
                    current.baseContext.takeIf { it !== current }
                } else {
                    null
                }
        }
        hops++
    }
    return resolvedOwner
}

internal fun attachAndroidLifecycleObserver(
    lifecycle: Lifecycle,
    state: GlideLifecycleState,
): LifecycleEventObserver {
    state.setStatus(lifecycle.currentState.toGlideStatus())
    val observer = LifecycleEventObserver { source, _ ->
        state.setStatus(source.lifecycle.currentState.toGlideStatus())
    }
    lifecycle.addObserver(observer)
    return observer
}

internal fun Lifecycle.State.toGlideStatus(): GlideLifecycleStatus =
    if (isAtLeast(Lifecycle.State.STARTED)) {
        GlideLifecycleStatus.STARTED
    } else {
        GlideLifecycleStatus.STOPPED
    }
