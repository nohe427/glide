@file:Suppress("TooManyFunctions")

package com.bumptech.glide.samples.kmpgiphy.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bumptech.glide.compose.AnimatedImagePainter
import com.bumptech.glide.compose.CoreGifFrameSource
import com.bumptech.glide.compose.GlideLifecycleState
import com.bumptech.glide.compose.GlideRequestManager
import com.bumptech.glide.compose.LocalGlideRequestManager
import com.bumptech.glide.compose.displayedImage
import com.bumptech.glide.compose.rememberGlideLifecycleState
import com.bumptech.glide.compose.toPainter
import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.engine.CoreCallbackExecutor
import com.bumptech.glide.core.load.engine.CoreGlideException
import com.bumptech.glide.core.request.CoreRequest
import com.bumptech.glide.core.request.CoreRequestListener
import com.bumptech.glide.core.request.CoreSingleRequest
import com.bumptech.glide.core.request.CoreThumbnailRequestCoordinator
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.core.request.target.CoreSizeReadyCallback
import com.bumptech.glide.core.request.target.CoreTarget
import com.bumptech.glide.core.request.transition.CoreTransition
import com.bumptech.glide.samples.kmpgiphy.KmpGiphyTestTags
import com.bumptech.glide.samples.kmpgiphy.data.GiphyApi
import com.bumptech.glide.samples.kmpgiphy.data.GiphyRequestStats
import com.bumptech.glide.samples.kmpgiphy.data.GiphyResult
import com.bumptech.glide.samples.kmpgiphy.data.createGiphyGlideCore
import com.bumptech.glide.samples.kmpgiphy.data.createGiphyOfflineHttpClient
import com.bumptech.glide.samples.kmpgiphy.data.rememberGiphyPlatformContext
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

private const val FULLSCREEN_IMAGE_PX = 360
private const val CARD_CORNER_DP = 10
private const val STAGE_CORNER_DP = 8
private const val BADGE_CORNER_DP = 6
private const val TITLE_SIZE_SP = 16
private const val BODY_SIZE_SP = 13
private const val META_SIZE_SP = 12
private const val MAX_LIFECYCLE_SETTLE_YIELDS = 2

/**
 * Fullscreen animated GIF player equivalent to the legacy Android `FullscreenActivity`, combining
 * progressive `.thumbnail(...)` loading via [CoreThumbnailRequestCoordinator] with single-pass
 * downsampled [CoreGifDecoder.fromPlatformImage] + [CoreGifFrameSource] + [AnimatedImagePainter]
 * playback and explicit [GlideLifecycleState] pause/resume/replay controls.
 */
@Composable
@Suppress("LongParameterList")
internal fun FullscreenGifPlayer(
    item: GiphyResult,
    requestManager: GlideRequestManager?,
    requestStats: GiphyRequestStats,
    activePreloadCount: Int,
    clearOnStopEnabled: Boolean,
    cacheState: GiphyCacheControlsState,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onAnimatedPainterChange: ((AnimatedImagePainter?) -> Unit)? = null,
) {
    val controller = rememberFullscreenPlaybackController(item.id, onAnimatedPainterChange)

    SyncPlaybackLifecycleEffect(
        playbackLifecycleState = controller.playbackLifecycleState,
        hostLifecycleState = controller.hostLifecycleState,
        userPaused = controller.userPaused,
        animationCompleted = controller.animationCompleted,
    )

    Column(modifier = fullscreenContainerModifier(modifier)) {
        FullscreenHeaderRow(item = item, onBack = onBack)
        Spacer(modifier = Modifier.height(6.dp))
        GiphyStatsAndCachePanel(
            requestStats = requestStats,
            activePreloadCount = activePreloadCount,
            cacheState = cacheState,
            requestManager = requestManager,
        )
        Spacer(modifier = Modifier.height(6.dp))
        FullscreenPlaybackControlsRow(
            isPaused = controller.userPaused,
            isCompleted = controller.animationCompleted,
            canRestart = controller.activePainter != null,
            onTogglePauseOrReplay = controller::togglePauseOrReplay,
            onRestart = controller::restart,
        )
        Spacer(modifier = Modifier.height(10.dp))
        FullscreenPlayerBody(
            item = item,
            requestManager = requestManager,
            clearOnStopEnabled = clearOnStopEnabled,
            hostLifecycleState = controller.hostLifecycleState,
            playbackLifecycleState = controller.playbackLifecycleState,
            animationCompleted = controller.animationCompleted,
            restartSignal = controller.restartSignal,
            onAnimationCompleted = controller::markCompleted,
            onPainterUpdated = controller::updatePainter,
            modifier = Modifier.weight(1f),
        )
    }
}

