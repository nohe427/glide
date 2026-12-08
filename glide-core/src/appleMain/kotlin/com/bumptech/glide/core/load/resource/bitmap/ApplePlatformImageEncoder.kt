@file:OptIn(ExperimentalForeignApi::class)

package com.bumptech.glide.core.load.resource.bitmap

import com.bumptech.glide.core.ApplePlatformImage
import com.bumptech.glide.core.load.CoreEncodeStrategy
import com.bumptech.glide.core.load.CoreOption
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceEncoder
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.util.CoreLogger
import kotlinx.cinterop.DoubleVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.plus
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import okio.BufferedSink
import okio.IOException
import platform.CoreFoundation.CFDataCreateMutable
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFDictionarySetValue
import platform.CoreFoundation.CFMutableDataRef
import platform.CoreFoundation.CFNumberCreate
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.kCFAllocatorDefault
import platform.CoreFoundation.kCFNumberFloat64Type
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGImageGetAlphaInfo
import platform.CoreGraphics.CGImageGetHeight
import platform.CoreGraphics.CGImageGetWidth
import platform.CoreGraphics.CGImageRef
import platform.CoreServices.kUTTypeJPEG
import platform.CoreServices.kUTTypePNG
import platform.ImageIO.CGImageDestinationAddImage
import platform.ImageIO.CGImageDestinationCreateWithData
import platform.ImageIO.CGImageDestinationFinalize
import platform.ImageIO.kCGImageDestinationLossyCompressionQuality
import platform.posix.memcpy

/**
 * Internal Apple [CoreResourceEncoder] serializing [ApplePlatformImage] (`CGImageRef`) resources to
 * disk cache via ImageIO `CGImageDestination`.
 *
 * Encodes images with alpha as PNG (`kUTTypePNG`) and opaque images as JPEG (`kUTTypeJPEG`) by
 * default (or uses [COMPRESSION_FORMAT] / [COMPRESSION_QUALITY] when specified), matching Android
 * and JVM encoder semantics. All CoreFoundation handles (`CFMutableDataRef`,
 * `CGImageDestinationRef`, `CFDictionaryRef`, `CFNumberRef`) are deterministically released in
 * `finally` blocks.
 */
internal class ApplePlatformImageEncoder : CoreResourceEncoder<ApplePlatformImage> {
    override fun getEncodeStrategy(options: CoreOptions): CoreEncodeStrategy =
        CoreEncodeStrategy.TRANSFORMED

    @Suppress("ReturnCount")
    override fun encode(
        data: CoreResource<ApplePlatformImage>,
        sink: BufferedSink,
        options: CoreOptions,
    ): Boolean {
        val cgImage = extractLiveCgImage(data.get()) ?: return false
        val format = resolveFormat(cgImage, options) ?: return false
        val uti =
            when (format) {
                EncodeFormat.PNG -> kUTTypePNG
                EncodeFormat.JPEG -> kUTTypeJPEG
            } ?: return false

        val quality =
            (options.get(COMPRESSION_QUALITY) ?: DEFAULT_COMPRESSION_QUALITY).coerceIn(
                MIN_COMPRESSION_QUALITY,
                MAX_COMPRESSION_QUALITY,
            )

        val cfData = CFDataCreateMutable(kCFAllocatorDefault, 0) ?: return false
        return try {
            encodeToCfData(cgImage, cfData, uti, format, quality) && writeCfDataToSink(cfData, sink)
        } finally {
            CFRelease(cfData)
        }
    }

    @Suppress("ReturnCount")
    private fun extractLiveCgImage(image: ApplePlatformImage): CGImageRef? {
        if (image.isAnimated) {
            if (CoreLogger.isLoggable(TAG, CoreLogger.DEBUG)) {
                CoreLogger.d(TAG, "Skipping ApplePlatformImageEncoder for animated GIF image")
            }
            return null
        }
        if (image.isRecycled || image.width <= 0 || image.height <= 0) {
            return null
        }
        val cgImage =
            try {
                image.cgImage
            } catch (e: IllegalStateException) {
                logFailure("ApplePlatformImage was recycled before encoding", e)
                return null
            }
        return if (CGImageGetWidth(cgImage) == 0uL || CGImageGetHeight(cgImage) == 0uL) {
            null
        } else {
            cgImage
        }
    }

