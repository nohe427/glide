@file:OptIn(ExperimentalTestApi::class)

package com.bumptech.glide.samples.equivalence.giphy

import android.content.Context
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.ImageView
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.fragment.app.FragmentActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.Glide
import com.bumptech.glide.ListPreloader
import com.bumptech.glide.RequestBuilder
import com.bumptech.glide.RequestManager
import com.bumptech.glide.compose.GlideSize
import com.bumptech.glide.compose.PreloadKey
import com.bumptech.glide.compose.PreloadScrollDirection
import com.bumptech.glide.compose.PreloadWindowTracker
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.engine.CoreGlideException
import com.bumptech.glide.core.request.CoreRequestListener
import com.bumptech.glide.core.request.target.CoreTarget
import com.bumptech.glide.integration.recyclerview.RecyclerViewPreloader
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.load.resource.gif.GifDrawable
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import com.bumptech.glide.samples.equivalence.EquivalenceGlide
import com.bumptech.glide.samples.equivalence.HttpFixtureResponse
import com.bumptech.glide.samples.giphy.Api
import com.bumptech.glide.samples.giphy.GiphyModelLoader as LegacyGiphyModelLoader
import com.bumptech.glide.samples.kmpgiphy.KmpGiphyApp
import com.bumptech.glide.samples.kmpgiphy.KmpGiphyTestTags
import com.bumptech.glide.samples.kmpgiphy.data.GiphyApi
import com.bumptech.glide.samples.kmpgiphy.data.GiphyGifBytes
import com.bumptech.glide.samples.kmpgiphy.data.GiphyImage
import com.bumptech.glide.samples.kmpgiphy.data.GiphyResult
import com.bumptech.glide.samples.kmpgiphy.data.GiphyUrlSet
import com.google.gson.Gson
import java.io.InputStream
import java.util.Collections
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Side-by-side Robolectric equivalence tests comparing legacy `:library` +
 * `:integration:recyclerview` ([ListPreloader], [RecyclerViewPreloader]) against KMP
 * `:glide-compose` ([PreloadWindowTracker], `rememberGlideLazyListPreloader` in [KmpGiphyApp]).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GiphyPreloadEquivalenceTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @AfterTest
    fun tearDown() {
        EquivalenceGlide.tearDownLegacyGlide(context)
    }

    @Test
    fun listPreloaderAndWindowTracker_matchScrollWindowsAndWarmCache() = runBlocking {
        val harness = PreloadParityHarness.create(context)
        try {
            harness.triggerForwardWindowAndVerifyCacheWarm()
            harness.triggerJumpAndReverseWindows()
            harness.kmpWindowTracker.onDataSetChanged(harness.kmpItems.take(2))
            assertEquals(0, harness.kmpWindowTracker.activePreloadCount)
        } finally {
            harness.close()
        }
    }

    @Test
    fun recyclerViewAndLazyListPreloaders_preloadAheadOnScroll() = runComposeUiTest {
        val fwBytes =
            assertNotNull(GiphyGifBytes.payloadForUrlPath("/gifs/neon-pulse/fixed_width.gif")).first
        verifyLegacyRecyclerViewPreloadAhead()
        verifyKmpLazyListPreloadAhead(fwBytes)
    }

    private fun verifyLegacyRecyclerViewPreloadAhead() {
        val preloadedPositions = Collections.synchronizedList(mutableListOf<Int>())
        EquivalenceGlide.initLegacyGlide(context)
        val (activity, recyclerView) =
            createAttachedRecyclerView(PRELOAD_ITEM_COUNT) { pos -> preloadedPositions.add(pos) }
        try {
            recyclerView.scrollBy(0, RECYCLER_SCROLL_STEP_PX)
            EquivalenceGlide.drainMainLooper()
            assertTrue(
                preloadedPositions.isNotEmpty(),
                "Expected RecyclerViewPreloader to request ahead positions after scroll",
            )
            assertTrue(
                preloadedPositions.max() < PRELOAD_ITEM_COUNT,
                "Preloaded positions must stay within bounds: $preloadedPositions",
            )
        } finally {
            activity.finish()
        }
    }

    private suspend fun androidx.compose.ui.test.ComposeUiTest.verifyKmpLazyListPreloadAhead(
        fwBytes: ByteArray
    ) {
        val kmpFeed = buildScrollFeedItems(PRELOAD_ITEM_COUNT)
        val kmpRoutes =
            kmpFeed
                .flatMap { item ->
                    listOf(
                        item.images.original.url to HttpFixtureResponse(fwBytes, "image/gif"),
                        item.images.fixedWidth.url to HttpFixtureResponse(fwBytes, "image/gif"),
                        item.images.fixedHeight.url to HttpFixtureResponse(fwBytes, "image/gif"),
                    )
                }
                .toMap()
        val harness = createKmpGiphyHarness(context, kmpRoutes)
        try {
            setContent {
                KmpGiphyApp(
                    requestManager = harness.requestManager,
                    tracker = harness.tracker,
                    initialFeed = kmpFeed,
                )
            }
            awaitComposeCondition { harness.tracker.totalRequests > 0 }
            val requestsBeforeScroll = harness.tracker.totalRequests
            onNodeWithTag(KmpGiphyTestTags.FEED_LIST).performScrollToIndex(KMP_SCROLL_INDEX)
            waitForIdle()
            val aheadUrls =
                kmpFeed
                    .drop(KMP_SCROLL_INDEX + 1)
                    .take(MAX_PRELOAD)
                    .flatMap { listOf(it.images.fixedWidth.url, it.images.fixedHeight.url) }
                    .toSet()
            awaitComposeCondition {
                harness.tracker.totalRequests > requestsBeforeScroll &&
                    harness.tracker.requestedUrls.any { it in aheadUrls }
            }
            assertTrue(harness.tracker.requestedUrls.any { it in aheadUrls })
        } finally {
            harness.close()
        }
    }

    private fun buildScrollFeedItems(count: Int): List<GiphyResult> {
        val template =
            GiphyApi.defaultTrendingCatalog().first {
                !it.isBroken && it.id != GiphyApi.HTTP_ERROR_GIF_ID
            }
        return List(count) { idx ->
            GiphyResult(
                id = "scroll-preload-$idx",
                title = "${template.title} #$idx",
                tags = template.tags,
                images =
                    GiphyUrlSet(
                        original =
                            template.images.original.copy(
                                url = "${GiphyGifBytes.OFFLINE_HOST}/gifs/scroll-$idx/original.gif"
                            ),
                        fixedWidth =
                            template.images.fixedWidth.copy(
                                url =
                                    "${GiphyGifBytes.OFFLINE_HOST}/gifs/scroll-$idx/fixed_width.gif"
                            ),
                        fixedHeight =
                            template.images.fixedHeight.copy(
                                url =
                                    "${GiphyGifBytes.OFFLINE_HOST}/gifs/scroll-$idx/fixed_height.gif"
                            ),
                    ),
            )
        }
    }

    private fun createAttachedRecyclerView(
        itemCount: Int,
        onPreloadPosition: (Int) -> Unit,
    ): Pair<FragmentActivity, RecyclerView> {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).create()
        val activity = controller.get()
        val recyclerView =
            RecyclerView(activity).apply { layoutManager = LinearLayoutManager(activity) }
        val requestManager = Glide.with(activity)
        val items = List(itemCount) { idx -> "https://example.invalid/item-$idx.gif" }
        val modelProvider =
            object : ListPreloader.PreloadModelProvider<String> {
                override fun getPreloadItems(position: Int): List<String> {
                    onPreloadPosition(position)
                    return listOf(items[position])
                }

                override fun getPreloadRequestBuilder(item: String): RequestBuilder<*> =
                    requestManager.asDrawable().load(item)
            }
        val sizeProvider =
            ListPreloader.PreloadSizeProvider<String> { _, _, _ ->
                intArrayOf(PRELOAD_W, PRELOAD_H)
            }
        recyclerView.adapter = FixedHeightAdapter(itemCount)
        recyclerView.addOnScrollListener(
            RecyclerViewPreloader(requestManager, modelProvider, sizeProvider, MAX_PRELOAD)
        )
        activity.setContentView(recyclerView)
        controller.start().resume().visible()
        recyclerView.measure(
            MeasureSpec.makeMeasureSpec(RECYCLER_WIDTH_PX, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(RECYCLER_HEIGHT_PX, MeasureSpec.EXACTLY),
        )
        recyclerView.layout(0, 0, RECYCLER_WIDTH_PX, RECYCLER_HEIGHT_PX)
        EquivalenceGlide.drainMainLooper()
        return activity to recyclerView
    }

    private class FixedHeightAdapter(private val count: Int) :
        RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
            object : RecyclerView.ViewHolder(ImageView(parent.context)) {}

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            holder.itemView.layoutParams =
                RecyclerView.LayoutParams(RECYCLER_WIDTH_PX, RECYCLER_ITEM_HEIGHT_PX)
        }

        override fun getItemCount(): Int = count
    }

    private class LegacyPreloadSide(
        val fetchedPaths: MutableList<String>,
        val preloadErrors: MutableList<String>,
        val preloadedIndices: MutableList<Int>,
        val items: List<Api.GifResult>,
        val requestManager: RequestManager,
    ) {
        lateinit var preloader: ListPreloader<Api.GifResult>
        val readyIds: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())
    }

    private class KmpPreloadSide(
        val harness: KmpGiphyTestHarness,
        val items: List<GiphyResult>,
        val tracker: PreloadWindowTracker<GiphyResult>,
        val preloadErrors: MutableList<String>,
        val readyIds: MutableSet<String>,
    )

    private class PreloadParityHarness(
        private val server: MockWebServer,
        private val legacy: LegacyPreloadSide,
        private val kmp: KmpPreloadSide,
    ) {
        val kmpItems: List<GiphyResult>
            get() = kmp.items

        val kmpWindowTracker: PreloadWindowTracker<GiphyResult>
            get() = kmp.tracker

        suspend fun triggerForwardWindowAndVerifyCacheWarm() {
            val expectedForwardIndices = VISIBLE_COUNT until VISIBLE_COUNT + MAX_PRELOAD
            legacy.preloader.onScroll(null, 0, VISIBLE_COUNT, PRELOAD_ITEM_COUNT)
            kmp.tracker.onVisibleDataRangeChanged(0, VISIBLE_COUNT - 1)
            assertEquals(expectedForwardIndices.toList(), legacy.preloadedIndices)
            assertEquals(
                expectedForwardIndices.mapTo(linkedSetOf()) { idx ->
                    PreloadKey("preload-$idx", PRELOAD_W, PRELOAD_H)
                },
                kmp.tracker.activePreloadKeys,
            )
            assertEquals(PreloadScrollDirection.FORWARD, kmp.tracker.currentDirection)

            val expectedPreloadIds = expectedForwardIndices.map { idx -> "preload-$idx" }
            val expectedLegacyPaths =
                expectedForwardIndices.map { idx -> "/gifs/preload-$idx/fixed_width.gif" }
            val expectedKmpUrls =
                expectedForwardIndices.map { idx -> kmp.items[idx].images.fixedWidth.url }

            awaitWallCondition(
                failureMessage =
                    "Timed out waiting for legacy forward preload window $expectedPreloadIds"
            ) {
                legacy.fetchedPaths.containsAll(expectedLegacyPaths) &&
                    legacy.readyIds.containsAll(expectedPreloadIds)
            }
            assertTrue(
                legacy.preloadErrors.isEmpty(),
                "Unexpected legacy preload errors: ${legacy.preloadErrors}",
            )

            awaitWallCondition(
                failureMessage =
                    "Timed out waiting for KMP forward preload window $expectedPreloadIds"
            ) {
                kmp.harness.tracker.requestedUrls.containsAll(expectedKmpUrls) &&
                    kmp.readyIds.containsAll(expectedPreloadIds) &&
                    kmp.harness.kmpCore.memoryCache.currentSize > 0L
            }
            assertTrue(
                kmp.preloadErrors.isEmpty(),
                "Unexpected KMP preload errors: ${kmp.preloadErrors}",
            )
            verifyCacheHitForItemFour()
        }

        private suspend fun verifyCacheHitForItemFour() {
            val legacyRequestsBeforeHit = legacy.fetchedPaths.size
            val kmpRequestsBeforeHit = kmp.harness.tracker.totalRequests
            assertEquals(MAX_PRELOAD, legacyRequestsBeforeHit)
            assertEquals(MAX_PRELOAD, kmpRequestsBeforeHit)
            val legacyHitOutcome =
                EquivalenceGlide.awaitLegacyLoad(
                    legacy.requestManager
                        .asGif()
                        .load(legacy.items[PRELOAD_VERIFY_IDX])
                        .centerCrop(),
                    width = PRELOAD_W,
                    height = PRELOAD_H,
                )
            assertIs<GifDrawable>(legacyHitOutcome.value)
            assertEquals(DataSource.MEMORY_CACHE, legacyHitOutcome.dataSource)
            assertEquals(legacyRequestsBeforeHit, legacy.fetchedPaths.size)

            val kmpHitRequest =
                kmp.harness.requestManager
                    .load(kmp.items[PRELOAD_VERIFY_IDX])
                    .centerCrop()
                    .buildImageRequest(GlideSize(PRELOAD_W, PRELOAD_H))
            val kmpHitResult = kmp.harness.kmpCore.execute(kmpHitRequest)
            val kmpHitSuccess = assertIs<GlideResult.Success<PlatformImage>>(kmpHitResult)
            kmpHitSuccess.use { assertEquals(CoreDataSource.MEMORY_CACHE, it.dataSource) }
            assertEquals(kmpRequestsBeforeHit, kmp.harness.tracker.totalRequests)
        }

        fun triggerJumpAndReverseWindows() {
            legacy.preloadedIndices.clear()
            legacy.preloader.onScroll(null, FORWARD_JUMP_FIRST, VISIBLE_COUNT, PRELOAD_ITEM_COUNT)
            kmp.tracker.onVisibleDataRangeChanged(
                FORWARD_JUMP_FIRST,
                FORWARD_JUMP_FIRST + VISIBLE_COUNT - 1,
            )
            assertEquals(listOf(8, 9, 10, 11), legacy.preloadedIndices)
            assertEquals(
                setOf("preload-8", "preload-9", "preload-10", "preload-11"),
                kmp.tracker.activePreloadKeys.map { it.itemKey }.toSet(),
            )

            legacy.preloadedIndices.clear()
            legacy.preloader.onScroll(null, REVERSE_FIRST, VISIBLE_COUNT, PRELOAD_ITEM_COUNT)
            kmp.tracker.onVisibleDataRangeChanged(REVERSE_FIRST, REVERSE_FIRST + VISIBLE_COUNT - 1)
            assertEquals(listOf(3, 2, 1, 0), legacy.preloadedIndices)
            assertEquals(PreloadScrollDirection.BACKWARD, kmp.tracker.currentDirection)
            assertEquals(
                setOf("preload-3", "preload-2", "preload-1", "preload-0"),
                kmp.tracker.activePreloadKeys.map { it.itemKey }.toSet(),
            )
        }

        suspend fun close() {
            kmp.harness.close()
            server.shutdown()
        }

        companion object {
            fun create(context: Context): PreloadParityHarness {
                val fwBytes =
                    assertNotNull(
                            GiphyGifBytes.payloadForUrlPath("/gifs/neon-pulse/fixed_width.gif")
                        )
                        .first
                val fetchedPaths = Collections.synchronizedList(mutableListOf<String>())
                val server = startPreloadMockServer(fwBytes, fetchedPaths)
                val baseUrl = server.url("").toString().trimEnd('/')
                val legacySide = createLegacySide(context, baseUrl, fetchedPaths)
                val kmpSide = createKmpSide(context, baseUrl, fwBytes)
                return PreloadParityHarness(server = server, legacy = legacySide, kmp = kmpSide)
            }

            private fun createLegacySide(
                context: Context,
                baseUrl: String,
                fetchedPaths: MutableList<String>,
            ): LegacyPreloadSide {
                val glide = EquivalenceGlide.initLegacyGlide(context)
                glide.registry.append(
                    Api.GifResult::class.java,
                    InputStream::class.java,
                    LegacyGiphyModelLoader.Factory(),
                )
                val items = buildLegacyPreloadItems(baseUrl, PRELOAD_ITEM_COUNT)
                val side =
                    LegacyPreloadSide(
                        fetchedPaths = fetchedPaths,
                        preloadErrors = Collections.synchronizedList(mutableListOf()),
                        preloadedIndices = mutableListOf(),
                        items = items,
                        requestManager = Glide.with(context),
                    )
                side.preloader = createLegacyListPreloader(side)
                return side
            }

            private fun createKmpSide(
                context: Context,
                baseUrl: String,
                fwBytes: ByteArray,
            ): KmpPreloadSide {
                val kmpItems = buildKmpPreloadItems(baseUrl, PRELOAD_ITEM_COUNT)
                val kmpRoutes =
                    kmpItems.associate {
                        it.images.fixedWidth.url to HttpFixtureResponse(fwBytes, "image/gif")
                    }
                val kmpHarness = createKmpGiphyHarness(context, kmpRoutes)
                val preloadErrors = Collections.synchronizedList(mutableListOf<String>())
                val readyIds = Collections.synchronizedSet(mutableSetOf<String>())
                val requestListener = createKmpPreloadListener(readyIds, preloadErrors)
                val tracker =
                    PreloadWindowTracker(
                        requestManager = kmpHarness.requestManager,
                        maxPreload = MAX_PRELOAD,
                        dataSize = kmpItems.size,
                        dataGetter = kmpItems::get,
                        preloadSizeProvider = { _, _ -> GlideSize(PRELOAD_W, PRELOAD_H) },
                        keyProvider = { item, _ -> item.id },
                    ) { item, builder ->
                        builder.load(item).centerCrop().requestConfig {
                            addListener(requestListener)
                        }
                    }
                return KmpPreloadSide(
                    harness = kmpHarness,
                    items = kmpItems,
                    tracker = tracker,
                    preloadErrors = preloadErrors,
                    readyIds = readyIds,
                )
            }

            private fun createKmpPreloadListener(
                readyIds: MutableSet<String>,
                preloadErrors: MutableList<String>,
            ): CoreRequestListener<PlatformImage> =
                object : CoreRequestListener<PlatformImage> {
                    override fun onLoadFailed(
                        e: CoreGlideException?,
                        model: Any?,
                        target: CoreTarget<PlatformImage, *>,
                        isFirstResource: Boolean,
                    ): Boolean {
                        preloadErrors.add(e?.message ?: "unknown")
                        return false
                    }

                    override fun onResourceReady(
                        resource: PlatformImage,
                        model: Any,
                        target: CoreTarget<PlatformImage, *>,
                        dataSource: CoreDataSource,
                        isFirstResource: Boolean,
                    ): Boolean {
                        if (model is GiphyResult) {
                            readyIds.add(model.id)
                        }
                        return false
                    }
                }

            private fun createLegacyListPreloader(
                side: LegacyPreloadSide
            ): ListPreloader<Api.GifResult> {
                val modelProvider =
                    object : ListPreloader.PreloadModelProvider<Api.GifResult> {
                        override fun getPreloadItems(position: Int): List<Api.GifResult> {
                            side.preloadedIndices.add(position)
                            return listOf(side.items[position])
                        }

                        override fun getPreloadRequestBuilder(
                            item: Api.GifResult
                        ): RequestBuilder<*> =
                            side.requestManager
                                .asGif()
                                .load(item)
                                .centerCrop()
                                .listener(
                                    object : RequestListener<GifDrawable> {
                                        override fun onLoadFailed(
                                            e: GlideException?,
                                            model: Any?,
                                            target: Target<GifDrawable>,
                                            isFirstResource: Boolean,
                                        ): Boolean {
                                            side.preloadErrors.add(e?.message ?: "unknown")
                                            return false
                                        }

                                        override fun onResourceReady(
                                            resource: GifDrawable,
                                            model: Any,
                                            target: Target<GifDrawable>,
                                            dataSource: DataSource,
                                            isFirstResource: Boolean,
                                        ): Boolean {
                                            if (model is Api.GifResult) {
                                                side.readyIds.add(model.id)
                                            }
                                            return false
                                        }
                                    }
                                )
                    }
                val sizeProvider =
                    ListPreloader.PreloadSizeProvider<Api.GifResult> { _, _, _ ->
                        intArrayOf(PRELOAD_W, PRELOAD_H)
                    }
                return ListPreloader(side.requestManager, modelProvider, sizeProvider, MAX_PRELOAD)
            }

            private fun startPreloadMockServer(
                fwBytes: ByteArray,
                fetchedPaths: MutableList<String>,
            ): MockWebServer {
                val server = MockWebServer()
                server.setDispatcher(
                    object : Dispatcher() {
                        override fun dispatch(request: RecordedRequest): MockResponse {
                            fetchedPaths.add(request.path ?: "")
                            return MockResponse()
                                .setResponseCode(HTTP_OK)
                                .addHeader("Content-Type", "image/gif")
                                .setBody(Buffer().write(fwBytes))
                        }
                    }
                )
                server.start()
                return server
            }

            private fun buildLegacyPreloadItems(baseUrl: String, count: Int): List<Api.GifResult> =
                List(count) { idx ->
                    val prefix = "$baseUrl/gifs/preload-$idx"
                    val json =
                        """
                        {
                          "id": "preload-$idx",
                          "images": {
                            "original": {
                              "url": "$prefix/original.gif",
                              "width": 96, "height": 72
                            },
                            "fixed_width": {
                              "url": "$prefix/fixed_width.gif",
                              "width": 64, "height": 48
                            },
                            "fixed_height": {
                              "url": "$prefix/fixed_height.gif",
                              "width": 48, "height": 64
                            }
                          }
                        }
                        """
                            .trimIndent()
                    Gson().fromJson(json, Api.GifResult::class.java)
                }

            private fun buildKmpPreloadItems(baseUrl: String, count: Int): List<GiphyResult> =
                List(count) { idx ->
                    val prefix = "$baseUrl/gifs/preload-$idx"
                    GiphyResult(
                        id = "preload-$idx",
                        title = "Preload #$idx",
                        images =
                            GiphyUrlSet(
                                original = GiphyImage("$prefix/original.gif", ORIG_W, ORIG_H),
                                fixedWidth = GiphyImage("$prefix/fixed_width.gif", FW_W, FW_H),
                                fixedHeight = GiphyImage("$prefix/fixed_height.gif", FH_W, FH_H),
                            ),
                    )
                }
        }
    }

    private companion object {
        private const val KMP_SCROLL_INDEX = 6
        private const val RECYCLER_WIDTH_PX = 300
        private const val RECYCLER_HEIGHT_PX = 400
        private const val RECYCLER_ITEM_HEIGHT_PX = 150
        private const val RECYCLER_SCROLL_STEP_PX = 160
        private const val PRELOAD_ITEM_COUNT = 12
        private const val MAX_PRELOAD = 4
        private const val VISIBLE_COUNT = 3
        private const val PRELOAD_W = 200
        private const val PRELOAD_H = 140
        private const val PRELOAD_VERIFY_IDX = 4
        private const val FORWARD_JUMP_FIRST = 5
        private const val REVERSE_FIRST = 4
        private const val ORIG_W = 96
        private const val ORIG_H = 72
        private const val FW_W = 64
        private const val FW_H = 48
        private const val FH_W = 48
        private const val FH_H = 64
        private const val HTTP_OK = 200
    }
}
