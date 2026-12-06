package com.bumptech.glide.core.load.model

import com.bumptech.glide.core.load.engine.cache.Sha256Digest
import com.bumptech.glide.core.util.CoreUriEncoder
import com.bumptech.glide.core.util.sha256BytesToHex
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@Suppress("TooManyFunctions")
public class CoreModelPrimitivesTest {
    @Test
    public fun glideUrlRejectsEmptyUrl() {
        assertFailsWith<IllegalArgumentException> { CoreGlideUrl("") }
    }

    @Test
    public fun glideUrlFastPathPreservesReferenceAndAlreadyEncodedPercentSequences() {
        val safeAscii = "https://example.com/images/photo_1-2.jpg?w=100&h=200&q=80#top"
        assertSame(safeAscii, CoreGlideUrl(safeAscii).toStringUrl())

        val alreadyEncoded = "https://example.com/my%20photo%20%C3%A0.jpg?tag=a%2Fb"
        assertSame(alreadyEncoded, CoreGlideUrl(alreadyEncoded).toStringUrl())

        val issue2583 =
            "http://api.met.no/weatherapi/weathericon/1.1/?symbol=9;content_type=image/png"
        assertSame(issue2583, CoreGlideUrl(issue2583).toStringUrl())

        val ipv6 = "http://[2600:1f13:37c:1400:ba21:7165:5fc7:736e]/"
        assertSame(ipv6, CoreGlideUrl(ipv6).toStringUrl())
    }

    @Test
    public fun glideUrlEncodesUnicodeEmojiSpacesAndUnpairedSurrogates() {
        val issue133 =
            "http://www.commitstrip.com/wp-content/uploads/2014/07/" +
                "Excel-\u00E0-toutes-les-sauces-650-finalenglish.jpg"
        val issue133Expected =
            "http://www.commitstrip.com/wp-content/uploads/2014/07/" +
                "Excel-%C3%A0-toutes-les-sauces-650-finalenglish.jpg"
        assertEquals(issue133Expected, CoreGlideUrl(issue133).toStringUrl())

        val spacesAndCjk = "https://example.com/hello world/\u4E2D\u6587.png?k=v"
        assertEquals(
            "https://example.com/hello%20world/%E4%B8%AD%E6%96%87.png?k=v",
            CoreGlideUrl(spacesAndCjk).toStringUrl(),
        )

        val emoji = "https://example.com/\uD83D\uDE00-\uD83D\uDE80.png"
        assertEquals(
            "https://example.com/%F0%9F%98%80-%F0%9F%9A%80.png",
            CoreGlideUrl(emoji).toStringUrl(),
        )

        assertEquals(
            "https://example.com/%EF%BF%BD.png",
            CoreGlideUrl("https://example.com/\uD800.png").toStringUrl(),
        )
        assertEquals(
            "https://example.com/%EF%BF%BD.png",
            CoreGlideUrl("https://example.com/\uDC00.png").toStringUrl(),
        )
        assertEquals(
            "%EF%BF%BD%EF%BF%BD",
            CoreUriEncoder.encode("\uDE00\uD83D", CoreGlideUrl.ALLOWED_URI_CHARS),
        )
    }

    @Test
    public fun glideUrlEqualityHashCodeAndDiskCacheKey() {
        val headersA = CoreLazyHeaders.Builder().addHeader("Authorization", "Bearer a").build()
        val headersB = CoreLazyHeaders.Builder().addHeader("Authorization", "Bearer b").build()

        val u1 = CoreGlideUrl("https://example.com/a.png", headersA)
        val u2 = CoreGlideUrl("https://example.com/a.png", headersA)
        val u3 = CoreGlideUrl("https://example.com/a.png", headersB)
        val u4 = CoreGlideUrl("https://example.com/b.png", headersA)

        assertEquals(u1, u2)
        assertEquals(u1.hashCode(), u2.hashCode())
        assertNotEquals(u1, u3)
        assertNotEquals(u1, u4)
        assertEquals("https://example.com/a.png", u1.getCacheKey())
        assertEquals("https://example.com/a.png", u1.toString())
        assertEquals("Bearer a", u1.getHeaders()["Authorization"])

        // Disk cache key uses raw cacheKey UTF-8 bytes without headers.
        val d1 = Sha256Digest().apply { u1.updateDiskCacheKey(this) }.digest()
        val d3 = Sha256Digest().apply { u3.updateDiskCacheKey(this) }.digest()
        val expected = Sha256Digest().apply { updateUtf8("https://example.com/a.png") }.digest()
        assertEquals(sha256BytesToHex(expected), sha256BytesToHex(d1))
        assertEquals(sha256BytesToHex(d1), sha256BytesToHex(d3))
    }

    @Test
    public fun lazyHeadersSanitizeUserAgentHandlesInvalidControlAndNonAsciiChars() {
        assertNull(CoreLazyHeaders.Builder.sanitizeUserAgent(null))
        assertEquals("", CoreLazyHeaders.Builder.sanitizeUserAgent(""))
        assertEquals("  \t", CoreLazyHeaders.Builder.sanitizeUserAgent("  \t"))

        val valid = "Dalvik/2.1.0 (Linux; U; Android 5.0; P98 4G(A8H8) Build/LRX21M)"
        assertEquals(valid, CoreLazyHeaders.Builder.sanitizeUserAgent(valid))

        val invalid = "Dalvik/2.1.0 (Linux; U; Android 5.0; P98 4G八核版(A8H8) Build/LRX21M)"
        val sanitized = "Dalvik/2.1.0 (Linux; U; Android 5.0; P98 4G???(A8H8) Build/LRX21M)"
        assertEquals(sanitized, CoreLazyHeaders.Builder.sanitizeUserAgent(invalid))

        assertEquals("?a?\tb?", CoreLazyHeaders.Builder.sanitizeUserAgent("\u0000a\u001f\tb\u007f"))
    }

