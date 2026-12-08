@file:Suppress("MatchingDeclarationName")

package com.bumptech.glide.samples.kmpsvg

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bumptech.glide.compose.CrossFade
import com.bumptech.glide.compose.GlideRequestBuilder
import com.bumptech.glide.compose.GlideRequestManager
import com.bumptech.glide.compose.GlideSubcomposition
import com.bumptech.glide.compose.LocalGlideRequestManager
import com.bumptech.glide.compose.RequestState
import com.bumptech.glide.compose.resources.ProvideGlideResourcesRequestManager
import com.bumptech.glide.samples.kmpsvg.resources.Res
import com.bumptech.glide.samples.kmpsvg.resources.image_error
import com.bumptech.glide.samples.kmpsvg.resources.image_loading
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import org.jetbrains.compose.resources.painterResource

/** Scale type options cycled by [KmpSvgApp], mirroring `samples/svg` `ImageView.ScaleType`. */
enum class SvgScaleTypeOption(val label: String, val contentScale: ContentScale) {
    FIT(label = "Fit", contentScale = ContentScale.Fit),
    CROP(label = "Crop", contentScale = ContentScale.Crop),
    INSIDE(label = "Inside", contentScale = ContentScale.Inside),
    FILL_BOUNDS(label = "FillBounds", contentScale = ContentScale.FillBounds),
}

/** Remote SVG source mode toggled in [KmpSvgApp]. */
enum class RemoteSvgMode(val label: String) {
    OFFLINE_VALID(label = "Offline Mock SVG"),
    OFFLINE_MALFORMED(label = "Malformed SVG (Error Test)"),
    LIVE_URL(label = "Live URL (clker.com)"),
}

/** Stable `Modifier.testTag` constants for Compose UI testing of [KmpSvgApp]. */
object KmpSvgTestTags {
    const val ROOT: String = "kmp_svg_root"
    const val DESCRIPTION: String = "kmp_svg_description"
    const val CLEAR_CACHE_BUTTON: String = "kmp_svg_clear_cache"
    const val RELOAD_BUTTON: String = "kmp_svg_reload"
    const val CYCLE_SCALE_BUTTON: String = "kmp_svg_cycle_scale"
    const val SCALE_STATUS: String = "kmp_svg_scale_status"
    const val REMOTE_MODE_BUTTON: String = "kmp_svg_remote_mode"
    const val REMOTE_MODE_STATUS: String = "kmp_svg_remote_mode_status"
    const val LOCAL_PANEL: String = "kmp_svg_local_panel"
    const val REMOTE_PANEL: String = "kmp_svg_remote_panel"
    const val LOCAL_IMAGE: String = "kmp_svg_local_image"
    const val REMOTE_IMAGE: String = "kmp_svg_remote_image"
    const val LOCAL_STATE_BADGE: String = "kmp_svg_local_state_badge"
    const val REMOTE_STATE_BADGE: String = "kmp_svg_remote_state_badge"
    const val CACHE_STATUS: String = "kmp_svg_cache_status"
}

private val SurfaceBackground = Color(0xFF0F172A)
private val CardBackground = Color(0xFF1E293B)
private val CardBorder = Color(0xFF334155)
private val AccentColor = Color(0xFF38BDF8)
private val LocalPanelBackdrop = Color(0xFF880088)
private val RemotePanelBackdrop = Color(0xFF008888)
private val BadgeBackground = Color(0xCC0F172A)
private val FailureBadgeBackground = Color(0xCC991B1B)
private val PrimaryTextColor = Color(0xFFF8FAFC)
private val SecondaryTextColor = Color(0xFFCBD5E1)

private const val SVG_CROSSFADE_MS = 200
private const val DESCRIPTION_TEXT =
    "An Android robot playing with a blue linen appears below after a dot-dot-dot loading " +
        "image on both the left and the right side. The left is loaded from a local SVG model " +
        "and the right from Ktor."

