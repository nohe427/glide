package com.bumptech.glide.benchmark.macro

import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.MemoryUsageMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Cold startup Macrobenchmark for `:samples:kmp-gallery:androidApp` (`benchmark` buildType) in
 * deterministic offline fixture mode, measuring TTID via [StartupTimingMetric] and peak RSS memory
 * via [MemoryUsageMetric].
 */
@OptIn(ExperimentalMetricApi::class)
@RunWith(AndroidJUnit4::class)
class KmpGalleryStartupBenchmark {
    @get:Rule val benchmarkRule = MacrobenchmarkRule()

    @Test
    fun startupCold() {
        benchmarkRule.measureRepeated(
            packageName = KmpGalleryBenchmarkSupport.TARGET_PACKAGE_NAME,
            metrics = listOf(StartupTimingMetric(), MemoryUsageMetric(MemoryUsageMetric.Mode.Max)),
            compilationMode = CompilationMode.Partial(),
            iterations = ITERATIONS,
            startupMode = StartupMode.COLD,
        ) {
            pressHome()
            startActivityAndWait(KmpGalleryBenchmarkSupport.createLaunchIntent())
            checkNotNull(KmpGalleryBenchmarkSupport.waitForGrid(device, WAIT_TIMEOUT_MS)) {
                "Timed out waiting for ${KmpGalleryBenchmarkSupport.GRID_RES_ID}"
            }
        }
    }

    companion object {
        private const val ITERATIONS = 5
        private const val WAIT_TIMEOUT_MS = 5_000L
    }
}
