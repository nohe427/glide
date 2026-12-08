package com.bumptech.glide.samples.kmpsvg.svg

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.CoreRegistry
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideCoreModule
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.KeyDigest
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.load.resource.transcode.CoreResourceTranscoder
import kotlin.reflect.KClass
import okio.Buffer
import okio.BufferedSource
import okio.IOException
import okio.Path
import okio.use

private const val SVG_SNIFF_PROBE_BYTES = 64
private const val SVG_HEADER_PEEK_BYTES = 8192
private const val KIBIBYTE = 1024
private const val MAX_SVG_XML_MIB = 8
internal const val MAX_SVG_XML_BYTES: Int = MAX_SVG_XML_MIB * KIBIBYTE * KIBIBYTE
private const val BASE_DOCUMENT_BYTE_SIZE = 64
private const val ESTIMATED_BYTES_PER_ELEMENT = 64
private const val UTF8_BOM_0 = 0xEF.toByte()
private const val UTF8_BOM_1 = 0xBB.toByte()
private const val UTF8_BOM_2 = 0xBF.toByte()
private const val BOM_LENGTH = 3
private val OPEN_ANGLE_BYTE = '<'.code.toByte()
private val CLOSE_ANGLE_BYTE = '>'.code.toByte()
private val SLASH_BYTE = '/'.code.toByte()
private val BANG_BYTE = '!'.code.toByte()
private val QUESTION_BYTE = '?'.code.toByte()
private val SPACE_BYTE = ' '.code.toByte()
private val TAB_BYTE = '\t'.code.toByte()
private val LF_BYTE = '\n'.code.toByte()
private val CR_BYTE = '\r'.code.toByte()

/** Model representing an in-memory SVG payload for reflection-free Glide loading. */
data class LocalSvgModel(val id: String, val label: String, val svgContent: String)

/** Disk and memory cache key uniquely identifying a [LocalSvgModel]. */
data class LocalSvgKey(val id: String, val svgContent: String) : CoreKey {
    override fun updateDiskCacheKey(digest: KeyDigest) {
        digest.updateUtf8("local-svg:")
        digest.updateUtf8(id)
        digest.updateByte(0)
        digest.updateInt(svgContent.length)
        digest.updateUtf8(svgContent)
    }
}

/**
 * [CoreModelLoader] translating [LocalSvgModel] instances into [BufferedSource] streams marked as
 * [CoreDataSource.LOCAL].
 */
class LocalSvgModelLoader : CoreModelLoader<LocalSvgModel, BufferedSource> {
    override fun handles(model: LocalSvgModel): Boolean = true

    override fun buildLoadData(
        model: LocalSvgModel,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreModelLoader.LoadData<BufferedSource> =
        CoreModelLoader.LoadData(
            sourceKey = LocalSvgKey(model.id, model.svgContent),
            fetcher = LocalSvgDataFetcher(model.svgContent),
        )

    /** [CoreModelLoaderFactory] producing [LocalSvgModelLoader] instances. */
    class Factory : CoreModelLoaderFactory<LocalSvgModel, BufferedSource> {
        private val loader = LocalSvgModelLoader()

        override fun build(
            multiFactory: CoreMultiModelLoaderFactory
        ): CoreModelLoader<LocalSvgModel, BufferedSource> = loader

        override fun teardown() = Unit
    }

    private class LocalSvgDataFetcher(private val svgContent: String) :
        CoreDataFetcher<BufferedSource> {
        private var activeSource: BufferedSource? = null

        override val dataClass: KClass<BufferedSource> = BufferedSource::class
        override val dataSource: CoreDataSource = CoreDataSource.LOCAL

        override fun loadData(
            priority: CorePriority,
            callback: CoreDataFetcher.DataCallback<in BufferedSource>,
        ) {
            val source = Buffer().writeUtf8(svgContent)
            activeSource = source
            callback.onDataReady(source)
        }

        override fun cleanup() {
            val source = activeSource
            activeSource = null
            try {
                source?.close()
            } catch (_: IOException) {
                // Best-effort close.
            }
        }

        override fun cancel() = Unit
    }
}

/** [CoreResource] wrapping a parsed [SvgDocument] AST. */
class SvgResource(private val document: SvgDocument) : CoreResource<SvgDocument> {
    override val resourceClass: KClass<SvgDocument> = SvgDocument::class

    override fun get(): SvgDocument = document

    override val size: Int = estimateDocumentByteSize(document)

    override fun recycle() = Unit
}

/**
 * [CoreResourceDecoder] decoding [BufferedSource] SVG streams into aspect-sized [SvgDocument]
 * resources without consuming non-SVG streams in [handles].
 */
class SvgBufferedSourceDecoder : CoreResourceDecoder<BufferedSource, SvgDocument> {
    override fun handles(source: BufferedSource, options: CoreOptions): Boolean =
        looksLikeSvgSource(source)

