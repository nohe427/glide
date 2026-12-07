package com.bumptech.glide.compose.test

import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.WasmPlatformImage

internal actual fun createPlatformImageFromArgbPixels(
    width: Int,
    height: Int,
    argbPixels: IntArray,
): PlatformImage =
    WasmPlatformImage.fromPixels(
        width = width,
        height = height,
        pixels = argbPixels,
        hasAlpha = true,
    )
