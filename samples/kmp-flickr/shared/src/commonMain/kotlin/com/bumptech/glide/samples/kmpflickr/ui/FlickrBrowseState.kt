package com.bumptech.glide.samples.kmpflickr.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.bumptech.glide.compose.GlideRequestManager
import com.bumptech.glide.core.CoreMemoryCategory
import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.engine.CoreGlideException
import com.bumptech.glide.samples.kmpflickr.FlickrCacheStats
import com.bumptech.glide.samples.kmpflickr.FlickrSampleClient
import com.bumptech.glide.samples.kmpflickr.api.FlickrApi
import com.bumptech.glide.samples.kmpflickr.api.FlickrFixtures
import com.bumptech.glide.samples.kmpflickr.api.FlickrPhoto
import com.bumptech.glide.samples.kmpflickr.api.Query
import com.bumptech.glide.samples.kmpflickr.api.RecentQuery
import com.bumptech.glide.samples.kmpflickr.api.SearchQuery
import com.bumptech.glide.samples.kmpflickr.api.deduplicatePhotosById
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

@Stable
internal class FlickrBrowseState(
    initialQuery: Query,
    initialPhotos: List<FlickrPhoto>,
    initialCacheStats: FlickrCacheStats,
    initialClient: FlickrSampleClient? = null,
) {
    var searchInput by mutableStateOf("")
    var activeQuery by mutableStateOf<Query?>(initialQuery)
    var searchGeneration by mutableIntStateOf(0)
    var forceNextRefresh by mutableStateOf(false)
    var photos by mutableStateOf(initialPhotos)
    var photosOwnerClient by mutableStateOf(initialClient)
    var loadingQuery by mutableStateOf<Query?>(null)
    var errorQuery by mutableStateOf<Query?>(null)
    var activeTab by mutableStateOf(FlickrDisplayTab.SMALL)
    var selectedPhoto by mutableStateOf<FlickrPhoto?>(null)
    var resultsVersion by mutableIntStateOf(0)
    var cacheStats by mutableStateOf(initialCacheStats)

    fun refreshCacheStats(client: FlickrSampleClient?) {
        cacheStats = client?.cacheStats() ?: EmptyCacheStats
    }

    fun clearResultsForClientSwitch(nextClient: FlickrSampleClient? = null) {
        selectedPhoto = null
        photos = emptyList()
        errorQuery = null
        loadingQuery = activeQuery
        photosOwnerClient = nextClient
        resultsVersion++
    }

    fun submitTextSearch() {
        val trimmed = searchInput.trim()
        searchInput = ""
        selectedPhoto = null
        activeQuery = if (trimmed.isEmpty()) null else SearchQuery(trimmed)
        forceNextRefresh = false
        searchGeneration++
    }

    fun triggerRecent() {
        selectedPhoto = null
        activeQuery = RecentQuery.get()
        forceNextRefresh = false
        searchGeneration++
    }

    fun retrySearch() {
        val failed = errorQuery ?: activeQuery
        if (failed != null) {
            activeQuery = failed
            forceNextRefresh = true
            searchGeneration++
        }
    }
}

internal suspend fun prefetchThumbnailsInBackground(
    requestManager: GlideRequestManager,
    photos: List<FlickrPhoto>,
) {
    for (photo in photos) {
        currentCoroutineContext().ensureActive()
        val request =
            requestManager
                .load(photo)
                .override(FlickrApi.SQUARE_THUMB_SIZE, FlickrApi.SQUARE_THUMB_SIZE)
                .centerCrop()
                .priority(CorePriority.LOW)
                .diskCacheStrategy(CoreDiskCacheStrategy.DATA)
                .buildImageRequest()
        try {
            requestManager.glideCore.preload(request)
        } catch (e: CancellationException) {
            throw e
        } catch (_: CoreGlideException) {
            // Individual thumbnail failures (such as simulated error fixtures) do not abort batch.
        }
    }
}

internal fun previewPhotosForQuery(query: Query): List<FlickrPhoto> =
    deduplicatePhotosById(
        when (query) {
            RecentQuery -> FlickrFixtures.defaultPhotos()
            is SearchQuery -> FlickrFixtures.filterCatalog(query.queryString).map { it.photo }
            else -> FlickrFixtures.defaultPhotos()
        }
    )

internal val EmptyCacheStats =
    FlickrCacheStats(
        memoryCacheCurrentSizeBytes = 0L,
        memoryCacheMaxSizeBytes = 0L,
        memoryCategory = CoreMemoryCategory.NORMAL,
    )
