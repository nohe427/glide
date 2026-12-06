package com.bumptech.glide.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Coarse lifecycle state observed by [GlidePainter] across all KMP targets. */
public enum class GlideLifecycleStatus {
    /** The hosting screen or composition is active and visible. */
    STARTED,

    /** The hosting screen or composition is stopped or no longer active. */
    STOPPED,
}

/**
 * Platform-neutral lifecycle state holder observed by [GlidePainter] to coordinate
 * [GlideRequestBuilder.clearOnStop] and pause/resume animated painters without pulling
 * `org.jetbrains.androidx.lifecycle` into `commonMain`.
 */
@Stable
public class GlideLifecycleState(
    initialStatus: GlideLifecycleStatus = GlideLifecycleStatus.STARTED
) {
    private var statusState: GlideLifecycleStatus by mutableStateOf(initialStatus)
    private val startedStateFlow = MutableStateFlow(initialStatus == GlideLifecycleStatus.STARTED)

    /**
     * Current lifecycle status ([GlideLifecycleStatus.STARTED] or [GlideLifecycleStatus.STOPPED]).
     */
    public val status: GlideLifecycleStatus
        get() = statusState

    /** Returns `true` when [status] is [GlideLifecycleStatus.STARTED]. */
    public val isStarted: Boolean
        get() = statusState == GlideLifecycleStatus.STARTED

    /**
     * Hot [StateFlow] emitting `true` while [STARTED][GlideLifecycleStatus.STARTED] and `false`
     * while [STOPPED][GlideLifecycleStatus.STOPPED].
     */
    public val isStartedFlow: StateFlow<Boolean> = startedStateFlow.asStateFlow()

    /** Updates the current [GlideLifecycleStatus]. */
    public fun setStatus(status: GlideLifecycleStatus) {
        statusState = status
        startedStateFlow.value = status == GlideLifecycleStatus.STARTED
    }

    /** Transitions this lifecycle state to [GlideLifecycleStatus.STARTED]. */
    public fun start() {
        setStatus(GlideLifecycleStatus.STARTED)
    }

    /** Transitions this lifecycle state to [GlideLifecycleStatus.STOPPED]. */
    public fun stop() {
        setStatus(GlideLifecycleStatus.STOPPED)
    }
}

/**
 * Remembers a [GlideLifecycleState] bound to the current platform lifecycle:
 * - On Android, observes `androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle`.
 * - On JVM, Apple, and WasmJs, stays [GlideLifecycleStatus.STARTED] while remembered in composition
 *   and transitions to [GlideLifecycleStatus.STOPPED] when forgotten or abandoned.
 */
@Composable public expect fun rememberGlideLifecycleState(): GlideLifecycleState

internal class CompositionGlideLifecycleObserver(
    val state: GlideLifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED)
) : RememberObserver {
    override fun onRemembered() {
        state.start()
    }

    override fun onForgotten() {
        state.stop()
    }

    override fun onAbandoned() {
        state.stop()
    }
}
