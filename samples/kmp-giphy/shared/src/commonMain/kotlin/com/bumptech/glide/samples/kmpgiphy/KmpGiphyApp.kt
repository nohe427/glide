@file:Suppress("MatchingDeclarationName", "TooManyFunctions")

package com.bumptech.glide.samples.kmpgiphy

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bumptech.glide.compose.CrossFade
import com.bumptech.glide.compose.GlideImage
import com.bumptech.glide.compose.GlideRequestBuilder
import com.bumptech.glide.compose.GlideRequestManager
import com.bumptech.glide.compose.GlideSize
import com.bumptech.glide.compose.LocalGlideRequestManager
import com.bumptech.glide.compose.RequestState
import com.bumptech.glide.compose.glideRequestOptions
import com.bumptech.glide.compose.rememberGlideLazyListPreloader
import com.bumptech.glide.compose.resources.ProvideGlideResourcesRequestManager
import com.bumptech.glide.compose.resources.placeholder
import com.bumptech.glide.samples.kmpgiphy.data.GiphyApi
import com.bumptech.glide.samples.kmpgiphy.data.GiphyRequestStats
import com.bumptech.glide.samples.kmpgiphy.data.GiphyRequestTracker
import com.bumptech.glide.samples.kmpgiphy.data.GiphyResult
import com.bumptech.glide.samples.kmpgiphy.data.createGiphyGlideCore
import com.bumptech.glide.samples.kmpgiphy.data.createGiphyOfflineHttpClient
import com.bumptech.glide.samples.kmpgiphy.data.rememberGiphyPlatformContext
import com.bumptech.glide.samples.kmpgiphy.resources.Res
import com.bumptech.glide.samples.kmpgiphy.resources.giphy_badge_raster
import com.bumptech.glide.samples.kmpgiphy.resources.giphy_error_placeholder
import com.bumptech.glide.samples.kmpgiphy.resources.giphy_loading_placeholder
import com.bumptech.glide.samples.kmpgiphy.ui.FullscreenGifPlayer
import com.bumptech.glide.samples.kmpgiphy.ui.GiphyActionPillButton
import com.bumptech.glide.samples.kmpgiphy.ui.GiphyCacheControlsState
import com.bumptech.glide.samples.kmpgiphy.ui.GiphyFormatBadge
import com.bumptech.glide.samples.kmpgiphy.ui.GiphyPalette
import com.bumptech.glide.samples.kmpgiphy.ui.GiphyStatsAndCachePanel
import com.bumptech.glide.samples.kmpgiphy.ui.applyRootTestTagSemantics
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.yield

/** Stable `Modifier.testTag` constants for Compose UI testing of [KmpGiphyApp]. */
object KmpGiphyTestTags {
    const val ROOT: String = "kmp_giphy_root"
    const val SEARCH_INPUT: String = "kmp_giphy_search_input"
    const val SEARCH_CLEAR_BUTTON: String = "kmp_giphy_search_clear"
    const val CLEAR_ON_STOP_TOGGLE: String = "kmp_giphy_clear_on_stop_toggle"
    const val TRIM_MEMORY_BUTTON: String = "kmp_giphy_trim_memory"
    const val CLEAR_MEMORY_BUTTON: String = "kmp_giphy_clear_memory"
    const val STATS_BAR: String = "kmp_giphy_stats_bar"
    const val CACHE_ACTION_STATUS: String = "kmp_giphy_cache_action_status"
    const val FEED_LIST: String = "kmp_giphy_feed_list"
    const val FEED_EMPTY_STATE: String = "kmp_giphy_feed_empty"
    const val FULLSCREEN_SCREEN: String = "kmp_giphy_fullscreen_screen"
    const val FULLSCREEN_BACK_BUTTON: String = "kmp_giphy_fullscreen_back"
    const val FULLSCREEN_SUBCOMPOSITION: String = "kmp_giphy_fullscreen_subcomposition"
    const val FULLSCREEN_STATE_LOADING: String = "kmp_giphy_fullscreen_state_loading"
    const val FULLSCREEN_THUMBNAIL_PREVIEW: String = "kmp_giphy_fullscreen_thumbnail_preview"
    const val FULLSCREEN_STATE_SUCCESS: String = "kmp_giphy_fullscreen_state_success"
    const val FULLSCREEN_STATE_FAILURE: String = "kmp_giphy_fullscreen_state_failure"
    const val FULLSCREEN_PAUSE_RESUME_BUTTON: String = "kmp_giphy_fullscreen_pause_resume"
    const val FULLSCREEN_RESTART_BUTTON: String = "kmp_giphy_fullscreen_restart"
    const val FULLSCREEN_ANIMATION_STATUS: String = "kmp_giphy_fullscreen_animation_status"
    const val FULLSCREEN_FRAME_INDICATOR: String = "kmp_giphy_fullscreen_frame_indicator"
    const val FULLSCREEN_ANIMATED_IMAGE: String = "kmp_giphy_fullscreen_animated_image"
    const val COMPOSE_RESOURCES_CARD: String = "kmp_giphy_compose_resources_card"
    const val COMPOSE_RESOURCE_LOGO: String = "kmp_giphy_compose_resource_logo"
    const val COMPOSE_RESOURCE_STATUS: String = "kmp_giphy_compose_resource_status"

