package com.bumptech.glide.core.gifdecoder

import com.bumptech.glide.core.CoreRegistry
import com.bumptech.glide.core.load.CoreImageHeaderParser
import com.bumptech.glide.core.load.CoreImageHeaderParserUtils
import com.bumptech.glide.core.load.CoreImageType
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.core.request.target.CoreTarget
import kotlin.reflect.KClass
import okio.BufferedSource
import okio.FileSystem
import okio.Path
import okio.buffer
import okio.use

internal fun <R : Any> CoreRegistry.registerDefaultAnimatedGifDecoders(
    resourceClass: KClass<R>,
    headerParsersProvider: () -> List<CoreImageHeaderParser>,
    arrayPool: CoreLruArrayPool,
    fileSystem: FileSystem? = null,
    resourceBuilder: (DecodedGifFirstFrame) -> CoreResource<R>?,
) {
    if (fileSystem != null) {
        append(
            CoreRegistry.BUCKET_ANIMATION,
            Path::class,
            resourceClass,
            AnimatedGifPathDecoder(fileSystem, headerParsersProvider, arrayPool, resourceBuilder),
        )
    }
    append(
        CoreRegistry.BUCKET_ANIMATION,
        BufferedSource::class,
        resourceClass,
        AnimatedGifBufferedSourceDecoder(headerParsersProvider, arrayPool, resourceBuilder),
    )
    append(
        CoreRegistry.BUCKET_ANIMATION,
        ByteArray::class,
        resourceClass,
        AnimatedGifByteArrayDecoder(headerParsersProvider, arrayPool, resourceBuilder),
    )
}

/** Immutable encoded GIF payload + sample size carried by animated platform images. */
internal class GifAnimationPayload(internal val bytes: ByteArray, internal val sampleSize: Int) {
    fun createDecoder(arrayPool: CoreLruArrayPool = CoreLruArrayPool()): CoreGifDecoder? {
        val header = CoreGifHeaderParser().setData(bytes).parseHeader()
        var decoder: CoreGifDecoder? = null
        if (header.status == CoreGifDecoder.STATUS_OK && header.frameCount > 0) {
            val candidate = CoreGifDecoder(header, bytes, sampleSize, arrayPool)
            if (candidate.status == CoreGifDecoder.STATUS_OK) {
                decoder = candidate
            } else {
                candidate.clear()
            }
        }
        return decoder
    }

    override fun equals(other: Any?): Boolean =
        other is GifAnimationPayload &&
            sampleSize == other.sampleSize &&
            bytes.contentEquals(other.bytes)

    override fun hashCode(): Int {
        var result = bytes.contentHashCode()
        result = HASH_PRIME * result + sampleSize
        return result
    }

    private companion object {
        private const val HASH_PRIME = 31
    }
}

internal class DecodedGifFirstFrame(
    val bytes: ByteArray,
    val header: CoreGifHeader,
    val sampleSize: Int,
    val firstFrame: GifFrameBuffer,
    val decoder: CoreGifDecoder,
)

internal object CoreGifDecodeSupport {
    fun isAnimationDisabled(options: CoreOptions): Boolean =
        options.get(CoreGifDecoder.DISABLE_ANIMATION_OPTION) == true

    fun computeGifSampleSize(
        headerWidth: Int,
        headerHeight: Int,
        targetWidth: Int,
        targetHeight: Int,
    ): Int {
        val canDownsample =
            hasPositiveExtent(headerWidth, headerHeight) &&
                hasResolvableTargetExtent(targetWidth, targetHeight)
        return if (!canDownsample) {
            1
        } else {
            val exactSampleSize = minOf(headerHeight / targetHeight, headerWidth / targetWidth)
            val powerOfTwoSampleSize =
                if (exactSampleSize == 0) 0 else exactSampleSize.takeHighestOneBit()
            maxOf(1, powerOfTwoSampleSize)
        }
    }

