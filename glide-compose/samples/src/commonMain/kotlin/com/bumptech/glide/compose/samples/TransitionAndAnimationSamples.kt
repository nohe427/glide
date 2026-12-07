@file:Suppress("MagicNumber")

package com.bumptech.glide.compose.samples

import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.dp
import com.bumptech.glide.compose.AnimatedFramesPainter
import com.bumptech.glide.compose.AnimatedImageFrame
import com.bumptech.glide.compose.AnimatedImagePainter
import com.bumptech.glide.compose.CoreGifFrameSource
import com.bumptech.glide.compose.CrossFade
import com.bumptech.glide.compose.CrossFadePainter
import com.bumptech.glide.compose.DoNotTransition
import com.bumptech.glide.compose.GlideImage
import com.bumptech.glide.compose.GlideLifecycleStatus
import com.bumptech.glide.compose.Transition
import com.bumptech.glide.compose.rememberGlideLifecycleState
import com.bumptech.glide.core.load.CoreDataSource
import kotlinx.coroutines.CoroutineScope

@Composable
internal fun crossFadeSample() {
    GlideImage(
        model = "https://example.com/photo.jpg",
        contentDescription = "Cross-faded image",
        modifier = Modifier.size(120.dp),
        transition = CrossFade(durationMillis = 300, animationSpec = tween(durationMillis = 300)),
    )
}

@Composable
internal fun doNotTransitionSample() {
    GlideImage(
        model = "https://example.com/photo.jpg",
        contentDescription = "Immediate image without transition",
        modifier = Modifier.size(120.dp),
        transition = DoNotTransition,
    )
}

@Composable
internal fun customTransitionSample() {
    val fastFadeFactory = remember {
        object : Transition.Factory {
            override fun build(): Transition =
                object : Transition {
                    override fun createPainter(
                        placeholder: Painter?,
                        target: Painter,
                        dataSource: CoreDataSource,
                        scope: CoroutineScope,
                    ): Painter =
                        if (dataSource == CoreDataSource.MEMORY_CACHE) {
                            target
                        } else {
                            CrossFadePainter(
                                placeholder = placeholder,
                                target = target,
                                dataSource = dataSource,
                                scope = scope,
                                animationSpec = tween(durationMillis = 150),
                            )
                        }
                }
        }
    }

    GlideImage(
        model = "https://example.com/photo.jpg",
        contentDescription = "Custom transition image",
        modifier = Modifier.size(120.dp),
        transition = fastFadeFactory,
    )
}

@Composable
internal fun animatedImagePainterSample(gifBytes: ByteArray) {
    val scope = rememberCoroutineScope()
    val lifecycleState = rememberGlideLifecycleState()
    val frameSource = remember(gifBytes) { CoreGifFrameSource.fromBytes(gifBytes) }
    if (frameSource != null) {
        val painter =
            remember(frameSource, scope, lifecycleState) {
                AnimatedImagePainter(
                    frameSource = frameSource,
                    scope = scope,
                    lifecycleState = lifecycleState,
                    filterQuality = FilterQuality.Medium,
                    onAnimationEnd = { /* Finite Netscape loop completed */ },
                )
            }
        Image(
            painter = painter,
            contentDescription = "Animated GIF",
            modifier = Modifier.size(160.dp),
        )
    }
}

@Composable
internal fun animatedFramesPainterSample(frames: List<AnimatedImageFrame>) {
    val scope = rememberCoroutineScope()
    val painter =
        remember(frames, scope) {
            AnimatedFramesPainter(
                frames = frames,
                scope = scope,
                loopCount = AnimatedFramesPainter.LOOP_FOREVER,
            )
        }
    Image(
        painter = painter,
        contentDescription = "Frame-by-frame animation",
        modifier = Modifier.size(120.dp),
    )
}

@Composable
internal fun glideLifecycleStateSample() {
    val lifecycleState = rememberGlideLifecycleState()
    Column {
        BasicText(
            text =
                if (lifecycleState.status == GlideLifecycleStatus.STARTED) {
                    "Lifecycle started"
                } else {
                    "Lifecycle stopped"
                }
        )
        GlideImage(
            model = "https://example.com/animated.gif",
            contentDescription = "Lifecycle-aware image",
            modifier = Modifier.size(120.dp),
            requestBuilderTransform = { it.clearOnStop(true) },
        )
    }
}
