@file:Suppress("MatchingDeclarationName")

package com.bumptech.glide.samples.kmpgallery

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bumptech.glide.compose.CrossFade
import com.bumptech.glide.compose.GlideImage
import com.bumptech.glide.compose.GlideRequestManager
import com.bumptech.glide.compose.GlideSize
import com.bumptech.glide.compose.GlideSubcomposition
import com.bumptech.glide.compose.LocalGlideRequestManager
import com.bumptech.glide.compose.RequestState
import com.bumptech.glide.compose.resources.ProvideGlideResourcesRequestManager
import com.bumptech.glide.compose.resources.placeholder
import com.bumptech.glide.core.MemoryPressure
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.samples.kmpgallery.resources.Res
import com.bumptech.glide.samples.kmpgallery.resources.sample_error_placeholder
import com.bumptech.glide.samples.kmpgallery.resources.sample_loading_placeholder

/** Stable `Modifier.testTag` constants for Compose UI testing of [KmpGalleryApp]. */
object KmpGalleryTestTags {
    const val ROOT: String = "kmp_gallery_root"
    const val GRID: String = "kmp_gallery_grid"
    const val STATS_BAR: String = "kmp_gallery_stats_bar"
    const val CACHE_ACTION_STATUS: String = "kmp_gallery_cache_action_status"
    const val TRIM_MEMORY_BUTTON: String = "kmp_gallery_trim_memory"
    const val CLEAR_MEMORY_BUTTON: String = "kmp_gallery_clear_memory"
    const val DETAIL_SCREEN: String = "kmp_gallery_detail_screen"
    const val DETAIL_BACK_BUTTON: String = "kmp_gallery_detail_back"
    const val DETAIL_SUBCOMPOSITION: String = "kmp_gallery_detail_subcomposition"
    const val DETAIL_STATE_LOADING: String = "kmp_gallery_detail_state_loading"
    const val DETAIL_STATE_SUCCESS: String = "kmp_gallery_detail_state_success"
    const val DETAIL_STATE_FAILURE: String = "kmp_gallery_detail_state_failure"
    const val COMPOSE_RESOURCES_CARD: String = "kmp_gallery_compose_resources_card"
    const val COMPOSE_RESOURCE_IMAGE: String = "kmp_gallery_compose_resource_image"
    const val COMPOSE_RESOURCE_DIRECT_IMAGE: String = "kmp_gallery_compose_resource_direct_image"
    const val COMPOSE_RESOURCE_STATUS: String = "kmp_gallery_compose_resource_status"

    fun gridItem(id: String): String = "kmp_gallery_item_$id"

    fun animatedBadge(id: String): String = "kmp_gallery_gif_badge_$id"
}

internal val SurfaceBackground = Color(0xFF0F172A)
private val CardBackground = Color(0xFF1E293B)
internal val CardBorder = Color(0xFF334155)
private val AccentColor = Color(0xFF38BDF8)
private val GifBadgeColor = Color(0xFFF59E0B)
private val ErrorBadgeColor = Color(0xFFEF4444)
private val LoadingPlaceholderColor = Color(0xFF334155)
private val FailurePlaceholderColor = Color(0xFF7F1D1D)
internal val PrimaryTextColor = Color(0xFFF8FAFC)
internal val SecondaryTextColor = Color(0xFF94A3B8)

private val CardShape = RoundedCornerShape(10.dp)
internal val SmallCardShape = RoundedCornerShape(8.dp)
internal val BadgeShape = RoundedCornerShape(4.dp)

private const val TEXT_TITLE_SP = 18
private const val TEXT_SUBHEADER_SP = 16
private const val TEXT_BODY_SP = 14
private const val TEXT_CARD_TITLE_SP = 13
private const val TEXT_LABEL_SP = 12
private const val TEXT_CAPTION_SP = 11
private const val TEXT_BADGE_SP = 10

private const val GRID_COLUMNS = 2
private const val GRID_THUMBNAIL_PX = 160
private const val DETAIL_IMAGE_PX = 360
private const val PRELOAD_AHEAD_COUNT = 6
private const val GRID_CROSSFADE_MS = 120
private const val DETAIL_CROSSFADE_MS = 200
private val GRID_THUMBNAIL_SIZE = GlideSize(GRID_THUMBNAIL_PX, GRID_THUMBNAIL_PX)

