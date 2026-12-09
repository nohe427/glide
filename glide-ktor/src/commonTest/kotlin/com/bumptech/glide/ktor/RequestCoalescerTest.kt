package com.bumptech.glide.ktor

import com.bumptech.glide.core.concurrent.AtomicInt
import com.bumptech.glide.core.load.CoreHttpException
import com.bumptech.glide.core.load.model.CoreGlideUrl
import com.bumptech.glide.core.load.model.CoreHeaders
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.test.runTest

public class RequestCoalescerTest {
    private fun headersMap(vararg entries: Pair<String, String>): CoreHeaders =
        object : CoreHeaders {
            override fun getHeaders(): Map<String, String> = linkedMapOf(*entries)
        }

    @Test
    public fun concurrentRequestsForSameUrl_executeOnceAndDeliverIndependentCopies() = runTest {
        val requestCount = AtomicInt(0)
        val firstRequestEntered = CompletableDeferred<Unit>()
        val releaseResponse = CompletableDeferred<Unit>()
        val payload = "coalesced-image-bytes".encodeToByteArray()

        val client =
            HttpClient(
                MockEngine {
                    requestCount.incrementAndGet()
                    firstRequestEntered.complete(Unit)
                    releaseResponse.await()
                    respond(content = payload, status = HttpStatusCode.OK)
                }
            )
        val coalescer = RequestCoalescer(coroutineContext)
        try {
            val urls =
                listOf(
                    CoreGlideUrl("https://cdn.example.com/photo.png"),
                    CoreGlideUrl("HTTPS://CDN.EXAMPLE.COM:443/photo.png"),
                    CoreGlideUrl("https://cdn.example.com/photo.png"),
                    CoreGlideUrl("https://cdn.example.com:443/photo.png"),
                )
            val deferredSources =
                urls.map { url ->
                    async {
                        val fetcher =
                            KtorFetcher(
                                httpClient = client,
                                glideUrl = url,
                                config = KtorFetcherConfig(coalesceRequests = true),
                                coalescer = coalescer,
                            )
                        try {
                            fetcher.fetchSource()
                        } finally {
                            fetcher.cleanup()
                        }
                    }
                }
            firstRequestEntered.await()
            assertEquals(1, coalescer.inFlightCount)
            releaseResponse.complete(Unit)

            val sources = deferredSources.awaitAll()
            assertEquals(1, requestCount.value)
            assertEquals(0, coalescer.inFlightCount)

            // Consuming one BufferedSource must not affect any other coalesced consumer.
            val firstBytes = sources[0].readByteArray()
            assertContentEquals(payload, firstBytes)
            assertTrue(sources[0].exhausted())
            for (i in 1 until sources.size) {
                assertContentEquals(payload, sources[i].readByteArray())
            }
        } finally {
            coalescer.close()
            client.close()
        }
    }

    @Test
    public fun cancellingOneOfTwoWaiters_doesNotAbortSharedRequestForRemainingWaiter() = runTest {
        val requestCount = AtomicInt(0)
        val requestStarted = CompletableDeferred<Unit>()
        val releaseResponse = CompletableDeferred<Unit>()
        val payload = byteArrayOf(10, 20, 30, 40)

        val client =
            HttpClient(
                MockEngine {
                    requestCount.incrementAndGet()
                    requestStarted.complete(Unit)
                    releaseResponse.await()
                    respond(content = payload, status = HttpStatusCode.OK)
                }
            )
        val coalescer = RequestCoalescer(coroutineContext)
        try {
            val url = CoreGlideUrl("https://cdn.example.com/shared.png")
            val waiter1 = async {
                val fetcher = KtorFetcher(client, url, coalescer = coalescer)
                try {
                    fetcher.fetchBytes()
                } finally {
                    fetcher.cleanup()
                }
            }
            val waiter2 = async {
                val fetcher = KtorFetcher(client, url, coalescer = coalescer)
                try {
                    fetcher.fetchBytes()
                } finally {
                    fetcher.cleanup()
                }
            }

            requestStarted.await()
            waiter1.cancel()
            assertFailsWith<CancellationException> { waiter1.await() }

            // Shared request must still be active for waiter2!
            assertEquals(1, coalescer.inFlightCount)
            releaseResponse.complete(Unit)

            assertContentEquals(payload, waiter2.await())
            assertEquals(1, requestCount.value)
            assertEquals(0, coalescer.inFlightCount)
        } finally {
            coalescer.close()
            client.close()
        }
    }

