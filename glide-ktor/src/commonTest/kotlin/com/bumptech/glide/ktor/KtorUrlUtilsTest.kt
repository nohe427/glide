package com.bumptech.glide.ktor

import com.bumptech.glide.core.load.CoreHttpException
import com.bumptech.glide.core.load.data.HttpRedirectPolicy
import io.ktor.http.Url
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

public class KtorUrlUtilsTest {
    @Test
    public fun validateHttpUrl_rejectsBackslashAuthorityControlCharsAndOriginMismatches() {
        val rejectedUrls =
            listOf(
                "https://evil.com\\@trusted.com/avatar.png",
                "https://user:pass@evil.com\\@trusted.com/a.png",
                "https://trusted.com\\@evil.com/a.png",
                "https://trusted.com\\path",
                "https://trusted.com\\foo",
                "https://user\\pass@trusted.com/a.png",
                "https://evil.com:443\\@trusted.com/a.png",
                "https://[::1]\\@trusted.com/a.png",
                "https://[::1]\\path",
                "https://[2001:DB8::1]\\@trusted.com/a.png",
                "https://evil.com\\@[::1]:8443/a.png",
                "https:///no-host",
                "https://",
                "https://trusted.com:0/a.png",
                "https://trusted.com:+443/a.png",
                "https://user pass@trusted.com/a.png",
                "https://user\npass@trusted.com/a.png",
                "https://trusted.com/path\nnewline",
                " https://trusted.com/a.png",
                "ftp://trusted.com/a.png",
            )

        for (badUrl in rejectedUrls) {
            val error =
                assertFailsWith<CoreHttpException>("Expected rejection for '$badUrl'") {
                    KtorUrlUtils.validateHttpUrl(
                        rawUrl = badUrl,
                        diagnosticLocation = badUrl,
                        statusCode = STATUS_FOUND,
                    )
                }
            assertEquals(STATUS_FOUND, error.statusCode)
        }

        val acceptedUrls =
            listOf(
                "http://Example.COM/a.png",
                "https://EXAMPLE.COM:443/a.png",
                "https://user:pass@example.com:8443/a.png",
                "http://[::1]/a.png",
                "https://[2001:DB8::1]:8443/a.png",
                """https://trusted.com/path\sub?q=a\b#frag\c""",
                "https://trusted.com?@evil.com",
                "https://trusted.com#@evil.com",
            )
        for (goodUrl in acceptedUrls) {
            assertEquals(
                goodUrl,
                KtorUrlUtils.validateHttpUrl(
                    rawUrl = goodUrl,
                    diagnosticLocation = goodUrl,
                    statusCode = STATUS_FOUND,
                ),
            )
        }
    }

    @Test
    public fun resolveRedirectUrl_rejectsBackslashAuthorityTargetsAndMalformedBaseUrls() {
        val badTargets =
            listOf(
                "https://trusted.com/start.png" to "https://evil.com\\@trusted.com/avatar.png",
                "https://trusted.com/start.png" to "https://user:pass@evil.com\\@trusted.com/a.png",
                "https://trusted.com/start.png" to "https://trusted.com\\@evil.com/a.png",
                "https://trusted.com/start.png" to "https://trusted.com\\path",
                "https://trusted.com/start.png" to "//evil.com\\@trusted.com/avatar.png",
                "https://trusted.com/start.png" to "//trusted.com\\path",
                "https://[::1]/start.png" to "//[::1]\\@trusted.com/a.png",
                "https://[::1]/start.png" to "https://[::1]\\path",
                "https://trusted.com\\foo" to "next.png",
                "https://trusted.com\\foo" to "/next.png",
                "https://trusted.com\\foo" to "?q=1",
                "https://evil.com\\@trusted.com/start.png" to "next.png",
                "https://evil.com\\@trusted.com/start.png" to "//other.example.com/next.png",
                "https:///no-host" to "next.png",
            )

        for ((baseUrl, location) in badTargets) {
            val error =
                assertFailsWith<CoreHttpException>(
                    "Expected CoreHttpException for base='$baseUrl', location='$location'"
                ) {
                    KtorUrlUtils.resolveRedirectUrl(
                        currentUrl = baseUrl,
                        location = location,
                        statusCode = STATUS_FOUND,
                    )
                }
            assertEquals(STATUS_FOUND, error.statusCode)
        }

        assertEquals(
            "https://trusted.com/a/b/nested/img.png",
            KtorUrlUtils.resolveRedirectUrl(
                currentUrl = "https://trusted.com/a/b/start.png",
                location = "nested/img.png",
                statusCode = STATUS_FOUND,
            ),
        )
        assertEquals(
            "https://other.example.com/img.png",
            KtorUrlUtils.resolveRedirectUrl(
                currentUrl = "https://trusted.com/a/b/start.png",
                location = "//other.example.com/img.png",
                statusCode = STATUS_FOUND,
            ),
        )
        assertEquals(
            "https://trusted.com/\\evil.com/img.png",
            KtorUrlUtils.resolveRedirectUrl(
                currentUrl = "https://trusted.com/a/b/start.png",
                location = "/\\evil.com/img.png",
                statusCode = STATUS_FOUND,
            ),
        )
    }