@Stable
private class FullscreenPlaybackController(
    val hostLifecycleState: GlideLifecycleState,
    val playbackLifecycleState: GlideLifecycleState,
    private val onPainterChangeState: State<((AnimatedImagePainter?) -> Unit)?>,
) {
    var userPaused by mutableStateOf(false)
        private set

    var animationCompleted by mutableStateOf(false)
        private set

    var activePainter by mutableStateOf<AnimatedImagePainter?>(null)
        private set

    var restartSignal by mutableIntStateOf(0)
        private set

    fun togglePauseOrReplay() {
        if (animationCompleted) {
            animationCompleted = false
            userPaused = false
            startAndRestartPainter()
        } else {
            val nextPaused = !userPaused
            if (nextPaused) {
                playbackLifecycleState.stop()
            } else if (hostLifecycleState.isAnimationStarted) {
                playbackLifecycleState.start()
            }
            userPaused = nextPaused
        }
    }

    fun restart() {
        animationCompleted = false
        if (!userPaused) {
            startAndRestartPainter()
        } else {
            activePainter?.restart()
            restartSignal++
        }
    }

    fun markCompleted() {
        animationCompleted = true
    }

    fun updatePainter(painter: AnimatedImagePainter?) {
        activePainter = painter
        if (painter == null) {
            animationCompleted = false
        }
        onPainterChangeState.value?.invoke(painter)
    }

    private fun startAndRestartPainter() {
        if (hostLifecycleState.isAnimationStarted) {
            playbackLifecycleState.start()
        }
        activePainter?.restart()
        restartSignal++
    }
}

@Composable
private fun rememberFullscreenPlaybackController(
    itemId: String,
    onAnimatedPainterChange: ((AnimatedImagePainter?) -> Unit)?,
): FullscreenPlaybackController {
    val hostLifecycleState = rememberGlideLifecycleState()
    val onPainterChangeState = rememberUpdatedState(onAnimatedPainterChange)
    return remember(itemId, hostLifecycleState) {
        FullscreenPlaybackController(
            hostLifecycleState = hostLifecycleState,
            playbackLifecycleState = GlideLifecycleState(hostLifecycleState.status),
            onPainterChangeState = onPainterChangeState,
        )
    }
}

private fun fullscreenContainerModifier(modifier: Modifier): Modifier =
    modifier
        .fillMaxSize()
        .clip(RoundedCornerShape(CARD_CORNER_DP.dp))
        .background(GiphyPalette.CardBackground)
        .border(1.dp, GiphyPalette.CardBorder, RoundedCornerShape(CARD_CORNER_DP.dp))
        .padding(10.dp)
        .testTag(KmpGiphyTestTags.FULLSCREEN_SCREEN)

@Composable
private fun SyncPlaybackLifecycleEffect(
    playbackLifecycleState: GlideLifecycleState,
    hostLifecycleState: GlideLifecycleState,
    userPaused: Boolean,
    animationCompleted: Boolean,
) {
    LaunchedEffect(playbackLifecycleState, hostLifecycleState, userPaused, animationCompleted) {
        hostLifecycleState.isAnimationStartedFlow.collectLatest { hostStarted ->
            if (hostStarted && !userPaused && !animationCompleted) {
                playbackLifecycleState.start()
            } else {
                playbackLifecycleState.stop()
            }
        }
    }
}

@Composable
private fun FullscreenHeaderRow(item: GiphyResult, onBack: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        GiphyActionPillButton(
            label = "Back",
            onClick = onBack,
            testTag = KmpGiphyTestTags.FULLSCREEN_BACK_BUTTON,
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            BasicText(
                text = item.title,
                style =
                    TextStyle(
                        color = GiphyPalette.PrimaryTextColor,
                        fontSize = TITLE_SIZE_SP.sp,
                        fontWeight = FontWeight.Bold,
                    ),
            )
            val tagsLabel = if (item.tags.isEmpty()) "gif" else item.tags.joinToString(", ")
            val displayImage = GiphyApi.getOriginalOrFallbackImage(item) ?: item.images.original
            BasicText(
                text = "${displayImage.width}x${displayImage.height} | $tagsLabel",
                style =
                    TextStyle(color = GiphyPalette.SecondaryTextColor, fontSize = META_SIZE_SP.sp),
            )
        }
    }
}

