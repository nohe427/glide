package com.bumptech.glide.core.load.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

public class BrowserFetchHeaderFilterTest {
    @Test
    public fun exactForbiddenHeadersAreRejectedCaseInsensitively() {
        val exactForbidden =
            listOf(
                "Accept-Charset",
                "accept-charset",
                "ACCEPT-ENCODING",
                "Accept-Encoding",
                "Access-Control-Request-Headers",
                "Access-Control-Request-Method",
                "Connection",
                "Content-Length",
                "Cookie",
                "cookie",
                "Cookie2",
                "Date",
                "DNT",
                "dnt",
                "Expect",
                "Host",
                "HOST",
                "Keep-Alive",
                "Origin",
                "Referer",
                "Set-Cookie",
                "TE",
                "Trailer",
                "Transfer-Encoding",
                "Upgrade",
                "User-Agent",
                "user-agent",
                "USER-AGENT",
                "Via",
            )

        for (header in exactForbidden) {
            assertTrue(
                BrowserFetchHeaderFilter.isForbiddenHeaderName(header),
                "Expected '$header' to be forbidden",
            )
            assertTrue(
                BrowserFetchHeaderFilter.isForbiddenHeaderName("  $header  "),
                "Expected padded '$header' to be forbidden",
            )
        }
    }

    @Test
    public fun forbiddenPrefixesAndBlankNamesAreRejected() {
        val prefixed =
            listOf(
                "Proxy-Authorization",
                "proxy-connection",
                "PROXY-Custom",
                "Sec-Fetch-Mode",
                "sec-ch-ua",
                "SEC-Custom-Header",
                "Access-Control-Request-Private-Network",
                "access-control-request-custom",
                "",
                "   ",
                "\t",
            )

        for (header in prefixed) {
            assertTrue(
                BrowserFetchHeaderFilter.isForbiddenHeaderName(header),
                "Expected '$header' to be forbidden",
            )
        }
    }

    @Test
    public fun safeCustomHeadersAreAllowedAndPreservedInOrder() {
        val safeHeaders =
            listOf(
                "Authorization",
                "Accept",
                "Accept-Language",
                "Cache-Control",
                "Content-Type",
                "If-None-Match",
                "X-Custom-Header",
                "X-Request-Id",
                "Range",
            )

        for (header in safeHeaders) {
            assertFalse(
                BrowserFetchHeaderFilter.isForbiddenHeaderName(header),
                "Expected '$header' to be allowed",
            )
        }

        val input =
            linkedMapOf(
                "User-Agent" to "GlideTest/1.0",
                "Authorization" to "Bearer secret-token",
                "Cookie" to "session=abc",
                "Accept" to "image/webp,*/*",
                "Sec-Fetch-Site" to "cross-site",
                "Proxy-Authorization" to "Basic xyz",
                "Origin" to "https://evil.example",
                "X-Custom-Header" to "custom-value",
                "Cache-Control" to "no-cache",
                "  " to "blank-key",
            )

        val filtered = BrowserFetchHeaderFilter.filterHeaders(input)

        assertEquals(
            listOf("Authorization", "Accept", "X-Custom-Header", "Cache-Control"),
            filtered.keys.toList(),
        )
        assertEquals("Bearer secret-token", filtered["Authorization"])
        assertEquals("image/webp,*/*", filtered["Accept"])
        assertEquals("custom-value", filtered["X-Custom-Header"])
        assertEquals("no-cache", filtered["Cache-Control"])
    }

    @Test
    public fun emptyHeaderMapReturnsEmptyMap() {
        assertTrue(BrowserFetchHeaderFilter.filterHeaders(emptyMap()).isEmpty())
    }
}