    @Test
    public fun cancellingAllWaiters_abortsUnderlyingInFlightKtorRequest() = runTest {
        val requestStarted = CompletableDeferred<Unit>()
        val requestAborted = CompletableDeferred<Unit>()

        val client =
            HttpClient(
                MockEngine {
                    requestStarted.complete(Unit)
                    try {
                        awaitCancellation()
                    } catch (e: CancellationException) {
                        requestAborted.complete(Unit)
                        throw e
                    }
                }
            )
        val coalescer = RequestCoalescer(coroutineContext)
        try {
            val url = CoreGlideUrl("https://cdn.example.com/cancel-all.png")
            val waiter1 = async {
                val fetcher = KtorFetcher(client, url, coalescer = coalescer)
                try {
                    fetcher.fetchBytes()
                } finally {
                    fetcher.cleanup()
                }
            }
            val waiter2 = async {
                val fetcher = KtorFetcher(client, url, coalescer = coalescer)
                try {
                    fetcher.fetchBytes()
                } finally {
                    fetcher.cleanup()
                }
            }

            requestStarted.await()
            assertEquals(1, coalescer.inFlightCount)

            waiter1.cancel()
            assertFailsWith<CancellationException> { waiter1.await() }
            assertEquals(1, coalescer.inFlightCount)

            waiter2.cancel()
            assertFailsWith<CancellationException> { waiter2.await() }
            requestAborted.await()
            assertEquals(0, coalescer.inFlightCount)
        } finally {
            coalescer.close()
            client.close()
        }
    }

    @Test
    public fun headersCanonicalization_sameHeadersInDifferentOrderCoalesce_distinctHeadersDoNot() =
        runTest {
            val requestCount = AtomicInt(0)
            val gate1 = CompletableDeferred<Unit>()
            val gate2 = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val client =
                HttpClient(
                    MockEngine { request ->
                        val n = requestCount.incrementAndGet()
                        if (n == 1) gate1.complete(Unit)
                        if (n == 2) gate2.complete(Unit)
                        release.await()
                        val auth = request.headers["Authorization"] ?: "none"
                        respond(content = auth.encodeToByteArray(), status = HttpStatusCode.OK)
                    }
                )
            val coalescer = RequestCoalescer(coroutineContext)
            try {
                val urlA1 =
                    CoreGlideUrl(
                        "https://api.example.com/private.png",
                        headersMap("Accept" to "image/png", "Authorization" to "Bearer user-1"),
                    )
                val urlA2 =
                    CoreGlideUrl(
                        "https://api.example.com/private.png",
                        headersMap("authorization" to "Bearer user-1", "accept" to "image/png"),
                    )
                val urlB =
                    CoreGlideUrl(
                        "https://api.example.com/private.png",
                        headersMap("Accept" to "image/png", "Authorization" to "Bearer user-2"),
                    )

                val jobA1 = async { fetchCoalescedBytes(client, urlA1, coalescer).decodeToString() }
                val jobA2 = async { fetchCoalescedBytes(client, urlA2, coalescer).decodeToString() }
                val jobB = async { fetchCoalescedBytes(client, urlB, coalescer).decodeToString() }

                gate1.await()
                gate2.await()
                assertEquals(2, coalescer.inFlightCount)
                release.complete(Unit)

                assertEquals("Bearer user-1", jobA1.await())
                assertEquals("Bearer user-1", jobA2.await())
                assertEquals("Bearer user-2", jobB.await())
                assertEquals(2, requestCount.value)
                assertEquals(0, coalescer.inFlightCount)
            } finally {
                coalescer.close()
                client.close()
            }
        }

