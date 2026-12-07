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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bumptech.glide.compose.AnimatedImagePainter
import com.bumptech.glide.compose.CoreGifFrameSource
import com.bumptech.glide.compose.CrossFade
import com.bumptech.glide.compose.GlideLifecycleState
import com.bumptech.glide.compose.GlideLifecycleStatus
import com.bumptech.glide.compose.GlideRequestManager
import com.bumptech.glide.compose.GlideSubcomposition
import com.bumptech.glide.compose.RequestState
import com.bumptech.glide.compose.glideRequestOptions
import com.bumptech.glide.compose.rememberGlideLifecycleState
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.gifdecoder.CoreGifHeaderParser
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.samples.kmpgiphy.KmpGiphyTestTags
import com.bumptech.glide.samples.kmpgiphy.data.GiphyRequestStats
import com.bumptech.glide.samples.kmpgiphy.data.GiphyResult
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

private const val FULLSCREEN_IMAGE_PX = 360
private const val FULLSCREEN_CROSSFADE_MS = 180
private const val CARD_CORNER_DP = 10
private const val STAGE_CORNER_DP = 8
private const val TITLE_SIZE_SP = 16
private const val BODY_SIZE_SP = 13
private const val META_SIZE_SP = 12

private sealed interface GifByteDecodeState {
    data object Idle : GifByteDecodeState

    data object Loading : GifByteDecodeState

    data class Ready(val bytes: ByteArray, val frameCount: Int) : GifByteDecodeState {
        override fun equals(other: Any?): Boolean =
            this === other ||
                (other is Ready &&
                    frameCount == other.frameCount &&
                    bytes.contentEquals(other.bytes))

        override fun hashCode(): Int {
            var result = bytes.contentHashCode()
            result = 31 * result + frameCount
            return result
        }
    }

    data class Failed(val message: String) : GifByteDecodeState
}

