@file:OptIn(ExperimentalTestApi::class)
@file:Suppress("TooManyFunctions")

package com.bumptech.glide.compose

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import com.bumptech.glide.compose.test.ControlledLoadGate
import com.bumptech.glide.compose.test.FakeRequestBehavior
import com.bumptech.glide.compose.test.GlideComposeTestScope
import com.bumptech.glide.compose.test.TestPlatformImageFactory
import com.bumptech.glide.compose.test.runGlideComposeTest
import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.engine.CoreEngineKey
import com.bumptech.glide.core.load.resource.bitmap.CoreDownsampleStrategy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

abstract class PreloadWindowTrackerBehaviorTest {
    @Test
    fun lazyListPreloader_initialMountAndScrollLookahead_preloadsAheadWithPreloadSize() =
        runGlideComposeTest {
            val data = List(ITEM_COUNT) { index -> "$PREFIX_LIST$index" }
            val gates = gateAllModels(data)
            lateinit var tracker: PreloadWindowTracker<String>

            setContent {
                val listState = rememberLazyListState()
                tracker =
                    rememberGlideLazyListPreloader(
                        state = listState,
                        data = data,
                        preloadSize = GlideSize(PRELOAD_W, PRELOAD_H),
                        maxPreload = MAX_PRELOAD_THREE,
                    ) { item, builder ->
                        builder.load(item)
                    }
                LazyColumn(
                    state = listState,
                    modifier =
                        Modifier.size(LIST_WIDTH_DP.dp, VIEWPORT_HEIGHT_DP.dp).testTag(TAG_LIST),
                ) {
                    items(data.size, key = { data[it] }) { index ->
                        Box(modifier = Modifier.fillMaxWidth().height(ITEM_HEIGHT_DP.dp))
                    }
                }
            }

            settleFrames()

            val expectedInitial = setOf("${PREFIX_LIST}4", "${PREFIX_LIST}5", "${PREFIX_LIST}6")
            assertEquals(expectedInitial, tracker.activePreloadKeys.map { it.itemKey }.toSet())
            assertTrue(
                tracker.activePreloadKeys.all { it.width == PRELOAD_W && it.height == PRELOAD_H }
            )
            assertEquals(1, fakeRequestManager.requestsFor("${PREFIX_LIST}4").size)
            assertEquals(
                GlideSize(PRELOAD_W, PRELOAD_H),
                fakeRequestManager.requestsFor("${PREFIX_LIST}4").single().size,
            )
            assertTrue(fakeRequestManager.requestsFor("${PREFIX_LIST}7").isEmpty())

            // Scroll forward to index 5 (visible 5..8 -> lookahead 9..11).
            scrollToAndSettle(TAG_LIST, SCROLL_INDEX_FIVE)

            val expectedScrolled = setOf("${PREFIX_LIST}9", "${PREFIX_LIST}10", "${PREFIX_LIST}11")
            assertEquals(expectedScrolled, tracker.activePreloadKeys.map { it.itemKey }.toSet())
            assertTrue(gates.getValue("${PREFIX_LIST}4").isCancelled)
            assertTrue(gates.getValue("${PREFIX_LIST}5").isCancelled)
            assertTrue(gates.getValue("${PREFIX_LIST}6").isCancelled)
            assertFalse(gates.getValue("${PREFIX_LIST}9").isCancelled)
            assertEquals(1, fakeRequestManager.requestsFor("${PREFIX_LIST}9").size)
            assertTrue(fakeRequestManager.requestsFor("${PREFIX_LIST}12").isEmpty())
        }

