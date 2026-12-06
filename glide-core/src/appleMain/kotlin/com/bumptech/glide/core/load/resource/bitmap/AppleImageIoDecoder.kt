@file:OptIn(ExperimentalForeignApi::class)

package com.bumptech.glide.core.load.resource.bitmap

import com.bumptech.glide.core.ApplePlatformImage
import com.bumptech.glide.core.ApplePlatformImageResource
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.engine.CoreResource
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import okio.BufferedSource
import okio.FileSystem
import okio.IOException
import okio.Path
import platform.CoreFoundation.CFDataCreate
import platform.CoreFoundation.CFDataRef
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionaryGetValue
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFDictionarySetValue
import platform.CoreFoundation.CFGetTypeID
import platform.CoreFoundation.CFMutableDictionaryRef
import platform.CoreFoundation.CFNumberCreate
import platform.CoreFoundation.CFNumberGetTypeID
import platform.CoreFoundation.CFNumberGetValue
import platform.CoreFoundation.CFNumberRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.CFURLCreateFromFileSystemRepresentation
import platform.CoreFoundation.CFURLRef
import platform.CoreFoundation.kCFAllocatorDefault
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFNumberSInt32Type
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.CoreGraphics.CGImageGetHeight
import platform.CoreGraphics.CGImageGetWidth
import platform.CoreGraphics.CGImageRelease
import platform.ImageIO.CGImageSourceCopyPropertiesAtIndex
import platform.ImageIO.CGImageSourceCreateThumbnailAtIndex
import platform.ImageIO.CGImageSourceCreateWithData
import platform.ImageIO.CGImageSourceCreateWithURL
import platform.ImageIO.CGImageSourceRef
import platform.ImageIO.kCGImagePropertyOrientation
import platform.ImageIO.kCGImagePropertyPixelHeight
import platform.ImageIO.kCGImagePropertyPixelWidth
import platform.ImageIO.kCGImageSourceCreateThumbnailFromImageAlways
import platform.ImageIO.kCGImageSourceCreateThumbnailWithTransform
import platform.ImageIO.kCGImageSourceShouldCacheImmediately
import platform.ImageIO.kCGImageSourceThumbnailMaxPixelSize

/**
 * Apple ImageIO [CoreResourceDecoder] decoding [BufferedSource] streams into [ApplePlatformImage]
 * via `CGImageSourceCreateThumbnailAtIndex`.
 *
 * Always enables:
 * - `kCGImageSourceCreateThumbnailFromImageAlways = kCFBooleanTrue`
 * - `kCGImageSourceShouldCacheImmediately = kCFBooleanTrue` (avoids deferred main-thread decode
 *   stutter)
 * - `kCGImageSourceCreateThumbnailWithTransform = kCFBooleanTrue` (applies EXIF orientation 1..8)
 * - `kCGImageSourceThumbnailMaxPixelSize` computed from [CoreDownsampleStrategy] via
 *   [AppleThumbnailSizing]
 *
 * Every allocated CoreFoundation handle (`CFDataRef`, `CFURLRef`, `CGImageSourceRef`,
 * `CFDictionaryRef`, `CFNumberRef`, and unowned `CGImageRef` on error) is deterministically
 * released in nested `finally` blocks.
 */
public class AppleImageIoDecoder : CoreResourceDecoder<BufferedSource, ApplePlatformImage> {
    override fun handles(source: BufferedSource, options: CoreOptions): Boolean =
        try {
            !source.peek().exhausted()
        } catch (_: IOException) {
            false
        }

