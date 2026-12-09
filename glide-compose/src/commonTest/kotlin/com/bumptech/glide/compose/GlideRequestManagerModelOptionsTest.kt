@file:OptIn(ExperimentalCoroutinesApi::class)
@file:Suppress("MagicNumber", "TooManyFunctions")

package com.bumptech.glide.compose

import androidx.compose.ui.layout.ContentScale
import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideCoreModule
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreEncoder
import com.bumptech.glide.core.load.CoreOption
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.CoreTransformation
import com.bumptech.glide.core.load.KeyDigest
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.engine.CoreEngineKey
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.cache.LruCoreMemoryCache
import com.bumptech.glide.core.load.engine.executor.GlideDispatchers
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.load.resource.bitmap.CoreDownsampleStrategy
import com.bumptech.glide.core.registry.MutableTypeHierarchy
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.runTest
import okio.BufferedSink

class GlideRequestManagerModelOptionsTest {
    private val markerOption: CoreOption<String> =
        CoreOption.memory("com.bumptech.glide.compose.test.Marker")
    private val secondaryOption: CoreOption<Int> =
        CoreOption.memory("com.bumptech.glide.compose.test.Secondary", 0)

    private data class TaggedModel(val id: String)

    @Test
    fun withModelOptions_appliesOnlyToTargetedModelsAndLeavesDefaultConfigClean() {
        val core = GlideCore.Builder().build()
        try {
            val plainManager = GlideRequestManager(core)
            val scopedManager =
                plainManager.withModelOptions(key = "env-1") { model ->
                    if (model is TaggedModel) {
                        GlideExtraOptions.EMPTY.withOption(markerOption, "tag:${model.id}")
                    } else {
                        GlideExtraOptions.EMPTY
                    }
                }

            assertEquals(plainManager.defaultConfig, scopedManager.defaultConfig)

            val url = "https://example.com/photo.jpg"
            val plainUrlRequest = plainManager.load(url).override(64, 64).buildImageRequest()
            val scopedUrlRequest = scopedManager.load(url).override(64, 64).buildImageRequest()
            assertEquals(plainUrlRequest.config, scopedUrlRequest.config)
            assertEquals(plainUrlRequest.config.options, scopedUrlRequest.config.options)
            assertEquals(
                engineKeyFor(url, 64, 64, plainUrlRequest.config),
                engineKeyFor(url, 64, 64, scopedUrlRequest.config),
            )

            val custom = Any()
            assertEquals(
                plainManager.load(custom).buildImageRequest().config,
                scopedManager.load(custom).buildImageRequest().config,
            )

            val tagged = TaggedModel("hero")
            val taggedRequest = scopedManager.load(tagged).override(64, 64).buildImageRequest()
            assertEquals("tag:hero", taggedRequest.config.options.get(markerOption))
            assertNull(
                plainManager.load(tagged).buildImageRequest().config.options.get(markerOption)
            )
            assertNotEquals(
                engineKeyFor(tagged, 64, 64, plainManager.load(tagged).config),
                engineKeyFor(tagged, 64, 64, taggedRequest.config),
            )
        } finally {
            core.shutdown()
        }
    }

    @Test
    fun withModelOptions_equalsHashCodeAndChainingTrackModelOptionsKey() {
        val core = GlideCore.Builder().build()
        try {
            val plain = GlideRequestManager(core)
            val scopedA1 = plain.withModelOptions(key = "k1") { GlideExtraOptions.EMPTY }
            val scopedA2 = plain.withModelOptions(key = "k1") { GlideExtraOptions.EMPTY }
            val scopedB = plain.withModelOptions(key = "k2") { GlideExtraOptions.EMPTY }

            assertEquals(scopedA1, scopedA2)
            assertEquals(scopedA1.hashCode(), scopedA2.hashCode())
            assertNotEquals(plain, scopedA1)
            assertNotEquals(scopedA1, scopedB)

            val chained =
                plain
                    .withModelOptions(key = "k1") { model ->
                        if (model is TaggedModel) {
                            GlideExtraOptions.EMPTY.withOption(markerOption, "v1")
                        } else {
                            GlideExtraOptions.EMPTY
                        }
                    }
                    .withModelOptions(key = "k2") { model ->
                        if (model is TaggedModel) {
                            GlideExtraOptions.EMPTY.withOption(secondaryOption, 42)
                        } else {
                            GlideExtraOptions.EMPTY
                        }
                    }

            assertNotEquals(scopedA1, chained)
            val taggedOptions = chained.load(TaggedModel("x")).config.options
            assertEquals("v1", taggedOptions.get(markerOption))
            assertEquals(42, taggedOptions.get(secondaryOption))

            val urlOptions = chained.load("https://example.com/a.jpg").config.options
            assertNull(urlOptions.get(markerOption))
            assertEquals(0, urlOptions.get(secondaryOption))
        } finally {
            core.shutdown()
        }
    }