    @Test
    public fun parseKtorOriginAndIsSameOrigin_crossCheckKtorUrlAndRejectBackslashAttacks() {
        // Ktor's Url splits the authority at '\' and sees host "evil.com".
        val ktorParsed = Url("https://evil.com\\@trusted.com/avatar.png")
        assertEquals("evil.com", ktorParsed.host)

        // KtorUrlUtils.parseKtorOrigin(String) must reject '\' in the authority altogether.
        assertNull(KtorUrlUtils.parseKtorOrigin("https://evil.com\\@trusted.com/avatar.png"))
        assertNull(KtorUrlUtils.parseKtorOrigin("https://user:pass@evil.com\\@trusted.com/a.png"))
        assertNull(KtorUrlUtils.parseKtorOrigin("https://trusted.com\\@evil.com/a.png"))
        assertNull(KtorUrlUtils.parseKtorOrigin("https://trusted.com\\path"))
        assertNull(KtorUrlUtils.parseKtorOrigin("https://[::1]\\@trusted.com/a.png"))

        assertEquals(
            HttpRedirectPolicy.ParsedOrigin(scheme = "https", host = "example.com", port = 443),
            KtorUrlUtils.parseKtorOrigin(Url("https://EXAMPLE.COM:443/a")),
        )
        assertEquals(
            HttpRedirectPolicy.ParsedOrigin(scheme = "https", host = "[2001:db8::1]", port = 443),
            KtorUrlUtils.parseKtorOrigin(Url("https://[2001:DB8::1]/a")),
        )

        assertTrue(KtorUrlUtils.isSameOrigin("http://Example.COM/a", "http://example.com:80/b"))
        assertTrue(
            KtorUrlUtils.isSameOrigin("https://[2001:DB8::1]:443/a", "https://[2001:db8::1]/b")
        )
        assertFalse(
            KtorUrlUtils.isSameOrigin(
                "https://trusted.com/start.png",
                "https://evil.com\\@trusted.com/avatar.png",
            )
        )
        assertFalse(
            KtorUrlUtils.isSameOrigin(
                "https://trusted.com/start.png",
                "https://trusted.com\\@evil.com/a.png",
            )
        )
        assertFalse(
            KtorUrlUtils.isSameOrigin("https://trusted.com/start.png", "https://trusted.com\\path")
        )
        assertFalse(
            KtorUrlUtils.isSameOrigin("https://trusted.com/start.png", "https://other.com/a.png")
        )
    }

    @Test
    public fun normalizeUrl_normalizesCaseAndDefaultPortsAndLeavesBackslashAuthorityRaw() {
        assertEquals(
            "https://example.com/a?x=1#f",
            KtorUrlUtils.normalizeUrl("HTTPS://Example.COM:443/a?x=1#f"),
        )
        assertEquals("http://[::1]/a", KtorUrlUtils.normalizeUrl("http://[::1]:80/a"))
        val backslashAuthority = "https://evil.com\\@trusted.com/avatar.png"
        assertEquals(backslashAuthority, KtorUrlUtils.normalizeUrl(backslashAuthority))
    }

