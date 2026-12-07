@file:Suppress("MagicNumber")

package com.bumptech.glide.compose.samples

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.bumptech.glide.compose.CrossFade
import com.bumptech.glide.compose.GlideSubcomposition
import com.bumptech.glide.compose.RequestState
import com.bumptech.glide.compose.rememberGlidePainter
import com.bumptech.glide.compose.toPainter
import com.bumptech.glide.core.PlatformImage

@Composable
internal fun glideSubcompositionSample() {
    GlideSubcomposition(
        model = "https://example.com/photo.jpg",
        modifier = Modifier.size(160.dp),
        transition = CrossFade(),
    ) {
        when (val currentState = state) {
            RequestState.Loading -> {
                Box(
                    modifier = Modifier.fillMaxSize().background(Color.LightGray),
                    contentAlignment = Alignment.Center,
                ) {
                    BasicText(text = "Loading...")
                }
            }
            is RequestState.Success -> {
                Image(
                    painter = painter,
                    contentDescription = "Loaded from ${currentState.dataSource}",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            is RequestState.Failure -> {
                Box(
                    modifier = Modifier.fillMaxSize().background(Color.Red),
                    contentAlignment = Alignment.Center,
                ) {
                    BasicText(text = currentState.throwable?.message ?: "Failed")
                }
            }
        }
    }
}

@Composable
internal fun requestStateHandlingSample() {
    GlideSubcomposition(model = "https://example.com/photo.jpg", modifier = Modifier.size(120.dp)) {
        when (val currentState = state) {
            RequestState.Loading -> BasicText(text = "Loading")
            is RequestState.Success ->
                Image(
                    painter = currentState.painter,
                    contentDescription = "Image (${currentState.dataSource})",
                    modifier = Modifier.fillMaxSize(),
                )
            is RequestState.Failure -> BasicText(text = "Error: ${currentState.throwable?.message}")
        }
    }
}

@Composable
internal fun rememberGlidePainterSample() {
    val loadingPainter = remember { ColorPainter(Color.LightGray) }
    val painter =
        rememberGlidePainter(
            model = "https://example.com/photo.jpg",
            contentScale = ContentScale.Crop,
            loading = loadingPainter,
            transition = CrossFade(),
            requestBuilderTransform = { it.override(256, 256) },
        )

    Column {
        Image(
            painter = painter,
            contentDescription = "Remembered painter image",
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(128.dp),
        )
        BasicText(text = "Status: ${painter.status}")
    }
}

@Composable
internal fun platformImageToPainterSample(platformImage: PlatformImage) {
    val painter = remember(platformImage) { platformImage.toPainter(FilterQuality.High) }
    Image(
        painter = painter,
        contentDescription = "Decoded PlatformImage",
        modifier = Modifier.size(120.dp),
    )
}