    @Test
    public fun failedCoalescedRequest_propagatesToAllWaitersAndSubsequentRetrySucceeds() = runTest {
        val attempts = AtomicInt(0)
        val firstAttemptStarted = CompletableDeferred<Unit>()
        val releaseFirstAttempt = CompletableDeferred<Unit>()
        val client =
            HttpClient(
                MockEngine {
                    if (attempts.incrementAndGet() == 1) {
                        firstAttemptStarted.complete(Unit)
                        releaseFirstAttempt.await()
                        respond(content = "error", status = HttpStatusCode.InternalServerError)
                    } else {
                        respond(
                            content = "recovered".encodeToByteArray(),
                            status = HttpStatusCode.OK,
                        )
                    }
                }
            )
        val coalescer = RequestCoalescer(coroutineContext)
        try {
            val url = CoreGlideUrl("https://flaky.example.com/image.png")
            supervisorScope {
                val w1 = async { fetchCoalescedBytes(client, url, coalescer) }
                val w2 = async { fetchCoalescedBytes(client, url, coalescer) }
                firstAttemptStarted.await()
                releaseFirstAttempt.complete(Unit)
                assertEquals(500, assertFailsWith<CoreHttpException> { w1.await() }.statusCode)
                assertEquals(500, assertFailsWith<CoreHttpException> { w2.await() }.statusCode)
                assertEquals(1, attempts.value)
                assertEquals(0, coalescer.inFlightCount)
            }
            val recovered = fetchCoalescedBytes(client, url, coalescer).decodeToString()
            assertEquals("recovered", recovered)
            assertEquals(2, attempts.value)
            assertEquals(0, coalescer.inFlightCount)
        } finally {
            coalescer.close()
            client.close()
        }
    }

    @Test
    public fun scopedRequestKey_equalityDistinguishesPolicyAndNormalizesUrlHeaders() {
        val url = "HTTPS://CDN.EXAMPLE.COM:443/policy.png"
        val headers = mapOf("Accept" to "image/png", "Authorization" to "Bearer secret")
        val defaultKey = RequestCoalescer.ScopedRequestKey.from(url, headers)
        val maxOneKey = RequestCoalescer.ScopedRequestKey.from(url, headers, maxRedirects = 1)
        val noStripKey =
            RequestCoalescer.ScopedRequestKey.from(
                url,
                headers,
                stripSensitiveHeadersOnCrossOriginRedirects = false,
            )
        val publicKey = RequestCoalescer.RequestKey.from(url, headers)

        assertNotEquals(defaultKey, maxOneKey)
        assertNotEquals(defaultKey, noStripKey)
        assertNotEquals(maxOneKey, noStripKey)
        assertEquals(defaultKey, RequestCoalescer.ScopedRequestKey.from(publicKey))
    }

    @Test
    public fun scopedRequestKey_distinctRedirectPoliciesDoNotCoalesce_matchingPoliciesDo() =
        runTest {
            val coalescer = RequestCoalescer(coroutineContext)
            try {
                val url = "HTTPS://CDN.EXAMPLE.COM:443/policy.png"
                val headers = mapOf("Accept" to "image/png", "Authorization" to "Bearer secret")
                val defaultKey = RequestCoalescer.ScopedRequestKey.from(url, headers)
                val maxOneKey =
                    RequestCoalescer.ScopedRequestKey.from(url, headers, maxRedirects = 1)
                val noStripKey =
                    RequestCoalescer.ScopedRequestKey.from(
                        url,
                        headers,
                        stripSensitiveHeadersOnCrossOriginRedirects = false,
                    )
                val publicKey = RequestCoalescer.RequestKey.from(url, headers)

                val gates = List(3) { CompletableDeferred<Unit>() }
                val release = CompletableDeferred<Unit>()
                val calls = AtomicInt(0)

                val jobPublic = async {
                    coalescer.coalesce(publicKey) {
                        calls.incrementAndGet()
                        gates[0].complete(Unit)
                        release.await()
                        "default-policy".encodeToByteArray()
                    }
                }
                val jobScoped = async { coalescer.coalesceSource(defaultKey) { ByteArray(0) } }
                val jobMaxOne = async {
                    coalescer.coalesce(maxOneKey) {
                        calls.incrementAndGet()
                        gates[1].complete(Unit)
                        release.await()
                        "max-one".encodeToByteArray()
                    }
                }
                val jobNoStrip = async {
                    coalescer.coalesce(noStripKey) {
                        calls.incrementAndGet()
                        gates[2].complete(Unit)
                        release.await()
                        "no-strip".encodeToByteArray()
                    }
                }

                gates.forEach { it.await() }
                assertEquals(3, coalescer.inFlightCount)
                release.complete(Unit)

                assertEquals("default-policy", jobPublic.await().decodeToString())
                assertEquals("default-policy", jobScoped.await().readByteArray().decodeToString())
                assertEquals("max-one", jobMaxOne.await().decodeToString())
                assertEquals("no-strip", jobNoStrip.await().decodeToString())
                assertEquals(3, calls.value)
                assertEquals(0, coalescer.inFlightCount)
            } finally {
                coalescer.close()
            }
        }