    @Test
    fun builderRetargeting_loadSwitchesModelOptionsCleanly() {
        val core = GlideCore.Builder().build()
        try {
            val scoped = createTaggedScopedManager(core)
            val url = "https://example.com/main.jpg"
            val tagged = TaggedModel("one")

            // PreloadWindowTracker pattern: load(null) -> override -> load(item)
            val preloadTagged = scoped.load(null).override(64, 64).load(tagged)
            assertEquals(64, preloadTagged.config.overrideWidth)
            assertEquals("injected", preloadTagged.config.options.get(markerOption))

            val preloadUrl = scoped.load(null).override(64, 64).load(url)
            assertEquals(64, preloadUrl.config.overrideWidth)
            assertNull(preloadUrl.config.options.get(markerOption))

            // Tagged -> URL retargeting strips auto-injected option while keeping explicit
            // settings.
            val retargetedToUrl =
                scoped
                    .load(tagged)
                    .override(80, 80)
                    .diskCacheStrategy(CoreDiskCacheStrategy.DATA)
                    .load(url)
            assertEquals(80, retargetedToUrl.config.overrideWidth)
            assertEquals(CoreDiskCacheStrategy.DATA, retargetedToUrl.config.diskCacheStrategy)
            assertNull(retargetedToUrl.config.options.get(markerOption))
        } finally {
            core.shutdown()
        }
    }

    @Test
    fun childBuilders_doNotInheritStaleModelOptionsAcrossModelTypes() {
        val core = GlideCore.Builder().build()
        try {
            val scoped = createTaggedScopedManager(core)
            val url = "https://example.com/main.jpg"
            val tagged = TaggedModel("one")

            val withUrlChildren =
                scoped
                    .load(tagged)
                    .override(72, 72)
                    .thumbnail("https://example.com/thumb.jpg")
                    .error("https://example.com/err.jpg")
                    .fallback("https://example.com/fallback.jpg")
            assertEquals("injected", withUrlChildren.config.options.get(markerOption))
            val thumbBuilder = assertNotNull(withUrlChildren.thumbnailBuilder)
            val errorBuilder = assertNotNull(withUrlChildren.errorBuilder)
            val fallbackBuilder = assertNotNull(withUrlChildren.fallbackBuilder)
            assertEquals(72, thumbBuilder.config.overrideWidth)
            assertNull(thumbBuilder.config.options.get(markerOption))
            assertEquals(72, errorBuilder.config.overrideWidth)
            assertNull(errorBuilder.config.options.get(markerOption))
            assertEquals(72, fallbackBuilder.config.overrideWidth)
            assertNull(fallbackBuilder.config.options.get(markerOption))

            val applied =
                scoped
                    .load(tagged)
                    .apply(
                        glideRequestOptions {
                            override(48, 48)
                            error("https://example.com/err2.jpg")
                        }
                    )
            assertEquals("injected", applied.config.options.get(markerOption))
            val appliedError = assertNotNull(applied.errorBuilder)
            assertEquals(48, appliedError.config.overrideWidth)
            assertNull(appliedError.config.options.get(markerOption))

            val urlWithTaggedError = scoped.load(url).override(50, 50).error(tagged)
            assertNull(urlWithTaggedError.config.options.get(markerOption))
            val taggedError = assertNotNull(urlWithTaggedError.errorBuilder)
            assertEquals(50, taggedError.config.overrideWidth)
            assertEquals("injected", taggedError.config.options.get(markerOption))
        } finally {
            core.shutdown()
        }
    }

