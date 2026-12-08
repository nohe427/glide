package com.bumptech.glide.samples.kmpflickr.api

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.get
import io.ktor.client.statement.readRawBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.headersOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class FlickrPhotoSearchServiceTest {
    @Test
    fun offlineSearchFiltersAirplaneSunsetRecentAndEmptyQueriesDeterministically() = runTest {
        val tracker = FlickrRequestTracker()
        val service = FlickrPhotoSearchService.offline(tracker = tracker)
        try {
            val airplanePhotos = service.search(FlickrFixtures.DEFAULT_SEARCH_TERM)
            assertEquals(EXPECTED_AIRPLANE_COUNT, airplanePhotos.size)
            assertEquals(FlickrFixtures.PRIMARY_PHOTO, airplanePhotos.first())
            assertTrue(airplanePhotos.contains(FlickrFixtures.ERROR_PHOTO))
            assertEquals(1, tracker.apiRequests)

            val sunsetPhotos = service.search("sunset")
            assertEquals(EXPECTED_SUNSET_COUNT, sunsetPhotos.size)
            assertTrue(sunsetPhotos.any { it.id == "5002001" })
            assertTrue(sunsetPhotos.none { it.id == FlickrFixtures.PRIMARY_AIRPLANE_PHOTO_ID })
            assertEquals(2, tracker.apiRequests)

            val recentPhotos = service.getRecent()
            assertEquals(FlickrFixtures.defaultCatalog().size, recentPhotos.size)
            assertEquals(EXPECTED_THREE_REQUESTS, tracker.apiRequests)

            val blankResults = service.search("   ")
            assertTrue(blankResults.isEmpty())
            assertEquals(EXPECTED_THREE_REQUESTS, tracker.apiRequests)
        } finally {
            service.close()
        }
    }

    @Test
    fun offlineSearchCachesLastQueryResultUnlessForceRefreshOrDifferentQuery() = runTest {
        val tracker = FlickrRequestTracker()
        val service = FlickrPhotoSearchService.offline(tracker = tracker)
        try {
            val query = SearchQuery("sunset")
            val first = service.search(query)
            val second = service.search(query)
            assertEquals(first, second)
            assertEquals(1, tracker.apiRequests)

            val forced = service.search(query, forceRefresh = true)
            assertEquals(first, forced)
            assertEquals(2, tracker.apiRequests)

            // Changing requireSafeOverQuality creates an unequal Query and triggers a new request.
            val safeQuery = query.requireSafeOverQuality()
            val safeResult = service.search(safeQuery)
            assertEquals(first, safeResult)
            assertEquals(EXPECTED_THREE_REQUESTS, tracker.apiRequests)

            service.clearCache()
            service.search(safeQuery)
            assertEquals(EXPECTED_FOUR_REQUESTS, tracker.apiRequests)
        } finally {
            service.close()
        }
    }

    @Test
    fun offlineSearchApiErrorQueryThrowsHttp500AndClearsCachedLastResult() = runTest {
        val tracker = FlickrRequestTracker()
        val service = FlickrPhotoSearchService.offline(tracker = tracker)
        try {
            service.search("sunset")
            assertEquals(1, tracker.apiRequests)

            val error =
                assertFailsWith<FlickrApiException> {
                    service.search(FlickrFixtures.SIMULATED_API_ERROR_QUERY)
                }
            assertEquals(HttpStatusCode.InternalServerError.value, error.httpStatusCode)
            assertEquals(1, tracker.failedRequests)

            // Previous cached query ("sunset") was cleared on failure, so searching it again hits
            // API.
            service.search("sunset")
            assertEquals(EXPECTED_THREE_REQUESTS, tracker.apiRequests)
        } finally {
            service.close()
        }
    }

    @Test
    fun offlineMockEngineServesPngTiersAndReturnsHttp500ForErrorPhoto() = runTest {
        val tracker = FlickrRequestTracker()
        val client = HttpClientProvider.offlineClient(tracker = tracker)
        try {
            val primary = FlickrFixtures.PRIMARY_PHOTO

            val thumbResp = client.get(primary.thumbnailUrl)
            assertEquals(HttpStatusCode.OK, thumbResp.status)
            assertEquals(ContentType.Image.PNG, thumbResp.contentType())
            val thumbBytes = thumbResp.readRawBytes()
            assertPngDimensions(thumbBytes, EXPECTED_S_DIM_PX, EXPECTED_S_DIM_PX)

            val mediumResp = client.get(primary.mediumUrl)
            assertEquals(HttpStatusCode.OK, mediumResp.status)
            val mediumBytes = mediumResp.readRawBytes()
            assertPngDimensions(mediumBytes, EXPECTED_N_DIM_PX, EXPECTED_N_DIM_PX)

            val fullResp = client.get(primary.fullUrl)
            assertEquals(HttpStatusCode.OK, fullResp.status)
            val fullBytes = fullResp.readRawBytes()
            assertPngDimensions(fullBytes, EXPECTED_B_DIM_PX, EXPECTED_B_DIM_PX)

            val errResp = client.get(FlickrFixtures.ERROR_PHOTO.fullUrl)
            assertEquals(HttpStatusCode.InternalServerError, errResp.status)

            assertEquals(EXPECTED_FOUR_REQUESTS, tracker.totalRequests)
            assertEquals(EXPECTED_FOUR_REQUESTS, tracker.imageRequests)
            assertEquals(1, tracker.thumbnailRequests)
            assertEquals(2, tracker.fullResRequests)
            assertEquals(1, tracker.failedRequests)
            assertFalse(tracker.records.last().succeeded)
        } finally {
            client.close()
        }
    }

    @Test
    fun liveSearchRecordsFailedOutcomeWhenHttp200ReturnsStatFailOrMalformedJson() = runTest {
        val engine = createStatFailThenMalformedThenOkEngine()
        val tracker = FlickrRequestTracker()
        val service =
            FlickrPhotoSearchService.live(
                httpClient = HttpClient(engine),
                ownsHttpClient = true,
                tracker = tracker,
            )
        try {
            val statFailErr = assertFailsWith<FlickrApiException> { service.search("sunset") }
            assertEquals(EXPECTED_STAT_FAIL_CODE, statFailErr.apiErrorCode)
            assertFailedRecord(
                tracker = tracker,
                expectedCount = 1,
                expectedKind = FlickrRequestKind.API_SEARCH,
            )

            // Failed stat=fail response must clear cache so retry hits network again; malformed
            // HTTP 200 recent response also records failure with HTTP 200 status.
            assertFailsWith<FlickrApiException> { service.getRecent() }
            assertFailedRecord(
                tracker = tracker,
                expectedCount = 2,
                expectedKind = FlickrRequestKind.API_RECENT,
            )

            val recovered = service.search("sunset")
            assertEquals(listOf(FlickrFixtures.PRIMARY_PHOTO), recovered)
            assertEquals(EXPECTED_THREE_REQUESTS, tracker.totalRequests)
            assertEquals(EXPECTED_THREE_REQUESTS, tracker.apiRequests)
            assertEquals(2, tracker.failedRequests)
            assertTrue(tracker.records.last().succeeded)
        } finally {
            service.close()
            engine.close()
        }
    }

    private fun createStatFailThenMalformedThenOkEngine(): MockEngine {
        var callCount = 0
        return MockEngine {
            callCount++
            when (callCount) {
                1 ->
                    respond(
                        content =
                            """jsonFlickrApi({"stat":"fail","code":100,"message":"Bad key"})""",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                2 ->
                    respond(
                        content = "{malformed-json",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                else ->
                    respond(
                        content =
                            FlickrFixtures.toJsonFlickrApiResponse(
                                listOf(FlickrFixtures.PRIMARY_PHOTO)
                            ),
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
            }
        }
    }

    private fun assertFailedRecord(
        tracker: FlickrRequestTracker,
        expectedCount: Int,
        expectedKind: FlickrRequestKind,
    ) {
        assertEquals(expectedCount, tracker.totalRequests)
        assertEquals(expectedCount, tracker.apiRequests)
        assertEquals(expectedCount, tracker.failedRequests)
        assertEquals(HttpStatusCode.OK.value, tracker.records.last().statusCode)
        assertEquals(expectedKind, tracker.records.last().kind)
        assertFalse(tracker.records.last().succeeded)
    }

    @Test
    fun liveSearchDoesNotDoubleCountHttpErrorAndDeduplicatesPhotos() = runTest {
        var callCount = 0
        val dupPhoto = FlickrFixtures.PRIMARY_PHOTO.copy(title = "Duplicate Title")
        val duplicatePayload =
            FlickrFixtures.toJsonFlickrApiResponse(
                listOf(FlickrFixtures.PRIMARY_PHOTO, dupPhoto, FlickrFixtures.ERROR_PHOTO)
            )
        val engine = MockEngine {
            callCount++
            when (callCount) {
                1 ->
                    respond(
                        content = "Server Error",
                        status = HttpStatusCode.InternalServerError,
                        headers = headersOf(HttpHeaders.ContentType, "text/plain"),
                    )
                2 -> error("Simulated network outage")
                else ->
                    respond(
                        content = duplicatePayload,
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
            }
        }
        val tracker = FlickrRequestTracker()
        val service =
            FlickrPhotoSearchService.live(
                httpClient = HttpClient(engine),
                ownsHttpClient = true,
                tracker = tracker,
            )
        try {
            val httpErr = assertFailsWith<FlickrApiException> { service.search("airplane") }
            assertEquals(HttpStatusCode.InternalServerError.value, httpErr.httpStatusCode)
            assertEquals(1, tracker.totalRequests)
            assertEquals(1, tracker.failedRequests)
            assertEquals(
                HttpStatusCode.InternalServerError.value,
                tracker.records.single().statusCode,
            )

            assertFailsWith<FlickrApiException> { service.search("airplane") }
            assertEquals(2, tracker.totalRequests)
            assertEquals(2, tracker.failedRequests)
            assertEquals(0, tracker.records.last().statusCode)

            val results = service.search("airplane")
            assertEquals(listOf(FlickrFixtures.PRIMARY_PHOTO, FlickrFixtures.ERROR_PHOTO), results)
            assertEquals(EXPECTED_THREE_REQUESTS, tracker.totalRequests)
            assertEquals(2, tracker.failedRequests)
        } finally {
            service.close()
            engine.close()
        }
    }

    private fun assertPngDimensions(bytes: ByteArray, expectedWidth: Int, expectedHeight: Int) {
        assertTrue(bytes.size >= PNG_IHDR_MIN_BYTES)
        for (i in PNG_SIGNATURE.indices) {
            assertEquals(PNG_SIGNATURE[i], bytes[i], "PNG signature mismatch at index $i")
        }
        val ihdrTag = bytes.copyOfRange(PNG_IHDR_TAG_START, PNG_IHDR_TAG_END).decodeToString()
        assertEquals("IHDR", ihdrTag)
        val width = readIntBe(bytes, PNG_WIDTH_OFFSET)
        val height = readIntBe(bytes, PNG_HEIGHT_OFFSET)
        assertEquals(expectedWidth, width)
        assertEquals(expectedHeight, height)
    }

    private fun readIntBe(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and BYTE_MASK) shl SHIFT_24) or
            ((bytes[offset + 1].toInt() and BYTE_MASK) shl SHIFT_16) or
            ((bytes[offset + 2].toInt() and BYTE_MASK) shl SHIFT_8) or
            (bytes[offset + INT_LAST_BYTE_OFFSET].toInt() and BYTE_MASK)

    private object HttpClientProvider {
        fun offlineClient(tracker: FlickrRequestTracker) =
            io.ktor.client.HttpClient(createOfflineFlickrMockEngine(tracker = tracker))
    }

    private companion object {
        private val PNG_SIGNATURE =
            byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        private const val PNG_IHDR_MIN_BYTES = 24
        private const val PNG_IHDR_TAG_START = 12
        private const val PNG_IHDR_TAG_END = 16
        private const val PNG_WIDTH_OFFSET = 16
        private const val PNG_HEIGHT_OFFSET = 20
        private const val BYTE_MASK = 0xFF
        private const val SHIFT_8 = 8
        private const val SHIFT_16 = 16
        private const val SHIFT_24 = 24
        private const val INT_LAST_BYTE_OFFSET = 3
        private const val EXPECTED_AIRPLANE_COUNT = 18
        private const val EXPECTED_SUNSET_COUNT = 6
        private const val EXPECTED_THREE_REQUESTS = 3
        private const val EXPECTED_FOUR_REQUESTS = 4
        private const val EXPECTED_S_DIM_PX = 24
        private const val EXPECTED_N_DIM_PX = 80
        private const val EXPECTED_B_DIM_PX = 128
        private const val EXPECTED_STAT_FAIL_CODE = 100
    }
}
