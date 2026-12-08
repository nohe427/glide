package com.bumptech.glide.parity

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreHttpException
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.data.AppleUrlSessionDataFetcher
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.data.HttpRedirectPolicy
import com.bumptech.glide.core.load.model.AppleUrlSessionModelLoader
import com.bumptech.glide.core.load.model.CoreGlideUrl
import com.bumptech.glide.core.load.model.CoreLazyHeaders
import com.bumptech.glide.core.load.model.HttpUrlStringModelLoader
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okio.BufferedSource

internal actual suspend fun verifyPlatformDefaultHttpFetcherParity() {
    // Verify default withAppleDefaults() registers AppleUrlSessionModelLoader &
    // HttpUrlStringModelLoader.
    val urlLoader = AppleUrlSessionModelLoader()
    val stringLoader = HttpUrlStringModelLoader(urlLoader)
    val sampleUrl = CoreGlideUrl("https://cdn.example.com/image.jpg")
    assertTrue(urlLoader.handles(sampleUrl))
    assertTrue(stringLoader.handles("https://cdn.example.com/image.jpg"))
    val built = urlLoader.buildLoadData(sampleUrl, PROBE_DIM, PROBE_DIM, CoreOptions())
    val defaultFetcher = assertIs<AppleUrlSessionDataFetcher>(built.fetcher)
    assertEquals(CoreDataSource.REMOTE, defaultFetcher.dataSource)
    assertEquals(BufferedSource::class, defaultFetcher.dataClass)
    defaultFetcher.cleanup()

    verifyMultiHopRedirectPolicy()
    verifyMalformedUrlAndCancellationViaDefaultCore()
}

private fun verifyMultiHopRedirectPolicy() {
    val visited = linkedSetOf("https://origin.example.com/hop-0")
    verifySameAndCrossOriginSteps(visited)
    verifyRedirectCapAndLoopPolicy()
}

private fun verifySameAndCrossOriginSteps(visited: MutableSet<String>) {
    val initialHeaders =
        CoreLazyHeaders.Builder()
            .addHeader("Authorization", "Bearer apple-secret")
            .addHeader("Proxy-Authorization", "Basic apple-proxy")
            .addHeader("Cookie", "sid=apple")
            .addHeader("Cookie2", "\$Version=1")
            .addHeader("X-Apple-Trace", "apple-parity")
            .build()
            .getHeaders()

    val sameOriginStep =
        HttpRedirectPolicy.evaluateRedirect(
            currentUrl = "https://origin.example.com/hop-0",
            redirectUrl = "https://origin.example.com:443/hop-1",
            redirectCount = 1,
            visitedUrls = visited,
            headers = initialHeaders,
        )
    val sameFollow = assertIs<HttpRedirectPolicy.RedirectDecision.Follow>(sameOriginStep)
    assertEquals("Bearer apple-secret", sameFollow.headers["Authorization"])
    assertEquals("Basic apple-proxy", sameFollow.headers["Proxy-Authorization"])
    assertEquals("sid=apple", sameFollow.headers["Cookie"])
    assertEquals("apple-parity", sameFollow.headers["X-Apple-Trace"])

    val crossOriginStep =
        HttpRedirectPolicy.evaluateRedirect(
            currentUrl = "https://origin.example.com:443/hop-1",
            redirectUrl = "https://cdn-b.example.net/final.jpg",
            redirectCount = 2,
            visitedUrls = visited,
            headers = sameFollow.headers,
        )
    val crossFollow = assertIs<HttpRedirectPolicy.RedirectDecision.Follow>(crossOriginStep)
    assertNull(crossFollow.headers["Authorization"])
    assertNull(crossFollow.headers["Proxy-Authorization"])
    assertNull(crossFollow.headers["Cookie"])
    assertNull(crossFollow.headers["Cookie2"])
    assertEquals("apple-parity", crossFollow.headers["X-Apple-Trace"])
}

