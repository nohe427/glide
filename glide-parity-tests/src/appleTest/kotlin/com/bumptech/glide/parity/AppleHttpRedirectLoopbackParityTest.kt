@file:OptIn(ExperimentalAtomicApi::class)

package com.bumptech.glide.parity

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreHttpException
import com.bumptech.glide.core.load.data.AppleUrlSessionDataFetcher
import com.bumptech.glide.core.load.model.CoreGlideUrl
import com.bumptech.glide.parity.fixtures.ParityFixtures
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import platform.Foundation.NSCondition
import platform.Foundation.NSDate
import platform.Foundation.dateWithTimeIntervalSinceNow

/**
 * Targeted Apple loopback HTTP regression tests exercising real [AppleUrlSessionDataFetcher] and
 * `NSURLSession` HTTP I/O end-to-end through unmodified `GlideCore.execute(...)`
 * (`withAppleDefaults` without `installKtor`) on both `iosSimulatorArm64Test` and `macosArm64Test`.
 */
internal class AppleHttpRedirectLoopbackParityTest {
    @Test
    fun appleDefaultFetcherHttp200StringUrlAndCrossOriginMixedCaseRedirectsViaGlideCore() =
        runTest(timeout = TEST_TIMEOUT) {
            val jpegBytes = ParityFixtures.loadExifSample("Landscape_1.jpg")
            val targetServer =
                AppleLoopbackHttpServer.start { request ->
                    when (request.target) {
                        "/string.jpg",
                        "/final.jpg" ->
                            AppleLoopbackResponse(
                                statusCode = HTTP_OK,
                                headers = mapOf("Content-Type" to "image/jpeg"),
                                body = jpegBytes,
                            )
                        else -> AppleLoopbackResponse(statusCode = HTTP_NOT_FOUND)
                    }
                }
            val originServer =
                AppleLoopbackHttpServer.start { request ->
                    buildAppleOriginResponse(request.target, targetServer.baseUrl, jpegBytes)
                }

            val glideCore = ParityPlatformHarness.createGlideCore()
            try {
                // 1. Raw String URL routes through HttpUrlStringModelLoader ->
                // AppleUrlSessionModelLoader -> AppleUrlSessionDataFetcher.
                executeAndAssertLandscapeJpeg(
                    glideCore,
                    "${targetServer.baseUrl}/string.jpg",
                    "String URL HTTP 200",
                )

                // 2. Mixed-case sensitive headers retained on same-origin hop, stripped on
                // cross-origin hop while preserving custom X-Apple-Trace.
                val mixedCaseHeaders =
                    buildAppleTraceHeaders(
                        authHeaderName = "aUtHoRiZaTiOn",
                        proxyAuthHeaderName = "proxy-authorization",
                        cookieHeaderName = "cOoKiE",
                        cookie2HeaderName = "cOoKiE2",
                    )
                val redirectModel = CoreGlideUrl("${originServer.baseUrl}/hop-0", mixedCaseHeaders)
                executeAndAssertLandscapeJpeg(
                    glideCore,
                    redirectModel,
                    "mixed-case cross-origin redirect",
                )

                assertRetainedAppleSensitiveHeaders(
                    originServer.requestsForTarget("/hop-1").single(),
                    label = "mixed-case same-origin hop-1",
                )
                assertStrippedAppleSensitiveHeaders(
                    targetServer.requestsForTarget("/final.jpg").single(),
                    label = "mixed-case cross-origin final.jpg",
                )
            } finally {
                ParityPlatformHarness.shutdown(glideCore)
                originServer.close()
                targetServer.close()
                originServer.assertNoUnexpectedErrors()
                targetServer.assertNoUnexpectedErrors()
            }
        }

    @Test
    fun appleDefaultFetcherEnforcesRedirectLimitLoopDetectionAndIssue386RedirectsViaGlideCore() =
        runTest(timeout = TEST_TIMEOUT) {
            val jpegBytes = ParityFixtures.loadExifSample("Landscape_1.jpg")
            val server =
                AppleLoopbackHttpServer.start { request ->
                    buildAppleOriginResponse(request.target, targetBaseUrl = null, jpegBytes)
                }
            val glideCore = ParityPlatformHarness.createGlideCore()
            try {
                // 1. Exact 5 redirects succeed through GlideCore.execute.
                executeAndAssertLandscapeJpeg(
                    glideCore,
                    CoreGlideUrl("${server.baseUrl}/max/0"),
                    "5-hop allowed redirect",
                )

                // 2. 6th redirect aborts with CoreHttpException via GlideCore.execute.
                val overflowEx =
                    executeExpectingHttpFailure(glideCore, "${server.baseUrl}/overflow/0")
                assertTrue(
                    overflowEx.message.orEmpty().contains("Too many"),
                    "Expected redirect limit error, got ${overflowEx.message}",
                )

                // 3. 3-hop redirect loop (A -> B -> C -> A) aborts with CoreHttpException.
                val loopEx = executeExpectingHttpFailure(glideCore, "${server.baseUrl}/loop-a")
                assertTrue(
                    loopEx.message.orEmpty().contains("loop", ignoreCase = true),
                    "Expected redirect loop error, got ${loopEx.message}",
                )

                // 4. HTTP 403 surfaces exact statusCode through GlideCore.execute.
                val forbiddenEx =
                    executeExpectingHttpFailure(glideCore, "${server.baseUrl}/forbidden")
                assertEquals(HTTP_FORBIDDEN, forbiddenEx.statusCode)

                // 5. #386 non-HTTP & empty-host redirect targets abort cleanly over live HTTP.
                for (path in listOf("/bad-file", "/bad-data", "/bad-ftp", "/bad-empty-host")) {
                    executeExpectingHttpFailure(glideCore, "${server.baseUrl}$path")
                }
            } finally {
                ParityPlatformHarness.shutdown(glideCore)
                server.close()
                server.assertNoUnexpectedErrors()
            }
        }

