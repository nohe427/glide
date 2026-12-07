package com.bumptech.glide.samples.kmpflickr

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.bumptech.glide.compose.LocalGlideRequestManager
import com.bumptech.glide.compose.resources.ProvideGlideResourcesRequestManager
import com.bumptech.glide.samples.kmpflickr.api.FlickrFixtures
import com.bumptech.glide.samples.kmpflickr.api.FlickrPhoto
import com.bumptech.glide.samples.kmpflickr.api.FlickrRequestStats
import com.bumptech.glide.samples.kmpflickr.api.Query
import com.bumptech.glide.samples.kmpflickr.api.SearchQuery
import com.bumptech.glide.samples.kmpflickr.ui.EmptyCacheStats
import com.bumptech.glide.samples.kmpflickr.ui.FlickrBrowseState
import com.bumptech.glide.samples.kmpflickr.ui.FlickrColors
import com.bumptech.glide.samples.kmpflickr.ui.FlickrDisplayTab
import com.bumptech.glide.samples.kmpflickr.ui.FlickrEmptyState
import com.bumptech.glide.samples.kmpflickr.ui.FlickrHeaderActions
import com.bumptech.glide.samples.kmpflickr.ui.FlickrHeaderState
import com.bumptech.glide.samples.kmpflickr.ui.FlickrSearchHeader
import com.bumptech.glide.samples.kmpflickr.ui.FlickrStatusBanners
import com.bumptech.glide.samples.kmpflickr.ui.FullscreenPhotoView
import com.bumptech.glide.samples.kmpflickr.ui.KmpFlickrTestTags
import com.bumptech.glide.samples.kmpflickr.ui.MediumPhotoGrid
import com.bumptech.glide.samples.kmpflickr.ui.PhotoListView
import com.bumptech.glide.samples.kmpflickr.ui.SmallPhotoGrid
import com.bumptech.glide.samples.kmpflickr.ui.prefetchThumbnailsInBackground
import com.bumptech.glide.samples.kmpflickr.ui.previewPhotosForQuery
import kotlin.coroutines.cancellation.CancellationException

/**
 * Multiplatform Flickr sample application backed by `:glide-core`, `:glide-ktor`, `:glide-compose`,
 * and `:glide-compose-resources`.
 */
@Composable
fun KmpFlickrApp(
    client: FlickrSampleClient? = null,
    initialQuery: Query = SearchQuery(FlickrFixtures.DEFAULT_SEARCH_TERM).requireSafeOverQuality(),
    isOfflineByDefault: Boolean = true,
    enableBackgroundPrefetch: Boolean = false,
    modifier: Modifier = Modifier,
) {
    if (LocalInspectionMode.current && client == null) {
        ProvideGlideResourcesRequestManager(
            glideCoreFactory = { error("GlideCore must not be initialized in LocalInspectionMode") }
        ) {
            KmpFlickrAppContent(
                activeClient = null,
                initialQuery = initialQuery,
                isOfflineMode = isOfflineByDefault,
                canToggleOfflineMode = false,
                enableBackgroundPrefetch = false,
                onToggleOfflineMode = {},
                modifier = modifier,
            )
        }
        return
    }

    var offlineMode by remember(isOfflineByDefault) { mutableStateOf(isOfflineByDefault) }
    val ownedClient =
        if (client == null) {
            rememberOwnedFlickrClient(isOfflineMode = offlineMode)
        } else {
            null
        }
    val activeClient = client ?: requireNotNull(ownedClient)
    ProvideGlideResourcesRequestManager(
        glideCore = activeClient.requestManager.glideCore,
        defaultConfig = activeClient.requestManager.defaultConfig,
    ) {
        KmpFlickrAppContent(
            activeClient = activeClient,
            initialQuery = initialQuery,
            isOfflineMode = activeClient.isOfflineMode,
            canToggleOfflineMode = client == null,
            enableBackgroundPrefetch = enableBackgroundPrefetch,
            onToggleOfflineMode = {
                if (client == null) {
                    offlineMode = !offlineMode
                }
            },
            modifier = modifier,
        )
    }
}

@Composable
private fun rememberOwnedFlickrClient(isOfflineMode: Boolean): FlickrSampleClient {
    val platformContext = rememberFlickrPlatformContext()
    val ownedClient =
        remember(platformContext, isOfflineMode) {
            FlickrSampleClient.create(
                platformContext = platformContext,
                isOfflineMode = isOfflineMode,
            )
        }
    DisposableEffect(ownedClient) { onDispose { ownedClient.shutdown() } }
    return ownedClient
}

