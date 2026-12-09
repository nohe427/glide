@file:OptIn(ExperimentalTestApi::class)

package com.bumptech.glide.samples.kmpgiphy

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import com.bumptech.glide.compose.AnimatedImagePainter
import com.bumptech.glide.samples.kmpgiphy.data.DesktopGiphyPlatformContext
import com.bumptech.glide.samples.kmpgiphy.data.GiphyApi
import com.bumptech.glide.samples.kmpgiphy.data.GiphyPlatformContext
import java.nio.file.Files
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import okio.Path.Companion.toOkioPath

/** Executes [KmpGiphyFullscreenUiTest] on Desktop JVM (headless Skiko). */
class DesktopKmpGiphyFullscreenUiTest : KmpGiphyFullscreenUiTest() {
    override fun createPlatformContext(): GiphyPlatformContext {
        val tempDir = Files.createTempDirectory("kmp-giphy-desktop-fullscreen-test-").toFile()
        return DesktopGiphyPlatformContext(cacheDirectory = tempDir.toOkioPath())
    }

    override fun cleanupPlatformContext(context: GiphyPlatformContext) {
        (context as? DesktopGiphyPlatformContext)?.cacheDirectory?.toFile()?.deleteRecursively()
    }

    @Test
    fun fullscreenUsesSingleAnimatedPipelineWithoutDelegateOrCrossFade() = runComposeUiTest {
        mainClock.autoAdvance = false
        val context = createPlatformContext()
        val harness =
            createGiphyTestHarness(
                createContext = { context },
                cleanupContext = ::cleanupPlatformContext,
            )
        val lifecycleDriver = GiphyLifecycleTestDriver()
        val item = firstValidGiphyItem(GiphyApi.defaultTrendingCatalog())
        var observedPainter: AnimatedImagePainter? = null
        try {
            setFullscreenContent(
                harness = harness,
                item = item,
                clearOnStopEnabled = false,
                lifecycleDriver = lifecycleDriver,
            ) {
                observedPainter = it
            }

            awaitManualClockReady {
                observedPainter?.isAnimationRunning == true &&
                    nodesWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_SUCCESS).isNotEmpty()
            }
            lifecycleDriver.stop()
            awaitManualClockReady { observedPainter?.isAnimationRunning == false }
            lifecycleDriver.start()
            awaitManualClockReady { observedPainter?.isAnimationRunning == true }
            mainClock.advanceTimeBy(STEP_ADVANCE_MS)
            waitForIdle()
            assertTrue(assertNotNull(observedPainter).currentFrameIndex > 0)

            val jcmdPath = Paths.get(System.getProperty("java.home"), "bin", "jcmd").toFile()
            if (jcmdPath.canExecute()) {
                System.gc()
                Thread.sleep(GC_SETTLE_MS)
                val counts = captureClassInstanceCounts(jcmdPath.absolutePath)
                assertEquals(0, counts[CLASS_GLIDE_PAINTER])
                assertEquals(0, counts[CLASS_CROSSFADE_PAINTER])
                assertEquals(0, counts[CLASS_MANAGED_ANIMATED_PAINTER])
                assertEquals(1, counts[CLASS_CORE_GIF_FRAME_SOURCE])
                assertEquals(1, counts[CLASS_ANIMATED_IMAGE_PAINTER])
            }
        } finally {
            lifecycleDriver.tearDown()
            harness.shutdown()
        }
    }

    private fun captureClassInstanceCounts(jcmdExecutable: String): Map<String, Int> {
        val pid = ProcessHandle.current().pid().toString()
        val proc =
            ProcessBuilder(jcmdExecutable, pid, "GC.class_histogram")
                .redirectErrorStream(true)
                .start()
        val output = proc.inputStream.bufferedReader().readText()
        proc.waitFor()
        val targets =
            listOf(
                CLASS_GLIDE_PAINTER,
                CLASS_CROSSFADE_PAINTER,
                CLASS_MANAGED_ANIMATED_PAINTER,
                CLASS_CORE_GIF_FRAME_SOURCE,
                CLASS_ANIMATED_IMAGE_PAINTER,
            )
        val counts = targets.associateWith { 0 }.toMutableMap()
        for (line in output.lineSequence()) {
            val trimmed = line.trim()
            for (target in targets) {
                if (trimmed.endsWith(" $target") || trimmed.endsWith("\t$target")) {
                    val parts = trimmed.split(WHITESPACE_REGEX)
                    if (parts.size >= MIN_HISTOGRAM_COLUMNS) {
                        counts[target] = parts[1].toIntOrNull() ?: 0
                    }
                }
            }
        }
        return counts
    }

    private companion object {
        private const val STEP_ADVANCE_MS = 160L
        private const val GC_SETTLE_MS = 50L
        private const val MIN_HISTOGRAM_COLUMNS = 4
        private val WHITESPACE_REGEX = Regex("\\s+")
        private const val CLASS_GLIDE_PAINTER = "com.bumptech.glide.compose.GlidePainter"
        private const val CLASS_CROSSFADE_PAINTER = "com.bumptech.glide.compose.CrossFadePainter"
        private const val CLASS_MANAGED_ANIMATED_PAINTER =
            "com.bumptech.glide.compose.ManagedAnimatedImagePainter"
        private const val CLASS_CORE_GIF_FRAME_SOURCE =
            "com.bumptech.glide.compose.CoreGifFrameSource"
        private const val CLASS_ANIMATED_IMAGE_PAINTER =
            "com.bumptech.glide.compose.AnimatedImagePainter"
    }
}

/** Executes [KmpGiphyFullscreenFallbackUiTest] on Desktop JVM (headless Skiko). */
class DesktopKmpGiphyFullscreenFallbackUiTest : KmpGiphyFullscreenFallbackUiTest() {
    override fun createPlatformContext(): GiphyPlatformContext {
        val tempDir = Files.createTempDirectory("kmp-giphy-desktop-fallback-test-").toFile()
        return DesktopGiphyPlatformContext(cacheDirectory = tempDir.toOkioPath())
    }

    override fun cleanupPlatformContext(context: GiphyPlatformContext) {
        (context as? DesktopGiphyPlatformContext)?.cacheDirectory?.toFile()?.deleteRecursively()
    }
}
