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
}