    @Test
    fun lazyListPreloader_headerOffset_mapsViewportToDataAndSkipsHeaderItems() =
        runGlideComposeTest {
            val data = List(ITEM_COUNT) { index -> "$PREFIX_HEADER$index" }
            gateAllModels(data)
            lateinit var tracker: PreloadWindowTracker<String>

            setContent {
                val listState = rememberLazyListState()
                tracker =
                    rememberGlideLazyListPreloader(
                        state = listState,
                        data = data,
                        preloadSize = GlideSize(PRELOAD_W, PRELOAD_H),
                        maxPreload = MAX_PRELOAD_THREE,
                        headerItemCount = HEADER_COUNT,
                    ) { item, builder ->
                        builder.load(item)
                    }
                LazyColumn(
                    state = listState,
                    modifier =
                        Modifier.size(LIST_WIDTH_DP.dp, VIEWPORT_HEIGHT_DP.dp).testTag(TAG_LIST),
                ) {
                    items(HEADER_COUNT, key = { "$PREFIX_HEADER_ROW$it" }) {
                        Box(modifier = Modifier.fillMaxWidth().height(ITEM_HEIGHT_DP.dp))
                    }
                    items(data.size, key = { data[it] }) {
                        Box(modifier = Modifier.fillMaxWidth().height(ITEM_HEIGHT_DP.dp))
                    }
                }
            }

            settleFrames()

            // Viewport indices 0..1 are headers, 2..3 map to data 0..1 -> preload data 2..4.
            assertEquals(
                setOf("${PREFIX_HEADER}2", "${PREFIX_HEADER}3", "${PREFIX_HEADER}4"),
                tracker.activePreloadKeys.map { it.itemKey }.toSet(),
            )
            assertTrue(fakeRequestManager.requestsFor("${PREFIX_HEADER_ROW}0").isEmpty())
            assertTrue(fakeRequestManager.requestsFor("${PREFIX_HEADER_ROW}1").isEmpty())

            // Scroll to viewport index 6 (data index 4, visible data 4..7 -> preload data 8..10).
            scrollToAndSettle(TAG_LIST, SCROLL_INDEX_SIX)
            assertEquals(
                setOf("${PREFIX_HEADER}8", "${PREFIX_HEADER}9", "${PREFIX_HEADER}10"),
                tracker.activePreloadKeys.map { it.itemKey }.toSet(),
            )
        }

    @Test
    fun lazyListPreloader_customItemIndexMapper_skipsInterleavedSectionHeaders() =
        runGlideComposeTest {
            val data = List(ITEM_COUNT) { index -> "$PREFIX_MAPPED$index" }
            gateAllModels(data)
            lateinit var tracker: PreloadWindowTracker<String>

            // Layout sequence: [Section, Data(0), Data(1), Section, Data(2), Data(3), ...]
            val totalViewportItems = (data.size / GROUP_SIZE) * (GROUP_SIZE + 1)
            val mapper: (Int) -> Int? = { viewportIndex ->
                if (viewportIndex % (GROUP_SIZE + 1) == 0) {
                    null
                } else {
                    val sectionsBefore = (viewportIndex / (GROUP_SIZE + 1)) + 1
                    (viewportIndex - sectionsBefore).takeIf { it in data.indices }
                }
            }

            setContent {
                val listState = rememberLazyListState()
                tracker =
                    rememberGlideLazyListPreloader(
                        state = listState,
                        data = data,
                        preloadSize = GlideSize(PRELOAD_W, PRELOAD_H),
                        maxPreload = MAX_PRELOAD_TWO,
                        itemIndexMapper = mapper,
                    ) { item, builder ->
                        builder.load(item)
                    }
                LazyColumn(
                    state = listState,
                    modifier =
                        Modifier.size(LIST_WIDTH_DP.dp, VIEWPORT_HEIGHT_DP.dp).testTag(TAG_LIST),
                ) {
                    items(totalViewportItems, key = { "vp-$it" }) {
                        Box(modifier = Modifier.fillMaxWidth().height(ITEM_HEIGHT_DP.dp))
                    }
                }
            }

            settleFrames()

            // Viewport 0..3 holds [Section, data 0, data 1, Section] -> max visible data = 1.
            assertEquals(
                setOf("${PREFIX_MAPPED}2", "${PREFIX_MAPPED}3"),
                tracker.activePreloadKeys.map { it.itemKey }.toSet(),
            )
        }

