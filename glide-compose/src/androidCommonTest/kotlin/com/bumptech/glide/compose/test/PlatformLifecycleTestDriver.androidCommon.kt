@file:Suppress("MatchingDeclarationName")

package com.bumptech.glide.compose.test

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.testing.TestLifecycleOwner
import com.bumptech.glide.compose.GlideLifecycleStatus
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.Dispatchers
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
    private var tornDown: Boolean = false
    private val lifecycleOwner =
        TestLifecycleOwner(
            initialState = initialStatus.toLifecycleState(),
            coroutineDispatcher = Dispatchers.Unconfined,
        )

    actual val status: GlideLifecycleStatus
        get() = currentStatus

    actual fun setStatus(status: GlideLifecycleStatus) {
        if (tornDown) {
            return
        }
        currentStatus = status
        val targetEvent =
            when (status) {
                GlideLifecycleStatus.STARTED ->
                    if (!lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                        Lifecycle.Event.ON_START
                    } else {
                        null
                    }
                GlideLifecycleStatus.STOPPED ->
                    if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                        Lifecycle.Event.ON_STOP
                    } else {
                        null
                    }
            }
        if (targetEvent != null) {
            lifecycleOwner.handleLifecycleEvent(targetEvent)
        }
    }

    @Composable
    actual fun ProvideLifecycle(content: @Composable () -> Unit) {
        val baseContext = LocalContext.current
        val lifecycleContext =
            remember(baseContext, lifecycleOwner) {
                LifecycleContextWrapper(base = baseContext, owner = lifecycleOwner)
            }
        CompositionLocalProvider(
            LocalLifecycleOwner provides lifecycleOwner,
            LocalContext provides lifecycleContext,
            content = content,
        )
    }

    actual fun tearDown() {
        tornDown = true
    }

    private class LifecycleContextWrapper(base: Context, private val owner: LifecycleOwner) :
        ContextWrapper(base), LifecycleOwner by owner

    private companion object {
        private fun GlideLifecycleStatus.toLifecycleState(): Lifecycle.State =
            when (this) {
                GlideLifecycleStatus.STARTED -> Lifecycle.State.STARTED
                GlideLifecycleStatus.STOPPED -> Lifecycle.State.CREATED
            }
    }
}
