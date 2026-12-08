@file:OptIn(ExperimentalForeignApi::class)

package com.bumptech.glide.parity

import com.bumptech.glide.core.ApplePlatformImage
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.core.load.engine.cache.LruCoreMemoryCache
import com.bumptech.glide.core.withAppleDefaults
import com.bumptech.glide.ktor.installKtor
import io.ktor.client.HttpClient
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import okio.BufferedSource
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import platform.CoreGraphics.CGBitmapContextCreate
import platform.CoreGraphics.CGColorSpaceCreateDeviceRGB
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGContextDrawImage
import platform.CoreGraphics.CGContextRelease
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.kCGBitmapByteOrder32Big
import platform.Foundation.NSLock
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSThread
import platform.Foundation.NSUUID

private const val BYTES_PER_PIXEL = 4
private const val BITS_PER_COMPONENT = 8
private const val BYTE_MASK = 0xFF
private const val SHIFT_ALPHA = 24
private const val SHIFT_RED = 16
private const val SHIFT_GREEN = 8
private const val BACKOFF_MULTIPLIER = 2
private const val MILLIS_PER_SECOND = 1000.0
private val DELETE_RETRY_TIMEOUT = 5.seconds
private val INITIAL_DELETE_BACKOFF = 10.milliseconds
private val MAX_DELETE_BACKOFF = 100.milliseconds

/**
 * Deletes [cacheDir] recursively, retrying transient `IOException` failures (such as POSIX
 * `ENOTEMPTY`) with bounded backoff while background disk-cache workers finish shutting down.
 */
internal fun deleteAppleCacheDirWithRetry(cacheDir: Path) {
    val mark = TimeSource.Monotonic.markNow()
    var backoff = INITIAL_DELETE_BACKOFF
    while (true) {
        try {
            FileSystem.SYSTEM.deleteRecursively(cacheDir, mustExist = false)
            return
        } catch (e: IOException) {
            if (!FileSystem.SYSTEM.exists(cacheDir)) {
                return
            }
            if (mark.elapsedNow() >= DELETE_RETRY_TIMEOUT) {
                throw e
            }
            NSThread.sleepForTimeInterval(
                backoff.inWholeMilliseconds.toDouble() / MILLIS_PER_SECOND
            )
            backoff = (backoff * BACKOFF_MULTIPLIER).coerceAtMost(MAX_DELETE_BACKOFF)
        }
    }
}

internal actual abstract class PlatformParityTestBase

internal actual object ParityPlatformHarness {
    actual val platform: ParityPlatform = ParityPlatform.APPLE

    actual val usesPowerOfTwoSubsampling: Boolean = false

    actual val expectsRealDiskCache: Boolean = true

    private val cacheDirLock = NSLock()
    private val isolatedCacheDirs = mutableMapOf<GlideCore, Path>()

    actual fun createGlideCore(
        memoryCacheBytes: Long?,
        arrayPoolBytes: Int?,
        httpClient: HttpClient?,
    ): GlideCore {
        val tempDir = NSTemporaryDirectory().toPath() / "glide-parity-apple-${NSUUID().UUIDString}"
        val builder =
            GlideCore.Builder().withAppleDefaults(cacheDirectory = tempDir).components {
                append(
                    ParityBytePayload::class,
                    BufferedSource::class,
                    ParityBytePayloadModelLoader.Factory(),
                )
            }
        if (memoryCacheBytes != null) {
            builder.memoryCache(LruCoreMemoryCache(memoryCacheBytes))
        }
        if (arrayPoolBytes != null) {
            builder.arrayPool(CoreLruArrayPool(arrayPoolBytes))
        }
        if (httpClient != null) {
            builder.installKtor(httpClient)
        }
        return builder.build().also { core ->
            withCacheDirLock { isolatedCacheDirs[core] = tempDir }
        }
    }

    actual fun createProductionDefaultsGlideCore(): GlideCore =
        GlideCore.Builder().withAppleDefaults().build()

    actual fun shutdown(glideCore: GlideCore) {
        val cacheDir = withCacheDirLock { isolatedCacheDirs.remove(glideCore) }
        try {
            glideCore.shutdown()
        } finally {
            if (cacheDir != null) {
                deleteAppleCacheDirWithRetry(cacheDir)
            }
        }
    }

    private inline fun <T> withCacheDirLock(block: () -> T): T {
        cacheDirLock.lock()
        return try {
            block()
        } finally {
            cacheDirLock.unlock()
        }
    }

    actual fun extractRgbaPixels(image: PlatformImage): DecodedRgbaImage {
        val appleImage =
            requireNotNull(image as? ApplePlatformImage) {
                "Expected ApplePlatformImage but got ${image::class}"
            }
        val width = appleImage.width
        val height = appleImage.height
        val rgbaBytes = ByteArray(width * height * BYTES_PER_PIXEL)
        val colorSpace =
            checkNotNull(CGColorSpaceCreateDeviceRGB()) {
                "Failed to allocate DeviceRGB CGColorSpace"
            }
        try {
            val bitmapInfo =
                CGImageAlphaInfo.kCGImageAlphaPremultipliedLast.value or kCGBitmapByteOrder32Big
            val bytesPerRow = width * BYTES_PER_PIXEL
            rgbaBytes.usePinned { pinned ->
                val context =
                    checkNotNull(
                        CGBitmapContextCreate(
                            data = pinned.addressOf(0),
                            width = width.convert(),
                            height = height.convert(),
                            bitsPerComponent = BITS_PER_COMPONENT.convert(),
                            bytesPerRow = bytesPerRow.convert(),
                            space = colorSpace,
                            bitmapInfo = bitmapInfo,
                        )
                    ) {
                        "Failed to create CGBitmapContext for ${width}x$height image"
                    }
                try {
                    CGContextDrawImage(
                        context,
                        CGRectMake(0.0, 0.0, width.toDouble(), height.toDouble()),
                        appleImage.cgImage,
                    )
                } finally {
                    CGContextRelease(context)
                }
            }
        } finally {
            CGColorSpaceRelease(colorSpace)
        }

        val argbPixels =
            IntArray(width * height) { index ->
                val base = index * BYTES_PER_PIXEL
                val r = rgbaBytes[base].toInt() and BYTE_MASK
                val g = rgbaBytes[base + 1].toInt() and BYTE_MASK
                val b = rgbaBytes[base + 2].toInt() and BYTE_MASK
                val a = rgbaBytes[base + 3].toInt() and BYTE_MASK
                (a shl SHIFT_ALPHA) or (r shl SHIFT_RED) or (g shl SHIFT_GREEN) or b
            }
        return DecodedRgbaImage(width = width, height = height, argbPixels = argbPixels)
    }
}
