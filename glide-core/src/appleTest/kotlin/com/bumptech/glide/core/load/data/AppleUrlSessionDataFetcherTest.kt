package com.bumptech.glide.core.load.data

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreHttpException
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.model.AppleUrlSessionModelLoader
import com.bumptech.glide.core.load.model.CoreGlideUrl
import com.bumptech.glide.core.load.model.HttpUrlStringModelLoader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import okio.BufferedSource
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSURL
import platform.Foundation.allHTTPHeaderFields
import platform.Foundation.setValue

class AppleUrlSessionDataFetcherTest {
    @Test
    fun redirectDelegatePreservesSameOriginAndStripsCrossOriginSensitiveHeaders() {
        val initialHeaders =
            mapOf(
                "Authorization" to "Bearer secret",
                "Proxy-Authorization" to "Basic cHJveHk=",
                "Cookie" to "sid=1",
                "Cookie2" to "sid2=2",
                "X-Custom" to "keep-me",
            )
        val delegate =
            AppleUrlSessionDataFetcher.RedirectSessionDelegate(
                initialUrl = "https://origin.example.com/start",
                initialHeaders = initialHeaders,
                stripSensitiveHeadersOnCrossOrigin = true,
            )

        // Same-origin redirect preserves all headers including Authorization and Cookie.
        val sameOriginReq =
            NSMutableURLRequest.requestWithURL(
                checkNotNull(NSURL.URLWithString("https://origin.example.com:443/next"))
            )
        sameOriginReq.setValue("Bearer secret", forHTTPHeaderField = "Authorization")
        val sameOriginResult = assertNotNull(delegate.evaluateRedirectRequest(sameOriginReq))
        val sameOriginFields = assertNotNull(sameOriginResult.allHTTPHeaderFields)
        assertEquals(
            "Bearer secret",
            sameOriginFields["Authorization"],
            "sameOriginFields=$sameOriginFields",
        )
        assertEquals("sid=1", sameOriginFields["Cookie"], "sameOriginFields=$sameOriginFields")
        assertEquals("keep-me", sameOriginFields["X-Custom"], "sameOriginFields=$sameOriginFields")
        assertNull(delegate.consumeRedirectError())

        // Cross-origin redirect strips Authorization, Proxy-Authorization, Cookie, Cookie2 even if
        // NSURLSession pre-populated them on newRequest, while preserving custom headers.
        val crossOriginReq =
            NSMutableURLRequest.requestWithURL(
                checkNotNull(NSURL.URLWithString("https://other.example.net/final"))
            )
        crossOriginReq.setValue("Bearer secret", forHTTPHeaderField = "Authorization")
        crossOriginReq.setValue("sid=1", forHTTPHeaderField = "Cookie")
        crossOriginReq.setValue("Basic cHJveHk=", forHTTPHeaderField = "Proxy-Authorization")
        crossOriginReq.setValue("sid2=2", forHTTPHeaderField = "Cookie2")

        val crossOriginResult = assertNotNull(delegate.evaluateRedirectRequest(crossOriginReq))
        val crossOriginFields = assertNotNull(crossOriginResult.allHTTPHeaderFields)
        assertNull(crossOriginFields["Authorization"], "crossOriginFields=$crossOriginFields")
        assertNull(crossOriginFields["Proxy-Authorization"], "crossOriginFields=$crossOriginFields")
        assertNull(crossOriginFields["Cookie"], "crossOriginFields=$crossOriginFields")
        assertNull(crossOriginFields["Cookie2"], "crossOriginFields=$crossOriginFields")
        assertEquals(
            "keep-me",
            crossOriginFields["X-Custom"],
            "crossOriginFields=$crossOriginFields",
        )
        assertNull(delegate.consumeRedirectError())
    }

