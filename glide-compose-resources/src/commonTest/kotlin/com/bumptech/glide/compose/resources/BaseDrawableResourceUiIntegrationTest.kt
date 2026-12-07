@file:OptIn(ExperimentalTestApi::class)

package com.bumptech.glide.compose.resources

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.bumptech.glide.compose.GlideImage
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.engine.CoreGlideException
import com.bumptech.glide.core.request.CoreRequestListener
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.core.request.target.CoreTarget
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

abstract class BaseDrawableResourceUiIntegrationTest {
    private var syncEnvToken: Any? = null

    @BeforeTest
    fun setUpSyncTestEnvironment() {
        syncEnvToken = installSyncTestEnvironment()
    }

    @AfterTest
    fun tearDownSyncTestEnvironment() {
        teardownSyncTestEnvironment(syncEnvToken)
        syncEnvToken = null
    }

    @Test
    fun glideImageRendersRememberedDirectUriAndReadBytesModels() = runComposeUiTest {
        withTestComposeResourcesEnvironment {
            val stateLock = ReentrantLock()
            var completedLoads = 0
            val core = createPlatformTestGlideCore()
            core.clearDiskCache()
            core.clearMemory()
            val config =
                createListenerConfig(
                    onReady = { _ -> stateLock.withLocalLock { completedLoads += 1 } }
                )
            try {
                val readBytesPayload = TestRes.readBytes("drawable/test_raster.png")
                val resourceUri = TestRes.getUri("drawable/test_raster.png")
                setContent {
                    ProvideGlideResourcesRequestManager(glideCore = core, defaultConfig = config) {
                        GlideImage(
                            model = rememberDrawableResourceModel(TestRes.drawable.test_raster),
                            contentDescription = "remembered",
                            modifier = Modifier.size(IMAGE_SIZE_DP.dp).testTag("remembered"),
                            loading = placeholder(TestRes.drawable.test_raster),
                        )
                        GlideImage(
                            model = TestRes.drawable.test_raster,
                            contentDescription = "direct",
                            modifier = Modifier.size(IMAGE_SIZE_DP.dp).testTag("direct"),
                            loading = placeholder(TestRes.drawable.test_raster),
                        )
                        GlideImage(
                            model = readBytesPayload,
                            contentDescription = "bytes",
                            modifier = Modifier.size(IMAGE_SIZE_DP.dp).testTag("bytes"),
                        )
                        GlideImage(
                            model = resourceUri,
                            contentDescription = "uri",
                            modifier = Modifier.size(IMAGE_SIZE_DP.dp).testTag("uri"),
                        )
                    }
                }
                awaitUiCondition(timeoutMillis = UI_TIMEOUT_MS) {
                    stateLock.withLocalLock { completedLoads >= EXPECTED_FOUR_LOADS }
                }
                listOf("remembered", "direct", "bytes", "uri").forEach { tag ->
                    onNodeWithTag(tag).assertIsDisplayed()
                }
            } finally {
                core.clearDiskCache()
                core.shutdown()
            }
        }
    }

    @Test
    fun localInspectionModeRendersRasterAndVectorPlaceholdersWithoutInitializingGlideCore() =
        runComposeUiTest {
            withTestComposeResourcesEnvironment {
                var factoryCalls = 0
                val neverInitCore: () -> GlideCore = {
                    factoryCalls += 1
                    error("GlideCore must not be initialized during LocalInspectionMode preview")
                }
                setContent {
                    CompositionLocalProvider(LocalInspectionMode provides true) {
                        ProvideGlideResourcesRequestManager(glideCoreFactory = neverInitCore) {
                            GlideImage(
                                model = TestRes.drawable.test_raster,
                                contentDescription = "preview-raster",
                                modifier =
                                    Modifier.size(IMAGE_SIZE_DP.dp).testTag("preview_raster"),
                                loading = placeholder(TestRes.drawable.test_raster),
                            )
                            GlideImage(
                                model = TestRes.drawable.test_vector,
                                contentDescription = "preview-vector",
                                modifier =
                                    Modifier.size(IMAGE_SIZE_DP.dp).testTag("preview_vector"),
                                loading = placeholder(TestRes.drawable.test_vector),
                            )
                        }
                    }
                }
                waitForIdle()
                assertEquals(0, factoryCalls)
                onNodeWithTag("preview_raster").assertIsDisplayed()
                onNodeWithTag("preview_vector").assertIsDisplayed()
            }
        }