    override fun decode(
        source: BufferedSource,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreResource<ApplePlatformImage>? {
        val bytes = source.readByteArray()
        return decodeBytes(bytes = bytes, width = width, height = height, options = options)
    }

    public companion object {
        private const val THUMBNAIL_OPTIONS_CAPACITY = 4L

        /**
         * Decodes an [ApplePlatformImage] resource from encoded [bytes] using
         * `CGImageSourceCreateWithData` and `CGImageSourceCreateThumbnailAtIndex`.
         */
        @Suppress("ReturnCount")
        public fun decodeBytes(
            bytes: ByteArray,
            width: Int,
            height: Int,
            options: CoreOptions = CoreOptions(),
        ): CoreResource<ApplePlatformImage>? {
            if (bytes.isEmpty()) {
                return null
            }
            val cfData: CFDataRef =
                bytes.usePinned { pinned ->
                    CFDataCreate(
                        kCFAllocatorDefault,
                        pinned.addressOf(0).reinterpret(),
                        bytes.size.convert(),
                    )
                } ?: return null
            return try {
                val imageSource: CGImageSourceRef =
                    CGImageSourceCreateWithData(cfData, null) ?: return null
                try {
                    decodeFromImageSource(imageSource, width, height, options)
                } finally {
                    CFRelease(imageSource)
                }
            } finally {
                CFRelease(cfData)
            }
        }

        /**
         * Decodes an [ApplePlatformImage] resource directly from a local filesystem [path] using
         * zero-copy `CGImageSourceCreateWithURL` and `CGImageSourceCreateThumbnailAtIndex`.
         */
        @Suppress("ReturnCount")
        public fun decodePath(
            path: Path,
            width: Int,
            height: Int,
            options: CoreOptions = CoreOptions(),
        ): CoreResource<ApplePlatformImage>? {
            val pathBytes = path.toString().encodeToByteArray()
            if (pathBytes.isEmpty()) {
                return null
            }
            val cfUrl: CFURLRef =
                pathBytes.usePinned { pinned ->
                    CFURLCreateFromFileSystemRepresentation(
                        kCFAllocatorDefault,
                        pinned.addressOf(0).reinterpret(),
                        pathBytes.size.convert(),
                        false,
                    )
                } ?: return null
            return try {
                val imageSource: CGImageSourceRef =
                    CGImageSourceCreateWithURL(cfUrl, null) ?: return null
                try {
                    decodeFromImageSource(imageSource, width, height, options)
                } finally {
                    CFRelease(imageSource)
                }
            } finally {
                CFRelease(cfUrl)
            }
        }

        @Suppress("ReturnCount")
        private fun decodeFromImageSource(
            imageSource: CGImageSourceRef,
            requestedWidth: Int,
            requestedHeight: Int,
            options: CoreOptions,
        ): CoreResource<ApplePlatformImage>? {
            val metadata = readImageMetadata(imageSource)
            val boundedMaxPixelSize =
                AppleThumbnailSizing.calculateMaxPixelSize(
                    sourceWidth = metadata.width,
                    sourceHeight = metadata.height,
                    requestedWidth = requestedWidth,
                    requestedHeight = requestedHeight,
                    orientation = metadata.orientation,
                    options = options,
                )
            val effectiveMaxPixelSize =
                boundedMaxPixelSize ?: maxOf(metadata.width, metadata.height).takeIf { it > 0 }

            val optionsDict = createThumbnailOptions(effectiveMaxPixelSize) ?: return null
            val cgImage =
                try {
                    CGImageSourceCreateThumbnailAtIndex(imageSource, 0u, optionsDict)
                } finally {
                    CFRelease(optionsDict)
                } ?: return null

            if (CGImageGetWidth(cgImage) == 0uL || CGImageGetHeight(cgImage) == 0uL) {
                CGImageRelease(cgImage)
                return null
            }

            var owned = false
            return try {
                val image = ApplePlatformImage(cgImage)
                owned = true
                ApplePlatformImageResource(image)
            } finally {
                if (!owned) {
                    CGImageRelease(cgImage)
                }
            }
        }

        private fun createThumbnailOptions(effectiveMaxPixelSize: Int?): CFMutableDictionaryRef? {
            val optionsDict: CFMutableDictionaryRef =
                CFDictionaryCreateMutable(
                    kCFAllocatorDefault,
                    THUMBNAIL_OPTIONS_CAPACITY.convert(),
                    kCFTypeDictionaryKeyCallBacks.ptr,
                    kCFTypeDictionaryValueCallBacks.ptr,
                ) ?: return null
            CFDictionarySetValue(
                optionsDict,
                kCGImageSourceCreateThumbnailFromImageAlways,
                kCFBooleanTrue,
            )
            CFDictionarySetValue(optionsDict, kCGImageSourceShouldCacheImmediately, kCFBooleanTrue)
            CFDictionarySetValue(
                optionsDict,
                kCGImageSourceCreateThumbnailWithTransform,
                kCFBooleanTrue,
            )
            if (effectiveMaxPixelSize != null) {
                val cfMaxPixelSize = createCfInt32(effectiveMaxPixelSize)
                if (cfMaxPixelSize != null) {
                    try {
                        CFDictionarySetValue(
                            optionsDict,
                            kCGImageSourceThumbnailMaxPixelSize,
                            cfMaxPixelSize,
                        )
                    } finally {
                        CFRelease(cfMaxPixelSize)
                    }
                }
            }
            return optionsDict
        }

        private fun readImageMetadata(imageSource: CGImageSourceRef): ImageMetadata {
            val properties: CFDictionaryRef =
                CGImageSourceCopyPropertiesAtIndex(imageSource, 0u, null)
                    ?: return ImageMetadata(width = 0, height = 0, orientation = 1)
            return try {
                val width = readIntProperty(properties, kCGImagePropertyPixelWidth) ?: 0
                val height = readIntProperty(properties, kCGImagePropertyPixelHeight) ?: 0
                val orientation = readIntProperty(properties, kCGImagePropertyOrientation) ?: 1
                ImageMetadata(width = width, height = height, orientation = orientation)
            } finally {
                CFRelease(properties)
            }
        }

        private fun readIntProperty(dict: CFDictionaryRef, key: CFStringRef?): Int? {
            val rawValue = CFDictionaryGetValue(dict, key)
            if (rawValue == null || CFGetTypeID(rawValue) != CFNumberGetTypeID()) {
                return null
            }
            val cfNumber: CFNumberRef = rawValue.reinterpret()
            return memScoped {
                val out = alloc<IntVar>()
                if (CFNumberGetValue(cfNumber, kCFNumberSInt32Type, out.ptr)) {
                    out.value
                } else {
                    null
                }
            }
        }

        private fun createCfInt32(value: Int): CFNumberRef? = memScoped {
            val storage = alloc<IntVar>()
            storage.value = value
            CFNumberCreate(kCFAllocatorDefault, kCFNumberSInt32Type, storage.ptr)
        }

        private class ImageMetadata(val width: Int, val height: Int, val orientation: Int)
    }
}

/**
 * [CoreResourceDecoder] decoding [ByteArray] payloads into [ApplePlatformImage] via Apple ImageIO.
 */
public class AppleImageIoByteArrayDecoder : CoreResourceDecoder<ByteArray, ApplePlatformImage> {
    override fun handles(source: ByteArray, options: CoreOptions): Boolean = source.isNotEmpty()

    override fun decode(
        source: ByteArray,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreResource<ApplePlatformImage>? =
        AppleImageIoDecoder.decodeBytes(
            bytes = source,
            width = width,
            height = height,
            options = options,
        )
}

/**
 * Zero-copy [CoreResourceDecoder] decoding local filesystem [Path]s directly into
 * [ApplePlatformImage] via `CGImageSourceCreateWithURL`.
 */
public class AppleImageIoPathDecoder : CoreResourceDecoder<Path, ApplePlatformImage> {
    override fun handles(source: Path, options: CoreOptions): Boolean =
        FileSystem.SYSTEM.metadataOrNull(source)?.isRegularFile == true

    override fun decode(
        source: Path,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreResource<ApplePlatformImage>? =
        AppleImageIoDecoder.decodePath(
            path = source,
            width = width,
            height = height,
            options = options,
        )
}
