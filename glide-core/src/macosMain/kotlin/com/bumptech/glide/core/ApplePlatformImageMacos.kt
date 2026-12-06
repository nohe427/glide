@file:OptIn(ExperimentalForeignApi::class)

package com.bumptech.glide.core

import com.bumptech.glide.core.concurrent.AtomicBoolean
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.resource.transcode.CoreResourceTranscoder
import kotlin.reflect.KClass
import kotlinx.cinterop.ExperimentalForeignApi
import platform.AppKit.NSImage
import platform.Foundation.NSMakeSize

/**
 * Converts this [ApplePlatformImage] into an AppKit [NSImage] backed by
 * [ApplePlatformImage.cgImage].
 *
 * AppKit retains the underlying `CGImageRef` for the lifetime of the returned [NSImage].
 */
public fun ApplePlatformImage.toNSImage(): NSImage =
    NSImage(cGImage = cgImage, size = NSMakeSize(width.toDouble(), height.toDouble()))

/**
 * [CoreResource] wrapping an AppKit [NSImage] with eagerly cached [size] and idempotent [recycle]
 * delegation.
 */
public class NSImageResource(
    private val image: NSImage,
    private val byteSize: Int,
    private val onRecycle: (() -> Unit)? = null,
) : CoreResource<NSImage> {
    private val recycled = AtomicBoolean(false)

    override val resourceClass: KClass<NSImage> = NSImage::class

    override fun get(): NSImage = image

    override val size: Int
        get() = byteSize

    override fun recycle() {
        if (!recycled.compareAndSet(false, true)) {
            return
        }
        onRecycle?.invoke()
    }
}

/**
 * [CoreResourceTranscoder] converting [ApplePlatformImage] resources into AppKit [NSImage]
 * resources while preserving cached byte size and recycling delegation.
 */
public class ApplePlatformImageToNSImageTranscoder :
    CoreResourceTranscoder<ApplePlatformImage, NSImage> {
    override fun transcode(
        toTranscode: CoreResource<ApplePlatformImage>,
        options: CoreOptions,
    ): CoreResource<NSImage> =
        NSImageResource(
            image = toTranscode.get().toNSImage(),
            byteSize = toTranscode.size,
            onRecycle = { toTranscode.recycle() },
        )
}

internal actual fun registerApplePlatformTranscoders(registry: CoreRegistry) {
    registry.register(
        ApplePlatformImage::class,
        NSImage::class,
        ApplePlatformImageToNSImageTranscoder(),
    )
}
