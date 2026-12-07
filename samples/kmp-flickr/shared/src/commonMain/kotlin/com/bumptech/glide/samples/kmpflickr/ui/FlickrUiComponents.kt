package com.bumptech.glide.samples.kmpflickr.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bumptech.glide.samples.kmpflickr.FlickrCacheStats
import com.bumptech.glide.samples.kmpflickr.api.FlickrRequestStats
import com.bumptech.glide.samples.kmpflickr.api.Query

@Suppress("MagicNumber")
internal object FlickrColors {
    val SurfaceBackground = Color(0xFF0F172A)
    val CardBackground = Color(0xFF1E293B)
    val CardBorder = Color(0xFF334155)
    val AccentBlue = Color(0xFF38BDF8)
    val FlickrPink = Color(0xFFFF0084)
    val LiveGreen = Color(0xFF22C55E)
    val OfflineAmber = Color(0xFFF59E0B)
    val ErrorSurface = Color(0xFF7F1D1D)
    val ErrorBorder = Color(0xFFEF4444)
    val PrimaryText = Color(0xFFF8FAFC)
    val SecondaryText = Color(0xFF94A3B8)
    val DarkButtonText = Color(0xFF0F172A)
}

@Immutable
internal data class FlickrHeaderState(
    val searchInput: String,
    val activeQuery: Query?,
    val isOfflineMode: Boolean,
    val canToggleOfflineMode: Boolean,
    val activeTab: FlickrDisplayTab,
    val cacheStats: FlickrCacheStats,
    val requestStats: FlickrRequestStats,
    val resultCount: Int,
)

@Immutable
internal data class FlickrHeaderActions(
    val onSearchInputChanged: (String) -> Unit,
    val onSearchSubmitted: () -> Unit,
    val onRecentClicked: () -> Unit,
    val onToggleOfflineMode: () -> Unit,
    val onTabSelected: (FlickrDisplayTab) -> Unit,
    val onClearMemory: () -> Unit,
)

private const val BYTES_PER_KB = 1024L
private const val BYTES_PER_MB = 1024L * 1024L
private const val TENTHS_FACTOR = 10L
private val CardShape = RoundedCornerShape(10.dp)
private val ControlShape = RoundedCornerShape(8.dp)
private val BadgeShape = RoundedCornerShape(6.dp)

internal fun formatByteCount(bytes: Long): String =
    when {
        bytes < BYTES_PER_KB -> "${bytes} B"
        bytes < BYTES_PER_MB -> "${bytes / BYTES_PER_KB} KB"
        else -> {
            val wholeMb = bytes / BYTES_PER_MB
            val tenths = ((bytes % BYTES_PER_MB) * TENTHS_FACTOR) / BYTES_PER_MB
            "$wholeMb.$tenths MB"
        }
    }

@Composable
internal fun FlickrSearchHeader(
    state: FlickrHeaderState,
    actions: FlickrHeaderActions,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .clip(CardShape)
                .background(FlickrColors.CardBackground)
                .border(1.dp, FlickrColors.CardBorder, CardShape)
                .padding(12.dp)
    ) {
        HeaderTitleRow(
            activeQuery = state.activeQuery,
            resultCount = state.resultCount,
            isOfflineMode = state.isOfflineMode,
            canToggleOfflineMode = state.canToggleOfflineMode,
            onToggleOfflineMode = actions.onToggleOfflineMode,
        )
        Spacer(modifier = Modifier.height(8.dp))
        SearchControlsRow(
            searchInput = state.searchInput,
            onSearchInputChanged = actions.onSearchInputChanged,
            onSearchSubmitted = actions.onSearchSubmitted,
            onRecentClicked = actions.onRecentClicked,
        )
        Spacer(modifier = Modifier.height(8.dp))
        FlickrTabSelector(activeTab = state.activeTab, onTabSelected = actions.onTabSelected)
        Spacer(modifier = Modifier.height(8.dp))
        FlickrCacheStatsBar(
            cacheStats = state.cacheStats,
            requestStats = state.requestStats,
            onClearMemory = actions.onClearMemory,
        )
    }
}