@Suppress("LongParameterList")
@Composable
private fun KmpFlickrAppContent(
    activeClient: FlickrSampleClient?,
    initialQuery: Query,
    isOfflineMode: Boolean,
    canToggleOfflineMode: Boolean,
    enableBackgroundPrefetch: Boolean,
    onToggleOfflineMode: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isPreview = LocalInspectionMode.current && activeClient == null
    val state =
        remember(initialQuery, isPreview) {
            FlickrBrowseState(
                initialQuery = initialQuery,
                initialPhotos = if (isPreview) previewPhotosForQuery(initialQuery) else emptyList(),
                initialCacheStats = activeClient?.cacheStats() ?: EmptyCacheStats,
            )
        }
    val (smallGridState, mediumGridState, listState) =
        key(state.resultsVersion) {
            Triple(rememberLazyGridState(), rememberLazyGridState(), rememberLazyListState())
        }
    val requestStats by collectRequestStats(activeClient)

    FlickrSideEffects(
        activeClient = activeClient,
        state = state,
        isPreview = isPreview,
        enableBackgroundPrefetch = enableBackgroundPrefetch,
        requestStats = requestStats,
    )
    FlickrScreenBody(
        activeClient = activeClient,
        state = state,
        isOfflineMode = isOfflineMode,
        canToggleOfflineMode = canToggleOfflineMode,
        requestStats = requestStats,
        onToggleOfflineMode = onToggleOfflineMode,
        smallGridState = smallGridState,
        mediumGridState = mediumGridState,
        listState = listState,
        modifier = modifier,
    )
}

@Suppress("LongParameterList")
@Composable
private fun FlickrScreenBody(
    activeClient: FlickrSampleClient?,
    state: FlickrBrowseState,
    isOfflineMode: Boolean,
    canToggleOfflineMode: Boolean,
    requestStats: FlickrRequestStats,
    onToggleOfflineMode: () -> Unit,
    smallGridState: LazyGridState,
    mediumGridState: LazyGridState,
    listState: LazyListState,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier =
            modifier
                .fillMaxSize()
                .background(FlickrColors.SurfaceBackground)
                .padding(12.dp)
                .testTag(KmpFlickrTestTags.ROOT)
    ) {
        val currentSelection = state.selectedPhoto
        if (currentSelection != null) {
            FullscreenPhotoView(
                photo = currentSelection,
                cacheStats = state.cacheStats,
                requestStats = requestStats,
                onBack = {
                    state.selectedPhoto = null
                    state.refreshCacheStats(activeClient)
                },
                onClearMemory = {
                    activeClient?.clearMemory()
                    state.refreshCacheStats(activeClient)
                },
                onImageStateChanged = { state.refreshCacheStats(activeClient) },
            )
        } else {
            FlickrBrowseScaffold(
                activeClient = activeClient,
                state = state,
                isOfflineMode = isOfflineMode,
                canToggleOfflineMode = canToggleOfflineMode,
                requestStats = requestStats,
                onToggleOfflineMode = {
                    state.selectedPhoto = null
                    onToggleOfflineMode()
                },
                smallGridState = smallGridState,
                mediumGridState = mediumGridState,
                listState = listState,
            )
        }
    }
}

@Composable
private fun collectRequestStats(activeClient: FlickrSampleClient?) =
    if (activeClient != null) {
        activeClient.requestTracker.stats.collectAsState()
    } else {
        remember { mutableStateOf(FlickrRequestStats()) }
    }

@Composable
private fun FlickrSideEffects(
    activeClient: FlickrSampleClient?,
    state: FlickrBrowseState,
    isPreview: Boolean,
    enableBackgroundPrefetch: Boolean,
    requestStats: FlickrRequestStats,
) {
    FlickrSearchEffect(activeClient = activeClient, state = state, isPreview = isPreview)
    LaunchedEffect(activeClient, requestStats, state.activeTab, state.selectedPhoto) {
        withFrameNanos {}
        state.refreshCacheStats(activeClient)
    }
    if (enableBackgroundPrefetch && !isPreview && state.photos.isNotEmpty()) {
        val requestManager = LocalGlideRequestManager.current
        LaunchedEffect(activeClient, requestManager, state.activeQuery, state.photos) {
            if (requestManager != null) {
                prefetchThumbnailsInBackground(requestManager, state.photos)
                state.refreshCacheStats(activeClient)
            }
        }
    }
}

