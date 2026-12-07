package com.bumptech.glide.compose

import platform.AppKit.NSApplicationDidBecomeActiveNotification
import platform.AppKit.NSApplicationDidResignActiveNotification
import platform.Foundation.NSNotificationCenter
import platform.darwin.NSObjectProtocol

internal actual fun registerPlatformLifecycleObservers(
    notificationCenter: NSNotificationCenter,
    onStart: () -> Unit,
    onStop: () -> Unit,
): List<NSObjectProtocol> =
    listOf(
        notificationCenter.registerLifecycleNotification(
            NSApplicationDidResignActiveNotification,
            onStop,
        ),
        notificationCenter.registerLifecycleNotification(
            NSApplicationDidBecomeActiveNotification,
            onStart,
        ),
    )