@Composable
private fun FullscreenPlaybackControlsRow(
    isPaused: Boolean,
    isCompleted: Boolean,
    canRestart: Boolean,
    onTogglePauseOrReplay: () -> Unit,
    onRestart: () -> Unit,
) {
    val primaryLabel =
        when {
            isCompleted -> "Replay"
            isPaused -> "Resume"
            else -> "Pause"
        }
    val primaryColor =
        if (isCompleted || isPaused) {
            GiphyPalette.ActiveToggleColor
        } else {
            GiphyPalette.GifBadgeColor
        }
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GiphyActionPillButton(
            label = primaryLabel,
            onClick = onTogglePauseOrReplay,
            testTag = KmpGiphyTestTags.FULLSCREEN_PAUSE_RESUME_BUTTON,
            backgroundColor = primaryColor,
        )
        if (canRestart) {
            GiphyActionPillButton(
                label = "Restart",
                onClick = onRestart,
                testTag = KmpGiphyTestTags.FULLSCREEN_RESTART_BUTTON,
                backgroundColor = GiphyPalette.ElevatedSurface,
                textColor = GiphyPalette.PrimaryTextColor,
            )
        }
    }
}

private sealed interface FullscreenLoadState {
    data class Loading(val thumbnailPainter: Painter? = null) : FullscreenLoadState

    data class Failure(val message: String) : FullscreenLoadState

    data class Success(val image: PlatformImage, val dataSource: CoreDataSource) :
        FullscreenLoadState
}

private sealed interface FullscreenLoadEvent {
    data class ThumbnailReady(val image: PlatformImage) : FullscreenLoadEvent

    data class PrimaryReady(val image: PlatformImage, val dataSource: CoreDataSource) :
        FullscreenLoadEvent

    data class Failed(val exception: CoreGlideException?) : FullscreenLoadEvent
}

@Composable
private fun rememberFullscreenRequestManager(
    requestManager: GlideRequestManager?
): GlideRequestManager {
    val localManager = LocalGlideRequestManager.current
    val provided = requestManager ?: localManager
    val platformContext = rememberGiphyPlatformContext()
    val ownedManager =
        remember(provided, platformContext) {
            if (provided != null) {
                null
            } else {
                val core =
                    createGiphyGlideCore(
                        platformContext = platformContext,
                        httpClient = createGiphyOfflineHttpClient(),
                        closeClientOnShutdown = true,
                    )
                GlideRequestManager(core)
            }
        }
    DisposableEffect(ownedManager) { onDispose { ownedManager?.glideCore?.shutdown() } }
    return provided ?: requireNotNull(ownedManager)
}

@Composable
@Suppress("LongParameterList")
private fun FullscreenPlayerBody(
    item: GiphyResult,
    requestManager: GlideRequestManager?,
    clearOnStopEnabled: Boolean,
    hostLifecycleState: GlideLifecycleState,
    playbackLifecycleState: GlideLifecycleState,
    animationCompleted: Boolean,
    restartSignal: Int,
    onAnimationCompleted: () -> Unit,
    onPainterUpdated: (AnimatedImagePainter?) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (LocalInspectionMode.current && requestManager == null) {
        FullscreenLoadingStage(
            item = item,
            previewPainter = null,
            modifier = modifier.fillMaxWidth().clip(RoundedCornerShape(STAGE_CORNER_DP.dp)),
        )
        return
    }

    val effectiveRequestManager = rememberFullscreenRequestManager(requestManager)
    var loadState by
        remember(effectiveRequestManager, item) {
            mutableStateOf<FullscreenLoadState>(FullscreenLoadState.Loading())
        }
    val displayedImageState =
        remember(effectiveRequestManager, item) { mutableStateOf<PlatformImage?>(null) }
    val clearOnStopState = rememberUpdatedState(clearOnStopEnabled)

    ObserveFullscreenLoadEffect(
        requestManager = effectiveRequestManager,
        item = item,
        hostLifecycleState = hostLifecycleState,
        clearOnStopState = clearOnStopState,
        onLoadStateChange = { nextState ->
            loadState = nextState
            displayedImageState.value = (nextState as? FullscreenLoadState.Success)?.image
        },
    )

    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(STAGE_CORNER_DP.dp))
                .background(GiphyPalette.LoadingPlaceholderColor)
                .testTag(KmpGiphyTestTags.FULLSCREEN_SUBCOMPOSITION)
    ) {
        FullscreenLoadStage(
            item = item,
            loadState = loadState,
            displayedImageState = displayedImageState,
            playbackLifecycleState = playbackLifecycleState,
            animationCompleted = animationCompleted,
            restartSignal = restartSignal,
            onAnimationCompleted = onAnimationCompleted,
            onPainterUpdated = onPainterUpdated,
        )
    }
}

