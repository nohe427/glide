@file:OptIn(ExperimentalTestApi::class, ExperimentalGlideComposeApi::class)

package com.bumptech.glide.samples.equivalence.gallery

import android.content.Context
import android.graphics.drawable.ColorDrawable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.compose.GlideImage as KmpGlideImage
import com.bumptech.glide.compose.GlideRequestManager
import com.bumptech.glide.compose.placeholder as kmpPlaceholder
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage as LegacyGlideImage
import com.bumptech.glide.integration.compose.placeholder as legacyPlaceholder
import com.bumptech.glide.samples.equivalence.EquivalenceColors
import com.bumptech.glide.samples.equivalence.EquivalenceFixtures
import com.bumptech.glide.samples.equivalence.EquivalenceGlide
import com.bumptech.glide.samples.equivalence.HttpFixtureResponse
import io.ktor.http.HttpStatusCode
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Side-by-side Robolectric parity tests verifying `loading` and `failure` placeholder semantics
 * (both drawable/color painters and `@Composable` placeholders) across `:integration:compose` and
 * `:glide-compose`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GalleryPlaceholderParityTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @AfterTest
    fun tearDown() {
        EquivalenceGlide.tearDownLegacyGlide(context)
    }

    @Test
    fun painterPlaceholders_loadingWhileInFlightThenTargetAndFailureOnError_matchSideBySide() =
        runComposeUiTest {
            EquivalenceGlide.initLegacyGlide(context)
            val targetPng =
                EquivalenceFixtures.createSolidPngBytes(BOX_DP, BOX_DP, EquivalenceColors.GREEN)
            val gate = GatedTestServer(targetPng)
            val kmpCore = EquivalenceGlide.createKmpGlideCore(context, gate.kmpClient)
            val kmpManager = GlideRequestManager(kmpCore)
            val legacySuccess = AtomicInteger(0)
            val legacyFailed = AtomicInteger(0)
            var kmpSuccess by mutableStateOf(false)
            var kmpFailed by mutableStateOf(false)

            try {
                setContent {
                    PainterPlaceholderHost(
                        slowUrl = gate.server.url(gate.slowPath).toString(),
                        errorUrl = gate.server.url(gate.errorPath).toString(),
                        kmpManager = kmpManager,
                        legacySuccess = legacySuccess,
                        legacyFailed = legacyFailed,
                        onKmpSuccess = { kmpSuccess = true },
                        onKmpError = { kmpFailed = true },
                    )
                }
                waitUntil(timeoutMillis = GALLERY_WAIT_TIMEOUT_MS) {
                    EquivalenceGlide.drainMainLooper()
                    gate.legacyRequested.count == 0L &&
                        gate.kmpRequested &&
                        legacyFailed.get() == 1 &&
                        kmpFailed
                }
                waitForIdle()
                assertNodeSolidColor(TAG_LEGACY_SLOW, EquivalenceColors.CYAN, "legacy loading")
                assertNodeSolidColor(TAG_KMP_SLOW, EquivalenceColors.CYAN, "kmp loading")
                assertNodeSolidColor(TAG_LEGACY_ERR, EquivalenceColors.MAGENTA, "legacy failure")
                assertNodeSolidColor(TAG_KMP_ERR, EquivalenceColors.MAGENTA, "kmp failure")

                gate.release()
                waitUntil(timeoutMillis = GALLERY_WAIT_TIMEOUT_MS) {
                    EquivalenceGlide.drainMainLooper()
                    legacySuccess.get() == 1 && kmpSuccess
                }
                waitForIdle()
                assertNodeSolidColor(TAG_LEGACY_SLOW, EquivalenceColors.GREEN, "legacy loaded")
                assertNodeSolidColor(TAG_KMP_SLOW, EquivalenceColors.GREEN, "kmp loaded")
            } finally {
                gate.close()
                kmpCore.shutdownAndClearDiskCache()
            }
        }

    @Test
    fun composablePlaceholders_loadingAndFailure_matchSideBySide() = runComposeUiTest {
        EquivalenceGlide.initLegacyGlide(context)
        val targetPng =
            EquivalenceFixtures.createSolidPngBytes(BOX_DP, BOX_DP, EquivalenceColors.BLUE)
        val gate = GatedTestServer(targetPng)
        val kmpCore = EquivalenceGlide.createKmpGlideCore(context, gate.kmpClient)
        val kmpManager = GlideRequestManager(kmpCore)
        val legacySuccess = AtomicInteger(0)
        val legacyFailed = AtomicInteger(0)
        var kmpSuccess by mutableStateOf(false)
        var kmpFailed by mutableStateOf(false)

        try {
            setContent {
                ComposablePlaceholderHost(
                    slowUrl = gate.server.url(gate.slowPath).toString(),
                    errorUrl = gate.server.url(gate.errorPath).toString(),
                    kmpManager = kmpManager,
                    legacySuccess = legacySuccess,
                    legacyFailed = legacyFailed,
                    onKmpSuccess = { kmpSuccess = true },
                    onKmpError = { kmpFailed = true },
                )
            }
            waitUntil(timeoutMillis = GALLERY_WAIT_TIMEOUT_MS) {
                EquivalenceGlide.drainMainLooper()
                legacyFailed.get() == 1 && kmpFailed
            }
            waitForIdle()
            onNodeWithTag(TAG_COMP_LOADING_LEGACY).assertIsDisplayed()
            onNodeWithTag(TAG_COMP_LOADING_KMP).assertIsDisplayed()
            onNodeWithTag(TAG_COMP_ERROR_LEGACY).assertIsDisplayed()
            onNodeWithTag(TAG_COMP_ERROR_KMP).assertIsDisplayed()

            gate.release()
            waitUntil(timeoutMillis = GALLERY_WAIT_TIMEOUT_MS) {
                EquivalenceGlide.drainMainLooper()
                legacySuccess.get() == 1 && kmpSuccess
            }
            waitForIdle()
            onNodeWithTag(TAG_COMP_LOADING_LEGACY).assertDoesNotExist()
            onNodeWithTag(TAG_COMP_LOADING_KMP).assertDoesNotExist()
            assertNodeSolidColor(TAG_LEGACY_SLOW, EquivalenceColors.BLUE, "legacy comp loaded")
            assertNodeSolidColor(TAG_KMP_SLOW, EquivalenceColors.BLUE, "kmp comp loaded")
        } finally {
            gate.close()
            kmpCore.shutdownAndClearDiskCache()
        }
    }

    @Test
    fun loadingOnlyWithoutFailure_retainsPainterPlaceholderOnFailureAcrossBoth() =
        runComposeUiTest {
            EquivalenceGlide.initLegacyGlide(context)
            val server = startRouteMockServer(emptyMap())
            val kmpClient =
                EquivalenceGlide.createKmpHttpClient(
                    routes =
                        mapOf(
                            PATH_ERROR to
                                HttpFixtureResponse(
                                    ByteArray(0),
                                    "text/plain",
                                    HttpStatusCode.InternalServerError,
                                )
                        )
                )
            val kmpCore = EquivalenceGlide.createKmpGlideCore(context, kmpClient)
            val kmpManager = GlideRequestManager(kmpCore)
            val errorUrl = server.url(PATH_ERROR).toString()
            val legacyFailed = AtomicInteger(0)
            var kmpFailed by mutableStateOf(false)

            try {
                setContent {
                    LoadingOnlyFallbackHost(
                        errorUrl = errorUrl,
                        kmpManager = kmpManager,
                        legacyFailed = legacyFailed,
                        onKmpError = { kmpFailed = true },
                    )
                }
                waitUntil(timeoutMillis = GALLERY_WAIT_TIMEOUT_MS) {
                    EquivalenceGlide.drainMainLooper()
                    legacyFailed.get() == 1 && kmpFailed
                }
                waitForIdle()
                assertNodeSolidColor(
                    TAG_LEGACY_ERR,
                    EquivalenceColors.YELLOW,
                    "legacy painter fallback",
                )
                assertNodeSolidColor(TAG_KMP_ERR, EquivalenceColors.YELLOW, "kmp painter fallback")
            } finally {
                server.shutdown()
                kmpCore.shutdownAndClearDiskCache()
            }
        }

    @Composable
    private fun LoadingOnlyFallbackHost(
        errorUrl: String,
        kmpManager: GlideRequestManager,
        legacyFailed: AtomicInteger,
        onKmpError: () -> Unit,
    ) {
        CompositionLocalProvider(LocalDensity provides Density(GALLERY_DENSITY_ONE)) {
            Column {
                LegacyGlideImage(
                    model = errorUrl,
                    contentDescription = "legacy loading fallback",
                    loading = legacyPlaceholder(ColorDrawable(EquivalenceColors.YELLOW)),
                    modifier = Modifier.size(BOX_DP.dp).testTag(TAG_LEGACY_ERR),
                ) { builder ->
                    builder.addListener(legacyOutcomeListener(failureCount = legacyFailed))
                }
                KmpGlideImage(
                    model = errorUrl,
                    contentDescription = "kmp loading fallback",
                    loading = kmpPlaceholder(Color.Yellow),
                    modifier = Modifier.size(BOX_DP.dp).testTag(TAG_KMP_ERR),
                    requestManager = kmpManager,
                    onError = { onKmpError() },
                )
            }
        }
    }

    @Composable
    @Suppress("LongParameterList")
    private fun PainterPlaceholderHost(
        slowUrl: String,
        errorUrl: String,
        kmpManager: GlideRequestManager,
        legacySuccess: AtomicInteger,
        legacyFailed: AtomicInteger,
        onKmpSuccess: () -> Unit,
        onKmpError: () -> Unit,
    ) {
        CompositionLocalProvider(LocalDensity provides Density(GALLERY_DENSITY_ONE)) {
            Column {
                LegacyGlideImage(
                    model = slowUrl,
                    contentDescription = "legacy slow",
                    loading = legacyPlaceholder(ColorDrawable(EquivalenceColors.CYAN)),
                    failure = legacyPlaceholder(ColorDrawable(EquivalenceColors.MAGENTA)),
                    modifier = Modifier.size(BOX_DP.dp).testTag(TAG_LEGACY_SLOW),
                ) {
                    it.addListener(legacyOutcomeListener(legacySuccess, legacyFailed))
                }
                KmpGlideImage(
                    model = slowUrl,
                    contentDescription = "kmp slow",
                    loading = kmpPlaceholder(Color.Cyan),
                    failure = kmpPlaceholder(Color.Magenta),
                    modifier = Modifier.size(BOX_DP.dp).testTag(TAG_KMP_SLOW),
                    requestManager = kmpManager,
                    onSuccess = { onKmpSuccess() },
                )
                LegacyGlideImage(
                    model = errorUrl,
                    contentDescription = "legacy err",
                    loading = legacyPlaceholder(ColorDrawable(EquivalenceColors.CYAN)),
                    failure = legacyPlaceholder(ColorDrawable(EquivalenceColors.MAGENTA)),
                    modifier = Modifier.size(BOX_DP.dp).testTag(TAG_LEGACY_ERR),
                ) {
                    it.addListener(legacyOutcomeListener(legacySuccess, legacyFailed))
                }
                KmpGlideImage(
                    model = errorUrl,
                    contentDescription = "kmp err",
                    loading = kmpPlaceholder(Color.Cyan),
                    failure = kmpPlaceholder(Color.Magenta),
                    modifier = Modifier.size(BOX_DP.dp).testTag(TAG_KMP_ERR),
                    requestManager = kmpManager,
                    onError = { onKmpError() },
                )
            }
        }
    }

    @Composable
    @Suppress("LongParameterList")
    private fun ComposablePlaceholderHost(
        slowUrl: String,
        errorUrl: String,
        kmpManager: GlideRequestManager,
        legacySuccess: AtomicInteger,
        legacyFailed: AtomicInteger,
        onKmpSuccess: () -> Unit,
        onKmpError: () -> Unit,
    ) {
        CompositionLocalProvider(LocalDensity provides Density(GALLERY_DENSITY_ONE)) {
            Column {
                LegacyGlideImage(
                    model = slowUrl,
                    contentDescription = "legacy slow comp",
                    loading =
                        legacyPlaceholder {
                            TaggedBox(TAG_COMP_LOADING_LEGACY, Color.Yellow, "Load")
                        },
                    modifier = Modifier.size(BOX_DP.dp).testTag(TAG_LEGACY_SLOW),
                ) {
                    it.addListener(legacyOutcomeListener(legacySuccess, legacyFailed))
                }
                KmpGlideImage(
                    model = slowUrl,
                    contentDescription = "kmp slow comp",
                    loading =
                        kmpPlaceholder { TaggedBox(TAG_COMP_LOADING_KMP, Color.Yellow, "Load") },
                    modifier = Modifier.size(BOX_DP.dp).testTag(TAG_KMP_SLOW),
                    requestManager = kmpManager,
                    onSuccess = { onKmpSuccess() },
                )
                LegacyGlideImage(
                    model = errorUrl,
                    contentDescription = "legacy err comp",
                    failure =
                        legacyPlaceholder { TaggedBox(TAG_COMP_ERROR_LEGACY, Color.Red, "Err") },
                    modifier = Modifier.size(BOX_DP.dp).testTag(TAG_LEGACY_ERR),
                ) {
                    it.addListener(legacyOutcomeListener(legacySuccess, legacyFailed))
                }
                KmpGlideImage(
                    model = errorUrl,
                    contentDescription = "kmp err comp",
                    failure = kmpPlaceholder { TaggedBox(TAG_COMP_ERROR_KMP, Color.Red, "Err") },
                    modifier = Modifier.size(BOX_DP.dp).testTag(TAG_KMP_ERR),
                    requestManager = kmpManager,
                    onError = { onKmpError() },
                )
            }
        }
    }

    @Composable
    private fun TaggedBox(tag: String, color: Color, text: String) {
        Box(modifier = Modifier.fillMaxSize().background(color).testTag(tag)) { BasicText(text) }
    }

    private companion object {
        private const val BOX_DP = 32
        private const val PATH_ERROR = "/error.png"
        private const val TAG_LEGACY_SLOW = "legacy_slow"
        private const val TAG_KMP_SLOW = "kmp_slow"
        private const val TAG_LEGACY_ERR = "legacy_err"
        private const val TAG_KMP_ERR = "kmp_err"
        private const val TAG_COMP_LOADING_LEGACY = "comp_loading_legacy"
        private const val TAG_COMP_LOADING_KMP = "comp_loading_kmp"
        private const val TAG_COMP_ERROR_LEGACY = "comp_error_legacy"
        private const val TAG_COMP_ERROR_KMP = "comp_error_kmp"
    }
}
