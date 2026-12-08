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
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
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
import kotlinx.coroutines.yield

private const val COMPOSE_RESOURCE_THUMB_PX = 64
private const val VISIBLE_INDEX_SHIFT = 16
private const val TEXT_SIZE_RESOURCE_STATUS_SP = 11
private const val TEXT_SIZE_RESOURCE_SUBTITLE_SP = 10

internal fun galleryTextStyle(color: Color, fontSizeSp: Int, fontWeight: FontWeight): TextStyle =
    TextStyle(color = color, fontSize = fontSizeSp.sp, fontWeight = fontWeight)

@Composable
internal fun rememberActiveGridPreloadCount(
    requestManager: GlideRequestManager?,
    gridState: LazyGridState,
    items: List<GalleryItem>,
    preloadSize: GlideSize,
    maxPreload: Int,
): Int {
    if (requestManager == null || LocalInspectionMode.current) {
        return 0
    }
    val preloader =
        rememberGlideLazyGridPreloader(
            state = gridState,
            data = items,
            preloadSize = preloadSize,
            maxPreload = maxPreload,
            keyProvider = { item, _ -> item.id },
            requestManager = requestManager,
        ) { item, builder ->
            builder.load(item.url).centerCrop()
        }
    var activePreloadCount by
        remember(preloader) { mutableIntStateOf(preloader.activePreloadCount) }
    SideEffect {
        val count = preloader.activePreloadCount
        if (activePreloadCount != count) {
            activePreloadCount = count
        }
    }
    LaunchedEffect(preloader, gridState) {
        snapshotFlow {
                val info = gridState.layoutInfo.visibleItemsInfo
                if (info.isEmpty()) {
                    -1
                } else {
                    (info.first().index shl VISIBLE_INDEX_SHIFT) + info.last().index
                }
            }
            .collect {
                yield()
                val count = preloader.activePreloadCount
                if (activePreloadCount != count) {
                    activePreloadCount = count
                }
            }
    }
    return activePreloadCount
}

@Composable
internal fun ComposeResourcesShowcaseRow() {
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
            Modifier.fillMaxWidth()
                .clip(SmallCardShape)
                .background(SurfaceBackground)
                .border(1.dp, CardBorder, SmallCardShape)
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
            onState = null,
        )
        Column(modifier = Modifier.weight(1f)) {
            BasicText(
                text = statusLabel,
                style =
                    galleryTextStyle(
                        PrimaryTextColor,
                        TEXT_SIZE_RESOURCE_STATUS_SP,
                        androidx.compose.ui.text.font.FontWeight.Normal,
                    ),
                modifier = Modifier.testTag(KmpGalleryTestTags.COMPOSE_RESOURCE_STATUS),
            )
            BasicText(
                text = "DrawableResource + placeholder(Res.drawable.*)",
                style =
                    galleryTextStyle(
                        SecondaryTextColor,
                        TEXT_SIZE_RESOURCE_SUBTITLE_SP,
                        androidx.compose.ui.text.font.FontWeight.Normal,
                    ),
            )
        }
    }
}

@Composable
@NonRestartableComposable
private fun ShowcaseResourceThumbnail(
    model: Any,
    contentDescription: String,
    testTag: String,
    onState: ((RequestState) -> Unit)?,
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
        modifier = Modifier.size(24.dp).clip(BadgeShape).testTag(testTag),
    )
}
