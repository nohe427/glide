package com.bumptech.glide.compose.resources

import com.bumptech.glide.core.CoreRegistry
import com.bumptech.glide.core.load.CoreImageType
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.resource.bitmap.CoreDefaultImageHeaderParser
import kotlin.reflect.KClass
import okio.BufferedSource
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.buffer

private const val MAX_VECTOR_PROBE_BYTES = 2048L

/**
 * Exception reported inside [com.bumptech.glide.core.load.engine.CoreGlideException] when an XML
 * vector [org.jetbrains.compose.resources.DrawableResource] (`.xml` `<vector>` /
 * `<animated-vector>`) is passed as a raster `model` to `:glide-core`.
 *
 * XML vector drawables should be rendered directly via Compose Resources
 * (`painterResource(resource)` or `placeholder(resource)`).
 */
public class XmlVectorResourceException(message: String) : IllegalArgumentException(message)

internal object ComposeResourceFormatDetector {
    private const val MAX_PROBE_BYTES = 2048
    private const val UTF8_BOM_0: Byte = 0xEF.toByte()
    private const val UTF8_BOM_1: Byte = 0xBB.toByte()
    private const val UTF8_BOM_2: Byte = 0xBF.toByte()
    private const val UTF8_BOM_LENGTH = 3
    private const val XML_DECL_START = "<?xml"
    private const val XML_DECL_END = "?>"
    private const val COMMENT_START = "<!--"
    private const val COMMENT_END = "-->"
    private const val DOCTYPE_START = "<!DOCTYPE"
    private const val VECTOR_TAG = "<vector"
    private const val ANIMATED_VECTOR_TAG = "<animated-vector"

    fun isXmlVector(bytes: ByteArray): Boolean {
        val startOffset = utf8BomOffset(bytes)
        val endOffset = minOf(bytes.size, MAX_PROBE_BYTES)
        val isUnknownFormat =
            bytes.isNotEmpty() &&
                CoreDefaultImageHeaderParser().getType(bytes) == CoreImageType.UNKNOWN
        val result: Boolean
        if (!isUnknownFormat || startOffset >= endOffset) {
            result = false
        } else {
            val prefix =
                bytes.decodeToString(
                    startIndex = startOffset,
                    endIndex = endOffset,
                    throwOnInvalidSequence = false,
                )
            val rootTagOffset = skipXmlPrologue(prefix)
            result =
                rootTagOffset < prefix.length &&
                    (matchesXmlTag(prefix, rootTagOffset, VECTOR_TAG) ||
                        matchesXmlTag(prefix, rootTagOffset, ANIMATED_VECTOR_TAG))
        }
        return result
    }

    private fun utf8BomOffset(bytes: ByteArray): Int {
        val hasBom =
            bytes.size >= UTF8_BOM_LENGTH &&
                bytes[0] == UTF8_BOM_0 &&
                bytes[1] == UTF8_BOM_1 &&
                bytes[2] == UTF8_BOM_2
        return if (hasBom) UTF8_BOM_LENGTH else 0
    }

    fun requireRasterBytes(bytes: ByteArray, resourceLabel: String) {
        if (bytes.isEmpty()) {
            throw IllegalArgumentException(
                "Compose resource '$resourceLabel' returned an empty payload."
            )
        }
        if (isXmlVector(bytes)) {
            throwXmlVectorException(resourceLabel)
        }
    }

    private fun skipXmlPrologue(text: String): Int {
        var index = 0
        while (index < text.length) {
            while (index < text.length && text[index].isWhitespace()) {
                index++
            }
            val next = advancePastPrologueToken(text, index)
            if (next < 0) {
                break
            }
            index = next
        }
        return index
    }

    private fun advancePastPrologueToken(text: String, index: Int): Int =
        when {
            text.startsWith(XML_DECL_START, startIndex = index, ignoreCase = true) -> {
                val closeIdx =
                    text.indexOf(
                        XML_DECL_END,
                        startIndex = index + XML_DECL_START.length,
                        ignoreCase = false,
                    )
                if (closeIdx < 0) -1 else closeIdx + XML_DECL_END.length
            }
            text.startsWith(COMMENT_START, startIndex = index, ignoreCase = false) -> {
                val closeIdx =
                    text.indexOf(
                        COMMENT_END,
                        startIndex = index + COMMENT_START.length,
                        ignoreCase = false,
                    )
                if (closeIdx < 0) -1 else closeIdx + COMMENT_END.length
            }
            text.startsWith(DOCTYPE_START, startIndex = index, ignoreCase = true) -> {
                val closeIdx =
                    text.indexOf('>', startIndex = index + DOCTYPE_START.length, ignoreCase = false)
                if (closeIdx < 0) -1 else closeIdx + 1
            }
            else -> -1
        }

    private fun matchesXmlTag(text: String, startIndex: Int, tag: String): Boolean {
        val nextIndex = startIndex + tag.length
        return text.startsWith(tag, startIndex = startIndex, ignoreCase = true) &&
            (nextIndex >= text.length || isXmlTagBoundary(text[nextIndex]))
    }

    private fun isXmlTagBoundary(ch: Char): Boolean =
        ch.isWhitespace() || ch == '>' || ch == '/' || ch == ':'

    fun looksLikeXmlVectorSource(source: BufferedSource): Boolean =
        try {
            val peeked = source.peek()
            if (peeked.exhausted()) {
                false
            } else {
                peeked.request(MAX_VECTOR_PROBE_BYTES)
                val available = minOf(MAX_VECTOR_PROBE_BYTES, peeked.buffer.size)
                isXmlVector(peeked.readByteArray(available))
            }
        } catch (_: IOException) {
            false
        }
}

internal fun <R : Any> registerXmlVectorDecoders(
    registry: CoreRegistry,
    resourceClass: KClass<R>,
    fileSystem: FileSystem,
) {
    registry.append(BufferedSource::class, resourceClass, XmlVectorBufferedSourceDecoder())
    registry.append(Path::class, resourceClass, XmlVectorPathDecoder(fileSystem))
}

internal class XmlVectorBufferedSourceDecoder<R : Any> : CoreResourceDecoder<BufferedSource, R> {
    override fun handles(source: BufferedSource, options: CoreOptions): Boolean =
        ComposeResourceFormatDetector.looksLikeXmlVectorSource(source)

    override fun decode(
        source: BufferedSource,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreResource<R>? = throwXmlVectorException(null)
}

internal class XmlVectorPathDecoder<R : Any>(private val fileSystem: FileSystem) :
    CoreResourceDecoder<Path, R> {
    override fun handles(source: Path, options: CoreOptions): Boolean =
        try {
            val buffered = fileSystem.source(source).buffer()
            try {
                ComposeResourceFormatDetector.looksLikeXmlVectorSource(buffered)
            } finally {
                buffered.close()
            }
        } catch (_: IOException) {
            false
        }

    override fun decode(
        source: Path,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreResource<R>? = throwXmlVectorException(null)
}

private fun throwXmlVectorException(resourceLabel: String?): Nothing {
    val detail = if (resourceLabel != null) " ($resourceLabel)" else ""
    throw XmlVectorResourceException(
        "Compose XML vector DrawableResource$detail cannot be decoded as a raster image by " +
            "GlideCore. Render it with painterResource(resource) or placeholder(resource) " +
            "instead."
    )
}