private class KmpSvgUiState(initialRemoteMode: RemoteSvgMode) {
    var scaleOption by mutableStateOf(SvgScaleTypeOption.FIT)
    var remoteMode by mutableStateOf(initialRemoteMode)
    var reloadGeneration by mutableIntStateOf(0)
    var clearCount by mutableIntStateOf(0)
    var clearTriggerCount by mutableIntStateOf(0)
    var isClearingCache by mutableStateOf(false)
    var memoryCacheBytes by mutableLongStateOf(0L)

    fun refreshMemoryBytes(manager: GlideRequestManager?) {
        memoryCacheBytes = manager?.glideCore?.memoryCache?.currentSize ?: 0L
    }
}

private data class SvgPlaceholderPainters(
    val loading: Painter,
    val error: Painter,
    val requestTransform: (GlideRequestBuilder) -> GlideRequestBuilder,
)

private data class SvgPanelSpec(
    val title: String,
    val model: Any,
    val backdropColor: Color,
    val contentDescription: String,
    val panelTestTag: String,
    val imageTestTag: String,
    val badgeTestTag: String,
)

internal class SvgAppTestHooks(
    val platformContextOverride: SvgPlatformContext? = null,
    val offlineEngineFactory: ((SvgRequestTracker) -> HttpClientEngine)? = null,
    val liveEngineFactory: (() -> HttpClientEngine)? = null,
    val onRequestManagerResolved: ((GlideRequestManager) -> Unit)? = null,
)

private class OwnedSvgRequestManagerSession(
    val manager: GlideRequestManager,
    val routingEngine: SwitchingSvgHttpClientEngine,
)

/**
 * Compose Multiplatform SVG sample screen mirroring `samples/svg` `MainActivity`, displaying a
 * local [com.bumptech.glide.samples.kmpsvg.svg.LocalSvgModel] panel and a remote Ktor SVG panel
 * side by side with cache, scale-type, and error-mode controls.
 */
@Composable
fun KmpSvgApp(
    requestManager: GlideRequestManager? = null,
    initialRemoteMode: RemoteSvgMode = RemoteSvgMode.OFFLINE_VALID,
    requestTracker: SvgRequestTracker? = null,
    onClearDiskCache: (suspend () -> Unit)? = null,
) {
    KmpSvgAppHost(
        requestManager = requestManager,
        initialRemoteMode = initialRemoteMode,
        requestTracker = requestTracker,
        onClearDiskCache = onClearDiskCache,
    )
}

@Composable
internal fun KmpSvgAppHost(
    requestManager: GlideRequestManager? = null,
    initialRemoteMode: RemoteSvgMode = RemoteSvgMode.OFFLINE_VALID,
    requestTracker: SvgRequestTracker? = null,
    onClearDiskCache: (suspend () -> Unit)? = null,
    testHooks: SvgAppTestHooks? = null,
) {
    val ownedTracker = remember(requestTracker) { requestTracker ?: SvgRequestTracker() }
    val requestStats by ownedTracker.stats.collectAsState()
    val uiState = remember(initialRemoteMode) { KmpSvgUiState(initialRemoteMode) }

    if (LocalInspectionMode.current && requestManager == null) {
        KmpSvgContent(
            uiState = uiState,
            providedManager = null,
            requestStats = requestStats,
            onClearDiskCache = onClearDiskCache,
        )
    } else {
        val useLiveClient = uiState.remoteMode == RemoteSvgMode.LIVE_URL
        val baseManager =
            rememberEffectiveRequestManager(
                injectedManager = requestManager,
                tracker = ownedTracker,
                useLiveHttpClient = useLiveClient,
                testHooks = testHooks,
            )
        ProvideGlideResourcesRequestManager(
            glideCore = baseManager.glideCore,
            defaultConfig = baseManager.defaultConfig,
        ) {
            val providedManager = LocalGlideRequestManager.current ?: baseManager
            SideEffect { testHooks?.onRequestManagerResolved?.invoke(providedManager) }
            KmpSvgContent(
                uiState = uiState,
                providedManager = providedManager,
                requestStats = requestStats,
                onClearDiskCache = onClearDiskCache,
            )
        }
    }
}