@Composable
private fun HeaderTitleRow(
    activeQuery: Query?,
    resultCount: Int,
    isOfflineMode: Boolean,
    canToggleOfflineMode: Boolean,
    onToggleOfflineMode: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            BasicText(
                text = "Glide Flickr Demo",
                style =
                    TextStyle(
                        color = FlickrColors.PrimaryText,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                modifier = Modifier.testTag(KmpFlickrTestTags.TITLE),
            )
            val querySummary =
                if (activeQuery == null) {
                    "No active query ($resultCount photos)"
                } else {
                    "Query: \"${activeQuery.description}\" ($resultCount photos)"
                }
            BasicText(
                text = querySummary,
                style = TextStyle(color = FlickrColors.SecondaryText, fontSize = 12.sp),
            )
        }
        FlickrPillButton(
            label = if (isOfflineMode) "Offline" else "Live",
            backgroundColor =
                if (isOfflineMode) FlickrColors.OfflineAmber else FlickrColors.LiveGreen,
            textColor = FlickrColors.DarkButtonText,
            enabled = canToggleOfflineMode,
            onClick = onToggleOfflineMode,
            modifier =
                Modifier.semantics {
                        contentDescription = if (isOfflineMode) "Offline mode" else "Live mode"
                    }
                    .testTag(KmpFlickrTestTags.OFFLINE_TOGGLE),
        )
    }
}

@Composable
private fun SearchControlsRow(
    searchInput: String,
    onSearchInputChanged: (String) -> Unit,
    onSearchSubmitted: () -> Unit,
    onRecentClicked: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        BasicTextField(
            value = searchInput,
            onValueChange = onSearchInputChanged,
            singleLine = true,
            textStyle = TextStyle(color = FlickrColors.PrimaryText, fontSize = 13.sp),
            cursorBrush = SolidColor(FlickrColors.AccentBlue),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onSearchSubmitted() }),
            modifier =
                Modifier.weight(1f)
                    .clip(ControlShape)
                    .background(FlickrColors.SurfaceBackground)
                    .border(1.dp, FlickrColors.CardBorder, ControlShape)
                    .padding(horizontal = 10.dp, vertical = 8.dp)
                    .testTag(KmpFlickrTestTags.SEARCH_FIELD),
            decorationBox = { innerTextField ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (searchInput.isEmpty()) {
                        BasicText(
                            text = "Search Flickr (e.g. airplane, sunset)...",
                            style = TextStyle(color = FlickrColors.SecondaryText, fontSize = 13.sp),
                        )
                    }
                    innerTextField()
                }
            },
        )
        FlickrPillButton(
            label = "Search",
            backgroundColor = FlickrColors.AccentBlue,
            textColor = FlickrColors.DarkButtonText,
            onClick = onSearchSubmitted,
            modifier = Modifier.testTag(KmpFlickrTestTags.SEARCH_BUTTON),
        )
        FlickrPillButton(
            label = "Recent",
            backgroundColor = FlickrColors.FlickrPink,
            textColor = FlickrColors.PrimaryText,
            onClick = onRecentClicked,
            modifier = Modifier.testTag(KmpFlickrTestTags.RECENT_BUTTON),
        )
    }
}

@Composable
private fun FlickrTabSelector(
    activeTab: FlickrDisplayTab,
    onTabSelected: (FlickrDisplayTab) -> Unit,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        for (tab in FlickrDisplayTab.entries) {
            val isSelected = tab == activeTab
            Box(
                contentAlignment = Alignment.Center,
                modifier =
                    Modifier.weight(1f)
                        .clip(ControlShape)
                        .background(
                            if (isSelected) FlickrColors.AccentBlue
                            else FlickrColors.SurfaceBackground
                        )
                        .border(
                            width = 1.dp,
                            color =
                                if (isSelected) FlickrColors.AccentBlue
                                else FlickrColors.CardBorder,
                            shape = ControlShape,
                        )
                        .clickable { onTabSelected(tab) }
                        .semantics {
                            role = Role.Tab
                            selected = isSelected
                        }
                        .padding(vertical = 8.dp)
                        .testTag(KmpFlickrTestTags.tab(tab)),
            ) {
                BasicText(
                    text = tab.label,
                    style =
                        TextStyle(
                            color =
                                if (isSelected) {
                                    FlickrColors.DarkButtonText
                                } else {
                                    FlickrColors.PrimaryText
                                },
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                )
            }
        }
    }
}

