package com.bumptech.glide.parity

import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.engine.cache.NoOpDiskCache
import com.bumptech.glide.core.load.resource.bitmap.CoreDownsampleStrategy
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.parity.fixtures.ParityFixtures
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

/**
 * Production-fidelity parity tests verifying unmodified `with*Defaults()` (real disk caches,
 * default memory sizing, and active OS memory-pressure bridges) and
 * `CoreDiskCacheStrategy.RESOURCE` / `CoreDiskCacheStrategy.ALL` end-to-end across all targets.
 */
internal class ProductionDefaultsParityTest : PlatformParityTestBase() {
    @Test
    fun unmodifiedWithDefaultsProvidesRealDiskCacheAndResourceStrategy() =
        runTest(timeout = TEST_TIMEOUT) {
            val core = ParityPlatformHarness.createProductionDefaultsGlideCore()
            try {
                if (ParityPlatformHarness.expectsRealDiskCache) {
                    assertFalse(
                        core.diskCache is NoOpDiskCache,
                        "Unmodified with*Defaults() must attach a real disk cache on " +
                            "${ParityPlatformHarness.platform}",
                    )
                }

                val request =
                    ImageRequest.Builder(ONE_BY_ONE_RED_PNG_DATA_URL, PlatformImage::class)
                        .config(
                            RequestConfig.Builder()
                                .override(DATA_URL_SIZE, DATA_URL_SIZE)
                                .diskCacheStrategy(CoreDiskCacheStrategy.RESOURCE)
                                .build()
                        )
                        .build()

                val first = assertIs<GlideResult.Success<PlatformImage>>(core.execute(request))
                try {
                    assertEquals(CoreDataSource.LOCAL, first.dataSource)
                    val pixels = ParityPlatformHarness.extractRgbaPixels(first.value)
                    assertEquals(DATA_URL_SIZE, pixels.width)
                    assertEquals(DATA_URL_SIZE, pixels.height)
                } finally {
                    first.release()
                }

                if (ParityPlatformHarness.expectsRealDiskCache) {
                    val cached =
                        awaitDiskCacheHit(
                            core = core,
                            request = request,
                            expectedDataSource = CoreDataSource.RESOURCE_DISK_CACHE,
                        )
                    try {
                        val pixels = ParityPlatformHarness.extractRgbaPixels(cached.value)
                        assertEquals(DATA_URL_SIZE, pixels.width)
                        assertEquals(DATA_URL_SIZE, pixels.height)
                    } finally {
                        cached.release()
                    }
                }
            } finally {
                core.clearDiskCache()
                core.shutdown()
            }
        }

