package com.bumptech.glide.samples.kmpsvg.svg

private const val MAX_XML_DEPTH = 256
private const val HEX_ENTITY_RADIX = 16
private const val DEC_ENTITY_RADIX = 10
private const val MAX_UNICODE_CODEPOINT = 0x10FFFF
private const val BMP_LIMIT = 0x10000
private const val HIGH_SURROGATE_BASE = 0xD800
private const val LOW_SURROGATE_BASE = 0xDC00
private const val SURROGATE_SHIFT = 10
private const val LOW_TEN_BITS_MASK = 0x3FF

internal data class XmlOpenTag(
    val name: String,
    val attributes: Map<String, String>,
    val selfClosing: Boolean,
)

/**
 * Pure-KMP streaming XML scanner supporting XML declarations, DOCTYPEs, comments, CDATA, single-
 * and double-quoted attributes, entity unescaping, and strict tag matching.
 */
@Suppress("TooManyFunctions")
internal class SvgXmlReader(private val src: String) {
    private var pos: Int = 0

    fun skipBomAndProlog() {
        if (src.startsWith("\uFEFF")) {
            pos = 1
        }
        skipProlog(allowDoctype = true)
        if (pos >= src.length) {
            throw SvgParseException("SVG document has no root element")
        }
    }

    fun skipTrailingMisc() {
        skipProlog(allowDoctype = false)
        if (pos < src.length) {
            throw SvgParseException("Unexpected trailing content after </svg> at index $pos")
        }
    }

    fun readOpenTag(): XmlOpenTag {
        requireXml(pos < src.length && src[pos] == '<') { "Expected '<' opening tag at index $pos" }
        pos++
        val name = readXmlName()
        val attributes = readAttributes(name)
        val selfClosing =
            if (pos < src.length && src[pos] == '/') {
                pos++
                requireXml(pos < src.length && src[pos] == '>') {
                    "Expected '>' after '/' in <$name>"
                }
                pos++
                true
            } else {
                requireXml(pos < src.length && src[pos] == '>') { "Expected '>' closing <$name>" }
                pos++
                false
            }
        return XmlOpenTag(name = name, attributes = attributes, selfClosing = selfClosing)
    }

    /**
     * Advances through comments, PIs, CDATA, and text inside an element until either a child `<tag`
     * (`null`) or closing `</name>` (returns `name`) is reached.
     */
    fun nextChildOrCloseTag(parentName: String): String? {
        while (pos < src.length) {
            skipWhitespace()
            if (pos >= src.length) {
                break
            }
            if (src[pos] != '<') {
                skipTextNode()
            } else {
                when {
                    src.startsWith("<!--", pos) -> skipDelimited("<!--", "-->", "comment")
                    src.startsWith("<?", pos) -> skipDelimited("<?", "?>", "processing instruction")
                    src.startsWith("<![CDATA[", pos) -> skipDelimited("<![CDATA[", "]]>", "CDATA")
                    src.startsWith("</", pos) -> return readClosingTagName()
                    else -> return null
                }
            }
        }
        throw SvgParseException("Unclosed <$parentName> element")
    }

    fun skipSubtree(tagName: String, depth: Int) {
        if (depth > MAX_XML_DEPTH) {
            throw SvgParseException("Maximum SVG XML nesting depth exceeded")
        }
        while (true) {
            val closeName = nextChildOrCloseTag(tagName)
            if (closeName != null) {
                verifyClosingTag(expected = tagName, actual = closeName)
                return
            }
            val child = readOpenTag()
            if (!child.selfClosing) {
                skipSubtree(child.name, depth + 1)
            }
        }
    }

    fun verifyClosingTag(expected: String, actual: String) {
        if (expected != actual) {
            throw SvgParseException("Mismatched closing tag </$actual>, expected </$expected>")
        }
    }

    private fun skipProlog(allowDoctype: Boolean) {
        while (pos < src.length) {
            skipWhitespace()
            when {
                src.startsWith("<!--", pos) -> skipDelimited("<!--", "-->", "comment")
                src.startsWith("<?", pos) -> skipDelimited("<?", "?>", "processing instruction")
                allowDoctype && src.startsWith("<!DOCTYPE", pos) -> skipDoctype()
                else -> return
            }
        }
    }

    private fun skipDelimited(startToken: String, endToken: String, label: String) {
        val end = src.indexOf(endToken, startIndex = pos + startToken.length)
        if (end < 0) {
            throw SvgParseException("Unclosed XML $label starting at index $pos")
        }
        pos = end + endToken.length
    }

    private fun skipDoctype() {
        pos += "<!DOCTYPE".length
        var bracketDepth = 0
        var quote: Char? = null
        while (pos < src.length) {
            if (quote != null) {
                if (src[pos++] == quote) {
                    quote = null
                }
            } else if (src.startsWith("<!--", pos)) {
                skipDelimited("<!--", "-->", "comment")
            } else if (src.startsWith("<?", pos)) {
                skipDelimited("<?", "?>", "processing instruction")
            } else {
                val ch = src[pos++]
                when {
                    ch == '"' || ch == '\'' -> quote = ch
                    ch == '[' -> bracketDepth++
                    ch == ']' -> bracketDepth = (bracketDepth - 1).coerceAtLeast(0)
                    ch == '>' && bracketDepth == 0 -> return
                }
            }
        }
        throw SvgParseException("Unclosed <!DOCTYPE declaration")
    }

