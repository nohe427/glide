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
import com.bumptech.glide.compose.GlideRequestManager
import com.bumptech.glide.compose.LocalGlideRequestManager
import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.engine.CoreEngineKey
import com.bumptech.glide.core.load.engine.CoreGlideException
import com.bumptech.glide.core.load.engine.cache.Sha256Digest
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.request.CoreRequestListener
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.core.request.target.CoreTarget
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.reflect.KClass
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import okio.Buffer
import okio.BufferedSource
import org.jetbrains.compose.resources.ResourceEnvironment
import org.jetbrains.compose.resources.rememberResourceEnvironment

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
                createListenerConfig(onReady = { _ -> stateLock.withLock { completedLoads += 1 } })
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
                    stateLock.withLock { completedLoads >= EXPECTED_FOUR_LOADS }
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
                createListenerConfig(onFailed = { e -> stateLock.withLock { capturedError = e } })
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
                    stateLock.withLock { capturedError != null }
                }
                val rootCauses = stateLock.withLock { capturedError?.getRootCauses().orEmpty() }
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
                            stateLock.withLock { decodedWidths += resource.width }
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
                            stateLock.withLock { observedModels += resolved }
                            GlideImage(
                                model = resolved,
                                contentDescription = "density-recompose",
                                modifier = Modifier.size(IMAGE_SIZE_DP.dp).testTag("density_image"),
                            )
                        }
                    }
                }
                awaitUiCondition(timeoutMillis = UI_TIMEOUT_MS) {
                    stateLock.withLock { decodedWidths.isNotEmpty() }
                }
                densityScale = DENSITY_XXHDPI
                waitForIdle()
                awaitUiCondition(timeoutMillis = UI_TIMEOUT_MS) {
                    stateLock.withLock {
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

    @Test
    fun provideGlideResourcesRequestManagerFactoryShutsDownOnDisposeWithoutPrematureShutdown() =
        runComposeUiTest {
            withTestComposeResourcesEnvironment {
                val harness = FactoryLifecycleTestHarness(createPlatformTestGlideCore())
                try {
                    setContent { harness.Render() }
                    waitForIdle()
                    assertEquals(1, harness.factoryCalls)
                    assertEquals(0, harness.ownedShutdowns)

                    harness.recomposeTick += 1
                    harness.densityScale = DENSITY_XXHDPI
                    harness.config = RequestConfig.builder().skipMemoryCache(true).build()
                    waitForIdle()
                    assertEquals(1, harness.factoryCalls)
                    assertEquals(0, harness.ownedShutdowns)

                    harness.showFactoryProvider = false
                    harness.showSharedProvider = false
                    waitForIdle()
                    assertEquals(1, harness.ownedShutdowns)
                    assertEquals(0, harness.sharedShutdowns)
                } finally {
                    harness.sharedCore.clearDiskCache()
                    harness.sharedCore.shutdown()
                }
            }
        }

    @Test
    fun localManagerSharesCacheWithPlainManagerAndInvalidatesDirectDrawableOnDensityChange() =
        runComposeUiTest {
            withTestComposeResourcesEnvironment {
                val harness = SharedCacheTestHarness(TestRes.readBytes("drawable/test_raster.png"))
                harness.core.clearDiskCache()
                harness.core.clearMemory()
                try {
                    val plainManager = GlideRequestManager(harness.core)
                    preloadRemoteUrl(harness.core, plainManager)
                    assertEquals(1, harness.fetchCount())

                    setContent { harness.Render() }
                    awaitUiCondition(timeoutMillis = UI_TIMEOUT_MS) { harness.hasInitialLoads() }
                    assertSharedNonDrawableEngineKeys(
                        plainManager,
                        assertNotNull(harness.capturedLocalManager),
                        assertNotNull(harness.capturedLocalEnvironment),
                        assertNotNull(harness.capturedOtherEnvironment),
                    )
                    assertEquals(
                        listOf(CoreDataSource.MEMORY_CACHE),
                        harness.remoteSuccessSources(),
                    )
                    assertEquals(listOf(RASTER_DEFAULT_DIM), harness.directDrawableWidths())
                    assertEquals(1, harness.fetchCount())

                    harness.densityScale = DENSITY_XXHDPI
                    waitForIdle()
                    awaitUiCondition(timeoutMillis = UI_TIMEOUT_MS) {
                        harness.directDrawableWidths().lastOrNull() == RASTER_XXHDPI_DIM
                    }
                    assertEquals(1, harness.fetchCount())
                    onNodeWithTag("shared_url").assertIsDisplayed()
                    onNodeWithTag("direct_density").assertIsDisplayed()
                } finally {
                    harness.core.clearDiskCache()
                    harness.core.shutdown()
                }
            }
        }

    @Test
    fun rememberGlideResourcesRequestManagerRecordsEnvironmentAndIsolatesMismatchedModels() =
        runComposeUiTest {
            withTestComposeResourcesEnvironment {
                var mdpiEnv: ResourceEnvironment? = null
                var xxhdpiEnv: ResourceEnvironment? = null
                var mdpiManager: GlideRequestManager? = null
                val core = createPlatformTestGlideCore()
                core.clearDiskCache()
                core.clearMemory()
                try {
                    setContent {
                        CompositionLocalProvider(LocalDensity provides Density(DENSITY_MDPI)) {
                            ProvideGlideResourcesRequestManager(glideCore = core) {
                                mdpiEnv = rememberResourceEnvironment()
                                mdpiManager = LocalGlideRequestManager.current
                            }
                        }
                        CompositionLocalProvider(LocalDensity provides Density(DENSITY_XXHDPI)) {
                            xxhdpiEnv = rememberResourceEnvironment()
                        }
                    }
                    waitForIdle()

                    val localEnv = assertNotNull(mdpiEnv)
                    val differentEnv = assertNotNull(xxhdpiEnv)
                    val manager = assertNotNull(mdpiManager)

                    val resolvedLocalQualifiers =
                        assertNotNull(resolveQualifiersFromEnvironment(localEnv))
                    assertEquals(DPI_MDPI, resolvedLocalQualifiers.densityDpi)
                    val recordedKey =
                        DrawableResourceKey(
                            resource = TestRes.drawable.test_density_raster,
                            environment = localEnv,
                            qualifiers = null,
                        )
                    val explicitKey =
                        DrawableResourceKey(
                            resource = TestRes.drawable.test_density_raster,
                            environment = localEnv,
                            qualifiers = resolvedLocalQualifiers,
                        )
                    assertEquals(explicitKey, recordedKey)
                    assertContentEquals(
                        Sha256Digest().also { explicitKey.updateDiskCacheKey(it) }.digest(),
                        Sha256Digest().also { recordedKey.updateDiskCacheKey(it) }.digest(),
                    )

                    assertMismatchedLoadDoesNotPoisonDirectComposeCache(
                        core = core,
                        manager = manager,
                        differentEnv = differentEnv,
                    )
                } finally {
                    core.clearDiskCache()
                    core.shutdown()
                }
            }
        }

    private suspend fun assertMismatchedLoadDoesNotPoisonDirectComposeCache(
        core: GlideCore,
        manager: GlideRequestManager,
        differentEnv: ResourceEnvironment,
    ) {
        val mismatchedModel =
            DrawableResourceModel(
                resource = TestRes.drawable.test_density_raster,
                environment = differentEnv,
                qualifiers = null,
            )
        val mismatchedConfig = manager.load(mismatchedModel).config
        assertNull(mismatchedConfig.options.get(ComposeResourceOptions.RESOURCE_QUALIFIERS))
        assertNull(mismatchedConfig.options.get(ComposeResourceOptions.RESOURCE_ENVIRONMENT))

        val mismatchedResult =
            core.execute(
                manager
                    .load(mismatchedModel)
                    .override(CoreTarget.SIZE_ORIGINAL)
                    .diskCacheStrategy(CoreDiskCacheStrategy.DATA)
                    .buildImageRequest()
            )
        val mismatchedSuccess = assertIs<GlideResult.Success<PlatformImage>>(mismatchedResult)
        try {
            assertEquals(RASTER_XXHDPI_DIM, mismatchedSuccess.value.width)
        } finally {
            mismatchedSuccess.release()
        }

        core.clearMemory()
        val directComposeResult =
            core.execute(
                manager
                    .load(TestRes.drawable.test_density_raster)
                    .override(CoreTarget.SIZE_ORIGINAL)
                    .diskCacheStrategy(CoreDiskCacheStrategy.DATA)
                    .buildImageRequest()
            )
        val directComposeSuccess = assertIs<GlideResult.Success<PlatformImage>>(directComposeResult)
        try {
            assertEquals(RASTER_DEFAULT_DIM, directComposeSuccess.value.width)
            assertEquals(CoreDataSource.LOCAL, directComposeSuccess.dataSource)
        } finally {
            directComposeSuccess.release()
        }
    }

    private fun assertDensityReloaded(
        stateLock: ReentrantLock,
        observedModels: List<DrawableResourceModel>,
        decodedWidths: List<Int>,
    ) {
        val (models, widths) =
            stateLock.withLock { observedModels.toList() to decodedWidths.toList() }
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

private class SharedCacheTestHarness(pngBytes: ByteArray) {
    private val stateLock = ReentrantLock()
    private var remoteLoadCount = 0
    private val widths = mutableListOf<Int>()
    private val successSources = mutableListOf<CoreDataSource>()
    var densityScale by mutableStateOf(TEST_MDPI_DENSITY)
    var capturedLocalManager: GlideRequestManager? = null
    var capturedLocalEnvironment: ResourceEnvironment? = null
    var capturedOtherEnvironment: ResourceEnvironment? = null
    val core: GlideCore =
        createFakeRemoteCore(pngBytes) { stateLock.withLock { remoteLoadCount += 1 } }
    private val directListener = createImageWidthListener { width ->
        stateLock.withLock { widths += width }
    }

    fun fetchCount(): Int = stateLock.withLock { remoteLoadCount }

    fun directDrawableWidths(): List<Int> = stateLock.withLock { widths.toList() }

    fun remoteSuccessSources(): List<CoreDataSource> =
        stateLock.withLock { successSources.toList() }

    fun hasInitialLoads(): Boolean =
        stateLock.withLock { successSources.isNotEmpty() && widths.isNotEmpty() }

    @androidx.compose.runtime.Composable
    fun Render() {
        CompositionLocalProvider(LocalDensity provides Density(TEST_XXHDPI_DENSITY)) {
            capturedOtherEnvironment = rememberResourceEnvironment()
        }
        CompositionLocalProvider(LocalDensity provides Density(densityScale)) {
            ProvideGlideResourcesRequestManager(glideCore = core) {
                capturedLocalEnvironment = rememberResourceEnvironment()
                capturedLocalManager = LocalGlideRequestManager.current
                SharedUrlAndDirectDrawableContent(
                    onUrlSuccess = { source -> stateLock.withLock { successSources += source } },
                    directListener = directListener,
                )
            }
        }
    }
}

private const val TEST_IMAGE_DIM = 32
private const val TEST_MDPI_DENSITY = 1.0f
private const val TEST_XXHDPI_DENSITY = 3.0f
private const val TEST_REMOTE_URL = "https://example.com/compose-resources-shared.png"

private data class NonDrawableCustomModel(val id: String)

private class FactoryLifecycleTestHarness(val sharedCore: GlideCore) {
    var factoryCalls: Int = 0
    var ownedShutdowns: Int = 0
    var sharedShutdowns: Int = 0
    var showFactoryProvider by mutableStateOf(true)
    var showSharedProvider by mutableStateOf(true)
    var recomposeTick by mutableStateOf(0)
    var densityScale by mutableStateOf(TEST_MDPI_DENSITY)
    var config by mutableStateOf(RequestConfig.DEFAULT)

    init {
        sharedCore.registerShutdownHook { sharedShutdowns += 1 }
    }

    @androidx.compose.runtime.Composable
    fun Render() {
        CompositionLocalProvider(LocalDensity provides Density(densityScale)) {
            if (showFactoryProvider) {
                ProvideGlideResourcesRequestManager(
                    glideCoreFactory = {
                        factoryCalls += 1
                        createPlatformTestGlideCore().apply {
                            registerShutdownHook { ownedShutdowns += 1 }
                        }
                    },
                    defaultConfig = config,
                ) {
                    @Suppress("UNUSED_EXPRESSION") recomposeTick
                    assertNotNull(LocalGlideRequestManager.current)
                }
            }
            if (showSharedProvider) {
                ProvideGlideResourcesRequestManager(glideCore = sharedCore) {
                    assertNotNull(LocalGlideRequestManager.current)
                }
            }
        }
    }
}

@androidx.compose.runtime.Composable
private fun SharedUrlAndDirectDrawableContent(
    onUrlSuccess: (CoreDataSource) -> Unit,
    directListener: CoreRequestListener<Any>,
) {
    GlideImage(
        model = TEST_REMOTE_URL,
        contentDescription = "shared-url",
        modifier = Modifier.size(TEST_IMAGE_DIM.dp).testTag("shared_url"),
        requestBuilderTransform = { it.override(TEST_IMAGE_DIM, TEST_IMAGE_DIM) },
        onSuccess = { state -> onUrlSuccess(state.dataSource) },
    )
    GlideImage(
        model = TestRes.drawable.test_density_raster,
        contentDescription = "direct-density",
        modifier = Modifier.size(TEST_IMAGE_DIM.dp).testTag("direct_density"),
        requestBuilderTransform = {
            it.override(CoreTarget.SIZE_ORIGINAL).requestConfig { listener(directListener) }
        },
    )
}

private suspend fun preloadRemoteUrl(core: GlideCore, plainManager: GlideRequestManager) {
    val preload =
        core.execute(
            plainManager
                .load(TEST_REMOTE_URL)
                .centerInside()
                .override(TEST_IMAGE_DIM, TEST_IMAGE_DIM)
                .buildImageRequest()
        )
    assertIs<GlideResult.Success<PlatformImage>>(preload).release()
}

private fun createImageWidthListener(onWidth: (Int) -> Unit): CoreRequestListener<Any> =
    object : CoreRequestListener<Any> {
        override fun onLoadFailed(
            e: CoreGlideException?,
            model: Any?,
            target: CoreTarget<Any, *>,
            isFirstResource: Boolean,
        ): Boolean = false

        override fun onResourceReady(
            resource: Any,
            model: Any,
            target: CoreTarget<Any, *>,
            dataSource: CoreDataSource,
            isFirstResource: Boolean,
        ): Boolean {
            if (resource is PlatformImage) {
                onWidth(resource.width)
            }
            return false
        }
    }

private fun createFakeRemoteCore(pngBytes: ByteArray, onFetch: () -> Unit): GlideCore =
    createPlatformTestGlideCore {
        components {
            prepend(
                String::class,
                BufferedSource::class,
                FakeRemotePngLoaderFactory(
                    targetUrl = TEST_REMOTE_URL,
                    pngBytes = pngBytes,
                    onFetch = onFetch,
                ),
            )
        }
    }

private fun assertSharedNonDrawableEngineKeys(
    plainManager: GlideRequestManager,
    localManager: GlideRequestManager,
    localEnvironment: ResourceEnvironment,
    otherEnvironment: ResourceEnvironment,
) {
    assertEquals(plainManager.defaultConfig, localManager.defaultConfig)
    for (model in
        listOf(
            TEST_REMOTE_URL,
            NonDrawableCustomModel("item-1"),
            TestRes.getUri("drawable/test_raster.png"),
            DrawableResourceModel(TestRes.drawable.test_raster),
        )) {
        val plainCfg =
            plainManager
                .load(model)
                .override(TEST_IMAGE_DIM, TEST_IMAGE_DIM)
                .buildImageRequest()
                .config
        val localCfg =
            localManager
                .load(model)
                .override(TEST_IMAGE_DIM, TEST_IMAGE_DIM)
                .buildImageRequest()
                .config
        assertEquals(plainCfg, localCfg)
        assertEquals(engineKeyForModel(model, plainCfg), engineKeyForModel(model, localCfg))
        assertNull(localCfg.options.get(ComposeResourceOptions.RESOURCE_ENVIRONMENT))
        assertNull(localCfg.options.get(ComposeResourceOptions.RESOURCE_QUALIFIERS))
    }

    val directDrawableCfg = localManager.load(TestRes.drawable.test_raster).config
    assertNotNull(directDrawableCfg.options.get(ComposeResourceOptions.RESOURCE_ENVIRONMENT))
    assertNotNull(directDrawableCfg.options.get(ComposeResourceOptions.RESOURCE_QUALIFIERS))

    val qualifierlessWrapper =
        DrawableResourceModel(
            resource = TestRes.drawable.test_raster,
            environment = localEnvironment,
            qualifiers = null,
        )
    val wrapperCfg = localManager.load(qualifierlessWrapper).config
    assertNull(wrapperCfg.options.get(ComposeResourceOptions.RESOURCE_ENVIRONMENT))
    assertNotNull(wrapperCfg.options.get(ComposeResourceOptions.RESOURCE_QUALIFIERS))

    val mismatchedWrapper =
        DrawableResourceModel(
            resource = TestRes.drawable.test_raster,
            environment = otherEnvironment,
            qualifiers = null,
        )
    val mismatchedCfg = localManager.load(mismatchedWrapper).config
    assertNull(mismatchedCfg.options.get(ComposeResourceOptions.RESOURCE_ENVIRONMENT))
    assertNull(mismatchedCfg.options.get(ComposeResourceOptions.RESOURCE_QUALIFIERS))
}

private fun engineKeyForModel(model: Any, config: RequestConfig): CoreEngineKey =
    CoreEngineKey(
        model = model,
        signature = config.signature,
        width = config.overrideWidth,
        height = config.overrideHeight,
        resourceClass = Any::class,
        transcodeClass = PlatformImage::class,
        transformations = config.transformations,
        options = config.options,
    )

private class FakeRemotePngLoaderFactory(
    private val targetUrl: String,
    private val pngBytes: ByteArray,
    private val onFetch: () -> Unit,
) : CoreModelLoaderFactory<String, BufferedSource> {
    override fun build(
        multiFactory: CoreMultiModelLoaderFactory
    ): CoreModelLoader<String, BufferedSource> =
        object : CoreModelLoader<String, BufferedSource> {
            override fun handles(model: String): Boolean = model == targetUrl

            override fun buildLoadData(
                model: String,
                width: Int,
                height: Int,
                options: CoreOptions,
            ): CoreModelLoader.LoadData<BufferedSource> =
                CoreModelLoader.LoadData(
                    sourceKey = CoreObjectKey(model),
                    fetcher =
                        object : CoreDataFetcher<BufferedSource> {
                            override val dataClass: KClass<BufferedSource> = BufferedSource::class
                            override val dataSource: CoreDataSource = CoreDataSource.REMOTE

                            override fun loadData(
                                priority: CorePriority,
                                callback: CoreDataFetcher.DataCallback<in BufferedSource>,
                            ) {
                                onFetch()
                                callback.onDataReady(Buffer().write(pngBytes))
                            }

                            override fun cleanup() = Unit

                            override fun cancel() = Unit
                        },
                )
        }

    override fun teardown() = Unit
}