    fun handlesGifBytes(
        source: ByteArray,
        headerParsers: List<CoreImageHeaderParser>,
        options: CoreOptions,
    ): Boolean =
        !isAnimationDisabled(options) &&
            source.isNotEmpty() &&
            CoreImageHeaderParserUtils.getType(headerParsers, source) == CoreImageType.GIF

    fun handlesGifSource(
        source: BufferedSource,
        headerParsers: List<CoreImageHeaderParser>,
        options: CoreOptions,
    ): Boolean =
        !isAnimationDisabled(options) &&
            !source.peek().exhausted() &&
            CoreImageHeaderParserUtils.getType(headerParsers, source) == CoreImageType.GIF

    fun handlesGifPath(
        path: Path,
        fileSystem: FileSystem,
        headerParsers: List<CoreImageHeaderParser>,
        options: CoreOptions,
    ): Boolean =
        !isAnimationDisabled(options) &&
            fileSystem.metadataOrNull(path)?.isRegularFile == true &&
            fileSystem.source(path).buffer().use { source ->
                CoreImageHeaderParserUtils.getType(headerParsers, source) == CoreImageType.GIF
            }

    fun decodeFirstFrame(
        rawBytes: ByteArray,
        targetWidth: Int,
        targetHeight: Int,
        arrayPool: CoreLruArrayPool,
        copyBytes: Boolean,
    ): DecodedGifFirstFrame? {
        var result: DecodedGifFirstFrame? = null
        if (rawBytes.isNotEmpty()) {
            val safeBytes = if (copyBytes) rawBytes.copyOf() else rawBytes
            val header = CoreGifHeaderParser().setData(safeBytes).parseHeader()
            if (header.status == CoreGifDecoder.STATUS_OK && header.frameCount > 0) {
                val sampleSize =
                    computeGifSampleSize(header.width, header.height, targetWidth, targetHeight)
                val decoder = createDecoderAtFirstFrame(header, safeBytes, sampleSize, arrayPool)
                val firstFrame = decoder?.getNextFrame()
                if (
                    decoder != null &&
                        firstFrame != null &&
                        decoder.status == CoreGifDecoder.STATUS_OK
                ) {
                    result =
                        DecodedGifFirstFrame(safeBytes, header, sampleSize, firstFrame, decoder)
                } else {
                    decoder?.clear()
                }
            }
        }
        return result
    }

    fun createDecoderAtFirstFrame(
        header: CoreGifHeader,
        bytes: ByteArray,
        sampleSize: Int,
        arrayPool: CoreLruArrayPool = CoreLruArrayPool(),
    ): CoreGifDecoder? {
        var initialized: CoreGifDecoder? = null
        if (header.status == CoreGifDecoder.STATUS_OK && header.frameCount > 0) {
            val decoder = CoreGifDecoder(header, bytes, sampleSize, arrayPool)
            if (decoder.status == CoreGifDecoder.STATUS_OK) {
                decoder.advance()
                val firstFrame = decoder.getNextFrame()
                if (firstFrame != null && decoder.status == CoreGifDecoder.STATUS_OK) {
                    initialized = decoder
                } else {
                    decoder.clear()
                }
            } else {
                decoder.clear()
            }
        }
        return initialized
    }

    fun createDecoderAtFirstFrame(
        bytes: ByteArray,
        sampleSize: Int,
        arrayPool: CoreLruArrayPool = CoreLruArrayPool(),
    ): CoreGifDecoder? {
        val header = CoreGifHeaderParser().setData(bytes).parseHeader()
        return createDecoderAtFirstFrame(header, bytes, sampleSize, arrayPool)
    }

