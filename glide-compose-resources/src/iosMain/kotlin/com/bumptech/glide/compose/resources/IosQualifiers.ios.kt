package com.bumptech.glide.compose.resources

import platform.UIKit.UIApplication
import platform.UIKit.UIUserInterfaceStyle
import platform.UIKit.UIWindowScene

private const val DEFAULT_IOS_SCALE = 1.0f

internal actual fun currentSystemDrawableResourceQualifiers(): DrawableResourceQualifiers {
    val windowScene =
        UIApplication.sharedApplication.connectedScenes.firstOrNull { it is UIWindowScene }
            as? UIWindowScene
    val screen = windowScene?.screen
    val isDarkTheme =
        screen?.traitCollection?.userInterfaceStyle == UIUserInterfaceStyle.UIUserInterfaceStyleDark
    val scale = screen?.scale?.toFloat() ?: DEFAULT_IOS_SCALE
    return resolveAppleQualifiers(
        density = if (scale > 0f && scale.isFinite()) scale else DEFAULT_IOS_SCALE,
        isDarkTheme = isDarkTheme,
    )
}
