package com.bumptech.glide.parity

import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreHttpException
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.data.HttpUrlConnectionDataFetcher
import com.bumptech.glide.core.load.model.CoreGlideUrl
import com.bumptech.glide.core.load.model.CoreLazyHeaders
import com.bumptech.glide.parity.fixtures.ParityFixtures
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import okio.BufferedSource

internal actual suspend fun verifyPlatformDefaultHttpFetcherParity() {
    val jpegBytes = ParityFixtures.loadExifSample("Landscape_1.jpg")
    val capturedTargetHeaders = AtomicReference<com.sun.net.httpserver.Headers>()

    val targetServer =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/default-final.jpg") { exchange ->
                capturedTargetHeaders.set(exchange.requestHeaders)
                exchange.responseHeaders.add("Content-Type", "image/jpeg")
                exchange.sendResponseHeaders(HTTP_OK, jpegBytes.size.toLong())
                exchange.responseBody.use { it.write(jpegBytes) }
            }
            start()
        }
    val originServer =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/start") { exchange ->
                exchange.responseHeaders.add(
                    "Location",
                    "http://127.0.0.1:${targetServer.address.port}/default-final.jpg",
                )
                exchange.sendResponseHeaders(HTTP_FOUND, -1L)
                exchange.close()
            }
            start()
        }

    // No httpClient -> uses HttpUrlConnectionModelLoader + HttpUrlConnectionDataFetcher.
    val glideCore = ParityPlatformHarness.createGlideCore()
    try {
        val headers =
            CoreLazyHeaders.Builder()
                .addHeader("Authorization", AUTH_HEADER)
                .addHeader("Cookie", COOKIE_HEADER)
                .addHeader("X-Default-Fetcher", TRACE_HEADER)
                .build()
        val url = CoreGlideUrl("http://127.0.0.1:${originServer.address.port}/start", headers)
        val result = glideCore.execute(ImageRequest.Builder(url, PlatformImage::class).build())
        val success = assertIs<GlideResult.Success<PlatformImage>>(result)
        try {
            assertEquals(CoreDataSource.REMOTE, success.dataSource)
            val decoded = ParityPlatformHarness.extractRgbaPixels(success.value)
            assertEquals(LANDSCAPE_W, decoded.width)
            assertEquals(LANDSCAPE_H, decoded.height)
        } finally {
            success.release()
        }

        val received = capturedTargetHeaders.get()
        assertNull(received.getFirst("Authorization"))
        assertNull(received.getFirst("Cookie"))
        assertEquals(TRACE_HEADER, received.getFirst("X-Default-Fetcher"))

        verifyMalformedHttpUrlFailure()
    } finally {
        ParityPlatformHarness.shutdown(glideCore)
        originServer.stop(0)
        targetServer.stop(0)
    }
}

private fun verifyMalformedHttpUrlFailure() {
    val fetcher = HttpUrlConnectionDataFetcher(CoreGlideUrl("http://[invalid-ipv6"))
    var failure: Exception? = null
    fetcher.loadData(
        com.bumptech.glide.core.CorePriority.NORMAL,
        object : CoreDataFetcher.DataCallback<BufferedSource> {
            override fun onDataReady(data: BufferedSource?) = Unit

            override fun onLoadFailed(e: Exception) {
                failure = e
            }
        },
    )
    fetcher.cleanup()
    val error = failure
    assertEquals(true, error is CoreHttpException || error != null)
}

private const val HTTP_OK = 200
private const val HTTP_FOUND = 302
private const val LANDSCAPE_W = 320
private const val LANDSCAPE_H = 240
private const val AUTH_HEADER = "Bearer platform-default"
private const val COOKIE_HEADER = "sid=platform-secret"
private const val TRACE_HEADER = "http-url-connection-parity"
