@file:OptIn(ExperimentalTestApi::class)

package com.bumptech.glide.samples.equivalence.giphy

import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import android.view.View.MeasureSpec
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.bumptech.glide.Glide
import com.bumptech.glide.GlideBuilder
import com.bumptech.glide.compose.GlideRequestManager
import com.bumptech.glide.compose.GlideRequestStateKey
import com.bumptech.glide.compose.RequestState
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.samples.equivalence.EquivalenceGlide
import com.bumptech.glide.samples.equivalence.HttpFixtureResponse
import com.bumptech.glide.samples.giphy.Api
import com.bumptech.glide.samples.giphy.GiphyModelLoader as LegacyGiphyModelLoader
import com.bumptech.glide.samples.kmpgiphy.KmpGiphyTestTags
import com.bumptech.glide.samples.kmpgiphy.data.GiphyApi
import com.bumptech.glide.samples.kmpgiphy.data.GiphyGifBytes
import com.bumptech.glide.samples.kmpgiphy.data.GiphyGlideModule as KmpGiphyGlideModule
import com.bumptech.glide.samples.kmpgiphy.data.GiphyRequestTracker
import com.bumptech.glide.samples.kmpgiphy.data.GiphyResult
import com.google.gson.Gson
import io.ktor.client.HttpClient
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.isSuccess
import java.io.InputStream
import java.util.concurrent.TimeUnit
import kotlin.test.assertTrue
import org.robolectric.Robolectric
import org.robolectric.Shadows

internal const val DEFAULT_WAIT_TIMEOUT_MS = 10_000L
private const val LOOPER_STEP_SLEEP_MS = 5L
private const val MANUAL_CLOCK_MAX_POLLS = 500
private const val MANUAL_CLOCK_POLL_MS = 10L
private const val DEFAULT_ANIM_MAX_STEPS = 25
private const val ANIM_STEP_SLEEP_MS = 5L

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
    onResponseStatus: ((String, HttpStatusCode) -> Unit)? = null,
): KmpGiphyTestHarness {
    val tracker = GiphyRequestTracker()
    val kmpClient =
        EquivalenceGlide.createKmpHttpClient(routes) { url ->
            val match = routes[url] ?: routes[Url(url).encodedPath]
            val status = match?.status ?: HttpStatusCode.NotFound
            onResponseStatus?.invoke(url, status)
            tracker.record(url, succeeded = status.isSuccess())
        }
    return createKmpGiphyHarness(context = context, httpClient = kmpClient, tracker = tracker)
}

internal fun createKmpGiphyHarness(
    context: Context,
    httpClient: HttpClient,
    tracker: GiphyRequestTracker = GiphyRequestTracker(),
): KmpGiphyTestHarness {
    val kmpCore =
        EquivalenceGlide.createKmpGlideCore(context, httpClient) { builder ->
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
            } else if (
                item.id == GiphyApi.HTTP_ERROR_GIF_ID ||
                    path.contains(GiphyApi.HTTP_ERROR_GIF_ID, ignoreCase = true)
            ) {
                routes[image.url] =
                    HttpFixtureResponse(
                        bytes = "Simulated offline HTTP 500 error for $path".encodeToByteArray(),
                        contentType = "text/plain",
                        status = HttpStatusCode.InternalServerError,
                    )
            }
        }
    }
    return routes
}

internal fun createAttachedImageView(viewSizePx: Int): Pair<FragmentActivity, ImageView> {
    val controller = Robolectric.buildActivity(FragmentActivity::class.java).create()
    val activity = controller.get()
    val container = FrameLayout(activity)
    val imageView = ImageView(activity)
    container.addView(imageView, FrameLayout.LayoutParams(viewSizePx, viewSizePx))
    activity.setContentView(container)
    controller.start().resume().visible()
    container.measure(
        MeasureSpec.makeMeasureSpec(viewSizePx, MeasureSpec.EXACTLY),
        MeasureSpec.makeMeasureSpec(viewSizePx, MeasureSpec.EXACTLY),
    )
    container.layout(0, 0, viewSizePx, viewSizePx)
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

internal fun createLegacyGiphyGlide(
    context: Context,
    configure: (GlideBuilder) -> Unit = {},
): Glide =
    EquivalenceGlide.initLegacyGlide(context, configure).apply {
        registry.append(
            Api.GifResult::class.java,
            InputStream::class.java,
            LegacyGiphyModelLoader.Factory(),
        )
    }

internal fun toLegacyGifResult(item: GiphyResult): Api.GifResult {
    val json =
        """
        {
          "id": "${item.id}",
          "images": {
            "original": {
              "url": "${item.images.original.url}",
              "width": ${item.images.original.width},
              "height": ${item.images.original.height}
            },
            "fixed_width": {
              "url": "${item.images.fixedWidth.url}",
              "width": ${item.images.fixedWidth.width},
              "height": ${item.images.fixedWidth.height}
            },
            "fixed_height": {
              "url": "${item.images.fixedHeight.url}",
              "width": ${item.images.fixedHeight.width},
              "height": ${item.images.fixedHeight.height}
            }
          }
        }
        """
            .trimIndent()
    return Gson().fromJson(json, Api.GifResult::class.java)
}

internal suspend fun ComposeUiTest.awaitKmpFeedLoadedAndClearCaches(
    harness: KmpGiphyTestHarness,
    itemId: String,
) {
    val feedImageTag = KmpGiphyTestTags.feedItemImage(itemId)
    awaitComposeCondition {
        val state =
            onAllNodesWithTag(feedImageTag, useUnmergedTree = true)
                .fetchSemanticsNodes()
                .firstOrNull()
                ?.config
                ?.getOrNull(GlideRequestStateKey)
                ?.value
        harness.tracker.totalRequests > 0 && state is RequestState.Success
    }
    harness.kmpCore.clearDiskCache()
    harness.kmpCore.clearMemory()
    harness.tracker.reset()
}

internal fun advanceLegacyAnimation(
    frameDelayMs: Long,
    maxSteps: Int = DEFAULT_ANIM_MAX_STEPS,
    condition: () -> Boolean,
) {
    val mainShadow = Shadows.shadowOf(Looper.getMainLooper())
    repeat(maxSteps) {
        EquivalenceGlide.drainMainLooper()
        if (condition()) {
            return
        }
        mainShadow.idleFor(frameDelayMs, TimeUnit.MILLISECONDS)
        Thread.sleep(ANIM_STEP_SLEEP_MS)
    }
    EquivalenceGlide.drainMainLooper()
    assertTrue(condition(), "Timed out advancing legacy GifDrawable animation")
}

internal fun pumpLegacyLooperSteps(steps: Int, stepMs: Long) {
    val mainShadow = Shadows.shadowOf(Looper.getMainLooper())
    repeat(steps) {
        mainShadow.idleFor(stepMs, TimeUnit.MILLISECONDS)
        EquivalenceGlide.drainMainLooper()
    }
}

internal class RobolectricLifecycleDriver : LifecycleOwner {
    private val registry =
        LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.STARTED }

    override val lifecycle: Lifecycle
        get() = registry

    fun stop() {
        registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
    }

    fun start() {
        registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
    }

    @Composable
    fun Provide(content: @Composable () -> Unit) {
        val baseContext = LocalContext.current
        val wrapper =
            remember(baseContext, this) {
                object :
                    ContextWrapper(baseContext),
                    LifecycleOwner by this@RobolectricLifecycleDriver {}
            }
        CompositionLocalProvider(
            LocalLifecycleOwner provides this,
            LocalContext provides wrapper,
            content = content,
        )
    }
}