private fun verifyRedirectCapAndLoopPolicy() {
    val overflowStep =
        HttpRedirectPolicy.evaluateRedirect(
            currentUrl = "https://origin.example.com/hop-5",
            redirectUrl = "https://origin.example.com/hop-6",
            redirectCount = AppleUrlSessionDataFetcher.MAX_REDIRECTS + 1,
            visitedUrls = linkedSetOf("https://origin.example.com/hop-5"),
            headers = emptyMap(),
        )
    assertIs<HttpRedirectPolicy.RedirectDecision.Abort>(overflowStep)

    val loopStep =
        HttpRedirectPolicy.evaluateRedirect(
            currentUrl = "https://origin.example.com/c",
            redirectUrl = "https://origin.example.com/a",
            redirectCount = 2,
            visitedUrls =
                linkedSetOf(
                    "https://origin.example.com/a",
                    "https://origin.example.com/b",
                    "https://origin.example.com/c",
                ),
            headers = emptyMap(),
        )
    assertIs<HttpRedirectPolicy.RedirectDecision.Abort>(loopStep)
}

private suspend fun verifyMalformedUrlAndCancellationViaDefaultCore() {
    val glideCore = ParityPlatformHarness.createGlideCore()
    try {
        // Malformed URL executed through unmodified Apple defaults uses AppleUrlSessionDataFetcher.
        val result =
            glideCore.execute(
                ImageRequest.Builder(CoreGlideUrl("http://[::invalid-apple"), PlatformImage::class)
                    .build()
            )
        assertIs<GlideResult.Failure>(
            result,
            "Expected GlideResult.Failure for malformed URL, got $result",
        )
    } finally {
        ParityPlatformHarness.shutdown(glideCore)
    }

    // Apple SDKs with RFC 3986 NSURL parsing may defer invalid/schemeless URL rejection to the
    // async NSURLSession completion handler, so await DataCallback completion on wall time.
    verifyInvalidUrlFailure("://not-a-valid-url")
    verifyInvalidUrlFailure("http://[::invalid-apple")

    val cancelledFetcher =
        AppleUrlSessionDataFetcher(CoreGlideUrl("https://127.0.0.1:1/unreachable"))
    try {
        cancelledFetcher.cancel()
        assertFailsWith<CancellationException>(
            "Expected pre-cancelled AppleUrlSessionDataFetcher to throw CancellationException"
        ) {
            cancelledFetcher.fetchBytes(CorePriority.NORMAL)
        }
    } finally {
        cancelledFetcher.cleanup()
    }
}

private suspend fun verifyInvalidUrlFailure(urlString: String) {
    val loadDataFetcher = AppleUrlSessionDataFetcher(CoreGlideUrl(urlString))
    try {
        val callbackResult = CompletableDeferred<Result<BufferedSource?>>()
        loadDataFetcher.loadData(
            CorePriority.NORMAL,
            object : CoreDataFetcher.DataCallback<BufferedSource> {
                override fun onDataReady(data: BufferedSource?) {
                    data?.close()
                    callbackResult.complete(Result.success(data))
                }

                override fun onLoadFailed(e: Exception) {
                    callbackResult.complete(Result.failure(e))
                }
            },
        )
        val callbackOutcome =
            withContext(Dispatchers.Default) {
                withTimeout(INVALID_URL_CALLBACK_TIMEOUT) { callbackResult.await() }
            }
        val callbackFailure = callbackOutcome.exceptionOrNull()
        assertIs<CoreHttpException>(
            callbackFailure,
            "Expected CoreHttpException from AppleUrlSessionDataFetcher.loadData($urlString), " +
                "got $callbackOutcome",
        )
    } finally {
        loadDataFetcher.cleanup()
    }

    val fetchBytesFetcher = AppleUrlSessionDataFetcher(CoreGlideUrl(urlString))
    try {
        val fetchFailure =
            assertFailsWith<CoreHttpException>(
                "Expected CoreHttpException from AppleUrlSessionDataFetcher.fetchBytes($urlString)"
            ) {
                fetchBytesFetcher.fetchBytes(CorePriority.NORMAL)
            }
        assertTrue(
            fetchFailure.message.orEmpty().isNotBlank(),
            "CoreHttpException from fetchBytes($urlString) must include a diagnostic message",
        )
    } finally {
        fetchBytesFetcher.cleanup()
    }
}

private val INVALID_URL_CALLBACK_TIMEOUT = 10.seconds

private const val PROBE_DIM = 100
