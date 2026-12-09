package com.bumptech.glide.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.ObserverHandle
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.awt.LocalAwtWindow
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import java.awt.Frame
import java.awt.GraphicsEnvironment
import java.awt.HeadlessException
import java.awt.KeyboardFocusManager
import java.awt.Window
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.ComponentListener
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent

@OptIn(ExperimentalComposeUiApi::class)
@Composable
public actual fun rememberGlideLifecycleState(): GlideLifecycleState {
    val windowInfo = LocalWindowInfo.current
    val localAwtWindow = LocalAwtWindow.current
    val awtWindow =
        remember(localAwtWindow) { localAwtWindow ?: resolveActiveAwtWindowIfHeadlessSafe() }
    val observer =
        remember(windowInfo, awtWindow) {
            JvmGlideLifecycleObserver(windowInfo = windowInfo, awtWindow = awtWindow)
        }
    SideEffect { observer.syncState() }
    return observer.state
}

internal class JvmGlideLifecycleObserver(
    private val windowInfo: WindowInfo?,
    private val awtWindow: Window? = resolveActiveAwtWindowIfHeadlessSafe(),
    val state: GlideLifecycleState =
        GlideLifecycleState(
                computeInitialAnimationStatus(windowInfo = windowInfo, awtWindow = awtWindow)
            )
            .apply {
                setClearScopeStatus(
                    computeInitialClearScopeStatus(windowInfo = windowInfo, awtWindow = awtWindow)
                )
            },
) : RememberObserver {
    private var snapshotHandle: ObserverHandle? = null
    private var windowAdapter: WindowAdapter? = null
    private var componentListener: ComponentListener? = null
    private var iconified: Boolean = isAwtWindowIconified(awtWindow)
    private var closed: Boolean = false
    private var remembered: Boolean = false

    override fun onRemembered() {
        remembered = true
        iconified = isAwtWindowIconified(awtWindow)
        if (awtWindow?.isShowing == true) {
            closed = false
        }
        registerSnapshotObserverIfNeeded()
        registerAwtWindowListenersIfNeeded()
        syncState()
    }

    override fun onForgotten() {
        cleanup()
    }

    override fun onAbandoned() {
        cleanup()
    }

    internal fun syncState() {
        if (!remembered) {
            return
        }
        val targetClearScope: GlideLifecycleStatus
        val targetAnimation: GlideLifecycleStatus
        if (awtWindow != null) {
            val visible = !closed && !iconified && awtWindow.isShowing
            val focused = visible && (windowInfo?.isWindowFocused ?: awtWindow.isFocused)
            targetClearScope = visible.toGlideStatus()
            targetAnimation = focused.toGlideStatus()
        } else if (windowInfo != null) {
            val focused = windowInfo.isWindowFocused
            targetClearScope = focused.toGlideStatus()
            targetAnimation = focused.toGlideStatus()
        } else {
            targetClearScope = GlideLifecycleStatus.STARTED
            targetAnimation = GlideLifecycleStatus.STARTED
        }

        if (state.isClearScopeStarted != (targetClearScope == GlideLifecycleStatus.STARTED)) {
            state.setClearScopeStatus(targetClearScope)
        }
        if (state.isAnimationStarted != (targetAnimation == GlideLifecycleStatus.STARTED)) {
            state.setAnimationStatus(targetAnimation)
        }
    }

    private fun registerSnapshotObserverIfNeeded() {
        if (windowInfo == null || snapshotHandle != null) {
            return
        }
        snapshotHandle =
            Snapshot.registerApplyObserver { _, _ ->
                if (remembered) {
                    syncState()
                }
            }
    }

    private fun registerAwtWindowListenersIfNeeded() {
        val targetWindow = awtWindow ?: return
        if (windowAdapter == null) {
            val adapter = createWindowAdapter(targetWindow)
            targetWindow.addWindowListener(adapter)
            targetWindow.addWindowFocusListener(adapter)
            targetWindow.addWindowStateListener(adapter)
            windowAdapter = adapter
        }
        if (componentListener == null) {
            val listener = createComponentListener(targetWindow)
            targetWindow.addComponentListener(listener)
            componentListener = listener
        }
    }

    private fun createWindowAdapter(targetWindow: Window): WindowAdapter =
        object : WindowAdapter() {
            override fun windowIconified(e: WindowEvent) {
                iconified = true
                syncState()
            }

            override fun windowDeiconified(e: WindowEvent) {
                iconified = false
                syncState()
            }

            override fun windowGainedFocus(e: WindowEvent) {
                syncState()
            }

            override fun windowLostFocus(e: WindowEvent) {
                syncState()
            }

            override fun windowOpened(e: WindowEvent) {
                closed = false
                iconified = isAwtWindowIconified(targetWindow)
                syncState()
            }

            override fun windowClosed(e: WindowEvent) {
                closed = true
                syncState()
            }
        }

    private fun createComponentListener(targetWindow: Window): ComponentListener =
        object : ComponentAdapter() {
            override fun componentHidden(e: ComponentEvent) {
                syncState()
            }

            override fun componentShown(e: ComponentEvent) {
                closed = false
                iconified = isAwtWindowIconified(targetWindow)
                syncState()
            }
        }

    private fun cleanup() {
        remembered = false
        snapshotHandle?.dispose()
        snapshotHandle = null
        val targetWindow = awtWindow
        val adapter = windowAdapter
        if (targetWindow != null && adapter != null) {
            targetWindow.removeWindowListener(adapter)
            targetWindow.removeWindowFocusListener(adapter)
            targetWindow.removeWindowStateListener(adapter)
        }
        windowAdapter = null
        val listener = componentListener
        if (targetWindow != null && listener != null) {
            targetWindow.removeComponentListener(listener)
        }
        componentListener = null
        closed = false
        iconified = isAwtWindowIconified(targetWindow)
        state.stop()
    }
}