    private fun createTaggedScopedManager(core: GlideCore): GlideRequestManager =
        GlideRequestManager(core).withModelOptions(key = "k1") { model ->
            if (model is TaggedModel) {
                GlideExtraOptions.EMPTY.withOption(markerOption, "injected")
            } else {
                GlideExtraOptions.EMPTY
            }
        }

    @Test
    fun explicitOptionsAndRequestConfigTakePrecedenceOverModelOptionsProvider() {
        val core = GlideCore.Builder().build()
        try {
            val defaultExplicitConfig =
                RequestConfig.builder().option(markerOption, "from-default-config").build()
            val managerWithDefault =
                GlideRequestManager(core, defaultExplicitConfig).withModelOptions(key = "k") {
                    GlideExtraOptions.EMPTY.withOption(markerOption, "from-provider")
                }
            assertEquals(
                "from-default-config",
                managerWithDefault.load(TaggedModel("x")).config.options.get(markerOption),
            )

            val scoped =
                GlideRequestManager(core).withModelOptions(key = "k") { model ->
                    if (model is TaggedModel) {
                        GlideExtraOptions.EMPTY.withOption(markerOption, "from-provider")
                    } else {
                        GlideExtraOptions.EMPTY
                    }
                }

            val explicitViaOption =
                scoped.load(TaggedModel("a")).option(markerOption, "explicit-option")
            assertEquals("explicit-option", explicitViaOption.config.options.get(markerOption))
            assertEquals(
                "explicit-option",
                explicitViaOption.load(TaggedModel("b")).config.options.get(markerOption),
            )

            val explicitViaRequestConfig =
                scoped.load(TaggedModel("a")).requestConfig { option(markerOption, "explicit-rc") }
            assertEquals("explicit-rc", explicitViaRequestConfig.config.options.get(markerOption))
            assertEquals(
                "explicit-rc",
                explicitViaRequestConfig.load(TaggedModel("b")).config.options.get(markerOption),
            )

            val explicitViaApply =
                scoped
                    .load(TaggedModel("a"))
                    .apply(
                        glideRequestOptions {
                            extraOptions =
                                GlideExtraOptions.EMPTY.withOption(markerOption, "explicit-apply")
                        }
                    )
            assertEquals("explicit-apply", explicitViaApply.config.options.get(markerOption))
            assertEquals(
                "explicit-apply",
                explicitViaApply.load(TaggedModel("b")).config.options.get(markerOption),
            )
        } finally {
            core.shutdown()
        }
    }

    @Test
    fun sharedMemoryCacheHitsBetweenPlainAndScopedManagersForNonTargetedModels() = runTest {
        val memoryCache = LruCoreMemoryCache(64 * 1024L)
        var decodeCount = 0
        val core = createUrlTestCore(memoryCache, testScheduler) { decodeCount++ }
        try {
            val plainManager = GlideRequestManager(core)
            val scopedManager =
                plainManager.withModelOptions(key = "compose-env") { model ->
                    if (model is TaggedModel) {
                        GlideExtraOptions.EMPTY.withOption(markerOption, "tag:${model.id}")
                    } else {
                        GlideExtraOptions.EMPTY
                    }
                }

            val url = "https://example.com/shared.png"
            val first =
                assertIs<GlideResult.Success<PlatformImage>>(
                    core.execute(plainManager.load(url).override(32, 32).buildImageRequest())
                )
            assertEquals(CoreDataSource.REMOTE, first.dataSource)
            first.release()
            testScheduler.advanceUntilIdle()
            assertEquals(1, decodeCount)

            val hitFromScoped =
                assertIs<GlideResult.Success<PlatformImage>>(
                    core.execute(scopedManager.load(url).override(32, 32).buildImageRequest())
                )
            assertEquals(CoreDataSource.MEMORY_CACHE, hitFromScoped.dataSource)
            hitFromScoped.release()
            testScheduler.advanceUntilIdle()
            assertEquals(1, decodeCount)

            val url2 = "https://example.com/shared2.png"
            val preloadFromScoped =
                assertIs<GlideResult.Success<PlatformImage>>(
                    core.execute(scopedManager.load(url2).override(32, 32).buildImageRequest())
                )
            assertEquals(CoreDataSource.REMOTE, preloadFromScoped.dataSource)
            preloadFromScoped.release()
            testScheduler.advanceUntilIdle()
            assertEquals(2, decodeCount)

            val hitFromPlain =
                assertIs<GlideResult.Success<PlatformImage>>(
                    core.execute(plainManager.load(url2).override(32, 32).buildImageRequest())
                )
            assertEquals(CoreDataSource.MEMORY_CACHE, hitFromPlain.dataSource)
            hitFromPlain.release()
            testScheduler.advanceUntilIdle()
            assertEquals(2, decodeCount)
        } finally {
            core.shutdown()
        }
    }

