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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.painter.Painter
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
import com.bumptech.glide.compose.GlideAnimatablePainter
import com.bumptech.glide.compose.GlideLifecycleState
import com.bumptech.glide.compose.GlideLifecycleStatus
import com.bumptech.glide.compose.GlidePainter
import com.bumptech.glide.compose.GlideRequestManager
import com.bumptech.glide.compose.GlideSubcomposition
import com.bumptech.glide.compose.RequestState
import com.bumptech.glide.compose.glideRequestOptions
import com.bumptech.glide.compose.rememberGlideLifecycleState
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.samples.kmpgiphy.KmpGiphyTestTags
import com.bumptech.glide.samples.kmpgiphy.data.GiphyRequestStats
import com.bumptech.glide.samples.kmpgiphy.data.GiphyResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.yield

private const val FULLSCREEN_IMAGE_PX = 360
private const val FULLSCREEN_CROSSFADE_MS = 180
private const val CARD_CORNER_DP = 10
private const val STAGE_CORNER_DP = 8
private const val BADGE_CORNER_DP = 6
private const val TITLE_SIZE_SP = 16
private const val BODY_SIZE_SP = 13
private const val META_SIZE_SP = 12

/**
 * Fullscreen animated GIF player equivalent to the legacy Android `FullscreenActivity`, combining
 * progressive [GlideSubcomposition] `.thumbnail(...)` loading with single-pass downsampled
 * [CoreGifDecoder.fromPlatformImage] + [CoreGifFrameSource] + [AnimatedImagePainter] playback and
 * explicit [GlideLifecycleState] pause/resume controls.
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
    val latestOnAnimatedPainterChange by rememberUpdatedState(onAnimatedPainterChange)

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
            hostLifecycleState = hostLifecycleState,
            playbackLifecycleState = playbackLifecycleState,
            restartSignal = restartSignal,
            onPainterUpdated = { painter ->
                activePainter = painter
                latestOnAnimatedPainterChange?.invoke(painter)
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
    hostLifecycleState: GlideLifecycleState,
    playbackLifecycleState: GlideLifecycleState,
    restartSignal: Int,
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

    val originalUrl = item.images.original.url
    val options =
        remember(item, clearOnStopEnabled) {
            glideRequestOptions {
                override(FULLSCREEN_IMAGE_PX, FULLSCREEN_IMAGE_PX)
                clearOnStop(clearOnStopEnabled)
                thumbnail(item) { option(CoreGifDecoder.DISABLE_ANIMATION_OPTION, true) }
            }
        }

    GlideSubcomposition(
        model = originalUrl,
        requestManager = requestManager,
        options = options,
        transition = CrossFade(durationMillis = FULLSCREEN_CROSSFADE_MS),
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
            glidePainter = painter,
            hostLifecycleState = hostLifecycleState,
            playbackLifecycleState = playbackLifecycleState,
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
    glidePainter: Painter,
    hostLifecycleState: GlideLifecycleState,
    playbackLifecycleState: GlideLifecycleState,
    restartSignal: Int,
    onPainterUpdated: (AnimatedImagePainter?) -> Unit,
) {
    val currentImage = (glidePainter as? GlidePainter)?.currentImage
    when (requestState) {
        RequestState.Loading ->
            FullscreenLoadingStage(
                item = item,
                previewPainter = if (currentImage != null) glidePainter else null,
            )
        is RequestState.Failure ->
            FullscreenFailureStage(
                message = requestState.throwable?.message ?: "Failed to load GIF stream"
            )
        is RequestState.Success ->
            FullscreenSuccessStage(
                item = item,
                successState = requestState,
                glidePainter = glidePainter,
                currentImage = currentImage,
                hostLifecycleState = hostLifecycleState,
                playbackLifecycleState = playbackLifecycleState,
                restartSignal = restartSignal,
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
    successState: RequestState.Success,
    glidePainter: Painter,
    currentImage: PlatformImage?,
    hostLifecycleState: GlideLifecycleState,
    playbackLifecycleState: GlideLifecycleState,
    restartSignal: Int,
    onPainterUpdated: (AnimatedImagePainter?) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val frameSource =
        remember(currentImage, scope, playbackLifecycleState) {
            currentImage?.let(CoreGifDecoder::fromPlatformImage)?.let { decoder ->
                CoreGifFrameSource(decoder = decoder, ownsDecoder = true)
            }
        }
    if (frameSource == null) {
        FullscreenStaticSuccessStage(
            item = item,
            glidePainter = glidePainter,
            dataSource = successState.dataSource,
            onPainterUpdated = onPainterUpdated,
        )
    } else {
        DisposableEffect(frameSource) { onDispose { frameSource.dispose() } }
        StopManagedDelegateAnimationEffect(
            delegatePainter = successState.painter,
            hostLifecycleState = hostLifecycleState,
        )
        FullscreenAnimatedStage(
            item = item,
            frameSource = frameSource,
            scope = scope,
            dataSource = successState.dataSource,
            playbackLifecycleState = playbackLifecycleState,
            restartSignal = restartSignal,
            onPainterUpdated = onPainterUpdated,
        )
    }
}

@Composable
private fun StopManagedDelegateAnimationEffect(
    delegatePainter: Painter,
    hostLifecycleState: GlideLifecycleState,
) {
    // GlidePainter drives its own delegate painter; stop it so only AnimatedImagePainter ticks.
    val animatable = delegatePainter as? GlideAnimatablePainter ?: return
    DisposableEffect(animatable) {
        animatable.stopAnimation()
        onDispose { animatable.stopAnimation() }
    }
    LaunchedEffect(animatable, hostLifecycleState) {
        hostLifecycleState.isAnimationStartedFlow.collectLatest {
            yield()
            animatable.stopAnimation()
        }
    }
}

@Composable
private fun FullscreenStaticSuccessStage(
    item: GiphyResult,
    glidePainter: Painter,
    dataSource: CoreDataSource,
    onPainterUpdated: (AnimatedImagePainter?) -> Unit,
) {
    val latestOnPainterUpdated by rememberUpdatedState(onPainterUpdated)
    DisposableEffect(Unit) {
        latestOnPainterUpdated(null)
        onDispose { latestOnPainterUpdated(null) }
    }
    FullscreenSuccessContent(
        title = item.title,
        stagePainter = glidePainter,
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
    playbackLifecycleState: GlideLifecycleState,
    restartSignal: Int,
    onPainterUpdated: (AnimatedImagePainter?) -> Unit,
) {
    val animatedPainter =
        rememberManagedAnimatedPainter(
            frameSource = frameSource,
            scope = scope,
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

    FullscreenSuccessContent(
        title = item.title,
        stagePainter = animatedPainter,
        playbackLabel = if (observedRunning) "Playing" else "Paused",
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
                    Modifier.fillMaxSize().testTag(KmpGiphyTestTags.FULLSCREEN_ANIMATED_IMAGE),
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
    onPainterUpdated: (AnimatedImagePainter?) -> Unit,
): AnimatedImagePainter {
    val latestOnPainterUpdated by rememberUpdatedState(onPainterUpdated)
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
        latestOnPainterUpdated(animatedPainter)
        onDispose { latestOnPainterUpdated(null) }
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
        onSnapshot(
            animatedPainter.currentFrameIndex.coerceAtLeast(0),
            animatedPainter.completedLoops,
            animatedPainter.isAnimationRunning,
        )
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