@Composable
private fun rememberEffectiveRequestManager(
    injectedManager: GlideRequestManager?,
    tracker: SvgRequestTracker,
    useLiveHttpClient: Boolean,
    testHooks: SvgAppTestHooks?,
): GlideRequestManager {
    val defaultPlatformContext = rememberSvgPlatformContext()
    val platformContext = testHooks?.platformContextOverride ?: defaultPlatformContext
    val resolvedOfflineFactory =
        testHooks?.offlineEngineFactory
            ?: { activeTracker ->
                createOfflineSvgMockEngine(tracker = activeTracker)
            }
    val resolvedLiveFactory = testHooks?.liveEngineFactory ?: ::createPlatformHttpClientEngine
    val ownedSession =
        remember(injectedManager, platformContext, tracker) {
            if (injectedManager != null) {
                null
            } else {
                val routingEngine =
                    SwitchingSvgHttpClientEngine(
                        initialUseLiveClient = useLiveHttpClient,
                        offlineEngineFactory = { resolvedOfflineFactory(tracker) },
                        liveEngineFactory = resolvedLiveFactory,
                    )
                val client = HttpClient(routingEngine)
                val core =
                    createSvgGlideCore(
                        platformContext = platformContext,
                        httpClient = client,
                        closeClientOnShutdown = true,
                    )
                core.registerShutdownHook { routingEngine.close() }
                OwnedSvgRequestManagerSession(
                    manager = GlideRequestManager(core),
                    routingEngine = routingEngine,
                )
            }
        }
    DisposableEffect(ownedSession) {
        onDispose {
            ownedSession?.let { session ->
                try {
                    session.manager.glideCore.shutdown()
                } finally {
                    session.routingEngine.close()
                }
            }
        }
    }
    DisposableEffect(ownedSession, useLiveHttpClient) {
        ownedSession?.routingEngine?.setUseLiveClient(useLiveHttpClient)
        onDispose {}
    }
    return injectedManager ?: requireNotNull(ownedSession).manager
}

