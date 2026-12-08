@file:OptIn(ExperimentalWasmJsInterop::class)

package com.bumptech.glide.samples.kmpgallery

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.ComposeViewport
import com.bumptech.glide.compose.GlideRequestManager
import com.bumptech.glide.core.load.engine.cache.DEFAULT_WASM_DISK_CACHE_NAME
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.js
import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.Element

internal enum class GalleryLaunchMode(val queryValue: String, val label: String) {
    OFFLINE(queryValue = "offline", label = "Offline MockEngine"),
    LIVE(queryValue = "live", label = "Live Ktor Fetch"),
}

internal object WasmGalleryTestTags {
    const val MODE_BAR: String = "wasm_gallery_mode_bar"
    const val MODE_STATUS: String = "wasm_gallery_mode_status"
    const val MODE_TOGGLE_BUTTON: String = "wasm_gallery_mode_toggle"
}

private val SurfaceBackground = Color(0xFF0F172A)
private val BarBackground = Color(0xFF1E293B)
private val BarBorder = Color(0xFF334155)
private val PrimaryText = Color(0xFFF8FAFC)
private val SecondaryText = Color(0xFF94A3B8)
private val AccentColor = Color(0xFF38BDF8)

internal fun parseGalleryLaunchMode(search: String): GalleryLaunchMode {
    val query = search.removePrefix("?")
    val modeValue =
        query
            .split('&')
            .asSequence()
            .mapNotNull { pair ->
                val separatorIndex = pair.indexOf('=')
                if (separatorIndex > 0) {
                    pair.substring(0, separatorIndex) to pair.substring(separatorIndex + 1)
                } else {
                    null
                }
            }
            .firstOrNull { (key, _) -> key.equals("mode", ignoreCase = true) }
            ?.second
            ?.lowercase()
    return when (modeValue) {
        GalleryLaunchMode.LIVE.queryValue -> GalleryLaunchMode.LIVE
        else -> GalleryLaunchMode.OFFLINE
    }
}

fun main() {
    val initialMode = parseGalleryLaunchMode(window.location.search)
    val body = document.body
    if (body != null) {
        mountGalleryViewport(viewportContainer = body, initialMode = initialMode)
    } else {
        document.addEventListener(
            type = "DOMContentLoaded",
            callback = {
                val loadedBody = requireNotNull(document.body) { "document.body is unavailable" }
                mountGalleryViewport(viewportContainer = loadedBody, initialMode = initialMode)
            },
        )
    }
}

@OptIn(ExperimentalComposeUiApi::class)
internal fun mountGalleryViewport(
    viewportContainer: Element,
    initialMode: GalleryLaunchMode = GalleryLaunchMode.OFFLINE,
) {
    ComposeViewport(viewportContainer) { WasmGalleryRoot(initialMode = initialMode) }
}

private const val DEFAULT_FALLBACK_LIVE_BASE_URL = "http://localhost"

internal fun resolveWasmLiveBaseUrl(locationHref: String = window.location.href): String {
    val resolved = jsResolveDirectoryUrl(locationHref)
    return if (
        resolved.startsWith("http://", ignoreCase = true) ||
            resolved.startsWith("https://", ignoreCase = true)
    ) {
        resolved.trimEnd('/')
    } else {
        DEFAULT_FALLBACK_LIVE_BASE_URL
    }
}

private fun jsResolveDirectoryUrl(locationHref: String): String =
    js(
        """(() => {
            try {
                return new URL('.', locationHref).href;
            } catch (_e) {
                return '';
            }
        })()"""
    )

@Composable
internal fun WasmGalleryRoot(
    initialMode: GalleryLaunchMode = GalleryLaunchMode.OFFLINE,
    items: List<GalleryItem>? = null,
    cacheNamePrefix: String = DEFAULT_WASM_DISK_CACHE_NAME,
    liveBaseUrl: String = remember { resolveWasmLiveBaseUrl() },
    requestTracker: GalleryRequestTracker? = null,
    modifier: Modifier = Modifier,
) {
    var activeMode by remember(initialMode) { mutableStateOf(initialMode) }
    val activeItems =
        remember(activeMode, items, liveBaseUrl) {
            items
                ?: when (activeMode) {
                    GalleryLaunchMode.OFFLINE -> SampleFixtures.defaultCatalog()
                    GalleryLaunchMode.LIVE -> SampleFixtures.liveCatalog(baseUrl = liveBaseUrl)
                }
        }
    val tracker = remember(requestTracker) { requestTracker ?: GalleryRequestTracker() }
    val platformContext =
        remember(activeMode, cacheNamePrefix) {
            WasmGalleryPlatformContext(
                cacheName = wasmCacheNameForMode(activeMode.queryValue, cacheNamePrefix)
            )
        }
    val requestManager =
        remember(activeMode, platformContext, tracker) {
            val httpClient =
                when (activeMode) {
                    GalleryLaunchMode.OFFLINE -> createOfflineHttpClient(tracker = tracker)
                    GalleryLaunchMode.LIVE -> createPlatformHttpClient(tracker = tracker)
                }
            val core =
                createSampleGlideCore(
                    platformContext = platformContext,
                    httpClient = httpClient,
                    closeClientOnShutdown = true,
                )
            GlideRequestManager(core)
        }

    DisposableEffect(requestManager, tracker) {
        tracker.reset()
        onDispose { requestManager.glideCore.shutdown() }
    }

    Column(modifier = modifier.fillMaxSize().background(SurfaceBackground)) {
        WasmModeToolbar(
            mode = activeMode,
            onToggleMode = {
                activeMode =
                    when (activeMode) {
                        GalleryLaunchMode.OFFLINE -> GalleryLaunchMode.LIVE
                        GalleryLaunchMode.LIVE -> GalleryLaunchMode.OFFLINE
                    }
            },
        )
        KmpGalleryApp(
            items = activeItems,
            requestManager = requestManager,
            requestTracker = tracker,
            modifier = Modifier.weight(1f).fillMaxWidth(),
        )
    }
}

@Composable
private fun WasmModeToolbar(mode: GalleryLaunchMode, onToggleMode: () -> Unit) {
    val toggleLabel =
        when (mode) {
            GalleryLaunchMode.OFFLINE -> "Switch to Live"
            GalleryLaunchMode.LIVE -> "Switch to Offline"
        }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier =
            Modifier.fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(BarBackground)
                .border(1.dp, BarBorder, RoundedCornerShape(8.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .testTag(WasmGalleryTestTags.MODE_BAR),
    ) {
        Column {
            BasicText(
                text = "WasmJs Mode: ${mode.label}",
                style =
                    TextStyle(
                        color = PrimaryText,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                modifier = Modifier.testTag(WasmGalleryTestTags.MODE_STATUS),
            )
            BasicText(
                text = "Toggle query param ?mode=offline or ?mode=live",
                style = TextStyle(color = SecondaryText, fontSize = 11.sp),
            )
        }
        Box(
            modifier =
                Modifier.clip(RoundedCornerShape(6.dp))
                    .background(AccentColor)
                    .clickable(onClick = onToggleMode)
                    .padding(horizontal = 10.dp, vertical = 6.dp)
                    .testTag(WasmGalleryTestTags.MODE_TOGGLE_BUTTON)
        ) {
            BasicText(
                text = toggleLabel,
                style =
                    TextStyle(
                        color = SurfaceBackground,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                    ),
            )
        }
    }
}