    @Test
    fun applyTo_doesNotLeakModelOptionsIntoBaseConfigChildBuildersOrSubsequentLoads() {
        val core = GlideCore.Builder().build()
        try {
            val plain = GlideRequestManager(core)
            val scoped =
                plain.withModelOptions(key = "env-dynamic") { model ->
                    if (model is TaggedModel) {
                        GlideExtraOptions.EMPTY.withOption(markerOption, "tag:${model.id}")
                    } else {
                        GlideExtraOptions.EMPTY
                    }
                }
            val urlThumb = "https://example.com/thumb.jpg"
            val urlErr = "https://example.com/err.jpg"
            val urlFallback = "https://example.com/fallback.jpg"
            val urlOther = "https://example.com/other.jpg"
            val options = glideRequestOptions {
                override(64, 64)
                diskCacheStrategy(CoreDiskCacheStrategy.DATA)
                priority(CorePriority.HIGH)
                thumbnail(urlThumb)
                error(urlErr)
                fallback(urlFallback)
            }

            val scopedInitial = scoped.load(TaggedModel("one")).applyContentScale(ContentScale.Crop)
            val viaApplyTo = options.applyTo(scopedInitial)
            val viaBuilderApply = scopedInitial.apply(options)

            assertEquals(viaBuilderApply, viaApplyTo)
            assertTrue(viaApplyTo.isEquivalentTo(viaBuilderApply))
            assertEquals("tag:one", viaApplyTo.config.options.get(markerOption))
            assertNull(viaApplyTo.baseConfig.options.get(markerOption))
            assertEquals(
                CoreDownsampleStrategy.CENTER_OUTSIDE,
                viaApplyTo.config.options.get(CoreDownsampleStrategy.OPTION),
            )
            assertCleanUrlChildrenAndRetargeting(plain, viaApplyTo, options)
        } finally {
            core.shutdown()
        }
    }

    private fun assertCleanUrlChildrenAndRetargeting(
        plain: GlideRequestManager,
        viaApplyTo: GlideRequestBuilder,
        options: GlideRequestOptions,
    ) {
        val urlOther = "https://example.com/other.jpg"
        for (child in
            listOf(
                assertNotNull(viaApplyTo.thumbnailBuilder),
                assertNotNull(viaApplyTo.errorBuilder),
                assertNotNull(viaApplyTo.fallbackBuilder),
            )) {
            assertNull(child.config.options.get(markerOption))
            assertNull(child.baseConfig.options.get(markerOption))
            assertEquals(64, child.config.overrideWidth)
            assertEquals(CoreDiskCacheStrategy.DATA, child.config.diskCacheStrategy)
            assertEquals(CorePriority.HIGH, child.config.priority)
            assertEquals(
                CoreDownsampleStrategy.CENTER_OUTSIDE,
                child.config.options.get(CoreDownsampleStrategy.OPTION),
            )
        }

        val retargetedUrl = viaApplyTo.load(urlOther)
        assertNull(retargetedUrl.config.options.get(markerOption))
        assertEquals(
            engineKeyFor(
                urlOther,
                64,
                64,
                plain.load(urlOther).applyContentScale(ContentScale.Crop).apply(options).config,
            ),
            engineKeyFor(urlOther, 64, 64, retargetedUrl.config),
        )

        val retargetedTagged = viaApplyTo.load(TaggedModel("two"))
        assertEquals("tag:two", retargetedTagged.config.options.get(markerOption))
        assertNull(retargetedTagged.baseConfig.options.get(markerOption))
    }

