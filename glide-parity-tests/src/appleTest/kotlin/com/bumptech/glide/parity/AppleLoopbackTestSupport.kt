package com.bumptech.glide.parity

import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.data.AppleUrlSessionDataFetcher
import com.bumptech.glide.core.load.model.CoreLazyHeaders
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

internal fun buildAppleOriginResponse(
    target: String,
    targetBaseUrl: String?,
    jpegBytes: ByteArray,
): AppleLoopbackResponse =
    when {
        target == "/hop-0" -> redirectResponse("/hop-1")
        target == "/hop-1" && targetBaseUrl != null -> redirectResponse("$targetBaseUrl/final.jpg")
        target.startsWith("/overflow/") ->
            redirectResponse("/overflow/${parseHopIndex(target, "/overflow/") + 1}")
        target.startsWith("/max/") -> buildMaxRedirectResponse(target, jpegBytes)
        target.startsWith("/loop-") || target.startsWith("/bad-") ->
            buildLoopOrInvalidRedirectResponse(target)
        target == "/forbidden" -> AppleLoopbackResponse(statusCode = HTTP_FORBIDDEN)
        else -> AppleLoopbackResponse(statusCode = HTTP_NOT_FOUND)
    }

private fun buildMaxRedirectResponse(target: String, jpegBytes: ByteArray): AppleLoopbackResponse {
    val hop = parseHopIndex(target, "/max/")
    return if (hop < AppleUrlSessionDataFetcher.MAX_REDIRECTS) {
        redirectResponse("/max/${hop + 1}")
    } else {
        AppleLoopbackResponse(
            statusCode = HTTP_OK,
            headers = mapOf("Content-Type" to "image/jpeg"),
            body = jpegBytes,
        )
    }
}

private fun buildLoopOrInvalidRedirectResponse(target: String): AppleLoopbackResponse =
    when (target) {
        "/loop-a" -> redirectResponse("/loop-b")
        "/loop-b" -> redirectResponse("/loop-c")
        "/loop-c" -> redirectResponse("/loop-a")
        "/bad-file" -> redirectResponse("file:///etc/passwd")
        "/bad-data" -> redirectResponse("data:image/png;base64,AAAA")
        "/bad-ftp" -> redirectResponse("ftp://example.com/a.jpg")
        "/bad-empty-host" -> redirectResponse("http:///etc/passwd")
        else -> AppleLoopbackResponse(statusCode = HTTP_NOT_FOUND)
    }

private fun parseHopIndex(target: String, prefix: String): Int =
    target.removePrefix(prefix).toIntOrNull() ?: 0

private fun redirectResponse(location: String): AppleLoopbackResponse =
    AppleLoopbackResponse(statusCode = HTTP_FOUND, headers = mapOf("Location" to location))

internal suspend fun executeAndAssertLandscapeJpeg(
    glideCore: GlideCore,
    model: Any,
    label: String,
) {
    val result = glideCore.execute(ImageRequest.Builder(model, PlatformImage::class).build())
    val success =
        assertIs<GlideResult.Success<PlatformImage>>(
            result,
            "Expected GlideResult.Success for $label, got $result",
        )
    try {
        assertEquals(CoreDataSource.REMOTE, success.dataSource, "$label dataSource")
        val decoded = ParityPlatformHarness.extractRgbaPixels(success.value)
        assertEquals(LANDSCAPE_W, decoded.width, "$label width")
        assertEquals(LANDSCAPE_H, decoded.height, "$label height")
    } finally {
        success.release()
    }
}

internal fun buildAppleTraceHeaders(
    authHeaderName: String = "Authorization",
    proxyAuthHeaderName: String = "Proxy-Authorization",
    cookieHeaderName: String = "Cookie",
    cookie2HeaderName: String = "Cookie2",
): CoreLazyHeaders =
    CoreLazyHeaders.Builder()
        .addHeader(authHeaderName, AUTH_HEADER_VALUE)
        .addHeader(proxyAuthHeaderName, PROXY_AUTH_HEADER_VALUE)
        .addHeader(cookieHeaderName, COOKIE_HEADER_VALUE)
        .addHeader(cookie2HeaderName, COOKIE2_HEADER_VALUE)
        .addHeader("X-Apple-Trace", TRACE_HEADER_VALUE)
        .build()

internal fun assertRetainedAppleSensitiveHeaders(request: AppleLoopbackRequest, label: String) {
    assertEquals(AUTH_HEADER_VALUE, request.header("Authorization"), "$label Authorization")
    assertEquals(
        PROXY_AUTH_HEADER_VALUE,
        request.header("Proxy-Authorization"),
        "$label Proxy-Authorization",
    )
    assertEquals(COOKIE_HEADER_VALUE, request.header("Cookie"), "$label Cookie")
    assertEquals(COOKIE2_HEADER_VALUE, request.header("Cookie2"), "$label Cookie2")
    assertEquals(TRACE_HEADER_VALUE, request.header("X-Apple-Trace"), "$label X-Apple-Trace")
}

internal fun assertStrippedAppleSensitiveHeaders(request: AppleLoopbackRequest, label: String) {
    assertNull(request.header("Authorization"), "$label Authorization must strip")
    assertNull(request.header("Proxy-Authorization"), "$label Proxy-Authorization must strip")
    assertNull(request.header("Cookie"), "$label Cookie must strip")
    assertNull(request.header("Cookie2"), "$label Cookie2 must strip")
    assertEquals(TRACE_HEADER_VALUE, request.header("X-Apple-Trace"), "$label X-Apple-Trace")
}

private const val HTTP_OK = 200
private const val HTTP_FOUND = 302
private const val HTTP_FORBIDDEN = 403
private const val HTTP_NOT_FOUND = 404
private const val LANDSCAPE_W = 320
private const val LANDSCAPE_H = 240
private const val AUTH_HEADER_VALUE = "Bearer apple-default-secret"
private const val PROXY_AUTH_HEADER_VALUE = "Basic YXBwbGUtcHJveHk="
private const val COOKIE_HEADER_VALUE = "sid=apple-default-cookie"
private const val COOKIE2_HEADER_VALUE = "\$Version=1"
private const val TRACE_HEADER_VALUE = "apple-urlsession-parity"
