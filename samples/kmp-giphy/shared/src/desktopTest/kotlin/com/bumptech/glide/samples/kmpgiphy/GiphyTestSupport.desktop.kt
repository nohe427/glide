@file:OptIn(ExperimentalTestApi::class)

package com.bumptech.glide.samples.kmpgiphy

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import com.bumptech.glide.compose.GlideLifecycleStatus

internal actual suspend fun ComposeUiTest.awaitGiphyUiCondition(
    timeoutMillis: Long,
    condition: () -> Boolean,
) {
    waitUntil(timeoutMillis = timeoutMillis, condition = condition)
}

@Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING")
internal actual class GiphyLifecycleTestDriver
actual constructor(initialStatus: GlideLifecycleStatus) {
    private var currentStatus: GlideLifecycleStatus = initialStatus
    private var windowFocused: Boolean by
        mutableStateOf(initialStatus == GlideLifecycleStatus.STARTED)
    private var tornDown: Boolean = false

    actual val status: GlideLifecycleStatus
        get() = currentStatus

    actual fun setStatus(status: GlideLifecycleStatus) {
        if (tornDown) {
            return
        }
        currentStatus = status
        Snapshot.withMutableSnapshot { windowFocused = status == GlideLifecycleStatus.STARTED }
    }

    actual fun start() {
        setStatus(GlideLifecycleStatus.STARTED)
    }

    actual fun stop() {
        setStatus(GlideLifecycleStatus.STOPPED)
    }

    @Composable
    actual fun ProvideLifecycle(content: @Composable () -> Unit) {
        val baseWindowInfo = LocalWindowInfo.current
        val driverWindowInfo =
            remember(baseWindowInfo, this) {
                DriverWindowInfo(delegate = baseWindowInfo, isFocused = { windowFocused })
            }
        CompositionLocalProvider(LocalWindowInfo provides driverWindowInfo, content = content)
    }

    actual fun tearDown() {
        tornDown = true
    }

    private class DriverWindowInfo(
        private val delegate: WindowInfo,
        private val isFocused: () -> Boolean,
    ) : WindowInfo by delegate {
        override val isWindowFocused: Boolean
            get() = isFocused()
    }
}
