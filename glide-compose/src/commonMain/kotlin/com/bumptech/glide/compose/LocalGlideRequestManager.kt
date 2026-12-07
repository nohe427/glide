package com.bumptech.glide.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * [ProvidableCompositionLocal] supplying a custom [GlideRequestManager] (backed by a configured
 * [com.bumptech.glide.core.GlideCore] instance, for example with `:glide-ktor` or a test engine) to
 * descendant [GlideImage] composables.
 *
 * Defaults to `null`, in which case [GlideImage] falls back to a platform-default
 * [GlideRequestManager] configured via `withAndroidDefaults` / `withJvmDefaults` /
 * `withAppleDefaults` / `withWasmDefaults`.
 *
 * @sample com.bumptech.glide.compose.samples.localGlideRequestManagerSample
 */
public val LocalGlideRequestManager: ProvidableCompositionLocal<GlideRequestManager?> =
    staticCompositionLocalOf {
        null
    }

@Composable internal expect fun rememberDefaultGlideRequestManager(): GlideRequestManager
