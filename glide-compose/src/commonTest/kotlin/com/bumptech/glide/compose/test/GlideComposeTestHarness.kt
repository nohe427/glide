@file:OptIn(ExperimentalTestApi::class)
@file:Suppress("TooManyFunctions")

package com.bumptech.glide.compose.test

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.LayoutDirection
import com.bumptech.glide.compose.GlideLifecycleState
import com.bumptech.glide.compose.GlideLifecycleStatus
import com.bumptech.glide.compose.LocalGlideRequestManager
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.yield

/**
 * Platform-specific lifecycle driver bridging [GlideComposeTestScope.setLifecycleStatus] to the
 * underlying signal observed by `rememberGlideLifecycleState()` on each target.
 */
@Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING")
internal expect class PlatformLifecycleTestDriver(
    initialStatus: GlideLifecycleStatus = GlideLifecycleStatus.STARTED
) {
    val status: GlideLifecycleStatus

    fun setStatus(status: GlideLifecycleStatus)

    @Composable fun ProvideLifecycle(content: @Composable () -> Unit)

    fun tearDown()
}

internal expect fun assertGlideComposeTestFails(
    expectedMessage: String,
    runTestBlock: () -> TestResult,
    verifyAfterFailure: () -> Unit,
): TestResult

/**
 * Runs a cross-platform Compose UI test for `:glide-compose` with [fakeRequestManager] wired via
 * `LocalGlideRequestManager`, deterministic lifecycle driving, and guaranteed cleanup in `finally`
 * even when assertions fail or exceptions are thrown.
 */
fun runGlideComposeTest(
    autoAdvanceClock: Boolean = true,
    fakeRequestManager: FakeGlideRequestManager = FakeGlideRequestManager(),
    block: suspend GlideComposeTestScope.() -> Unit,
): TestResult = runComposeUiTest {
    mainClock.autoAdvance = autoAdvanceClock
    val lifecycleDriver = PlatformLifecycleTestDriver(GlideLifecycleStatus.STARTED)
    val scope =
        GlideComposeTestScope(
            uiTest = this,
            fakeRequestManager = fakeRequestManager,
            lifecycleDriver = lifecycleDriver,
        )
    try {
        scope.block()
    } finally {
        try {
            fakeRequestManager.tearDown()
        } finally {
            lifecycleDriver.tearDown()
        }
    }
}

/**
 * Test scope extending [ComposeUiTest] with controlled Glide request scheduling, deterministic
 * lifecycle state transitions, and manual-clock-friendly request idle helpers.
 */