    fun filterPill(label: String): String = "kmp_giphy_filter_${label.lowercase()}"

    fun feedItem(id: String): String = "kmp_giphy_item_$id"

    fun feedItemImage(id: String): String = "kmp_giphy_item_image_$id"

    fun feedItemBadge(id: String): String = "kmp_giphy_item_badge_$id"
}

private data class GiphyFilterPreset(val label: String, val query: String)

private val GIPHY_FILTER_PRESETS =
    listOf(
        GiphyFilterPreset(label = "All", query = ""),
        GiphyFilterPreset(label = "Loop", query = "loop"),
        GiphyFilterPreset(label = "Disposal", query = "disposal"),
        GiphyFilterPreset(label = "Broken", query = "broken"),
    )

private const val FEED_THUMB_WIDTH_PX = 200
private const val FEED_THUMB_HEIGHT_PX = 140
private const val FEED_IMAGE_HEIGHT_DP = 104
private const val LOGO_SIZE_PX = 64
private const val LOGO_SIZE_DP = 28
private const val PRELOAD_AHEAD_COUNT = 4
private const val FEED_CROSSFADE_MS = 140
private const val MEMORY_STATS_SETTLE_DELAY_MS = 32L
private const val CARD_CORNER_DP = 10
private const val INNER_CORNER_DP = 8
private const val SEARCH_INPUT_SIZE_SP = 13
private const val TITLE_SIZE_SP = 18
private const val SUBTITLE_SIZE_SP = 12
private const val CARD_TITLE_SIZE_SP = 14
private const val CARD_META_SIZE_SP = 11
private const val VISIBLE_INDEX_LOW_MASK = 0xFFFF_FFFFL
private val FEED_PRELOAD_SIZE = GlideSize(FEED_THUMB_WIDTH_PX, FEED_THUMB_HEIGHT_PX)

/**
 * Multiplatform Giphy sample demonstrating `:glide-core` (`CoreGifDecoder`, `GiphyModelLoader`),
 * `:glide-ktor` (`MockEngine`), `:glide-compose` (`GlideImage`, `GlideSubcomposition`,
 * `rememberGlideLazyListPreloader`, `AnimatedImagePainter`, `GlideLifecycleState`, `CrossFade`),
 * and `:glide-compose-resources` (`ProvideGlideResourcesRequestManager`, `placeholder`).
 */
