@file:Suppress("MatchingDeclarationName")

package com.bumptech.glide.compose.test

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import com.bumptech.glide.compose.GlideLifecycleStatus
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.test.TestResult

internal actual fun assertGlideComposeTestFails(
    expectedMessage: String,
    runTestBlock: () -> TestResult,
    verifyAfterFailure: () -> Unit,
): TestResult {
    val thrown = assertFailsWith<IllegalStateException> { runTestBlock() }
    assertEquals(expectedMessage, thrown.message)
    verifyAfterFailure()
}

@Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING")
internal actual class PlatformLifecycleTestDriver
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