    @Test
    public fun perCallerTimeout_shortWaiterTimesOutWithoutCancellingLongerOrNullWaiter() = runTest {
        val coalescer = RequestCoalescer(coroutineContext)
        try {
            val key =
                RequestCoalescer.ScopedRequestKey.from(
                    url = "https://cdn.example.com/slow-shared.png",
                    maxRedirects = 5,
                    stripSensitiveHeadersOnCrossOriginRedirects = true,
                )
            val fetchStarted = CompletableDeferred<Unit>()
            val releaseFetch = CompletableDeferred<Unit>()
            val fetchCount = AtomicInt(0)
            val payload = "shared-slow-payload".encodeToByteArray()

            supervisorScope {
                val shortTimeoutWaiter = async {
                    coalescer.coalesce(key, timeoutMillis = 50L) {
                        fetchCount.incrementAndGet()
                        fetchStarted.complete(Unit)
                        releaseFetch.await()
                        payload
                    }
                }
                fetchStarted.await()

                val longTimeoutWaiter = async {
                    coalescer.coalesceSource(key, timeoutMillis = 5_000L) {
                        fetchCount.incrementAndGet()
                        ByteArray(0)
                    }
                }
                val noTimeoutWaiter = async {
                    coalescer.coalesce(key, timeoutMillis = null) {
                        fetchCount.incrementAndGet()
                        ByteArray(0)
                    }
                }

                // Caller A times out at 50 ms while Caller B & C continue waiting.
                val timeoutError = assertFailsWith<CoreHttpException> { shortTimeoutWaiter.await() }
                assertEquals(CoreHttpException.UNKNOWN, timeoutError.statusCode)
                assertTrue(timeoutError.message?.contains("timed out", ignoreCase = true) == true)
                assertEquals(1, coalescer.inFlightCount)

                // Release underlying fetch at 200 ms; longer & null-timeout waiters still succeed.
                delay(150L)
                releaseFetch.complete(Unit)

                assertContentEquals(payload, longTimeoutWaiter.await().readByteArray())
                assertContentEquals(payload, noTimeoutWaiter.await())
                assertEquals(1, fetchCount.value)
                assertEquals(0, coalescer.inFlightCount)
            }
        } finally {
            coalescer.close()
        }
    }

    @Test
    public fun perCallerTimeout_onlyOrLastWaiterTimingOut_cancelsUnderlyingFetch() = runTest {
        val coalescer = RequestCoalescer(coroutineContext)
        try {
            val key =
                RequestCoalescer.ScopedRequestKey.from("https://cdn.example.com/abort-timeout.png")
            val fetchStarted = CompletableDeferred<Unit>()
            val fetchAborted = CompletableDeferred<Unit>()

            supervisorScope {
                val firstWaiter = async {
                    coalescer.coalesce(key, timeoutMillis = 50L) {
                        fetchStarted.complete(Unit)
                        try {
                            awaitCancellation()
                        } catch (e: CancellationException) {
                            fetchAborted.complete(Unit)
                            throw e
                        }
                    }
                }
                fetchStarted.await()
                val secondWaiter = async {
                    coalescer.coalesceSource(key, timeoutMillis = 120L) { ByteArray(0) }
                }

                assertFailsWith<CoreHttpException> { firstWaiter.await() }
                // Second waiter is still active; underlying fetch must remain alive at 80 ms.
                delay(30L)
                assertTrue(!fetchAborted.isCompleted)
                assertEquals(1, coalescer.inFlightCount)

                // Once second (last) waiter times out at 120 ms, underlying fetch is cancelled.
                assertFailsWith<CoreHttpException> { secondWaiter.await() }
                fetchAborted.await()
                assertEquals(0, coalescer.inFlightCount)
            }
        } finally {
            coalescer.close()
        }
    }

