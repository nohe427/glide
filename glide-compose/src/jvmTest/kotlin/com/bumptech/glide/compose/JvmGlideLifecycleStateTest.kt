package com.bumptech.glide.compose

import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.awt.LocalAwtWindow
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import java.awt.Frame
import java.awt.Window
import java.awt.event.ComponentEvent
import java.awt.event.ComponentListener
import java.awt.event.WindowEvent
import java.awt.event.WindowFocusListener
import java.awt.event.WindowListener
import java.awt.event.WindowStateListener
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.runTest

class JvmGlideLifecycleStateTest {
    @Test
    fun headlessFallbackHandlesNullAwtWindowAndNullWindowInfoSafely() {
        if (isJvmHeadless()) {
            assertNull(resolveActiveAwtWindowIfHeadlessSafe())
        }

        val observer = JvmGlideLifecycleObserver(windowInfo = null, awtWindow = null)
        assertTrue(observer.state.isStarted)
        assertTrue(observer.state.isClearScopeStarted)
        assertTrue(observer.state.isAnimationStarted)

        observer.onRemembered()
        assertTrue(observer.state.isStarted)
        assertTrue(observer.state.isClearScopeStarted)
        assertTrue(observer.state.isAnimationStarted)

        observer.onForgotten()
        assertFalse(observer.state.isStarted)
        assertFalse(observer.state.isClearScopeStarted)
        assertFalse(observer.state.isAnimationStarted)

        observer.onRemembered()
        assertTrue(observer.state.isStarted)

        observer.onAbandoned()
        assertFalse(observer.state.isStarted)
        assertFalse(observer.state.isClearScopeStarted)
        assertFalse(observer.state.isAnimationStarted)
    }

    @Test
    fun rememberGlideLifecycleStateObservesWindowFocusChangesAndCleansUpOnDispose() {
        val windowInfo = FakeWindowInfo(initialFocused = true)
        var capturedState: GlideLifecycleState? = null
        val mounted = mountComposition {
            CompositionLocalProvider(LocalWindowInfo provides windowInfo) {
                capturedState = rememberGlideLifecycleState()
            }
        }
        val state = assertNotNull(capturedState)
        try {
            assertEquals(GlideLifecycleStatus.STARTED, state.status)
            assertTrue(state.isStarted)
            assertTrue(state.isStartedFlow.value)
            assertTrue(state.isClearScopeStarted)
            assertTrue(state.isAnimationStarted)

            Snapshot.withMutableSnapshot { windowInfo.focused = false }
            assertFalse(state.isStarted)
            assertFalse(state.isStartedFlow.value)
            assertFalse(state.isClearScopeStarted)
            assertFalse(state.isAnimationStarted)

            Snapshot.withMutableSnapshot { windowInfo.focused = true }
            assertTrue(state.isStarted)
            assertTrue(state.isStartedFlow.value)
            assertTrue(state.isClearScopeStarted)
            assertTrue(state.isAnimationStarted)
        } finally {
            mounted.dispose()
        }

        // After disposal, observer must be detached and state must remain STOPPED.
        assertFalse(state.isStarted)
        assertFalse(state.isClearScopeStarted)
        assertFalse(state.isAnimationStarted)

        Snapshot.withMutableSnapshot { windowInfo.focused = false }
        Snapshot.withMutableSnapshot { windowInfo.focused = true }
        assertFalse(state.isStarted)
        assertFalse(state.isClearScopeStarted)
        assertFalse(state.isAnimationStarted)
    }