@Composable
internal fun FlickrCacheStatsBar(
    cacheStats: FlickrCacheStats,
    requestStats: FlickrRequestStats,
    onClearMemory: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier =
            modifier
                .fillMaxWidth()
                .clip(ControlShape)
                .background(FlickrColors.SurfaceBackground)
                .border(1.dp, FlickrColors.CardBorder, ControlShape)
                .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        val currentFormatted = formatByteCount(cacheStats.memoryCacheCurrentSizeBytes)
        val maxFormatted = formatByteCount(cacheStats.memoryCacheMaxSizeBytes)
        BasicText(
            text =
                "Mem: $currentFormatted / $maxFormatted " +
                    "(${cacheStats.memoryCacheCurrentSizeBytes}B) | " +
                    "Req: ${requestStats.totalRequests} " +
                    "(API: ${requestStats.apiRequests}, " +
                    "Img: ${requestStats.imageRequests}, " +
                    "Thumb: ${requestStats.thumbnailRequests}, " +
                    "Full: ${requestStats.fullResRequests}, " +
                    "Err: ${requestStats.failedRequests})",
            style = TextStyle(color = FlickrColors.SecondaryText, fontSize = 11.sp),
            modifier = Modifier.weight(1f).testTag(KmpFlickrTestTags.CACHE_STATS),
        )
        FlickrPillButton(
            label = "Clear Memory",
            backgroundColor = FlickrColors.CardBackground,
            textColor = FlickrColors.AccentBlue,
            onClick = onClearMemory,
            modifier =
                Modifier.border(1.dp, FlickrColors.AccentBlue, ControlShape)
                    .testTag(KmpFlickrTestTags.CLEAR_MEMORY_BUTTON),
        )
    }
}

@Composable
internal fun FlickrStatusBanners(
    loadingQuery: Query?,
    errorQuery: Query?,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = modifier.fillMaxWidth()) {
        if (loadingQuery != null) {
            Box(
                modifier =
                    Modifier.fillMaxWidth()
                        .clip(ControlShape)
                        .background(FlickrColors.CardBackground)
                        .border(1.dp, FlickrColors.AccentBlue, ControlShape)
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                        .semantics(mergeDescendants = true) {}
                        .testTag(KmpFlickrTestTags.LOADING_BANNER)
            ) {
                BasicText(
                    text = "Searching for \"${loadingQuery.description}\" on Flickr",
                    style = TextStyle(color = FlickrColors.PrimaryText, fontSize = 13.sp),
                )
            }
        }
        if (errorQuery != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier =
                    Modifier.fillMaxWidth()
                        .clip(ControlShape)
                        .background(FlickrColors.ErrorSurface)
                        .border(1.dp, FlickrColors.ErrorBorder, ControlShape)
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                        .semantics(mergeDescendants = true) {}
                        .testTag(KmpFlickrTestTags.ERROR_BANNER),
            ) {
                BasicText(
                    text =
                        "Search for \"${errorQuery.description}\" failed, " +
                            "check your network connection and try again",
                    style = TextStyle(color = FlickrColors.PrimaryText, fontSize = 13.sp),
                    modifier = Modifier.weight(1f),
                )
                FlickrPillButton(
                    label = "Retry",
                    backgroundColor = FlickrColors.PrimaryText,
                    textColor = FlickrColors.ErrorSurface,
                    onClick = onRetry,
                    modifier = Modifier.testTag(KmpFlickrTestTags.RETRY_BUTTON),
                )
            }
        }
    }
}

@Composable
internal fun FlickrPillButton(
    label: String,
    backgroundColor: Color,
    textColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val textStyle = TextStyle(color = textColor, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    Box(
        contentAlignment = Alignment.Center,
        modifier =
            modifier
                .clip(ControlShape)
                .background(backgroundColor)
                .clickable(enabled = enabled, onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 7.dp),
    ) {
        BasicText(text = label, style = textStyle)
    }
}

@Composable
internal fun FlickrStatusBadge(
    text: String,
    backgroundColor: Color,
    textColor: Color,
    modifier: Modifier = Modifier,
) {
    val textStyle = TextStyle(color = textColor, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    Box(
        modifier =
            modifier
                .clip(BadgeShape)
                .background(backgroundColor)
                .padding(horizontal = 8.dp, vertical = 4.dp)
                .semantics(mergeDescendants = true) {}
    ) {
        BasicText(text = text, style = textStyle)
    }
}
