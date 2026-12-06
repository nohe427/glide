package com.bumptech.glide.compose

import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.bumptech.glide.core.JvmPlatformImage
import com.bumptech.glide.core.PlatformImage

public actual fun PlatformImage.toPainter(): Painter =
    when (this) {
        is JvmPlatformImage ->
            if (width > 0 && height > 0) {
                BitmapPainter(toBufferedImage().toComposeImageBitmap())
            } else {
                EmptyPlatformImagePainter(width, height)
            }
        else -> EmptyPlatformImagePainter(width, height)
    }