    private fun skipTextNode() {
        while (pos < src.length && src[pos] != '<') {
            pos++
        }
    }

    private fun readClosingTagName(): String {
        pos += 2
        val name = readXmlName()
        skipWhitespace()
        if (pos >= src.length || src[pos] != '>') {
            throw SvgParseException("Expected '>' in closing tag </$name>")
        }
        pos++
        return name
    }

    private fun readAttributes(tagName: String): Map<String, String> {
        val attrs = LinkedHashMap<String, String>()
        var needSpace = false
        while (pos < src.length) {
            val hadSpace = skipWhitespace() > 0
            requireXml(pos < src.length) { "Unexpected EOF inside <$tagName>" }
            val ch = src[pos]
            if (ch == '>' || ch == '/') {
                break
            }
            requireXml(!needSpace || hadSpace) {
                "Missing whitespace between attributes in <$tagName>"
            }
            val attrName = readXmlName()
            skipWhitespace()
            requireXml(pos < src.length && src[pos] == '=') {
                "Expected '=' after attribute '$attrName' in <$tagName>"
            }
            pos++
            skipWhitespace()
            attrs[attrName] = readQuotedAttributeValue(attrName, tagName)
            needSpace = true
        }
        return attrs
    }

    private fun readQuotedAttributeValue(attrName: String, tagName: String): String {
        requireXml(pos < src.length && (src[pos] == '"' || src[pos] == '\'')) {
            "Expected quoted value for '$attrName' in <$tagName>"
        }
        val quote = src[pos++]
        val start = pos
        while (pos < src.length && src[pos] != quote) {
            requireXml(src[pos] != '<') {
                "Unescaped '<' inside attribute '$attrName' in <$tagName>"
            }
            pos++
        }
        requireXml(pos < src.length) { "Unclosed attribute value for '$attrName' in <$tagName>" }
        val raw = src.substring(start, pos)
        pos++
        return if ('&' in raw) unescapeXmlEntities(raw) else raw
    }

    private fun readXmlName(): String {
        val start = pos
        if (pos >= src.length || !isXmlNameStart(src[pos])) {
            throw SvgParseException("Expected XML identifier at index $pos")
        }
        pos++
        while (pos < src.length && isXmlNameChar(src[pos])) {
            pos++
        }
        return src.substring(start, pos)
    }

    private fun skipWhitespace(): Int {
        val start = pos
        while (pos < src.length && src[pos].isWhitespace()) {
            pos++
        }
        return pos - start
    }
}

private inline fun requireXml(condition: Boolean, message: () -> String) {
    if (!condition) {
        throw SvgParseException(message())
    }
}

private fun isXmlNameStart(ch: Char): Boolean = ch.isLetter() || ch == '_' || ch == ':'

private fun isXmlNameChar(ch: Char): Boolean =
    ch.isLetterOrDigit() || ch == '_' || ch == ':' || ch == '-' || ch == '.'

internal fun unescapeXmlEntities(raw: String): String {
    val out = StringBuilder(raw.length)
    var i = 0
    while (i < raw.length) {
        val ch = raw[i]
        if (ch != '&') {
            out.append(ch)
            i++
            continue
        }
        val semi = raw.indexOf(';', startIndex = i + 1)
        if (semi < 0) {
            throw SvgParseException("Unclosed XML entity in '$raw'")
        }
        val entity = raw.substring(i + 1, semi)
        appendEntityCodePoint(entity, out)
        i = semi + 1
    }
    return out.toString()
}

private fun appendEntityCodePoint(entity: String, out: StringBuilder) {
    when (entity) {
        "amp" -> out.append('&')
        "lt" -> out.append('<')
        "gt" -> out.append('>')
        "quot" -> out.append('"')
        "apos" -> out.append('\'')
        else -> appendNumericEntity(entity, out)
    }
}

private fun appendNumericEntity(entity: String, out: StringBuilder) {
    if (!entity.startsWith("#")) {
        throw SvgParseException("Unknown XML entity '&$entity;'")
    }
    val codePoint =
        if (entity.startsWith("#x") || entity.startsWith("#X")) {
            entity.substring(2).toIntOrNull(HEX_ENTITY_RADIX)
        } else {
            entity.substring(1).toIntOrNull(DEC_ENTITY_RADIX)
        }
    if (codePoint == null || codePoint <= 0 || codePoint > MAX_UNICODE_CODEPOINT) {
        throw SvgParseException("Invalid numeric XML entity '&$entity;'")
    }
    if (codePoint < BMP_LIMIT) {
        out.append(codePoint.toChar())
    } else {
        val offset = codePoint - BMP_LIMIT
        out.append((HIGH_SURROGATE_BASE + (offset ushr SURROGATE_SHIFT)).toChar())
        out.append((LOW_SURROGATE_BASE + (offset and LOW_TEN_BITS_MASK)).toChar())
    }
}
