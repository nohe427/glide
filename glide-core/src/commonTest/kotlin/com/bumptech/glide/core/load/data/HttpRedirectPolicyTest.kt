package com.bumptech.glide.core.load.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

public class HttpRedirectPolicyTest {
    @Test
    public fun parseOriginHandlesDefaultPortsCaseIpv6AndUserinfo() {
        assertEquals(
            HttpRedirectPolicy.ParsedOrigin(scheme = "http", host = "example.com", port = 80),
            HttpRedirectPolicy.parseOrigin("HTTP://Example.COM/path?q=1#frag"),
        )
        assertEquals(
            HttpRedirectPolicy.ParsedOrigin(scheme = "http", host = "example.com", port = 80),
            HttpRedirectPolicy.parseOrigin("http://user:pass@example.com:80/a"),
        )
        assertEquals(
            HttpRedirectPolicy.ParsedOrigin(scheme = "https", host = "example.com", port = 443),
            HttpRedirectPolicy.parseOrigin("https://EXAMPLE.COM:443/b"),
        )
        assertEquals(
            HttpRedirectPolicy.ParsedOrigin(scheme = "http", host = "[::1]", port = 8080),
            HttpRedirectPolicy.parseOrigin("http://[::1]:8080/img.png"),
        )
        assertEquals(
            HttpRedirectPolicy.ParsedOrigin(scheme = "https", host = "[2001:db8::1]", port = 443),
            HttpRedirectPolicy.parseOrigin("https://[2001:DB8::1]/img.png"),
        )
        assertNull(HttpRedirectPolicy.parseOrigin(""))
        assertNull(HttpRedirectPolicy.parseOrigin("not-a-url"))
        assertNull(HttpRedirectPolicy.parseOrigin("http:///no-host"))
        assertNull(HttpRedirectPolicy.parseOrigin("http://example.com:99999/bad-port"))
        assertNull(HttpRedirectPolicy.parseOrigin("http://[::1/unclosed"))
    }

    @Test
    public fun isSameOriginMatchesSchemeHostCaseDefaultPortsAndIpv6() {
        assertTrue(
            HttpRedirectPolicy.isSameOrigin("http://Example.COM/a", "http://example.com:80/b")
        )
        assertTrue(
            HttpRedirectPolicy.isSameOrigin("https://example.com/a", "https://EXAMPLE.COM:443/b")
        )
        assertTrue(HttpRedirectPolicy.isSameOrigin("http://[::1]/a", "http://[::1]:80/b"))
        assertFalse(
            HttpRedirectPolicy.isSameOrigin("http://example.com/a", "https://example.com/a")
        )
        assertFalse(
            HttpRedirectPolicy.isSameOrigin("http://example.com/a", "http://example.com:8080/a")
        )
        assertFalse(
            HttpRedirectPolicy.isSameOrigin("https://a.example.com/1", "https://b.example.com/1")
        )
        assertFalse(HttpRedirectPolicy.isSameOrigin("http://[::1]:8080/a", "http://[::1]:8081/a"))
    }

    @Test
    public fun filterRedirectHeadersPreservesSameOriginAndStripsCrossOriginSensitiveHeaders() {
        val headers =
            mapOf(
                "authorization" to "Bearer secret",
                "PROXY-AUTHORIZATION" to "Basic cHJveHk=",
                "cOoKiE" to "sid=1",
                "cookie2" to "sid2=2",
                "X-Custom" to "keep-me",
                "Accept" to "image/*",
            )

        assertEquals(
            headers,
            HttpRedirectPolicy.filterRedirectHeaders(
                currentUrl = "https://cdn.example.com:443/a.png",
                redirectUrl = "https://CDN.EXAMPLE.COM/b.png",
                headers = headers,
            ),
        )

        val crossOrigin =
            HttpRedirectPolicy.filterRedirectHeaders(
                currentUrl = "https://cdn.example.com/a.png",
                redirectUrl = "https://other.example.net/b.png",
                headers = headers,
            )
        assertEquals(mapOf("X-Custom" to "keep-me", "Accept" to "image/*"), crossOrigin)
    }

