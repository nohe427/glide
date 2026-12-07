package com.bumptech.glide.compose.resources

import platform.Foundation.NSThread
import platform.UIKit.UIScreen
import platform.UIKit.UIUserInterfaceStyle

private const val DEFAULT_IOS_SCALE = 1.0f

internal actual fun currentSystemDrawableResourceQualifiers(): DrawableResourceQualifiers {
    // Standalone Kotlin/Native test binaries do not invoke UIApplicationMain, so
    // UIApplication.sharedApplication is nil and crashes via Kotlin/Native's non-null ObjC bridge.
    // Mirror Compose Resources (`ResourceEnvironment.ios.kt`) via UIScreen.mainScreen and avoid
    // calling UIKit off the main thread.
    if (!NSThread.isMainThread) {
        return resolveAppleQualifiers(density = DEFAULT_IOS_SCALE, isDarkTheme = false)
    }
    val mainScreen = UIScreen.mainScreen
    val isDarkTheme =
        mainScreen.traitCollection.userInterfaceStyle ==
            UIUserInterfaceStyle.UIUserInterfaceStyleDark
    val scale = mainScreen.scale.toFloat()
    return resolveAppleQualifiers(
        density = if (scale > 0f && scale.isFinite()) scale else DEFAULT_IOS_SCALE,
        isDarkTheme = isDarkTheme,
    )
}