@Composable
private fun KmpSvgContent(
    uiState: KmpSvgUiState,
    providedManager: GlideRequestManager?,
    requestStats: SvgRequestStats,
    onClearDiskCache: (suspend () -> Unit)?,
) {
    val latestManager by rememberUpdatedState(providedManager)
    val latestOnClearDiskCache by rememberUpdatedState(onClearDiskCache)
    val loadingPainter = painterResource(Res.drawable.image_loading)
    val errorPainter = painterResource(Res.drawable.image_error)
    val placeholders =
        remember(loadingPainter, errorPainter) {
            SvgPlaceholderPainters(
                loading = loadingPainter,
                error = errorPainter,
                requestTransform = { builder ->
                    builder.requestConfig {
                        placeholder(loadingPainter)
                        error(errorPainter)
                    }
                },
            )
        }

    LaunchedEffect(uiState.clearTriggerCount) {
        if (uiState.clearTriggerCount > 0 && uiState.isClearingCache) {
            val targetManager = latestManager
            val targetOnClearDiskCache = latestOnClearDiskCache
            try {
                targetManager?.glideCore?.clearMemory()
                targetManager?.glideCore?.clearDiskCache()
                targetOnClearDiskCache?.invoke()
                uiState.refreshMemoryBytes(targetManager)
                uiState.clearCount++
                uiState.reloadGeneration++
            } finally {
                uiState.isClearingCache = false
            }
        }
    }

    Column(
        modifier =
            Modifier.fillMaxSize()
                .background(SurfaceBackground)
                .padding(12.dp)
                .applyRootTestTagSemantics()
                .testTag(KmpSvgTestTags.ROOT)
    ) {
        SvgHeaderCard(uiState = uiState, requestStats = requestStats)
        Spacer(modifier = Modifier.height(10.dp))
        SvgPanelsRow(
            uiState = uiState,
            providedManager = providedManager,
            placeholders = placeholders,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun SvgHeaderCard(uiState: KmpSvgUiState, requestStats: SvgRequestStats) {
    val cacheLabel =
        if (uiState.isClearingCache) {
            "Clearing cache..."
        } else {
            "Reload #${uiState.reloadGeneration} | Clears: ${uiState.clearCount} | " +
                "Requests: ${requestStats.totalRequests} | " +
                "Failed: ${requestStats.failedRequests} | Mem: ${uiState.memoryCacheBytes}B"
        }

    Column(
        modifier =
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(CardBackground)
                .border(1.dp, CardBorder, RoundedCornerShape(10.dp))
                .padding(12.dp)
    ) {
        BasicText(
            text = DESCRIPTION_TEXT,
            style = TextStyle(color = PrimaryTextColor, fontSize = 12.sp),
            modifier = Modifier.testTag(KmpSvgTestTags.DESCRIPTION),
        )
        Spacer(modifier = Modifier.height(8.dp))
        SvgControlButtons(uiState = uiState)
        Spacer(modifier = Modifier.height(8.dp))
        BasicText(
            text = "Scale: ${uiState.scaleOption.label}",
            style =
                TextStyle(color = AccentColor, fontSize = 12.sp, fontWeight = FontWeight.Medium),
            modifier = Modifier.testTag(KmpSvgTestTags.SCALE_STATUS),
        )
        BasicText(
            text = "Remote: ${uiState.remoteMode.label}",
            style = TextStyle(color = SecondaryTextColor, fontSize = 12.sp),
            modifier = Modifier.testTag(KmpSvgTestTags.REMOTE_MODE_STATUS),
        )
        BasicText(
            text = cacheLabel,
            style = TextStyle(color = SecondaryTextColor, fontSize = 11.sp),
            modifier = Modifier.testTag(KmpSvgTestTags.CACHE_STATUS),
        )
    }
}

@Composable
private fun SvgControlButtons(uiState: KmpSvgUiState) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        SvgActionButton(
            label = "Clear Cache",
            testTag = KmpSvgTestTags.CLEAR_CACHE_BUTTON,
            modifier = Modifier.weight(1f),
            onClick = {
                if (!uiState.isClearingCache) {
                    uiState.isClearingCache = true
                    uiState.clearTriggerCount++
                }
            },
        )
        SvgActionButton(
            label = "Reload",
            testTag = KmpSvgTestTags.RELOAD_BUTTON,
            modifier = Modifier.weight(1f),
            onClick = { uiState.reloadGeneration++ },
        )
    }
    Spacer(modifier = Modifier.height(6.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        SvgActionButton(
            label = "Cycle ScaleType",
            testTag = KmpSvgTestTags.CYCLE_SCALE_BUTTON,
            modifier = Modifier.weight(1f),
            onClick = {
                val all = SvgScaleTypeOption.entries
                uiState.scaleOption = all[(uiState.scaleOption.ordinal + 1) % all.size]
            },
        )
        SvgActionButton(
            label = "Remote Mode",
            testTag = KmpSvgTestTags.REMOTE_MODE_BUTTON,
            modifier = Modifier.weight(1f),
            onClick = {
                val all = RemoteSvgMode.entries
                uiState.remoteMode = all[(uiState.remoteMode.ordinal + 1) % all.size]
            },
        )
    }
}

@Composable
private fun SvgActionButton(
    label: String,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier =
            modifier
                .clip(RoundedCornerShape(8.dp))
                .background(AccentColor)
                .clickable(onClick = onClick)
                .padding(horizontal = 10.dp, vertical = 7.dp)
                .testTag(testTag),
    ) {
        BasicText(
            text = label,
            style =
                TextStyle(
                    color = SurfaceBackground,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
        )
    }
}

@Composable
private fun SvgPanelsRow(
    uiState: KmpSvgUiState,
    providedManager: GlideRequestManager?,
    placeholders: SvgPlaceholderPainters,
    modifier: Modifier = Modifier,
) {
    val remoteUrl =
        when (uiState.remoteMode) {
            RemoteSvgMode.OFFLINE_VALID -> SvgFixtures.REMOTE_VALID_URL
            RemoteSvgMode.OFFLINE_MALFORMED -> SvgFixtures.REMOTE_MALFORMED_URL
            RemoteSvgMode.LIVE_URL -> SvgFixtures.LIVE_CLIKER_URL
        }
    val localSpec = remember {
        SvgPanelSpec(
            title = "LocalSvgModel",
            model = SvgFixtures.LOCAL_ANDROID_TOY_MODEL,
            backdropColor = LocalPanelBackdrop,
            contentDescription = "An android playing with blue linen (Local)",
            panelTestTag = KmpSvgTestTags.LOCAL_PANEL,
            imageTestTag = KmpSvgTestTags.LOCAL_IMAGE,
            badgeTestTag = KmpSvgTestTags.LOCAL_STATE_BADGE,
        )
    }
    val remoteSpec =
        remember(remoteUrl) {
            SvgPanelSpec(
                title = "Remote Ktor SVG",
                model = remoteUrl,
                backdropColor = RemotePanelBackdrop,
                contentDescription = "An android playing with blue linen (Remote)",
                panelTestTag = KmpSvgTestTags.REMOTE_PANEL,
                imageTestTag = KmpSvgTestTags.REMOTE_IMAGE,
                badgeTestTag = KmpSvgTestTags.REMOTE_STATE_BADGE,
            )
        }

    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = modifier.fillMaxWidth()) {
        SvgPanel(
            spec = localSpec,
            uiState = uiState,
            providedManager = providedManager,
            placeholders = placeholders,
            modifier = Modifier.weight(1f).fillMaxHeight(),
        )
        SvgPanel(
            spec = remoteSpec,
            uiState = uiState,
            providedManager = providedManager,
            placeholders = placeholders,
            modifier = Modifier.weight(1f).fillMaxHeight(),
        )
    }
}

@Composable
private fun SvgPanel(
    spec: SvgPanelSpec,
    uiState: KmpSvgUiState,
    providedManager: GlideRequestManager?,
    placeholders: SvgPlaceholderPainters,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier =
            modifier
                .clip(RoundedCornerShape(10.dp))
                .background(spec.backdropColor)
                .border(1.dp, CardBorder, RoundedCornerShape(10.dp))
                .testTag(spec.panelTestTag)
    ) {
        if ((LocalInspectionMode.current && providedManager == null) || uiState.isClearingCache) {
            SvgPanelContent(
                painter = placeholders.loading,
                stateLabel = if (uiState.isClearingCache) "Loading" else "Preview",
                isFailure = false,
                spec = spec,
                contentScale = uiState.scaleOption.contentScale,
            )
        } else {
            key(uiState.reloadGeneration) {
                GlideSubcomposition(
                    model = spec.model,
                    modifier = Modifier.fillMaxSize(),
                    transition = CrossFade(durationMillis = SVG_CROSSFADE_MS),
                    requestBuilderTransform = placeholders.requestTransform,
                    onState = { uiState.refreshMemoryBytes(providedManager) },
                ) {
                    val current = state
                    val label =
                        when (current) {
                            RequestState.Loading -> "Loading"
                            is RequestState.Success -> current.dataSource.name
                            is RequestState.Failure -> "Failure"
                        }
                    SvgPanelContent(
                        painter = painter,
                        stateLabel = label,
                        isFailure = current is RequestState.Failure,
                        spec = spec,
                        contentScale = uiState.scaleOption.contentScale,
                    )
                }
            }
        }
    }
}

@Composable
private fun SvgPanelContent(
    painter: Painter,
    stateLabel: String,
    isFailure: Boolean,
    spec: SvgPanelSpec,
    contentScale: ContentScale,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        Image(
            painter = painter,
            contentDescription = spec.contentDescription,
            contentScale = contentScale,
            modifier = Modifier.fillMaxSize().testTag(spec.imageTestTag),
        )
        Box(
            modifier =
                Modifier.align(Alignment.TopStart)
                    .padding(6.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(BadgeBackground)
                    .padding(horizontal = 6.dp, vertical = 2.dp)
        ) {
            BasicText(
                text = spec.title,
                style =
                    TextStyle(
                        color = PrimaryTextColor,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                    ),
            )
        }
        Box(
            modifier =
                Modifier.align(Alignment.BottomStart)
                    .padding(6.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(if (isFailure) FailureBadgeBackground else BadgeBackground)
                    .padding(horizontal = 6.dp, vertical = 2.dp)
        ) {
            BasicText(
                text = stateLabel,
                style =
                    TextStyle(
                        color = PrimaryTextColor,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                modifier = Modifier.testTag(spec.badgeTestTag),
            )
        }
    }
}