    @Test
    fun applyTo_handlesThumbnailChainExplicitExtraOptionsAndBuilderOnlyOptionsCleanly() {
        val core = GlideCore.Builder().build()
        try {
            val scoped =
                GlideRequestManager(core).withModelOptions(key = "env-chain") { model ->
                    if (model is TaggedModel) {
                        GlideExtraOptions.EMPTY.withOption(markerOption, "tag:${model.id}")
                    } else {
                        GlideExtraOptions.EMPTY
                    }
                }
            val chainOptions = glideRequestOptions {
                override(48, 48)
                thumbnail(
                    GlideThumbnail.request("https://example.com/chain-high.jpg"),
                    GlideThumbnail.request(TaggedModel("chain-low")),
                )
            }
            val chained = chainOptions.applyTo(scoped.load(TaggedModel("primary")))
            assertEquals("tag:primary", chained.config.options.get(markerOption))
            assertNull(chained.baseConfig.options.get(markerOption))
            val highChild = assertNotNull(chained.thumbnailBuilder)
            assertNull(highChild.config.options.get(markerOption))
            val lowChild = assertNotNull(highChild.thumbnailBuilder)
            assertEquals("tag:chain-low", lowChild.config.options.get(markerOption))
            assertNull(lowChild.baseConfig.options.get(markerOption))

            val clearOnly =
                glideRequestOptions { clearOnStop(true) }.applyTo(scoped.load(TaggedModel("stop")))
            assertTrue(clearOnly.clearOnStop)
            assertEquals("tag:stop", clearOnly.config.options.get(markerOption))
            assertNull(clearOnly.baseConfig.options.get(markerOption))

            val explicitOverrideOptions = glideRequestOptions {
                extraOptions = GlideExtraOptions.EMPTY.withOption(markerOption, "explicit-opt")
                error("https://example.com/err.jpg")
            }
            val overridden = explicitOverrideOptions.applyTo(scoped.load(TaggedModel("parent")))
            assertEquals("explicit-opt", overridden.baseConfig.options.get(markerOption))
            assertEquals("explicit-opt", overridden.config.options.get(markerOption))
            assertEquals(
                "explicit-opt",
                assertNotNull(overridden.errorBuilder).config.options.get(markerOption),
            )
            assertEquals(
                "explicit-opt",
                overridden.load("https://example.com/next.jpg").config.options.get(markerOption),
            )
        } finally {
            core.shutdown()
        }
    }

    @Test
    fun coreDefaultConfig_preservedAcrossFitBytesOptionsAndWithModelOptions() {
        val sig = CoreObjectKey("core-default-sig")
        val transform = MarkerTransformation("core-xform")
        val coreConfig = buildCoreDefaultRequestConfig(sig, transform)
        val coreFromBuilder = GlideCore.Builder().defaultRequestConfig(coreConfig).build()
        val coreFromModule =
            GlideCore.Builder()
                .registerModule(
                    object : GlideCoreModule {
                        override fun applyOptions(builder: GlideCore.Builder) {
                            builder.defaultRequestConfig(coreConfig)
                        }
                    }
                )
                .build()
        try {
            for (core in listOf(coreFromBuilder, coreFromModule)) {
                verifyCoreDefaultPropagation(core, sig, transform)
            }
        } finally {
            coreFromBuilder.shutdown()
            coreFromModule.shutdown()
        }
    }

    @Test
    fun coreDefaultConfig_withDefaultCacheFlags_appliesByteArrayDefaultsAndRestoresUrl() {
        val sig = CoreObjectKey("partial-core-sig")
        val core =
            GlideCore.Builder()
                .defaultRequestConfig {
                    priority(CorePriority.HIGH)
                    signature(sig)
                    placeholder("core-ph")
                }
                .build()
        try {
            val manager = GlideRequestManager(core)
            val byteBuilder = manager.load(byteArrayOf(7, 8, 9)).applyContentScale(ContentScale.Fit)
            assertEquals(CoreDiskCacheStrategy.NONE, byteBuilder.config.diskCacheStrategy)
            assertFalse(byteBuilder.config.isMemoryCacheable)
            assertEquals(CorePriority.HIGH, byteBuilder.config.priority)
            assertEquals(sig, byteBuilder.config.signature)
            assertEquals("core-ph", byteBuilder.config.placeholderToken)

            val urlBuilder = byteBuilder.load("https://example.com/restored.jpg")
            assertEquals(CoreDiskCacheStrategy.AUTOMATIC, urlBuilder.config.diskCacheStrategy)
            assertTrue(urlBuilder.config.isMemoryCacheable)
            assertEquals(CorePriority.HIGH, urlBuilder.config.priority)
            assertEquals(sig, urlBuilder.config.signature)
            assertEquals("core-ph", urlBuilder.config.placeholderToken)
        } finally {
            core.shutdown()
        }
    }

