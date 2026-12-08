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
    KmpFlickrAppHost(
        client = client,
        initialQuery = initialQuery,
        isOfflineByDefault = isOfflineByDefault,
        enableBackgroundPrefetch = enableBackgroundPrefetch,
        ownedClientFactory = DefaultOwnedClientFactory,
        modifier = modifier,
    )
}

private val DefaultOwnedClientFactory: (FlickrPlatformContext, Boolean) -> FlickrSampleClient =
    { platformContext, isOfflineMode ->
        FlickrSampleClient.create(platformContext = platformContext, isOfflineMode = isOfflineMode)
    }

@Suppress("LongParameterList")
@Composable
internal fun KmpFlickrAppHost(
    client: FlickrSampleClient? = null,
    initialQuery: Query = SearchQuery(FlickrFixtures.DEFAULT_SEARCH_TERM).requireSafeOverQuality(),
    isOfflineByDefault: Boolean = true,
    enableBackgroundPrefetch: Boolean = false,
    ownedClientFactory: (FlickrPlatformContext, Boolean) -> FlickrSampleClient =
        DefaultOwnedClientFactory,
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
            rememberOwnedFlickrClient(
                isOfflineMode = offlineMode,
                clientFactory = ownedClientFactory,
            )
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

internal class OwnedFlickrClientStore(
    private val basePlatformContext: FlickrPlatformContext,
    private val clientFactory: (FlickrPlatformContext, Boolean) -> FlickrSampleClient,
) {
    private var offlineClient: FlickrSampleClient? = null
    private var liveClient: FlickrSampleClient? = null
    private var isDisposed: Boolean = false

    fun clientForMode(isOfflineMode: Boolean): FlickrSampleClient {
        check(!isDisposed) { "OwnedFlickrClientStore has been shut down" }
        return if (isOfflineMode) {
            offlineClient
                ?: clientFactory(basePlatformContext.isolatedForMode(true), true).also {
                    offlineClient = it
                }
        } else {
            liveClient
                ?: clientFactory(basePlatformContext.isolatedForMode(false), false).also {
                    liveClient = it
                }
        }
    }

    fun trimInactiveMemory(activeClient: FlickrSampleClient) {
        if (isDisposed) {
            return
        }
        if (offlineClient !== activeClient) {
            offlineClient?.clearMemory()
        }
        if (liveClient !== activeClient) {
            liveClient?.clearMemory()
        }
    }

    fun shutdown() {
        if (isDisposed) {
            return
        }
        isDisposed = true
        offlineClient?.shutdown()
        offlineClient = null
        liveClient?.shutdown()
        liveClient = null
    }
}

@Composable
private fun rememberOwnedFlickrClient(
    isOfflineMode: Boolean,
    clientFactory: (FlickrPlatformContext, Boolean) -> FlickrSampleClient,
): FlickrSampleClient {
    val platformContext = rememberFlickrPlatformContext()
    val clientStore =
        remember(platformContext, clientFactory) {
            OwnedFlickrClientStore(
                basePlatformContext = platformContext,
                clientFactory = clientFactory,
            )
        }
    DisposableEffect(clientStore) { onDispose { clientStore.shutdown() } }
    val ownedClient =
        remember(clientStore, isOfflineMode) { clientStore.clientForMode(isOfflineMode) }
    LaunchedEffect(clientStore, ownedClient) { clientStore.trimInactiveMemory(ownedClient) }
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
                initialClient = activeClient,
            )
        }
    val isClientTransitionPending = !isPreview && state.photosOwnerClient !== activeClient
    val visiblePhotos = if (isClientTransitionPending) emptyList() else state.photos
    val visibleSelection = if (isClientTransitionPending) null else state.selectedPhoto
    val visibleLoadingQuery =
        if (isClientTransitionPending) state.activeQuery else state.loadingQuery
    val visibleErrorQuery = if (isClientTransitionPending) null else state.errorQuery
    val visibleCacheStats =
        if (isClientTransitionPending) {
            activeClient?.cacheStats() ?: EmptyCacheStats
        } else {
            state.cacheStats
        }
    val (smallGridState, mediumGridState, listState) =
        key(state.resultsVersion) {
            Triple(rememberLazyGridState(), rememberLazyGridState(), rememberLazyListState())
        }
    val requestStats by collectRequestStats(activeClient)

    FlickrSideEffects(
        activeClient = activeClient,
        state = state,
        visiblePhotos = visiblePhotos,
        isPreview = isPreview,
        enableBackgroundPrefetch = enableBackgroundPrefetch,
        requestStats = requestStats,
    )
    FlickrScreenBody(
        activeClient = activeClient,
        state = state,
        visiblePhotos = visiblePhotos,
        visibleSelection = visibleSelection,
        visibleLoadingQuery = visibleLoadingQuery,
        visibleErrorQuery = visibleErrorQuery,
        visibleCacheStats = visibleCacheStats,
        isOfflineMode = isOfflineMode,
        canToggleOfflineMode = canToggleOfflineMode,
        requestStats = requestStats,
        onToggleOfflineMode = {
            state.clearResultsForClientSwitch(nextClient = null)
            onToggleOfflineMode()
        },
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
    visiblePhotos: List<FlickrPhoto>,
    visibleSelection: FlickrPhoto?,
    visibleLoadingQuery: Query?,
    visibleErrorQuery: Query?,
    visibleCacheStats: com.bumptech.glide.samples.kmpflickr.FlickrCacheStats,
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
        if (visibleSelection != null) {
            FullscreenPhotoView(
                photo = visibleSelection,
                cacheStats = visibleCacheStats,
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
                visiblePhotos = visiblePhotos,
                visibleLoadingQuery = visibleLoadingQuery,
                visibleErrorQuery = visibleErrorQuery,
                visibleCacheStats = visibleCacheStats,
                isOfflineMode = isOfflineMode,
                canToggleOfflineMode = canToggleOfflineMode,
                requestStats = requestStats,
                onToggleOfflineMode = onToggleOfflineMode,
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

@Suppress("LongParameterList")
@Composable
private fun FlickrSideEffects(
    activeClient: FlickrSampleClient?,
    state: FlickrBrowseState,
    visiblePhotos: List<FlickrPhoto>,
    isPreview: Boolean,
    enableBackgroundPrefetch: Boolean,
    requestStats: FlickrRequestStats,
) {
    FlickrSearchEffect(activeClient = activeClient, state = state, isPreview = isPreview)
    LaunchedEffect(activeClient, requestStats, state.activeTab, state.selectedPhoto) {
        withFrameNanos {}
        state.refreshCacheStats(activeClient)
    }
    if (enableBackgroundPrefetch && !isPreview && visiblePhotos.isNotEmpty()) {
        val requestManager = LocalGlideRequestManager.current
        LaunchedEffect(activeClient, requestManager, state.activeQuery, visiblePhotos) {
            if (requestManager != null) {
                prefetchThumbnailsInBackground(requestManager, visiblePhotos)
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
        if (state.photosOwnerClient !== activeClient) {
            state.clearResultsForClientSwitch(nextClient = activeClient)
            state.refreshCacheStats(activeClient)
        }
        val query = state.activeQuery
        val expectedGeneration = state.searchGeneration
        val forceRefresh = state.forceNextRefresh
        state.forceNextRefresh = false
        if (query == null) {
            state.loadingQuery = null
            state.errorQuery = null
            state.photos = emptyList()
            state.photosOwnerClient = activeClient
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
                state.photosOwnerClient = activeClient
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
                state.photosOwnerClient = activeClient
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
    visiblePhotos: List<FlickrPhoto>,
    visibleLoadingQuery: Query?,
    visibleErrorQuery: Query?,
    visibleCacheStats: com.bumptech.glide.samples.kmpflickr.FlickrCacheStats,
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
            cacheStats = visibleCacheStats,
            requestStats = requestStats,
            resultCount = visiblePhotos.size,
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
            loadingQuery = visibleLoadingQuery,
            errorQuery = visibleErrorQuery,
            onRetry = { state.retrySearch() },
        )
        BrowsePhotoContent(
            photos = visiblePhotos,
            activeTab = state.activeTab,
            activeQuery = state.activeQuery,
            isLoading = visibleLoadingQuery != null,
            hasError = visibleErrorQuery != null,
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
