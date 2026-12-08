package com.bumptech.glide.samples.kmpflickr.api

import com.bumptech.glide.core.request.target.CoreTarget
import com.bumptech.glide.core.util.CoreLruCache
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class FlickrApiTest {
    private val samplePhoto =
        FlickrPhoto(
            id = "5001001",
            owner = "glide-aviation",
            title = "Airplane Over Pacific Coast",
            server = "65535",
            farm = "66",
            secret = "a1b2c3",
        )

    @BeforeTest
    fun resetApiUrlCacheBefore() {
        FlickrApi.clearUrlCache()
        FlickrApi.resetApiKeyForTest()
    }

    @AfterTest
    fun resetApiUrlCacheAfter() {
        FlickrApi.clearUrlCache()
        FlickrApi.resetApiKeyForTest()
    }

    @Test
    fun searchAndRecentUrlsIncludeExpectedMethodParamsSafeFlagAndUtf8Encoding() {
        FlickrApi.setApiKey("test-api-key")
        val plainSearch = FlickrApi.getSearchUrl("airplane", requireSafeOverQuality = false)
        assertEquals(
            "https://api.flickr.com/services/rest/?method=flickr.photos.search" +
                "&format=json&api_key=test-api-key" +
                "&text=airplane&per_page=${FlickrApi.MAX_ITEMS_PER_PAGE}",
            plainSearch,
        )
        assertFalse(plainSearch.contains("is_commons=1"))

        val safeSearch =
            FlickrApi.getSearchUrl("vintage plane & café", requireSafeOverQuality = true)
        assertTrue(safeSearch.contains("&text=vintage%20plane%20%26%20caf%C3%A9"))
        assertTrue(safeSearch.endsWith("&per_page=${FlickrApi.MAX_ITEMS_PER_PAGE}&is_commons=1"))

        FlickrApi.setApiKey("sample key&1")
        assertEquals(
            "https://api.flickr.com/services/rest/?method=flickr.photos.getRecent" +
                "&format=json&api_key=sample%20key%261" +
                "&per_page=${FlickrApi.MAX_ITEMS_PER_PAGE}",
            FlickrApi.getRecentUrl(),
        )

        FlickrApi.setApiKey("")
        assertEquals(
            "https://api.flickr.com/services/rest/?method=flickr.photos.getRecent" +
                "&format=json&api_key=&per_page=${FlickrApi.MAX_ITEMS_PER_PAGE}",
            FlickrApi.getRecentUrl(),
        )
    }

    @Test
    fun apiKeyExternalizedWithEmptyDefaultAndConfigureDoesNotOverrideExplicitKey() {
        assertNotNull(FlickrBuildConfig.FLICKR_API_KEY)
        assertEquals(FlickrBuildConfig.FLICKR_API_KEY, FlickrApi.getApiKey())

        FlickrApi.configureApiKey("   ")
        FlickrApi.configureApiKey(null)
        assertEquals(FlickrBuildConfig.FLICKR_API_KEY, FlickrApi.getApiKey())

        FlickrApi.configureApiKey("  configured-build-key  ")
        assertEquals("configured-build-key", FlickrApi.getApiKey())

        FlickrApi.setApiKey("  explicit-key  ")
        assertEquals("explicit-key", FlickrApi.getApiKey())

        FlickrApi.configureApiKey("ignored-after-explicit")
        assertEquals("explicit-key", FlickrApi.getApiKey())

        FlickrApi.resetApiKeyForTest()
        assertEquals(FlickrBuildConfig.FLICKR_API_KEY, FlickrApi.getApiKey())
    }

    @Test
    fun allConstructedApiAndPhotoUrlsRequireHttps() {
        FlickrApi.setApiKey("https-check")
        assertTrue(FlickrApi.getRecentUrl().startsWith("https://"))
        assertTrue(FlickrApi.getSearchUrl("airplane", true).startsWith("https://"))
        assertTrue(FlickrApi.getCacheableUrl(samplePhoto).startsWith("https://"))
        assertTrue(FlickrApi.getCacheableUrl(samplePhoto.copy(farm = "0")).startsWith("https://"))
        assertTrue(samplePhoto.thumbnailUrl.startsWith("https://"))
        assertTrue(samplePhoto.mediumUrl.startsWith("https://"))
        assertTrue(samplePhoto.fullUrl.startsWith("https://"))
        for (altUrl in samplePhoto.alternateUrls(EDGE_75, EDGE_75)) {
            assertTrue(altUrl.startsWith("https://"))
        }
    }

    @Test
    fun queryModelsPreserveEqualitySafeOverQualityAndUrls() {
        val base = SearchQuery("airplane")
        assertFalse(base.isSafeOverQualityRequired)
        assertEquals("airplane", base.description)
        assertEquals(FlickrApi.getSearchUrl("airplane", false), base.url)

        val safe = base.requireSafeOverQuality()
        assertTrue(safe.isSafeOverQualityRequired)
        assertSame(safe, safe.requireSafeOverQuality())
        assertEquals(FlickrApi.getSearchUrl("airplane", true), safe.url)
        assertNotEquals(base, safe)
        assertEquals(SearchQuery("airplane", isSafeOverQualityRequired = true), safe)

        assertSame(RecentQuery, RecentQuery.get())
        assertEquals("Recent", RecentQuery.description)
        assertEquals(FlickrApi.getRecentUrl(), RecentQuery.url)
    }

    @Test
    fun getSizeKeyRespectsAllEdgeThresholdsAndMapsSizeOriginalToB() {
        assertEquals(Int.MIN_VALUE, CoreTarget.SIZE_ORIGINAL)

        assertEquals("s", FlickrApi.getSizeKey(EDGE_75, EDGE_75))
        assertEquals("s", FlickrApi.getSizeKey(EDGE_50, EDGE_75))
        assertEquals("t", FlickrApi.getSizeKey(EDGE_76, EDGE_75))
        assertEquals("t", FlickrApi.getSizeKey(EDGE_100, EDGE_100))
        assertEquals("q", FlickrApi.getSizeKey(EDGE_101, EDGE_100))
        assertEquals("q", FlickrApi.getSizeKey(EDGE_150, EDGE_150))
        assertEquals("m", FlickrApi.getSizeKey(EDGE_151, EDGE_100))
        assertEquals("m", FlickrApi.getSizeKey(EDGE_240, EDGE_240))
        assertEquals("n", FlickrApi.getSizeKey(EDGE_241, EDGE_240))
        assertEquals("n", FlickrApi.getSizeKey(EDGE_320, EDGE_320))
        assertEquals("z", FlickrApi.getSizeKey(EDGE_321, EDGE_320))
        assertEquals("z", FlickrApi.getSizeKey(EDGE_640, EDGE_640))
        assertEquals("b", FlickrApi.getSizeKey(EDGE_641, EDGE_640))
        assertEquals("b", FlickrApi.getSizeKey(EDGE_1024, EDGE_1024))
        assertEquals("b", FlickrApi.getSizeKey(EDGE_2048, EDGE_2048))

        // Unbounded / SIZE_ORIGINAL (Int.MIN_VALUE) must select "b" (1024px), never "s" (75px).
        assertEquals("b", FlickrApi.getSizeKey(CoreTarget.SIZE_ORIGINAL, CoreTarget.SIZE_ORIGINAL))
        assertEquals("b", FlickrApi.getSizeKey(CoreTarget.SIZE_ORIGINAL, EDGE_75))
        assertEquals("b", FlickrApi.getSizeKey(EDGE_75, CoreTarget.SIZE_ORIGINAL))
        assertEquals("b", FlickrApi.getSizeKey(0, 0))
        assertEquals("b", FlickrApi.getSizeKey(-1, -1))
    }

    @Test
    fun photoUrlsAndAlternateUrlsBuildExpectedTiersAndFarmFallback() {
        assertEquals(
            "https://farm66.staticflickr.com/65535/5001001_a1b2c3_",
            samplePhoto.partialUrl,
        )
        assertEquals(
            "https://farm66.staticflickr.com/65535/5001001_a1b2c3_s.jpg",
            samplePhoto.thumbnailUrl,
        )
        assertEquals(
            "https://farm66.staticflickr.com/65535/5001001_a1b2c3_n.jpg",
            samplePhoto.mediumUrl,
        )
        assertEquals(
            "https://farm66.staticflickr.com/65535/5001001_a1b2c3_b.jpg",
            samplePhoto.fullUrl,
        )
        assertEquals(
            samplePhoto.fullUrl,
            samplePhoto.urlForSize(CoreTarget.SIZE_ORIGINAL, CoreTarget.SIZE_ORIGINAL),
        )

        val liveFarmZero = samplePhoto.copy(farm = "0")
        assertEquals(
            "https://live.staticflickr.com/65535/5001001_a1b2c3_m.jpg",
            liveFarmZero.urlForSizeKey("m"),
        )
        val liveFarmBlank = samplePhoto.copy(farm = " ")
        assertEquals(
            "https://live.staticflickr.com/65535/5001001_a1b2c3_b.jpg",
            liveFarmBlank.fullUrl,
        )

        assertEquals(
            listOf("t", "q", "m", "n", "z", "b"),
            FlickrApi.getLargerSizeKeys(EDGE_75, EDGE_75),
        )
        assertEquals(listOf("n", "z", "b"), FlickrApi.getLargerSizeKeys(EDGE_240, EDGE_240))
        assertEquals(emptyList(), FlickrApi.getLargerSizeKeys(EDGE_1024, EDGE_1024))
        assertEquals(
            emptyList(),
            FlickrApi.getLargerSizeKeys(CoreTarget.SIZE_ORIGINAL, CoreTarget.SIZE_ORIGINAL),
        )

        val expectedAlternates =
            listOf("n", "z", "b").map { sizeKey -> samplePhoto.urlForSizeKey(sizeKey) }
        assertEquals(expectedAlternates, samplePhoto.alternateUrls(EDGE_240, EDGE_240))
    }

    @Test
    fun flickrApiUrlCacheStoresAndClearsEntries() {
        assertEquals(0L, FlickrApi.cachedUrlCount)

        val first = FlickrApi.getPhotoUrl(samplePhoto, "s")
        val second = FlickrApi.getPhotoUrl(samplePhoto, "b")
        assertEquals(2L, FlickrApi.cachedUrlCount)

        // Repeated lookups hit existing entries rather than inflating cache count.
        assertEquals(first, FlickrApi.getPhotoUrl(samplePhoto, "s"))
        assertEquals(second, FlickrApi.getPhotoUrl(samplePhoto, "b"))
        assertEquals(2L, FlickrApi.cachedUrlCount)

        FlickrApi.clearUrlCache()
        assertEquals(0L, FlickrApi.cachedUrlCount)
    }

    @Test
    fun coreLruCacheEvictsLeastRecentlyUsedAndHonorsGetRecencyAndClearMemory() {
        val evicted = mutableListOf<Pair<UrlCacheKey, String?>>()
        val cache =
            object : CoreLruCache<UrlCacheKey, String>(LRU_MAX_CAPACITY) {
                override fun onItemEvicted(key: UrlCacheKey, item: String?) {
                    evicted.add(key to item)
                }
            }
        val keyA = UrlCacheKey(samplePhoto, "s")
        val keyB = UrlCacheKey(samplePhoto, "m")
        val keyC = UrlCacheKey(samplePhoto, "b")

        cache.put(keyA, "url-s")
        cache.put(keyB, "url-m")
        assertEquals(2L, cache.currentSize)

        // Touch keyA so keyB becomes least-recently used.
        assertEquals("url-s", cache.get(keyA))

        cache.put(keyC, "url-b")
        assertEquals(2L, cache.currentSize)
        assertTrue(cache.contains(keyA))
        assertFalse(cache.contains(keyB))
        assertTrue(cache.contains(keyC))
        assertNull(cache.get(keyB))
        assertEquals(listOf<Pair<UrlCacheKey, String?>>(keyB to "url-m"), evicted)

        cache.clearMemory()
        assertEquals(0L, cache.currentSize)
        assertFalse(cache.contains(keyA))
        assertFalse(cache.contains(keyC))
    }

    private companion object {
        private const val EDGE_50 = 50
        private const val EDGE_75 = 75
        private const val EDGE_76 = 76
        private const val EDGE_100 = 100
        private const val EDGE_101 = 101
        private const val EDGE_150 = 150
        private const val EDGE_151 = 151
        private const val EDGE_240 = 240
        private const val EDGE_241 = 241
        private const val EDGE_320 = 320
        private const val EDGE_321 = 321
        private const val EDGE_640 = 640
        private const val EDGE_641 = 641
        private const val EDGE_1024 = 1024
        private const val EDGE_2048 = 2048
        private const val LRU_MAX_CAPACITY = 2L
    }
}
