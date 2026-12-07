@file:OptIn(ExperimentalTestApi::class)

package com.bumptech.glide.samples.equivalence.gallery

import android.graphics.drawable.Drawable
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import com.bumptech.glide.samples.equivalence.EquivalencePixels
import com.bumptech.glide.samples.equivalence.EquivalencePixels.toPixelBuffer
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer

internal const val HTTP_OK = 200
internal const val HTTP_ERROR = 500
internal const val HTTP_NOT_FOUND = 404
internal const val GALLERY_DENSITY_ONE = 1f
internal const val GALLERY_WAIT_TIMEOUT_MS = 10_000L
internal const val GALLERY_PIXEL_TOLERANCE = 6
private const val GATE_WAIT_SEC = 10L
private const val NORM_CENTER = 0.5f

internal class GatedTestServer(
    targetPng: ByteArray,
    val slowPath: String = "/slow.png",
    val errorPath: String = "/error.png",
) {
    val legacyGate = CountDownLatch(1)
    val legacyRequested = CountDownLatch(1)
    val kmpGate = CompletableDeferred<Unit>()
    var kmpRequested = false
        private set

    val server: MockWebServer =
        MockWebServer().apply {
            setDispatcher(
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse =
                        when (request.path) {
                            slowPath -> {
                                legacyRequested.countDown()
                                legacyGate.await(GATE_WAIT_SEC, TimeUnit.SECONDS)
                                pngResponse(targetPng)
                            }
                            errorPath -> MockResponse().setResponseCode(HTTP_ERROR)
                            else -> MockResponse().setResponseCode(HTTP_NOT_FOUND)
                        }
                }
            )
            start()
        }

    val kmpClient: HttpClient =
        HttpClient(
            MockEngine { request ->
                when (request.url.encodedPath) {
                    slowPath -> {
                        kmpRequested = true
                        kmpGate.await()
                        respond(
                            content = targetPng,
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, "image/png"),
                        )
                    }
                    else ->
                        respond(
                            content = "error",
                            status = HttpStatusCode.InternalServerError,
                            headers = headersOf(HttpHeaders.ContentType, "text/plain"),
                        )
                }
            }
        )

    fun release() {
        legacyGate.countDown()
        kmpGate.complete(Unit)
    }

    fun close() {
        release()
        server.shutdown()
    }
}

internal fun GlideCore.shutdownAndClearDiskCache() {
    runBlocking { clearDiskCache() }
    shutdown()
}

internal fun startRouteMockServer(
    routes: Map<String, Pair<ByteArray, String>>,
    onRequestPath: ((String) -> Unit)? = null,
): MockWebServer =
    MockWebServer().apply {
        setDispatcher(
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    request.path?.let { onRequestPath?.invoke(it) }
                    val match =
                        routes[request.path]
                            ?: return MockResponse().setResponseCode(HTTP_NOT_FOUND)
                    return MockResponse()
                        .setResponseCode(HTTP_OK)
                        .addHeader("Content-Type", match.second)
                        .setBody(Buffer().write(match.first))
                }
            }
        )
        start()
    }

internal fun pngResponse(bytes: ByteArray): MockResponse =
    MockResponse()
        .setResponseCode(HTTP_OK)
        .addHeader("Content-Type", "image/png")
        .setBody(Buffer().write(bytes))

internal fun ComposeUiTest.assertNodeSolidColor(
    tag: String,
    expectedArgb: Int,
    label: String,
    tolerance: Int = GALLERY_PIXEL_TOLERANCE,
) {
    val buffer = onNodeWithTag(tag).captureToImage().toPixelBuffer()
    EquivalencePixels.assertColorNear(
        expectedArgb = expectedArgb,
        actualArgb = EquivalencePixels.sampleNormalized(buffer, NORM_CENTER, NORM_CENTER),
        tolerance = tolerance,
        label = label,
    )
}

internal fun legacyOutcomeListener(
    successCount: AtomicInteger? = null,
    failureCount: AtomicInteger? = null,
    onReady: (() -> Unit)? = null,
): RequestListener<Drawable> =
    object : RequestListener<Drawable> {
        override fun onLoadFailed(
            e: GlideException?,
            model: Any?,
            target: Target<Drawable>,
            isFirstResource: Boolean,
        ): Boolean {
            failureCount?.incrementAndGet()
            return false
        }

        override fun onResourceReady(
            resource: Drawable,
            model: Any,
            target: Target<Drawable>,
            dataSource: DataSource,
            isFirstResource: Boolean,
        ): Boolean {
            successCount?.incrementAndGet()
            onReady?.invoke()
            return false
        }
    }
