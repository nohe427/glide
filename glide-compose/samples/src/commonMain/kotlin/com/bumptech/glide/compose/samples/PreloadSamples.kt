@file:Suppress("MagicNumber")

package com.bumptech.glide.compose.samples

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.bumptech.glide.compose.GlideImage
import com.bumptech.glide.compose.GlideRequestManager
import com.bumptech.glide.compose.GlideSize
import com.bumptech.glide.compose.PreloadWindowTracker
import com.bumptech.glide.compose.rememberGlideLazyGridPreloader
import com.bumptech.glide.compose.rememberGlideLazyListPreloader
import com.bumptech.glide.compose.rememberGlidePreloadingData

@Composable
internal fun lazyListPreloaderSample() {
    val urls = remember { List(50) { index -> "https://example.com/list/$index.jpg" } }
    val listState = rememberLazyListState()

    rememberGlideLazyListPreloader(
        state = listState,
        data = urls,
        preloadSize = GlideSize(128, 128),
        maxPreload = 6,
    ) { url, requestBuilder ->
        requestBuilder.load(url).centerCrop()
    }

    LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
        items(urls, key = { it }) { url ->
            GlideImage(
                model = url,
                contentDescription = null,
                modifier = Modifier.fillMaxWidth().height(128.dp),
                contentScale = ContentScale.Crop,
                requestBuilderTransform = { it.override(128, 128) },
            )
        }
    }
}

@Composable
internal fun lazyGridPreloaderSample() {
    val urls = remember { List(60) { index -> "https://example.com/grid/$index.jpg" } }
    val gridState = rememberLazyGridState()

    rememberGlideLazyGridPreloader(
        state = gridState,
        data = urls,
        preloadSize = GlideSize(160, 160),
        maxPreload = 8,
    ) { url, requestBuilder ->
        requestBuilder.load(url).centerCrop()
    }

    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        state = gridState,
        modifier = Modifier.fillMaxSize(),
    ) {
        items(urls, key = { it }) { url ->
            GlideImage(
                model = url,
                contentDescription = null,
                modifier = Modifier.size(160.dp),
                contentScale = ContentScale.Crop,
                requestBuilderTransform = { it.override(160, 160) },
            )
        }
    }
}

@Composable
internal fun glidePreloadingDataSample() {
    val urls = remember { List(40) { index -> "https://example.com/feed/$index.jpg" } }
    val preloadingData =
        rememberGlidePreloadingData(
            data = urls,
            preloadImageSize = Size(128f, 128f),
            numberOfItemsToPreload = 6,
        ) { url, requestBuilder ->
            requestBuilder.load(url).centerCrop()
        }

    LazyColumn(modifier = Modifier.fillMaxSize()) {
        items(preloadingData.size, key = { urls[it] }) { index ->
            val (_, preloadBuilder) = preloadingData[index]
            GlideImage(
                model = preloadBuilder.model,
                contentDescription = null,
                modifier = Modifier.size(128.dp),
                contentScale = ContentScale.Crop,
                requestBuilderTransform = { preloadBuilder },
            )
        }
    }
}

internal fun preloadWindowTrackerSample(requestManager: GlideRequestManager) {
    val urls = mutableListOf("https://example.com/0.jpg", "https://example.com/1.jpg")
    val tracker =
        PreloadWindowTracker(
            requestManager = requestManager,
            maxPreload = 5,
            dataSize = urls.size,
            dataGetter = urls::get,
            preloadSizeProvider = { _, _ -> GlideSize(128, 128) },
        ) { url, builder ->
            builder.load(url).centerCrop()
        }

    tracker.onVisibleRangeChanged(firstVisibleViewportIndex = 0, lastVisibleViewportIndex = 0)
    urls.add("https://example.com/2.jpg")
    tracker.onDataSetChanged(urls)
    tracker.clear()
}