@Composable
fun KmpGiphyApp(
    requestManager: GlideRequestManager? = null,
    tracker: GiphyRequestTracker = remember { GiphyRequestTracker() },
    initialFeed: List<GiphyResult> = remember { GiphyApi.defaultTrendingCatalog() },
    modifier: Modifier = Modifier,
) {
    val requestStats by tracker.stats.collectAsState()

    if (LocalInspectionMode.current && requestManager == null) {
        ProvideGlideResourcesRequestManager(
            glideCoreFactory = { error("GlideCore must not be initialized in LocalInspectionMode") }
        ) {
            KmpGiphyContent(
                initialFeed = initialFeed,
                requestManager = null,
                requestStats = requestStats,
                modifier = modifier,
            )
        }
    } else {
        val baseManager = rememberEffectiveRequestManager(requestManager, tracker)
        ProvideGlideResourcesRequestManager(
            glideCore = baseManager.glideCore,
            defaultConfig = baseManager.defaultConfig,
        ) {
            val providedManager = LocalGlideRequestManager.current ?: baseManager
            KmpGiphyContent(
                initialFeed = initialFeed,
                requestManager = providedManager,
                requestStats = requestStats,
                modifier = modifier,
            )
        }
    }
}

@Composable
private fun rememberEffectiveRequestManager(
    injectedManager: GlideRequestManager?,
    tracker: GiphyRequestTracker,
): GlideRequestManager {
    val platformContext = rememberGiphyPlatformContext()
    val ownedManager =
        remember(injectedManager, platformContext, tracker) {
            if (injectedManager != null) {
                null
            } else {
                val client = createGiphyOfflineHttpClient(tracker = tracker)
                val core =
                    createGiphyGlideCore(
                        platformContext = platformContext,
                        httpClient = client,
                        closeClientOnShutdown = true,
                    )
                GlideRequestManager(core)
            }
        }
    DisposableEffect(ownedManager) { onDispose { ownedManager?.glideCore?.shutdown() } }
    return injectedManager ?: requireNotNull(ownedManager)
}

@Composable
private fun KmpGiphyContent(
    initialFeed: List<GiphyResult>,
    requestManager: GlideRequestManager?,
    requestStats: GiphyRequestStats,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    var searchQuery by remember { mutableStateOf("") }
    var clearOnStopEnabled by remember { mutableStateOf(true) }
    var selectedItem by remember { mutableStateOf<GiphyResult?>(null) }

    val filteredFeed = rememberFilteredFeed(searchQuery = searchQuery, initialFeed = initialFeed)
    val cacheState =
        remember(requestManager) {
            GiphyCacheControlsState(requestManager?.glideCore?.memoryCache?.currentSize ?: 0L)
        }
    val activePreloadCount =
        rememberActiveFeedPreloadCount(
            requestManager = requestManager,
            listState = listState,
            items = filteredFeed,
            clearOnStopEnabled = clearOnStopEnabled,
        )

    RefreshMemoryStatsEffect(
        requestManager = requestManager,
        totalRequests = requestStats.totalRequests,
        activePreloadCount = activePreloadCount,
        selectedItem = selectedItem,
        cacheState = cacheState,
    )
    ResetFeedScrollOnSearchEffect(listState = listState, searchQuery = searchQuery)

    Box(
        modifier =
            modifier
                .fillMaxSize()
                .background(GiphyPalette.SurfaceBackground)
                .padding(8.dp)
                .applyRootTestTagSemantics()
                .testTag(KmpGiphyTestTags.ROOT)
    ) {
        GiphyScreenRouter(
            selectedItem = selectedItem,
            filteredFeed = filteredFeed,
            listState = listState,
            searchQuery = searchQuery,
            onSearchQueryChange = { searchQuery = it },
            clearOnStopEnabled = clearOnStopEnabled,
            onToggleClearOnStop = { clearOnStopEnabled = !clearOnStopEnabled },
            requestStats = requestStats,
            activePreloadCount = activePreloadCount,
            cacheState = cacheState,
            requestManager = requestManager,
            onSelectItem = { item ->
                cacheState.refresh(requestManager)
                selectedItem = item
            },
            onCloseFullscreen = {
                cacheState.refresh(requestManager)
                selectedItem = null
            },
        )
    }
}

@Composable
private fun rememberFilteredFeed(
    searchQuery: String,
    initialFeed: List<GiphyResult>,
): List<GiphyResult> =
    remember(searchQuery, initialFeed) {
        if (searchQuery.isBlank()) {
            initialFeed
        } else {
            GiphyApi.search(query = searchQuery, catalog = initialFeed).data
        }
    }