    @Test
    public fun lazyHeadersBuilderEagerLazyMultiValueCopyOnModifyAndUserAgentOverride() {
        assertTrue(CoreHeaders.NONE.getHeaders().isEmpty())

        val builder = CoreLazyHeaders.Builder()
        builder.addHeader("key", "first")
        builder.addHeader("key", CoreLazyHeaderFactory { "second" })
        builder.addHeader("otherKey", "otherValue")
        val first = builder.build()

        // Mutating builder after build() must not affect first snapshot.
        builder.addHeader("key", "third")
        builder.setHeader("otherKey", "replaced")
        val second = builder.build()

        assertEquals("first,second", first.getHeaders()["key"])
        assertEquals("otherValue", first.getHeaders()["otherKey"])
        assertEquals("first,second,third", second.getHeaders()["key"])
        assertEquals("replaced", second.getHeaders()["otherKey"])

        // setHeader(null) removes key.
        builder.setHeader("key", null as String?)
        assertFalse(builder.build().getHeaders().containsKey("key"))

        // Null and empty factories are skipped cleanly without trailing commas.
        val filtered =
            CoreLazyHeaders.Builder()
                .addHeader("onlyNull", CoreLazyHeaderFactory { null })
                .addHeader("onlyEmpty", CoreLazyHeaderFactory { "" })
                .addHeader("mixed", CoreLazyHeaderFactory { null })
                .addHeader("mixed", CoreLazyHeaderFactory { "value" })
                .addHeader("mixed", CoreLazyHeaderFactory { "" })
                .build()
                .getHeaders()
        assertFalse(filtered.containsKey("onlyNull"))
        assertFalse(filtered.containsKey("onlyEmpty"))
        assertEquals("value", filtered["mixed"])

        // Case-insensitive default User-Agent replacement then append.
        val uaBuilder = CoreLazyHeaders.Builder()
        uaBuilder.addHeader("user-agent", "custom-1")
        val ua1 = uaBuilder.build().getHeaders()
        assertEquals("custom-1", ua1["user-agent"])
        assertFalse(ua1.containsKey("User-Agent"))

        uaBuilder.addHeader("user-agent", "custom-2")
        assertEquals("custom-1,custom-2", uaBuilder.build().getHeaders()["user-agent"])
    }

    @Test
    public fun lazyHeadersEqualityAndHashCode() {
        val h1 = CoreLazyHeaders.Builder().addHeader("a", "1").addHeader("b", "2").build()
        val h2 = CoreLazyHeaders.Builder().addHeader("b", "2").addHeader("a", "1").build()
        val h3 = CoreLazyHeaders.Builder().addHeader("a", "1").addHeader("b", "3").build()

        assertEquals(h1, h2)
        assertEquals(h1.hashCode(), h2.hashCode())
        assertNotEquals(h1, h3)
    }

    @Test
    public fun dataUrlLoaderHandlesAndDecodesValidPayloads() {
        assertTrue(CoreDataUrlLoader.handles(VALID_PNG_DATA_URL))
        assertFalse(CoreDataUrlLoader.handles("test"))
        assertFalse(CoreDataUrlLoader.handles("http://google.com"))
        assertFalse(CoreDataUrlLoader.handles("data:text/plain;base64,SGVsbG8="))

        val decodedPng = CoreDataUrlLoader.decode(VALID_PNG_DATA_URL)
        assertEquals(PNG_EXPECTED_SIZE, decodedPng.size)
        // Verify PNG magic header: 89 50 4E 47 0D 0A 1A 0A
        assertContentEquals(PNG_MAGIC_BYTES, decodedPng.copyOfRange(0, PNG_MAGIC_BYTES.size))

        // Whitespace and CRLF newlines matching android.util.Base64.DEFAULT.
        val withWhitespace = buildString {
            append("data:image/png;base64,  SGVs")
            append('\r')
            append('\n')
            append("bG8g")
            append('\t')
            append("V29y")
            append('\n')
            append(" bGQ= ")
            append('\r')
            append('\n')
        }
        assertEquals("Hello World", CoreDataUrlLoader.decode(withWhitespace).decodeToString())

        // Unpadded Base64 matching android.util.Base64.DEFAULT.
        val unpadded = "data:image/gif;base64,SGVsbG8"
        assertEquals("Hello", CoreDataUrlLoader.decode(unpadded).decodeToString())

        // Empty payload decodes to empty ByteArray.
        assertEquals(0, CoreDataUrlLoader.decode("data:image/png;base64,").size)
    }

    @Test
    public fun dataUrlLoaderRejectsMalformedUrlsAndInvalidBase64() {
        assertFailsWith<IllegalArgumentException> { CoreDataUrlLoader.decode("http://example.com") }
        assertFailsWith<IllegalArgumentException> {
            CoreDataUrlLoader.decode("data:image/png;base64=NOT_COMMA")
        }
        assertFailsWith<IllegalArgumentException> {
            CoreDataUrlLoader.decode("data:image/png;base32,AAAA")
        }
        assertFailsWith<IllegalArgumentException> {
            CoreDataUrlLoader.decode("data:image/png;base64,!!!invalid!!!")
        }
        assertFailsWith<IllegalArgumentException> {
            CoreDataUrlLoader.decode("data:image/png;base64,A")
        }
    }

    private companion object {
        // 1x1 transparent PNG (70 bytes).
        private const val VALID_PNG_DATA_URL =
            "data:image/png;base64," +
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9aw" +
                "AAAABJRU5ErkJggg=="
        private const val PNG_EXPECTED_SIZE = 70
        private val PNG_MAGIC_BYTES =
            byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    }
}
