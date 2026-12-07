@file:OptIn(ExperimentalTestApi::class)

package com.bumptech.glide.compose.resources

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import com.bumptech.glide.core.GlideCore

internal expect fun installSyncTestEnvironment(): Any?

internal expect fun teardownSyncTestEnvironment(token: Any?)

internal expect suspend fun <T> withTestComposeResourcesEnvironment(block: suspend () -> T): T

internal expect fun createPlatformTestGlideCore(
    customize: GlideCore.Builder.() -> Unit = {}
): GlideCore

internal expect suspend fun ComposeUiTest.awaitUiCondition(
    timeoutMillis: Long = 10_000L,
    condition: () -> Boolean,
)