    @Test
    fun rememberGlideLifecycleStateUnfocusedInitialWindowAndAbandonedCleanup() {
        val unfocusedWindow = FakeWindowInfo(initialFocused = false)
        var initialUnfocusedState: GlideLifecycleState? = null
        val mounted = mountComposition {
            CompositionLocalProvider(LocalWindowInfo provides unfocusedWindow) {
                initialUnfocusedState = rememberGlideLifecycleState()
            }
        }
        try {
            val state = assertNotNull(initialUnfocusedState)
            assertFalse(state.isStarted)
            assertFalse(state.isClearScopeStarted)
            assertFalse(state.isAnimationStarted)

            Snapshot.withMutableSnapshot { unfocusedWindow.focused = true }
            assertTrue(state.isStarted)
        } finally {
            mounted.dispose()
        }

        val abandonedWindow = FakeWindowInfo(initialFocused = true)
        var abandonedState: GlideLifecycleState? = null
        assertFailsWith<IllegalStateException> {
            mountComposition {
                CompositionLocalProvider(LocalWindowInfo provides abandonedWindow) {
                    abandonedState = rememberGlideLifecycleState()
                    error("Simulated abandon")
                }
            }
        }
        val stopped = assertNotNull(abandonedState)
        assertFalse(stopped.isStarted)
        assertFalse(stopped.isClearScopeStarted)
        assertFalse(stopped.isAnimationStarted)

        Snapshot.withMutableSnapshot { abandonedWindow.focused = false }
        Snapshot.withMutableSnapshot { abandonedWindow.focused = true }
        assertFalse(stopped.isStarted)
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun rememberGlideLifecycleStateBindsToLocalAwtWindowAndIgnoresUnrelatedWindows() {
        val hostedWindow = createTestAwtFrame(name = "hosted", showing = false, focused = false)
        val unrelatedWindow = createTestAwtFrame(name = "unrelated", showing = true, focused = true)
        val windowInfo = FakeWindowInfo(initialFocused = false)
        var capturedState: GlideLifecycleState? = null
        val mounted = mountComposition {
            CompositionLocalProvider(
                LocalWindowInfo provides windowInfo,
                LocalAwtWindow provides hostedWindow,
            ) {
                capturedState = rememberGlideLifecycleState()
            }
        }
        val state = assertNotNull(capturedState)
        try {
            assertFalse(state.isClearScopeStarted)
            assertFalse(state.isAnimationStarted)
            assertEquals(1, hostedWindow.controller.componentListenerCount)
            assertEquals(EXPECTED_LISTENER_COUNT, hostedWindow.controller.totalListenerCount)
            assertEquals(0, unrelatedWindow.controller.totalListenerCount)

            unrelatedWindow.controller.setShowingAndNotify(false)
            unrelatedWindow.controller.setIconifiedAndNotify(true)
            unrelatedWindow.controller.setClosedAndNotify()

            hostedWindow.controller.setShowingAndNotify(true)
            assertTrue(state.isClearScopeStarted)
            assertFalse(state.isAnimationStarted)

            hostedWindow.controller.setShowingAndNotify(false)
            assertFalse(state.isClearScopeStarted)
            assertFalse(state.isAnimationStarted)

            hostedWindow.controller.setShowingAndNotify(true)
            assertTrue(state.isClearScopeStarted)
            Snapshot.withMutableSnapshot { windowInfo.focused = true }
            assertTrue(state.isAnimationStarted)
        } finally {
            mounted.dispose()
        }

        assertFalse(state.isClearScopeStarted)
        assertFalse(state.isAnimationStarted)
        assertEquals(0, hostedWindow.controller.totalListenerCount)
    }

    @OptIn(ExperimentalComposeUiApi::class, ExperimentalCoroutinesApi::class)
    @Test
    fun rememberGlideLifecycleStateRebindsWhenLocalAwtWindowChanges() = runTest {
        val windowA = createTestAwtFrame(name = "windowA", showing = true, focused = true)
        val windowB = createTestAwtFrame(name = "windowB", showing = false, focused = false)
        val windowInfo = FakeWindowInfo(initialFocused = true)
        var activeWindow by mutableStateOf<Window?>(windowA)
        var capturedState: GlideLifecycleState? = null
        val mounted =
            mountRecomposableComposition(testScheduler) {
                CompositionLocalProvider(
                    LocalWindowInfo provides windowInfo,
                    LocalAwtWindow provides activeWindow,
                ) {
                    capturedState = rememberGlideLifecycleState()
                }
            }
        try {
            testScheduler.runCurrent()
            val stateA = assertNotNull(capturedState)
            assertTrue(stateA.isClearScopeStarted)
            assertEquals(EXPECTED_LISTENER_COUNT, windowA.controller.totalListenerCount)

            Snapshot.withMutableSnapshot { activeWindow = windowB }
            mounted.flush()
            val stateB = assertNotNull(capturedState)
            assertNotSame(stateA, stateB)
            assertFalse(stateA.isClearScopeStarted)
            assertEquals(0, windowA.controller.totalListenerCount)
            assertEquals(EXPECTED_LISTENER_COUNT, windowB.controller.totalListenerCount)
            assertFalse(stateB.isClearScopeStarted)

            windowA.controller.setShowingAndNotify(false)
            windowB.controller.setShowingAndNotify(true)
            assertTrue(stateB.isClearScopeStarted)

            Snapshot.withMutableSnapshot { activeWindow = null }
            mounted.flush()
            val stateNull = assertNotNull(capturedState)
            assertNotSame(stateB, stateNull)
            assertFalse(stateB.isClearScopeStarted)
            assertEquals(0, windowB.controller.totalListenerCount)
            Snapshot.withMutableSnapshot { windowInfo.focused = false }
            assertFalse(stateNull.isClearScopeStarted)

            Snapshot.withMutableSnapshot { activeWindow = windowA }
            mounted.flush()
            val stateReboundA = assertNotNull(capturedState)
            assertNotSame(stateNull, stateReboundA)
            assertEquals(EXPECTED_LISTENER_COUNT, windowA.controller.totalListenerCount)
            windowA.controller.setShowingAndNotify(true)
            assertTrue(stateReboundA.isClearScopeStarted)
        } finally {
            mounted.dispose()
        }
        assertEquals(0, windowA.controller.totalListenerCount)
        assertEquals(0, windowB.controller.totalListenerCount)
    }

    @Test
    fun jvmGlideLifecycleObserverComponentHideShowAndIconifyLifecycle() {
        val window = createTestAwtFrame(name = "observer", showing = true, focused = false)
        val observer = JvmGlideLifecycleObserver(windowInfo = null, awtWindow = window)
        assertTrue(observer.state.isClearScopeStarted)
        assertFalse(observer.state.isAnimationStarted)

        observer.onRemembered()
        assertEquals(EXPECTED_LISTENER_COUNT, window.controller.totalListenerCount)
        assertEquals(1, window.controller.componentListenerCount)

        window.controller.setShowingAndNotify(false)
        assertFalse(observer.state.isClearScopeStarted)
        assertFalse(observer.state.isAnimationStarted)

        window.controller.setShowingAndNotify(true)
        assertTrue(observer.state.isClearScopeStarted)
        assertFalse(observer.state.isAnimationStarted)

        window.controller.setFocusedAndNotify(true)
        assertTrue(observer.state.isAnimationStarted)

        window.controller.setClosedAndNotify()
        assertFalse(observer.state.isClearScopeStarted)
        window.controller.setShowingAndNotify(true)
        assertTrue(observer.state.isClearScopeStarted)

        window.controller.setIconifiedAndNotify(true)
        assertFalse(observer.state.isClearScopeStarted)
        window.controller.setShowingAndNotify(false)
        window.controller.setShowingAndNotify(true)
        assertFalse(observer.state.isClearScopeStarted)

        window.controller.setIconifiedAndNotify(false)
        assertTrue(observer.state.isClearScopeStarted)

        observer.onForgotten()
        assertEquals(0, window.controller.totalListenerCount)
        assertFalse(observer.state.isClearScopeStarted)
        window.controller.setShowingAndNotify(false)
        window.controller.setShowingAndNotify(true)
        assertFalse(observer.state.isClearScopeStarted)

        window.controller.setIconifiedAndNotify(true)
        observer.onRemembered()
        assertFalse(observer.state.isClearScopeStarted)
        window.controller.setIconifiedAndNotify(false)
        assertTrue(observer.state.isClearScopeStarted)

        observer.onAbandoned()
        assertEquals(0, window.controller.totalListenerCount)
        assertFalse(observer.state.isClearScopeStarted)
        assertFalse(observer.state.isAnimationStarted)
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun rememberGlideLifecycleStateAbandonedWithLocalAwtWindowDetachesAllListeners() {
        val window = createTestAwtFrame(name = "abandoned", showing = true, focused = true)
        val windowInfo = FakeWindowInfo(initialFocused = true)
        var capturedState: GlideLifecycleState? = null
        assertFailsWith<IllegalStateException> {
            mountComposition {
                CompositionLocalProvider(
                    LocalWindowInfo provides windowInfo,
                    LocalAwtWindow provides window,
                ) {
                    capturedState = rememberGlideLifecycleState()
                    error("Simulated abandon")
                }
            }
        }
        val state = assertNotNull(capturedState)
        assertFalse(state.isClearScopeStarted)
        assertFalse(state.isAnimationStarted)
        assertEquals(0, window.controller.totalListenerCount)
    }

    private fun mountRecomposableComposition(
        testScheduler: TestCoroutineScheduler,
        content: @Composable () -> Unit,
    ): RecomposableMountedComposition {
        val frameClock = BroadcastFrameClock()
        val scope =
            CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob() + frameClock)
        val recomposer = Recomposer(scope.coroutineContext)
        val composition = Composition(UnitApplier, recomposer)
        val recomposerJob = scope.launch { recomposer.runRecomposeAndApplyChanges() }
        var succeeded = false
        try {
            composition.setContent(content)
            succeeded = true
        } finally {
            if (!succeeded) {
                composition.dispose()
                recomposer.cancel()
                recomposerJob.cancel()
                scope.coroutineContext[Job]?.cancel()
            }
        }
        return RecomposableMountedComposition(
            composition = composition,
            recomposer = recomposer,
            recomposerJob = recomposerJob,
            scope = scope,
            frameClock = frameClock,
            testScheduler = testScheduler,
        )
    }

    private fun createTestAwtFrame(
        name: String,
        showing: Boolean,
        focused: Boolean,
        extendedState: Int = Frame.NORMAL,
    ): TestAwtFrame {
        val frame = allocateHeadlessSafe(TestAwtFrame::class.java)
        frame.controller.configure(
            name = name,
            showing = showing,
            focused = focused,
            extendedState = extendedState,
        )
        return frame
    }

    private class FakeWindowInfo(initialFocused: Boolean) : WindowInfo {
        var focused: Boolean by mutableStateOf(initialFocused)

        override val isWindowFocused: Boolean
            get() = focused
    }

    private fun mountComposition(content: @Composable () -> Unit): MountedComposition {
        val recomposer = Recomposer(Dispatchers.Unconfined)
        val composition = Composition(UnitApplier, recomposer)
        var succeeded = false
        try {
            composition.setContent(content)
            succeeded = true
        } finally {
            if (!succeeded) {
                composition.dispose()
                recomposer.cancel()
            }
        }
        return MountedComposition(composition, recomposer)
    }

    private class MountedComposition(
        private val composition: Composition,
        private val recomposer: Recomposer,
    ) {
        fun dispose() {
            composition.dispose()
            recomposer.cancel()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private class RecomposableMountedComposition(
        private val composition: Composition,
        private val recomposer: Recomposer,
        private val recomposerJob: Job,
        private val scope: CoroutineScope,
        private val frameClock: BroadcastFrameClock,
        private val testScheduler: TestCoroutineScheduler,
    ) {
        private var frameTimeNanos: Long = FRAME_STEP_NANOS

        fun flush() {
            testScheduler.runCurrent()
            frameClock.sendFrame(frameTimeNanos)
            frameTimeNanos += FRAME_STEP_NANOS
            testScheduler.runCurrent()
        }

        fun dispose() {
            composition.dispose()
            recomposer.cancel()
            recomposerJob.cancel()
            scope.coroutineContext[Job]?.cancel()
        }
    }

    private object UnitApplier : AbstractApplier<Unit>(Unit) {
        override fun onClear() = Unit

        override fun insertBottomUp(index: Int, instance: Unit) = Unit

        override fun insertTopDown(index: Int, instance: Unit) = Unit

        override fun move(from: Int, to: Int, count: Int) = Unit

        override fun remove(index: Int, count: Int) = Unit
    }

    private companion object {
        const val EXPECTED_LISTENER_COUNT = 4
        const val FRAME_STEP_NANOS = 16_000_000L
    }
}

@Suppress("TooManyFunctions")
private class TestAwtFrame private constructor() : Frame() {
    private var controllerStorage: TestAwtWindowController? = null

    val controller: TestAwtWindowController
        get() = controllerStorage ?: TestAwtWindowController(this).also { controllerStorage = it }

    override fun isShowing(): Boolean = controller.showing

    override fun isFocused(): Boolean = controller.focused

    override fun getExtendedState(): Int = controller.extendedState

    override fun addWindowListener(l: WindowListener?) {
        if (l != null) {
            controller.windowListeners.add(l)
        }
    }

    override fun removeWindowListener(l: WindowListener?) {
        controller.windowListeners.remove(l)
    }

    override fun addWindowFocusListener(l: WindowFocusListener?) {
        if (l != null) {
            controller.windowFocusListeners.add(l)
        }
    }

    override fun removeWindowFocusListener(l: WindowFocusListener?) {
        controller.windowFocusListeners.remove(l)
    }

    override fun addWindowStateListener(l: WindowStateListener?) {
        if (l != null) {
            controller.windowStateListeners.add(l)
        }
    }

    override fun removeWindowStateListener(l: WindowStateListener?) {
        controller.windowStateListeners.remove(l)
    }

    override fun addComponentListener(l: ComponentListener?) {
        if (l != null) {
            controller.componentListeners.add(l)
        }
    }

    override fun removeComponentListener(l: ComponentListener?) {
        controller.componentListeners.remove(l)
    }

    override fun toString(): String = "TestAwtFrame(${controller.name})"
}

private class TestAwtWindowController(private val window: Window) {
    var name: String = ""
    var showing: Boolean = false
    var focused: Boolean = false
    var extendedState: Int = Frame.NORMAL
    val windowListeners = mutableListOf<WindowListener>()
    val windowFocusListeners = mutableListOf<WindowFocusListener>()
    val windowStateListeners = mutableListOf<WindowStateListener>()
    val componentListeners = mutableListOf<ComponentListener>()

    val componentListenerCount: Int
        get() = componentListeners.size

    val totalListenerCount: Int
        get() =
            windowListeners.size +
                windowFocusListeners.size +
                windowStateListeners.size +
                componentListeners.size

    fun configure(name: String, showing: Boolean, focused: Boolean, extendedState: Int) {
        this.name = name
        this.showing = showing
        this.focused = focused
        this.extendedState = extendedState
    }

    fun setShowingAndNotify(visible: Boolean) {
        showing = visible
        val id = if (visible) ComponentEvent.COMPONENT_SHOWN else ComponentEvent.COMPONENT_HIDDEN
        val event = ComponentEvent(window, id)
        for (listener in componentListeners.toList()) {
            if (visible) {
                listener.componentShown(event)
            } else {
                listener.componentHidden(event)
            }
        }
    }

    fun setFocusedAndNotify(isFocused: Boolean) {
        focused = isFocused
        val id = if (isFocused) WindowEvent.WINDOW_GAINED_FOCUS else WindowEvent.WINDOW_LOST_FOCUS
        val event = WindowEvent(window, id)
        for (listener in windowFocusListeners.toList()) {
            if (isFocused) {
                listener.windowGainedFocus(event)
            } else {
                listener.windowLostFocus(event)
            }
        }
    }

    fun setIconifiedAndNotify(iconified: Boolean) {
        extendedState = if (iconified) Frame.ICONIFIED else Frame.NORMAL
        val id = if (iconified) WindowEvent.WINDOW_ICONIFIED else WindowEvent.WINDOW_DEICONIFIED
        val event = WindowEvent(window, id)
        for (listener in windowListeners.toList()) {
            if (iconified) {
                listener.windowIconified(event)
            } else {
                listener.windowDeiconified(event)
            }
        }
    }

    fun setClosedAndNotify() {
        showing = false
        val event = WindowEvent(window, WindowEvent.WINDOW_CLOSED)
        for (listener in windowListeners.toList()) {
            listener.windowClosed(event)
        }
    }
}

private val jvmUnsafe: Any by lazy {
    val unsafeClass = Class.forName("sun.misc.Unsafe")
    val field = unsafeClass.getDeclaredField("theUnsafe")
    field.isAccessible = true
    field.get(null)
}

@Suppress("UNCHECKED_CAST")
private fun <T> allocateHeadlessSafe(clazz: Class<T>): T {
    val method = jvmUnsafe.javaClass.getMethod("allocateInstance", Class::class.java)
    return method.invoke(jvmUnsafe, clazz) as T
}