    @Suppress("ReturnCount")
    private fun encodeToCfData(
        cgImage: CGImageRef,
        cfData: CFMutableDataRef,
        uti: platform.CoreFoundation.CFStringRef,
        format: EncodeFormat,
        quality: Int,
    ): Boolean {
        val destination = CGImageDestinationCreateWithData(cfData, uti, 1u, null) ?: return false
        return try {
            val properties =
                if (format == EncodeFormat.JPEG) {
                    createJpegProperties(quality.toDouble() / MAX_COMPRESSION_QUALITY.toDouble())
                } else {
                    null
                }
            try {
                CGImageDestinationAddImage(destination, cgImage, properties)
            } finally {
                if (properties != null) {
                    CFRelease(properties)
                }
            }
            CGImageDestinationFinalize(destination)
        } finally {
            CFRelease(destination)
        }
    }

    @Suppress("ReturnCount")
    private fun writeCfDataToSink(cfData: CFMutableDataRef, sink: BufferedSink): Boolean {
        val lengthLong = CFDataGetLength(cfData)
        if (lengthLong <= 0L || lengthLong > Int.MAX_VALUE.toLong()) {
            return false
        }
        val length = lengthLong.toInt()
        val bytePtr = CFDataGetBytePtr(cfData) ?: return false
        val chunkSize = minOf(length, STREAM_CHUNK_BYTES)
        val buffer = ByteArray(chunkSize)
        return try {
            var offset = 0
            buffer.usePinned { pinned ->
                val destPtr = pinned.addressOf(0)
                while (offset < length) {
                    val toRead = minOf(chunkSize, length - offset)
                    memcpy(destPtr, bytePtr + offset, toRead.convert())
                    sink.write(buffer, 0, toRead)
                    offset += toRead
                }
            }
            true
        } catch (e: IOException) {
            logFailure("Failed to write encoded ApplePlatformImage to sink", e)
            false
        }
    }

    private fun resolveFormat(cgImage: CGImageRef, options: CoreOptions): EncodeFormat? {
        val explicit = options.get(COMPRESSION_FORMAT)?.trim()?.lowercase()
        return when {
            explicit.isNullOrEmpty() ->
                if (hasAlpha(cgImage)) EncodeFormat.PNG else EncodeFormat.JPEG
            explicit == FORMAT_PNG -> EncodeFormat.PNG
            explicit == FORMAT_JPEG || explicit == FORMAT_JPG -> EncodeFormat.JPEG
            else -> null
        }
    }

    private fun hasAlpha(cgImage: CGImageRef): Boolean =
        when (CGImageGetAlphaInfo(cgImage)) {
            CGImageAlphaInfo.kCGImageAlphaNone,
            CGImageAlphaInfo.kCGImageAlphaNoneSkipLast,
            CGImageAlphaInfo.kCGImageAlphaNoneSkipFirst -> false
            else -> true
        }

    @Suppress("ReturnCount")
    private fun createJpegProperties(normalizedQuality: Double): CFDictionaryRef? {
        val dict =
            CFDictionaryCreateMutable(
                kCFAllocatorDefault,
                1,
                kCFTypeDictionaryKeyCallBacks.ptr,
                kCFTypeDictionaryValueCallBacks.ptr,
            ) ?: return null
        val cfQuality = memScoped {
            val storage = alloc<DoubleVar>()
            storage.value = normalizedQuality
            CFNumberCreate(kCFAllocatorDefault, kCFNumberFloat64Type, storage.ptr)
        }
        if (cfQuality == null) {
            CFRelease(dict)
            return null
        }
        try {
            CFDictionarySetValue(dict, kCGImageDestinationLossyCompressionQuality, cfQuality)
        } finally {
            CFRelease(cfQuality)
        }
        return dict
    }

    private fun logFailure(message: String, error: Throwable) {
        if (CoreLogger.isLoggable(TAG, CoreLogger.DEBUG)) {
            CoreLogger.d(TAG, message, error)
        }
    }

    private enum class EncodeFormat {
        PNG,
        JPEG,
    }

    companion object {
        private const val TAG = "ApplePlatformImgEnc"
        private const val FORMAT_PNG = "png"
        private const val FORMAT_JPEG = "jpeg"
        private const val FORMAT_JPG = "jpg"
        private const val MIN_COMPRESSION_QUALITY = 0
        private const val DEFAULT_COMPRESSION_QUALITY = 90
        private const val MAX_COMPRESSION_QUALITY = 100
        private const val STREAM_CHUNK_BYTES = 8 * 1024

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