internal fun isJvmHeadless(): Boolean = GraphicsEnvironment.isHeadless()

internal fun resolveActiveAwtWindowIfHeadlessSafe(): Window? {
    if (isJvmHeadless()) {
        return null
    }
    return try {
        val keyboardFocusManager = KeyboardFocusManager.getCurrentKeyboardFocusManager()
        keyboardFocusManager.focusedWindow
            ?: keyboardFocusManager.activeWindow
            ?: Window.getWindows().firstOrNull { it.isShowing }
    } catch (_: HeadlessException) {
        null
    }
}

private fun isAwtWindowIconified(awtWindow: Window?): Boolean =
    (awtWindow as? Frame)?.let { frame -> (frame.extendedState and Frame.ICONIFIED) != 0 } ?: false

private fun computeInitialClearScopeStatus(
    windowInfo: WindowInfo?,
    awtWindow: Window?,
): GlideLifecycleStatus =
    when {
        awtWindow != null ->
            (awtWindow.isShowing && !isAwtWindowIconified(awtWindow)).toGlideStatus()
        windowInfo != null -> windowInfo.isWindowFocused.toGlideStatus()
        else -> GlideLifecycleStatus.STARTED
    }

private fun computeInitialAnimationStatus(
    windowInfo: WindowInfo?,
    awtWindow: Window?,
): GlideLifecycleStatus =
    when {
        awtWindow != null ->
            (awtWindow.isShowing &&
                    !isAwtWindowIconified(awtWindow) &&
                    (windowInfo?.isWindowFocused ?: awtWindow.isFocused))
                .toGlideStatus()
        windowInfo != null -> windowInfo.isWindowFocused.toGlideStatus()
        else -> GlideLifecycleStatus.STARTED
    }

private fun Boolean.toGlideStatus(): GlideLifecycleStatus =
    if (this) GlideLifecycleStatus.STARTED else GlideLifecycleStatus.STOPPED
