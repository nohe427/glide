package com.bumptech.glide.samples.kmpflickr.ui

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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bumptech.glide.compose.CrossFade
import com.bumptech.glide.compose.GlidePainter
import com.bumptech.glide.compose.GlideSubcomposition
import com.bumptech.glide.compose.LocalGlideRequestManager
import com.bumptech.glide.compose.RequestState
import com.bumptech.glide.compose.glideRequestOptions
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.request.target.CoreTarget
import com.bumptech.glide.core.signature.CoreEmptySignature
import com.bumptech.glide.core.signature.CoreObjectKey
import com.bumptech.glide.samples.kmpflickr.FlickrCacheStats
import com.bumptech.glide.samples.kmpflickr.api.FlickrApi
import com.bumptech.glide.samples.kmpflickr.api.FlickrPhoto
import com.bumptech.glide.samples.kmpflickr.api.FlickrRequestStats
import com.bumptech.glide.samples.kmpflickr.resources.Res
import com.bumptech.glide.samples.kmpflickr.resources.ic_flickr_error
import com.bumptech.glide.samples.kmpflickr.resources.ic_flickr_placeholder
import org.jetbrains.compose.resources.painterResource

private val CardShape = RoundedCornerShape(10.dp)

@Suppress("LongParameterList")
@Composable
internal fun FullscreenPhotoView(
    photo: FlickrPhoto,
    cacheStats: FlickrCacheStats,
    requestStats: FlickrRequestStats,
    onBack: () -> Unit,
    onClearMemory: () -> Unit,
    onImageStateChanged: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val requestManager = LocalGlideRequestManager.current
    var retryAttempt by remember(photo) { mutableIntStateOf(0) }
    val fullscreenOptions = rememberFullscreenOptions(photo = photo, retryAttempt = retryAttempt)

    Column(
        modifier = modifier.fillMaxSize().testTag(KmpFlickrTestTags.FULLSCREEN_VIEW),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        FullscreenHeaderBar(
            photo = photo,
            cacheStats = cacheStats,
            requestStats = requestStats,
            onBack = onBack,
            onClearMemory = onClearMemory,
        )
        val containerModifier =
            Modifier.fillMaxWidth()
                .weight(1f)
                .clip(CardShape)
                .background(FlickrColors.CardBackground)
                .border(1.dp, FlickrColors.CardBorder, CardShape)
        if (LocalInspectionMode.current && requestManager == null) {
            FullscreenPreviewContent(photo = photo, modifier = containerModifier)
        } else {
            GlideSubcomposition(
                model = photo,
                modifier = containerModifier,
                requestManager = requestManager,
                options = fullscreenOptions,
                transition = CrossFade(),
                onState = { onImageStateChanged() },
            ) {
                FullscreenSubcompositionContent(
                    photo = photo,
                    state = state,
                    painter = painter,
                    onRetry = { retryAttempt++ },
                )
            }
        }
    }
}

@Composable
private fun rememberFullscreenOptions(photo: FlickrPhoto, retryAttempt: Int) =
    remember(photo, retryAttempt) {
        val attemptSignature: CoreKey =
            if (retryAttempt == 0) {
                CoreEmptySignature
            } else {
                CoreObjectKey("fullscreen-retry-$retryAttempt")
            }
        glideRequestOptions {
            override(CoreTarget.SIZE_ORIGINAL)
            fitCenter()
            if (retryAttempt > 0) {
                signature(attemptSignature)
            }
            thumbnail(photo) {
                override(FlickrApi.SQUARE_THUMB_SIZE)
                centerCrop()
                if (retryAttempt > 0) {
                    signature(attemptSignature)
                }
            }
        }
    }