    @Test
    public fun evaluateRedirectEnforcesFiveRedirectCapAndLoopDetection() {
        val headers = mapOf("Authorization" to "Bearer tok", "X-Tag" to "v1")

        // Redirect #0..#4 (5 hops) are allowed; #5 (6th redirect) aborts.
        var current = "https://origin.example.com/hop-0"
        val visited = hashSetOf(current)
        for (hop in 0 until HttpRedirectPolicy.MAX_REDIRECTS) {
            val next = "https://origin.example.com/hop-${hop + 1}"
            val decision =
                HttpRedirectPolicy.evaluateRedirect(
                    currentUrl = current,
                    redirectUrl = next,
                    redirectCount = hop,
                    visitedUrls = visited,
                    headers = headers,
                )
            val follow = assertIs<HttpRedirectPolicy.RedirectDecision.Follow>(decision)
            assertEquals(headers, follow.headers)
            visited.add(next)
            current = next
        }

        val capped =
            HttpRedirectPolicy.evaluateRedirect(
                currentUrl = current,
                redirectUrl = "https://origin.example.com/hop-overflow",
                redirectCount = HttpRedirectPolicy.MAX_REDIRECTS,
                visitedUrls = visited,
                headers = headers,
            )
        val abortCap = assertIs<HttpRedirectPolicy.RedirectDecision.Abort>(capped)
        assertTrue(abortCap.reason.contains("Too many"))

        // Direct self-loop aborts.
        val selfLoop =
            HttpRedirectPolicy.evaluateRedirect(
                currentUrl = "https://origin.example.com/loop",
                redirectUrl = "https://origin.example.com/loop",
                redirectCount = 0,
            )
        assertTrue(
            assertIs<HttpRedirectPolicy.RedirectDecision.Abort>(selfLoop)
                .reason
                .contains("re-direct loop")
        )

        // Multi-hop cycle (A -> B -> A) aborts via visitedUrls.
        val multiHopLoop =
            HttpRedirectPolicy.evaluateRedirect(
                currentUrl = "https://origin.example.com/b",
                redirectUrl = "https://origin.example.com/a",
                redirectCount = 1,
                visitedUrls = setOf("https://origin.example.com/a", "https://origin.example.com/b"),
            )
        assertTrue(
            assertIs<HttpRedirectPolicy.RedirectDecision.Abort>(multiHopLoop)
                .reason
                .contains("re-direct loop")
        )

        // Blank redirect URL aborts.
        val blankUrl =
            HttpRedirectPolicy.evaluateRedirect(
                currentUrl = "https://origin.example.com/a",
                redirectUrl = "   ",
                redirectCount = 0,
            )
        assertIs<HttpRedirectPolicy.RedirectDecision.Abort>(blankUrl)
    }

    @Test
    public fun evaluateRedirectRespectsStripSensitiveHeadersFlag() {
        val headers = mapOf("Authorization" to "Bearer keep", "X-Custom" to "ok")
        val stripped =
            assertIs<HttpRedirectPolicy.RedirectDecision.Follow>(
                HttpRedirectPolicy.evaluateRedirect(
                    currentUrl = "https://a.example.com/1",
                    redirectUrl = "https://b.example.com/2",
                    redirectCount = 0,
                    headers = headers,
                    stripSensitiveHeadersOnCrossOrigin = true,
                )
            )
        assertEquals(mapOf("X-Custom" to "ok"), stripped.headers)

        val preserved =
            assertIs<HttpRedirectPolicy.RedirectDecision.Follow>(
                HttpRedirectPolicy.evaluateRedirect(
                    currentUrl = "https://a.example.com/1",
                    redirectUrl = "https://b.example.com/2",
                    redirectCount = 0,
                    headers = headers,
                    stripSensitiveHeadersOnCrossOrigin = false,
                )
            )
        assertEquals(headers, preserved.headers)
    }