    @Test
    fun lazyGridPreloader_variableSpansAndLookahead_preloadsCorrectFollowingIndices() =
        runGlideComposeTest {
            val data = List(GRID_ITEM_COUNT) { index -> "$PREFIX_GRID$index" }
            val gates = gateAllModels(data)
            lateinit var tracker: PreloadWindowTracker<String>

            setContent {
                val gridState = rememberLazyGridState()
                tracker =
                    rememberGlideLazyGridPreloader(
                        state = gridState,
                        data = data,
                        preloadSize = GlideSize(PRELOAD_W, PRELOAD_H),
                        maxPreload = MAX_PRELOAD_THREE,
                    ) { item, builder ->
                        builder.load(item)
                    }
                LazyVerticalGrid(
                    columns = GridCells.Fixed(GRID_COLUMNS),
                    state = gridState,
                    modifier =
                        Modifier.size(GRID_WIDTH_DP.dp, VIEWPORT_HEIGHT_DP.dp).testTag(TAG_GRID),
                ) {
                    items(
                        count = data.size,
                        key = { data[it] },
                        span = { index ->
                            val spanCount =
                                if (index % SPAN_CYCLE == 0) GRID_COLUMNS else SINGLE_SPAN
                            GridItemSpan(spanCount)
                        },
                    ) {
                        Box(modifier = Modifier.fillMaxWidth().height(ITEM_HEIGHT_DP.dp))
                    }
                }
            }

            settleFrames()

            // Rows 0..3 occupy 112.dp (>100.dp) with layout: [0], [1,2], [3], [4,5] -> preload
            // 6..8.
            assertEquals(
                setOf("${PREFIX_GRID}6", "${PREFIX_GRID}7", "${PREFIX_GRID}8"),
                tracker.activePreloadKeys.map { it.itemKey }.toSet(),
            )

            // Scroll item 6 (Row 4) to top -> rows 4..7 hold [6], [7,8], [9], [10,11] -> preload
            // 12..14.
            scrollToAndSettle(TAG_GRID, SCROLL_INDEX_SIX)

            assertEquals(
                setOf("${PREFIX_GRID}12", "${PREFIX_GRID}13", "${PREFIX_GRID}14"),
                tracker.activePreloadKeys.map { it.itemKey }.toSet(),
            )
            assertTrue(gates.getValue("${PREFIX_GRID}6").isCancelled)
            assertTrue(gates.getValue("${PREFIX_GRID}7").isCancelled)
            assertTrue(gates.getValue("${PREFIX_GRID}8").isCancelled)
            assertFalse(gates.getValue("${PREFIX_GRID}12").isCancelled)
        }

    @Test
    fun lazyListPreloader_dynamicDatasetMutations_prependDeleteReorderAndClear_updatesWindow() =
        runGlideComposeTest {
            val initial = List(MUTATION_INITIAL_COUNT) { index -> "$PREFIX_MUT$index" }
            val gates = gateAllModels(initial + listOf(PREPEND_ITEM_A, PREPEND_ITEM_B))
            val items = mutableStateListOf<String>().apply { addAll(initial) }
            lateinit var tracker: PreloadWindowTracker<String>

            setContent { tracker = mutableListPreloadSection(items) }

            settleFrames()
            val genInitial = tracker.dataSetGeneration
            assertEquals(
                setOf("${PREFIX_MUT}4", "${PREFIX_MUT}5", "${PREFIX_MUT}6"),
                tracker.activePreloadKeys.map { it.itemKey }.toSet(),
            )

            // 1. Prepend two items -> positional LazyColumn stays at 0..3, window holds mut-2..4.
            items.add(0, PREPEND_ITEM_A)
            items.add(0, PREPEND_ITEM_B)
            settleFrames()
            val genAfterPrepend = tracker.dataSetGeneration
            assertTrue(genAfterPrepend > genInitial)
            assertEquals(
                setOf("${PREFIX_MUT}2", "${PREFIX_MUT}3", "${PREFIX_MUT}4"),
                tracker.activePreloadKeys.map { it.itemKey }.toSet(),
            )
            assertTrue(gates.getValue("${PREFIX_MUT}5").isCancelled)
            assertTrue(gates.getValue("${PREFIX_MUT}6").isCancelled)

            // 2. Delete item at index 5 ("mut-3") -> window [4..6] shifts to mut-2, mut-4, mut-5.
            items.removeAt(SCROLL_INDEX_FIVE)
            settleFrames()
            val genAfterDelete = tracker.dataSetGeneration
            assertTrue(genAfterDelete > genAfterPrepend)
            assertEquals(
                setOf("${PREFIX_MUT}2", "${PREFIX_MUT}4", "${PREFIX_MUT}5"),
                tracker.activePreloadKeys.map { it.itemKey }.toSet(),
            )
            assertTrue(gates.getValue("${PREFIX_MUT}3").isCancelled)

            // 3. Reorder: swap index 4 ("mut-2") and index 10 ("mut-9").
            val swapTemp = items[SWAP_LOW_INDEX]
            items[SWAP_LOW_INDEX] = items[SWAP_HIGH_INDEX]
            items[SWAP_HIGH_INDEX] = swapTemp
            val expectedKeyAtIndexFour = items[SWAP_LOW_INDEX]
            settleFrames()
            val genAfterReorder = tracker.dataSetGeneration
            assertTrue(genAfterReorder > genAfterDelete)
            assertTrue(tracker.activePreloadKeys.any { it.itemKey == expectedKeyAtIndexFour })
            assertFalse(tracker.activePreloadKeys.any { it.itemKey == swapTemp })
            assertTrue(gates.getValue(swapTemp).isCancelled)

            // 4. Clear dataset -> generation advances, all active preloads empty and cancelled.
            items.clear()
            settleFrames()
            assertTrue(tracker.dataSetGeneration > genAfterReorder)
            assertEquals(0, tracker.activePreloadCount)
            assertTrue(tracker.activePreloadKeys.isEmpty())
            assertTrue(gates.getValue(expectedKeyAtIndexFour).isCancelled)
        }