class GlideComposeTestScope
internal constructor(
    private val uiTest: ComposeUiTest,
    val fakeRequestManager: FakeGlideRequestManager,
    private val lifecycleDriver: PlatformLifecycleTestDriver,
) : ComposeUiTest by uiTest {
    /** Lifecycle state reflecting the status configured via [setLifecycleStatus]. */
    val lifecycleState: GlideLifecycleState = GlideLifecycleState(lifecycleDriver.status)

    /**
     * Transitions the platform lifecycle observed by `rememberGlideLifecycleState()` (and
     * [lifecycleState]) to [status].
     */
    fun setLifecycleStatus(status: GlideLifecycleStatus) {
        lifecycleState.setStatus(status)
        lifecycleDriver.setStatus(status)
    }

    /** Transitions the test lifecycle to [GlideLifecycleStatus.STARTED]. */
    fun startLifecycle() {
        setLifecycleStatus(GlideLifecycleStatus.STARTED)
    }

    /** Transitions the test lifecycle to [GlideLifecycleStatus.STOPPED]. */
    fun stopLifecycle() {
        setLifecycleStatus(GlideLifecycleStatus.STOPPED)
    }

    /**
     * Mounts [composable] with `LocalGlideRequestManager` bound to
     * [FakeGlideRequestManager.requestManager] and the platform lifecycle driver active.
     */
    override fun setContent(composable: @Composable () -> Unit) {
        setContentWithLocals(composable = composable)
    }

    /**
     * Mounts [composable] with `LocalGlideRequestManager`, the platform lifecycle driver, optional
     * [LocalInspectionMode] ([inspectionMode]), and optional [LocalLayoutDirection]
     * ([layoutDirection]).
     */
    fun setContentWithLocals(
        inspectionMode: Boolean = false,
        layoutDirection: LayoutDirection? = null,
        composable: @Composable () -> Unit,
    ) {
        uiTest.setContent {
            val resolvedDirection = layoutDirection ?: LocalLayoutDirection.current
            CompositionLocalProvider(
                LocalGlideRequestManager provides fakeRequestManager.requestManager,
                LocalInspectionMode provides inspectionMode,
                LocalLayoutDirection provides resolvedDirection,
            ) {
                lifecycleDriver.ProvideLifecycle(composable)
            }
        }
    }

    /**
     * Convenience wrapper around [setContentWithLocals] passing [contentDescription] (defaulting to
     * [Constants.DEFAULT_DESCRIPTION]) into [composable].
     */
    fun setContentWithDescription(
        contentDescription: String? = Constants.DEFAULT_DESCRIPTION,
        inspectionMode: Boolean = false,
        layoutDirection: LayoutDirection? = null,
        composable: @Composable (contentDescription: String?) -> Unit,
    ) {
        setContentWithLocals(inspectionMode = inspectionMode, layoutDirection = layoutDirection) {
            composable(contentDescription)
        }
    }

    /**
     * Deterministically drains pending Glide request manager tasks, Compose UI frames, and
     * coroutine continuations up to [maxFrames], working cleanly both when `autoAdvanceClock` is
     * `true` and when `autoAdvanceClock` is `false`.
     */
    suspend fun advanceUntilRequestIdle(maxFrames: Int = DEFAULT_MAX_IDLE_FRAMES) {
        require(maxFrames > 0) { "maxFrames must be positive, got $maxFrames" }
        var settled = false
        var step = 0
        if (uiTest.mainClock.autoAdvance) {
            while (!settled && step < maxFrames) {
                fakeRequestManager.awaitIdle()
                uiTest.awaitIdle()
                yield()
                settled = step >= MIN_AUTO_ADVANCE_PASSES && !uiTest.hasPendingWork()
                step++
            }
        } else {
            while (!settled && step < maxFrames) {
                fakeRequestManager.awaitIdle()
                uiTest.mainClock.advanceTimeByFrame()
                uiTest.awaitIdle()
                yield()
                settled = step >= MIN_MANUAL_CLOCK_FRAMES && !uiTest.hasPendingWork()
                step++
            }
        }
        if (!settled) {
            fakeRequestManager.awaitIdle()
            uiTest.awaitIdle()
        }
    }

    /**
     * Non-suspending counterpart to [advanceUntilRequestIdle] that synchronously pumps [uiTest]
     * frames and clock ticks up to [maxFrames].
     */
    fun advanceUntilRequestIdleSync(maxFrames: Int = DEFAULT_MAX_IDLE_FRAMES) {
        require(maxFrames > 0) { "maxFrames must be positive, got $maxFrames" }
        var settled = false
        var step = 0
        if (uiTest.mainClock.autoAdvance) {
            while (!settled && step < maxFrames) {
                uiTest.waitForIdle()
                settled = step >= MIN_AUTO_ADVANCE_PASSES && !uiTest.hasPendingWork()
                step++
            }
        } else {
            while (!settled && step < maxFrames) {
                uiTest.mainClock.advanceTimeByFrame()
                uiTest.waitForIdle()
                settled = step >= MIN_MANUAL_CLOCK_FRAMES && !uiTest.hasPendingWork()
                step++
            }
        }
        if (!settled) {
            uiTest.waitForIdle()
        }
    }

    companion object {
        const val DEFAULT_MAX_IDLE_FRAMES: Int = 8
        private const val MIN_AUTO_ADVANCE_PASSES = 1
        private const val MIN_MANUAL_CLOCK_FRAMES = 2
    }
}
