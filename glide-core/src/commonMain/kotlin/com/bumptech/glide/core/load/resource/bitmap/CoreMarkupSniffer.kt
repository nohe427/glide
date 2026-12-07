package com.bumptech.glide.core.load.resource.bitmap

import okio.BufferedSource
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.buffer
import okio.use

private const val MARKUP_PEEK_BYTES = 128
private const val UTF8_BOM_LENGTH = 3
private const val UTF8_BOM_0 = 0xEF.toByte()
private const val UTF8_BOM_1 = 0xBB.toByte()
private const val UTF8_BOM_2 = 0xBF.toByte()
private const val BYTE_MASK = 0xFF
private val OPEN_ANGLE = '<'.code.toByte()
private val SPACE_BYTE = ' '.code.toByte()
private val TAB_BYTE = '\t'.code.toByte()
private val LF_BYTE = '\n'.code.toByte()
private val CR_BYTE = '\r'.code.toByte()

/**
 * Shared non-raster markup guard for default bitmap decoders across all KMP targets so un-rewound
 * [BufferedSource] streams (such as `okio.Buffer` from custom loaders) and `ByteArray` / `Path`
 * inputs containing XML/SVG/HTML are rejected in `handles()` before draining or platform decoding.
 */
internal object CoreMarkupSniffer {
    fun handlesNonMarkupBytes(source: ByteArray): Boolean =
        source.isNotEmpty() &&
            !looksLikeMarkupDocument(source, minOf(source.size, MARKUP_PEEK_BYTES))

    fun handlesNonMarkupSource(source: BufferedSource): Boolean =
        try {
            val peeked = source.peek()
            if (peeked.exhausted()) {
                false
            } else {
                peeked.request(MARKUP_PEEK_BYTES.toLong())
                val available = minOf(MARKUP_PEEK_BYTES.toLong(), peeked.buffer.size)
                val headerBytes = peeked.readByteArray(available)
                !looksLikeMarkupDocument(headerBytes)
            }
        } catch (_: IOException) {
            false
        }

    fun handlesNonMarkupPath(path: Path, fileSystem: FileSystem): Boolean =
        fileSystem.metadataOrNull(path)?.isRegularFile == true &&
            try {
                fileSystem.source(path).buffer().use(::handlesNonMarkupSource)
            } catch (_: IOException) {
                false
            }

    fun looksLikeMarkupDocument(bytes: ByteArray, length: Int = bytes.size): Boolean {
        var result = false
        if (length > 0) {
            var index = skipUtf8Bom(bytes, length)
            while (index < length && isAsciiWhitespace(bytes[index])) {
                index++
            }
            if (index + 1 < length && bytes[index] == OPEN_ANGLE) {
                val next = bytes[index + 1].toInt() and BYTE_MASK
                result =
                    next == '?'.code ||
                        next == '!'.code ||
                        next in 'A'.code..'Z'.code ||
                        next in 'a'.code..'z'.code
            }
        }
        return result
    }

    private fun isAsciiWhitespace(b: Byte): Boolean =
        b == SPACE_BYTE || b == TAB_BYTE || b == LF_BYTE || b == CR_BYTE

    private fun skipUtf8Bom(bytes: ByteArray, length: Int): Int {
        val hasBom =
            length >= UTF8_BOM_LENGTH &&
                bytes[0] == UTF8_BOM_0 &&
                bytes[1] == UTF8_BOM_1 &&
                bytes[2] == UTF8_BOM_2
        return if (hasBom) UTF8_BOM_LENGTH else 0
    }
}