    @Test
    public fun mergeHeaders_overridesCaseInsensitivelyAndPreservesDeterministicOrder() {
        val merged =
            KtorUrlUtils.mergeHeaders(
                defaultHeaders = mapOf("Accept" to "*/*", "X-Default" to "d1"),
                urlHeaders = mapOf("accept" to "image/webp", "X-Url" to "u1"),
            )
        assertEquals(
            linkedMapOf("X-Default" to "d1", "accept" to "image/webp", "X-Url" to "u1"),
            merged,
        )

        val largeMerged =
            KtorUrlUtils.mergeHeaders(
                defaultHeaders =
                    mapOf(
                        "Accept" to "*/*",
                        "X-One" to "1",
                        "X-Two" to "2",
                        "User-Agent" to "Default",
                    ),
                urlHeaders =
                    mapOf(
                        " accept " to "image/avif",
                        "user-agent" to "Override",
                        "X-Three" to "3",
                        "X-Four" to "4",
                        "X-Five" to "5",
                    ),
            )
        assertEquals(
            linkedMapOf(
                "X-One" to "1",
                "X-Two" to "2",
                " accept " to "image/avif",
                "user-agent" to "Override",
                "X-Three" to "3",
                "X-Four" to "4",
                "X-Five" to "5",
            ),
            largeMerged,
        )
    }

    @Test
    public fun fastPathUrlNormalizationAndOriginChecks_matchSlowPathAcrossEdgeCases() {
        val alreadyCanonical = "https://cdn.example.com/images/photo_1.webp?w=800&h=600"
        assertSame(alreadyCanonical, KtorUrlUtils.normalizeUrl(alreadyCanonical))

        val alreadyCanonicalPort = "http://cdn.example.com:8080/a/b"
        assertSame(alreadyCanonicalPort, KtorUrlUtils.normalizeUrl(alreadyCanonicalPort))

        val alreadyCanonicalNoPath = "https://cdn.example.com"
        assertSame(alreadyCanonicalNoPath, KtorUrlUtils.normalizeUrl(alreadyCanonicalNoPath))

        assertEquals(
            "http://example.com/a?x=1",
            KtorUrlUtils.normalizeUrl("HTTP://Example.COM:80/a?x=1"),
        )
        assertEquals(
            "https://example.com:8443/a",
            KtorUrlUtils.normalizeUrl("HTTPS://Example.COM:8443/a"),
        )
        assertEquals(
            "https://user:pass@example.com/a",
            KtorUrlUtils.normalizeUrl("https://user:pass@Example.COM:443/a"),
        )
        assertEquals("https://example.com/a", KtorUrlUtils.normalizeUrl("https://example.com:/a"))
        assertEquals(
            "https://example.com/a",
            KtorUrlUtils.normalizeUrl("https://example.com:0443/a"),
        )
        assertEquals("https://example.com/a", KtorUrlUtils.normalizeUrl("https://example.com/a#"))
        assertEquals(
            "https://example.com/a#b c",
            KtorUrlUtils.normalizeUrl("https://example.com/a#b%20c"),
        )
        assertEquals("https://example.com", KtorUrlUtils.normalizeUrl("https://example.com?a=1"))
        assertEquals(
            "https://example.com/a%20b",
            KtorUrlUtils.normalizeUrl("https://example.com/a b"),
        )
        assertEquals(
            "https://example.com//double//slash",
            KtorUrlUtils.normalizeUrl("https://example.com//double//slash"),
        )

        // Invalid query percent-encoding falls back cleanly.
        assertNull(KtorUrlUtils.parseKtorOrigin("https://example.com/a?x=%ZZ"))
        assertFalse(
            KtorUrlUtils.isSameOrigin("https://example.com/a?x=%ZZ", "https://example.com/b")
        )
        assertEquals(
            "https://example.com/a?x=%ZZ",
            KtorUrlUtils.normalizeUrl("https://example.com/a?x=%ZZ"),
        )

        // Invalid ports / empty hosts reject cleanly.
        assertNull(KtorUrlUtils.parseKtorOrigin("https://example.com:0/a"))
        assertNull(KtorUrlUtils.parseKtorOrigin("https://example.com:65536/a"))
        assertNull(KtorUrlUtils.parseKtorOrigin("https://:443/a"))
        assertTrue(KtorUrlUtils.isSameOrigin("https://Example.COM:443/a", "https://example.com/b"))
        assertFalse(
            KtorUrlUtils.isSameOrigin("https://example.com:8443/a", "https://example.com/b")
        )
    }

    private companion object {
        private const val STATUS_FOUND = 302
    }
}