@Composable
private fun ObserveFullscreenLoadEffect(
    requestManager: GlideRequestManager,
    item: GiphyResult,
    hostLifecycleState: GlideLifecycleState,
    clearOnStopState: State<Boolean>,
    onLoadStateChange: (FullscreenLoadState) -> Unit,
) {
    val latestOnLoadStateChange by rememberUpdatedState(onLoadStateChange)
    LaunchedEffect(requestManager, item, hostLifecycleState) {
        var activeLoadJob: Job? = null
        try {
            combine(
                    hostLifecycleState.isClearScopeStartedFlow,
                    snapshotFlow { clearOnStopState.value }.distinctUntilChanged(),
                ) { clearScopeStarted, clearOnStop ->
                    clearScopeStarted to clearOnStop
                }
                .distinctUntilChanged()
                .collect { (clearScopeStarted, clearOnStop) ->
                    if (!clearScopeStarted && clearOnStop) {
                        activeLoadJob?.cancelAndJoin()
                        activeLoadJob = null
                        latestOnLoadStateChange(FullscreenLoadState.Loading())
                    } else if (activeLoadJob == null) {
                        activeLoadJob = launch {
                            executeFullscreenLoad(
                                requestManager = requestManager,
                                item = item,
                                onLoadStateChange = latestOnLoadStateChange,
                            )
                        }
                    }
                }
        } finally {
            activeLoadJob?.cancel()
            latestOnLoadStateChange(FullscreenLoadState.Loading())
        }
    }
}

private enum class FullscreenLoadStatus {
    RUNNING,
    SUCCEEDED,
    FAILED,
}

private suspend fun executeFullscreenLoad(
    requestManager: GlideRequestManager,
    item: GiphyResult,
    onLoadStateChange: (FullscreenLoadState) -> Unit,
) {
    val events = Channel<FullscreenLoadEvent>(Channel.UNLIMITED)
    val loadJob = SupervisorJob(coroutineContext[Job])
    val loadScope = CoroutineScope(loadJob + requestManager.glideCore.dispatchers.sourceDispatcher)
    val coordinator = buildFullscreenCoordinator(requestManager, item, loadScope, events)

    var status = FullscreenLoadStatus.RUNNING
    try {
        coordinator.begin()
        for (event in events) {
            when (event) {
                is FullscreenLoadEvent.ThumbnailReady ->
                    if (status == FullscreenLoadStatus.RUNNING) {
                        onLoadStateChange(FullscreenLoadState.Loading(event.image.toPainter()))
                    }
                is FullscreenLoadEvent.PrimaryReady ->
                    if (status == FullscreenLoadStatus.RUNNING) {
                        status = FullscreenLoadStatus.SUCCEEDED
                        onLoadStateChange(
                            FullscreenLoadState.Success(event.image, event.dataSource)
                        )
                    }
                is FullscreenLoadEvent.Failed ->
                    if (status == FullscreenLoadStatus.RUNNING) {
                        status = FullscreenLoadStatus.FAILED
                        onLoadStateChange(
                            FullscreenLoadState.Failure(
                                event.exception?.message ?: "Failed to load GIF stream"
                            )
                        )
                        coordinator.clear()
                    }
            }
        }
    } finally {
        events.close()
        loadJob.cancel()
        coordinator.clear()
    }
}