    @Test
    public fun parseOriginRejectsBackslashControlCharsAndMalformedAuthorityVariants() {
        val malformedUrls =
            listOf(
                "https://evil.com\\@trusted.com/avatar.png",
                "https://user:pass@evil.com\\@trusted.com/a.png",
                "https://trusted.com\\@evil.com/a.png",
                "https://trusted.com\\path",
                "https://trusted.com\\foo",
                "https://user\\pass@trusted.com/a.png",
                "https://evil.com:443\\@trusted.com/a.png",
                "https://evil.com\\:443@trusted.com/a.png",
                "https://[::1]\\@trusted.com/a.png",
                "https://[::1]\\path",
                "https://[2001:db8::1\\2]/a.png",
                "https://evil.com\\@[::1]:8443/a.png",
                "https://user pass@trusted.com/a.png",
                "https://user\npass@trusted.com/a.png",
                "https://[:: 1]/a.png",
                "https://trusted.com\u0000/a.png",
                "https://trusted.com\u007f/a.png",
                "https://trusted.com:+443/a.png",
                "https://trusted.com:0/a.png",
                "https://evil[::1]/a.png",
                "https://evil[1]/a.png",
                "https://evil]1/a.png",
                "https://[[::1]]/a.png",
            )
        for (url in malformedUrls) {
            assertNull(HttpRedirectPolicy.parseOrigin(url), "Expected null origin for '$url'")
        }

        // Backslashes or '@' after the authority (in path, query, or fragment) remain valid.
        assertEquals(
            HttpRedirectPolicy.ParsedOrigin(scheme = "https", host = "trusted.com", port = 443),
            HttpRedirectPolicy.parseOrigin("https://trusted.com/path\\with\\backslash"),
        )
        assertEquals(
            HttpRedirectPolicy.ParsedOrigin(scheme = "https", host = "trusted.com", port = 443),
            HttpRedirectPolicy.parseOrigin("https://trusted.com?q=a\\b"),
        )
        assertEquals(
            HttpRedirectPolicy.ParsedOrigin(scheme = "https", host = "trusted.com", port = 443),
            HttpRedirectPolicy.parseOrigin("https://trusted.com#frag\\x"),
        )
        assertEquals(
            HttpRedirectPolicy.ParsedOrigin(scheme = "https", host = "trusted.com", port = 443),
            HttpRedirectPolicy.parseOrigin("https://trusted.com?@evil.com"),
        )
        assertEquals(
            HttpRedirectPolicy.ParsedOrigin(scheme = "https", host = "trusted.com", port = 443),
            HttpRedirectPolicy.parseOrigin("https://trusted.com#@evil.com"),
        )
    }

    @Test
    public fun backslashAuthorityAttacksAreNeverSameOriginAndStripSensitiveHeaders() {
        val headers =
            mapOf(
                "authorization" to "Bearer secret-token",
                "PROXY-AUTHORIZATION" to "Basic cHJveHk=",
                "cOoKiE" to "session=abc",
                "cookie2" to "legacy=xyz",
                "X-Custom" to "keep-me",
                "Accept" to "image/png",
            )
        val expectedStripped = mapOf("X-Custom" to "keep-me", "Accept" to "image/png")

        val attackPairs =
            listOf(
                "https://trusted.com/start.png" to "https://evil.com\\@trusted.com/avatar.png",
                "https://trusted.com/start.png" to "https://user:pass@evil.com\\@trusted.com/a.png",
                "https://trusted.com/start.png" to "https://trusted.com\\@evil.com/a.png",
                "https://trusted.com/start.png" to "https://trusted.com\\path",
                "https://TRUSTED.COM:443/start.png" to
                    "https://evil.com\\@trusted.com:443/avatar.png",
                "http://trusted.com:8080/start.png" to
                    "http://evil.com\\@trusted.com:8080/avatar.png",
                "https://[::1]/start.png" to "https://[::1]\\@trusted.com/avatar.png",
                "https://[::1]/start.png" to "https://evil.com\\@[::1]/avatar.png",
                "https://[::1]/start.png" to "https://[::1]\\path",
                "https://trusted.com\\foo" to "https://trusted.com\\bar",
            )

        for ((currentUrl, redirectUrl) in attackPairs) {
            assertFalse(
                HttpRedirectPolicy.isSameOrigin(currentUrl, redirectUrl),
                "Expected cross-origin for '$currentUrl' -> '$redirectUrl'",
            )
            assertEquals(
                expectedStripped,
                HttpRedirectPolicy.filterRedirectHeaders(currentUrl, redirectUrl, headers),
                "Expected sensitive headers stripped for '$currentUrl' -> '$redirectUrl'",
            )
            val decision =
                assertIs<HttpRedirectPolicy.RedirectDecision.Follow>(
                    HttpRedirectPolicy.evaluateRedirect(
                        currentUrl = currentUrl,
                        redirectUrl = redirectUrl,
                        redirectCount = 0,
                        headers = headers,
                    )
                )
            assertEquals(expectedStripped, decision.headers)
        }

        assertFalse(
            HttpRedirectPolicy.isSameOrigin("https://trusted.com\\foo", "https://trusted.com\\foo")
        )
        assertEquals(
            expectedStripped,
            HttpRedirectPolicy.filterRedirectHeaders(
                "https://trusted.com\\foo",
                "https://trusted.com\\foo",
                headers,
            ),
        )
    }