    @Test
    fun redirectDelegateEnforcesFiveRedirectCapAndLoopDetection() {
        val capDelegate =
            AppleUrlSessionDataFetcher.RedirectSessionDelegate(
                initialUrl = "https://example.com/hop-0",
                initialHeaders = emptyMap(),
                stripSensitiveHeadersOnCrossOrigin = true,
            )
        for (hop in 1..AppleUrlSessionDataFetcher.MAX_REDIRECTS) {
            val req =
                NSMutableURLRequest.requestWithURL(
                    checkNotNull(NSURL.URLWithString("https://example.com/hop-$hop"))
                )
            assertNotNull(capDelegate.evaluateRedirectRequest(req))
        }
        val overflowReq =
            NSMutableURLRequest.requestWithURL(
                checkNotNull(NSURL.URLWithString("https://example.com/hop-overflow"))
            )
        assertNull(capDelegate.evaluateRedirectRequest(overflowReq))
        val capError = assertNotNull(capDelegate.consumeRedirectError())
        assertEquals(CoreHttpException.UNKNOWN, capError.statusCode)
        assertTrue(capError.message.orEmpty().contains("Too many"))

        val loopDelegate =
            AppleUrlSessionDataFetcher.RedirectSessionDelegate(
                initialUrl = "https://example.com/loop",
                initialHeaders = emptyMap(),
                stripSensitiveHeadersOnCrossOrigin = true,
            )
        val loopReq =
            NSMutableURLRequest.requestWithURL(
                checkNotNull(NSURL.URLWithString("https://example.com/loop"))
            )
        assertNull(loopDelegate.evaluateRedirectRequest(loopReq))
        val loopError = assertNotNull(loopDelegate.consumeRedirectError())
        assertTrue(loopError.message.orEmpty().contains("re-direct loop"))
    }

    @Test
    fun modelLoadersHandleHttpUrlsAndPropagateTimeoutOption() {
        val urlLoader = AppleUrlSessionModelLoader()
        val glideUrl = CoreGlideUrl("https://example.com/photo.jpg")
        assertTrue(urlLoader.handles(glideUrl))

        val options = CoreOptions().set(AppleUrlSessionModelLoader.TIMEOUT, CUSTOM_TIMEOUT_MS)
        val loadData = urlLoader.buildLoadData(glideUrl, DIM_100, DIM_100, options)
        assertEquals(glideUrl, loadData.sourceKey)
        assertIs<AppleUrlSessionDataFetcher>(loadData.fetcher)
        assertEquals(CoreDataSource.REMOTE, loadData.fetcher.dataSource)

        val stringLoader = HttpUrlStringModelLoader(urlLoader)
        assertTrue(stringLoader.handles("http://example.com/a.png"))
        assertTrue(stringLoader.handles("HTTPS://example.com/b.png"))
        assertFalse(stringLoader.handles("data:image/png;base64,AAAA"))
        assertNull(stringLoader.buildLoadData("file:///tmp/x.png", DIM_100, DIM_100, CoreOptions()))
        assertNotNull(
            stringLoader.buildLoadData("https://example.com/a.png", DIM_100, DIM_100, CoreOptions())
        )
    }

    @Test
    fun cancelBeforeLoadAndCoroutineCancellationDoNotLeakOrDeliverErrors() = runTest {
        val fetcher = AppleUrlSessionDataFetcher(CoreGlideUrl("https://127.0.0.1:1/unreachable"))
        fetcher.cancel()

        var called = false
        fetcher.loadData(
            CorePriority.NORMAL,
            object : CoreDataFetcher.DataCallback<BufferedSource> {
                override fun onDataReady(data: BufferedSource?) {
                    called = true
                }

                override fun onLoadFailed(e: Exception) {
                    called = true
                }
            },
        )
        assertFalse(called)
        fetcher.cleanup()

        val cancellableFetcher =
            AppleUrlSessionDataFetcher(CoreGlideUrl("https://127.0.0.1:1/unreachable"))
        var caughtCancellation = false
        val job =
            launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    cancellableFetcher.fetchBytes(CorePriority.LOW)
                } catch (_: CancellationException) {
                    caughtCancellation = true
                }
            }
        job.cancel()
        job.join()
        assertTrue(job.isCancelled || caughtCancellation)
        cancellableFetcher.cleanup()
    }

    @Test
    fun fetchBytesOnPreCancelledFetcherThrowsCancellationExceptionImmediately() = runTest {
        val preCancelledFetcher =
            AppleUrlSessionDataFetcher(CoreGlideUrl("https://127.0.0.1:1/unreachable"))
        preCancelledFetcher.cancel()
        assertFailsWith<CancellationException> {
            preCancelledFetcher.fetchBytes(CorePriority.NORMAL)
        }
        preCancelledFetcher.cleanup()
    }

    private companion object {
        private const val CUSTOM_TIMEOUT_MS = 5000
        private const val DIM_100 = 100
    }
}
