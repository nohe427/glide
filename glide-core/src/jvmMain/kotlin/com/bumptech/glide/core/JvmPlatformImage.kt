package com.bumptech.glide.core

import com.bumptech.glide.core.concurrent.AtomicBoolean
import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.gifdecoder.GifAnimationPayload
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.resource.transcode.CoreResourceTranscoder
import java.awt.image.BufferedImage
import java.awt.image.DataBuffer
import kotlin.reflect.KClass

private const val BYTES_PER_BYTE_ELEMENT = 1
private const val BYTES_PER_SHORT_ELEMENT = 2
private const val BYTES_PER_INT_OR_FLOAT_ELEMENT = 4
private const val BYTES_PER_DOUBLE_ELEMENT = 8
private const val BITS_PER_BYTE = 8
private const val DEFAULT_ELEMENT_BYTES = 4
private const val HASH_MULTIPLIER = 31

/**
 * JVM implementation of [PlatformImage] wrapping a [BufferedImage].
 *
 * Dimensions and [byteSize] are measured eagerly at construction time from the underlying
 * [DataBuffer] so [com.bumptech.glide.core.load.engine.cache.LruCoreMemoryCache] accounts for pixel
 * storage accurately without drifting if [BufferedImage.flush] is later called.
 */
public class JvmPlatformImage
internal constructor(
    public val image: BufferedImage,
    private val animatedGif: GifAnimationPayload?,
) : PlatformImage {
    public constructor(image: BufferedImage) : this(image = image, animatedGif = null)

    private val measuredWidth: Int = image.width.coerceAtLeast(0)
    private val measuredHeight: Int = image.height.coerceAtLeast(0)
    private val measuredByteSize: Int =
        (getBufferedImageByteSize(image).toLong() + (animatedGif?.bytes?.size?.toLong() ?: 0L))
            .coerceAtMost(Int.MAX_VALUE.toLong())
            .toInt()

    override val width: Int
        get() = measuredWidth

    override val height: Int
        get() = measuredHeight

    override val byteSize: Int
        get() = measuredByteSize

    override val isAnimated: Boolean
        get() = animatedGif != null

    internal fun createGifDecoder(): CoreGifDecoder? = animatedGif?.createDecoder()

    /** Returns the underlying [BufferedImage] wrapped by this [JvmPlatformImage]. */
    public fun toBufferedImage(): BufferedImage = image

    /**
     * Converts this [JvmPlatformImage] into target representation [T] using [converter] (for
     * example converting to a Compose Desktop / Skiko `ImageBitmap` outside `:glide-core`).
     */
    public fun <T : Any> convertWith(converter: JvmImageConverter<T>): T = converter.convert(this)

    override fun equals(other: Any?): Boolean =
        other is JvmPlatformImage && image == other.image && animatedGif == other.animatedGif

    override fun hashCode(): Int {
        var result = image.hashCode()
        result = HASH_MULTIPLIER * result + (animatedGif?.hashCode() ?: 0)
        return result
    }

    override fun toString(): String =
        "JvmPlatformImage(width=$width, height=$height, byteSize=$byteSize, " +
            "animated=$isAnimated)"
}

internal actual fun platformAnimatedGifDecoder(image: PlatformImage): CoreGifDecoder? =
    (image as? JvmPlatformImage)?.createGifDecoder()

/**
 * [CoreResource] wrapping a [JvmPlatformImage] with idempotent [recycle] behavior.
 *
 * When [onRecycle] is provided, [recycle] delegates cleanup to [onRecycle]. Otherwise, [recycle]
 * calls [BufferedImage.flush] safely without throwing in headless environments.
 */
public class JvmPlatformImageResource(
    private val image: JvmPlatformImage,
    private val onRecycle: ((JvmPlatformImage) -> Unit)? = null,
) : CoreResource<JvmPlatformImage> {
    private val recycled = AtomicBoolean(false)

    override val resourceClass: KClass<JvmPlatformImage> = JvmPlatformImage::class

    override fun get(): JvmPlatformImage = image

    override val size: Int
        get() = image.byteSize

    override fun recycle() {
        if (!recycled.compareAndSet(false, true)) {
            return
        }
        val callback = onRecycle
        if (callback != null) {
            callback(image)
        } else {
            image.toBufferedImage().flush()
        }
    }
}

/**
 * [CoreResource] wrapping a [BufferedImage] directly with eagerly measured [size] and idempotent
 * [recycle] behavior.
 */
public class BufferedImageResource(
    private val image: BufferedImage,
    private val byteSize: Int = getBufferedImageByteSize(image),
    private val onRecycle: ((BufferedImage) -> Unit)? = null,
) : CoreResource<BufferedImage> {
    private val recycled = AtomicBoolean(false)

    override val resourceClass: KClass<BufferedImage> = BufferedImage::class

    override fun get(): BufferedImage = image

    override val size: Int
        get() = byteSize

    override fun recycle() {
        if (!recycled.compareAndSet(false, true)) {
            return
        }
        val callback = onRecycle
        if (callback != null) {
            callback(image)
        } else {
            image.flush()
        }
    }
}

