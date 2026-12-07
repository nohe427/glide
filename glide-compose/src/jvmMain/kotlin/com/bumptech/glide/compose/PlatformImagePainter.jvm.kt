package com.bumptech.glide.compose

import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.bumptech.glide.core.JvmPlatformImage
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.gifdecoder.GifFrameBuffer
import com.bumptech.glide.core.gifdecoder.JvmGifImageAdapter

internal actual fun PlatformImage.platformToPainter(filterQuality: FilterQuality): Painter =
    when (this) {
        is JvmPlatformImage ->
            if (width > 0 && height > 0) {
                BitmapPainter(
                    toBufferedImage().toComposeImageBitmap(),
                    filterQuality = filterQuality,
                )
            } else {
                EmptyPlatformImagePainter(width, height)
            }
        else -> EmptyPlatformImagePainter(width, height)
    }

internal actual fun gifFrameBufferToImageBitmap(frame: GifFrameBuffer): ImageBitmap? {
    val pixelCount = frame.width.toLong() * frame.height.toLong()
    if (frame.width <= 0 || frame.height <= 0 || frame.pixels.size.toLong() < pixelCount) {
        return null
    }
    return JvmGifImageAdapter.toBufferedImage(frame).toComposeImageBitmap()
}
