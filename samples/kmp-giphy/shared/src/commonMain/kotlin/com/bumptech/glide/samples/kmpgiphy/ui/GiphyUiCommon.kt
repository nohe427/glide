package com.bumptech.glide.samples.kmpgiphy.ui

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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bumptech.glide.compose.GlideRequestManager
import com.bumptech.glide.core.MemoryPressure
import com.bumptech.glide.samples.kmpgiphy.KmpGiphyTestTags
import com.bumptech.glide.samples.kmpgiphy.data.GiphyRequestStats

internal object GiphyPalette {
    val SurfaceBackground = Color(0xFF0B1120)
    val CardBackground = Color(0xFF162033)
    val ElevatedSurface = Color(0xFF1E293B)
    val CardBorder = Color(0xFF334155)
    val AccentColor = Color(0xFF38BDF8)
    val ActiveToggleColor = Color(0xFF22C55E)
    val GifBadgeColor = Color(0xFFF59E0B)
    val ErrorBadgeColor = Color(0xFFEF4444)
    val LoadingPlaceholderColor = Color(0xFF273549)
    val FailurePlaceholderColor = Color(0xFF7F1D1D)
    val PrimaryTextColor = Color(0xFFF8FAFC)
    val SecondaryTextColor = Color(0xFF94A3B8)
}

private const val PILL_CORNER_DP = 8
private const val BADGE_CORNER_DP = 4
private const val PANEL_CORNER_DP = 10
private const val TEXT_SMALL_SP = 12
private const val TEXT_TINY_SP = 10

@Stable
internal class GiphyCacheControlsState(initialMemoryBytes: Long) {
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
internal fun GiphyActionPillButton(
    label: String,
    onClick: () -> Unit,
    testTag: String,
    backgroundColor: Color = GiphyPalette.AccentColor,
    textColor: Color = GiphyPalette.SurfaceBackground,
) {
    Box(
        modifier =
            Modifier.clip(RoundedCornerShape(PILL_CORNER_DP.dp))
                .background(backgroundColor)
                .clickable(onClick = onClick)
                .padding(horizontal = 10.dp, vertical = 5.dp)
                .testTag(testTag)
    ) {
        BasicText(
            text = label,
            style =
                TextStyle(
                    color = textColor,
                    fontSize = TEXT_SMALL_SP.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
        )
    }
}

@Composable
internal fun GiphyFormatBadge(
    label: String,
    backgroundColor: Color,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier =
            modifier
                .clip(RoundedCornerShape(BADGE_CORNER_DP.dp))
                .background(backgroundColor)
                .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        BasicText(
            text = label,
            style =
                TextStyle(
                    color = GiphyPalette.SurfaceBackground,
                    fontSize = TEXT_TINY_SP.sp,
                    fontWeight = FontWeight.Bold,
                ),
        )
    }
}

@Composable
internal fun GiphyStatsAndCachePanel(
    requestStats: GiphyRequestStats,
    activePreloadCount: Int,
    cacheState: GiphyCacheControlsState,
    requestManager: GlideRequestManager?,
) {
    Column(
        modifier =
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(PANEL_CORNER_DP.dp))
                .background(GiphyPalette.ElevatedSurface)
                .border(1.dp, GiphyPalette.CardBorder, RoundedCornerShape(PANEL_CORNER_DP.dp))
                .padding(8.dp)
    ) {
        BasicText(
            text =
                "Requests: ${requestStats.totalRequests} | " +
                    "Failed: ${requestStats.failedRequests} | " +
                    "Preload: $activePreloadCount | " +
                    "Mem: ${cacheState.memoryCacheBytes}B",
            style = TextStyle(color = GiphyPalette.SecondaryTextColor, fontSize = TEXT_SMALL_SP.sp),
            modifier = Modifier.testTag(KmpGiphyTestTags.STATS_BAR),
        )
        Spacer(modifier = Modifier.height(2.dp))
        BasicText(
            text = cacheState.status,
            style = TextStyle(color = GiphyPalette.AccentColor, fontSize = TEXT_SMALL_SP.sp),
            modifier = Modifier.testTag(KmpGiphyTestTags.CACHE_ACTION_STATUS),
        )
        Spacer(modifier = Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GiphyActionPillButton(
                label = "Trim Memory",
                onClick = { cacheState.trim(requestManager) },
                testTag = KmpGiphyTestTags.TRIM_MEMORY_BUTTON,
            )
            GiphyActionPillButton(
                label = "Clear Memory",
                onClick = { cacheState.clear(requestManager) },
                testTag = KmpGiphyTestTags.CLEAR_MEMORY_BUTTON,
            )
        }
    }
}
