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
private const val BASE_DOCUMENT_BYTE_SIZE = 64
private const val ESTIMATED_BYTES_PER_ELEMENT = 64
private const val UTF8_BOM_0 = 0xEF.toByte()
private const val UTF8_BOM_1 = 0xBB.toByte()
private const val UTF8_BOM_2 = 0xBF.toByte()
private const val BOM_LENGTH = 3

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
    ): CoreResource<SvgDocument> = decodeSvgXml(source.readUtf8(), width, height)
}

/** [CoreResourceDecoder] decoding [ByteArray] SVG payloads into aspect-sized [SvgDocument]s. */
class SvgByteArrayDecoder : CoreResourceDecoder<ByteArray, SvgDocument> {
    override fun handles(source: ByteArray, options: CoreOptions): Boolean {
        val prefixLen = minOf(source.size, SVG_HEADER_PEEK_BYTES)
        return source.isNotEmpty() &&
            startsWithXmlTagMarker(source, prefixLen) &&
            SvgParser.looksLikeSvg(source.decodeToString(endIndex = prefixLen))
    }

    override fun decode(
        source: ByteArray,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreResource<SvgDocument> = decodeSvgXml(source.decodeToString(), width, height)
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
        val svgXml = readPathToBufferedSource(source).use { it.readUtf8() }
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

private fun decodeSvgXml(svgXml: String, width: Int, height: Int): CoreResource<SvgDocument> {
    val parsed = SvgParser.parse(svgXml)
    val (resolvedWidth, resolvedHeight) = SvgSizing.resolveDimensions(parsed, width, height)
    return SvgResource(parsed.withRenderSize(resolvedWidth, resolvedHeight))
}

private fun estimateDocumentByteSize(doc: SvgDocument): Int =
    maxOf(1, BASE_DOCUMENT_BYTE_SIZE + countElements(doc.elements) * ESTIMATED_BYTES_PER_ELEMENT)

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
    try {
        val peek = source.peek()
        val probe = ByteArray(SVG_SNIFF_PROBE_BYTES)
        val probeRead = readUpTo(peek, probe, offset = 0, limit = probe.size)
        if (probeRead <= 0 || !startsWithXmlTagMarker(probe, probeRead)) {
            false
        } else {
            val fullHeader = ByteArray(SVG_HEADER_PEEK_BYTES)
            probe.copyInto(fullHeader, destinationOffset = 0, startIndex = 0, endIndex = probeRead)
            val totalRead =
                probeRead +
                    readUpTo(
                        source = peek,
                        dst = fullHeader,
                        offset = probeRead,
                        limit = fullHeader.size - probeRead,
                    )
            SvgParser.looksLikeSvg(fullHeader.decodeToString(endIndex = totalRead))
        }
    } catch (_: IOException) {
        false
    }

private fun readUpTo(source: BufferedSource, dst: ByteArray, offset: Int, limit: Int): Int {
    var total = 0
    while (total < limit) {
        val read = source.read(dst, offset + total, limit - total)
        if (read == -1) {
            break
        }
        total += read
    }
    return total
}

private fun startsWithXmlTagMarker(bytes: ByteArray, length: Int): Boolean {
    var i = if (hasUtf8Bom(bytes, length)) BOM_LENGTH else 0
    while (i < length && isXmlWhitespaceByte(bytes[i])) {
        i++
    }
    return i < length && bytes[i] == '<'.code.toByte()
}

private fun hasUtf8Bom(bytes: ByteArray, length: Int): Boolean =
    length >= BOM_LENGTH &&
        bytes[0] == UTF8_BOM_0 &&
        bytes[1] == UTF8_BOM_1 &&
        bytes[2] == UTF8_BOM_2

private fun isXmlWhitespaceByte(b: Byte): Boolean =
    b == ' '.code.toByte() ||
        b == '\t'.code.toByte() ||
        b == '\n'.code.toByte() ||
        b == '\r'.code.toByte()
