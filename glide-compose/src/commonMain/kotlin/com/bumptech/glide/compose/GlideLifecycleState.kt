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

/**
 * Coarse lifecycle state observed by [GlidePainter] across all KMP targets.
 *
 * @sample com.bumptech.glide.compose.samples.glideLifecycleStateSample
 */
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
 *
 * Exposes two independent signals matching Android commit `6abfd41`:
 * - [isClearScopeStarted] / [isClearScopeStartedFlow]: tracks the enclosing request-clearing scope
 *   (for example an enclosing Android Activity) used by [GlideRequestBuilder.clearOnStop].
 * - [isAnimationStarted] / [isAnimationStartedFlow]: tracks the finer-grained content/animation
 *   lifecycle (for example the child `LocalLifecycleOwner` on Android) used to pause/resume
 *   animated painters.
 *
 * Calling [setStatus], [start], or [stop] updates both signals synchronously, and [status],
 * [isStarted], and [isStartedFlow] stay synchronized with [isAnimationStarted].
 *
 * @sample com.bumptech.glide.compose.samples.glideLifecycleStateSample
 */
@Stable
public class GlideLifecycleState(
    initialStatus: GlideLifecycleStatus = GlideLifecycleStatus.STARTED
) {
    private var clearScopeStatusState: GlideLifecycleStatus by mutableStateOf(initialStatus)
    private val clearScopeStartedStateFlow =
        MutableStateFlow(initialStatus == GlideLifecycleStatus.STARTED)

    private var animationStatusState: GlideLifecycleStatus by mutableStateOf(initialStatus)
    private val animationStartedStateFlow =
        MutableStateFlow(initialStatus == GlideLifecycleStatus.STARTED)

    /**
     * Current lifecycle status ([GlideLifecycleStatus.STARTED] or [GlideLifecycleStatus.STOPPED]),
     * synchronized with [isAnimationStarted].
     */
    public val status: GlideLifecycleStatus
        get() = animationStatusState

    /** Returns `true` when [status] is [GlideLifecycleStatus.STARTED]. */
    public val isStarted: Boolean
        get() = animationStatusState == GlideLifecycleStatus.STARTED

    /**
     * Hot [StateFlow] emitting `true` while [STARTED][GlideLifecycleStatus.STARTED] and `false`
     * while [STOPPED][GlideLifecycleStatus.STOPPED], synchronized with [isAnimationStartedFlow].
     */
    public val isStartedFlow: StateFlow<Boolean> = animationStartedStateFlow.asStateFlow()

    /**
     * Returns `true` when the request-clearing scope lifecycle (such as an enclosing Android
     * Activity) is [GlideLifecycleStatus.STARTED].
     */
    public val isClearScopeStarted: Boolean
        get() = clearScopeStatusState == GlideLifecycleStatus.STARTED

    /**
     * Hot [StateFlow] emitting `true` while the request-clearing scope lifecycle is
     * [STARTED][GlideLifecycleStatus.STARTED] and `false` while
     * [STOPPED][GlideLifecycleStatus.STOPPED].
     */
    public val isClearScopeStartedFlow: StateFlow<Boolean> =
        clearScopeStartedStateFlow.asStateFlow()

    /**
     * Returns `true` when the animation lifecycle (such as the child `LocalLifecycleOwner` on
     * Android) is [GlideLifecycleStatus.STARTED].
     */
    public val isAnimationStarted: Boolean
        get() = animationStatusState == GlideLifecycleStatus.STARTED

    /**
     * Hot [StateFlow] emitting `true` while the animation lifecycle is
     * [STARTED][GlideLifecycleStatus.STARTED] and `false` while
     * [STOPPED][GlideLifecycleStatus.STOPPED].
     */
    public val isAnimationStartedFlow: StateFlow<Boolean> = isStartedFlow

    /** Updates both the request-clearing scope and animation lifecycle signals to [status]. */
    public fun setStatus(status: GlideLifecycleStatus) {
        setClearScopeStatus(status)
        setAnimationStatus(status)
    }

    /** Updates the request-clearing scope lifecycle signal to [status]. */
    public fun setClearScopeStatus(status: GlideLifecycleStatus) {
        clearScopeStatusState = status
        clearScopeStartedStateFlow.value = status == GlideLifecycleStatus.STARTED
    }

    /** Updates the animation lifecycle signal (and synced [status] / [isStarted]) to [status]. */
    public fun setAnimationStatus(status: GlideLifecycleStatus) {
        animationStatusState = status
        animationStartedStateFlow.value = status == GlideLifecycleStatus.STARTED
    }

    /** Transitions both lifecycle signals to [GlideLifecycleStatus.STARTED]. */
    public fun start() {
        setStatus(GlideLifecycleStatus.STARTED)
    }

    /** Transitions both lifecycle signals to [GlideLifecycleStatus.STOPPED]. */
    public fun stop() {
        setStatus(GlideLifecycleStatus.STOPPED)
    }
}

/**
 * Remembers a [GlideLifecycleState] bound to the current platform lifecycle:
 * - On Android, observes `androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle` for
 *   [GlideLifecycleState.isAnimationStarted] and the enclosing Activity `Context` `LifecycleOwner`
 *   (falling back to `LocalLifecycleOwner.current`) for [GlideLifecycleState.isClearScopeStarted].
 * - On JVM Desktop, observes `LocalWindowInfo.current` (plus AWT window state when non-headless),
 *   falling back safely to [GlideLifecycleStatus.STARTED] while remembered in headless mode.
 * - On Apple (iOS/macOS), observes `UIApplication` / `NSApplication` lifecycle notifications via
 *   `NSNotificationCenter.defaultCenter`.
 * - On WasmJs, observes browser `document` `visibilitychange` (`document.visibilityState`) with a
 *   safe fallback in non-DOM environments such as Node.js.
 *
 * @sample com.bumptech.glide.compose.samples.glideLifecycleStateSample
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
