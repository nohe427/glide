package com.bumptech.glide.compose.test

import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.gifdecoder.AppleGifImageAdapter
import com.bumptech.glide.core.gifdecoder.GifFrameBuffer

internal actual fun createPlatformImageFromArgbPixels(
    width: Int,
    height: Int,
    argbPixels: IntArray,
): PlatformImage =
    AppleGifImageAdapter.toPlatformImage(
        GifFrameBuffer(width = width, height = height, pixels = argbPixels, hasAlpha = true)
    )