    @Test
    fun appleDefaultFetcherCancelsInFlightLoopbackRequestWithoutWaitingForTimeout() =
        runTest(timeout = TEST_TIMEOUT) {
            val arrived = AtomicBoolean(false)
            val releaseCondition = NSCondition()
            var released = false
            val server =
                startHangGateServer(
                    arrived = arrived,
                    releaseCondition = releaseCondition,
                    isReleased = { released },
                )
            val releaseHang: () -> Unit = {
                releaseCondition.lock()
                released = true
                releaseCondition.broadcast()
                releaseCondition.unlock()
            }
            server.registerCloseHook(releaseHang)

            val fetcher =
                AppleUrlSessionDataFetcher(
                    glideUrl = CoreGlideUrl("${server.baseUrl}/hang"),
                    timeoutMs = HANG_FETCHER_TIMEOUT_MS,
                )
            val scope = CoroutineScope(Dispatchers.Default)
            try {
                val deferred = scope.async { fetcher.fetchBytes(CorePriority.NORMAL) }
                awaitConditionOnWallClock { arrived.load() }

                val cancelStart = TimeSource.Monotonic.markNow()
                deferred.cancel()
                val outcome =
                    withContext(Dispatchers.Default) {
                        withTimeout(CANCEL_ASSERT_TIMEOUT) { runCatching { deferred.await() } }
                    }
                assertIs<CancellationException>(
                    outcome.exceptionOrNull(),
                    "Expected CancellationException on cancelled loopback fetch, got $outcome",
                )
                assertTrue(
                    cancelStart.elapsedNow() < CANCEL_ASSERT_TIMEOUT,
                    "In-flight NSURLSession cancel took too long: ${cancelStart.elapsedNow()}",
                )
            } finally {
                releaseHang()
                fetcher.cleanup()
                scope.cancel()
                server.close()
                server.assertNoUnexpectedErrors()
            }
        }

    private fun startHangGateServer(
        arrived: AtomicBoolean,
        releaseCondition: NSCondition,
        isReleased: () -> Boolean,
    ): AppleLoopbackHttpServer =
        AppleLoopbackHttpServer.start { request ->
            if (request.target == "/hang") {
                AppleLoopbackResponse(
                    statusCode = HTTP_OK,
                    beforeWrite = {
                        arrived.store(true)
                        releaseCondition.lock()
                        try {
                            val deadline =
                                NSDate.dateWithTimeIntervalSinceNow(HANG_MAX_WAIT_SECONDS)
                            while (!isReleased()) {
                                if (!releaseCondition.waitUntilDate(deadline)) {
                                    break
                                }
                            }
                        } finally {
                            releaseCondition.unlock()
                        }
                    },
                )
            } else {
                AppleLoopbackResponse(statusCode = HTTP_NOT_FOUND)
            }
        }

    private suspend fun awaitConditionOnWallClock(condition: () -> Boolean) {
        val mark = TimeSource.Monotonic.markNow()
        while (!condition() && mark.elapsedNow() < SERVER_ARRIVAL_TIMEOUT) {
            withContext(Dispatchers.Default) { delay(POLL_INTERVAL) }
        }
        assertTrue(condition(), "Timed out waiting for loopback server request arrival")
    }

    private suspend fun executeExpectingHttpFailure(
        glideCore: GlideCore,
        url: String,
    ): CoreHttpException {
        val result =
            glideCore.execute(ImageRequest.Builder(CoreGlideUrl(url), PlatformImage::class).build())
        val failure =
            assertIs<GlideResult.Failure>(
                result,
                "Expected GlideResult.Failure for $url, got $result",
            )
        return assertNotNull(
            failure.exception.getRootCauses().filterIsInstance<CoreHttpException>().firstOrNull(),
            "Expected CoreHttpException root cause for $url, got ${failure.exception}",
        )
    }

    private companion object {
        private val TEST_TIMEOUT = 60.seconds
        private val SERVER_ARRIVAL_TIMEOUT = 5.seconds
        private val CANCEL_ASSERT_TIMEOUT = 3.seconds
        private val POLL_INTERVAL = 10.milliseconds
        private const val HANG_MAX_WAIT_SECONDS = 12.0
        private const val HANG_FETCHER_TIMEOUT_MS = 10_000
        private const val HTTP_OK = 200
        private const val HTTP_FORBIDDEN = 403
        private const val HTTP_NOT_FOUND = 404
    }
}
