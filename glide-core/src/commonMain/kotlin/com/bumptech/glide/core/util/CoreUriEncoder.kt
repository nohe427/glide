package com.bumptech.glide.core.util

/**
 * Pure-Kotlin UTF-8 RFC-3986 percent-encoder matching Android's `android.net.Uri.encode(String,
 * String)` byte-for-byte.
 *
 * Characters in `A-Z`, `a-z`, `0-9`, `"_-!.~'()*"`, and any character in `allow` are emitted
 * unencoded. All other characters are UTF-8 encoded as uppercase `%XX` hex escapes, with unpaired
 * UTF-16 surrogates replaced by `U+FFFD` (`%EF%BF%BD`).
 *
 * When every character in the input string is already allowed, the original [String] reference is
 * returned directly with zero allocations.
 */
internal object CoreUriEncoder {
    private const val DEFAULT_ALLOWED_CHARS = "_-!.~'()*"
    private val HEX_DIGITS = "0123456789ABCDEF".toCharArray()
    private const val NOT_FOUND = -1
    private const val INITIAL_EXTRA_CAPACITY = 16
    private const val ASCII_LIMIT = 0x80
    private const val TWO_BYTE_LIMIT = 0x800
    private const val HIGH_SURROGATE_BASE = 0xD800
    private const val LOW_SURROGATE_BASE = 0xDC00
    private const val SUPPLEMENTARY_OFFSET = 0x10000
    private const val SURROGATE_SHIFT = 10
    private const val UTF8_2BYTE_PREFIX = 0xC0
    private const val UTF8_3BYTE_PREFIX = 0xE0
    private const val UTF8_4BYTE_PREFIX = 0xF0
    private const val UTF8_CONT_PREFIX = 0x80
    private const val UTF8_CONT_MASK = 0x3F
    private const val SHIFT_6 = 6
    private const val SHIFT_12 = 12
    private const val SHIFT_18 = 18
    private const val REPLACEMENT_BYTE_1 = 0xEF
    private const val REPLACEMENT_BYTE_2 = 0xBF
    private const val REPLACEMENT_BYTE_3 = 0xBD
    private const val HIGH_NIBBLE_SHIFT = 4
    private const val LOW_NIBBLE_MASK = 0x0F

    fun encode(s: String, allow: String?): String {
        val length = s.length
        val firstDisallowed = findFirstDisallowed(s, length, allow)
        if (firstDisallowed == length) {
            return s
        }

        val encoded = StringBuilder(length + INITIAL_EXTRA_CAPACITY)
        if (firstDisallowed > 0) {
            encoded.append(s, 0, firstDisallowed)
        }

        var current = firstDisallowed
        while (current < length) {
            var nextAllowed = current + 1
            while (nextAllowed < length && !isAllowed(s[nextAllowed], allow)) {
                nextAllowed++
            }

            appendUtf8PercentEncoded(encoded, s, current, nextAllowed)
            current = nextAllowed
            if (current >= length) {
                break
            }

            var nextDisallowed = current
            while (nextDisallowed < length && isAllowed(s[nextDisallowed], allow)) {
                nextDisallowed++
            }
            encoded.append(s, current, nextDisallowed)
            current = nextDisallowed
        }

        return encoded.toString()
    }

    private fun findFirstDisallowed(s: String, length: Int, allow: String?): Int {
        for (i in 0 until length) {
            if (!isAllowed(s[i], allow)) {
                return i
            }
        }
        return length
    }

    private fun isAllowed(c: Char, allow: String?): Boolean =
        (c in 'A'..'Z') ||
            (c in 'a'..'z') ||
            (c in '0'..'9') ||
            DEFAULT_ALLOWED_CHARS.indexOf(c) != NOT_FOUND ||
            (allow != null && allow.indexOf(c) != NOT_FOUND)

    private fun appendUtf8PercentEncoded(out: StringBuilder, s: String, start: Int, end: Int) {
        var i = start
        while (i < end) {
            val c = s[i]
            val code = c.code
            when {
                code < ASCII_LIMIT -> appendPercentEncodedByte(out, code)
                code < TWO_BYTE_LIMIT -> {
                    appendPercentEncodedByte(out, UTF8_2BYTE_PREFIX or (code shr SHIFT_6))
                    appendPercentEncodedByte(out, UTF8_CONT_PREFIX or (code and UTF8_CONT_MASK))
                }
                c.isHighSurrogate() -> {
                    if (i + 1 < end && s[i + 1].isLowSurrogate()) {
                        val codePoint = toCodePoint(c, s[i + 1])
                        i++
                        appendFourByteUtf8(out, codePoint)
                    } else {
                        appendReplacementChar(out)
                    }
                }
                c.isLowSurrogate() -> appendReplacementChar(out)
                else -> {
                    appendPercentEncodedByte(out, UTF8_3BYTE_PREFIX or (code shr SHIFT_12))
                    appendPercentEncodedByte(
                        out,
                        UTF8_CONT_PREFIX or ((code shr SHIFT_6) and UTF8_CONT_MASK),
                    )
                    appendPercentEncodedByte(out, UTF8_CONT_PREFIX or (code and UTF8_CONT_MASK))
                }
            }
            i++
        }
    }

    private fun toCodePoint(high: Char, low: Char): Int =
        ((high.code - HIGH_SURROGATE_BASE) shl SURROGATE_SHIFT) +
            (low.code - LOW_SURROGATE_BASE) +
            SUPPLEMENTARY_OFFSET

    private fun appendFourByteUtf8(out: StringBuilder, codePoint: Int) {
        appendPercentEncodedByte(out, UTF8_4BYTE_PREFIX or (codePoint shr SHIFT_18))
        appendPercentEncodedByte(
            out,
            UTF8_CONT_PREFIX or ((codePoint shr SHIFT_12) and UTF8_CONT_MASK),
        )
        appendPercentEncodedByte(
            out,
            UTF8_CONT_PREFIX or ((codePoint shr SHIFT_6) and UTF8_CONT_MASK),
        )
        appendPercentEncodedByte(out, UTF8_CONT_PREFIX or (codePoint and UTF8_CONT_MASK))
    }

    private fun appendReplacementChar(out: StringBuilder) {
        appendPercentEncodedByte(out, REPLACEMENT_BYTE_1)
        appendPercentEncodedByte(out, REPLACEMENT_BYTE_2)
        appendPercentEncodedByte(out, REPLACEMENT_BYTE_3)
    }

    private fun appendPercentEncodedByte(out: StringBuilder, value: Int) {
        out.append('%')
        out.append(HEX_DIGITS[(value ushr HIGH_NIBBLE_SHIFT) and LOW_NIBBLE_MASK])
        out.append(HEX_DIGITS[value and LOW_NIBBLE_MASK])
    }
}