    @Test
    public fun perCallerTimeout_boundaryCompletion_completesCleanlyWithoutLeaks() = runTest {
        val coalescer = RequestCoalescer(coroutineContext)
        try {
            val boundaryKey =
                RequestCoalescer.ScopedRequestKey.from("https://cdn.example.com/boundary.png")
            val expected = "boundary-ok".encodeToByteArray()
            supervisorScope {
                val shortAtBoundary = async {
                    coalescer.coalesce(boundaryKey, timeoutMillis = 50L) {
                        delay(50L)
                        expected
                    }
                }
                val longerWaiter = async {
                    coalescer.coalesce(boundaryKey, timeoutMillis = 500L) { expected }
                }
                val shortOutcome = runCatching { shortAtBoundary.await() }
                if (shortOutcome.isSuccess) {
                    assertContentEquals(expected, shortOutcome.getOrThrow())
                } else {
                    assertTrue(shortOutcome.exceptionOrNull() is CoreHttpException)
                }
                assertContentEquals(expected, longerWaiter.await())
                assertEquals(0, coalescer.inFlightCount)
            }
        } finally {
            coalescer.close()
        }
    }

    @Test
    public fun perCallerTimeout_errorsAndNonPositiveTimeout_propagateCleanlyWithoutLeaks() =
        runTest {
            val coalescer = RequestCoalescer(coroutineContext)
            try {
                val failKey =
                    RequestCoalescer.ScopedRequestKey.from("https://cdn.example.com/fail-fast.png")
                val err =
                    assertFailsWith<CoreHttpException> {
                        coalescer.coalesceSource(failKey, timeoutMillis = 5_000L) {
                            throw CoreHttpException("Not Found", 404)
                        }
                    }
                assertEquals(404, err.statusCode)
                assertEquals(0, coalescer.inFlightCount)

                val cancelKey =
                    RequestCoalescer.ScopedRequestKey.from(
                        "https://cdn.example.com/cancel-fast.png"
                    )
                assertFailsWith<CancellationException> {
                    coalescer.coalesce(cancelKey, timeoutMillis = 5_000L) {
                        throw CancellationException("upstream cancelled")
                    }
                }
                assertEquals(0, coalescer.inFlightCount)

                var invoked = false
                assertFailsWith<CoreHttpException> {
                    coalescer.coalesce(
                        RequestCoalescer.ScopedRequestKey.from("https://cdn.example.com/zero.png"),
                        timeoutMillis = 0L,
                    ) {
                        invoked = true
                        ByteArray(0)
                    }
                }
                assertTrue(!invoked)
                assertEquals(0, coalescer.inFlightCount)
            } finally {
                coalescer.close()
            }
        }

    @Test
    public fun close_concurrentWithActiveWaitersAndTimeouts_cancelsPromptlyAndIsIdempotent() =
        runTest {
            val coalescer = RequestCoalescer(coroutineContext)
            val fetchStarted = CompletableDeferred<Unit>()
            val fetchCancelled = CompletableDeferred<Unit>()
            val key = RequestCoalescer.ScopedRequestKey.from("https://cdn.example.com/closing.png")

            val waiterNoTimeout = async {
                coalescer.coalesce(key, timeoutMillis = null) {
                    fetchStarted.complete(Unit)
                    try {
                        awaitCancellation()
                    } catch (e: CancellationException) {
                        fetchCancelled.complete(Unit)
                        throw e
                    }
                }
            }
            fetchStarted.await()
            val waiterWithTimeout = async {
                coalescer.coalesceSource(key, timeoutMillis = 10_000L) { ByteArray(0) }
            }

            assertEquals(1, coalescer.inFlightCount)
            coalescer.close()
            coalescer.close() // Idempotent.

            assertEquals(0, coalescer.inFlightCount)
            fetchCancelled.await()
            assertFailsWith<CancellationException> { waiterNoTimeout.await() }
            assertFailsWith<CancellationException> { waiterWithTimeout.await() }

            // Subsequent requests after close fail immediately without invoking fetch.
            var postCloseInvoked = false
            assertFailsWith<CancellationException> {
                coalescer.coalesce(key) {
                    postCloseInvoked = true
                    ByteArray(0)
                }
            }
            assertTrue(!postCloseInvoked)
            assertEquals(0, coalescer.inFlightCount)
        }