    private fun buildCoreDefaultRequestConfig(
        sig: CoreObjectKey,
        transform: MarkerTransformation,
    ): RequestConfig =
        RequestConfig.builder()
            .override(120, 80)
            .diskCacheStrategy(CoreDiskCacheStrategy.DATA)
            .priority(CorePriority.HIGH)
            .signature(sig)
            .skipMemoryCache(true)
            .transform(PlatformImage::class, transform)
            .option(markerOption, "core-default")
            .option(GLIDE_TIMEOUT_OPTION, 4321)
            .placeholder("core-placeholder")
            .error("core-error")
            .fallback("core-fallback")
            .build()

    private fun verifyCoreDefaultPropagation(
        core: GlideCore,
        sig: CoreObjectKey,
        transform: MarkerTransformation,
    ) {
        val plain = GlideRequestManager(core)
        val scoped =
            plain.withModelOptions(key = "k-core") { model ->
                if (model is TaggedModel) {
                    GlideExtraOptions.EMPTY.withOption(markerOption, "provider-ignored")
                        .withOption(secondaryOption, 42)
                } else {
                    GlideExtraOptions.EMPTY
                }
            }
        val fitBuilder = plain.load("https://example.com/a.jpg").applyContentScale(ContentScale.Fit)
        assertCoreDefaultsPreserved(fitBuilder.config, sig, transform, 120, 80)
        assertEquals(GlideSize(120, 80), fitBuilder.overrideSize())

        val bytesBuilder = plain.load(byteArrayOf(1, 2, 3)).applyContentScale(ContentScale.Fit)
        assertCoreDefaultsPreserved(bytesBuilder.config, sig, transform, 120, 80)

        val optBuilder = fitBuilder.apply(glideRequestOptions { override(48, 48) })
        assertCoreDefaultsPreserved(optBuilder.config, sig, transform, 48, 48)
        assertEquals(GlideSize(48, 48), optBuilder.overrideSize())

        val taggedBuilder =
            scoped
                .load(TaggedModel("x"))
                .applyContentScale(ContentScale.Fit)
                .thumbnail("https://example.com/t.jpg")
                .error("https://example.com/e.jpg")
                .fallback("https://example.com/f.jpg")
        assertCoreDefaultsPreserved(taggedBuilder.config, sig, transform, 120, 80)
        assertEquals(42, taggedBuilder.config.options.get(secondaryOption))
        assertCoreDefaultsPreserved(
            assertNotNull(taggedBuilder.thumbnailBuilder).config,
            sig,
            transform,
            120,
            80,
        )
        assertCoreDefaultsPreserved(
            assertNotNull(taggedBuilder.errorBuilder).config,
            sig,
            transform,
            120,
            80,
        )
        assertCoreDefaultsPreserved(
            assertNotNull(taggedBuilder.fallbackBuilder).config,
            sig,
            transform,
            120,
            80,
        )

        val explicitOverrideManager =
            GlideRequestManager(core, RequestConfig.builder().priority(CorePriority.LOW).build())
        val explicitCfg = explicitOverrideManager.load("https://example.com/explicit.jpg").config
        assertEquals(CorePriority.LOW, explicitCfg.priority)
        assertEquals(CoreDiskCacheStrategy.AUTOMATIC, explicitCfg.diskCacheStrategy)
    }

    private fun assertCoreDefaultsPreserved(
        config: RequestConfig,
        sig: CoreObjectKey,
        transform: MarkerTransformation,
        expectedWidth: Int,
        expectedHeight: Int,
    ) {
        assertEquals(expectedWidth, config.overrideWidth)
        assertEquals(expectedHeight, config.overrideHeight)
        assertEquals(CoreDiskCacheStrategy.DATA, config.diskCacheStrategy)
        assertEquals(CorePriority.HIGH, config.priority)
        assertEquals(sig, config.signature)
        assertFalse(config.isMemoryCacheable)
        assertEquals(transform, config.transformations[PlatformImage::class])
        assertEquals("core-default", config.options.get(markerOption))
        assertEquals(4321, config.options.get(GLIDE_TIMEOUT_OPTION))
        assertEquals("core-placeholder", config.placeholderToken)
        assertEquals("core-error", config.errorToken)
        assertEquals("core-fallback", config.fallbackToken)
    }