    @Test
    fun harnessRealDiskCachePersistsResourceAndAllStrategiesForRemoteLoads() =
        runTest(timeout = TEST_TIMEOUT) {
            val jpegBytes = ParityFixtures.loadExifSample("Landscape_1.jpg")
            var httpRequestCount = 0
            val client =
                HttpClient(
                    MockEngine { _ ->
                        httpRequestCount++
                        respond(
                            content = jpegBytes,
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, "image/jpeg"),
                        )
                    }
                )
            val core = ParityPlatformHarness.createGlideCore(httpClient = client)
            try {
                if (!ParityPlatformHarness.expectsRealDiskCache) {
                    return@runTest
                }
                assertFalse(core.diskCache is NoOpDiskCache)

                verifyRemoteResourceStrategy(core, getHttpCount = { httpRequestCount })
                verifyRemoteAllStrategy(core, getHttpCount = { httpRequestCount })
            } finally {
                core.clearDiskCache()
                ParityPlatformHarness.shutdown(core)
                client.close()
            }
        }

    private suspend fun verifyRemoteResourceStrategy(core: GlideCore, getHttpCount: () -> Int) {
        val countBefore = getHttpCount()
        val request =
            ImageRequest.Builder(REMOTE_RESOURCE_URL, PlatformImage::class)
                .config(
                    RequestConfig.Builder()
                        .override(SMALL_TARGET_W, SMALL_TARGET_H)
                        .option(CoreDownsampleStrategy.OPTION, CoreDownsampleStrategy.FIT_CENTER)
                        .diskCacheStrategy(CoreDiskCacheStrategy.RESOURCE)
                        .build()
                )
                .build()

        val remote = assertIs<GlideResult.Success<PlatformImage>>(core.execute(request))
        try {
            assertEquals(CoreDataSource.REMOTE, remote.dataSource)
            assertEquals(countBefore + 1, getHttpCount())
        } finally {
            remote.release()
        }

        val resourceHit =
            awaitDiskCacheHit(
                core = core,
                request = request,
                expectedDataSource = CoreDataSource.RESOURCE_DISK_CACHE,
            )
        try {
            assertEquals(countBefore + 1, getHttpCount())
            val pixels = ParityPlatformHarness.extractRgbaPixels(resourceHit.value)
            assertTrue(pixels.width > 0 && pixels.height > 0)
        } finally {
            resourceHit.release()
        }
    }

    private suspend fun verifyRemoteAllStrategy(core: GlideCore, getHttpCount: () -> Int) {
        val countBefore = getHttpCount()
        val primaryRequest =
            ImageRequest.Builder(REMOTE_ALL_URL, PlatformImage::class)
                .config(
                    RequestConfig.Builder()
                        .override(SMALL_TARGET_W, SMALL_TARGET_H)
                        .option(CoreDownsampleStrategy.OPTION, CoreDownsampleStrategy.FIT_CENTER)
                        .diskCacheStrategy(CoreDiskCacheStrategy.ALL)
                        .build()
                )
                .build()

        val remote = assertIs<GlideResult.Success<PlatformImage>>(core.execute(primaryRequest))
        try {
            assertEquals(CoreDataSource.REMOTE, remote.dataSource)
            assertEquals(countBefore + 1, getHttpCount())
        } finally {
            remote.release()
        }

        val resourceHit =
            awaitDiskCacheHit(
                core = core,
                request = primaryRequest,
                expectedDataSource = CoreDataSource.RESOURCE_DISK_CACHE,
            )
        resourceHit.release()
        assertEquals(countBefore + 1, getHttpCount())

        val resizedRequest =
            ImageRequest.Builder(REMOTE_ALL_URL, PlatformImage::class)
                .config(
                    RequestConfig.Builder()
                        .override(MEDIUM_TARGET_W, MEDIUM_TARGET_H)
                        .option(CoreDownsampleStrategy.OPTION, CoreDownsampleStrategy.FIT_CENTER)
                        .diskCacheStrategy(CoreDiskCacheStrategy.ALL)
                        .build()
                )
                .build()
        core.clearMemory()
        val dataHit =
            awaitDiskCacheHit(
                core = core,
                request = resizedRequest,
                expectedDataSource = CoreDataSource.DATA_DISK_CACHE,
            )
        dataHit.release()
        assertEquals(countBefore + 1, getHttpCount())
    }

    private suspend fun awaitDiskCacheHit(
        core: GlideCore,
        request: ImageRequest<PlatformImage>,
        expectedDataSource: CoreDataSource,
    ): GlideResult.Success<PlatformImage> {
        val mark = TimeSource.Monotonic.markNow()
        var lastSource: CoreDataSource? = null
        while (mark.elapsedNow() < DISK_WRITE_SETTLE_TIMEOUT) {
            core.clearMemory()
            val candidate = assertIs<GlideResult.Success<PlatformImage>>(core.execute(request))
            if (candidate.dataSource == expectedDataSource) {
                return candidate
            }
            lastSource = candidate.dataSource
            candidate.release()
            withContext(Dispatchers.Default) { delay(DISK_POLL_INTERVAL) }
        }
        error("Expected disk cache hit $expectedDataSource within timeout, last was $lastSource")
    }

    private companion object {
        private val TEST_TIMEOUT = 60.seconds
        private val DISK_WRITE_SETTLE_TIMEOUT = 5.seconds
        private val DISK_POLL_INTERVAL = 20.milliseconds
        private const val DATA_URL_SIZE = 1
        private const val SMALL_TARGET_W = 80
        private const val SMALL_TARGET_H = 60
        private const val MEDIUM_TARGET_W = 160
        private const val MEDIUM_TARGET_H = 120
        private const val REMOTE_RESOURCE_URL = "https://parity.example/disk-resource.jpg"
        private const val REMOTE_ALL_URL = "https://parity.example/disk-all.jpg"
        private const val ONE_BY_ONE_RED_PNG_DATA_URL =
            "data:image/png;base64," +
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4" +
                "nGP4z8AAAAMBAQDJ/pLvAAAAAElFTkSuQmCC"
    }
}
