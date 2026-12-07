@file:OptIn(ExperimentalTestApi::class)

package com.bumptech.glide.compose.resources

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.withAndroidDefaults

internal actual fun installSyncTestEnvironment(): Any? = null

internal actual fun teardownSyncTestEnvironment(token: Any?) = Unit

internal actual suspend fun <T> withTestComposeResourcesEnvironment(block: suspend () -> T): T =
    block()

internal actual fun createPlatformTestGlideCore(
    customize: GlideCore.Builder.() -> Unit
): GlideCore {
    val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    return GlideCore.builder()
        .withAndroidDefaults(context)
        .installComposeResources(context)
        .apply(customize)
        .build()
}

internal actual suspend fun ComposeUiTest.awaitUiCondition(
    timeoutMillis: Long,
    condition: () -> Boolean,
) {
    waitUntil(timeoutMillis = timeoutMillis, condition = condition)
}