    @Test
    fun failurePlaceholderRendersWhenXmlVectorPassedAsModel() = runComposeUiTest {
        withTestComposeResourcesEnvironment {
            val stateLock = ReentrantLock()
            var capturedError: CoreGlideException? = null
            val core = createPlatformTestGlideCore()
            core.clearDiskCache()
            core.clearMemory()
            val config =
                createListenerConfig(
                    onFailed = { e -> stateLock.withLocalLock { capturedError = e } }
                )
            try {
                setContent {
                    ProvideGlideResourcesRequestManager(glideCore = core, defaultConfig = config) {
                        GlideImage(
                            model = TestRes.drawable.test_vector,
                            contentDescription = "vector-model",
                            modifier = Modifier.size(IMAGE_SIZE_DP.dp).testTag("vector_failure"),
                            failure = placeholder(TestRes.drawable.test_vector),
                        )
                    }
                }
                awaitUiCondition(timeoutMillis = UI_TIMEOUT_MS) {
                    stateLock.withLocalLock { capturedError != null }
                }
                val rootCauses =
                    stateLock.withLocalLock { capturedError?.getRootCauses().orEmpty() }
                assertTrue(rootCauses.any { it is XmlVectorResourceException })
                onNodeWithTag("vector_failure").assertIsDisplayed()
            } finally {
                core.clearDiskCache()
                core.shutdown()
            }
        }
    }

    @Test
    fun densityRecompositionUpdatesRememberDrawableResourceModelAndReloads() = runComposeUiTest {
        withTestComposeResourcesEnvironment {
            val stateLock = ReentrantLock()
            val observedModels = mutableListOf<DrawableResourceModel>()
            val decodedWidths = mutableListOf<Int>()
            var densityScale by mutableStateOf(DENSITY_MDPI)
            val core = createPlatformTestGlideCore()
            core.clearDiskCache()
            core.clearMemory()
            val config =
                createListenerConfig(
                    onReady = { resource ->
                        if (resource is PlatformImage) {
                            stateLock.withLocalLock { decodedWidths += resource.width }
                        }
                    }
                )
            try {
                setContent {
                    CompositionLocalProvider(LocalDensity provides Density(densityScale)) {
                        ProvideGlideResourcesRequestManager(
                            glideCore = core,
                            defaultConfig = config,
                        ) {
                            val resolved =
                                rememberDrawableResourceModel(TestRes.drawable.test_density_raster)
                            stateLock.withLocalLock { observedModels += resolved }
                            GlideImage(
                                model = resolved,
                                contentDescription = "density-recompose",
                                modifier = Modifier.size(IMAGE_SIZE_DP.dp).testTag("density_image"),
                            )
                        }
                    }
                }
                awaitUiCondition(timeoutMillis = UI_TIMEOUT_MS) {
                    stateLock.withLocalLock { decodedWidths.isNotEmpty() }
                }
                densityScale = DENSITY_XXHDPI
                waitForIdle()
                awaitUiCondition(timeoutMillis = UI_TIMEOUT_MS) {
                    stateLock.withLocalLock {
                        observedModels.lastOrNull()?.qualifiers?.densityDpi == DPI_XXHDPI &&
                            decodedWidths.size >= 2
                    }
                }
                assertDensityReloaded(stateLock, observedModels, decodedWidths)
                onNodeWithTag("density_image").assertIsDisplayed()
            } finally {
                core.clearDiskCache()
                core.shutdown()
            }
        }
    }

    private fun assertDensityReloaded(
        stateLock: ReentrantLock,
        observedModels: List<DrawableResourceModel>,
        decodedWidths: List<Int>,
    ) {
        val (models, widths) =
            stateLock.withLocalLock { observedModels.toList() to decodedWidths.toList() }
        assertNotEquals(models.first(), models.last())
        assertEquals(DPI_MDPI, models.first().qualifiers?.densityDpi)
        assertEquals(DPI_XXHDPI, models.last().qualifiers?.densityDpi)
        val diag = "widths=$widths models=${models.map { it.qualifiers }}"
        assertEquals(RASTER_DEFAULT_DIM, widths.first(), diag)
        assertEquals(RASTER_XXHDPI_DIM, widths.last(), diag)
    }

    private fun createListenerConfig(
        onReady: (Any) -> Unit = {},
        onFailed: (CoreGlideException?) -> Unit = {},
    ): RequestConfig =
        RequestConfig.builder()
            .listener(
                object : CoreRequestListener<Any> {
                    override fun onLoadFailed(
                        e: CoreGlideException?,
                        model: Any?,
                        target: CoreTarget<Any, *>,
                        isFirstResource: Boolean,
                    ): Boolean {
                        onFailed(e)
                        return false
                    }

                    override fun onResourceReady(
                        resource: Any,
                        model: Any,
                        target: CoreTarget<Any, *>,
                        dataSource: CoreDataSource,
                        isFirstResource: Boolean,
                    ): Boolean {
                        onReady(resource)
                        return false
                    }
                }
            )
            .build()

    private companion object {
        private const val IMAGE_SIZE_DP = 32
        private const val UI_TIMEOUT_MS = 10_000L
        private const val EXPECTED_FOUR_LOADS = 4
        private const val DENSITY_MDPI = 1.0f
        private const val DENSITY_XXHDPI = 3.0f
        private const val DPI_MDPI = 160
        private const val DPI_XXHDPI = 480
        private const val RASTER_DEFAULT_DIM = 2
        private const val RASTER_XXHDPI_DIM = 4
    }
}