@Composable
private fun ResetFeedScrollOnSearchEffect(listState: LazyListState, searchQuery: String) {
    LaunchedEffect(searchQuery) { listState.scrollToItem(0) }
}

@Composable
@Suppress("LongParameterList")
private fun GiphyScreenRouter(
    selectedItem: GiphyResult?,
    filteredFeed: List<GiphyResult>,
    listState: LazyListState,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    clearOnStopEnabled: Boolean,
    onToggleClearOnStop: () -> Unit,
    requestStats: GiphyRequestStats,
    activePreloadCount: Int,
    cacheState: GiphyCacheControlsState,
    requestManager: GlideRequestManager?,
    onSelectItem: (GiphyResult) -> Unit,
    onCloseFullscreen: () -> Unit,
) {
    if (selectedItem == null) {
        GiphyFeedScreen(
            filteredFeed = filteredFeed,
            listState = listState,
            searchQuery = searchQuery,
            onSearchQueryChange = onSearchQueryChange,
            clearOnStopEnabled = clearOnStopEnabled,
            onToggleClearOnStop = onToggleClearOnStop,
            requestStats = requestStats,
            activePreloadCount = activePreloadCount,
            cacheState = cacheState,
            requestManager = requestManager,
            onItemSelected = onSelectItem,
        )
    } else {
        FullscreenGifPlayer(
            item = selectedItem,
            requestManager = requestManager,
            requestStats = requestStats,
            activePreloadCount = activePreloadCount,
            clearOnStopEnabled = clearOnStopEnabled,
            cacheState = cacheState,
            onBack = onCloseFullscreen,
        )
    }
}

@Composable
private fun RefreshMemoryStatsEffect(
    requestManager: GlideRequestManager?,
    totalRequests: Int,
    activePreloadCount: Int,
    selectedItem: GiphyResult?,
    cacheState: GiphyCacheControlsState,
) {
    LaunchedEffect(requestManager, totalRequests, activePreloadCount, selectedItem) {
        cacheState.refresh(requestManager)
        if (requestManager != null && totalRequests > 0) {
            withFrameNanos { cacheState.refresh(requestManager) }
            delay(MEMORY_STATS_SETTLE_DELAY_MS)
            cacheState.refresh(requestManager)
        }
    }
}

@Composable
internal fun rememberActiveFeedPreloadCount(
    requestManager: GlideRequestManager?,
    listState: LazyListState,
    items: List<GiphyResult>,
    clearOnStopEnabled: Boolean,
): Int {
    if (requestManager == null || LocalInspectionMode.current) {
        return 0
    }
    val keyProvider = remember { { item: GiphyResult, _: Int -> item.id } }
    val requestBuilderTransform =
        remember(clearOnStopEnabled) {
            { item: GiphyResult, builder: GlideRequestBuilder ->
                builder.load(item).centerCrop().clearOnStop(clearOnStopEnabled)
            }
        }
    val tracker =
        rememberGlideLazyListPreloader(
            state = listState,
            data = items,
            preloadSize = FEED_PRELOAD_SIZE,
            maxPreload = PRELOAD_AHEAD_COUNT,
            keyProvider = keyProvider,
            requestManager = requestManager,
            requestBuilderTransform = requestBuilderTransform,
        )
    var activePreloadCount by remember(tracker) { mutableIntStateOf(tracker.activePreloadCount) }
    SideEffect {
        val current = tracker.activePreloadCount
        if (activePreloadCount != current) {
            activePreloadCount = current
        }
    }
    LaunchedEffect(tracker, listState) {
        snapshotFlow { visibleIndexBoundsKey(listState) }
            .distinctUntilChanged()
            .collect {
                yield()
                val current = tracker.activePreloadCount
                if (activePreloadCount != current) {
                    activePreloadCount = current
                }
            }
    }
    return activePreloadCount
}