    @Test
    fun lazyListPreloader_scrollReversal_cancelsOnlyOutOfWindowAndPreservesOverlap() =
        runGlideComposeTest {
            val data = List(REVERSAL_ITEM_COUNT) { index -> "$PREFIX_REV$index" }
            val gateQueues = enqueueGateQueues(data)
            lateinit var tracker: PreloadWindowTracker<String>

            setContent { tracker = listPreloadSection(items = data, maxPreload = MAX_PRELOAD_FOUR) }

            settleFrames()
            scrollToAndSettle(TAG_LIST, SCROLL_INDEX_TWELVE)
            val forwardDirection = tracker.currentDirection
            assertEquals(
                setOf("${PREFIX_REV}16", "${PREFIX_REV}17", "${PREFIX_REV}18", "${PREFIX_REV}19"),
                tracker.activePreloadKeys.map { it.itemKey }.toSet(),
            )

            // Reverse scroll backward to index 10 (visible 10..13 -> backward lookahead 6..9).
            scrollToAndSettle(TAG_LIST, SCROLL_INDEX_TEN)
            val backwardDirection = tracker.currentDirection
            assertNotEquals(forwardDirection, backwardDirection)
            assertEquals(
                setOf("${PREFIX_REV}6", "${PREFIX_REV}7", "${PREFIX_REV}8", "${PREFIX_REV}9"),
                tracker.activePreloadKeys.map { it.itemKey }.toSet(),
            )
            for (idx in FORWARD_PRELOAD_RANGE) {
                assertTrue(gateQueues.getValue("$PREFIX_REV$idx")[0].isCancelled)
            }
            val step2Gates =
                BACKWARD_OVERLAP_RANGE.associateWith { idx ->
                    val model = "$PREFIX_REV$idx"
                    gateQueues.getValue(model)[fakeRequestManager.requestsFor(model).size - 1]
                }
            val rev6ReqCount = fakeRequestManager.requestsFor("${PREFIX_REV}6").size
            val rev7ReqCount = fakeRequestManager.requestsFor("${PREFIX_REV}7").size

            // Step backward to index 8 (4..7): keep 6..7 uncancelled, cancel only 8..9.
            scrollToAndSettle(TAG_LIST, SCROLL_INDEX_EIGHT)
            assertEquals(backwardDirection, tracker.currentDirection)
            assertEquals(
                setOf("${PREFIX_REV}4", "${PREFIX_REV}5", "${PREFIX_REV}6", "${PREFIX_REV}7"),
                tracker.activePreloadKeys.map { it.itemKey }.toSet(),
            )
            assertFalse(step2Gates.getValue(OVERLAP_IDX_SIX).isCancelled)
            assertFalse(step2Gates.getValue(OVERLAP_IDX_SEVEN).isCancelled)
            assertEquals(rev6ReqCount, fakeRequestManager.requestsFor("${PREFIX_REV}6").size)
            assertEquals(rev7ReqCount, fakeRequestManager.requestsFor("${PREFIX_REV}7").size)
            assertTrue(step2Gates.getValue(CANCEL_IDX_EIGHT).isCancelled)
            assertTrue(step2Gates.getValue(CANCEL_IDX_NINE).isCancelled)
        }

