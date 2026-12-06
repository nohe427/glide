package com.bumptech.glide.benchmark.macro

import android.content.Intent
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.MemoryUsageMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Scroll jank and memory Macrobenchmark for `:samples:gallery` measuring [FrameTimingMetric] and
 * peak RSS via [MemoryUsageMetric] while deterministically flinging the `gallery_lazy_row` list.
 */
@OptIn(ExperimentalMetricApi::class)
@RunWith(AndroidJUnit4::class)
class GalleryScrollBenchmark {
    @get:Rule val benchmarkRule = MacrobenchmarkRule()

    @Test
    fun scrollGalleryLazyRow() {
        benchmarkRule.measureRepeated(
            packageName = TARGET_PACKAGE_NAME,
            metrics =
                listOf(
                    FrameTimingMetric(),
                    MemoryUsageMetric(MemoryUsageMetric.Mode.Max),
                ),
            compilationMode = CompilationMode.Partial(),
            iterations = ITERATIONS,
            startupMode = StartupMode.WARM,
            setupBlock = {
                pressHome()
                startActivityAndWait(createFixtureLaunchIntent())
                check(
                    device.wait(Until.hasObject(By.res(GALLERY_LAZY_ROW_RES_ID)), WAIT_TIMEOUT_MS)
                ) {
                    "Timed out waiting for $GALLERY_LAZY_ROW_RES_ID"
                }
                check(
                    device.wait(
                        Until.hasObject(By.descStartsWith(FIXTURE_CONTENT_DESC_PREFIX)),
                        WAIT_TIMEOUT_MS,
                    )
                ) {
                    "Timed out waiting for rendered fixture items in $GALLERY_LAZY_ROW_RES_ID"
                }
            },
        ) {
            val lazyRow =
                checkNotNull(
                    device.wait(Until.findObject(By.res(GALLERY_LAZY_ROW_RES_ID)), WAIT_TIMEOUT_MS)
                ) {
                    "Could not find scrollable container $GALLERY_LAZY_ROW_RES_ID"
                }
            lazyRow.setGestureMargin(device.displayWidth / GESTURE_MARGIN_DIVISOR)

            repeat(FLING_CYCLES) {
                lazyRow.fling(Direction.RIGHT)
                device.waitForIdle()
            }
            repeat(FLING_CYCLES) {
                lazyRow.fling(Direction.LEFT)
                device.waitForIdle()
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
        private const val FIXTURE_CONTENT_DESC_PREFIX = "fixture_"
        private const val ITERATIONS = 5
        private const val FLING_CYCLES = 3
        private const val GESTURE_MARGIN_DIVISOR = 5
        private const val WAIT_TIMEOUT_MS = 5_000L
    }
}
