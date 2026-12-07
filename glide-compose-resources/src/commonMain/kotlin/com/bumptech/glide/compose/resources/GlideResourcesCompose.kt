package com.bumptech.glide.compose.resources

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalInspectionMode
import com.bumptech.glide.compose.GlideRequestManager
import com.bumptech.glide.compose.LocalGlideRequestManager
import com.bumptech.glide.compose.Placeholder
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.request.RequestConfig
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource

/**
 * Creates a [Placeholder] backed by Compose Multiplatform's [painterResource] for [resource].
 *
 * Both raster images (`.png`, `.jpg`, `.webp`, `.gif`) and XML vector drawables (`.xml`) render
 * cleanly in `loading`, `failure`, and `LocalInspectionMode` `@Preview` modes without initializing
 * [GlideCore].
 */
@Composable
public fun placeholder(resource: DrawableResource): Placeholder =
    com.bumptech.glide.compose.placeholder(painterResource(resource))

/**
 * Remembers a [GlideRequestManager] configured for Compose Multiplatform Resources:
 * - Uses [glideCore] when provided, or a cached platform-default [GlideCore] with
 *   [installComposeResources] applied.
 * - Attaches the active [org.jetbrains.compose.resources.rememberResourceEnvironment] and
 *   [DrawableResourceQualifiers] into [defaultConfig] options so even direct `GlideImage(model =
 *   Res.drawable.xxx)` calls invalidate caches cleanly when density, dark theme, or locale changes.
 */
@Composable
public fun rememberGlideResourcesRequestManager(
    glideCore: GlideCore? = null,
    defaultConfig: RequestConfig = RequestConfig.DEFAULT,
): GlideRequestManager {
    val resolvedCore = glideCore ?: rememberDefaultGlideResourcesCore()
    val environment = org.jetbrains.compose.resources.rememberResourceEnvironment()
    val qualifiers = rememberCurrentDrawableResourceQualifiers()
    val effectiveConfig =
        remember(defaultConfig, environment, qualifiers) {
            defaultConfig.copy {
                option(ComposeResourceOptions.RESOURCE_ENVIRONMENT, environment)
                option(ComposeResourceOptions.RESOURCE_QUALIFIERS, qualifiers)
            }
        }
    return remember(resolvedCore, effectiveConfig) {
        GlideRequestManager(glideCore = resolvedCore, defaultConfig = effectiveConfig)
    }
}

/**
 * Provides an explicit [requestManager] via [LocalGlideRequestManager] to descendant composables.
 */
@Composable
public fun ProvideGlideResourcesRequestManager(
    requestManager: GlideRequestManager,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalGlideRequestManager provides requestManager, content = content)
}

/**
 * Provides a Compose-Resources-enabled [GlideRequestManager] via [LocalGlideRequestManager] to
 * descendant `GlideImage` composables.
 *
 * When [LocalInspectionMode] is `true` (`@Preview`), skips initializing [GlideCore] so preview
 * placeholders render without instantiating disk caches or platform observers.
 */
@Composable
public fun ProvideGlideResourcesRequestManager(
    glideCore: GlideCore? = null,
    defaultConfig: RequestConfig = RequestConfig.DEFAULT,
    content: @Composable () -> Unit,
) {
    if (LocalInspectionMode.current) {
        content()
        return
    }
    val manager =
        rememberGlideResourcesRequestManager(glideCore = glideCore, defaultConfig = defaultConfig)
    CompositionLocalProvider(LocalGlideRequestManager provides manager, content = content)
}

/**
 * Provides a lazily constructed [GlideRequestManager] via [LocalGlideRequestManager] using
 * [glideCoreFactory].
 *
 * When [LocalInspectionMode] is `true` (`@Preview`), neither [glideCoreFactory] nor [GlideCore] is
 * invoked.
 */
@Composable
public fun ProvideGlideResourcesRequestManager(
    glideCoreFactory: () -> GlideCore,
    defaultConfig: RequestConfig = RequestConfig.DEFAULT,
    content: @Composable () -> Unit,
) {
    if (LocalInspectionMode.current) {
        content()
        return
    }
    val glideCore = remember { glideCoreFactory() }
    val manager =
        rememberGlideResourcesRequestManager(glideCore = glideCore, defaultConfig = defaultConfig)
    CompositionLocalProvider(LocalGlideRequestManager provides manager, content = content)
}

@Composable internal expect fun rememberDefaultGlideResourcesCore(): GlideCore