/**
 * Fullscreen animated GIF player equivalent to the legacy Android `FullscreenActivity`, combining
 * [GlideSubcomposition] state tracking with pure-KMP
 * [CoreGifDecoder] + [CoreGifFrameSource] + [AnimatedImagePainter] playback and explicit
 * [GlideLifecycleState] pause/resume controls.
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
    var userPaused by remember(item.id) { mutableStateOf(false) }
    val hostLifecycleState = rememberGlideLifecycleState()
    val playbackLifecycleState =
        remember(item.id) { GlideLifecycleState(GlideLifecycleStatus.STARTED) }
    var activePainter by remember(item.id) { mutableStateOf<AnimatedImagePainter?>(null) }
    var restartSignal by remember(item.id) { mutableIntStateOf(0) }

    SyncPlaybackLifecycleEffect(
        playbackLifecycleState = playbackLifecycleState,
        hostLifecycleState = hostLifecycleState,
        userPaused = userPaused,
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
            isPaused = userPaused,
            canRestart = activePainter != null,
            onTogglePause = {
                userPaused = toggleUserPause(userPaused, playbackLifecycleState, hostLifecycleState)
            },
            onRestart = {
                activePainter?.restart()
                restartSignal++
            },
        )
        Spacer(modifier = Modifier.height(10.dp))
        FullscreenPlayerBody(
            item = item,
            requestManager = requestManager,
            clearOnStopEnabled = clearOnStopEnabled,
            playbackLifecycleState = playbackLifecycleState,
            restartSignal = restartSignal,
            onPainterUpdated = { painter ->
                activePainter = painter
                onAnimatedPainterChange?.invoke(painter)
            },
            modifier = Modifier.weight(1f),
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
) {
    LaunchedEffect(playbackLifecycleState, hostLifecycleState, userPaused) {
        hostLifecycleState.isAnimationStartedFlow.collectLatest { hostStarted ->
            if (hostStarted && !userPaused) {
                playbackLifecycleState.start()
            } else {
                playbackLifecycleState.stop()
            }
        }
    }
}

private fun toggleUserPause(
    currentlyPaused: Boolean,
    playbackLifecycleState: GlideLifecycleState,
    hostLifecycleState: GlideLifecycleState,
): Boolean {
    val nextPaused = !currentlyPaused
    if (nextPaused) {
        playbackLifecycleState.stop()
    } else if (hostLifecycleState.isAnimationStarted) {
        playbackLifecycleState.start()
    }
    return nextPaused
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
            BasicText(
                text = "${item.images.original.width}x${item.images.original.height} | $tagsLabel",
                style =
                    TextStyle(color = GiphyPalette.SecondaryTextColor, fontSize = META_SIZE_SP.sp),
            )
        }
    }
}

@Composable
private fun FullscreenPlaybackControlsRow(
    isPaused: Boolean,
    canRestart: Boolean,
    onTogglePause: () -> Unit,
    onRestart: () -> Unit,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GiphyActionPillButton(
            label = if (isPaused) "Resume" else "Pause",
            onClick = onTogglePause,
            testTag = KmpGiphyTestTags.FULLSCREEN_PAUSE_RESUME_BUTTON,
            backgroundColor =
                if (isPaused) GiphyPalette.ActiveToggleColor else GiphyPalette.GifBadgeColor,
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

@Composable
@Suppress("LongParameterList")
private fun FullscreenPlayerBody(
    item: GiphyResult,
    requestManager: GlideRequestManager?,
    clearOnStopEnabled: Boolean,
    playbackLifecycleState: GlideLifecycleState,
    restartSignal: Int,
    onPainterUpdated: (AnimatedImagePainter?) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (LocalInspectionMode.current && requestManager == null) {
        FullscreenLoadingStage(
            title = item.title,
            modifier = modifier.fillMaxWidth().clip(RoundedCornerShape(STAGE_CORNER_DP.dp)),
        )
        return
    }

    val glideCore = requestManager?.glideCore
    val originalUrl = item.images.original.url
    val options =
        remember(clearOnStopEnabled) { glideRequestOptions { clearOnStop(clearOnStopEnabled) } }
    var subcompositionSucceeded by remember(originalUrl) { mutableStateOf(false) }
    var gifDecodeState by
        remember(originalUrl, glideCore) {
            mutableStateOf<GifByteDecodeState>(GifByteDecodeState.Idle)
        }

    LaunchedEffect(originalUrl, glideCore, subcompositionSucceeded) {
        if (!subcompositionSucceeded) {
            gifDecodeState = GifByteDecodeState.Idle
        } else if (glideCore == null) {
            gifDecodeState = GifByteDecodeState.Failed("GlideCore is unavailable")
        } else {
            gifDecodeState = GifByteDecodeState.Loading
            gifDecodeState = loadAndValidateGifBytes(glideCore = glideCore, url = originalUrl)
        }
    }

    GlideSubcomposition(
        model = originalUrl,
        requestManager = requestManager,
        options = options,
        transition = CrossFade(durationMillis = FULLSCREEN_CROSSFADE_MS),
        requestBuilderTransform = { builder ->
            builder.override(FULLSCREEN_IMAGE_PX, FULLSCREEN_IMAGE_PX)
        },
        onState = { newState -> subcompositionSucceeded = newState is RequestState.Success },
        modifier =
            modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(STAGE_CORNER_DP.dp))
                .background(GiphyPalette.LoadingPlaceholderColor)
                .testTag(KmpGiphyTestTags.FULLSCREEN_SUBCOMPOSITION),
    ) {
        FullscreenSubcompositionStage(
            item = item,
            requestState = state,
            gifDecodeState = gifDecodeState,
            playbackLifecycleState = playbackLifecycleState,
            glideCore = glideCore,
            restartSignal = restartSignal,
            onPainterUpdated = onPainterUpdated,
        )
    }
}

@Composable
@Suppress("LongParameterList")
private fun FullscreenSubcompositionStage(
    item: GiphyResult,
    requestState: RequestState,
    gifDecodeState: GifByteDecodeState,
    playbackLifecycleState: GlideLifecycleState,
    glideCore: GlideCore?,
    restartSignal: Int,
    onPainterUpdated: (AnimatedImagePainter?) -> Unit,
) {
    when (requestState) {
        RequestState.Loading -> FullscreenLoadingStage(title = item.title)
        is RequestState.Failure ->
            FullscreenFailureStage(
                message = requestState.throwable?.message ?: "Failed to load GIF stream"
            )
        is RequestState.Success -> {
            when (gifDecodeState) {
                GifByteDecodeState.Idle,
                GifByteDecodeState.Loading -> FullscreenLoadingStage(title = item.title)
                is GifByteDecodeState.Failed ->
                    FullscreenFailureStage(message = gifDecodeState.message)
                is GifByteDecodeState.Ready ->
                    FullscreenAnimatedStage(
                        item = item,
                        readyState = gifDecodeState,
                        dataSource = requestState.dataSource,
                        playbackLifecycleState = playbackLifecycleState,
                        glideCore = glideCore,
                        restartSignal = restartSignal,
                        onPainterUpdated = onPainterUpdated,
                    )
            }
        }
    }
}

@Composable
private fun FullscreenLoadingStage(title: String, modifier: Modifier = Modifier) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.fillMaxSize().testTag(KmpGiphyTestTags.FULLSCREEN_STATE_LOADING),
    ) {
        BasicText(
            text = "Loading GIF: $title...",
            style = TextStyle(color = GiphyPalette.PrimaryTextColor, fontSize = BODY_SIZE_SP.sp),
        )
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
private fun FullscreenAnimatedStage(
    item: GiphyResult,
    readyState: GifByteDecodeState.Ready,
    dataSource: CoreDataSource,
    playbackLifecycleState: GlideLifecycleState,
    glideCore: GlideCore?,
    restartSignal: Int,
    onPainterUpdated: (AnimatedImagePainter?) -> Unit,
) {
    val frameSource =
        remember(readyState.bytes, glideCore) {
            CoreGifFrameSource.fromBytes(
                gifBytes = readyState.bytes,
                arrayPool = glideCore?.arrayPool ?: CoreLruArrayPool(),
            )
        }
    if (frameSource == null) {
        FullscreenFailureStage(message = "CoreGifFrameSource rejected GIF bytes")
        return
    }

    val animatedPainter =
        rememberManagedAnimatedPainter(
            frameSource = frameSource,
            playbackLifecycleState = playbackLifecycleState,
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
        restartSignal = restartSignal,
        onSnapshot = { frameIndex, completedLoops, isRunning ->
            observedFrameIndex = frameIndex
            observedCompletedLoops = completedLoops
            observedRunning = isRunning
        },
    )

    Column(modifier = Modifier.fillMaxSize().testTag(KmpGiphyTestTags.FULLSCREEN_STATE_SUCCESS)) {
        Box(modifier = Modifier.weight(1f).fillMaxWidth().padding(8.dp)) {
            Image(
                painter = animatedPainter,
                contentDescription = item.title,
                contentScale = ContentScale.Fit,
                modifier =
                    Modifier.fillMaxSize().testTag(KmpGiphyTestTags.FULLSCREEN_ANIMATED_IMAGE),
            )
        }
        FullscreenStatusFooter(
            isRunning = observedRunning,
            dataSource = dataSource,
            currentFrameIndex = observedFrameIndex,
            frameCount = frameSource.frameCount,
            completedLoops = observedCompletedLoops,
        )
    }
}

@Composable
private fun rememberManagedAnimatedPainter(
    frameSource: CoreGifFrameSource,
    playbackLifecycleState: GlideLifecycleState,
    onPainterUpdated: (AnimatedImagePainter?) -> Unit,
): AnimatedImagePainter {
    val scope = rememberCoroutineScope()
    val animatedPainter =
        remember(frameSource, scope, playbackLifecycleState) {
            AnimatedImagePainter(
                frameSource = frameSource,
                scope = scope,
                lifecycleState = playbackLifecycleState,
                filterQuality = FilterQuality.Medium,
            )
        }
    DisposableEffect(animatedPainter) {
        onPainterUpdated(animatedPainter)
        onDispose { onPainterUpdated(null) }
    }
    return animatedPainter
}

@Composable
private fun ObserveAnimatedPainterEffect(
    animatedPainter: AnimatedImagePainter,
    playbackLifecycleState: GlideLifecycleState,
    restartSignal: Int,
    onSnapshot: (frameIndex: Int, completedLoops: Int, isRunning: Boolean) -> Unit,
) {
    LaunchedEffect(animatedPainter, playbackLifecycleState, restartSignal) {
        playbackLifecycleState.isAnimationStartedFlow.collectLatest { isStarted ->
            // Yield twice so AnimatedImagePainter's lifecycleJob processes start/stop first.
            yield()
            yield()
            onSnapshot(
                animatedPainter.currentFrameIndex.coerceAtLeast(0),
                animatedPainter.completedLoops,
                animatedPainter.isAnimationRunning,
            )
            if (isStarted) {
                while (isActive && animatedPainter.isAnimationRunning) {
                    withFrameNanos {}
                    onSnapshot(
                        animatedPainter.currentFrameIndex.coerceAtLeast(0),
                        animatedPainter.completedLoops,
                        animatedPainter.isAnimationRunning,
                    )
                }
            }
        }
    }
}

@Composable
private fun FullscreenStatusFooter(
    isRunning: Boolean,
    dataSource: CoreDataSource,
    currentFrameIndex: Int,
    frameCount: Int,
    completedLoops: Int,
) {
    val playbackLabel = if (isRunning) "Playing" else "Paused"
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

private suspend fun loadAndValidateGifBytes(glideCore: GlideCore, url: String): GifByteDecodeState {
    val request = ImageRequest(model = url, transcodeClass = ByteArray::class)
    return when (val result = glideCore.execute(request)) {
        is GlideResult.Failure -> GifByteDecodeState.Failed(result.exception.message)
        is GlideResult.Success -> {
            val rawBytes = result.use { it.value.copyOf() }
            withContext(glideCore.dispatchers.animationDispatcher) { validateGifBytes(rawBytes) }
        }
    }
}

private fun validateGifBytes(rawBytes: ByteArray): GifByteDecodeState {
    val header =
        if (rawBytes.isNotEmpty()) {
            CoreGifHeaderParser().setData(rawBytes).parseHeader()
        } else {
            null
        }
    return when {
        rawBytes.isEmpty() -> GifByteDecodeState.Failed("Empty GIF payload")
        header == null || header.status != CoreGifDecoder.STATUS_OK || header.frameCount <= 0 ->
            GifByteDecodeState.Failed(
                "Invalid GIF header (status=${header?.status}, frames=${header?.frameCount})"
            )
        else -> {
            val probeError = probeAllGifFrames(header = header, rawBytes = rawBytes)
            if (probeError != null) {
                GifByteDecodeState.Failed(probeError)
            } else {
                GifByteDecodeState.Ready(bytes = rawBytes, frameCount = header.frameCount)
            }
        }
    }
}

private fun probeAllGifFrames(
    header: com.bumptech.glide.core.gifdecoder.CoreGifHeader,
    rawBytes: ByteArray,
): String? {
    val probeDecoder = CoreGifDecoder(header = header, rawData = rawBytes)
    return try {
        var failureReason: String? = null
        for (frameIndex in 0 until header.frameCount) {
            probeDecoder.advance()
            val buffer = probeDecoder.getNextFrame()
            if (buffer == null || probeDecoder.status != CoreGifDecoder.STATUS_OK) {
                failureReason = "Corrupt GIF frame $frameIndex (status=${probeDecoder.status})"
                break
            }
        }
        failureReason
    } finally {
        probeDecoder.clear()
    }
}