private fun visibleIndexBoundsKey(listState: LazyListState): Long {
    val visibleItems = listState.layoutInfo.visibleItemsInfo
    if (visibleItems.isEmpty()) {
        return -1L
    }
    var minIndex = Int.MAX_VALUE
    var maxIndex = Int.MIN_VALUE
    for (i in visibleItems.indices) {
        val index = visibleItems[i].index
        if (index < minIndex) minIndex = index
        if (index > maxIndex) maxIndex = index
    }
    return (minIndex.toLong() shl Int.SIZE_BITS) or (maxIndex.toLong() and VISIBLE_INDEX_LOW_MASK)
}

@Composable
@Suppress("LongParameterList")
private fun GiphyFeedScreen(
    filteredFeed: List<GiphyResult>,
    listState: LazyListState,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    clearOnStopEnabled: Boolean,
    onToggleClearOnStop: () -> Unit,
    requestStats: GiphyRequestStats,
    activePreloadCount: Int,
    cacheState: GiphyCacheControlsState,
    requestManager: GlideRequestManager?,
    onItemSelected: (GiphyResult) -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        GiphyFeedHeader(
            searchQuery = searchQuery,
            onSearchQueryChange = onSearchQueryChange,
            clearOnStopEnabled = clearOnStopEnabled,
            onToggleClearOnStop = onToggleClearOnStop,
            requestStats = requestStats,
            activePreloadCount = activePreloadCount,
            cacheState = cacheState,
            requestManager = requestManager,
        )
        Spacer(modifier = Modifier.height(8.dp))
        GiphyFeedList(
            items = filteredFeed,
            listState = listState,
            clearOnStopEnabled = clearOnStopEnabled,
            onItemSelected = onItemSelected,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
@Suppress("LongParameterList")
private fun GiphyFeedHeader(
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    clearOnStopEnabled: Boolean,
    onToggleClearOnStop: () -> Unit,
    requestStats: GiphyRequestStats,
    activePreloadCount: Int,
    cacheState: GiphyCacheControlsState,
    requestManager: GlideRequestManager?,
) {
    Column(
        modifier =
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(CARD_CORNER_DP.dp))
                .background(GiphyPalette.CardBackground)
                .border(1.dp, GiphyPalette.CardBorder, RoundedCornerShape(CARD_CORNER_DP.dp))
                .padding(8.dp)
    ) {
        GiphyBrandHeaderRow()
        Spacer(modifier = Modifier.height(6.dp))
        GiphySearchInputRow(searchQuery = searchQuery, onSearchQueryChange = onSearchQueryChange)
        Spacer(modifier = Modifier.height(6.dp))
        GiphyFilterPillsRow(searchQuery = searchQuery, onSelectFilter = onSearchQueryChange)
        Spacer(modifier = Modifier.height(6.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GiphyActionPillButton(
                label = if (clearOnStopEnabled) "Clear on Stop: ON" else "Clear on Stop: OFF",
                onClick = onToggleClearOnStop,
                testTag = KmpGiphyTestTags.CLEAR_ON_STOP_TOGGLE,
                backgroundColor =
                    if (clearOnStopEnabled) {
                        GiphyPalette.ActiveToggleColor
                    } else {
                        GiphyPalette.LoadingPlaceholderColor
                    },
                textColor =
                    if (clearOnStopEnabled) {
                        GiphyPalette.SurfaceBackground
                    } else {
                        GiphyPalette.PrimaryTextColor
                    },
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        GiphyStatsAndCachePanel(
            requestStats = requestStats,
            activePreloadCount = activePreloadCount,
            cacheState = cacheState,
            requestManager = requestManager,
        )
    }
}

@Composable
private fun GiphyBrandHeaderRow() {
    var logoState by remember { mutableStateOf<RequestState>(RequestState.Loading) }
    val statusText =
        when (val current = logoState) {
            RequestState.Loading -> "Compose Res: Loading..."
            is RequestState.Success -> "Compose Res: Loaded (${current.dataSource.name})"
            is RequestState.Failure -> "Compose Res: Failed"
        }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier =
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(INNER_CORNER_DP.dp))
                .background(GiphyPalette.SurfaceBackground)
                .border(1.dp, GiphyPalette.CardBorder, RoundedCornerShape(INNER_CORNER_DP.dp))
                .padding(6.dp)
                .testTag(KmpGiphyTestTags.COMPOSE_RESOURCES_CARD),
    ) {
        GlideImage(
            model = Res.drawable.giphy_badge_raster,
            contentDescription = "Giphy KMP sample badge",
            contentScale = ContentScale.Crop,
            loading = placeholder(Res.drawable.giphy_loading_placeholder),
            failure = placeholder(Res.drawable.giphy_error_placeholder),
            requestBuilderTransform = { builder -> builder.override(LOGO_SIZE_PX, LOGO_SIZE_PX) },
            onState = { logoState = it },
            modifier =
                Modifier.size(LOGO_SIZE_DP.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .testTag(KmpGiphyTestTags.COMPOSE_RESOURCE_LOGO),
        )
        Column(modifier = Modifier.weight(1f)) {
            BasicText(
                text = "Glide KMP Giphy",
                style =
                    TextStyle(
                        color = GiphyPalette.PrimaryTextColor,
                        fontSize = TITLE_SIZE_SP.sp,
                        fontWeight = FontWeight.Bold,
                    ),
            )
            BasicText(
                text = statusText,
                style =
                    TextStyle(
                        color = GiphyPalette.SecondaryTextColor,
                        fontSize = SUBTITLE_SIZE_SP.sp,
                    ),
                modifier = Modifier.testTag(KmpGiphyTestTags.COMPOSE_RESOURCE_STATUS),
            )
        }
    }
}

@Composable
private fun GiphySearchInputRow(searchQuery: String, onSearchQueryChange: (String) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(INNER_CORNER_DP.dp))
                .background(GiphyPalette.SurfaceBackground)
                .border(1.dp, GiphyPalette.CardBorder, RoundedCornerShape(INNER_CORNER_DP.dp))
                .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Box(modifier = Modifier.weight(1f)) {
            if (searchQuery.isEmpty()) {
                BasicText(
                    text = "Search GIFs (loop, disposal, broken)...",
                    style =
                        TextStyle(
                            color = GiphyPalette.SecondaryTextColor,
                            fontSize = SEARCH_INPUT_SIZE_SP.sp,
                        ),
                )
            }
            BasicTextField(
                value = searchQuery,
                onValueChange = onSearchQueryChange,
                singleLine = true,
                textStyle =
                    TextStyle(
                        color = GiphyPalette.PrimaryTextColor,
                        fontSize = SEARCH_INPUT_SIZE_SP.sp,
                    ),
                cursorBrush = SolidColor(GiphyPalette.AccentColor),
                modifier = Modifier.fillMaxWidth().testTag(KmpGiphyTestTags.SEARCH_INPUT),
            )
        }
        if (searchQuery.isNotEmpty()) {
            Spacer(modifier = Modifier.width(8.dp))
            GiphyActionPillButton(
                label = "Clear",
                onClick = { onSearchQueryChange("") },
                testTag = KmpGiphyTestTags.SEARCH_CLEAR_BUTTON,
                backgroundColor = GiphyPalette.ElevatedSurface,
                textColor = GiphyPalette.PrimaryTextColor,
            )
        }
    }
}

@Composable
private fun GiphyFilterPillsRow(searchQuery: String, onSelectFilter: (String) -> Unit) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
    ) {
        for (preset in GIPHY_FILTER_PRESETS) {
            val isSelected = searchQuery.trim().equals(preset.query, ignoreCase = true)
            GiphyActionPillButton(
                label = preset.label,
                onClick = { onSelectFilter(preset.query) },
                testTag = KmpGiphyTestTags.filterPill(preset.label),
                backgroundColor =
                    if (isSelected) {
                        GiphyPalette.AccentColor
                    } else {
                        GiphyPalette.ElevatedSurface
                    },
                textColor =
                    if (isSelected) {
                        GiphyPalette.SurfaceBackground
                    } else {
                        GiphyPalette.PrimaryTextColor
                    },
            )
        }
    }
}