private fun buildFullscreenCoordinator(
    requestManager: GlideRequestManager,
    item: GiphyResult,
    loadScope: CoroutineScope,
    events: Channel<FullscreenLoadEvent>,
): CoreThumbnailRequestCoordinator {
    val requestLock = ReentrantLock()
    val coordinator = CoreThumbnailRequestCoordinator(requestLock = requestLock)
    val target = FullscreenCoreTarget(FULLSCREEN_IMAGE_PX)
    val primaryUrl = GiphyApi.getOriginalOrFallbackUrl(item)
    val fullConfig =
        requestManager.load(primaryUrl).override(FULLSCREEN_IMAGE_PX, FULLSCREEN_IMAGE_PX).config
    val thumbConfig =
        requestManager
            .load(item)
            .override(FULLSCREEN_IMAGE_PX, FULLSCREEN_IMAGE_PX)
            .option(CoreGifDecoder.DISABLE_ANIMATION_OPTION, true)
            .priority(CorePriority.HIGH)
            .config

    val fullRequest =
        createFullscreenSingleRequest(
            requestManager = requestManager,
            requestLock = requestLock,
            coordinator = coordinator,
            target = target,
            loadScope = loadScope,
            model = primaryUrl,
            config = fullConfig,
            isThumbnail = false,
            events = events,
        )
    val thumbRequest =
        createFullscreenSingleRequest(
            requestManager = requestManager,
            requestLock = requestLock,
            coordinator = coordinator,
            target = target,
            loadScope = loadScope,
            model = item,
            config = thumbConfig,
            isThumbnail = true,
            events = events,
        )
    coordinator.setRequests(full = fullRequest, thumb = thumbRequest)
    target.request = coordinator
    return coordinator
}

@Suppress("LongParameterList")
private fun createFullscreenSingleRequest(
    requestManager: GlideRequestManager,
    requestLock: ReentrantLock,
    coordinator: CoreThumbnailRequestCoordinator,
    target: FullscreenCoreTarget,
    loadScope: CoroutineScope,
    model: Any?,
    config: RequestConfig,
    isThumbnail: Boolean,
    events: Channel<FullscreenLoadEvent>,
): CoreSingleRequest<PlatformImage, Any?> =
    CoreSingleRequest(
        registry = requestManager.glideCore.registry,
        engine = requestManager.glideCore.engine,
        requestLock = requestLock,
        model = model,
        transcodeClass = PlatformImage::class,
        requestConfig = config,
        target = target,
        scope = loadScope,
        overrideWidth = FULLSCREEN_IMAGE_PX,
        overrideHeight = FULLSCREEN_IMAGE_PX,
        priority = config.priority,
        targetListener = FullscreenRequestListener(isThumbnail = isThumbnail, events = events),
        requestCoordinator = coordinator,
        callbackExecutor = CoreCallbackExecutor.DIRECT,
    )

private class FullscreenCoreTarget(private val sizePx: Int) : CoreTarget<PlatformImage, Any?> {
    override var request: CoreRequest? = null

    override fun onLoadStarted(placeholder: Any?) = Unit

    override fun onLoadFailed(errorPlaceholder: Any?) = Unit

    override fun onResourceReady(
        resource: PlatformImage,
        transition: CoreTransition<in PlatformImage, *>?,
    ) = Unit

    override fun onLoadCleared(placeholder: Any?) = Unit

    override fun getSize(cb: CoreSizeReadyCallback) {
        cb.onSizeReady(sizePx, sizePx)
    }

    override fun removeCallback(cb: CoreSizeReadyCallback) = Unit
}

private class FullscreenRequestListener(
    private val isThumbnail: Boolean,
    private val events: Channel<FullscreenLoadEvent>,
) : CoreRequestListener<PlatformImage> {
    override fun onLoadFailed(
        e: CoreGlideException?,
        model: Any?,
        target: CoreTarget<PlatformImage, *>,
        isFirstResource: Boolean,
    ): Boolean {
        if (!isThumbnail) {
            events.trySend(FullscreenLoadEvent.Failed(e))
        }
        return true
    }

    override fun onResourceReady(
        resource: PlatformImage,
        model: Any,
        target: CoreTarget<PlatformImage, *>,
        dataSource: CoreDataSource,
        isFirstResource: Boolean,
    ): Boolean {
        events.trySend(
            if (isThumbnail) {
                FullscreenLoadEvent.ThumbnailReady(resource)
            } else {
                FullscreenLoadEvent.PrimaryReady(resource, dataSource)
            }
        )
        return true
    }
}

