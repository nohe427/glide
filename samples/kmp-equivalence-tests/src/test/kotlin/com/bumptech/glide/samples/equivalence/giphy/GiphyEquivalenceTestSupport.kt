@file:OptIn(ExperimentalTestApi::class)

package com.bumptech.glide.samples.equivalence.giphy

import android.content.Context
import android.view.View.MeasureSpec
import android.widget.ImageView
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.fragment.app.FragmentActivity
import com.bumptech.glide.compose.GlideRequestManager
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.samples.equivalence.EquivalenceGlide
import com.bumptech.glide.samples.equivalence.HttpFixtureResponse
import com.bumptech.glide.samples.kmpgiphy.data.GiphyApi
import com.bumptech.glide.samples.kmpgiphy.data.GiphyGifBytes
import com.bumptech.glide.samples.kmpgiphy.data.GiphyGlideModule as KmpGiphyGlideModule
import com.bumptech.glide.samples.kmpgiphy.data.GiphyRequestTracker
import java.util.concurrent.TimeUnit
import kotlin.test.assertTrue
import org.robolectric.Robolectric

internal const val DEFAULT_WAIT_TIMEOUT_MS = 10_000L
private const val LOOPER_STEP_SLEEP_MS = 5L
private const val MANUAL_CLOCK_MAX_POLLS = 500
private const val MANUAL_CLOCK_POLL_MS = 10L

internal class KmpGiphyTestHarness(
    val kmpCore: GlideCore,
    val requestManager: GlideRequestManager,
    val tracker: GiphyRequestTracker,
) {
    suspend fun close() {
        kmpCore.clearDiskCache()
        kmpCore.shutdown()
    }
}

internal fun createKmpGiphyHarness(
    context: Context,
    routes: Map<String, HttpFixtureResponse> = buildCatalogRoutes(),
): KmpGiphyTestHarness {
    val tracker = GiphyRequestTracker()
    val kmpClient =
        EquivalenceGlide.createKmpHttpClient(routes) { url ->
            tracker.record(url, succeeded = url in routes)
        }
    val kmpCore =
        EquivalenceGlide.createKmpGlideCore(context, kmpClient) { builder ->
            builder.registerModule(KmpGiphyGlideModule)
        }
    return KmpGiphyTestHarness(
        kmpCore = kmpCore,
        requestManager = GlideRequestManager(kmpCore),
        tracker = tracker,
    )
}

internal fun buildCatalogRoutes(): Map<String, HttpFixtureResponse> {
    val routes = LinkedHashMap<String, HttpFixtureResponse>()
    for (item in GiphyApi.defaultTrendingCatalog()) {
        for (image in
            listOf(item.images.original, item.images.fixedWidth, item.images.fixedHeight)) {
            val path = image.url.removePrefix(GiphyGifBytes.OFFLINE_HOST)
            val payload = GiphyGifBytes.payloadForUrlPath(path)
            if (payload != null) {
                routes[image.url] = HttpFixtureResponse(payload.first, payload.second)
            }
        }
    }
    return routes
}

internal fun createAttachedImageView(viewSizePx: Int): Pair<FragmentActivity, ImageView> {
    val controller = Robolectric.buildActivity(FragmentActivity::class.java).create()
    val activity = controller.get()
    val imageView =
        ImageView(activity).apply {
            measure(
                MeasureSpec.makeMeasureSpec(viewSizePx, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(viewSizePx, MeasureSpec.EXACTLY),
            )
            layout(0, 0, viewSizePx, viewSizePx)
        }
    activity.setContentView(imageView)
    controller.start().resume().visible()
    EquivalenceGlide.drainMainLooper()
    return activity to imageView
}

internal fun awaitWallCondition(
    timeoutMillis: Long = DEFAULT_WAIT_TIMEOUT_MS,
    failureMessage: String,
    condition: () -> Boolean,
) {
    val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
    while (System.nanoTime() < deadlineNanos) {
        EquivalenceGlide.drainMainLooper()
        if (condition()) {
            return
        }
        Thread.sleep(LOOPER_STEP_SLEEP_MS)
    }
    EquivalenceGlide.drainMainLooper()
    assertTrue(condition(), failureMessage)
}

internal fun ComposeUiTest.awaitComposeCondition(condition: () -> Boolean) {
    var attempts = 0
    while (!condition() && attempts < MANUAL_CLOCK_MAX_POLLS) {
        mainClock.advanceTimeByFrame()
        waitForIdle()
        Thread.sleep(MANUAL_CLOCK_POLL_MS)
        attempts++
    }
    assertTrue(condition(), "Timed out waiting for Compose manual-clock condition")
}