    @Test
    fun lazyListPreloader_thumbnailBuilder_preloadsAndCancelsCoordinatedRequests() =
        runGlideComposeTest {
            val data = List(ITEM_COUNT) { index -> "$PREFIX_COORD$index" }
            val thumbGates =
                data.associateWith { fakeRequestManager.gate("$PREFIX_COORD_THUMB$it") }
            val fullGates = data.associateWith { fakeRequestManager.gate(it) }
            val thumbImage = TestPlatformImageFactory.createSolid(THUMB_W, THUMB_H, COLOR_GRAY)
            val fullImage = TestPlatformImageFactory.createSolid(PRELOAD_W, PRELOAD_H, COLOR_BLUE)

            setContent { CoordinatedThumbnailListHost(data) }
            settleFrames()

            val item4 = "${PREFIX_COORD}4"
            val item5 = "${PREFIX_COORD}5"
            assertThumbnailRequestOptions(item4)

            thumbGates.getValue(item4).complete(thumbImage)
            settleFrames()
            assertFalse(fullGates.getValue(item4).isCancelled)

            fullGates.getValue(item4).complete(fullImage)
            settleFrames()
            assertTrue(isCachedWithCropAndData("$PREFIX_COORD_THUMB$item4"))
            assertTrue(isCachedWithCropAndData(item4))

            scrollToAndSettle(TAG_LIST, SCROLL_INDEX_FIVE)
            assertTrue(thumbGates.getValue(item5).isCancelled)
            assertTrue(fullGates.getValue(item5).isCancelled)
        }

    @Test
    fun lazyListPreloader_coordinatedThumbWhenPrimaryFails_releasesFromActiveResources() =
        runGlideComposeTest {
            val data = List(ITEM_COUNT) { index -> "$PREFIX_COORD$index" }
            val thumbGates =
                data.associateWith { fakeRequestManager.gate("$PREFIX_COORD_THUMB$it") }
            val fullGates = data.associateWith { fakeRequestManager.gate(it) }
            val thumbImage = TestPlatformImageFactory.createSolid(THUMB_W, THUMB_H, COLOR_GRAY)

            setContent { CoordinatedThumbnailListHost(data) }
            settleFrames()

            val item4 = "${PREFIX_COORD}4"
            val thumbModel = "$PREFIX_COORD_THUMB$item4"
            val thumbKey = engineKeyWithCrop(thumbModel)

            thumbGates.getValue(item4).complete(thumbImage)
            settleFrames()
            assertNotNull(fakeRequestManager.glideCore.engine.activeResources.get(thumbKey))

            fullGates.getValue(item4).fail()
            settleFrames()

            assertNull(fakeRequestManager.glideCore.engine.activeResources.get(thumbKey))
            assertTrue(isCachedWithCropAndData(thumbModel))

            fakeRequestManager.glideCore.clearMemory()
            assertFalse(isCachedWithCropAndData(thumbModel))
        }

    @Test
    fun lazyListPreloader_coordinatedThumbAndErrorBothFail_releasesFromActiveResources() =
        runGlideComposeTest {
            val data = List(ITEM_COUNT) { index -> "$PREFIX_COORD$index" }
            val thumbGates =
                data.associateWith { fakeRequestManager.gate("$PREFIX_COORD_THUMB$it") }
            val fullGates = data.associateWith { fakeRequestManager.gate(it) }
            val errorGates = data.associateWith { fakeRequestManager.gate("$PREFIX_COORD_ERR$it") }
            val thumbImage = TestPlatformImageFactory.createSolid(THUMB_W, THUMB_H, COLOR_GRAY)

            setContent { CoordinatedThumbnailListHost(data, errorPrefix = PREFIX_COORD_ERR) }
            settleFrames()

            val item4 = "${PREFIX_COORD}4"
            val thumbModel = "$PREFIX_COORD_THUMB$item4"
            val thumbKey = engineKeyWithCrop(thumbModel)

            thumbGates.getValue(item4).complete(thumbImage)
            settleFrames()
            fullGates.getValue(item4).fail()
            settleFrames()
            assertTrue(errorGates.getValue(item4).isStarted)
            assertNotNull(fakeRequestManager.glideCore.engine.activeResources.get(thumbKey))

            errorGates.getValue(item4).fail()
            settleFrames()

            assertNull(fakeRequestManager.glideCore.engine.activeResources.get(thumbKey))
            assertTrue(isCachedWithCropAndData(thumbModel))

            fakeRequestManager.glideCore.clearMemory()
            assertFalse(isCachedWithCropAndData(thumbModel))
        }

