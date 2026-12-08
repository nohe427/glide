package com.bumptech.glide.compose.resources

import com.bumptech.glide.core.load.CoreOption
import org.jetbrains.compose.resources.ResourceEnvironment

/**
 * [CoreOption] keys propagated by `:glide-compose-resources` request managers for
 * `DrawableResource` (and qualifier-less `DrawableResourceModel`) loads so direct `GlideImage(model
 * = Res.drawable.xxx)` calls participate in Compose configuration invalidation across memory and
 * disk caches without mutating cache keys for unrelated models (such as HTTP URLs or custom
 * models).
 */
public object ComposeResourceOptions {
    /**
     * Memory-cache option holding the active [ResourceEnvironment] captured from Compose when
     * `ProvideGlideResourcesRequestManager` or `rememberGlideResourcesRequestManager` is used.
     */
    public val RESOURCE_ENVIRONMENT: CoreOption<ResourceEnvironment> =
        CoreOption.memory("com.bumptech.glide.compose.resources.ResourceEnvironment")

    /**
     * Disk-cache-aware option holding explicit [DrawableResourceQualifiers] captured from Compose
     * so resource cache keys invalidate deterministically across density, theme, and locale
     * changes.
     */
    public val RESOURCE_QUALIFIERS: CoreOption<DrawableResourceQualifiers> =
        CoreOption.disk(
            key = "com.bumptech.glide.compose.resources.ResourceQualifiers",
            cacheKeyUpdater = { keyBytes, qualifiers, digest ->
                digest.update(keyBytes)
                digest.updateUtf8(qualifiers.canonicalKey())
            },
        )
}
