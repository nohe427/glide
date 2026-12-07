@file:Suppress("MagicNumber")

package com.bumptech.glide.compose.samples

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.bumptech.glide.compose.GlideErrorRequest
import com.bumptech.glide.compose.GlideExtraOptions
import com.bumptech.glide.compose.GlideImage
import com.bumptech.glide.compose.GlideRequestManager
import com.bumptech.glide.compose.GlideSize
import com.bumptech.glide.compose.GlideThumbnail
import com.bumptech.glide.compose.GlideTransformations
import com.bumptech.glide.compose.ImmediateGlideSize
import com.bumptech.glide.compose.LocalGlideRequestManager
import com.bumptech.glide.compose.glideRequestOptions
import com.bumptech.glide.compose.isValidGlideDimension
import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreOption
import com.bumptech.glide.core.load.CoreTransformation
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.signature.CoreObjectKey

@Composable
internal fun localGlideRequestManagerSample() {
    val glideCore = remember { GlideCore.builder().build() }
    val requestManager = remember(glideCore) { GlideRequestManager(glideCore) }
    DisposableEffect(glideCore) { onDispose { glideCore.shutdown() } }

    CompositionLocalProvider(LocalGlideRequestManager provides requestManager) {
        GlideImage(
            model = "https://example.com/photo.jpg",
            contentDescription = "Photo using LocalGlideRequestManager",
            modifier = Modifier.size(120.dp),
        )
    }
}

@Composable
internal fun glideRequestManagerSample() {
    val glideCore = remember { GlideCore.builder().build() }
    val requestManager = remember(glideCore) { GlideRequestManager(glideCore) }
    DisposableEffect(glideCore) { onDispose { glideCore.shutdown() } }

    GlideImage(
        model = "https://example.com/photo.jpg",
        contentDescription = "Photo using explicit GlideRequestManager",
        modifier = Modifier.size(120.dp),
        requestManager = requestManager,
    )
}

@Composable
internal fun glideRequestOptionsSample() {
    val baseOptions = remember {
        glideRequestOptions {
            override(256, 256)
            centerCrop()
            diskCacheStrategy(CoreDiskCacheStrategy.ALL)
            priority(CorePriority.HIGH)
            signature(CoreObjectKey("avatar-v2"))
            timeout(5_000)
            clearOnStop(true)
        }
    }
    val lowResOptions = remember(baseOptions) { baseOptions.copy { sizeMultiplier(0.5f) } }

    GlideImage(
        model = "https://example.com/avatar.jpg",
        contentDescription = "User avatar",
        modifier = Modifier.size(128.dp),
        options = lowResOptions,
    )
}

internal fun glideRequestBuilderSample(requestManager: GlideRequestManager) {
    val builder =
        requestManager
            .load("https://example.com/photo.jpg")
            .override(320, 240)
            .centerCrop()
            .diskCacheStrategy(CoreDiskCacheStrategy.RESOURCE)
            .thumbnail(0.25f)
            .error("https://example.com/error.png")
            .fallback("https://example.com/placeholder.png")
            .clearOnStop(true)

    val imageRequest = builder.buildImageRequest(GlideSize(320, 240))
    check(imageRequest.model != null)
}

@Composable
internal fun glideThumbnailSample() {
    val options = remember {
        glideRequestOptions {
            thumbnail(
                GlideThumbnail.chain(
                    GlideThumbnail.request("https://example.com/photo-medium.jpg") {
                        override(256, 256)
                    },
                    GlideThumbnail.sizeMultiplier(0.1f),
                )
            )
        }
    }

    GlideImage(
        model = "https://example.com/photo-full.jpg",
        contentDescription = "Progressive photo",
        modifier = Modifier.size(240.dp),
        options = options,
    )
}

@Composable
internal fun glideErrorRequestSample() {
    val options = remember {
        glideRequestOptions {
            error(
                GlideErrorRequest.create("https://example.com/fallback-photo.jpg") {
                    override(128, 128)
                    centerCrop()
                }
            )
        }
    }

    GlideImage(
        model = "https://example.com/primary-photo.jpg",
        contentDescription = "Photo with error fallback",
        modifier = Modifier.size(128.dp),
        options = options,
    )
}

@Composable
internal fun glideTransformationsSample(circleCrop: CoreTransformation<PlatformImage>) {
    val transformations =
        remember(circleCrop) {
            GlideTransformations.of(
                resourceClass = PlatformImage::class,
                transformation = circleCrop,
            )
        }

    GlideImage(
        model = "https://example.com/avatar.jpg",
        contentDescription = "Transformed avatar",
        modifier = Modifier.size(96.dp),
        options = glideRequestOptions { transformations(transformations) },
    )
}

@Composable
internal fun glideExtraOptionsSample() {
    val customOption = remember { CoreOption.memory("example.renderMode", "hdr") }
    val extra = remember(customOption) { GlideExtraOptions.EMPTY.withOption(customOption, "sdr") }

    GlideImage(
        model = "https://example.com/photo.jpg",
        contentDescription = "Photo with custom CoreOption",
        modifier = Modifier.size(120.dp),
        options = glideRequestOptions { extraOptions = extra },
    )
}

@Composable
internal fun glideSizeOverrideSample() {
    val targetSize = remember { GlideSize(width = 256, height = 256) }
    check(targetSize.width.isValidGlideDimension())
    val resolvable = remember(targetSize) { ImmediateGlideSize(targetSize) }

    GlideImage(
        model = "https://example.com/photo.jpg",
        contentDescription = "Fixed-size image",
        modifier = Modifier.size(128.dp),
        options = glideRequestOptions { override(resolvable.size) },
    )
}