    fun <R : Any> decodeWithBuilder(
        rawBytes: ByteArray?,
        width: Int,
        height: Int,
        options: CoreOptions,
        arrayPool: CoreLruArrayPool,
        copyBytes: Boolean,
        resourceBuilder: (DecodedGifFirstFrame) -> CoreResource<R>?,
    ): CoreResource<R>? {
        val decoded =
            if (rawBytes != null && !isAnimationDisabled(options)) {
                decodeFirstFrame(rawBytes, width, height, arrayPool, copyBytes)
            } else {
                null
            }
        return if (decoded == null) {
            null
        } else {
            resourceBuilder(decoded)
                ?: run {
                    decoded.decoder.clear()
                    null
                }
        }
    }

    private fun hasPositiveExtent(w: Int, h: Int): Boolean = w > 0 && h > 0

    private fun hasResolvableTargetExtent(w: Int, h: Int): Boolean =
        hasPositiveExtent(w, h) && w != CoreTarget.SIZE_ORIGINAL && h != CoreTarget.SIZE_ORIGINAL
}

/** Generic [CoreRegistry.BUCKET_ANIMATION] decoder for GIF [ByteArray] inputs. */
internal class AnimatedGifByteArrayDecoder<R : Any>(
    private val headerParsersProvider: () -> List<CoreImageHeaderParser>,
    private val arrayPool: CoreLruArrayPool,
    private val resourceBuilder: (DecodedGifFirstFrame) -> CoreResource<R>?,
) : CoreResourceDecoder<ByteArray, R> {
    override fun handles(source: ByteArray, options: CoreOptions): Boolean =
        CoreGifDecodeSupport.handlesGifBytes(source, headerParsersProvider(), options)

    override fun decode(
        source: ByteArray,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreResource<R>? =
        CoreGifDecodeSupport.decodeWithBuilder(
            rawBytes = source,
            width = width,
            height = height,
            options = options,
            arrayPool = arrayPool,
            copyBytes = true,
            resourceBuilder = resourceBuilder,
        )
}

/** Generic [CoreRegistry.BUCKET_ANIMATION] decoder for GIF [BufferedSource] inputs. */
internal class AnimatedGifBufferedSourceDecoder<R : Any>(
    private val headerParsersProvider: () -> List<CoreImageHeaderParser>,
    private val arrayPool: CoreLruArrayPool,
    private val resourceBuilder: (DecodedGifFirstFrame) -> CoreResource<R>?,
) : CoreResourceDecoder<BufferedSource, R> {
    override fun handles(source: BufferedSource, options: CoreOptions): Boolean =
        CoreGifDecodeSupport.handlesGifSource(source, headerParsersProvider(), options)

    override fun decode(
        source: BufferedSource,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreResource<R>? =
        CoreGifDecodeSupport.decodeWithBuilder(
            rawBytes = source.readByteArray(),
            width = width,
            height = height,
            options = options,
            arrayPool = arrayPool,
            copyBytes = false,
            resourceBuilder = resourceBuilder,
        )
}

/** Generic [CoreRegistry.BUCKET_ANIMATION] decoder for GIF [Path] inputs on Okio filesystems. */
internal class AnimatedGifPathDecoder<R : Any>(
    private val fileSystem: FileSystem,
    private val headerParsersProvider: () -> List<CoreImageHeaderParser>,
    private val arrayPool: CoreLruArrayPool,
    private val resourceBuilder: (DecodedGifFirstFrame) -> CoreResource<R>?,
) : CoreResourceDecoder<Path, R> {
    override fun handles(source: Path, options: CoreOptions): Boolean =
        CoreGifDecodeSupport.handlesGifPath(
            path = source,
            fileSystem = fileSystem,
            headerParsers = headerParsersProvider(),
            options = options,
        )

    override fun decode(
        source: Path,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreResource<R>? {
        val rawBytes =
            if (fileSystem.metadataOrNull(source)?.isRegularFile == true) {
                fileSystem.read(source) { readByteArray() }
            } else {
                null
            }
        return CoreGifDecodeSupport.decodeWithBuilder(
            rawBytes = rawBytes,
            width = width,
            height = height,
            options = options,
            arrayPool = arrayPool,
            copyBytes = false,
            resourceBuilder = resourceBuilder,
        )
    }
}
