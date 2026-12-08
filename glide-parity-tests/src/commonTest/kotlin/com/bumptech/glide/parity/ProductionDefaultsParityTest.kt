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
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.test.runTest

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
            buildRemoteRequest(
                url = REMOTE_RESOURCE_URL,
                width = SMALL_TARGET_W,
                height = SMALL_TARGET_H,
                strategy = CoreDiskCacheStrategy.RESOURCE,
            )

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
            assertEquals(
                countBefore + 1,
                getHttpCount(),
                "Cache-only RESOURCE poll for $REMOTE_RESOURCE_URL must not re-fetch HTTP " +
                    "(expected=${countBefore + 1}, actual=${getHttpCount()})",
            )
            val pixels = ParityPlatformHarness.extractRgbaPixels(resourceHit.value)
            assertTrue(pixels.width > 0 && pixels.height > 0)
        } finally {
            resourceHit.release()
        }
    }

    private suspend fun verifyRemoteAllStrategy(core: GlideCore, getHttpCount: () -> Int) {
        val countBefore = getHttpCount()
        val primaryRequest =
            buildRemoteRequest(
                url = REMOTE_ALL_URL,
                width = SMALL_TARGET_W,
                height = SMALL_TARGET_H,
                strategy = CoreDiskCacheStrategy.ALL,
            )

        val remote = assertIs<GlideResult.Success<PlatformImage>>(core.execute(primaryRequest))
        try {
            assertEquals(CoreDataSource.REMOTE, remote.dataSource)
            assertEquals(
                countBefore + 1,
                getHttpCount(),
                "Initial REMOTE load for $REMOTE_ALL_URL must perform 1 HTTP fetch",
            )
        } finally {
            remote.release()
        }

        awaitDiskCacheHit(core, primaryRequest, CoreDataSource.RESOURCE_DISK_CACHE).use {
            assertEquals(
                countBefore + 1,
                getHttpCount(),
                "Cache-only RESOURCE poll for $REMOTE_ALL_URL must not re-fetch HTTP",
            )
        }

        val resizedRequest =
            buildRemoteRequest(
                url = REMOTE_ALL_URL,
                width = MEDIUM_TARGET_W,
                height = MEDIUM_TARGET_H,
                strategy = CoreDiskCacheStrategy.ALL,
            )
        awaitDiskCacheHit(core, resizedRequest, CoreDataSource.DATA_DISK_CACHE).use {
            assertEquals(
                countBefore + 1,
                getHttpCount(),
                "Cache-only DATA_DISK_CACHE decode for $REMOTE_ALL_URL must not re-fetch HTTP",
            )
        }
    }

    private fun buildRemoteRequest(
        url: String,
        width: Int,
        height: Int,
        strategy: CoreDiskCacheStrategy,
    ): ImageRequest<PlatformImage> =
        ImageRequest.Builder(url, PlatformImage::class)
            .config(
                RequestConfig.Builder()
                    .override(width, height)
                    .option(CoreDownsampleStrategy.OPTION, CoreDownsampleStrategy.FIT_CENTER)
                    .diskCacheStrategy(strategy)
                    .build()
            )
            .build()

    private companion object {
        private val TEST_TIMEOUT = 60.seconds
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
