package com.bumptech.glide.compose

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import platform.Foundation.NSNotificationCenter
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationWillEnterForegroundNotification

internal actual fun platformLifecycleNotificationSpecs(): AppleLifecycleNotificationSpecs =
    AppleLifecycleNotificationSpecs(
        startNotifications =
            listOf(
                UIApplicationWillEnterForegroundNotification,
                UIApplicationDidBecomeActiveNotification,
            ),
        stopNotifications = listOf(UIApplicationDidEnterBackgroundNotification),
    )

class IosGlideLifecycleStateTest {
    @Test
    fun iosNotificationsToggleStartedStateAndCleanupOnForgotten() {
        val center = NSNotificationCenter()
        val observer = AppleGlideLifecycleObserver(notificationCenter = center)
        observer.onRemembered()
        assertTrue(observer.state.isStarted)

        center.postNotificationName(UIApplicationDidEnterBackgroundNotification, `object` = null)
        assertFalse(observer.state.isStarted)

        center.postNotificationName(UIApplicationWillEnterForegroundNotification, `object` = null)
        assertTrue(observer.state.isStarted)

        center.postNotificationName(UIApplicationDidEnterBackgroundNotification, `object` = null)
        assertFalse(observer.state.isStarted)

        center.postNotificationName(UIApplicationDidBecomeActiveNotification, `object` = null)
        assertTrue(observer.state.isStarted)

        observer.onForgotten()
        assertFalse(observer.state.isStarted)

        center.postNotificationName(UIApplicationDidBecomeActiveNotification, `object` = null)
        assertFalse(observer.state.isStarted)
    }
}
