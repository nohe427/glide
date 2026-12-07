package com.bumptech.glide.benchmark.macro

import android.content.Intent
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Condition
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2

/**
 * Shared launch and UiAutomator lookup helpers for `:samples:kmp-gallery:androidApp` benchmarks.
 */
internal object KmpGalleryBenchmarkSupport {
    const val TARGET_PACKAGE_NAME = "com.bumptech.glide.samples.kmpgallery"
    private const val TARGET_ACTIVITY_NAME =
        "com.bumptech.glide.samples.kmpgallery.android.MainActivity"
    private const val EXTRA_BENCHMARK_FIXTURE_MODE = "BENCHMARK_FIXTURE_MODE"
    const val GRID_RES_ID = "kmp_gallery_grid"
    private const val PRIMARY_ITEM_RES_ID = "kmp_gallery_item_png-0"
    private const val FIXTURE_ITEM_TITLE_PREFIX = "PNG Sample"
    private const val COMPOSE_RESOURCE_LOADED_PREFIX = "Compose Res: Loaded"

    /**
     * Launches `:samples:kmp-gallery:androidApp` `MainActivity`; `KmpGalleryApp` uses its
     * deterministic offline `MockEngine` + `SampleFixtures` pipeline by default.
     */
    fun createLaunchIntent(): Intent =
        Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setClassName(TARGET_PACKAGE_NAME, TARGET_ACTIVITY_NAME)
            .putExtra(EXTRA_BENCHMARK_FIXTURE_MODE, true)

    fun waitForGrid(device: UiDevice, timeoutMs: Long): UiObject2? =
        device.wait(
            Condition<UiDevice, UiObject2?> { targetDevice -> findGrid(targetDevice) },
            timeoutMs,
        )

    fun findGrid(device: UiDevice): UiObject2? =
        device.findObject(By.res(GRID_RES_ID))
            ?: device.findObject(By.pkg(TARGET_PACKAGE_NAME).scrollable(true))

    fun waitForRenderedFixtures(device: UiDevice, timeoutMs: Long): Boolean =
        device.wait(
            Condition<UiDevice, Boolean> { targetDevice ->
                val hasGridItem =
                    targetDevice.hasObject(By.res(PRIMARY_ITEM_RES_ID)) ||
                        targetDevice.hasObject(
                            By.pkg(TARGET_PACKAGE_NAME).descStartsWith(FIXTURE_ITEM_TITLE_PREFIX)
                        ) ||
                        targetDevice.hasObject(
                            By.pkg(TARGET_PACKAGE_NAME).textStartsWith(FIXTURE_ITEM_TITLE_PREFIX)
                        )
                val hasLoadedResource =
                    targetDevice.hasObject(
                        By.pkg(TARGET_PACKAGE_NAME).textStartsWith(COMPOSE_RESOURCE_LOADED_PREFIX)
                    )
                hasGridItem && hasLoadedResource
            },
            timeoutMs,
        ) == true
}
