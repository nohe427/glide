package com.bumptech.glide.core.load.model

import kotlin.io.encoding.Base64

/**
 * Multiplatform parser and Base64 decoder for `data:image/...;base64,...` RFC 2397 Data URLs.
 *
 * Tolerates ASCII whitespace (spaces, tabs, CR, LF) and optional `=` padding to match Android's
 * `android.util.Base64.DEFAULT`, while strictly rejecting non-whitespace invalid Base64 characters.
 */
public object CoreDataUrlLoader {
    /** Required URI prefix for image data URLs. */
    public const val DATA_SCHEME_IMAGE: String = "data:image"

    /** Required encoding suffix before the comma separator. */
    public const val BASE64_TAG: String = ";base64"

    private val BASE64_DECODER: Base64 =
        Base64.Default.withPadding(Base64.PaddingOption.PRESENT_OPTIONAL)

    /** Returns `true` if [model] starts with [DATA_SCHEME_IMAGE]. */
    public fun handles(model: String): Boolean = model.startsWith(DATA_SCHEME_IMAGE)

    /**
     * Validates and decodes the Base64 payload of [dataUrl].
     *
     * @throws IllegalArgumentException if [dataUrl] is not a valid Base64 image data URL or
     *   contains invalid Base64 data.
     */
    public fun decode(dataUrl: String): ByteArray {
        require(dataUrl.startsWith(DATA_SCHEME_IMAGE)) { "Not a valid image data URL." }

        val commaIndex = dataUrl.indexOf(',')
        require(commaIndex != -1) { "Missing comma in data URL." }

        val beforeComma = dataUrl.substring(0, commaIndex)
        require(beforeComma.endsWith(BASE64_TAG)) { "Not a base64 image data URL." }

        val afterComma = dataUrl.substring(commaIndex + 1)
        val cleaned = stripAsciiWhitespace(afterComma)
        return BASE64_DECODER.decode(cleaned)
    }

    private fun stripAsciiWhitespace(input: String): String {
        var firstWhitespace = -1
        for (i in input.indices) {
            if (isAsciiWhitespace(input[i])) {
                firstWhitespace = i
                break
            }
        }
        if (firstWhitespace == -1) {
            return input
        }

        val sb = StringBuilder(input.length)
        if (firstWhitespace > 0) {
            sb.append(input, 0, firstWhitespace)
        }
        for (i in firstWhitespace + 1 until input.length) {
            val c = input[i]
            if (!isAsciiWhitespace(c)) {
                sb.append(c)
            }
        }
        return sb.toString()
    }

    private fun isAsciiWhitespace(c: Char): Boolean =
        c == ' ' || c == '\n' || c == '\r' || c == '\t'
}
