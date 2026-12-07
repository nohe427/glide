package com.bumptech.glide.core.load.resource.bitmap

import com.bumptech.glide.core.JvmPlatformImage
import com.bumptech.glide.core.JvmPlatformImageResource
import com.bumptech.glide.core.load.CoreImageHeaderParser
import com.bumptech.glide.core.load.CoreImageHeaderParserUtils
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.core.request.target.CoreTarget
import java.awt.AlphaComposite
import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.awt.image.AffineTransformOp
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import javax.imageio.ImageIO
import javax.imageio.ImageReader
import javax.imageio.stream.FileImageInputStream
import javax.imageio.stream.ImageInputStream
import javax.imageio.stream.MemoryCacheImageInputStream
import okio.BufferedSource
import okio.FileSystem
import okio.Path
import okio.buffer
import okio.use

private const val EXIF_ORIENTATION_FLIP_HORIZONTAL = 2
private const val EXIF_ORIENTATION_ROTATE_180 = 3
private const val EXIF_ORIENTATION_FLIP_VERTICAL = 4
private const val EXIF_ORIENTATION_TRANSPOSE = 5
private const val EXIF_ORIENTATION_ROTATE_90 = 6
private const val EXIF_ORIENTATION_TRANSVERSE = 7
private const val EXIF_ORIENTATION_ROTATE_270 = 8
private const val ROUNDING_OFFSET = 0.5f

/**
 * JVM `javax.imageio.ImageIO` [CoreResourceDecoder] decoding [BufferedSource] streams into
 * [JvmPlatformImage] with two-pass bounds-first subsampling
 * ([CoreDownsampleStrategy] + [javax.imageio.ImageReadParam.setSourceSubsampling]), full EXIF
 * orientation normalization (`1..8` via [CoreImageHeaderParser] + [AffineTransformOp]), zero `/tmp`
 * cache files ([MemoryCacheImageInputStream] / [FileImageInputStream]), and guaranteed
 * [ImageReader] / [ImageInputStream] disposal.
 */
