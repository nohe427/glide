package com.bumptech.glide.benchmark.macro

import android.content.Intent
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until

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
    private const val COMPOSE_RESOURCE_STATUS_RES_ID = "kmp_gallery_compose_resource_status"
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
        device.wait(Until.findObject(By.res(GRID_RES_ID)), timeoutMs)

    fun waitForRenderedFixtures(device: UiDevice, timeoutMs: Long): Boolean =
        device.wait(Until.hasObject(By.res(PRIMARY_ITEM_RES_ID)), timeoutMs) == true &&
            device.wait(
                Until.hasObject(
                    By.res(COMPOSE_RESOURCE_STATUS_RES_ID)
                        .textStartsWith(COMPOSE_RESOURCE_LOADED_PREFIX)
                ),
                timeoutMs,
            ) == true
}
