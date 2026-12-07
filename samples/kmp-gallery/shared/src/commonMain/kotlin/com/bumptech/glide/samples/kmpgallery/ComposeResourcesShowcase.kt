package com.bumptech.glide.samples.kmpgallery

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bumptech.glide.compose.GlideImage
import com.bumptech.glide.compose.GlideRequestManager
import com.bumptech.glide.compose.GlideSize
import com.bumptech.glide.compose.RequestState
import com.bumptech.glide.compose.rememberGlideLazyGridPreloader
import com.bumptech.glide.compose.resources.placeholder
import com.bumptech.glide.compose.resources.rememberDrawableResourceModel
import com.bumptech.glide.samples.kmpgallery.resources.Res
import com.bumptech.glide.samples.kmpgallery.resources.sample_compose_raster
import com.bumptech.glide.samples.kmpgallery.resources.sample_error_placeholder
import com.bumptech.glide.samples.kmpgallery.resources.sample_loading_placeholder

private const val COMPOSE_RESOURCE_THUMB_PX = 64

@Composable
internal fun rememberActiveGridPreloadCount(
    requestManager: GlideRequestManager?,
    gridState: LazyGridState,
    items: List<GalleryItem>,
    preloadSize: GlideSize,
    maxPreload: Int,
): Int =
    if (requestManager != null && !LocalInspectionMode.current) {
        rememberGlideLazyGridPreloader(
                state = gridState,
                data = items,
                preloadSize = preloadSize,
                maxPreload = maxPreload,
                keyProvider = { item, _ -> item.id },
            ) { item, builder ->
                builder.load(item.url).centerCrop()
            }
            .activePreloadCount
    } else {
        0
    }

@Composable
internal fun ComposeResourcesShowcaseRow(
    surfaceColor: Color,
    borderColor: Color,
    primaryTextColor: Color,
    secondaryTextColor: Color,
    modifier: Modifier = Modifier,
) {
    var resourceState by remember { mutableStateOf<RequestState>(RequestState.Loading) }
    val resourceModel = rememberDrawableResourceModel(Res.drawable.sample_compose_raster)
    val statusLabel =
        when (val state = resourceState) {
            RequestState.Loading -> "Compose Res: Loading..."
            is RequestState.Success -> "Compose Res: Loaded (${state.dataSource.name})"
            is RequestState.Failure -> "Compose Res: Failed"
        }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier =
            modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(surfaceColor)
                .border(1.dp, borderColor, RoundedCornerShape(8.dp))
                .padding(horizontal = 8.dp, vertical = 4.dp)
                .testTag(KmpGalleryTestTags.COMPOSE_RESOURCES_CARD),
    ) {
        ShowcaseResourceThumbnail(
            model = resourceModel,
            contentDescription = "Compose Resources remembered model",
            testTag = KmpGalleryTestTags.COMPOSE_RESOURCE_IMAGE,
            onState = { resourceState = it },
        )
        ShowcaseResourceThumbnail(
            model = Res.drawable.sample_compose_raster,
            contentDescription = "Compose Resources direct DrawableResource",
            testTag = KmpGalleryTestTags.COMPOSE_RESOURCE_DIRECT_IMAGE,
        )
        Column(modifier = Modifier.weight(1f)) {
            BasicText(
                text = statusLabel,
                style = TextStyle(color = primaryTextColor, fontSize = 11.sp),
                modifier = Modifier.testTag(KmpGalleryTestTags.COMPOSE_RESOURCE_STATUS),
            )
            BasicText(
                text = "DrawableResource + placeholder(Res.drawable.*)",
                style = TextStyle(color = secondaryTextColor, fontSize = 10.sp),
            )
        }
    }
}

@Composable
private fun ShowcaseResourceThumbnail(
    model: Any,
    contentDescription: String,
    testTag: String,
    onState: ((RequestState) -> Unit)? = null,
) {
    GlideImage(
        model = model,
        contentDescription = contentDescription,
        contentScale = ContentScale.Crop,
        loading = placeholder(Res.drawable.sample_loading_placeholder),
        failure = placeholder(Res.drawable.sample_error_placeholder),
        requestBuilderTransform = { builder ->
            builder.override(COMPOSE_RESOURCE_THUMB_PX, COMPOSE_RESOURCE_THUMB_PX)
        },
        onState = onState,
        modifier = Modifier.size(24.dp).clip(RoundedCornerShape(4.dp)).testTag(testTag),
    )
}