public class ImageIoResourceDecoder(
    private val headerParsersProvider: () -> List<CoreImageHeaderParser>,
    private val arrayPool: CoreLruArrayPool,
) : CoreResourceDecoder<BufferedSource, JvmPlatformImage> {
    public constructor(
        headerParsers: List<CoreImageHeaderParser>,
        arrayPool: CoreLruArrayPool,
    ) : this({ headerParsers }, arrayPool)

    override fun handles(source: BufferedSource, options: CoreOptions): Boolean =
        CoreMarkupSniffer.handlesNonMarkupSource(source)

    override fun decode(
        source: BufferedSource,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreResource<JvmPlatformImage>? {
        val bytes = source.peek().readByteArray()
        return decodeBytes(
            bytes = bytes,
            width = width,
            height = height,
            options = options,
            headerParsers = headerParsersProvider(),
            arrayPool = arrayPool,
        )
    }

    public companion object {
        /**
         * Decodes a [JvmPlatformImage] resource from encoded [bytes] using
         * [MemoryCacheImageInputStream] so ImageIO never creates temporary files in `/tmp`.
         */
        public fun decodeBytes(
            bytes: ByteArray,
            width: Int,
            height: Int,
            options: CoreOptions,
            headerParsers: List<CoreImageHeaderParser>,
            arrayPool: CoreLruArrayPool,
        ): CoreResource<JvmPlatformImage>? {
            if (bytes.isEmpty()) {
                return null
            }
            val orientation =
                CoreImageHeaderParserUtils.getOrientation(headerParsers, bytes, arrayPool)
            return decodeWithImageInputStream(
                inputStreamFactory = { MemoryCacheImageInputStream(ByteArrayInputStream(bytes)) },
                width = width,
                height = height,
                orientation = orientation,
                options = options,
            )
        }

        /**
         * Decodes a [JvmPlatformImage] resource directly from a local [file] on disk using
         * [FileImageInputStream] with zero full-file heap copies and zero `/tmp` cache files.
         */
        public fun decodeFile(
            file: File,
            path: Path,
            width: Int,
            height: Int,
            options: CoreOptions,
            headerParsers: List<CoreImageHeaderParser>,
            arrayPool: CoreLruArrayPool,
        ): CoreResource<JvmPlatformImage>? {
            if (!file.isFile || file.length() <= 0L) {
                return null
            }
            val orientation =
                FileSystem.SYSTEM.source(path).buffer().use { source ->
                    CoreImageHeaderParserUtils.getOrientation(headerParsers, source, arrayPool)
                }
            return decodeWithImageInputStream(
                inputStreamFactory = { FileImageInputStream(file) },
                width = width,
                height = height,
                orientation = orientation,
                options = options,
            )
        }

        private fun decodeWithImageInputStream(
            inputStreamFactory: () -> ImageInputStream,
            width: Int,
            height: Int,
            orientation: Int,
            options: CoreOptions,
        ): CoreResource<JvmPlatformImage>? {
            val imageInputStream = inputStreamFactory()
            var reader: ImageReader? = null
            return try {
                val readers = ImageIO.getImageReaders(imageInputStream)
                if (readers.hasNext()) {
                    reader = readers.next()
                    readImageFromReader(
                        reader = reader,
                        imageInputStream = imageInputStream,
                        width = width,
                        height = height,
                        orientation = orientation,
                        options = options,
                    )
                } else {
                    null
                }
            } finally {
                reader?.dispose()
                try {
                    imageInputStream.close()
                } catch (_: IOException) {
                    // Best-effort cleanup of stream resources.
                }
            }
        }

        @Suppress("LongParameterList")
        private fun readImageFromReader(
            reader: ImageReader,
            imageInputStream: ImageInputStream,
            width: Int,
            height: Int,
            orientation: Int,
            options: CoreOptions,
        ): CoreResource<JvmPlatformImage>? {
            reader.setInput(
                imageInputStream,
                /* seekForwardOnly = */ false,
                /* ignoreMetadata = */ true,
            )

            // Pass 1: read intrinsic dimensions without decoding full-resolution pixels.
            val sourceWidth = reader.getWidth(0)
            val sourceHeight = reader.getHeight(0)
            if (sourceWidth <= 0 || sourceHeight <= 0) {
                return null
            }

            val sizingRequest =
                resolveSizingRequest(
                    sourceWidth = sourceWidth,
                    sourceHeight = sourceHeight,
                    requestedWidth = width,
                    requestedHeight = height,
                    orientation = orientation,
                    options = options,
                )

            // Pass 2: decode with subsampling, normalize EXIF orientation, and apply sub-pow2
            // target scaling.
            val param = reader.defaultReadParam
            if (sizingRequest.sampleSize > 1) {
                param.setSourceSubsampling(sizingRequest.sampleSize, sizingRequest.sampleSize, 0, 0)
            }
            val decoded = reader.read(0, param)
            return decoded?.let {
                val oriented = applyExifOrientation(it, orientation)
                val scaled = applySubPow2TargetScaling(oriented, sizingRequest)
                JvmPlatformImageResource(JvmPlatformImage(scaled))
            }
        }

        @Suppress("LongParameterList")
        private fun resolveSizingRequest(
            sourceWidth: Int,
            sourceHeight: Int,
            requestedWidth: Int,
            requestedHeight: Int,
            orientation: Int,
            options: CoreOptions,
        ): SizingRequest {
            val rotated = isRotated90Or270(orientation)
            val orientedWidth = if (rotated) sourceHeight else sourceWidth
            val orientedHeight = if (rotated) sourceWidth else sourceHeight
            val targetWidth =
                if (requestedWidth == CoreTarget.SIZE_ORIGINAL || requestedWidth <= 0) {
                    orientedWidth
                } else {
                    requestedWidth
                }
            val targetHeight =
                if (requestedHeight == CoreTarget.SIZE_ORIGINAL || requestedHeight <= 0) {
                    orientedHeight
                } else {
                    requestedHeight
                }
            val strategy =
                options.get(CoreDownsampleStrategy.OPTION) ?: CoreDownsampleStrategy.DEFAULT
            val exactScaleFactor =
                strategy.getScaleFactor(orientedWidth, orientedHeight, targetWidth, targetHeight)
            val allowDownscaling = exactScaleFactor > 0f && exactScaleFactor < 1f
            val sampleSize =
                if (allowDownscaling) {
                    calculateSampleSize(
                        sourceWidth = orientedWidth,
                        sourceHeight = orientedHeight,
                        targetWidth = targetWidth,
                        targetHeight = targetHeight,
                        strategy = strategy,
                    )
                } else {
                    1
                }
            return SizingRequest(
                targetWidth = targetWidth,
                targetHeight = targetHeight,
                strategy = strategy,
                sampleSize = sampleSize,
                allowDownscaling = allowDownscaling,
            )
        }

        @Suppress("ReturnCount")
        private fun applySubPow2TargetScaling(
            source: BufferedImage,
            sizing: SizingRequest,
        ): BufferedImage {
            if (!sizing.allowDownscaling) {
                return source
            }
            val currentWidth = source.width
            val currentHeight = source.height
            if (currentWidth <= 0 || currentHeight <= 0) {
                return source
            }
            val adjustedScaleFactor =
                sizing.strategy.getScaleFactor(
                    currentWidth,
                    currentHeight,
                    sizing.targetWidth,
                    sizing.targetHeight,
                )
            if (adjustedScaleFactor <= 0f || adjustedScaleFactor >= 1f) {
                return source
            }
            val scaledWidth =
                (adjustedScaleFactor * currentWidth + ROUNDING_OFFSET)
                    .toInt()
                    .coerceIn(1, currentWidth)
            val scaledHeight =
                (adjustedScaleFactor * currentHeight + ROUNDING_OFFSET)
                    .toInt()
                    .coerceIn(1, currentHeight)
            if (scaledWidth == currentWidth && scaledHeight == currentHeight) {
                return source
            }
            val destType = resolveCompatibleBufferedImageType(source)
            val dest = BufferedImage(scaledWidth, scaledHeight, destType)
            val graphics = dest.createGraphics()
            try {
                graphics.composite = AlphaComposite.Src
                graphics.setRenderingHint(
                    RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BILINEAR,
                )
                graphics.setRenderingHint(
                    RenderingHints.KEY_RENDERING,
                    RenderingHints.VALUE_RENDER_QUALITY,
                )
                graphics.drawImage(source, 0, 0, scaledWidth, scaledHeight, null)
            } finally {
                graphics.dispose()
            }
            return dest
        }

        private class SizingRequest(
            val targetWidth: Int,
            val targetHeight: Int,
            val strategy: CoreDownsampleStrategy,
            val sampleSize: Int,
            val allowDownscaling: Boolean,
        )

        internal fun calculateSampleSize(
            sourceWidth: Int,
            sourceHeight: Int,
            targetWidth: Int,
            targetHeight: Int,
            strategy: CoreDownsampleStrategy,
        ): Int {
            val exactScaleFactor =
                strategy.getScaleFactor(sourceWidth, sourceHeight, targetWidth, targetHeight)
            if (exactScaleFactor <= 0f || exactScaleFactor >= 1f) {
                return 1
            }
            val rounding =
                strategy.getSampleSizeRounding(sourceWidth, sourceHeight, targetWidth, targetHeight)
            val outWidth =
                (exactScaleFactor * sourceWidth + ROUNDING_OFFSET).toInt().coerceAtLeast(1)
            val outHeight =
                (exactScaleFactor * sourceHeight + ROUNDING_OFFSET).toInt().coerceAtLeast(1)
            val widthScaleFactor = sourceWidth / outWidth
            val heightScaleFactor = sourceHeight / outHeight
            val scaleFactor =
                if (rounding == CoreSampleSizeRounding.MEMORY) {
                    maxOf(widthScaleFactor, heightScaleFactor)
                } else {
                    minOf(widthScaleFactor, heightScaleFactor)
                }
            var powerOfTwo = maxOf(1, scaleFactor.takeHighestOneBit())
            if (rounding == CoreSampleSizeRounding.MEMORY && powerOfTwo < 1f / exactScaleFactor) {
                powerOfTwo = powerOfTwo shl 1
            }
            return powerOfTwo.coerceAtLeast(1)
        }

        private fun isRotated90Or270(orientation: Int): Boolean =
            orientation == EXIF_ORIENTATION_TRANSPOSE ||
                orientation == EXIF_ORIENTATION_ROTATE_90 ||
                orientation == EXIF_ORIENTATION_TRANSVERSE ||
                orientation == EXIF_ORIENTATION_ROTATE_270

        /**
         * Applies the exact EXIF orientation transform (`2..8`, matching Glide's
         * `TransformationUtils.initializeMatrixForRotation`) using an integer-coordinate
         * [AffineTransform] and [AffineTransformOp].
         */
        internal fun applyExifOrientation(source: BufferedImage, orientation: Int): BufferedImage {
            val w = source.width
            val h = source.height
            val spec =
                buildOrientationTransform(orientation = orientation, width = w, height = h)
                    ?: return source

            val destType = resolveCompatibleBufferedImageType(source)
            val normalizedSource =
                if (source.type == destType) {
                    source
                } else {
                    BufferedImage(w, h, destType).also { copy ->
                        val graphics = copy.createGraphics()
                        try {
                            graphics.drawImage(source, 0, 0, null)
                        } finally {
                            graphics.dispose()
                        }
                    }
                }

            val dest = BufferedImage(spec.destWidth, spec.destHeight, destType)
            val op = AffineTransformOp(spec.transform, AffineTransformOp.TYPE_NEAREST_NEIGHBOR)
            return op.filter(normalizedSource, dest)
        }

        private fun buildOrientationTransform(
            orientation: Int,
            width: Int,
            height: Int,
        ): OrientationTransformSpec? {
            val w = width.toDouble()
            val h = height.toDouble()
            return when (orientation) {
                EXIF_ORIENTATION_FLIP_HORIZONTAL ->
                    OrientationTransformSpec(
                        destWidth = width,
                        destHeight = height,
                        transform = AffineTransform(-1.0, 0.0, 0.0, 1.0, w, 0.0),
                    )
                EXIF_ORIENTATION_ROTATE_180 ->
                    OrientationTransformSpec(
                        destWidth = width,
                        destHeight = height,
                        transform = AffineTransform(-1.0, 0.0, 0.0, -1.0, w, h),
                    )
                EXIF_ORIENTATION_FLIP_VERTICAL ->
                    OrientationTransformSpec(
                        destWidth = width,
                        destHeight = height,
                        transform = AffineTransform(1.0, 0.0, 0.0, -1.0, 0.0, h),
                    )
                EXIF_ORIENTATION_TRANSPOSE ->
                    OrientationTransformSpec(
                        destWidth = height,
                        destHeight = width,
                        transform = AffineTransform(0.0, 1.0, 1.0, 0.0, 0.0, 0.0),
                    )
                EXIF_ORIENTATION_ROTATE_90 ->
                    OrientationTransformSpec(
                        destWidth = height,
                        destHeight = width,
                        transform = AffineTransform(0.0, 1.0, -1.0, 0.0, h, 0.0),
                    )
                EXIF_ORIENTATION_TRANSVERSE ->
                    OrientationTransformSpec(
                        destWidth = height,
                        destHeight = width,
                        transform = AffineTransform(0.0, -1.0, -1.0, 0.0, h, w),
                    )
                EXIF_ORIENTATION_ROTATE_270 ->
                    OrientationTransformSpec(
                        destWidth = height,
                        destHeight = width,
                        transform = AffineTransform(0.0, -1.0, 1.0, 0.0, 0.0, w),
                    )
                else -> null
            }
        }

        private fun resolveCompatibleBufferedImageType(source: BufferedImage): Int =
            when (source.type) {
                BufferedImage.TYPE_INT_ARGB,
                BufferedImage.TYPE_INT_RGB,
                BufferedImage.TYPE_3BYTE_BGR,
                BufferedImage.TYPE_4BYTE_ABGR,
                BufferedImage.TYPE_BYTE_GRAY,
                BufferedImage.TYPE_USHORT_GRAY -> source.type
                else ->
                    if (source.colorModel.hasAlpha()) {
                        BufferedImage.TYPE_INT_ARGB
                    } else {
                        BufferedImage.TYPE_INT_RGB
                    }
            }

        private class OrientationTransformSpec(
            val destWidth: Int,
            val destHeight: Int,
            val transform: AffineTransform,
        )
    }
}

/** [CoreResourceDecoder] decoding [ByteArray] payloads into [JvmPlatformImage] via ImageIO. */
public class ImageIoByteArrayDecoder(
    private val headerParsersProvider: () -> List<CoreImageHeaderParser>,
    private val arrayPool: CoreLruArrayPool,
) : CoreResourceDecoder<ByteArray, JvmPlatformImage> {
    public constructor(
        headerParsers: List<CoreImageHeaderParser>,
        arrayPool: CoreLruArrayPool,
    ) : this({ headerParsers }, arrayPool)

    override fun handles(source: ByteArray, options: CoreOptions): Boolean =
        CoreMarkupSniffer.handlesNonMarkupBytes(source)

    override fun decode(
        source: ByteArray,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreResource<JvmPlatformImage>? =
        ImageIoResourceDecoder.decodeBytes(
            bytes = source,
            width = width,
            height = height,
            options = options,
            headerParsers = headerParsersProvider(),
            arrayPool = arrayPool,
        )
}

/**
 * Zero-copy [CoreResourceDecoder] decoding local filesystem [Path]s directly into
 * [JvmPlatformImage] via [FileImageInputStream].
 */
public class ImageIoPathDecoder(
    private val headerParsersProvider: () -> List<CoreImageHeaderParser>,
    private val arrayPool: CoreLruArrayPool,
) : CoreResourceDecoder<Path, JvmPlatformImage> {
    public constructor(
        headerParsers: List<CoreImageHeaderParser>,
        arrayPool: CoreLruArrayPool,
    ) : this({ headerParsers }, arrayPool)

    override fun handles(source: Path, options: CoreOptions): Boolean =
        CoreMarkupSniffer.handlesNonMarkupPath(source, FileSystem.SYSTEM)

    override fun decode(
        source: Path,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreResource<JvmPlatformImage>? =
        ImageIoResourceDecoder.decodeFile(
            file = source.toFile(),
            path = source,
            width = width,
            height = height,
            options = options,
            headerParsers = headerParsersProvider(),
            arrayPool = arrayPool,
        )
}
