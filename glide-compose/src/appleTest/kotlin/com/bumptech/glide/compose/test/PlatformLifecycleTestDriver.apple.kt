@file:Suppress("MatchingDeclarationName")

package com.bumptech.glide.compose.test

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import com.bumptech.glide.compose.GlideLifecycleStatus
import com.bumptech.glide.compose.platformLifecycleNotificationSpecs
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.test.TestResult
import platform.Foundation.NSNotificationCenter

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
    private var tornDown: Boolean = false
    private val specs = platformLifecycleNotificationSpecs()

    actual val status: GlideLifecycleStatus
        get() = currentStatus

    actual fun setStatus(status: GlideLifecycleStatus) {
        if (tornDown) {
            return
        }
        currentStatus = status
        postStatusNotification(status)
    }

    @Composable
    actual fun ProvideLifecycle(content: @Composable () -> Unit) {
        val syncState = remember { InitialSyncState() }
        content()
        SideEffect {
            if (!syncState.synced) {
                syncState.synced = true
                if (!tornDown && currentStatus == GlideLifecycleStatus.STOPPED) {
                    postStatusNotification(GlideLifecycleStatus.STOPPED)
                }
            }
        }
    }

    actual fun tearDown() {
        tornDown = true
    }

    private fun postStatusNotification(status: GlideLifecycleStatus) {
        val notificationName =
            when (status) {
                GlideLifecycleStatus.STARTED -> specs.startNotifications.first()
                GlideLifecycleStatus.STOPPED -> specs.stopNotifications.first()
            }
        NSNotificationCenter.defaultCenter.postNotificationName(notificationName, `object` = null)
    }

    private class InitialSyncState(var synced: Boolean = false)
}
