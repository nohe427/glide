package com.bumptech.glide.core.load.resource.bitmap

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.os.Build
import com.bumptech.glide.core.AndroidPlatformImage
import com.bumptech.glide.core.load.CoreEncodeStrategy
import com.bumptech.glide.core.load.CoreOption
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceEncoder
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.util.CoreLogger
import okio.BufferedSink
import okio.IOException

/**
 * Internal Android [CoreResourceEncoder] serializing [AndroidPlatformImage] resources to disk cache
 * via [Bitmap.compress].
 *
 * Uses [Bitmap.CompressFormat.PNG] when the bitmap has alpha and [Bitmap.CompressFormat.JPEG]
 * otherwise (unless overridden via [COMPRESSION_FORMAT]), matching legacy Glide's `BitmapEncoder`.
 * Safely copies `Bitmap.Config.HARDWARE` bitmaps (API 26+) to software `ARGB_8888` before
 * compressing and recycles the temporary copy in `finally`.
 */
internal class AndroidPlatformImageEncoder(
    private val hardwareBitmapCopier: (Bitmap) -> Bitmap? = ::copyHardwareToSoftware
) : CoreResourceEncoder<AndroidPlatformImage> {
    override fun getEncodeStrategy(options: CoreOptions): CoreEncodeStrategy =
        CoreEncodeStrategy.TRANSFORMED

    override fun encode(
        data: CoreResource<AndroidPlatformImage>,
        sink: BufferedSink,
        options: CoreOptions,
    ): Boolean {
        val bitmap = extractLiveBitmap(data.get())
        val softwareCopy = bitmap?.let(::acquireSoftwareBitmap)
        return if (bitmap == null || softwareCopy == null) {
            false
        } else {
            try {
                compressBitmap(softwareCopy, sink, options)
            } finally {
                if (softwareCopy !== bitmap && !softwareCopy.isRecycled) {
                    softwareCopy.recycle()
                }
            }
        }
    }

    private fun extractLiveBitmap(image: AndroidPlatformImage): Bitmap? {
        val bitmap =
            when (image) {
                is AndroidPlatformImage.BitmapImage -> image.bitmap
                is AndroidPlatformImage.DrawableImage -> (image.drawable as? BitmapDrawable)?.bitmap
            }
        val isLive = bitmap != null && !bitmap.isRecycled
        val hasPositiveSize = isLive && bitmap.width > 0 && bitmap.height > 0
        return if (hasPositiveSize) bitmap else null
    }

    private fun acquireSoftwareBitmap(bitmap: Bitmap): Bitmap? {
        val isHardware =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                bitmap.config == Bitmap.Config.HARDWARE
        if (!isHardware) {
            return bitmap
        }
        return try {
            hardwareBitmapCopier(bitmap)
        } catch (e: IllegalStateException) {
            logFailure("Failed to copy HARDWARE bitmap for disk cache encoding", e)
            null
        } catch (e: UnsupportedOperationException) {
            logFailure("Failed to copy HARDWARE bitmap for disk cache encoding", e)
            null
        } catch (e: IllegalArgumentException) {
            logFailure("Failed to copy HARDWARE bitmap for disk cache encoding", e)
            null
        }
    }

    private fun compressBitmap(bitmap: Bitmap, sink: BufferedSink, options: CoreOptions): Boolean {
        val format = getFormat(bitmap, options)
        val quality =
            (options.get(COMPRESSION_QUALITY) ?: DEFAULT_COMPRESSION_QUALITY).coerceIn(
                MIN_COMPRESSION_QUALITY,
                MAX_COMPRESSION_QUALITY,
            )
        return try {
            // Do not close sink.outputStream(): Okio closes the underlying BufferedSink on close,
            // while CoreDiskLruCacheWrapper flushes and closes sink after writer(sink) returns.
            val outputStream = sink.outputStream()
            val compressed = bitmap.compress(format, quality, outputStream)
            if (compressed) {
                outputStream.flush()
            }
            compressed
        } catch (e: IOException) {
            logFailure("Failed to encode AndroidPlatformImage bitmap", e)
            false
        } catch (e: IllegalStateException) {
            logFailure("Failed to encode AndroidPlatformImage bitmap", e)
            false
        } catch (e: UnsupportedOperationException) {
            logFailure("Failed to encode AndroidPlatformImage bitmap", e)
            false
        }
    }

    private fun getFormat(bitmap: Bitmap, options: CoreOptions): Bitmap.CompressFormat {
        val explicit = options.get(COMPRESSION_FORMAT)
        return when {
            explicit != null -> explicit
            bitmap.hasAlpha() -> Bitmap.CompressFormat.PNG
            else -> Bitmap.CompressFormat.JPEG
        }
    }

    private fun logFailure(message: String, error: Throwable) {
        if (CoreLogger.isLoggable(TAG, CoreLogger.DEBUG)) {
            CoreLogger.d(TAG, message, error)
        }
    }

    companion object {
        private const val TAG = "AndroidPlatformImgEnc"
        private const val MIN_COMPRESSION_QUALITY = 0
        private const val DEFAULT_COMPRESSION_QUALITY = 90
        private const val MAX_COMPRESSION_QUALITY = 100

        val COMPRESSION_QUALITY: CoreOption<Int> =
            CoreOption.memory(
                "com.bumptech.glide.load.resource.bitmap.BitmapEncoder.CompressionQuality",
                DEFAULT_COMPRESSION_QUALITY,
            )

        val COMPRESSION_FORMAT: CoreOption<Bitmap.CompressFormat> =
            CoreOption.memory(
                "com.bumptech.glide.load.resource.bitmap.BitmapEncoder.CompressionFormat"
            )

        private fun copyHardwareToSoftware(bitmap: Bitmap): Bitmap? =
            bitmap.copy(Bitmap.Config.ARGB_8888, /* isMutable= */ false)
    }
}
