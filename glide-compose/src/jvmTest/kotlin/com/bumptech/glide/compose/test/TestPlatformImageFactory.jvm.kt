package com.bumptech.glide.compose.test

import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.gifdecoder.GifFrameBuffer
import com.bumptech.glide.core.gifdecoder.JvmGifImageAdapter

internal actual fun createPlatformImageFromArgbPixels(
    width: Int,
    height: Int,
    argbPixels: IntArray,
): PlatformImage =
    JvmGifImageAdapter.toPlatformImage(
        GifFrameBuffer(width = width, height = height, pixels = argbPixels, hasAlpha = true)
    )