@Composable
private fun FullscreenHeaderBar(
    photo: FlickrPhoto,
    cacheStats: FlickrCacheStats,
    requestStats: FlickrRequestStats,
    onBack: () -> Unit,
    onClearMemory: () -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier =
            Modifier.fillMaxWidth()
                .clip(CardShape)
                .background(FlickrColors.CardBackground)
                .border(1.dp, FlickrColors.CardBorder, CardShape)
                .padding(12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            FlickrPillButton(
                label = "Back",
                backgroundColor = FlickrColors.AccentBlue,
                textColor = FlickrColors.DarkButtonText,
                onClick = onBack,
                modifier = Modifier.testTag(KmpFlickrTestTags.FULLSCREEN_BACK),
            )
            Column(modifier = Modifier.weight(1f)) {
                BasicText(
                    text = photo.title.ifBlank { "Photo #${photo.id}" },
                    style =
                        TextStyle(
                            color = FlickrColors.PrimaryText,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                BasicText(
                    text = "Owner: ${photo.owner} • ID: ${photo.id}",
                    style = TextStyle(color = FlickrColors.SecondaryText, fontSize = 12.sp),
                )
            }
        }
        FlickrCacheStatsBar(
            cacheStats = cacheStats,
            requestStats = requestStats,
            onClearMemory = onClearMemory,
        )
    }
}

@Composable
private fun FullscreenPreviewContent(photo: FlickrPhoto, modifier: Modifier = Modifier) {
    Box(modifier = modifier) {
        Image(
            painter = painterResource(Res.drawable.ic_flickr_placeholder),
            contentDescription = photo.title.ifBlank { "Preview photo ${photo.id}" },
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize().padding(32.dp),
        )
        FlickrStatusBadge(
            text = "Preview",
            backgroundColor = FlickrColors.SurfaceBackground,
            textColor = FlickrColors.AccentBlue,
            modifier =
                Modifier.align(Alignment.BottomStart)
                    .padding(12.dp)
                    .testTag(KmpFlickrTestTags.FULLSCREEN_STATE),
        )
    }
}

@Composable
private fun FullscreenSubcompositionContent(
    photo: FlickrPhoto,
    state: RequestState,
    painter: Painter,
    onRetry: () -> Unit,
) {
    val contentDesc = photo.title.ifBlank { "Full screen view of photo ${photo.id}" }
    when (state) {
        RequestState.Loading ->
            FullscreenLoadingState(painter = painter, contentDescription = contentDesc)
        is RequestState.Success ->
            FullscreenSuccessState(
                painter = painter,
                state = state,
                contentDescription = contentDesc,
            )
        is RequestState.Failure -> FullscreenFailureState(state = state, onRetry = onRetry)
    }
}

@Composable
private fun FullscreenLoadingState(painter: Painter, contentDescription: String) {
    val hasPreview = (painter as? GlidePainter)?.currentImage != null
    Box(modifier = Modifier.fillMaxSize()) {
        if (hasPreview) {
            Image(
                painter = painter,
                contentDescription = contentDescription,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().testTag(KmpFlickrTestTags.FULLSCREEN_IMAGE),
            )
        } else {
            Image(
                painter = painterResource(Res.drawable.ic_flickr_placeholder),
                contentDescription = "Loading placeholder",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().padding(32.dp),
            )
        }
        FlickrStatusBadge(
            text = if (hasPreview) "Loading full image..." else "Loading...",
            backgroundColor = FlickrColors.SurfaceBackground,
            textColor = FlickrColors.AccentBlue,
            modifier =
                Modifier.align(Alignment.BottomStart)
                    .padding(12.dp)
                    .testTag(KmpFlickrTestTags.FULLSCREEN_STATE),
        )
    }
}

@Composable
private fun FullscreenSuccessState(
    painter: Painter,
    state: RequestState.Success,
    contentDescription: String,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        Image(
            painter = painter,
            contentDescription = contentDescription,
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize().testTag(KmpFlickrTestTags.FULLSCREEN_IMAGE),
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.align(Alignment.BottomStart).padding(12.dp),
        ) {
            FlickrStatusBadge(
                text = "Loaded",
                backgroundColor = FlickrColors.LiveGreen,
                textColor = FlickrColors.DarkButtonText,
                modifier = Modifier.testTag(KmpFlickrTestTags.FULLSCREEN_STATE),
            )
            FlickrStatusBadge(
                text = "Source: ${state.dataSource.name}",
                backgroundColor = FlickrColors.SurfaceBackground,
                textColor = FlickrColors.PrimaryText,
                modifier = Modifier.testTag(KmpFlickrTestTags.FULLSCREEN_DATA_SOURCE),
            )
        }
    }
}

@Composable
private fun FullscreenFailureState(state: RequestState.Failure, onRetry: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier.fillMaxSize().background(FlickrColors.ErrorSurface).padding(20.dp),
    ) {
        Image(
            painter = painterResource(Res.drawable.ic_flickr_error),
            contentDescription = "Image load failure",
            contentScale = ContentScale.Fit,
            modifier = Modifier.size(96.dp),
        )
        Spacer(modifier = Modifier.height(12.dp))
        BasicText(
            text = "Failed: ${state.throwable?.message ?: "Unable to load photo"}",
            style =
                TextStyle(
                    color = FlickrColors.PrimaryText,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                ),
            modifier = Modifier.testTag(KmpFlickrTestTags.FULLSCREEN_STATE),
        )
        Spacer(modifier = Modifier.height(12.dp))
        FlickrPillButton(
            label = "Retry",
            backgroundColor = FlickrColors.PrimaryText,
            textColor = FlickrColors.ErrorSurface,
            onClick = onRetry,
            modifier = Modifier.testTag(KmpFlickrTestTags.FULLSCREEN_RETRY_BUTTON),
        )
    }
}
