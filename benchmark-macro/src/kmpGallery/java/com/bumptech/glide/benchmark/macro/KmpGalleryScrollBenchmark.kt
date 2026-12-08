package com.bumptech.glide.benchmark.macro

import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.MemoryUsageMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.Direction
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Scroll jank and memory Macrobenchmark for `:samples:kmp-gallery:androidApp` (`benchmark`
 * buildType) in deterministic offline fixture mode, measuring [FrameTimingMetric] and peak RSS via
 * [MemoryUsageMetric] while deterministically flinging the `kmp_gallery_grid` vertical grid.
 */
@OptIn(ExperimentalMetricApi::class)
@RunWith(AndroidJUnit4::class)
class KmpGalleryScrollBenchmark {
    @get:Rule val benchmarkRule = MacrobenchmarkRule()

    @Test
    fun scrollKmpGalleryGrid() {
        benchmarkRule.measureRepeated(
            packageName = KmpGalleryBenchmarkSupport.TARGET_PACKAGE_NAME,
            metrics = listOf(FrameTimingMetric(), MemoryUsageMetric(MemoryUsageMetric.Mode.Max)),
            compilationMode = CompilationMode.Partial(),
            iterations = ITERATIONS,
            startupMode = StartupMode.WARM,
            setupBlock = {
                pressHome()
                startActivityAndWait(KmpGalleryBenchmarkSupport.createLaunchIntent())
                checkNotNull(KmpGalleryBenchmarkSupport.waitForGrid(device, WAIT_TIMEOUT_MS)) {
                    "Timed out waiting for ${KmpGalleryBenchmarkSupport.GRID_RES_ID}"
                }
                check(KmpGalleryBenchmarkSupport.waitForRenderedFixtures(device, WAIT_TIMEOUT_MS)) {
                    "Timed out waiting for rendered fixture items in " +
                        KmpGalleryBenchmarkSupport.GRID_RES_ID
                }
            },
        ) {
            val grid =
                checkNotNull(KmpGalleryBenchmarkSupport.waitForGrid(device, WAIT_TIMEOUT_MS)) {
                    "Could not find scrollable container ${KmpGalleryBenchmarkSupport.GRID_RES_ID}"
                }
            val margin =
                minOf(device.displayWidth, grid.visibleBounds.height()) / GESTURE_MARGIN_DIVISOR
            grid.setGestureMargin(margin)

            repeat(FLING_CYCLES) {
                grid.fling(Direction.DOWN)
                device.waitForIdle()
                grid.fling(Direction.UP)
                device.waitForIdle()
            }
        }
    }

    companion object {
        private const val ITERATIONS = 5
        private const val FLING_CYCLES = 3
        private const val GESTURE_MARGIN_DIVISOR = 5
        private const val WAIT_TIMEOUT_MS = 5_000L
    }
}
