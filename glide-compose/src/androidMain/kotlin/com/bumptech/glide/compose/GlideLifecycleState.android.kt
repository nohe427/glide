package com.bumptech.glide.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

@Composable
public actual fun rememberGlideLifecycleState(): GlideLifecycleState {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state = remember(lifecycle) { GlideLifecycleState(lifecycle.currentState.toGlideStatus()) }
    DisposableEffect(lifecycle, state) {
        val observer = attachAndroidLifecycleObserver(lifecycle, state)
        onDispose {
            lifecycle.removeObserver(observer)
            state.stop()
        }
    }
    return state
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
