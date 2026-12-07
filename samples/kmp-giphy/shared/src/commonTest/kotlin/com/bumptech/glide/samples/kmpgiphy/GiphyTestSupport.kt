@file:OptIn(ExperimentalTestApi::class)

package com.bumptech.glide.samples.kmpgiphy

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import com.bumptech.glide.compose.GlideLifecycleStatus

internal expect suspend fun ComposeUiTest.awaitGiphyUiCondition(
    timeoutMillis: Long = 10_000L,
    condition: () -> Boolean,
)

/**
 * Platform-specific lifecycle driver bridging test `start()` / `stop()` transitions to the signal
 * observed by `rememberGlideLifecycleState()` on Desktop JVM and Android Robolectric.
 */
@Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING")
internal expect class GiphyLifecycleTestDriver(
    initialStatus: GlideLifecycleStatus = GlideLifecycleStatus.STARTED
) {
    val status: GlideLifecycleStatus

    fun setStatus(status: GlideLifecycleStatus)

    fun start()

    fun stop()

    @Composable fun ProvideLifecycle(content: @Composable () -> Unit)

    fun tearDown()
}
