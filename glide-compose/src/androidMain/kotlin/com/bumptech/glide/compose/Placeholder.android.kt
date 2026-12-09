package com.bumptech.glide.compose

import android.content.Context
import android.content.res.Resources
import android.graphics.drawable.Drawable
import androidx.annotation.DrawableRes
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalContext
import com.bumptech.glide.core.AndroidPlatformImage

/**
 * Creates a [Placeholder] backed by an Android [Drawable] (or `null` for an empty placeholder)
 * without initializing `GlideCore`.
 *
 * Non-null [drawable] instances are remembered per composition call site via
 * [Placeholder.OfComposablePainter] so inline `placeholder(drawable)` calls preserve request
 * stability across recompositions while avoiding shared mutable `Painter` state across siblings.
 */
public fun placeholder(drawable: Drawable?): Placeholder =
    if (drawable == null) {
        Placeholder.OfPainter(null)
    } else {
        Placeholder.OfComposablePainter(key = drawable) {
            remember(drawable) { AndroidPlatformImage.DrawableImage(drawable).toPainter() }
        }
    }

/**
 * Creates a [Placeholder] resolved lazily in composition from an Android [@DrawableRes]
 * [resourceId] via `LocalContext.current.getDrawable(resourceId)` without initializing `GlideCore`.
 *
 * Invalid or missing resource IDs (including `0`) resolve safely to an empty placeholder.
 */
@Suppress("LocalContextGetResourceValueCall")
public fun placeholder(@DrawableRes resourceId: Int): Placeholder =
    Placeholder.OfComposablePainter(key = resourceId) {
        val context = LocalContext.current
        remember(context, resourceId) { resolveDrawableResourcePainter(context, resourceId) }
    }

@Suppress("LocalContextGetResourceValueCall", "SwallowedException")
private fun resolveDrawableResourcePainter(
    context: Context,
    @DrawableRes resourceId: Int,
): Painter? {
    if (resourceId == 0) {
        return null
    }
    val drawable =
        try {
            context.getDrawable(resourceId)
        } catch (_: Resources.NotFoundException) {
            null
        }
    return drawable?.let { AndroidPlatformImage.DrawableImage(it).toPainter() }
}