/**
 * Multiplatform reference gallery demonstrating `:glide-core`, `:glide-ktor`, `:glide-compose`, and
 * `:glide-compose-resources` across Android, Desktop JVM, iOS, and WasmJs.
 *
 * When [requestManager] is omitted, creates and manages an offline `MockEngine`-backed
 * [GlideRequestManager] using platform defaults (including `ComposeResourcesGlideModule`) so the
 * gallery renders deterministically out of the box without external network access.
 */
@Composable
fun KmpGalleryApp(
    items: List<GalleryItem> = remember { SampleFixtures.defaultCatalog() },
    requestManager: GlideRequestManager? = null,
    requestTracker: GalleryRequestTracker? = null,
    modifier: Modifier = Modifier,
) {
    val ownedTracker = remember(requestTracker) { requestTracker ?: GalleryRequestTracker() }
    val requestStats by ownedTracker.stats.collectAsState()
    val inspectionOnly = LocalInspectionMode.current && requestManager == null
    val baseManager =
        if (inspectionOnly) {
            null
        } else {
            rememberEffectiveRequestManager(requestManager, ownedTracker)
        }

    ProvideGlideResourcesRequestManager(
        glideCore = baseManager?.glideCore,
        defaultConfig = baseManager?.defaultConfig ?: RequestConfig.DEFAULT,
    ) {
        val providedManager =
            if (baseManager == null) null else LocalGlideRequestManager.current ?: baseManager
        KmpGalleryContent(
            items = items,
            requestManager = providedManager,
            requestStats = requestStats,
            modifier = modifier,
        )
    }
}

private class GalleryCacheControlsState(initialMemoryBytes: Long) {
    var trimCount by mutableIntStateOf(0)
        private set

    var clearCount by mutableIntStateOf(0)
        private set

    var status by mutableStateOf("Cache ready")
        private set

    var memoryCacheBytes by mutableLongStateOf(initialMemoryBytes)
        private set

    fun refresh(requestManager: GlideRequestManager?) {
        memoryCacheBytes = requestManager?.glideCore?.memoryCache?.currentSize ?: 0L
    }

    fun trim(requestManager: GlideRequestManager?) {
        requestManager?.glideCore?.trimMemory(MemoryPressure.UI_HIDDEN)
        trimCount++
        refresh(requestManager)
        status = "Trimmed #$trimCount"
    }

    fun clear(requestManager: GlideRequestManager?) {
        requestManager?.glideCore?.clearMemory()
        clearCount++
        refresh(requestManager)
        status = "Cleared #$clearCount"
    }
}

