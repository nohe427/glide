package com.bumptech.glide.samples.kmpflickr.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bumptech.glide.compose.CrossFade
import com.bumptech.glide.compose.GlideImage
import com.bumptech.glide.compose.GlideRequestBuilder
import com.bumptech.glide.compose.GlideRequestManager
import com.bumptech.glide.compose.GlideSize
import com.bumptech.glide.compose.LocalGlideRequestManager
import com.bumptech.glide.compose.rememberGlideLazyGridPreloader
import com.bumptech.glide.compose.rememberGlideLazyListPreloader
import com.bumptech.glide.compose.resources.placeholder
import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.samples.kmpflickr.api.FlickrApi
import com.bumptech.glide.samples.kmpflickr.api.FlickrPhoto
import com.bumptech.glide.samples.kmpflickr.api.deduplicatePhotosById
import com.bumptech.glide.samples.kmpflickr.resources.Res
import com.bumptech.glide.samples.kmpflickr.resources.ic_flickr_error
import com.bumptech.glide.samples.kmpflickr.resources.ic_flickr_placeholder

private const val SMALL_GRID_SIDE_DP = 55
private const val MEDIUM_GRID_SIDE_DP = 110
private const val GRID_MARGIN_DP = 5
private const val GRID_TOP_PADDING_DP = 10
private const val SMALL_MAX_PRELOAD = 15
private const val MEDIUM_MAX_PRELOAD = 10
private const val LIST_MAX_PRELOAD = 5
private const val LIST_ROW_HEIGHT_DP = 170
private const val LIST_ROW_PADDING_DP = 10
private const val LIST_TITLE_FONT_SP = 16
private const val LIST_TITLE_MAX_LINES = 3
private val ItemShape = RoundedCornerShape(6.dp)
private val GridPadding =
    PaddingValues(
        start = GRID_MARGIN_DP.dp,
        top = GRID_TOP_PADDING_DP.dp,
        end = GRID_MARGIN_DP.dp,
        bottom = GRID_TOP_PADDING_DP.dp,
    )

@Composable
private fun rememberUniquePhotos(photos: List<FlickrPhoto>): List<FlickrPhoto> =
    remember(photos) { deduplicatePhotosById(photos) }

@Suppress("LongParameterList")
@Composable
internal fun SmallPhotoGrid(
    photos: List<FlickrPhoto>,
    gridState: LazyGridState,
    onPhotoClick: (FlickrPhoto) -> Unit,
    onImageStateChanged: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val displayPhotos = rememberUniquePhotos(photos)
    val requestManager = LocalGlideRequestManager.current
    val smallSizePx =
        with(LocalDensity.current) { SMALL_GRID_SIDE_DP.dp.roundToPx().coerceAtLeast(1) }
    if (!LocalInspectionMode.current && requestManager != null) {
        rememberGlideLazyGridPreloader(
            state = gridState,
            data = displayPhotos,
            preloadSize = GlideSize(smallSizePx, smallSizePx),
            maxPreload = SMALL_MAX_PRELOAD,
            keyProvider = { photo, _ -> photo.id },
            requestManager = requestManager,
        ) { photo, builder ->
            builder.load(photo).centerCrop()
        }
    }
    val requestTransform =
        remember(smallSizePx) {
            { builder: GlideRequestBuilder -> builder.override(smallSizePx, smallSizePx) }
        }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(SMALL_GRID_SIDE_DP.dp),
        state = gridState,
        contentPadding = GridPadding,
        horizontalArrangement = Arrangement.spacedBy(GRID_MARGIN_DP.dp),
        verticalArrangement = Arrangement.spacedBy(GRID_MARGIN_DP.dp),
        modifier = modifier.fillMaxSize().testTag(KmpFlickrTestTags.GRID),
    ) {
        items(items = displayPhotos, key = { it.id }) { photo ->
            FlickrGridImage(
                photo = photo,
                requestManager = requestManager,
                requestTransform = requestTransform,
                onPhotoClick = onPhotoClick,
                onImageStateChanged = onImageStateChanged,
            )
        }
    }
}