    @Test
    fun lazyListPreloader_glideCoreShutdown_cancelsInFlightCoordinatedPreloads() =
        runGlideComposeTest {
            val data = List(ITEM_COUNT) { index -> "$PREFIX_COORD$index" }
            val thumbGates =
                data.associateWith { fakeRequestManager.gate("$PREFIX_COORD_THUMB$it") }
            val fullGates = data.associateWith { fakeRequestManager.gate(it) }
            val thumbImage = TestPlatformImageFactory.createSolid(THUMB_W, THUMB_H, COLOR_GRAY)

            setContent { CoordinatedThumbnailListHost(data) }
            settleFrames()

            val item4 = "${PREFIX_COORD}4"
            val item5 = "${PREFIX_COORD}5"
            val thumbKey = engineKeyWithCrop("$PREFIX_COORD_THUMB$item4")

            thumbGates.getValue(item4).complete(thumbImage)
            settleFrames()
            assertNotNull(fakeRequestManager.glideCore.engine.activeResources.get(thumbKey))

            fakeRequestManager.glideCore.shutdown()
            settleFrames()

            assertTrue(fullGates.getValue(item4).isCancelled)
            assertTrue(thumbGates.getValue(item5).isCancelled)
            assertTrue(fullGates.getValue(item5).isCancelled)
            assertEquals(0, fakeRequestManager.glideCore.engine.activeJobCount)
            assertNull(fakeRequestManager.glideCore.engine.activeResources.get(thumbKey))
        }

    @Test
    fun lazyGridPreloader_errorNullFallbackAndSizeMultiplier_warmMemoryCache() =
        runGlideComposeTest {
            val data = List(ITEM_COUNT) { index -> "$PREFIX_ERR_GRID$index" }
            seedGridBranchBehaviors(data)

            setContent { CoordinatedGridBranchHost(data) }
            settleFrames()

            assertTrue(
                fakeRequestManager.isInMemoryCache(
                    fakeRequestManager.load(MODEL_GRID_ERR).override(PRELOAD_W, PRELOAD_H)
                )
            )
            assertTrue(
                fakeRequestManager.isInMemoryCache(
                    fakeRequestManager
                        .load(MODEL_GRID_MULT)
                        .override(PRELOAD_W, PRELOAD_H)
                        .sizeMultiplier(THUMB_MULT)
                )
            )
            assertTrue(
                fakeRequestManager.isInMemoryCache(
                    fakeRequestManager.load(MODEL_GRID_MULT).override(PRELOAD_W, PRELOAD_H)
                )
            )

            scrollToAndSettle(TAG_GRID, SCROLL_INDEX_TEN)
            scrollToAndSettle(TAG_GRID, SCROLL_INDEX_EIGHT)
            assertTrue(
                fakeRequestManager.isInMemoryCache(
                    fakeRequestManager.load(MODEL_GRID_FALLBACK).override(PRELOAD_W, PRELOAD_H)
                )
            )
        }

    @Composable
    private fun CoordinatedThumbnailListHost(data: List<String>, errorPrefix: String? = null) {
        val listState = rememberLazyListState()
        rememberGlideLazyListPreloader(
            state = listState,
            data = data,
            preloadSize = GlideSize(PRELOAD_W, PRELOAD_H),
            maxPreload = MAX_PRELOAD_TWO,
        ) { item, builder ->
            val withThumb =
                builder
                    .load(item)
                    .centerCrop()
                    .diskCacheStrategy(CoreDiskCacheStrategy.DATA)
                    .thumbnail("$PREFIX_COORD_THUMB$item")
            if (errorPrefix != null) withThumb.error("$errorPrefix$item") else withThumb
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.size(LIST_WIDTH_DP.dp, VIEWPORT_HEIGHT_DP.dp).testTag(TAG_LIST),
        ) {
            items(data.size, key = { data[it] }) {
                Box(modifier = Modifier.fillMaxWidth().height(ITEM_HEIGHT_DP.dp))
            }
        }
    }