    override fun decode(
        source: BufferedSource,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreResource<SvgDocument> = decodeSvgXml(readBoundedSvgXml(source), width, height)
}

/** [CoreResourceDecoder] decoding [ByteArray] SVG payloads into aspect-sized [SvgDocument]s. */
class SvgByteArrayDecoder : CoreResourceDecoder<ByteArray, SvgDocument> {
    override fun handles(source: ByteArray, options: CoreOptions): Boolean =
        SvgSourceSniffer.looksLikeSvgBytes(source)

    override fun decode(
        source: ByteArray,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreResource<SvgDocument> {
        if (source.size > MAX_SVG_XML_BYTES) {
            throw SvgParseException(
                "SVG XML payload exceeds maximum allowed size of $MAX_SVG_XML_BYTES bytes"
            )
        }
        return decodeSvgXml(source.decodeToString(), width, height)
    }
}

/**
 * [CoreResourceDecoder] decoding local filesystem [Path]s (including `DATA_DISK_CACHE` hits routed
 * through `ExistingFilePathModelLoader`) into aspect-sized [SvgDocument]s.
 */
class SvgPathDecoder : CoreResourceDecoder<Path, SvgDocument> {
    override fun handles(source: Path, options: CoreOptions): Boolean =
        try {
            readPathToBufferedSource(source).use { buffered -> looksLikeSvgSource(buffered) }
        } catch (_: IOException) {
            false
        }

    override fun decode(
        source: Path,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreResource<SvgDocument> {
        val svgXml = readPathToBufferedSource(source).use(::readBoundedSvgXml)
        return decodeSvgXml(svgXml, width, height)
    }
}

/**
 * [CoreResourceTranscoder] rasterizing an [SvgDocument] at `(renderWidth, renderHeight)` into a
 * platform-native [PlatformImage] resource.
 */
class SvgPlatformImageTranscoder : CoreResourceTranscoder<SvgDocument, PlatformImage> {
    override fun transcode(
        toTranscode: CoreResource<SvgDocument>,
        options: CoreOptions,
    ): CoreResource<PlatformImage> {
        val doc = toTranscode.get()
        val image = rasterizeSvgToPlatformImage(doc, doc.renderWidth, doc.renderHeight)
        return wrapPlatformImageResource(image)
    }
}

/**
 * Registers [LocalSvgModelLoader], [SvgBufferedSourceDecoder], [SvgByteArrayDecoder],
 * [SvgPathDecoder], and [SvgPlatformImageTranscoder] on this [CoreRegistry].
 */
fun CoreRegistry.registerSvgComponents(): CoreRegistry = apply {
    prepend(LocalSvgModel::class, BufferedSource::class, LocalSvgModelLoader.Factory())
    prepend(
        CoreRegistry.BUCKET_BITMAP,
        BufferedSource::class,
        SvgDocument::class,
        SvgBufferedSourceDecoder(),
    )
    prepend(CoreRegistry.BUCKET_BITMAP, ByteArray::class, SvgDocument::class, SvgByteArrayDecoder())
    prepend(CoreRegistry.BUCKET_BITMAP, Path::class, SvgDocument::class, SvgPathDecoder())
    register(SvgDocument::class, PlatformImage::class, SvgPlatformImageTranscoder())
}

/** Reflection-free [GlideCoreModule] registering KMP SVG loading, decoding, and transcoding. */
object SvgGlideModule : GlideCoreModule {
    override fun registerComponents(core: GlideCore, registry: CoreRegistry) {
        registry.registerSvgComponents()
    }
}

private fun readBoundedSvgXml(source: BufferedSource): String {
    if (source.request(MAX_SVG_XML_BYTES.toLong() + 1L)) {
        throw SvgParseException(
            "SVG XML payload exceeds maximum allowed size of $MAX_SVG_XML_BYTES bytes"
        )
    }
    return source.readUtf8()
}

private fun decodeSvgXml(svgXml: String, width: Int, height: Int): CoreResource<SvgDocument> {
    val parsed = SvgParser.parse(svgXml)
    val (resolvedWidth, resolvedHeight) = SvgSizing.resolveDimensions(parsed, width, height)
    return SvgResource(parsed.withRenderSize(resolvedWidth, resolvedHeight))
}

private fun estimateDocumentByteSize(doc: SvgDocument): Int {
    val estimated =
        BASE_DOCUMENT_BYTE_SIZE.toLong() +
            countElements(doc.elements).toLong() * ESTIMATED_BYTES_PER_ELEMENT.toLong()
    return estimated.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
}

private fun countElements(elements: List<SvgElement>): Int {
    var count = 0
    for (element in elements) {
        count +=
            if (element is SvgElement.Group) {
                1 + countElements(element.children)
            } else {
                1
            }
    }
    return count
}

private fun looksLikeSvgSource(source: BufferedSource): Boolean =
    SvgSourceSniffer.looksLikeSvgSource(source)

private object SvgSourceSniffer {
    fun looksLikeSvgSource(source: BufferedSource): Boolean =
        try {
            val peek = source.peek()
            val tagOffset = findXmlTagOffset(peek)
            if (tagOffset < 0) {
                false
            } else {
                val directEnd = findDirectRootTagEnd(peek.buffer, tagOffset)
                val endOffset =
                    if (directEnd != null) {
                        directEnd.toLong()
                    } else {
                        peek.request(SVG_HEADER_PEEK_BYTES.toLong())
                        minOf(SVG_HEADER_PEEK_BYTES.toLong(), peek.buffer.size)
                    }
                if (tagOffset > 0) {
                    peek.skip(tagOffset.toLong())
                }
                val remaining = endOffset - tagOffset.toLong()
                remaining > 0L && SvgParser.looksLikeSvg(peek.readUtf8(remaining))
            }
        } catch (_: IOException) {
            false
        }

