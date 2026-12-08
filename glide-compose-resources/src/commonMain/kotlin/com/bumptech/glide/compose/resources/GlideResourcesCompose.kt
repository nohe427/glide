package com.bumptech.glide.compose.resources

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalInspectionMode
import com.bumptech.glide.compose.GlideExtraOptions
import com.bumptech.glide.compose.GlideRequestManager
import com.bumptech.glide.compose.LocalGlideRequestManager
import com.bumptech.glide.compose.Placeholder
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.request.RequestConfig
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.ResourceEnvironment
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
 *   [installComposeResources] applied. The platform-default core uses each target's built-in
 *   defaults (`withAndroidDefaults`, `withJvmDefaults`, `withAppleDefaults`, or `withWasmDefaults`)
 *   without `:glide-ktor`; apps needing Ktor `HttpClient` pipelines (for example Desktop JVM apps
 *   using `:glide-ktor`) should provide a Ktor-configured [GlideCore] explicitly.
 * - Attaches the active [org.jetbrains.compose.resources.rememberResourceEnvironment] and
 *   [DrawableResourceQualifiers] per request only for [DrawableResource] (and qualifier-less
 *   [DrawableResourceModel]) loads without mutating [defaultConfig] for unrelated models, so even
 *   direct `GlideImage(model = Res.drawable.xxx)` calls invalidate caches cleanly when density,
 *   dark theme, or locale changes while HTTP URLs and custom models share identical
 *   `CoreEngineKey`s with a plain `GlideRequestManager(glideCore, defaultConfig)`.
 */
@Composable
public fun rememberGlideResourcesRequestManager(
    glideCore: GlideCore? = null,
    defaultConfig: RequestConfig = RequestConfig.DEFAULT,
): GlideRequestManager {
    val resolvedCore = glideCore ?: rememberDefaultGlideResourcesCore()
    val environment = org.jetbrains.compose.resources.rememberResourceEnvironment()
    val qualifiers = rememberCurrentDrawableResourceQualifiers()
    val modelOptionsKey =
        remember(environment, qualifiers) {
            ComposeResourcesModelOptionsKey(environment = environment, qualifiers = qualifiers)
        }
    val drawableResourceOptions =
        remember(modelOptionsKey) {
            GlideExtraOptions.of(
                mapOf(
                    ComposeResourceOptions.RESOURCE_ENVIRONMENT to environment,
                    ComposeResourceOptions.RESOURCE_QUALIFIERS to qualifiers,
                )
            )
        }
    val qualifierOnlyOptions =
        remember(qualifiers) {
            GlideExtraOptions.EMPTY.withOption(
                ComposeResourceOptions.RESOURCE_QUALIFIERS,
                qualifiers,
            )
        }
    return remember(resolvedCore, defaultConfig, modelOptionsKey) {
        GlideRequestManager(glideCore = resolvedCore, defaultConfig = defaultConfig)
            .withModelOptions(key = modelOptionsKey) { model ->
                when {
                    model is DrawableResource -> drawableResourceOptions
                    model is DrawableResourceModel && model.qualifiers == null ->
                        qualifierOnlyOptions
                    else -> GlideExtraOptions.EMPTY
                }
            }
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
 * The caller retains lifecycle ownership of an explicitly provided [glideCore] (neither explicit
 * nor cached platform-default cores are shut down when this composable leaves composition). Apps
 * using `:glide-ktor` (including Desktop JVM apps) should supply their Ktor-configured [glideCore]
 * here (or via the `glideCoreFactory` overload) and obtain request builders from
 * [LocalGlideRequestManager]`.current`.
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
 * [glideCoreFactory], and automatically invokes [GlideCore.shutdown] via `DisposableEffect` when
 * removed from composition.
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
    DisposableEffect(glideCore) { onDispose { glideCore.shutdown() } }
    val manager =
        rememberGlideResourcesRequestManager(glideCore = glideCore, defaultConfig = defaultConfig)
    CompositionLocalProvider(LocalGlideRequestManager provides manager, content = content)
}

private data class ComposeResourcesModelOptionsKey(
    val environment: ResourceEnvironment,
    val qualifiers: DrawableResourceQualifiers,
)

@Composable internal expect fun rememberDefaultGlideResourcesCore(): GlideCore