    @Composable
    private fun CoordinatedGridBranchHost(data: List<String>) {
        val gridState = rememberLazyGridState()
        rememberGlideLazyGridPreloader(
            state = gridState,
            data = data,
            preloadSize = GlideSize(PRELOAD_W, PRELOAD_H),
            maxPreload = MAX_PRELOAD_TWO,
        ) { item, builder ->
            when (item) {
                "${PREFIX_ERR_GRID}6" -> builder.load(null).fallback(MODEL_GRID_FALLBACK)
                "${PREFIX_ERR_GRID}9" -> builder.load(MODEL_GRID_MULT).thumbnail(THUMB_MULT)
                else -> builder.load(item).error(MODEL_GRID_ERR)
            }
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(GRID_COLUMNS),
            state = gridState,
            modifier = Modifier.size(GRID_WIDTH_DP.dp, VIEWPORT_HEIGHT_DP.dp).testTag(TAG_GRID),
        ) {
            items(count = data.size, key = { data[it] }) {
                Box(modifier = Modifier.fillMaxWidth().height(ITEM_HEIGHT_DP.dp))
            }
        }
    }

    private fun GlideComposeTestScope.seedGridBranchBehaviors(data: List<String>) {
        val errImg = TestPlatformImageFactory.createSolid(PRELOAD_W, PRELOAD_H, COLOR_RED)
        val fbImg = TestPlatformImageFactory.createSolid(PRELOAD_W, PRELOAD_H, COLOR_GREEN)
        val multImg = TestPlatformImageFactory.createSolid(PRELOAD_W, PRELOAD_H, COLOR_BLUE)
        for (item in data) {
            fakeRequestManager.fail(item)
        }
        fakeRequestManager.succeed(MODEL_GRID_ERR, errImg)
        fakeRequestManager.succeed(MODEL_GRID_FALLBACK, fbImg)
        fakeRequestManager.succeed(MODEL_GRID_MULT, multImg)
    }

    private fun GlideComposeTestScope.assertThumbnailRequestOptions(item: String) {
        val thumbReq = fakeRequestManager.requestsFor("$PREFIX_COORD_THUMB$item").single()
        assertEquals(GlideSize(PRELOAD_W, PRELOAD_H), thumbReq.size)
        assertEquals(
            CoreDownsampleStrategy.CENTER_OUTSIDE,
            thumbReq.config.options.get(CoreDownsampleStrategy.OPTION),
        )
        assertEquals(CoreDiskCacheStrategy.DATA, thumbReq.config.diskCacheStrategy)
        assertEquals(CorePriority.HIGH, thumbReq.config.priority)
        assertEquals(1, fakeRequestManager.requestsFor(item).size)
    }

    private fun GlideComposeTestScope.isCachedWithCropAndData(model: Any?): Boolean =
        fakeRequestManager.isInMemoryCache(
            fakeRequestManager
                .load(model)
                .override(PRELOAD_W, PRELOAD_H)
                .centerCrop()
                .diskCacheStrategy(CoreDiskCacheStrategy.DATA)
        )

    private fun GlideComposeTestScope.engineKeyWithCrop(model: Any): CoreEngineKey {
        val config =
            fakeRequestManager
                .load(model)
                .override(PRELOAD_W, PRELOAD_H)
                .centerCrop()
                .diskCacheStrategy(CoreDiskCacheStrategy.DATA)
                .config
        return CoreEngineKey(
            model = model,
            signature = config.signature,
            width = PRELOAD_W,
            height = PRELOAD_H,
            resourceClass = Any::class,
            transcodeClass = PlatformImage::class,
            transformations = config.transformations,
            options = config.options,
        )
    }

    @Composable
    private fun mutableListPreloadSection(items: List<String>): PreloadWindowTracker<String> =
        listPreloadSection(items = items, maxPreload = MAX_PRELOAD_THREE, useItemKeys = false)

    @Composable
    private fun listPreloadSection(
        items: List<String>,
        maxPreload: Int,
        useItemKeys: Boolean = true,
    ): PreloadWindowTracker<String> {
        val listState = rememberLazyListState()
        val tracker =
            rememberGlideLazyListPreloader(
                state = listState,
                data = items,
                preloadSize = GlideSize(PRELOAD_W, PRELOAD_H),
                maxPreload = maxPreload,
                keyProvider = { item, _ -> item },
            ) { item, builder ->
                builder.load(item)
            }
        LazyColumn(
            state = listState,
            modifier = Modifier.size(LIST_WIDTH_DP.dp, VIEWPORT_HEIGHT_DP.dp).testTag(TAG_LIST),
        ) {
            if (useItemKeys) {
                items(items.size, key = { items[it] }) {
                    Box(modifier = Modifier.fillMaxWidth().height(ITEM_HEIGHT_DP.dp))
                }
            } else {
                items(items.size) {
                    Box(modifier = Modifier.fillMaxWidth().height(ITEM_HEIGHT_DP.dp))
                }
            }
        }
        return tracker
    }