@Suppress("LongParameterList")
@Composable
internal fun MediumPhotoGrid(
    photos: List<FlickrPhoto>,
    gridState: LazyGridState,
    onPhotoClick: (FlickrPhoto) -> Unit,
    onImageStateChanged: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val displayPhotos = rememberUniquePhotos(photos)
    val requestManager = LocalGlideRequestManager.current
    val thumbSize = FlickrApi.SQUARE_THUMB_SIZE
    if (!LocalInspectionMode.current && requestManager != null) {
        rememberGlideLazyGridPreloader(
            state = gridState,
            data = displayPhotos,
            preloadSize = GlideSize(thumbSize, thumbSize),
            maxPreload = MEDIUM_MAX_PRELOAD,
            keyProvider = { photo, _ -> photo.id },
            requestManager = requestManager,
        ) { photo, builder ->
            builder
                .load(photo)
                .centerCrop()
                .override(thumbSize, thumbSize)
                .priority(CorePriority.HIGH)
        }
    }
    val requestTransform =
        remember(requestManager) {
            { builder: GlideRequestBuilder ->
                val photo = builder.model as? FlickrPhoto
                if (photo != null && requestManager != null) {
                    builder.thumbnail(
                        requestManager.load(photo).override(thumbSize, thumbSize).centerCrop()
                    )
                } else {
                    builder
                }
            }
        }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(MEDIUM_GRID_SIDE_DP.dp),
        state = gridState,
        contentPadding = GridPadding,
        horizontalArrangement = Arrangement.spacedBy(GRID_MARGIN_DP.dp),
        verticalArrangement = Arrangement.spacedBy(GRID_MARGIN_DP.dp),
        modifier = modifier.fillMaxSize().testTag(KmpFlickrTestTags.GRID),
    ) {
        items(items = displayPhotos, key = { it.id }) { photo ->
            FlickrGridImage(
                photo = photo,
                requestManager = requestManager,
                requestTransform = requestTransform,
                onPhotoClick = onPhotoClick,
                onImageStateChanged = onImageStateChanged,
            )
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun FlickrGridImage(
    photo: FlickrPhoto,
    requestManager: GlideRequestManager?,
    requestTransform: (GlideRequestBuilder) -> GlideRequestBuilder,
    onPhotoClick: (FlickrPhoto) -> Unit,
    onImageStateChanged: () -> Unit,
) {
    GlideImage(
        model = photo,
        contentDescription = photo.title.ifBlank { "Flickr photo ${photo.id}" },
        contentScale = ContentScale.Crop,
        loading = placeholder(Res.drawable.ic_flickr_placeholder),
        failure = placeholder(Res.drawable.ic_flickr_error),
        requestManager = requestManager,
        onState = { onImageStateChanged() },
        requestBuilderTransform = requestTransform,
        modifier =
            Modifier.fillMaxWidth()
                .aspectRatio(1f)
                .clip(ItemShape)
                .background(FlickrColors.CardBackground)
                .clickable { onPhotoClick(photo) }
                .testTag(KmpFlickrTestTags.photoItem(photo.id)),
    )
}

@Suppress("LongParameterList")
@Composable
internal fun PhotoListView(
    photos: List<FlickrPhoto>,
    listState: LazyListState,
    onPhotoClick: (FlickrPhoto) -> Unit,
    onImageStateChanged: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val displayPhotos = rememberUniquePhotos(photos)
    val requestManager = LocalGlideRequestManager.current
    val thumbSize = FlickrApi.SQUARE_THUMB_SIZE
    if (!LocalInspectionMode.current && requestManager != null) {
        rememberGlideLazyListPreloader(
            state = listState,
            data = displayPhotos,
            preloadSize = GlideSize(thumbSize, thumbSize),
            maxPreload = LIST_MAX_PRELOAD,
            keyProvider = { photo, _ -> photo.id },
            requestManager = requestManager,
        ) { photo, builder ->
            builder.load(photo).centerCrop().diskCacheStrategy(CoreDiskCacheStrategy.DATA)
        }
    }
    val requestTransform =
        remember(requestManager) {
            { builder: GlideRequestBuilder ->
                val photo = builder.model as? FlickrPhoto
                if (photo != null && requestManager != null) {
                    builder.thumbnail(
                        requestManager
                            .load(photo)
                            .override(thumbSize, thumbSize)
                            .centerCrop()
                            .diskCacheStrategy(CoreDiskCacheStrategy.DATA)
                    )
                } else {
                    builder
                }
            }
        }
    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize().testTag(KmpFlickrTestTags.LIST),
    ) {
        items(items = displayPhotos, key = { it.id }) { photo ->
            PhotoListRow(
                photo = photo,
                requestManager = requestManager,
                requestTransform = requestTransform,
                onPhotoClick = { onPhotoClick(photo) },
                onImageStateChanged = onImageStateChanged,
            )
        }
    }
}

@Composable
private fun PhotoListRow(
    photo: FlickrPhoto,
    requestManager: GlideRequestManager?,
    requestTransform: (GlideRequestBuilder) -> GlideRequestBuilder,
    onPhotoClick: () -> Unit,
    onImageStateChanged: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            Modifier.fillMaxWidth()
                .height(LIST_ROW_HEIGHT_DP.dp)
                .clickable(onClick = onPhotoClick)
                .padding(LIST_ROW_PADDING_DP.dp)
                .testTag(KmpFlickrTestTags.photoItem(photo.id)),
    ) {
        GlideImage(
            model = photo,
            contentDescription = photo.title.ifBlank { "Flickr photo ${photo.id}" },
            contentScale = ContentScale.Crop,
            loading = placeholder(Res.drawable.ic_flickr_placeholder),
            failure = placeholder(Res.drawable.ic_flickr_error),
            transition = CrossFade(),
            requestManager = requestManager,
            onState = { onImageStateChanged() },
            requestBuilderTransform = requestTransform,
            modifier =
                Modifier.weight(1f)
                    .fillMaxHeight()
                    .clip(ItemShape)
                    .background(FlickrColors.CardBackground),
        )
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.weight(1f).fillMaxHeight().padding(LIST_ROW_PADDING_DP.dp),
        ) {
            BasicText(
                text = photo.title,
                style =
                    TextStyle(
                        color = FlickrColors.PrimaryText,
                        fontSize = LIST_TITLE_FONT_SP.sp,
                        textAlign = TextAlign.Center,
                    ),
                maxLines = LIST_TITLE_MAX_LINES,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun FlickrEmptyState(message: String, modifier: Modifier = Modifier) {
    Box(
        contentAlignment = Alignment.Center,
        modifier =
            modifier
                .fillMaxSize()
                .padding(24.dp)
                .semantics(mergeDescendants = true) {}
                .testTag(KmpFlickrTestTags.EMPTY_STATE),
    ) {
        BasicText(
            text = message,
            style =
                TextStyle(
                    color = FlickrColors.SecondaryText,
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center,
                ),
        )
    }
}