@Composable
private fun GiphyFeedList(
    items: List<GiphyResult>,
    listState: LazyListState,
    clearOnStopEnabled: Boolean,
    onItemSelected: (GiphyResult) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) {
        Box(
            contentAlignment = Alignment.Center,
            modifier =
                modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(CARD_CORNER_DP.dp))
                    .background(GiphyPalette.CardBackground)
                    .testTag(KmpGiphyTestTags.FEED_EMPTY_STATE),
        ) {
            BasicText(
                text = "No GIFs matched your search.",
                style =
                    TextStyle(
                        color = GiphyPalette.SecondaryTextColor,
                        fontSize = CARD_TITLE_SIZE_SP.sp,
                    ),
            )
        }
    } else {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = modifier.fillMaxSize().testTag(KmpGiphyTestTags.FEED_LIST),
        ) {
            items(items = items, key = { it.id }) { item ->
                GiphyFeedCard(
                    item = item,
                    clearOnStopEnabled = clearOnStopEnabled,
                    onClick = { onItemSelected(item) },
                )
            }
        }
    }
}

@Composable
private fun GiphyFeedCard(item: GiphyResult, clearOnStopEnabled: Boolean, onClick: () -> Unit) {
    Column(
        modifier =
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(CARD_CORNER_DP.dp))
                .background(GiphyPalette.CardBackground)
                .border(1.dp, GiphyPalette.CardBorder, RoundedCornerShape(CARD_CORNER_DP.dp))
                .clickable(onClick = onClick)
                .padding(8.dp)
                .testTag(KmpGiphyTestTags.feedItem(item.id))
    ) {
        GiphyFeedCardThumbnail(item = item, clearOnStopEnabled = clearOnStopEnabled)
        Spacer(modifier = Modifier.height(6.dp))
        BasicText(
            text = item.title,
            style =
                TextStyle(
                    color = GiphyPalette.PrimaryTextColor,
                    fontSize = CARD_TITLE_SIZE_SP.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
        )
        val tagsText = if (item.tags.isEmpty()) "gif" else item.tags.joinToString(" | ")
        BasicText(
            text = "$tagsText (${item.images.fixedWidth.width}x${item.images.fixedWidth.height})",
            style =
                TextStyle(color = GiphyPalette.SecondaryTextColor, fontSize = CARD_META_SIZE_SP.sp),
        )
    }
}

