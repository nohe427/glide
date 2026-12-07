package com.bumptech.glide.compose.resources

import com.bumptech.glide.core.load.CoreImageType
import com.bumptech.glide.core.load.resource.bitmap.CoreDefaultImageHeaderParser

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

    private val headerParser = CoreDefaultImageHeaderParser()

    fun isXmlVector(bytes: ByteArray): Boolean {
        val startOffset = utf8BomOffset(bytes)
        val endOffset = minOf(bytes.size, MAX_PROBE_BYTES)
        val isUnknownFormat =
            bytes.isNotEmpty() && headerParser.getType(bytes) == CoreImageType.UNKNOWN
        val result: Boolean
        if (!isUnknownFormat || startOffset >= endOffset) {
            result = false
        } else {
            val prefix = bytes.decodeToString(startIndex = startOffset, endIndex = endOffset)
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
            throw XmlVectorResourceException(
                "Compose XML vector DrawableResource ($resourceLabel) cannot be decoded as a " +
                    "raster image by GlideCore. Render it with painterResource(resource) or " +
                    "placeholder(resource) instead."
            )
        }
    }

    private fun skipXmlPrologue(text: String): Int {
        var index = 0
        while (index < text.length) {
            while (index < text.length && text[index].isWhitespace()) {
                index++
            }
            val next = advancePastPrologueToken(text, index) ?: break
            index = next
        }
        return index
    }

    private fun advancePastPrologueToken(text: String, index: Int): Int? =
        when {
            text.startsWith(XML_DECL_START, startIndex = index, ignoreCase = true) -> {
                val closeIdx =
                    text.indexOf(XML_DECL_END, startIndex = index + XML_DECL_START.length)
                if (closeIdx < 0) null else closeIdx + XML_DECL_END.length
            }
            text.startsWith(COMMENT_START, startIndex = index) -> {
                val closeIdx = text.indexOf(COMMENT_END, startIndex = index + COMMENT_START.length)
                if (closeIdx < 0) null else closeIdx + COMMENT_END.length
            }
            text.startsWith(DOCTYPE_START, startIndex = index, ignoreCase = true) -> {
                val closeIdx = text.indexOf('>', startIndex = index + DOCTYPE_START.length)
                if (closeIdx < 0) null else closeIdx + 1
            }
            else -> null
        }

    private fun matchesXmlTag(text: String, startIndex: Int, tag: String): Boolean {
        val nextIndex = startIndex + tag.length
        return text.startsWith(tag, startIndex = startIndex, ignoreCase = true) &&
            (nextIndex >= text.length || isXmlTagBoundary(text[nextIndex]))
    }

    private fun isXmlTagBoundary(ch: Char): Boolean =
        ch.isWhitespace() || ch == '>' || ch == '/' || ch == ':'
}