    private fun GlideComposeTestScope.enqueueGateQueues(
        models: List<String>
    ): Map<String, List<ControlledLoadGate>> =
        models.associateWith { model ->
            val gates = List(GATE_QUEUE_SIZE) { ControlledLoadGate() }
            fakeRequestManager.enqueueBehavior(
                model,
                *gates.map { FakeRequestBehavior.Gated(it) }.toTypedArray(),
            )
            gates
        }

    private fun GlideComposeTestScope.gateAllModels(
        models: List<String>
    ): Map<String, ControlledLoadGate> = models.associateWith { fakeRequestManager.gate(it) }

    private suspend fun GlideComposeTestScope.settleFrames() {
        mainClock.advanceTimeByFrame()
        waitForIdle()
        advanceUntilRequestIdle()
    }

    private suspend fun GlideComposeTestScope.scrollToAndSettle(tag: String, index: Int) {
        onNodeWithTag(tag).performScrollToIndex(index)
        settleFrames()
    }

    private companion object {
        private const val VIEWPORT_HEIGHT_DP = 100
        private const val ITEM_HEIGHT_DP = 28
        private const val LIST_WIDTH_DP = 120
        private const val GRID_WIDTH_DP = 160

        private const val PRELOAD_W = 128
        private const val PRELOAD_H = 96
        private const val THUMB_W = 32
        private const val THUMB_H = 24
        private const val THUMB_MULT = 0.5f
        private const val COLOR_GRAY = 0xFF888888.toInt()
        private const val COLOR_BLUE = 0xFF0000FF.toInt()
        private const val COLOR_RED = 0xFFFF0000.toInt()
        private const val COLOR_GREEN = 0xFF00FF00.toInt()

        private const val ITEM_COUNT = 20
        private const val GRID_ITEM_COUNT = 18
        private const val MUTATION_INITIAL_COUNT = 16
        private const val REVERSAL_ITEM_COUNT = 22

        private const val MAX_PRELOAD_TWO = 2
        private const val MAX_PRELOAD_THREE = 3
        private const val MAX_PRELOAD_FOUR = 4
        private const val HEADER_COUNT = 2
        private const val GROUP_SIZE = 2
        private const val GRID_COLUMNS = 2
        private const val SPAN_CYCLE = 3
        private const val SINGLE_SPAN = 1

        private const val SCROLL_INDEX_FIVE = 5
        private const val SCROLL_INDEX_SIX = 6
        private const val SCROLL_INDEX_EIGHT = 8
        private const val SCROLL_INDEX_TEN = 10
        private const val SCROLL_INDEX_TWELVE = 12
        private const val SWAP_LOW_INDEX = 4
        private const val SWAP_HIGH_INDEX = 10
        private const val GATE_QUEUE_SIZE = 3
        private const val OVERLAP_IDX_SIX = 6
        private const val OVERLAP_IDX_SEVEN = 7
        private const val CANCEL_IDX_EIGHT = 8
        private const val CANCEL_IDX_NINE = 9
        private val FORWARD_PRELOAD_RANGE = 16..19
        private val BACKWARD_OVERLAP_RANGE = 6..9

        private const val TAG_LIST = "preload-lazy-list"
        private const val TAG_GRID = "preload-lazy-grid"

        private const val PREFIX_LIST = "preload://list/"
        private const val PREFIX_HEADER = "preload://header-data/"
        private const val PREFIX_HEADER_ROW = "preload://header-row/"
        private const val PREFIX_MAPPED = "preload://mapped/"
        private const val PREFIX_GRID = "preload://grid/"
        private const val PREFIX_MUT = "preload://mut/"
        private const val PREFIX_REV = "preload://rev/"
        private const val PREFIX_COORD = "preload://coord/"
        private const val PREFIX_COORD_THUMB = "thumb:"
        private const val PREFIX_COORD_ERR = "err:"
        private const val PREFIX_ERR_GRID = "preload://err-grid/"
        private const val MODEL_GRID_ERR = "preload://grid-error"
        private const val MODEL_GRID_FALLBACK = "preload://grid-fallback"
        private const val MODEL_GRID_MULT = "preload://grid-mult"
        private const val PREPEND_ITEM_A = "preload://prepended-a"
        private const val PREPEND_ITEM_B = "preload://prepended-b"
    }
}
