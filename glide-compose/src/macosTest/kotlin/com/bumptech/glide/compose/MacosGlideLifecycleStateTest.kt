package com.bumptech.glide.compose

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import platform.AppKit.NSApplicationDidBecomeActiveNotification
import platform.AppKit.NSApplicationDidResignActiveNotification
import platform.Foundation.NSNotificationCenter

internal actual fun platformLifecycleNotificationSpecs(): AppleLifecycleNotificationSpecs =
    AppleLifecycleNotificationSpecs(
        startNotifications = listOf(NSApplicationDidBecomeActiveNotification),
        stopNotifications = listOf(NSApplicationDidResignActiveNotification),
    )

class MacosGlideLifecycleStateTest {
    @Test
    fun macosNotificationsToggleStartedStateAndCleanupOnAbandoned() {
        val center = NSNotificationCenter()
        val observer = AppleGlideLifecycleObserver(notificationCenter = center)
        observer.onRemembered()
        assertTrue(observer.state.isStarted)

        center.postNotificationName(NSApplicationDidResignActiveNotification, `object` = null)
        assertFalse(observer.state.isStarted)

        center.postNotificationName(NSApplicationDidBecomeActiveNotification, `object` = null)
        assertTrue(observer.state.isStarted)

        observer.onAbandoned()
        assertFalse(observer.state.isStarted)

        center.postNotificationName(NSApplicationDidBecomeActiveNotification, `object` = null)
        assertFalse(observer.state.isStarted)
    }
}
