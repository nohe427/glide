package com.bumptech.glide.compose

import platform.Foundation.NSNotificationCenter
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.darwin.NSObjectProtocol

internal actual fun registerPlatformLifecycleObservers(
    notificationCenter: NSNotificationCenter,
    onStart: () -> Unit,
    onStop: () -> Unit,
): List<NSObjectProtocol> =
    listOf(
        notificationCenter.registerLifecycleNotification(
            UIApplicationDidEnterBackgroundNotification,
            onStop,
        ),
        notificationCenter.registerLifecycleNotification(
            UIApplicationWillEnterForegroundNotification,
            onStart,
        ),
        notificationCenter.registerLifecycleNotification(
            UIApplicationDidBecomeActiveNotification,
            onStart,
        ),
    )