/**
 * [CoreResourceTranscoder] extracting a [BufferedImage] from a [JvmPlatformImage] while preserving
 * cached byte size and recycling delegation.
 */
public class JvmPlatformImageToBufferedImageTranscoder :
    CoreResourceTranscoder<JvmPlatformImage, BufferedImage> {
    override fun transcode(
        toTranscode: CoreResource<JvmPlatformImage>,
        options: CoreOptions,
    ): CoreResource<BufferedImage> =
        BufferedImageResource(
            image = toTranscode.get().toBufferedImage(),
            byteSize = toTranscode.size,
            onRecycle = { toTranscode.recycle() },
        )
}

/**
 * Pluggable JVM image converter SPI allowing external modules (such as Compose Multiplatform
 * Desktop / Skiko or JavaFX integrations) to convert [JvmPlatformImage] into toolkit-native image
 * types without adding toolkit dependencies to `:glide-core`.
 *
 * @param T The target image type produced by this converter.
 */
public interface JvmImageConverter<T : Any> {
    /** Runtime [KClass] of the target image type [T]. */
    public val targetClass: KClass<T>

    /** Converts [image] into an instance of [T]. */
    public fun convert(image: JvmPlatformImage): T

    /**
     * Optional cleanup hook invoked when a [CoreResource] produced by [JvmImageConverterTranscoder]
     * is recycled.
     */
    public fun recycle(converted: T) {}
}

/**
 * [CoreResourceTranscoder] adapting any [JvmImageConverter] into a [CoreRegistry] transcoder from
 * [JvmPlatformImage] to [T].
 */
public class JvmImageConverterTranscoder<T : Any>(private val converter: JvmImageConverter<T>) :
    CoreResourceTranscoder<JvmPlatformImage, T> {
    override fun transcode(
        toTranscode: CoreResource<JvmPlatformImage>,
        options: CoreOptions,
    ): CoreResource<T> {
        val converted = converter.convert(toTranscode.get())
        return ConvertedImageResource(
            converted = converted,
            targetClass = converter.targetClass,
            delegate = toTranscode,
            converter = converter,
        )
    }

    private class ConvertedImageResource<T : Any>(
        private val converted: T,
        private val targetClass: KClass<T>,
        private val delegate: CoreResource<JvmPlatformImage>,
        private val converter: JvmImageConverter<T>,
    ) : CoreResource<T> {
        private val recycled = AtomicBoolean(false)

        override val resourceClass: KClass<T>
            get() = targetClass

        override fun get(): T = converted

        override val size: Int
            get() = delegate.size

        override fun recycle() {
            if (!recycled.compareAndSet(false, true)) {
                return
            }
            try {
                converter.recycle(converted)
            } finally {
                delegate.recycle()
            }
        }
    }
}

/**
 * Registers [converter] as a [JvmPlatformImage] -> [T] transcoder on this [CoreRegistry], allowing
 * callers to request [JvmImageConverter.targetClass] directly from [GlideCore].
 */
public fun <T : Any> CoreRegistry.registerJvmImageConverter(
    converter: JvmImageConverter<T>
): CoreRegistry =
    register(JvmPlatformImage::class, converter.targetClass, JvmImageConverterTranscoder(converter))

/**
 * Returns the approximate in-memory pixel storage size of [image] in bytes, computed from its
 * raster [DataBuffer] element count across all banks and [getDataBufferElementByteSize].
 *
 * The returned value is safely clamped to `[1, Int.MAX_VALUE]`.
 */
public fun getBufferedImageByteSize(image: BufferedImage): Int {
    val dataBuffer = image.raster.dataBuffer
    val elementCount = dataBuffer.size.toLong() * dataBuffer.numBanks.coerceAtLeast(1).toLong()
    val bytesPerElement = getDataBufferElementByteSize(dataBuffer.dataType).toLong()
    val totalBytes =
        if (elementCount > 0L && elementCount > Long.MAX_VALUE / bytesPerElement) {
            Int.MAX_VALUE.toLong()
        } else {
            elementCount * bytesPerElement
        }
    return totalBytes.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
}

/**
 * Returns the size in bytes of a single element for a [DataBuffer] data type constant (such as
 * [DataBuffer.TYPE_BYTE], [DataBuffer.TYPE_USHORT], [DataBuffer.TYPE_INT], or
 * [DataBuffer.TYPE_DOUBLE]).
 */
public fun getDataBufferElementByteSize(dataType: Int): Int =
    when (dataType) {
        DataBuffer.TYPE_BYTE -> BYTES_PER_BYTE_ELEMENT
        DataBuffer.TYPE_USHORT,
        DataBuffer.TYPE_SHORT -> BYTES_PER_SHORT_ELEMENT
        DataBuffer.TYPE_INT,
        DataBuffer.TYPE_FLOAT -> BYTES_PER_INT_OR_FLOAT_ELEMENT
        DataBuffer.TYPE_DOUBLE -> BYTES_PER_DOUBLE_ELEMENT
        else -> {
            val bits = runCatching { DataBuffer.getDataTypeSize(dataType) }.getOrDefault(0)
            if (bits > 0) (bits + BITS_PER_BYTE - 1) / BITS_PER_BYTE else DEFAULT_ELEMENT_BYTES
        }
    }
