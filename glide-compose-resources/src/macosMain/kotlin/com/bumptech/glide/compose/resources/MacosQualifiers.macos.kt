@file:OptIn(ExperimentalForeignApi::class)

package com.bumptech.glide.compose.resources

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.AppKit.NSScreen
import platform.CoreGraphics.CGDisplayPixelsWide
import platform.CoreGraphics.CGDisplayScreenSize
import platform.Foundation.NSLocale
import platform.Foundation.NSLocaleCountryCode
import platform.Foundation.NSNumber
import platform.Foundation.NSUserDefaults
import platform.Foundation.currentLocale
import platform.Foundation.languageCode
import platform.Foundation.preferredLanguages
import platform.Foundation.scriptCode

private const val APPLE_INTERFACE_STYLE_KEY = "AppleInterfaceStyle"
private const val DARK_INTERFACE_STYLE = "Dark"
private const val NS_SCREEN_NUMBER_KEY = "NSScreenNumber"
private const val MM_PER_INCH = 25.4f

internal actual fun currentSystemDrawableResourceQualifiers(): DrawableResourceQualifiers {
    // Mirror Compose Resources (`ResourceEnvironment.macos.kt`) deterministically across all
    // threads instead of falling back to 1.0f (160 dpi) off the main thread.
    val locale =
        (NSLocale.preferredLanguages.firstOrNull() as? String)
            ?.takeIf { it.isNotBlank() }
            ?.let { NSLocale(localeIdentifier = it) } ?: NSLocale.currentLocale
    val isDarkTheme =
        NSUserDefaults.standardUserDefaults.stringForKey(APPLE_INTERFACE_STYLE_KEY) ==
            DARK_INTERFACE_STYLE
    val dpi =
        NSScreen.mainScreen?.let { screen ->
            val backingScaleFactor = screen.backingScaleFactor
            val screenNumber =
                (screen.deviceDescription[NS_SCREEN_NUMBER_KEY] as? NSNumber)?.unsignedIntValue
            if (screenNumber == null) {
                0
            } else {
                val displaySizePx = CGDisplayPixelsWide(screenNumber).toFloat() * backingScaleFactor
                val displaySizeMm = CGDisplayScreenSize(screenNumber).useContents { width }
                (displaySizePx / displaySizeMm * MM_PER_INCH).toInt()
            }
        } ?: 0
    return DrawableResourceQualifiers.fromDpi(
        dpi = dpi,
        isDarkTheme = isDarkTheme,
        language = locale.languageCode,
        script = locale.scriptCode.orEmpty(),
        region = (locale.objectForKey(NSLocaleCountryCode) as? String).orEmpty(),
    )
}
