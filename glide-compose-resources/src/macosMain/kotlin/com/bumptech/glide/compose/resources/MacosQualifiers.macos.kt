package com.bumptech.glide.compose.resources

import platform.AppKit.NSScreen
import platform.Foundation.NSThread
import platform.Foundation.NSUserDefaults

private const val DEFAULT_MACOS_SCALE = 1.0f
private const val APPLE_INTERFACE_STYLE_KEY = "AppleInterfaceStyle"
private const val DARK_INTERFACE_STYLE = "Dark"

internal actual fun currentSystemDrawableResourceQualifiers(): DrawableResourceQualifiers {
    val isDarkTheme =
        NSUserDefaults.standardUserDefaults.stringForKey(APPLE_INTERFACE_STYLE_KEY) ==
            DARK_INTERFACE_STYLE
    val scale =
        if (NSThread.isMainThread) {
            NSScreen.mainScreen?.backingScaleFactor?.toFloat() ?: DEFAULT_MACOS_SCALE
        } else {
            DEFAULT_MACOS_SCALE
        }
    return resolveAppleQualifiers(
        density = if (scale > 0f && scale.isFinite()) scale else DEFAULT_MACOS_SCALE,
        isDarkTheme = isDarkTheme,
    )
}