@Composable
private fun KmpGalleryContent(
    items: List<GalleryItem>,
    requestManager: GlideRequestManager?,
    requestStats: GalleryRequestStats,
    modifier: Modifier = Modifier,
) {
    val gridState = rememberLazyGridState()
    var selectedItem by remember(requestManager, items) { mutableStateOf<GalleryItem?>(null) }
    val cacheState =
        remember(requestManager) {
            GalleryCacheControlsState(requestManager?.glideCore?.memoryCache?.currentSize ?: 0L)
        }
    val activePreloadCount =
        rememberActiveGridPreloadCount(
            requestManager = requestManager,
            gridState = gridState,
            items = items,
            preloadSize = GRID_THUMBNAIL_SIZE,
            maxPreload = PRELOAD_AHEAD_COUNT,
        )

    Column(
        modifier =
            modifier
                .fillMaxSize()
                .background(SurfaceBackground)
                .padding(12.dp)
                .applyRootTestTagSemantics()
                .testTag(KmpGalleryTestTags.ROOT)
    ) {
        GalleryHeaderAndControls(
            requestStats = requestStats,
            cacheState = cacheState,
            activePreloadCount = activePreloadCount,
            requestManager = requestManager,
        )
        Spacer(modifier = Modifier.height(10.dp))
        val activeSelection = selectedItem
        if (activeSelection == null) {
            GalleryGrid(
                items = items,
                gridState = gridState,
                onItemSelected = { item ->
                    cacheState.refresh(requestManager)
                    selectedItem = item
                },
                modifier = Modifier.weight(1f),
            )
        } else {
            GalleryDetailView(
                item = activeSelection,
                onBack = {
                    cacheState.refresh(requestManager)
                    selectedItem = null
                },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun rememberEffectiveRequestManager(
    injectedManager: GlideRequestManager?,
    tracker: GalleryRequestTracker,
): GlideRequestManager {
    val platformContext = rememberGalleryPlatformContext()
    val ownedManager =
        remember(injectedManager, platformContext, tracker) {
            if (injectedManager != null) {
                null
            } else {
                val client = createOfflineHttpClient(tracker = tracker)
                val core =
                    createSampleGlideCore(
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
private fun GalleryHeaderAndControls(
    requestStats: GalleryRequestStats,
    cacheState: GalleryCacheControlsState,
    activePreloadCount: Int,
    requestManager: GlideRequestManager?,
) {
    Column(
        modifier =
            Modifier.fillMaxWidth()
                .clip(CardShape)
                .background(CardBackground)
                .border(1.dp, CardBorder, CardShape)
                .padding(12.dp)
    ) {
        BasicText(
            text = "Glide KMP Gallery",
            style = galleryTextStyle(PrimaryTextColor, TEXT_TITLE_SP, FontWeight.Bold),
        )
        Spacer(modifier = Modifier.height(4.dp))
        BasicText(
            text =
                "Requests: ${requestStats.totalRequests} | " +
                    "Failed: ${requestStats.failedRequests} | " +
                    "Preload: $activePreloadCount | " +
                    "Mem: ${cacheState.memoryCacheBytes}B",
            style = galleryTextStyle(SecondaryTextColor, TEXT_LABEL_SP, FontWeight.Normal),
            modifier = Modifier.testTag(KmpGalleryTestTags.STATS_BAR),
        )
        Spacer(modifier = Modifier.height(4.dp))
        BasicText(
            text = cacheState.status,
            style = galleryTextStyle(AccentColor, TEXT_LABEL_SP, FontWeight.Normal),
            modifier = Modifier.testTag(KmpGalleryTestTags.CACHE_ACTION_STATUS),
        )
        Spacer(modifier = Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionPillButton(
                label = "Trim Memory",
                onClick = { cacheState.trim(requestManager) },
                testTag = KmpGalleryTestTags.TRIM_MEMORY_BUTTON,
            )
            ActionPillButton(
                label = "Clear Memory",
                onClick = { cacheState.clear(requestManager) },
                testTag = KmpGalleryTestTags.CLEAR_MEMORY_BUTTON,
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        ComposeResourcesShowcaseRow()
    }
}

@Composable
@NonRestartableComposable
private fun ActionPillButton(label: String, onClick: () -> Unit, testTag: String) {
    Box(
        modifier =
            Modifier.clip(SmallCardShape)
                .background(AccentColor)
                .clickable(onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 6.dp)
                .testTag(testTag)
    ) {
        BasicText(
            text = label,
            style = galleryTextStyle(SurfaceBackground, TEXT_LABEL_SP, FontWeight.SemiBold),
        )
    }
}

@Composable
@NonRestartableComposable
private fun GalleryGrid(
    items: List<GalleryItem>,
    gridState: LazyGridState,
    onItemSelected: (GalleryItem) -> Unit,
    modifier: Modifier,
) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(GRID_COLUMNS),
        state = gridState,
        contentPadding = PaddingValues(bottom = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = modifier.fillMaxSize().testTag(KmpGalleryTestTags.GRID),
    ) {
        items(items = items, key = { it.id }) { item ->
            GalleryGridCard(item = item, onClick = { onItemSelected(item) })
        }
    }
}

@Composable
@NonRestartableComposable
private fun GalleryGridCard(item: GalleryItem, onClick: () -> Unit) {
    Column(
        modifier =
            Modifier.fillMaxWidth()
                .clip(CardShape)
                .background(CardBackground)
                .border(1.dp, CardBorder, CardShape)
                .clickable(onClick = onClick)
                .padding(8.dp)
                .testTag(KmpGalleryTestTags.gridItem(item.id))
    ) {
        GalleryGridThumbnail(item = item)
        Spacer(modifier = Modifier.height(6.dp))
        BasicText(
            text = item.title,
            style = galleryTextStyle(PrimaryTextColor, TEXT_CARD_TITLE_SP, FontWeight.Medium),
        )
        BasicText(
            text = item.format.label,
            style = galleryTextStyle(SecondaryTextColor, TEXT_CAPTION_SP, FontWeight.Normal),
        )
    }
}

@Composable
@NonRestartableComposable
private fun GalleryGridThumbnail(item: GalleryItem) {
    Box(
        modifier =
            Modifier.fillMaxWidth()
                .height(88.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(LoadingPlaceholderColor)
    ) {
        GlideImage(
            model = item.url,
            contentDescription = item.title,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
            loading = placeholder(Res.drawable.sample_loading_placeholder),
            failure = placeholder(Res.drawable.sample_error_placeholder),
            transition = CrossFade(durationMillis = GRID_CROSSFADE_MS),
            requestBuilderTransform = { builder ->
                builder.override(GRID_THUMBNAIL_PX, GRID_THUMBNAIL_PX)
            },
        )
        if (item.isAnimated) {
            FormatBadge(
                label = "GIF",
                backgroundColor = GifBadgeColor,
                modifier =
                    Modifier.align(Alignment.TopEnd)
                        .padding(6.dp)
                        .testTag(KmpGalleryTestTags.animatedBadge(item.id)),
            )
        } else if (item.format == SampleImageFormat.ERROR) {
            FormatBadge(
                label = "ERR",
                backgroundColor = ErrorBadgeColor,
                modifier = Modifier.align(Alignment.TopEnd).padding(6.dp),
            )
        }
    }
}

@Composable
@NonRestartableComposable
private fun FormatBadge(label: String, backgroundColor: Color, modifier: Modifier) {
    val badgeStyle = galleryTextStyle(SurfaceBackground, TEXT_BADGE_SP, FontWeight.Bold)
    Box(
        modifier =
            modifier
                .clip(BadgeShape)
                .background(backgroundColor)
                .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        BasicText(text = label, style = badgeStyle)
    }
}

@Composable
@NonRestartableComposable
private fun GalleryDetailView(item: GalleryItem, onBack: () -> Unit, modifier: Modifier) {
    Column(
        modifier =
            modifier
                .fillMaxSize()
                .clip(CardShape)
                .background(CardBackground)
                .border(1.dp, CardBorder, CardShape)
                .padding(12.dp)
                .testTag(KmpGalleryTestTags.DETAIL_SCREEN)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ActionPillButton(
                label = "Back",
                onClick = onBack,
                testTag = KmpGalleryTestTags.DETAIL_BACK_BUTTON,
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column {
                BasicText(
                    text = item.title,
                    style = galleryTextStyle(PrimaryTextColor, TEXT_SUBHEADER_SP, FontWeight.Bold),
                )
                BasicText(
                    text = item.subtitle,
                    style = galleryTextStyle(SecondaryTextColor, TEXT_LABEL_SP, FontWeight.Normal),
                )
            }
        }
        Spacer(modifier = Modifier.height(12.dp))
        GlideSubcomposition(
            model = item.url,
            modifier =
                Modifier.fillMaxWidth()
                    .weight(1f)
                    .clip(SmallCardShape)
                    .background(LoadingPlaceholderColor)
                    .testTag(KmpGalleryTestTags.DETAIL_SUBCOMPOSITION),
            transition = CrossFade(durationMillis = DETAIL_CROSSFADE_MS),
            requestBuilderTransform = { builder ->
                builder.override(DETAIL_IMAGE_PX, DETAIL_IMAGE_PX)
            },
        ) {
            DetailSubcompositionContent(item = item, state = state, painter = painter)
        }
    }
}

@Composable
@NonRestartableComposable
private fun DetailSubcompositionContent(
    item: GalleryItem,
    state: RequestState,
    painter: androidx.compose.ui.graphics.painter.Painter,
) {
    when (state) {
        RequestState.Loading ->
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.fillMaxSize().testTag(KmpGalleryTestTags.DETAIL_STATE_LOADING),
            ) {
                BasicText(
                    text = "Loading ${item.format.label}...",
                    style = galleryTextStyle(PrimaryTextColor, TEXT_BODY_SP, FontWeight.Normal),
                )
            }
        is RequestState.Success ->
            Box(
                modifier = Modifier.fillMaxSize().testTag(KmpGalleryTestTags.DETAIL_STATE_SUCCESS)
            ) {
                Image(
                    painter = painter,
                    contentDescription = item.title,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
                FormatBadge(
                    label = "Loaded (${state.dataSource.name})",
                    backgroundColor = AccentColor,
                    modifier = Modifier.align(Alignment.BottomStart).padding(8.dp),
                )
            }
        is RequestState.Failure ->
            Box(
                contentAlignment = Alignment.Center,
                modifier =
                    Modifier.fillMaxSize()
                        .background(FailurePlaceholderColor)
                        .padding(16.dp)
                        .testTag(KmpGalleryTestTags.DETAIL_STATE_FAILURE),
            ) {
                BasicText(
                    text = "Failed: ${state.throwable?.message ?: "Image load error"}",
                    style =
                        galleryTextStyle(PrimaryTextColor, TEXT_CARD_TITLE_SP, FontWeight.Normal),
                )
            }
    }
}