@Composable
@Suppress("LongParameterList")
private fun FullscreenLoadStage(
    item: GiphyResult,
    loadState: FullscreenLoadState,
    displayedImageState: MutableState<PlatformImage?>,
    playbackLifecycleState: GlideLifecycleState,
    animationCompleted: Boolean,
    restartSignal: Int,
    onAnimationCompleted: () -> Unit,
    onPainterUpdated: (AnimatedImagePainter?) -> Unit,
) {
    when (loadState) {
        is FullscreenLoadState.Loading ->
            FullscreenLoadingStage(item = item, previewPainter = loadState.thumbnailPainter)
        is FullscreenLoadState.Failure -> FullscreenFailureStage(message = loadState.message)
        is FullscreenLoadState.Success ->
            FullscreenSuccessStage(
                item = item,
                currentImage = loadState.image,
                dataSource = loadState.dataSource,
                displayedImageState = displayedImageState,
                playbackLifecycleState = playbackLifecycleState,
                animationCompleted = animationCompleted,
                restartSignal = restartSignal,
                onAnimationCompleted = onAnimationCompleted,
                onPainterUpdated = onPainterUpdated,
            )
    }
}

@Composable
private fun FullscreenLoadingStage(
    item: GiphyResult,
    previewPainter: Painter?,
    modifier: Modifier = Modifier,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.fillMaxSize().testTag(KmpGiphyTestTags.FULLSCREEN_STATE_LOADING),
    ) {
        if (previewPainter != null) {
            Image(
                painter = previewPainter,
                contentDescription = "${item.title} thumbnail preview",
                contentScale = ContentScale.Fit,
                modifier =
                    Modifier.fillMaxSize()
                        .padding(8.dp)
                        .testTag(KmpGiphyTestTags.FULLSCREEN_THUMBNAIL_PREVIEW),
            )
            Box(
                modifier =
                    Modifier.align(Alignment.BottomStart)
                        .padding(12.dp)
                        .clip(RoundedCornerShape(BADGE_CORNER_DP.dp))
                        .background(GiphyPalette.ElevatedSurface)
                        .padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
                BasicText(
                    text = "Loading full GIF: ${item.title}...",
                    style = TextStyle(color = GiphyPalette.AccentColor, fontSize = META_SIZE_SP.sp),
                )
            }
        } else {
            val loadingStyle =
                TextStyle(color = GiphyPalette.PrimaryTextColor, fontSize = BODY_SIZE_SP.sp)
            BasicText(text = "Loading GIF: ${item.title}...", style = loadingStyle)
        }
    }
}

@Composable
private fun FullscreenFailureStage(message: String) {
    Box(
        contentAlignment = Alignment.Center,
        modifier =
            Modifier.fillMaxSize()
                .background(GiphyPalette.FailurePlaceholderColor)
                .padding(16.dp)
                .testTag(KmpGiphyTestTags.FULLSCREEN_STATE_FAILURE),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            GiphyFormatBadge(label = "GIF ERROR", backgroundColor = GiphyPalette.ErrorBadgeColor)
            Spacer(modifier = Modifier.height(8.dp))
            BasicText(
                text = "Unable to decode GIF: $message",
                style =
                    TextStyle(
                        color = GiphyPalette.PrimaryTextColor,
                        fontSize = BODY_SIZE_SP.sp,
                        fontWeight = FontWeight.Medium,
                    ),
            )
        }
    }
}

@Composable
@Suppress("LongParameterList")
private fun FullscreenSuccessStage(
    item: GiphyResult,
    currentImage: PlatformImage,
    dataSource: CoreDataSource,
    displayedImageState: MutableState<PlatformImage?>,
    playbackLifecycleState: GlideLifecycleState,
    animationCompleted: Boolean,
    restartSignal: Int,
    onAnimationCompleted: () -> Unit,
    onPainterUpdated: (AnimatedImagePainter?) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val frameSource =
        remember(item.id, currentImage, scope, playbackLifecycleState) {
            CoreGifDecoder.fromPlatformImage(currentImage)?.let { decoder ->
                CoreGifFrameSource(decoder = decoder, ownsDecoder = true)
            }
        }
    if (frameSource == null) {
        FullscreenStaticSuccessStage(
            item = item,
            currentImage = currentImage,
            dataSource = dataSource,
            displayedImageState = displayedImageState,
            onPainterUpdated = onPainterUpdated,
        )
    } else {
        DisposableEffect(frameSource) { onDispose { frameSource.dispose() } }
        FullscreenAnimatedStage(
            item = item,
            frameSource = frameSource,
            scope = scope,
            dataSource = dataSource,
            displayedImageState = displayedImageState,
            playbackLifecycleState = playbackLifecycleState,
            animationCompleted = animationCompleted,
            restartSignal = restartSignal,
            onAnimationCompleted = onAnimationCompleted,
            onPainterUpdated = onPainterUpdated,
        )
    }
}

