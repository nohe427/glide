@file:OptIn(ExperimentalTestApi::class)

package com.bumptech.glide.samples.kmpgiphy

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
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
    private var tornDown: Boolean = false
    private val lifecycleOwner = RegistryLifecycleOwner(initialStatus)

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

    actual fun start() {
        setStatus(GlideLifecycleStatus.STARTED)
    }

    actual fun stop() {
        setStatus(GlideLifecycleStatus.STOPPED)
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

    private class RegistryLifecycleOwner(initialStatus: GlideLifecycleStatus) : LifecycleOwner {
        private val registry = LifecycleRegistry.createUnsafe(this)

        override val lifecycle: Lifecycle
            get() = registry

        init {
            registry.currentState =
                if (initialStatus == GlideLifecycleStatus.STARTED) {
                    Lifecycle.State.STARTED
                } else {
                    Lifecycle.State.CREATED
                }
        }

        fun handleLifecycleEvent(event: Lifecycle.Event) {
            registry.handleLifecycleEvent(event)
        }
    }

    private class LifecycleContextWrapper(base: Context, private val owner: LifecycleOwner) :
        ContextWrapper(base), LifecycleOwner by owner
}