    @Test
    public fun canonicalization_handlesZeroOneTwoAndManyHeadersDeterministically() = runTest {
        val url = "https://cdn.example.com/headers.png"
        val emptyKey = RequestCoalescer.RequestKey.from(url)
        assertTrue(emptyKey.canonicalHeaders.isEmpty())

        val oneKey = RequestCoalescer.RequestKey.from(url, mapOf("  Authorization " to "Bearer 1"))
        assertEquals(listOf("authorization" to "Bearer 1"), oneKey.canonicalHeaders)

        val twoKeyA =
            RequestCoalescer.RequestKey.from(url, mapOf("X-B" to "2", "accept" to "image/webp"))
        val twoKeyB =
            RequestCoalescer.RequestKey.from(url, mapOf("Accept" to "image/webp", "x-b" to "2"))
        assertEquals(twoKeyA, twoKeyB)
        assertEquals(listOf("accept" to "image/webp", "x-b" to "2"), twoKeyA.canonicalHeaders)

        val manyKeyA =
            RequestCoalescer.RequestKey.from(
                url,
                mapOf(
                    "X-Z" to "z",
                    "Accept" to "image/*",
                    "X-A" to "2",
                    "x-a" to "1",
                    "User-Agent" to "Glide",
                ),
            )
        val manyKeyB =
            RequestCoalescer.RequestKey.from(
                url,
                mapOf(
                    "user-agent" to "Glide",
                    "x-a" to "1",
                    "X-A" to "2",
                    "accept" to "image/*",
                    "x-z" to "z",
                ),
            )
        assertEquals(manyKeyA, manyKeyB)
    }
}

public class RequestCoalescerEmptyPathQueryTest {
    @Test
    public fun emptyPathDistinctQueryUrls_doNotCoalesceAndMatchingCanonicalQueryUrlsCoalesce() =
        runTest {
            val requestCount = AtomicInt(0)
            val gates = List(4) { CompletableDeferred<Unit>() }
            val release = CompletableDeferred<Unit>()

            val client =
                HttpClient(
                    MockEngine { request ->
                        val n = requestCount.incrementAndGet()
                        if (n <= gates.size) {
                            gates[n - 1].complete(Unit)
                        }
                        release.await()
                        respond(
                            content = request.url.toString().encodeToByteArray(),
                            status = HttpStatusCode.OK,
                        )
                    }
                )
            val coalescer = RequestCoalescer(coroutineContext)
            try {
                val url1 = CoreGlideUrl("https://example.com?id=1")
                val url1Canonical = CoreGlideUrl("HTTPS://Example.COM:443?id=1")
                val url2 = CoreGlideUrl("https://example.com?id=2")
                val user1 = CoreGlideUrl("https://user:pass@example.com?id=1")
                val user2 = CoreGlideUrl("https://user:pass@example.com?id=2")

                val job1 = async { fetchCoalescedBytes(client, url1, coalescer).decodeToString() }
                val job1b = async {
                    fetchCoalescedBytes(client, url1Canonical, coalescer).decodeToString()
                }
                val job2 = async { fetchCoalescedBytes(client, url2, coalescer).decodeToString() }
                val jobUser1 = async {
                    fetchCoalescedBytes(client, user1, coalescer).decodeToString()
                }
                val jobUser2 = async {
                    fetchCoalescedBytes(client, user2, coalescer).decodeToString()
                }

                gates.forEach { it.await() }
                assertEquals(4, coalescer.inFlightCount)
                release.complete(Unit)

                assertEquals("https://example.com?id=1", job1.await())
                assertEquals("https://example.com?id=1", job1b.await())
                assertEquals("https://example.com?id=2", job2.await())
                assertEquals("https://user:pass@example.com?id=1", jobUser1.await())
                assertEquals("https://user:pass@example.com?id=2", jobUser2.await())
                assertEquals(4, requestCount.value)
                assertEquals(0, coalescer.inFlightCount)
            } finally {
                coalescer.close()
                client.close()
            }
        }
}

private suspend fun fetchCoalescedBytes(
    client: HttpClient,
    url: CoreGlideUrl,
    coalescer: RequestCoalescer,
): ByteArray {
    val fetcher = KtorFetcher(client, url, coalescer = coalescer)
    return try {
        fetcher.fetchBytes()
    } finally {
        fetcher.cleanup()
    }
}