@Composable
private fun FullscreenStaticSuccessStage(
    item: GiphyResult,
    currentImage: PlatformImage,
    dataSource: CoreDataSource,
    displayedImageState: MutableState<PlatformImage?>,
    onPainterUpdated: (AnimatedImagePainter?) -> Unit,
) {
    val staticPainter = remember(currentImage) { currentImage.toPainter() }
    val latestOnPainterUpdated by rememberUpdatedState(onPainterUpdated)
    DisposableEffect(staticPainter) {
        latestOnPainterUpdated(null)
        onDispose { latestOnPainterUpdated(null) }
    }
    FullscreenSuccessContent(
        title = item.title,
        stagePainter = staticPainter,
        displayedImageState = displayedImageState,
        playbackLabel = "Static",
        dataSource = dataSource,
        currentFrameIndex = 0,
        frameCount = 1,
        completedLoops = 0,
    )
}

@Composable
@Suppress("LongParameterList")
private fun FullscreenAnimatedStage(
    item: GiphyResult,
    frameSource: CoreGifFrameSource,
    scope: CoroutineScope,
    dataSource: CoreDataSource,
    displayedImageState: MutableState<PlatformImage?>,
    playbackLifecycleState: GlideLifecycleState,
    animationCompleted: Boolean,
    restartSignal: Int,
    onAnimationCompleted: () -> Unit,
    onPainterUpdated: (AnimatedImagePainter?) -> Unit,
) {
    val animatedPainter =
        rememberManagedAnimatedPainter(
            frameSource = frameSource,
            scope = scope,
            playbackLifecycleState = playbackLifecycleState,
            onAnimationEnd = onAnimationCompleted,
            onPainterUpdated = onPainterUpdated,
        )

    var observedFrameIndex by
        remember(animatedPainter) {
            mutableIntStateOf(animatedPainter.currentFrameIndex.coerceAtLeast(0))
        }
    var observedCompletedLoops by
        remember(animatedPainter) { mutableIntStateOf(animatedPainter.completedLoops) }
    var observedRunning by
        remember(animatedPainter, frameSource, playbackLifecycleState) {
            mutableStateOf(
                animatedPainter.isAnimationRunning ||
                    (frameSource.frameCount > 1 && playbackLifecycleState.isAnimationStarted)
            )
        }

    ObserveAnimatedPainterEffect(
        animatedPainter = animatedPainter,
        playbackLifecycleState = playbackLifecycleState,
        frameCount = frameSource.frameCount,
        animationCompleted = animationCompleted,
        restartSignal = restartSignal,
        onSnapshot = { frameIndex, completedLoops, isRunning ->
            observedFrameIndex = frameIndex
            observedCompletedLoops = completedLoops
            observedRunning = isRunning
        },
    )

    val playbackLabel =
        when {
            observedRunning -> "Playing"
            animationCompleted -> "Completed"
            else -> "Paused"
        }

    FullscreenSuccessContent(
        title = item.title,
        stagePainter = animatedPainter,
        displayedImageState = displayedImageState,
        playbackLabel = playbackLabel,
        dataSource = dataSource,
        currentFrameIndex = observedFrameIndex,
        frameCount = frameSource.frameCount,
        completedLoops = observedCompletedLoops,
    )
}

@Composable
@Suppress("LongParameterList")
private fun FullscreenSuccessContent(
    title: String,
    stagePainter: Painter,
    displayedImageState: MutableState<PlatformImage?>,
    playbackLabel: String,
    dataSource: CoreDataSource,
    currentFrameIndex: Int,
    frameCount: Int,
    completedLoops: Int,
) {
    Column(modifier = Modifier.fillMaxSize().testTag(KmpGiphyTestTags.FULLSCREEN_STATE_SUCCESS)) {
        Box(modifier = Modifier.weight(1f).fillMaxWidth().padding(8.dp)) {
            Image(
                painter = stagePainter,
                contentDescription = title,
                contentScale = ContentScale.Fit,
                modifier =
                    Modifier.fillMaxSize()
                        .semantics { displayedImage = displayedImageState }
                        .testTag(KmpGiphyTestTags.FULLSCREEN_ANIMATED_IMAGE),
            )
        }
        FullscreenStatusFooter(
            playbackLabel = playbackLabel,
            dataSource = dataSource,
            currentFrameIndex = currentFrameIndex,
            frameCount = frameCount,
            completedLoops = completedLoops,
        )
    }
}