    private fun engineKeyFor(
        model: Any,
        width: Int,
        height: Int,
        config: RequestConfig,
    ): CoreEngineKey =
        CoreEngineKey(
            model = model,
            signature = config.signature,
            width = width,
            height = height,
            resourceClass = Any::class,
            transcodeClass = PlatformImage::class,
            transformations = config.transformations,
            options = config.options,
        )

    private fun createUrlTestCore(
        memoryCache: LruCoreMemoryCache,
        scheduler: TestCoroutineScheduler,
        onDecode: () -> Unit,
    ): GlideCore {
        val dispatcher = StandardTestDispatcher(scheduler)
        return GlideCore.Builder()
            .memoryCache(memoryCache)
            .dispatchers(
                GlideDispatchers(
                    diskDispatcher = dispatcher,
                    sourceDispatcher = dispatcher,
                    sourceUnlimitedDispatcher = dispatcher,
                    animationDispatcher = dispatcher,
                )
            )
            .mainFrameScheduler { action -> action() }
            .components {
                (typeHierarchy as? MutableTypeHierarchy)?.registerSubtype(
                    FakeUrlImage::class,
                    PlatformImage::class,
                )
                append(String::class, String::class, FakeUrlLoaderFactory)
                append(
                    String::class,
                    object : CoreEncoder<String> {
                        override fun encode(
                            data: String,
                            sink: BufferedSink,
                            options: CoreOptions,
                        ): Boolean {
                            sink.writeUtf8(data)
                            return true
                        }
                    },
                )
                append(
                    String::class,
                    FakeUrlImage::class,
                    object : CoreResourceDecoder<String, FakeUrlImage> {
                        override fun handles(source: String, options: CoreOptions): Boolean = true

                        override fun decode(
                            source: String,
                            width: Int,
                            height: Int,
                            options: CoreOptions,
                        ): CoreResource<FakeUrlImage> {
                            onDecode()
                            return FakeUrlResource(FakeUrlImage(width, height))
                        }
                    },
                )
            }
            .build()
    }
}

private class FakeUrlImage(override val width: Int, override val height: Int) : PlatformImage {
    override val byteSize: Int = width * height * 4
}

private class FakeUrlResource(private val image: FakeUrlImage) : CoreResource<FakeUrlImage> {
    override val resourceClass: KClass<FakeUrlImage> = FakeUrlImage::class
    override val size: Int = image.byteSize

    override fun get(): FakeUrlImage = image

    override fun recycle() = Unit
}

private object FakeUrlLoaderFactory : CoreModelLoaderFactory<String, String> {
    override fun build(multiFactory: CoreMultiModelLoaderFactory): CoreModelLoader<String, String> =
        object : CoreModelLoader<String, String> {
            override fun handles(model: String): Boolean = model.startsWith("https://")

            override fun buildLoadData(
                model: String,
                width: Int,
                height: Int,
                options: CoreOptions,
            ): CoreModelLoader.LoadData<String> =
                CoreModelLoader.LoadData(
                    sourceKey = CoreObjectKey(model),
                    fetcher =
                        object : CoreDataFetcher<String> {
                            override val dataClass: KClass<String> = String::class
                            override val dataSource: CoreDataSource = CoreDataSource.REMOTE

                            override fun loadData(
                                priority: com.bumptech.glide.core.CorePriority,
                                callback: CoreDataFetcher.DataCallback<in String>,
                            ) {
                                callback.onDataReady(model)
                            }

                            override fun cleanup() = Unit

                            override fun cancel() = Unit
                        },
                )
        }

    override fun teardown() = Unit
}

private class MarkerTransformation(private val id: String) : CoreTransformation<PlatformImage> {
    override fun transform(
        resource: CoreResource<PlatformImage>,
        outWidth: Int,
        outHeight: Int,
    ): CoreResource<PlatformImage> = resource

    override fun updateDiskCacheKey(digest: KeyDigest) {
        digest.update(id.encodeToByteArray())
    }

    override fun equals(other: Any?): Boolean = other is MarkerTransformation && id == other.id

    override fun hashCode(): Int = id.hashCode()
}
