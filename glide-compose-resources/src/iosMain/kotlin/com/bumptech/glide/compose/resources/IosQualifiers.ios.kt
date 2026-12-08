package com.bumptech.glide.compose.resources

import platform.Foundation.NSLocale
import platform.Foundation.NSLocaleCountryCode
import platform.Foundation.currentLocale
import platform.Foundation.languageCode
import platform.Foundation.preferredLanguages
import platform.Foundation.scriptCode
import platform.UIKit.UIScreen
import platform.UIKit.UIUserInterfaceStyle

private const val DEFAULT_IOS_SCALE = 1.0f

internal actual fun currentSystemDrawableResourceQualifiers(): DrawableResourceQualifiers {
    // Mirror Compose Resources (`ResourceEnvironment.ios.kt`) via NSLocale + UIScreen.mainScreen
    // on all threads so background-thread loads never diverge to hardcoded 1.0f / light fallbacks.
    val locale =
        (NSLocale.preferredLanguages.firstOrNull() as? String)
            ?.takeIf { it.isNotBlank() }
            ?.let { NSLocale(localeIdentifier = it) } ?: NSLocale.currentLocale
    val mainScreen = UIScreen.mainScreen
    val isDarkTheme =
        mainScreen.traitCollection.userInterfaceStyle ==
            UIUserInterfaceStyle.UIUserInterfaceStyleDark
    val scale = mainScreen.scale.toFloat()
    return DrawableResourceQualifiers.fromDensity(
        density = if (scale > 0f && scale.isFinite()) scale else DEFAULT_IOS_SCALE,
        isDarkTheme = isDarkTheme,
        language = locale.languageCode,
        script = locale.scriptCode.orEmpty(),
        region = (locale.objectForKey(NSLocaleCountryCode) as? String).orEmpty(),
    )
}
