package com.bumptech.glide.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.remember
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNotificationName
import platform.darwin.NSObjectProtocol

@Composable
public actual fun rememberGlideLifecycleState(): GlideLifecycleState =
    remember { AppleGlideLifecycleObserver() }.state

internal class AppleGlideLifecycleObserver(
    private val notificationCenter: NSNotificationCenter = NSNotificationCenter.defaultCenter,
    val state: GlideLifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
) : RememberObserver {
    private val observerTokens = mutableListOf<NSObjectProtocol>()

    override fun onRemembered() {
        state.start()
        if (observerTokens.isEmpty()) {
            observerTokens.addAll(
                registerPlatformLifecycleObservers(
                    notificationCenter = notificationCenter,
                    onStart = { state.start() },
                    onStop = { state.stop() },
                )
            )
        }
    }

    override fun onForgotten() {
        unregister()
        state.stop()
    }

    override fun onAbandoned() {
        unregister()
        state.stop()
    }

    private fun unregister() {
        if (observerTokens.isEmpty()) {
            return
        }
        val snapshot = observerTokens.toList()
        observerTokens.clear()
        for (token in snapshot) {
            notificationCenter.removeObserver(token)
        }
    }
}

internal fun NSNotificationCenter.registerLifecycleNotification(
    name: NSNotificationName,
    callback: () -> Unit,
): NSObjectProtocol =
    addObserverForName(name = name, `object` = null, queue = null) { _ -> callback() }

internal expect fun registerPlatformLifecycleObservers(
    notificationCenter: NSNotificationCenter,
    onStart: () -> Unit,
    onStop: () -> Unit,
): List<NSObjectProtocol>
