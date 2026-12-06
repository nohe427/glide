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
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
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
}
