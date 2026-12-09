package com.bumptech.glide.benchmark.macro

import android.content.Intent
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.MemoryUsageMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Cold startup Macrobenchmark for `:samples:gallery` measuring TTID via [StartupTimingMetric] and
 * peak RSS memory via [MemoryUsageMetric].
 */
@OptIn(ExperimentalMetricApi::class)
@RunWith(AndroidJUnit4::class)
class GalleryStartupBenchmark {
    @get:Rule val benchmarkRule = MacrobenchmarkRule()

    @Test
    fun startupCold() {
        benchmarkRule.measureRepeated(
            packageName = TARGET_PACKAGE_NAME,
            metrics = listOf(StartupTimingMetric(), MemoryUsageMetric(MemoryUsageMetric.Mode.Max)),
            compilationMode = CompilationMode.Partial(),
            iterations = ITERATIONS,
            startupMode = StartupMode.COLD,
        ) {
            pressHome()
            startActivityAndWait(createFixtureLaunchIntent())
            check(device.wait(Until.hasObject(By.res(GALLERY_LAZY_ROW_RES_ID)), WAIT_TIMEOUT_MS)) {
                "Timed out waiting for $GALLERY_LAZY_ROW_RES_ID"
            }
        }
    }

    private fun createFixtureLaunchIntent(): Intent =
        Intent(Intent.ACTION_MAIN)
            .setClassName(TARGET_PACKAGE_NAME, TARGET_ACTIVITY_NAME)
            .putExtra(EXTRA_BENCHMARK_FIXTURE_MODE, true)

    companion object {
        private const val TARGET_PACKAGE_NAME = "com.bumptech.glide.samples.gallery"
        private const val TARGET_ACTIVITY_NAME = "com.bumptech.glide.samples.gallery.MainActivity"
        private const val EXTRA_BENCHMARK_FIXTURE_MODE = "BENCHMARK_FIXTURE_MODE"
        private const val GALLERY_LAZY_ROW_RES_ID = "gallery_lazy_row"
        private const val ITERATIONS = 5
        private const val WAIT_TIMEOUT_MS = 5_000L
    }
}