@Suppress("TooGenericExceptionCaught")
@Composable
private fun FlickrSearchEffect(
    activeClient: FlickrSampleClient?,
    state: FlickrBrowseState,
    isPreview: Boolean,
) {
    LaunchedEffect(activeClient, state.activeQuery, state.searchGeneration, isPreview) {
        if (isPreview || activeClient == null) {
            return@LaunchedEffect
        }
        val query = state.activeQuery
        val expectedGeneration = state.searchGeneration
        val forceRefresh = state.forceNextRefresh
        state.forceNextRefresh = false
        if (query == null) {
            state.loadingQuery = null
            state.errorQuery = null
            state.photos = emptyList()
            state.resultsVersion++
            state.refreshCacheStats(activeClient)
            return@LaunchedEffect
        }
        state.loadingQuery = query
        state.errorQuery = null
        try {
            val loaded = activeClient.searchService.search(query, forceRefresh = forceRefresh)
            if (state.activeQuery == query && state.searchGeneration == expectedGeneration) {
                state.photos = loaded
                state.resultsVersion++
                state.loadingQuery = null
                state.errorQuery = null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (state.activeQuery == query && state.searchGeneration == expectedGeneration) {
                state.loadingQuery = null
                state.errorQuery = query
                state.photos = emptyList()
            }
        } finally {
            state.refreshCacheStats(activeClient)
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun FlickrBrowseScaffold(
    activeClient: FlickrSampleClient?,
    state: FlickrBrowseState,
    isOfflineMode: Boolean,
    canToggleOfflineMode: Boolean,
    requestStats: FlickrRequestStats,
    onToggleOfflineMode: () -> Unit,
    smallGridState: LazyGridState,
    mediumGridState: LazyGridState,
    listState: LazyListState,
) {
    val headerState =
        FlickrHeaderState(
            searchInput = state.searchInput,
            activeQuery = state.activeQuery,
            isOfflineMode = isOfflineMode,
            canToggleOfflineMode = canToggleOfflineMode,
            activeTab = state.activeTab,
            cacheStats = state.cacheStats,
            requestStats = requestStats,
            resultCount = state.photos.size,
        )
    val headerActions =
        FlickrHeaderActions(
            onSearchInputChanged = { state.searchInput = it },
            onSearchSubmitted = { state.submitTextSearch() },
            onRecentClicked = { state.triggerRecent() },
            onToggleOfflineMode = onToggleOfflineMode,
            onTabSelected = { tab ->
                state.activeTab = tab
                state.refreshCacheStats(activeClient)
            },
            onClearMemory = {
                activeClient?.clearMemory()
                state.refreshCacheStats(activeClient)
            },
        )
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
        FlickrSearchHeader(state = headerState, actions = headerActions)
        FlickrStatusBanners(
            loadingQuery = state.loadingQuery,
            errorQuery = state.errorQuery,
            onRetry = { state.retrySearch() },
        )
        BrowsePhotoContent(
            photos = state.photos,
            activeTab = state.activeTab,
            activeQuery = state.activeQuery,
            isLoading = state.loadingQuery != null,
            hasError = state.errorQuery != null,
            smallGridState = smallGridState,
            mediumGridState = mediumGridState,
            listState = listState,
            onPhotoClick = { photo ->
                state.refreshCacheStats(activeClient)
                state.selectedPhoto = photo
            },
            onImageStateChanged = { state.refreshCacheStats(activeClient) },
            modifier = Modifier.weight(1f),
        )
    }
}

@Suppress("LongParameterList")
@Composable
private fun BrowsePhotoContent(
    photos: List<FlickrPhoto>,
    activeTab: FlickrDisplayTab,
    activeQuery: Query?,
    isLoading: Boolean,
    hasError: Boolean,
    smallGridState: LazyGridState,
    mediumGridState: LazyGridState,
    listState: LazyListState,
    onPhotoClick: (FlickrPhoto) -> Unit,
    onImageStateChanged: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when {
        photos.isEmpty() && !isLoading && !hasError -> {
            val emptyMessage =
                if (activeQuery == null) {
                    "Enter a search term or tap Recent to browse Flickr photos."
                } else {
                    "No photos found for \"${activeQuery.description}\"."
                }
            FlickrEmptyState(message = emptyMessage, modifier = modifier)
        }
        activeTab == FlickrDisplayTab.SMALL ->
            SmallPhotoGrid(
                photos = photos,
                gridState = smallGridState,
                onPhotoClick = onPhotoClick,
                onImageStateChanged = onImageStateChanged,
                modifier = modifier,
            )
        activeTab == FlickrDisplayTab.MEDIUM ->
            MediumPhotoGrid(
                photos = photos,
                gridState = mediumGridState,
                onPhotoClick = onPhotoClick,
                onImageStateChanged = onImageStateChanged,
                modifier = modifier,
            )
        activeTab == FlickrDisplayTab.LIST ->
            PhotoListView(
                photos = photos,
                listState = listState,
                onPhotoClick = onPhotoClick,
                onImageStateChanged = onImageStateChanged,
                modifier = modifier,
            )
    }
}
