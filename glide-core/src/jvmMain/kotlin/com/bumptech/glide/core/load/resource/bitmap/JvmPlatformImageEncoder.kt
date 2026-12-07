package com.bumptech.glide.core.load.resource.bitmap

import com.bumptech.glide.core.JvmPlatformImage
import com.bumptech.glide.core.load.CoreEncodeStrategy
import com.bumptech.glide.core.load.CoreOption
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceEncoder
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.util.CoreLogger
import java.awt.image.BufferedImage
import java.io.IOException
import java.io.OutputStream
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageTypeSpecifier
import javax.imageio.ImageWriteParam
import javax.imageio.ImageWriter
import javax.imageio.stream.MemoryCacheImageOutputStream
import okio.BufferedSink

/**
 * Internal JVM [CoreResourceEncoder] serializing [JvmPlatformImage] (`BufferedImage`) resources to
 * disk cache via headless-safe `javax.imageio.ImageIO` without creating `/tmp` cache files.
 *
 * Encodes images with alpha as PNG and opaque images as JPEG by default (or uses
 * [COMPRESSION_FORMAT] / [COMPRESSION_QUALITY] when specified), matching legacy Glide's
 * `BitmapEncoder` semantics.
 */
internal class JvmPlatformImageEncoder : CoreResourceEncoder<JvmPlatformImage> {
    override fun getEncodeStrategy(options: CoreOptions): CoreEncodeStrategy =
        CoreEncodeStrategy.TRANSFORMED

    @Suppress("ReturnCount")
    override fun encode(
        data: CoreResource<JvmPlatformImage>,
        sink: BufferedSink,
        options: CoreOptions,
    ): Boolean {
        val image = data.get()
        if (image.isAnimated) {
            if (CoreLogger.isLoggable(TAG, CoreLogger.DEBUG)) {
                CoreLogger.d(TAG, "Skipping JvmPlatformImageEncoder for animated GIF image")
            }
            return false
        }
        val source = image.toBufferedImage()
        if (source.width <= 0 || source.height <= 0) {
            return false
        }

        val formatName = resolveFormat(source, options)
        val writers = ImageIO.getImageWritersByFormatName(formatName)
        if (!writers.hasNext()) {
            return false
        }

        val quality =
            (options.get(COMPRESSION_QUALITY) ?: DEFAULT_COMPRESSION_QUALITY).coerceIn(
                MIN_COMPRESSION_QUALITY,
                MAX_COMPRESSION_QUALITY,
            )
        val writer = writers.next()
        return try {
            writeWithWriter(writer, source, formatName, quality, sink)
        } finally {
            writer.dispose()
        }
    }

    private fun writeWithWriter(
        writer: ImageWriter,
        source: BufferedImage,
        formatName: String,
        quality: Int,
        sink: BufferedSink,
    ): Boolean {
        val encodable = toEncodableImage(source, formatName, writer)
        val writeParam = configureWriteParam(writer, formatName, quality)
        val imageOut = MemoryCacheImageOutputStream(NonClosingOutputStream(sink.outputStream()))
        return try {
            writer.output = imageOut
            writer.write(null, IIOImage(encodable, null, null), writeParam)
            imageOut.flush()
            true
        } catch (e: IOException) {
            logFailure("Failed to encode JvmPlatformImage as $formatName", e)
            false
        } catch (e: IllegalStateException) {
            logFailure("Failed to encode JvmPlatformImage as $formatName", e)
            false
        } catch (e: IllegalArgumentException) {
            logFailure("Failed to encode JvmPlatformImage as $formatName", e)
            false
        } finally {
            writer.output = null
            try {
                imageOut.close()
            } catch (e: IOException) {
                logFailure("Failed to close MemoryCacheImageOutputStream", e)
            }
        }
    }

    private fun resolveFormat(source: BufferedImage, options: CoreOptions): String {
        val explicit = options.get(COMPRESSION_FORMAT)?.trim()?.lowercase()
        return when {
            !explicit.isNullOrEmpty() -> explicit
            source.colorModel.hasAlpha() -> FORMAT_PNG
            else -> FORMAT_JPEG
        }
    }

    private fun isJpegFormat(formatName: String): Boolean =
        formatName == FORMAT_JPEG || formatName == FORMAT_JPG

    private fun toEncodableImage(
        source: BufferedImage,
        formatName: String,
        writer: ImageWriter,
    ): BufferedImage {
        val isJpeg = isJpegFormat(formatName)
        val hasAlpha = source.colorModel.hasAlpha()
        val canEncode =
            writer.originatingProvider?.canEncodeImage(
                ImageTypeSpecifier.createFromRenderedImage(source)
            ) ?: true
        return when {
            isJpeg && hasAlpha -> copyToType(source, BufferedImage.TYPE_INT_RGB)
            canEncode -> source
            !isJpeg && hasAlpha -> copyToType(source, BufferedImage.TYPE_INT_ARGB)
            else -> copyToType(source, BufferedImage.TYPE_INT_RGB)
        }
    }

    private fun copyToType(source: BufferedImage, targetType: Int): BufferedImage {
        val copy = BufferedImage(source.width, source.height, targetType)
        val graphics = copy.createGraphics()
        try {
            graphics.drawImage(source, 0, 0, null)
        } finally {
            graphics.dispose()
        }
        return copy
    }

    private fun configureWriteParam(
        writer: ImageWriter,
        formatName: String,
        quality: Int,
    ): ImageWriteParam? {
        if (!isJpegFormat(formatName)) {
            return null
        }
        val param = writer.defaultWriteParam
        if (param.canWriteCompressed()) {
            param.compressionMode = ImageWriteParam.MODE_EXPLICIT
            if (param.compressionType == null) {
                val types = param.compressionTypes
                if (!types.isNullOrEmpty()) {
                    param.compressionType = types[0]
                }
            }
            param.compressionQuality = quality.toFloat() / MAX_COMPRESSION_QUALITY.toFloat()
        }
        return param
    }

    private fun logFailure(message: String, error: Throwable) {
        if (CoreLogger.isLoggable(TAG, CoreLogger.DEBUG)) {
            CoreLogger.d(TAG, message, error)
        }
    }

    /**
     * Prevents `MemoryCacheImageOutputStream.close()` from closing the underlying Okio
     * `BufferedSink`, which `CoreDiskLruCacheWrapper` flushes and closes after `writer` returns.
     */
    private class NonClosingOutputStream(private val delegate: OutputStream) : OutputStream() {
        override fun write(b: Int) {
            delegate.write(b)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            delegate.write(b, off, len)
        }

        override fun flush() {
            delegate.flush()
        }

        override fun close() {
            delegate.flush()
        }
    }

    companion object {
        private const val TAG = "JvmPlatformImgEnc"
        private const val FORMAT_PNG = "png"
        private const val FORMAT_JPEG = "jpeg"
        private const val FORMAT_JPG = "jpg"
        private const val MIN_COMPRESSION_QUALITY = 0
        private const val DEFAULT_COMPRESSION_QUALITY = 90
        private const val MAX_COMPRESSION_QUALITY = 100

        val COMPRESSION_QUALITY: CoreOption<Int> =
            CoreOption.memory(
                "com.bumptech.glide.load.resource.bitmap.BitmapEncoder.CompressionQuality",
                DEFAULT_COMPRESSION_QUALITY,
            )

        val COMPRESSION_FORMAT: CoreOption<String> =
            CoreOption.memory(
                "com.bumptech.glide.load.resource.bitmap.BitmapEncoder.CompressionFormat"
            )
    }
}