@Composable
private fun rememberManagedAnimatedPainter(
    frameSource: CoreGifFrameSource,
    scope: CoroutineScope,
    playbackLifecycleState: GlideLifecycleState,
    onAnimationEnd: () -> Unit,
    onPainterUpdated: (AnimatedImagePainter?) -> Unit,
): AnimatedImagePainter {
    val latestOnAnimationEnd by rememberUpdatedState(onAnimationEnd)
    val latestOnPainterUpdated by rememberUpdatedState(onPainterUpdated)
    val animatedPainter =
        remember(frameSource, scope, playbackLifecycleState) {
            AnimatedImagePainter(
                frameSource = frameSource,
                scope = scope,
                lifecycleState = playbackLifecycleState,
                filterQuality = FilterQuality.Medium,
                onAnimationEnd = { latestOnAnimationEnd() },
            )
        }
    DisposableEffect(animatedPainter) {
        latestOnPainterUpdated(animatedPainter)
        onDispose { latestOnPainterUpdated(null) }
    }
    return animatedPainter
}

@Composable
@Suppress("LongParameterList")
private fun ObserveAnimatedPainterEffect(
    animatedPainter: AnimatedImagePainter,
    playbackLifecycleState: GlideLifecycleState,
    frameCount: Int,
    animationCompleted: Boolean,
    restartSignal: Int,
    onSnapshot: (frameIndex: Int, completedLoops: Int, isRunning: Boolean) -> Unit,
) {
    val latestCompleted by rememberUpdatedState(animationCompleted)
    LaunchedEffect(animatedPainter, playbackLifecycleState, frameCount, restartSignal) {
        onSnapshot(
            animatedPainter.currentFrameIndex.coerceAtLeast(0),
            animatedPainter.completedLoops,
            animatedPainter.isAnimationRunning,
        )
        playbackLifecycleState.isAnimationStartedFlow.collectLatest { isStarted ->
            if (isStarted && !latestCompleted && frameCount > 1) {
                settleAnimationState { animatedPainter.isAnimationRunning || latestCompleted }
                while (isActive) {
                    val running = animatedPainter.isAnimationRunning
                    onSnapshot(
                        animatedPainter.currentFrameIndex.coerceAtLeast(0),
                        animatedPainter.completedLoops,
                        running,
                    )
                    if (!running) {
                        break
                    }
                    withFrameNanos {}
                }
            } else {
                settleAnimationState { !animatedPainter.isAnimationRunning }
                onSnapshot(
                    animatedPainter.currentFrameIndex.coerceAtLeast(0),
                    animatedPainter.completedLoops,
                    animatedPainter.isAnimationRunning,
                )
            }
        }
    }
}

private suspend inline fun settleAnimationState(isSettled: () -> Boolean) {
    for (attempt in 0 until MAX_LIFECYCLE_SETTLE_YIELDS) {
        if (isSettled()) {
            break
        }
        yield()
    }
}

@Composable
private fun FullscreenStatusFooter(
    playbackLabel: String,
    dataSource: CoreDataSource,
    currentFrameIndex: Int,
    frameCount: Int,
    completedLoops: Int,
) {
    Column(
        modifier =
            Modifier.fillMaxWidth()
                .background(GiphyPalette.ElevatedSurface)
                .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        BasicText(
            text = "$playbackLabel | Source: ${dataSource.name} | Loops: $completedLoops",
            style =
                TextStyle(
                    color = GiphyPalette.PrimaryTextColor,
                    fontSize = META_SIZE_SP.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
            modifier = Modifier.testTag(KmpGiphyTestTags.FULLSCREEN_ANIMATION_STATUS),
        )
        Spacer(modifier = Modifier.height(2.dp))
        BasicText(
            text = "Frame ${currentFrameIndex + 1} / $frameCount",
            style = TextStyle(color = GiphyPalette.AccentColor, fontSize = META_SIZE_SP.sp),
            modifier = Modifier.testTag(KmpGiphyTestTags.FULLSCREEN_FRAME_INDICATOR),
        )
    }
}