@Composable
private fun GiphyFeedCardThumbnail(item: GiphyResult, clearOnStopEnabled: Boolean) {
    val requestOptions =
        remember(clearOnStopEnabled) { glideRequestOptions { clearOnStop(clearOnStopEnabled) } }
    Box(
        modifier =
            Modifier.fillMaxWidth()
                .height(FEED_IMAGE_HEIGHT_DP.dp)
                .clip(RoundedCornerShape(INNER_CORNER_DP.dp))
                .background(GiphyPalette.LoadingPlaceholderColor)
    ) {
        GlideImage(
            model = item,
            contentDescription = item.title,
            contentScale = ContentScale.Crop,
            loading = placeholder(Res.drawable.giphy_loading_placeholder),
            failure = placeholder(Res.drawable.giphy_error_placeholder),
            transition = CrossFade(durationMillis = FEED_CROSSFADE_MS),
            options = requestOptions,
            requestBuilderTransform = { builder ->
                builder.override(FEED_THUMB_WIDTH_PX, FEED_THUMB_HEIGHT_PX)
            },
            modifier = Modifier.fillMaxSize().testTag(KmpGiphyTestTags.feedItemImage(item.id)),
        )
        GiphyFormatBadge(
            label = if (item.isBroken) "BROKEN" else "GIF",
            backgroundColor =
                if (item.isBroken) GiphyPalette.ErrorBadgeColor else GiphyPalette.GifBadgeColor,
            modifier =
                Modifier.align(Alignment.TopEnd)
                    .padding(6.dp)
                    .testTag(KmpGiphyTestTags.feedItemBadge(item.id)),
        )
    }
}
