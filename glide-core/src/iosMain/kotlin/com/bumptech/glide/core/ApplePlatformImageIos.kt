@file:OptIn(ExperimentalForeignApi::class)

package com.bumptech.glide.core

import com.bumptech.glide.core.concurrent.AtomicBoolean
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.resource.transcode.CoreResourceTranscoder
import kotlin.reflect.KClass
import kotlinx.cinterop.ExperimentalForeignApi
import platform.UIKit.UIImage

/**
 * Converts this [ApplePlatformImage] into a UIKit [UIImage] backed by [ApplePlatformImage.cgImage].
 *
 * UIKit retains the underlying `CGImageRef` for the lifetime of the returned [UIImage].
 */
public fun ApplePlatformImage.toUIImage(): UIImage = UIImage.imageWithCGImage(cgImage)

/**
 * [CoreResource] wrapping a UIKit [UIImage] with eagerly cached [size] and idempotent [recycle]
 * delegation.
 */
public class UIImageResource(
    private val image: UIImage,
    private val byteSize: Int,
    private val onRecycle: (() -> Unit)? = null,
) : CoreResource<UIImage> {
    private val recycled = AtomicBoolean(false)

    override val resourceClass: KClass<UIImage> = UIImage::class

    override fun get(): UIImage = image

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
 * [CoreResourceTranscoder] converting [ApplePlatformImage] resources into UIKit [UIImage] resources
 * while preserving cached byte size and recycling delegation.
 */
public class ApplePlatformImageToUIImageTranscoder :
    CoreResourceTranscoder<ApplePlatformImage, UIImage> {
    override fun transcode(
        toTranscode: CoreResource<ApplePlatformImage>,
        options: CoreOptions,
    ): CoreResource<UIImage> =
        UIImageResource(
            image = toTranscode.get().toUIImage(),
            byteSize = toTranscode.size,
            onRecycle = { toTranscode.recycle() },
        )
}

internal actual fun registerApplePlatformTranscoders(registry: CoreRegistry) {
    registry.register(
        ApplePlatformImage::class,
        UIImage::class,
        ApplePlatformImageToUIImageTranscoder(),
    )
}