    @Test
    public fun validateHttpUrlErrorAcceptsValidHttpAndHttpsUrls() {
        assertTrue(HttpRedirectPolicy.isSupportedHttpScheme("http"))
        assertTrue(HttpRedirectPolicy.isSupportedHttpScheme("https"))
        assertTrue(HttpRedirectPolicy.isSupportedHttpScheme("HTTP"))
        assertTrue(HttpRedirectPolicy.isSupportedHttpScheme("HtTpS"))
        assertFalse(HttpRedirectPolicy.isSupportedHttpScheme("file"))
        assertFalse(HttpRedirectPolicy.isSupportedHttpScheme("data"))
        assertFalse(HttpRedirectPolicy.isSupportedHttpScheme("blob"))
        assertFalse(HttpRedirectPolicy.isSupportedHttpScheme("ftp"))
        assertFalse(HttpRedirectPolicy.isSupportedHttpScheme(""))

        val validUrls =
            listOf(
                "http://example.com/img.png",
                "https://example.com/img.png",
                "HTTP://Example.COM:8080/path?q=1#frag",
                "hTtPs://user:pass@example.com:8443/a.png",
                "http://[::1]:8080/img.png",
                "https://[2001:DB8::1]/img.png",
                "https://trusted.com/path\\with\\backslash",
                "https://trusted.com/path%5Csub?q=a%5Cb",
                "https://user%40name:pass@example.com/a.png",
            )
        for (url in validUrls) {
            assertNull(
                HttpRedirectPolicy.validateHttpUrlError(url, "Malformed url"),
                "Expected valid HTTP URL for '$url'",
            )
        }
    }

    @Test
    public fun validateHttpUrlErrorRejectsNonHttpAndMalformedUrls() {
        val unsupportedSchemeUrls =
            listOf(
                "file:///etc/passwd",
                "FILE:///etc/passwd",
                "file://localhost/etc/passwd",
                "data:image/png;base64,iVBORw0KGgo=",
                "blob:https://example.com/550e8400",
                "ftp://example.com/image.png",
                "javascript:alert(1)",
                "jar:file:///tmp/test.jar!/image.png",
            )
        for (url in unsupportedSchemeUrls) {
            val error = HttpRedirectPolicy.validateHttpUrlError(url, "Malformed url")
            assertTrue(
                error != null && error.startsWith("Unsupported url scheme:"),
                "Expected unsupported scheme error for '$url', got '$error'",
            )
        }

        val malformedUrls =
            listOf(
                "",
                "   ",
                "/relative/path.png",
                "relative/path.png",
                "//cdn.example.com/path.png",
                "://not-a-valid-url",
                "not-a-url",
                "http:example.com/a.png",
                "http:///etc/passwd",
                "https://",
                "http://:8080/a.png",
                "http://user@/a.png",
                "http://[::invalid-apple",
                "https://evil.com\\@trusted.com/avatar.png",
                "https://evil.com%5C@trusted.com/avatar.png",
                "https://trusted.com\\path",
                "https://trusted.com%5Cpath",
                "https://example%20.com/a.png",
                "https://trusted.com/path\nnewline",
                " https://trusted.com/a.png",
            )
        for (url in malformedUrls) {
            val error = HttpRedirectPolicy.validateHttpUrlError(url, "Malformed url")
            assertTrue(
                error != null && error.startsWith("Malformed url:"),
                "Expected malformed error for '$url', got '$error'",
            )
        }
    }
}
