package com.bumptech.glide.samples.kmpflickr.api

/** Exception thrown when Flickr REST API HTTP execution or JSON parsing fails. */
class FlickrApiException(
    message: String,
    val apiErrorCode: Int? = null,
    val httpStatusCode: Int? = null,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * Pure-KMP parser turning Flickr REST API responses (`jsonFlickrApi(...)` JSONP wrapper or raw JSON
 * `{"photos":{"photo":[...]}}`) into a list of [FlickrPhoto] objects, matching legacy
 * `:samples:flickr`'s `PhotoJsonStringParser`.
 */
class PhotoJsonStringParser {
    /**
     * Parses [response] into deduplicated [FlickrPhoto] entries preserving first occurrence order,
     * or throws [FlickrApiException] if invalid.
     */
    fun parse(response: String): List<FlickrPhoto> {
        val jsonPayload = unwrapJsonFlickrApi(response)
        val rootValue = KmpJsonReader(jsonPayload).parseDocument()
        val photoArray = extractPhotoArray(rootValue)
        val photoCount = photoArray.items.size
        if (photoCount == 0) {
            return emptyList()
        }
        val results = ArrayList<FlickrPhoto>(photoCount)
        val seenIds =
            if (photoCount > 1) HashSet<String>(expectedHashSetCapacity(photoCount)) else null
        for ((index, element) in photoArray.items.withIndex()) {
            val photoObj =
                element as? JsonValue.Obj
                    ?: throw FlickrApiException("Expected photo object at index $index")
            val photo = parsePhoto(photoObj, index)
            if (seenIds == null || seenIds.add(photo.id)) {
                results.add(photo)
            }
        }
        return results
    }

    @Suppress("ThrowsCount")
    private fun extractPhotoArray(rootValue: JsonValue): JsonValue.Arr {
        val rootObject =
            rootValue as? JsonValue.Obj
                ?: throw FlickrApiException("Expected Flickr JSON root object")

        if (rootObject.stringOrNull("stat") == "fail") {
            val code = rootObject.intOrNull("code")
            val message = rootObject.stringOrNull("message") ?: "Flickr API returned stat=fail"
            throw FlickrApiException(message = message, apiErrorCode = code)
        }

        val photosObj =
            rootObject["photos"] as? JsonValue.Obj
                ?: throw FlickrApiException("Missing 'photos' object in Flickr response")
        return photosObj["photo"] as? JsonValue.Arr
            ?: throw FlickrApiException("Missing 'photos.photo' array in Flickr response")
    }

    private fun parsePhoto(obj: JsonValue.Obj, index: Int): FlickrPhoto =
        FlickrPhoto(
            id = obj.requireScalarString("id", index),
            owner = obj.requireScalarString("owner", index),
            title = obj.optionalScalarString("title") ?: "",
            server = obj.requireScalarString("server", index),
            farm = obj.requireScalarString("farm", index),
            secret = obj.requireScalarString("secret", index),
        )

    private fun unwrapJsonFlickrApi(rawResponse: String): String {
        val trimmed = rawResponse.trim()
        if (trimmed.isEmpty()) {
            throw FlickrApiException("Empty Flickr API response")
        }
        if (!trimmed.startsWith(JSONP_PREFIX)) {
            return trimmed
        }
        val withoutSemicolon =
            if (trimmed.endsWith(JSONP_SUFFIX_SEMICOLON)) {
                trimmed.dropLast(1).trimEnd()
            } else {
                trimmed
            }
        if (!withoutSemicolon.endsWith(JSONP_SUFFIX)) {
            throw FlickrApiException("Malformed jsonFlickrApi(...) wrapper")
        }
        return withoutSemicolon.substring(JSONP_PREFIX.length, withoutSemicolon.length - 1).trim()
    }

    private companion object {
        private const val JSONP_PREFIX = "jsonFlickrApi("
        private const val JSONP_SUFFIX = ")"
        private const val JSONP_SUFFIX_SEMICOLON = ");"
    }
}

private sealed interface JsonValue {
    class Obj(val entries: Map<String, JsonValue>) : JsonValue {
        operator fun get(key: String): JsonValue? = entries[key]

        fun stringOrNull(key: String): String? =
            when (val value = entries[key]) {
                is Str -> value.value
                is Num -> value.raw
                else -> null
            }

        fun intOrNull(key: String): Int? =
            when (val value = entries[key]) {
                is Num -> value.raw.toIntOrNull()
                is Str -> value.value.toIntOrNull()
                else -> null
            }

        fun optionalScalarString(key: String): String? =
            when (val value = entries[key]) {
                null,
                Null -> null
                is Str -> value.value
                is Num -> value.raw
                is Bool -> value.value.toString()
                is Obj,
                is Arr -> throw FlickrApiException("Expected scalar for '$key'")
            }

        fun requireScalarString(key: String, photoIndex: Int): String =
            optionalScalarString(key)
                ?: throw FlickrApiException(
                    "Missing required field '$key' in photo at index $photoIndex"
                )
    }

    class Arr(val items: List<JsonValue>) : JsonValue

    class Str(val value: String) : JsonValue

    class Num(val raw: String) : JsonValue

    class Bool(val value: Boolean) : JsonValue

    data object Null : JsonValue
}

@Suppress("TooManyFunctions")
private class KmpJsonReader(private val input: String) {
    private var pos: Int = 0

    fun parseDocument(): JsonValue {
        skipWhitespace()
        val value = parseValue()
        skipWhitespace()
        if (pos < input.length) {
            throw FlickrApiException("Unexpected trailing character '${input[pos]}' at index $pos")
        }
        return value
    }

    private fun parseValue(): JsonValue {
        skipWhitespace()
        if (pos >= input.length) {
            throw FlickrApiException("Unexpected end of JSON input at index $pos")
        }
        return when (val ch = input[pos]) {
            '{' -> parseObject()
            '[' -> parseArray()
            '"' -> JsonValue.Str(parseString())
            't' -> parseLiteral("true", JsonValue.Bool(true))
            'f' -> parseLiteral("false", JsonValue.Bool(false))
            'n' -> parseLiteral("null", JsonValue.Null)
            '-',
            in '0'..'9' -> parseNumber()
            else -> throw FlickrApiException("Unexpected character '$ch' at index $pos")
        }
    }

    private fun parseObject(): JsonValue.Obj {
        expectChar('{')
        skipWhitespace()
        val entries = LinkedHashMap<String, JsonValue>()
        if (peekChar() == '}') {
            pos++
            return JsonValue.Obj(entries)
        }
        while (true) {
            skipWhitespace()
            if (peekChar() != '"') {
                throw FlickrApiException("Expected string key in JSON object at index $pos")
            }
            val key = parseString()
            skipWhitespace()
            expectChar(':')
            val value = parseValue()
            entries[key] = value
            skipWhitespace()
            when (val next = peekChar()) {
                ',' -> pos++
                '}' -> {
                    pos++
                    return JsonValue.Obj(entries)
                }
                else ->
                    throw FlickrApiException(
                        "Expected ',' or '}' in JSON object at index $pos, found $next"
                    )
            }
        }
    }

    private fun parseArray(): JsonValue.Arr {
        expectChar('[')
        skipWhitespace()
        val items = ArrayList<JsonValue>()
        if (peekChar() == ']') {
            pos++
            return JsonValue.Arr(items)
        }
        while (true) {
            items.add(parseValue())
            skipWhitespace()
            when (val next = peekChar()) {
                ',' -> pos++
                ']' -> {
                    pos++
                    return JsonValue.Arr(items)
                }
                else ->
                    throw FlickrApiException(
                        "Expected ',' or ']' in JSON array at index $pos, found $next"
                    )
            }
        }
    }

    private fun parseString(): String {
        expectChar('"')
        val sb = StringBuilder()
        while (pos < input.length) {
            val ch = input[pos++]
            when (ch) {
                '"' -> return sb.toString()
                '\\' -> sb.append(parseEscapeSequence())
                else -> {
                    if (ch.code < MIN_UNESCAPED_CHAR_CODE) {
                        throw FlickrApiException("Unescaped control character in JSON string")
                    }
                    sb.append(ch)
                }
            }
        }
        throw FlickrApiException("Unterminated JSON string")
    }

    private fun parseEscapeSequence(): Char {
        if (pos >= input.length) {
            throw FlickrApiException("Unterminated escape sequence in JSON string")
        }
        return when (val escaped = input[pos++]) {
            '"' -> '"'
            '\\' -> '\\'
            '/' -> '/'
            'b' -> '\b'
            'f' -> '\u000C'
            'n' -> '\n'
            'r' -> '\r'
            't' -> '\t'
            'u' -> parseUnicodeEscape()
            else -> throw FlickrApiException("Invalid JSON escape '\\$escaped'")
        }
    }

    private fun parseUnicodeEscape(): Char {
        if (pos + UNICODE_HEX_DIGITS > input.length) {
            throw FlickrApiException("Incomplete unicode escape sequence")
        }
        var code = 0
        repeat(UNICODE_HEX_DIGITS) {
            val ch = input[pos++]
            val digit = hexDigitValue(ch)
            if (digit < 0) {
                throw FlickrApiException("Invalid hex digit '$ch' in unicode escape")
            }
            code = (code shl HEX_BITS_PER_DIGIT) or digit
        }
        return code.toChar()
    }

    private fun parseNumber(): JsonValue.Num {
        val start = pos
        if (peekChar() == '-') {
            pos++
        }
        consumeDigits(required = true)
        if (peekChar() == '.') {
            pos++
            consumeDigits(required = true)
        }
        if (peekChar() == 'e' || peekChar() == 'E') {
            pos++
            if (peekChar() == '+' || peekChar() == '-') {
                pos++
            }
            consumeDigits(required = true)
        }
        return JsonValue.Num(input.substring(start, pos))
    }

    private fun consumeDigits(required: Boolean) {
        val start = pos
        while (pos < input.length && input[pos] in '0'..'9') {
            pos++
        }
        if (required && pos == start) {
            throw FlickrApiException("Expected numeric digit at index $pos")
        }
    }

    private fun parseLiteral(expected: String, result: JsonValue): JsonValue {
        if (!input.startsWith(expected, startIndex = pos)) {
            throw FlickrApiException("Invalid JSON literal at index $pos")
        }
        pos += expected.length
        return result
    }

    private fun expectChar(expected: Char) {
        if (pos >= input.length || input[pos] != expected) {
            val found = if (pos < input.length) "'${input[pos]}'" else "EOF"
            throw FlickrApiException("Expected '$expected' at index $pos, found $found")
        }
        pos++
    }

    private fun peekChar(): Char? = if (pos < input.length) input[pos] else null

    private fun skipWhitespace() {
        while (pos < input.length && input[pos].isJsonWhitespace()) {
            pos++
        }
    }

    private fun Char.isJsonWhitespace(): Boolean =
        this == ' ' || this == '\t' || this == '\n' || this == '\r'

    private fun hexDigitValue(ch: Char): Int =
        when (ch) {
            in '0'..'9' -> ch - '0'
            in 'a'..'f' -> ch - 'a' + HEX_ALPHA_OFFSET
            in 'A'..'F' -> ch - 'A' + HEX_ALPHA_OFFSET
            else -> -1
        }

    private companion object {
        private const val MIN_UNESCAPED_CHAR_CODE = 0x20
        private const val UNICODE_HEX_DIGITS = 4
        private const val HEX_BITS_PER_DIGIT = 4
        private const val HEX_ALPHA_OFFSET = 10
    }
}
