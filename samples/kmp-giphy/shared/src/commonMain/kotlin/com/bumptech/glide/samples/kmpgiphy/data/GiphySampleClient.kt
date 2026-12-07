@file:Suppress("MatchingDeclarationName")

package com.bumptech.glide.samples.kmpgiphy.data

import androidx.compose.runtime.Composable
import com.bumptech.glide.core.GlideCore
import io.ktor.client.HttpClient
import okio.FileSystem

/** Platform context required to initialize platform-default [GlideCore] pipelines. */
interface GiphyPlatformContext

/** Remembers a platform-appropriate [GiphyPlatformContext] in Compose. */
@Composable expect fun rememberGiphyPlatformContext(): GiphyPlatformContext

/** Creates a live platform-native Ktor [HttpClient]. */
expect fun createPlatformHttpClient(): HttpClient

/**
 * Creates a [GlideCore] instance configured with platform defaults (`withAndroidDefaults` or
 * `withJvmDefaults`), `:glide-ktor`'s `installKtor`, `:glide-compose-resources`'s
 * `installComposeResources`, and [GiphyGlideModule].
 */
expect fun createGiphyGlideCore(
    platformContext: GiphyPlatformContext,
    httpClient: HttpClient,
    closeClientOnShutdown: Boolean = false,
): GlideCore

internal expect fun platformFileSystem(): FileSystem
