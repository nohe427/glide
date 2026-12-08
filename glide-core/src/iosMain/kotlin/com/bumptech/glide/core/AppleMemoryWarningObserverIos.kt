package com.bumptech.glide.core

import platform.Foundation.NSNotificationName
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationDidReceiveMemoryWarningNotification

internal actual fun defaultMemoryWarningNotificationName(): NSNotificationName =
    UIApplicationDidReceiveMemoryWarningNotification

internal actual fun defaultEnterBackgroundNotificationName(): NSNotificationName =
    UIApplicationDidEnterBackgroundNotification

internal actual fun createPlatformMemoryPressureObserver(
    onMemoryWarning: () -> Unit,
    onRunningCritical: () -> Unit,
): PlatformMemoryPressureObserver? = null