    fun looksLikeSvgBytes(source: ByteArray): Boolean {
        val prefixLen = minOf(source.size, SVG_HEADER_PEEK_BYTES)
        val tagOffset = findXmlTagOffset(source, prefixLen)
        if (tagOffset < 0) {
            return false
        }
        val endOffset =
            findDirectRootTagEnd(tagOffset, prefixLen) { idx -> source[idx] } ?: prefixLen
        return SvgParser.looksLikeSvg(
            source.decodeToString(startIndex = tagOffset, endIndex = endOffset)
        )
    }

    private fun findDirectRootTagEnd(buffer: Buffer, tagOffset: Int): Int? {
        val limit = minOf(SVG_HEADER_PEEK_BYTES.toLong(), buffer.size).toInt()
        return findDirectRootTagEnd(tagOffset, limit) { idx -> buffer[idx.toLong()] }
    }

    private inline fun findDirectRootTagEnd(
        tagOffset: Int,
        limit: Int,
        byteAt: (Int) -> Byte,
    ): Int? {
        val nextIndex = tagOffset + 1
        var end = nextIndex
        var result: Int? = null
        if (nextIndex < limit) {
            val nextByte = byteAt(nextIndex)
            if (nextByte != BANG_BYTE && nextByte != QUESTION_BYTE) {
                while (end < limit && !isRootTagEndByte(byteAt(end))) {
                    end++
                }
                if (end < limit) {
                    result = end + 1
                }
            }
        }
        return result
    }

    private fun findXmlTagOffset(peek: BufferedSource): Int {
        peek.request(SVG_SNIFF_PROBE_BYTES.toLong())
        val buffer = peek.buffer
        var available = minOf(SVG_HEADER_PEEK_BYTES.toLong(), buffer.size).toInt()
        var index = if (hasUtf8Bom(available) { idx -> buffer[idx.toLong()] }) BOM_LENGTH else 0
        var foundOffset = -1
        var exhausted = available <= 0
        while (index < SVG_HEADER_PEEK_BYTES && foundOffset < 0 && !exhausted) {
            if (index >= available) {
                peek.request(SVG_HEADER_PEEK_BYTES.toLong())
                available = minOf(SVG_HEADER_PEEK_BYTES.toLong(), buffer.size).toInt()
                exhausted = index >= available
            }
            if (!exhausted) {
                val b = buffer[index.toLong()]
                when {
                    b == OPEN_ANGLE_BYTE -> foundOffset = index
                    isXmlWhitespaceByte(b) -> index++
                    else -> exhausted = true
                }
            }
        }
        return foundOffset
    }

    private fun findXmlTagOffset(bytes: ByteArray, length: Int): Int {
        var result = -1
        if (length > 0) {
            var index = if (hasUtf8Bom(length) { idx -> bytes[idx] }) BOM_LENGTH else 0
            while (index < length && isXmlWhitespaceByte(bytes[index])) {
                index++
            }
            if (index < length && bytes[index] == OPEN_ANGLE_BYTE) {
                result = index
            }
        }
        return result
    }

    private inline fun hasUtf8Bom(length: Int, byteAt: (Int) -> Byte): Boolean =
        length >= BOM_LENGTH &&
            byteAt(0) == UTF8_BOM_0 &&
            byteAt(1) == UTF8_BOM_1 &&
            byteAt(2) == UTF8_BOM_2

    private fun isRootTagEndByte(b: Byte): Boolean =
        isXmlWhitespaceByte(b) || b == CLOSE_ANGLE_BYTE || b == SLASH_BYTE

    private fun isXmlWhitespaceByte(b: Byte): Boolean =
        b == SPACE_BYTE || b == TAB_BYTE || b == LF_BYTE || b == CR_BYTE
}
