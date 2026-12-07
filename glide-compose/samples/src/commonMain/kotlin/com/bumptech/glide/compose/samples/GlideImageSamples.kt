@file:Suppress("MagicNumber")

package com.bumptech.glide.compose.samples

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.bumptech.glide.compose.CrossFade
import com.bumptech.glide.compose.GlideImage
import com.bumptech.glide.compose.RequestState
import com.bumptech.glide.compose.glideRequestOptions
import com.bumptech.glide.compose.placeholder
import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy

@Composable
internal fun basicGlideImageSample() {
    GlideImage(
        model = "https://example.com/photo.jpg",
        contentDescription = "Sample photo",
        modifier = Modifier.size(120.dp),
        contentScale = ContentScale.Crop,
        loading = placeholder(Color.LightGray),
        failure = placeholder(Color.Red),
        transition = CrossFade(),
    )
}

@Composable
internal fun glideImageWithOptionsAndCallbacksSample() {
    var loadStatus by remember { mutableStateOf("Idle") }
    val options = remember {
        glideRequestOptions {
            override(240, 240)
            priority(CorePriority.HIGH)
            diskCacheStrategy(CoreDiskCacheStrategy.ALL)
            thumbnail("https://example.com/photo-thumb.jpg") { override(60, 60) }
            error("https://example.com/photo-fallback.jpg")
            fallback("https://example.com/empty-avatar.png")
        }
    }

    Column {
        GlideImage(
            model = "https://example.com/photo.jpg",
            contentDescription = "Profile avatar",
            modifier = Modifier.size(120.dp),
            contentScale = ContentScale.Crop,
            options = options,
            transition = CrossFade(durationMillis = 250),
            onState = { state ->
                loadStatus =
                    when (state) {
                        RequestState.Loading -> "Loading"
                        is RequestState.Success -> "Loaded from ${state.dataSource}"
                        is RequestState.Failure -> "Failed: ${state.throwable?.message}"
                    }
            },
            requestBuilderTransform = { builder -> builder.clearOnStop(true) },
        )
        BasicText(text = loadStatus)
    }
}

@Composable
internal fun placeholderVariantsSample(fallbackPainter: Painter) {
    GlideImage(
        model = "https://example.com/banner.jpg",
        contentDescription = "Hero banner",
        modifier = Modifier.size(240.dp, 120.dp),
        loading =
            placeholder {
                Box(
                    modifier = Modifier.fillMaxSize().background(Color.LightGray),
                    contentAlignment = Alignment.Center,
                ) {
                    BasicText(text = "Loading...")
                }
            },
        failure = placeholder(fallbackPainter),
    )
}

@Composable
internal fun placeholderPainterSample() {
    val loadingPainter = remember { ColorPainter(Color.LightGray) }
    GlideImage(
        model = "https://example.com/photo.jpg",
        contentDescription = "Photo with Painter placeholder",
        modifier = Modifier.size(96.dp),
        loading = placeholder(loadingPainter),
    )
}

@Composable
internal fun placeholderColorSample() {
    GlideImage(
        model = "https://example.com/photo.jpg",
        contentDescription = "Photo with Color placeholder",
        modifier = Modifier.size(96.dp),
        loading = placeholder(Color.LightGray),
        failure = placeholder(Color.DarkGray),
    )
}

@Composable
internal fun placeholderComposableSample() {
    GlideImage(
        model = "https://example.com/photo.jpg",
        contentDescription = "Photo with Composable placeholder",
        modifier = Modifier.size(96.dp),
        loading =
            placeholder {
                Box(
                    modifier = Modifier.fillMaxSize().background(Color.LightGray),
                    contentAlignment = Alignment.Center,
                ) {
                    BasicText(text = "Loading...")
                }
            },
    )
}
