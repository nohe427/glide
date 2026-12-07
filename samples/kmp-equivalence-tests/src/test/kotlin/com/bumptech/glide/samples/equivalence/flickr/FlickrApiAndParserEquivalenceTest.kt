package com.bumptech.glide.samples.equivalence.flickr

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.model.CoreGlideUrl
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.request.target.CoreTarget
import com.bumptech.glide.load.Options
import com.bumptech.glide.load.model.GlideUrl
import com.bumptech.glide.load.model.ModelLoader
import com.bumptech.glide.load.model.ModelLoaderFactory
import com.bumptech.glide.load.model.ModelLoaderRegistry
import com.bumptech.glide.load.model.MultiModelLoaderFactory
import com.bumptech.glide.request.target.Target
import com.bumptech.glide.samples.flickr.FlickrModelLoader as LegacyFlickrModelLoader
import com.bumptech.glide.samples.flickr.api.Api as LegacyApi
import com.bumptech.glide.samples.flickr.api.Photo as LegacyPhoto
import com.bumptech.glide.samples.flickr.api.RecentQuery as LegacyRecentQuery
import com.bumptech.glide.samples.flickr.api.SearchQuery as LegacySearchQuery
import com.bumptech.glide.samples.kmpflickr.api.FlickrApi as KmpFlickrApi
import com.bumptech.glide.samples.kmpflickr.api.FlickrApiException
import com.bumptech.glide.samples.kmpflickr.api.FlickrFixtures
import com.bumptech.glide.samples.kmpflickr.api.FlickrModelLoader as KmpFlickrModelLoader
import com.bumptech.glide.samples.kmpflickr.api.PhotoJsonStringParser as KmpPhotoJsonStringParser
import com.bumptech.glide.samples.kmpflickr.api.RecentQuery as KmpRecentQuery
import com.bumptech.glide.samples.kmpflickr.api.SearchQuery as KmpSearchQuery
import com.bumptech.glide.util.pool.FactoryPools
import java.io.ByteArrayInputStream
import java.io.InputStream
import kotlin.reflect.KClass
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import okio.BufferedSource
import org.json.JSONException
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Side-by-side Robolectric equivalence tests comparing legacy `:samples:flickr` JSON parsing, query
 * URLs, size-bucket selection, and `FlickrModelLoader` against `:samples:kmp-flickr:shared`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FlickrApiAndParserEquivalenceTest {
    private val kmpParser = KmpPhotoJsonStringParser()

    @BeforeTest
    fun resetApiCachesBefore() {
        KmpFlickrApi.clearUrlCache()
    }

    @AfterTest
    fun resetApiCachesAfter() {
        KmpFlickrApi.clearUrlCache()
    }

    @Test
    fun jsonParserProducesIdenticalPhotoModelsOnStandardFlickrCatalogPayload() {
        val payload = FlickrFixtures.toJsonFlickrApiResponse(FlickrFixtures.defaultPhotos())

        val legacyPhotos = LegacyFlickrBridge.parsePhotos(payload)
        val kmpPhotos = kmpParser.parse(payload)

        assertEquals(legacyPhotos.size, kmpPhotos.size)
        assertEquals(FlickrFixtures.defaultPhotos().size, legacyPhotos.size)
        for (index in legacyPhotos.indices) {
            LegacyFlickrBridge.assertPhotoParity(legacyPhotos[index], kmpPhotos[index])
        }
    }

    @Test
    fun jsonParserMatchesOnEscapedStringsMissingTitleAndNumericFields() {
        val response =
            """jsonFlickrApi({"photos":{"page":1,"photo":[""" +
                """{"id":"101","owner":"u1","secret":"s1","server":"10","farm":1,""" +
                """"title":"Line1\n\"Q\" \\ Caf\u00e9"},""" +
                """{"id":102,"owner":"u2","secret":"s2","server":11,"farm":"0"}""" +
                """]},"stat":"ok"})"""

        val legacyPhotos = LegacyFlickrBridge.parsePhotos(response)
        val kmpPhotos = kmpParser.parse(response)

        assertEquals(2, legacyPhotos.size)
        assertEquals(2, kmpPhotos.size)
        for (index in legacyPhotos.indices) {
            LegacyFlickrBridge.assertPhotoParity(legacyPhotos[index], kmpPhotos[index])
        }
        assertEquals("", legacyPhotos[1].title)
        assertEquals("", kmpPhotos[1].title)
    }

    @Test
    fun jsonParserDocumentsKnownEdgeCaseImprovementsInKmpOverLegacyOrgJson() {
        // 1. Android org.json optString("title", "") coerces JSON null to literal "null"; KMP
        // normalizes null to "".
        val nullTitlePayload =
            """jsonFlickrApi({"photos":{"photo":[{"id":"103","owner":"u3","secret":"s3","server":"12","farm":"3","title":null}]},"stat":"ok"})"""
        val legacyNullTitle = LegacyFlickrBridge.parsePhotos(nullTitlePayload).single()
        val kmpNullTitle = kmpParser.parse(nullTitlePayload).single()
        assertEquals("null", legacyNullTitle.title)
        assertEquals("", kmpNullTitle.title)

        // 2. Trailing semicolon JSONP accidentally parses in legacy because Android org.json
        // JSONTokener ignores trailing ')' after '}', while raw JSON (without jsonFlickrApi(...))
        // fails legacy substring(14, length - 1) and parses cleanly in KMP.
        val semicolonJsonp =
            """jsonFlickrApi({"photos":{"photo":[{"id":"1","owner":"o","secret":"s","server":"2","farm":5,"title":"T"}]},"stat":"ok"});"""
        assertEquals("1", LegacyFlickrBridge.parsePhotos(semicolonJsonp).single().id)
        assertEquals("1", kmpParser.parse(semicolonJsonp).single().id)

        val rawJson =
            """{"photos":{"photo":[{"id":"2","owner":"o","secret":"s","server":"2","farm":5,"title":"T"}]},"stat":"ok"}"""
        assertFailsWith<JSONException> { LegacyFlickrBridge.parsePhotos(rawJson) }
        assertEquals("2", kmpParser.parse(rawJson).single().id)

        // 3. Flickr stat=fail returns structured FlickrApiException in KMP vs generic JSONException
        // in legacy.
        val statFail = """jsonFlickrApi({"stat":"fail","code":100,"message":"Invalid API Key"})"""
        assertFailsWith<JSONException> { LegacyFlickrBridge.parsePhotos(statFail) }
        val apiErr = assertFailsWith<FlickrApiException> { kmpParser.parse(statFail) }
        assertEquals(EXPECTED_FAIL_CODE, apiErr.apiErrorCode)
        assertEquals("Invalid API Key", apiErr.message)

        // 4. Completely empty/malformed payloads fail in both implementations.
        assertFailsWith<StringIndexOutOfBoundsException> { LegacyFlickrBridge.parsePhotos("") }
        assertFailsWith<FlickrApiException> { kmpParser.parse("") }
    }

    @Test
    fun sizeBucketSelectionAndAlternateUrlsMatchAcrossAllPositiveThresholds() {
        val kmpPhoto = FlickrFixtures.PRIMARY_PHOTO
        val legacyPhoto = LegacyFlickrBridge.toLegacyPhoto(kmpPhoto)

        for ((width, height) in BUCKET_TEST_DIMENSIONS) {
            val legacyUrl = LegacyApi.getPhotoURL(legacyPhoto, width, height)
            val kmpUrl = KmpFlickrApi.getPhotoUrl(kmpPhoto, width, height)
            assertEquals(
                legacyUrl.replaceFirst("http://", "https://"),
                kmpUrl,
                "Primary photo URL mismatch for ${width}x$height",
            )

            val legacyAlternates =
                LegacyApi.getAlternateUrls(legacyPhoto, width, height).map {
                    it.replaceFirst("http://", "https://")
                }
            val kmpAlternates = KmpFlickrApi.getAlternateUrls(kmpPhoto, width, height)
            assertEquals(
                legacyAlternates,
                kmpAlternates,
                "Alternate URLs mismatch for ${width}x$height",
            )
        }
    }

    @Test
    fun modelLoadersEmitMatchingPrimaryAndAlternateKeysForPositiveDimensions() {
        val kmpPhoto = FlickrFixtures.PRIMARY_PHOTO
        val legacyPhoto = LegacyFlickrBridge.toLegacyPhoto(kmpPhoto)

        val legacyLoader = createLegacyModelLoader()
        val kmpLoader = createKmpModelLoader()

        assertTrue(legacyLoader.handles(legacyPhoto))
        assertTrue(kmpLoader.handles(kmpPhoto))

        for ((width, height) in
            listOf(75 to 75, 240 to 120, 320 to 320, 640 to 640, 1024 to 1024)) {
            val legacyLoadData =
                assertNotNull(legacyLoader.buildLoadData(legacyPhoto, width, height, Options()))
            val kmpLoadData =
                assertNotNull(kmpLoader.buildLoadData(kmpPhoto, width, height, CoreOptions()))

            val legacyPrimary =
                (legacyLoadData.sourceKey as GlideUrl)
                    .toStringUrl()
                    .replaceFirst("http://", "https://")
            val kmpPrimary = (kmpLoadData.sourceKey as CoreGlideUrl).toStringUrl()
            assertEquals(
                legacyPrimary,
                kmpPrimary,
                "LoadData sourceKey mismatch at ${width}x$height",
            )

            val legacyAlts =
                legacyLoadData.alternateKeys.map {
                    (it as GlideUrl).toStringUrl().replaceFirst("http://", "https://")
                }
            val kmpAlts = kmpLoadData.alternateKeys.map { (it as CoreGlideUrl).toStringUrl() }
            assertEquals(legacyAlts, kmpAlts, "LoadData alternateKeys mismatch at ${width}x$height")
        }
    }

    @Test
    fun sizeOriginalAndZeroFarmDocumentLegacyBugFixAndHttpsModernizationInKmp() {
        val kmpPhoto = FlickrFixtures.PRIMARY_PHOTO
        val legacyPhoto = LegacyFlickrBridge.toLegacyPhoto(kmpPhoto)

        // Legacy Api.getSizeKey compares Target.SIZE_ORIGINAL (Int.MIN_VALUE) <= 75 and wrongly
        // picks "s" (75px) + 6 larger alternates, whereas KMP fixes SIZE_ORIGINAL -> "b" (1024px)
        // with no larger alternates.
        assertEquals(Target.SIZE_ORIGINAL, CoreTarget.SIZE_ORIGINAL)
        assertEquals(
            "http://farm66.staticflickr.com/65535/5001001_a1b2c3_s.jpg",
            LegacyApi.getPhotoURL(legacyPhoto, Target.SIZE_ORIGINAL, Target.SIZE_ORIGINAL),
        )
        val legacyOriginalAlternates =
            LegacyApi.getAlternateUrls(legacyPhoto, Target.SIZE_ORIGINAL, Target.SIZE_ORIGINAL)
        assertEquals(6, legacyOriginalAlternates.size)
        assertEquals(
            "https://farm66.staticflickr.com/65535/5001001_a1b2c3_b.jpg",
            KmpFlickrApi.getPhotoUrl(kmpPhoto, CoreTarget.SIZE_ORIGINAL, CoreTarget.SIZE_ORIGINAL),
        )
        assertTrue(
            KmpFlickrApi.getAlternateUrls(
                    kmpPhoto,
                    CoreTarget.SIZE_ORIGINAL,
                    CoreTarget.SIZE_ORIGINAL,
                )
                .isEmpty()
        )

        // Legacy uses http://farm0.staticflickr.com/... for farm="0"; KMP uses
        // https://live.staticflickr.com/... matching Flickr's modern static CDN.
        val zeroFarmKmp = kmpPhoto.copy(farm = "0")
        val zeroFarmLegacy = LegacyFlickrBridge.toLegacyPhoto(zeroFarmKmp)
        assertEquals(
            "http://farm0.staticflickr.com/65535/5001001_a1b2c3_",
            LegacyFlickrBridge.getCacheableUrl(zeroFarmLegacy),
        )
        assertEquals(
            "https://live.staticflickr.com/65535/5001001_a1b2c3_",
            KmpFlickrApi.getCacheableUrl(zeroFarmKmp),
        )
    }

    @Test
    fun searchAndRecentQueriesMatchSemanticsWithUrlEncodingAndParamOrderDifferences() {
        val legacySafe = LegacySearchQuery("airplane").requireSafeOverQuality()
        val kmpSafe = KmpSearchQuery("airplane").requireSafeOverQuality()
        assertEquals(legacySafe.description, kmpSafe.description)
        assertEquals(legacySafe.url, kmpSafe.url)

        val legacyUnsafe = LegacySearchQuery("airplane")
        val kmpUnsafe = KmpSearchQuery("airplane")
        assertEquals(legacyUnsafe.url, kmpUnsafe.url)

        // KMP percent-encodes spaces/ampersands/UTF-8 while legacy concatenates raw text.
        val legacyEncodedCheck = LegacyFlickrBridge.getSearchUrl("a & b", false)
        val kmpEncodedCheck = KmpFlickrApi.getSearchUrl("a & b", requireSafeOverQuality = false)
        assertNotEquals(legacyEncodedCheck, kmpEncodedCheck)
        assertTrue(kmpEncodedCheck.contains("&text=a%20%26%20b"))

        // Legacy getRecentUrl embeds &per_page=300 inside method=%s; KMP places &per_page=300
        // after &format=json&api_key=...
        val legacyRecent = LegacyRecentQuery.get()
        val kmpRecent = KmpRecentQuery.get()
        assertEquals(legacyRecent.description, kmpRecent.description)
        assertTrue(legacyRecent.url.contains("method=flickr.photos.getRecent"))
        assertTrue(kmpRecent.url.contains("method=flickr.photos.getRecent"))
        assertTrue(legacyRecent.url.contains("per_page=300"))
        assertTrue(kmpRecent.url.contains("per_page=300"))
        assertTrue(legacyRecent.url.contains("api_key=${KmpFlickrApi.API_KEY}"))
        assertTrue(kmpRecent.url.contains("api_key=${KmpFlickrApi.API_KEY}"))
    }

    private fun createLegacyModelLoader(): LegacyFlickrModelLoader {
        val registry = ModelLoaderRegistry(FactoryPools.threadSafeList<Throwable>())
        registry.append(
            GlideUrl::class.java,
            InputStream::class.java,
            object : ModelLoaderFactory<GlideUrl, InputStream> {
                override fun build(
                    multiFactory: MultiModelLoaderFactory
                ): ModelLoader<GlideUrl, InputStream> =
                    object : ModelLoader<GlideUrl, InputStream> {
                        override fun buildLoadData(
                            model: GlideUrl,
                            width: Int,
                            height: Int,
                            options: Options,
                        ): ModelLoader.LoadData<InputStream> =
                            ModelLoader.LoadData(model, DummyInputStreamFetcher())

                        override fun handles(model: GlideUrl): Boolean = true
                    }

                override fun teardown() = Unit
            },
        )
        registry.append(
            LegacyPhoto::class.java,
            InputStream::class.java,
            LegacyFlickrModelLoader.Factory(),
        )
        return registry
            .getModelLoaders(LegacyFlickrBridge.toLegacyPhoto(FlickrFixtures.PRIMARY_PHOTO))
            .filterIsInstance<LegacyFlickrModelLoader>()
            .single()
    }

    private fun createKmpModelLoader(): KmpFlickrModelLoader {
        val multiFactory = CoreMultiModelLoaderFactory()
        multiFactory.append(
            CoreGlideUrl::class,
            BufferedSource::class,
            object : CoreModelLoaderFactory<CoreGlideUrl, BufferedSource> {
                override fun build(
                    multiFactory: CoreMultiModelLoaderFactory
                ): CoreModelLoader<CoreGlideUrl, BufferedSource> =
                    object : CoreModelLoader<CoreGlideUrl, BufferedSource> {
                        override fun handles(model: CoreGlideUrl): Boolean = true

                        override fun buildLoadData(
                            model: CoreGlideUrl,
                            width: Int,
                            height: Int,
                            options: CoreOptions,
                        ): CoreModelLoader.LoadData<BufferedSource> =
                            CoreModelLoader.LoadData(model, DummyBufferedSourceFetcher())
                    }

                override fun teardown() = Unit
            },
        )
        return KmpFlickrModelLoader.Factory().build(multiFactory) as KmpFlickrModelLoader
    }

    private class DummyInputStreamFetcher : com.bumptech.glide.load.data.DataFetcher<InputStream> {
        override fun loadData(
            priority: com.bumptech.glide.Priority,
            callback: com.bumptech.glide.load.data.DataFetcher.DataCallback<in InputStream>,
        ) {
            callback.onDataReady(ByteArrayInputStream(ByteArray(0)))
        }

        override fun cleanup() = Unit

        override fun cancel() = Unit

        override fun getDataClass(): Class<InputStream> = InputStream::class.java

        override fun getDataSource(): com.bumptech.glide.load.DataSource =
            com.bumptech.glide.load.DataSource.REMOTE
    }

    private class DummyBufferedSourceFetcher : CoreDataFetcher<BufferedSource> {
        override val dataClass: KClass<BufferedSource> = BufferedSource::class
        override val dataSource: CoreDataSource = CoreDataSource.REMOTE

        override fun loadData(
            priority: CorePriority,
            callback: CoreDataFetcher.DataCallback<in BufferedSource>,
        ) = Unit

        override fun cleanup() = Unit

        override fun cancel() = Unit
    }

    private companion object {
        private const val EXPECTED_FAIL_CODE = 100
        private val BUCKET_TEST_DIMENSIONS =
            listOf(
                50 to 50,
                75 to 75,
                76 to 75,
                100 to 100,
                101 to 100,
                150 to 150,
                151 to 120,
                240 to 240,
                241 to 240,
                320 to 320,
                321 to 300,
                640 to 640,
                641 to 640,
                1024 to 1024,
                1400 to 900,
            )
    }
}
