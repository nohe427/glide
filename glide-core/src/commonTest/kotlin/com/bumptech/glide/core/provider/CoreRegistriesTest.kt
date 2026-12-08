package com.bumptech.glide.core.provider

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.CoreRegistry
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreEncodeStrategy
import com.bumptech.glide.core.load.CoreEncoder
import com.bumptech.glide.core.load.CoreImageHeaderParser
import com.bumptech.glide.core.load.CoreImageType
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.CoreResourceEncoder
import com.bumptech.glide.core.load.CoreTransformation
import com.bumptech.glide.core.load.KeyDigest
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.data.CoreDataRewinder
import com.bumptech.glide.core.load.data.CoreDataRewinderRegistry
import com.bumptech.glide.core.load.engine.CoreDecodePath
import com.bumptech.glide.core.load.engine.CoreGlideException
import com.bumptech.glide.core.load.engine.CoreLoadPath
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreModelLoaderRegistry
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.load.resource.CoreUnitTransformation
import com.bumptech.glide.core.load.resource.transcode.CoreResourceTranscoder
import com.bumptech.glide.core.load.resource.transcode.CoreTranscoderRegistry
import com.bumptech.glide.core.load.resource.transcode.CoreUnitTranscoder
import com.bumptech.glide.core.registry.CoreTypeMapLookup
import com.bumptech.glide.core.registry.DagTypeHierarchy
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import okio.BufferedSink
import okio.BufferedSource

public class CoreRegistriesTest {
    private open class BaseData

    private open class SubData : BaseData()

    private open class BaseResource

    private open class SubResource : BaseResource()

    private class SpecificResource : SubResource()

    private open class BaseModel(val id: String)

    private class SubModel(id: String) : BaseModel(id)

    private class OtherType

    private fun testHierarchy(): DagTypeHierarchy =
        DagTypeHierarchy(seedBuiltins = false).apply {
            registerSubtype(SubData::class, BaseData::class)
            registerSubtype(SubResource::class, BaseResource::class)
            registerSubtype(SpecificResource::class, SubResource::class)
            registerSubtype(SubModel::class, BaseModel::class)
        }

    @Test
    public fun encoderRegistryAppendPrependAndSubtypeMatching() {
        val registry = CoreEncoderRegistry(testHierarchy())
        val baseEncoder = dummyEncoder<BaseData>()
        val subEncoder = dummyEncoder<SubData>()

        assertNull(registry.getEncoder(SubData::class))

        registry.append(BaseData::class, baseEncoder)
        assertSame(baseEncoder, registry.getEncoder(BaseData::class))
        assertSame<Any?>(baseEncoder, registry.getEncoder(SubData::class))
        assertNull(registry.getEncoder(OtherType::class))

        registry.prepend(SubData::class, subEncoder)
        assertSame(subEncoder, registry.getEncoder(SubData::class))
        assertSame(baseEncoder, registry.getEncoder(BaseData::class))
    }

    @Test
    public fun resourceEncoderRegistryAppendPrependAndSubtypeMatching() {
        val registry = CoreResourceEncoderRegistry(testHierarchy())
        val baseEncoder = dummyResourceEncoder<BaseResource>()
        val subEncoder = dummyResourceEncoder<SubResource>()

        assertNull(registry.get(SubResource::class))

        registry.append(BaseResource::class, baseEncoder)
        assertSame<Any?>(baseEncoder, registry.get(SpecificResource::class))
        assertNull(registry.get(OtherType::class))

        registry.prepend(SubResource::class, subEncoder)
        assertSame<Any?>(subEncoder, registry.get(SpecificResource::class))
        assertSame(baseEncoder, registry.get(BaseResource::class))
    }

    @Test
    public fun resourceDecoderRegistryBucketOrderingAndVarianceBounds() {
        val registry = CoreResourceDecoderRegistry(testHierarchy())
        val animDecoder = dummyDecoder<BaseData, SpecificResource>()
        val bitmapDecoder = dummyDecoder<SubData, SubResource>()
        val customDecoder = dummyDecoder<BaseData, SubResource>()

        registry.append("custom", customDecoder, BaseData::class, SubResource::class)
        registry.append("bitmap", bitmapDecoder, SubData::class, SubResource::class)
        registry.append("anim", animDecoder, BaseData::class, SpecificResource::class)
        registry.setBucketPriorityList(listOf("anim", "bitmap"))

        // Contravariant data (BaseData handles SubData) + covariant resource (SpecificResource
        // satisfies BaseResource). Unspecified bucket "custom" stays at the end.
        val decoders = registry.getDecoders(SubData::class, BaseResource::class)
        assertEquals<List<Any>>(listOf(animDecoder, bitmapDecoder, customDecoder), decoders)

        // Exact resource class check: BaseData -> SpecificResource does NOT match if we require
        // SpecificResource from a decoder producing only SubResource.
        val specificOnly = registry.getDecoders(SubData::class, SpecificResource::class)
        assertEquals<List<Any>>(listOf(animDecoder), specificOnly)

        // Contravariant data check: SubData decoder cannot handle BaseData.
        val fromBaseData = registry.getDecoders(BaseData::class, BaseResource::class)
        assertEquals<List<Any>>(listOf(animDecoder, customDecoder), fromBaseData)

        // getResourceClasses preserves bucket priority order and deduplicates SubResource.
        val resourceClasses = registry.getResourceClasses(SubData::class, BaseResource::class)
        assertEquals<List<Any>>(
            listOf(SpecificResource::class, SubResource::class),
            resourceClasses,
        )
    }

    @Test
    public fun transcoderRegistryUnitShortCircuitAndVarianceMatching() {
        val registry = CoreTranscoderRegistry(testHierarchy())
        val toOther = dummyTranscoder<BaseResource, OtherType>()
        registry.register(BaseResource::class, OtherType::class, toOther)

        // UnitTranscoder short-circuit for exact and supertype targets
        assertSame(
            CoreUnitTranscoder.get<SubResource>(),
            registry.get(SubResource::class, SubResource::class),
        )
        assertSame<Any?>(
            CoreUnitTranscoder.get<SpecificResource>(),
            registry.get(SpecificResource::class, BaseResource::class),
        )
        assertEquals(
            listOf(BaseResource::class),
            registry.getTranscodeClasses(SpecificResource::class, BaseResource::class),
        )

        // Contravariant fromClass + covariant toClass
        assertSame<Any?>(toOther, registry.get(SpecificResource::class, OtherType::class))
        assertSame<Any?>(
            CoreUnitTranscoder.get<SpecificResource>(),
            registry.get(SpecificResource::class, Any::class),
        )
        assertEquals(
            listOf(OtherType::class),
            registry.getTranscodeClasses(SpecificResource::class, OtherType::class),
        )

        // Missing transcoder throws IllegalArgumentException
        assertFailsWith<IllegalArgumentException> {
            registry.get(OtherType::class, BaseResource::class)
        }
    }

    @Test
    public fun dataRewinderRegistryUsesKClassIsInstanceAndFallback() {
        val registry = CoreDataRewinderRegistry()
        var customBuilt = 0
        registry.register(
            object : CoreDataRewinder.Factory<BaseData> {
                override val dataClass: KClass<BaseData> = BaseData::class

                override fun build(data: BaseData): CoreDataRewinder<BaseData> {
                    customBuilt++
                    return object : CoreDataRewinder<BaseData> {
                        override fun rewindAndGet(): BaseData = data

                        override fun cleanup() = Unit
                    }
                }
            }
        )

        val sub = SubData()
        val subRewinder = registry.build(sub)
        assertSame(sub, subRewinder.rewindAndGet())
        assertEquals(1, customBuilt)

        val other = OtherType()
        val fallbackRewinder = registry.build(other)
        assertSame(other, fallbackRewinder.rewindAndGet())
        assertEquals(1, customBuilt)
    }

    @Test
    public fun multiModelLoaderFactoryCycleGuardAndMultiFetcherFallback() {
        val multiFactory = CoreMultiModelLoaderFactory(testHierarchy())

        // Verify self-recursion returns emptyModelLoader instead of throwing or overflowing
        val singleSelfRecursive = CoreMultiModelLoaderFactory(testHierarchy())
        var sawEmptyLoader = false
        singleSelfRecursive.append(
            BaseModel::class,
            BaseData::class,
            object : CoreModelLoaderFactory<BaseModel, BaseData> {
                override fun build(
                    multiFactory: CoreMultiModelLoaderFactory
                ): CoreModelLoader<BaseModel, BaseData> {
                    val nested = multiFactory.build(BaseModel::class, BaseData::class)
                    sawEmptyLoader = !nested.handles(BaseModel("ignored"))
                    return succeedingLoader(SubData())
                }

                override fun teardown() = Unit
            },
        )
        singleSelfRecursive.build(BaseModel::class, BaseData::class)
        assertTrue(sawEmptyLoader)

        // Mutual recursion: factory A and factory B both call back into (BaseModel, BaseData)
        // without causing StackOverflowError; composite loader falls through from A to B.
        var factoryABuilt = 0
        var factoryBBuilt = 0
        multiFactory.append(
            BaseModel::class,
            BaseData::class,
            object : CoreModelLoaderFactory<BaseModel, BaseData> {
                override fun build(
                    multiFactory: CoreMultiModelLoaderFactory
                ): CoreModelLoader<BaseModel, BaseData> {
                    factoryABuilt++
                    val delegated = multiFactory.build(BaseModel::class, BaseData::class)
                    return failingLoader("first", delegated)
                }

                override fun teardown() = Unit
            },
        )
        multiFactory.append(
            BaseModel::class,
            BaseData::class,
            object : CoreModelLoaderFactory<BaseModel, BaseData> {
                override fun build(
                    multiFactory: CoreMultiModelLoaderFactory
                ): CoreModelLoader<BaseModel, BaseData> {
                    factoryBBuilt++
                    multiFactory.build(BaseModel::class, BaseData::class)
                    return succeedingLoader(SubData())
                }

                override fun teardown() = Unit
            },
        )

        val composite = multiFactory.build(BaseModel::class, BaseData::class)
        assertTrue(factoryABuilt >= 1)
        assertTrue(factoryBBuilt >= 1)
        assertTrue(composite.handles(SubModel("ok")))

        val loadData = composite.buildLoadData(SubModel("ok"), 100, 100, CoreOptions())
        assertNotNull(loadData)
        var delivered: BaseData? = null
        var failure: Exception? = null
        loadData.fetcher.loadData(
            CorePriority.NORMAL,
            object : CoreDataFetcher.DataCallback<BaseData> {
                override fun onDataReady(data: BaseData?) {
                    delivered = data
                }

                override fun onLoadFailed(e: Exception) {
                    failure = e
                }
            },
        )
        assertNotNull(delivered)
        assertNull(failure)
        loadData.fetcher.cleanup()

        // Unregistered pair throws NoModelLoaderAvailableException
        assertFailsWith<CoreRegistry.NoModelLoaderAvailableException> {
            multiFactory.build(OtherType::class, OtherType::class)
        }
    }

    @Test
    @Suppress("LongMethod")
    public fun buildPreservesOuterRecursionGuardWhenNestedBuildThrows306() {
        // 1. 2-arg build(modelClass, dataClass): inner NoModelLoaderAvailableException caught by
        //    outer FactoryA must NOT wipe FactoryA from alreadyUsedEntries.
        val factoryA =
            object : CoreModelLoaderFactory<BaseModel, BaseData> {
                var buildCount = 0
                var sawEmptyOnSecondRecursiveCall = false

                override fun build(
                    multiFactory: CoreMultiModelLoaderFactory
                ): CoreModelLoader<BaseModel, BaseData> {
                    buildCount++
                    try {
                        multiFactory.build(OtherType::class, OtherType::class)
                    } catch (_: CoreRegistry.NoModelLoaderAvailableException) {
                        // Optional delegate missing; now probe self recursively.
                    }
                    val recursive = multiFactory.build(BaseModel::class, BaseData::class)
                    sawEmptyOnSecondRecursiveCall = !recursive.handles(BaseModel("probe"))
                    return succeedingLoader(SubData())
                }

                override fun teardown() = Unit
            }

        val multiFactory2Arg = CoreMultiModelLoaderFactory(testHierarchy())
        multiFactory2Arg.append(BaseModel::class, BaseData::class, factoryA)
        val built2Arg = multiFactory2Arg.build(BaseModel::class, BaseData::class)
        assertEquals(1, factoryA.buildCount)
        assertTrue(factoryA.sawEmptyOnSecondRecursiveCall)
        assertTrue(built2Arg.handles(BaseModel("ok")))

        // 2. 1-arg build(modelClass): inner build(OtherType::class, OtherType::class) throw caught
        //    by outer FactoryB must NOT wipe FactoryB from alreadyUsedEntries during build(model).
        val factoryB =
            object : CoreModelLoaderFactory<BaseModel, BaseData> {
                var buildCount = 0
                var sawEmptyListOnRecursiveBuild = false

                override fun build(
                    multiFactory: CoreMultiModelLoaderFactory
                ): CoreModelLoader<BaseModel, BaseData> {
                    buildCount++
                    try {
                        multiFactory.build(OtherType::class, OtherType::class)
                    } catch (_: CoreRegistry.NoModelLoaderAvailableException) {
                        // Ignored optional delegate miss.
                    }
                    sawEmptyListOnRecursiveBuild = multiFactory.build(BaseModel::class).isEmpty()
                    return succeedingLoader(SubData())
                }

                override fun teardown() = Unit
            }

        val multiFactory1Arg = CoreMultiModelLoaderFactory(testHierarchy())
        multiFactory1Arg.append(BaseModel::class, BaseData::class, factoryB)
        val builtList = multiFactory1Arg.build(BaseModel::class)
        assertEquals(1, builtList.size)
        assertEquals(1, factoryB.buildCount)
        assertTrue(factoryB.sawEmptyListOnRecursiveBuild)

        // 3. Throwing inner factory cleans up ONLY its own entry while keeping outer guard intact.
        val outerFactory =
            object : CoreModelLoaderFactory<BaseModel, BaseData> {
                var outerBuilds = 0
                var sawEmptyRecursiveAfterInnerThrow = false

                override fun build(
                    multiFactory: CoreMultiModelLoaderFactory
                ): CoreModelLoader<BaseModel, BaseData> {
                    outerBuilds++
                    try {
                        multiFactory.build(OtherType::class, OtherType::class)
                    } catch (_: IllegalStateException) {
                        // Expected failure from failingInner.
                    }
                    val recursive = multiFactory.build(BaseModel::class, BaseData::class)
                    sawEmptyRecursiveAfterInnerThrow = !recursive.handles(BaseModel("probe"))
                    return succeedingLoader(SubData())
                }

                override fun teardown() = Unit
            }
        var innerThrows = 0
        val failingInner =
            object : CoreModelLoaderFactory<OtherType, OtherType> {
                override fun build(
                    multiFactory: CoreMultiModelLoaderFactory
                ): CoreModelLoader<OtherType, OtherType> {
                    innerThrows++
                    throw IllegalStateException("inner boom")
                }

                override fun teardown() = Unit
            }

        val multiFactoryInnerThrow = CoreMultiModelLoaderFactory(testHierarchy())
        multiFactoryInnerThrow.append(BaseModel::class, BaseData::class, outerFactory)
        multiFactoryInnerThrow.append(OtherType::class, OtherType::class, failingInner)
        val builtOuter = multiFactoryInnerThrow.build(BaseModel::class, BaseData::class)
        assertTrue(builtOuter.handles(BaseModel("ok")))
        assertEquals(1, outerFactory.outerBuilds)
        assertEquals(1, innerThrows)
        assertTrue(outerFactory.sawEmptyRecursiveAfterInnerThrow)
        // failingInner's guard was cleanly removed in finally, so calling it again still runs it.
        assertFailsWith<IllegalStateException> {
            multiFactoryInnerThrow.build(OtherType::class, OtherType::class)
        }
        assertEquals(2, innerThrows)
    }

    @Test
    public fun multiModelLoaderAggregatesFailuresWhenAllFetchersFail() {
        val multiFactory = CoreMultiModelLoaderFactory(testHierarchy())
        multiFactory.append(
            BaseModel::class,
            BaseData::class,
            simpleFactory(failingLoader("e1", null)),
        )
        multiFactory.append(
            BaseModel::class,
            BaseData::class,
            simpleFactory(failingLoader("e2", null)),
        )

        val loader = multiFactory.build(BaseModel::class, BaseData::class)
        val loadData = loader.buildLoadData(BaseModel("fail"), 10, 10, CoreOptions())
        assertNotNull(loadData)

        var failure: Exception? = null
        loadData.fetcher.loadData(
            CorePriority.HIGH,
            object : CoreDataFetcher.DataCallback<BaseData> {
                override fun onDataReady(data: BaseData?) = Unit

                override fun onLoadFailed(e: Exception) {
                    failure = e
                }
            },
        )
        val glideEx = failure as? CoreGlideException
        assertNotNull(glideEx)
        assertEquals(2, glideEx.getRootCauses().size)
    }

    @Test
    public fun modelLoaderRegistryReplaceCallsTeardownAndFiltersHandles() {
        val registry = CoreModelLoaderRegistry(testHierarchy())
        var tornDown = 0
        val oldFactory =
            object : CoreModelLoaderFactory<BaseModel, BaseData> {
                override fun build(
                    multiFactory: CoreMultiModelLoaderFactory
                ): CoreModelLoader<BaseModel, BaseData> =
                    object : CoreModelLoader<BaseModel, BaseData> {
                        override fun buildLoadData(
                            model: BaseModel,
                            width: Int,
                            height: Int,
                            options: CoreOptions,
                        ): CoreModelLoader.LoadData<BaseData>? = null

                        override fun handles(model: BaseModel): Boolean = model.id == "old"
                    }

                override fun teardown() {
                    tornDown++
                }
            }
        val newFactory =
            object : CoreModelLoaderFactory<BaseModel, BaseData> {
                override fun build(
                    multiFactory: CoreMultiModelLoaderFactory
                ): CoreModelLoader<BaseModel, BaseData> =
                    object : CoreModelLoader<BaseModel, BaseData> {
                        override fun buildLoadData(
                            model: BaseModel,
                            width: Int,
                            height: Int,
                            options: CoreOptions,
                        ): CoreModelLoader.LoadData<BaseData>? = null

                        override fun handles(model: BaseModel): Boolean = model.id == "new"
                    }

                override fun teardown() = Unit
            }

        registry.append(BaseModel::class, BaseData::class, oldFactory)
        assertEquals(1, registry.getModelLoaders(SubModel("old")).size)
        assertFailsWith<CoreRegistry.NoModelLoaderAvailableException> {
            registry.getModelLoaders(SubModel("new"))
        }

        registry.replace(BaseModel::class, BaseData::class, newFactory)
        assertEquals(1, tornDown)
        assertEquals(1, registry.getModelLoaders(SubModel("new")).size)
        assertFailsWith<CoreRegistry.NoModelLoaderAvailableException> {
            registry.getModelLoaders(OtherType())
        }
    }

    @Test
    public fun typeMapLookupExactFirstAndLastAssignableAndTransformation() {
        val hierarchy = testHierarchy()
        val map =
            linkedMapOf<KClass<*>, String>(
                BaseResource::class to "base",
                SubResource::class to "sub",
            )

        // Exact match wins over supertype
        assertEquals(
            "sub",
            CoreTypeMapLookup.findFirstAssignable(map, SubResource::class, hierarchy),
        )
        assertEquals(
            "sub",
            CoreTypeMapLookup.findLastAssignable(map, SubResource::class, hierarchy),
        )

        // First vs last supertype match for SpecificResource
        assertEquals(
            "base",
            CoreTypeMapLookup.findFirstAssignable(map, SpecificResource::class, hierarchy),
        )
        assertEquals(
            "sub",
            CoreTypeMapLookup.findLastAssignable(map, SpecificResource::class, hierarchy),
        )
        assertNull(CoreTypeMapLookup.findFirstAssignable(map, OtherType::class, hierarchy))

        // Transformation lookup mirrors DecodeHelper.getTransformation
        val baseTransform = dummyTransformation<BaseResource>("base")
        val transforms: Map<KClass<*>, CoreTransformation<*>> =
            mapOf(BaseResource::class to baseTransform)
        assertSame<Any?>(
            baseTransform,
            CoreTypeMapLookup.getTransformation(
                transforms,
                SpecificResource::class,
                isTransformationRequired = true,
                typeHierarchy = hierarchy,
            ),
        )
        assertSame(
            CoreUnitTransformation.get<OtherType>(),
            CoreTypeMapLookup.getTransformation(
                emptyMap(),
                OtherType::class,
                isTransformationRequired = false,
                typeHierarchy = hierarchy,
            ),
        )
        assertFailsWith<IllegalArgumentException> {
            CoreTypeMapLookup.getTransformation(
                emptyMap(),
                OtherType::class,
                isTransformationRequired = true,
                typeHierarchy = hierarchy,
            )
        }
    }

    @Test
    public fun loadPathCacheModelCacheAndImageHeaderParserRegistry() {
        val loadPathCache = CoreLoadPathCache()
        assertNull(loadPathCache.get(BaseData::class, BaseResource::class, BaseResource::class))
        assertFalse(loadPathCache.isEmptyLoadPath(null))

        loadPathCache.put(BaseData::class, BaseResource::class, BaseResource::class, null)
        val sentinel = loadPathCache.get(BaseData::class, BaseResource::class, BaseResource::class)
        assertTrue(loadPathCache.isEmptyLoadPath(sentinel))

        val realPath =
            CoreLoadPath(
                dataClass = SubData::class,
                resourceClass = SubResource::class,
                transcodeClass = SubResource::class,
                decodePaths =
                    listOf(
                        CoreDecodePath(
                            dataClass = SubData::class,
                            resourceClass = SubResource::class,
                            transcodeClass = SubResource::class,
                            decoders = emptyList(),
                            transcoder = CoreUnitTranscoder(),
                        )
                    ),
            )
        loadPathCache.put(SubData::class, SubResource::class, SubResource::class, realPath)
        val cached = loadPathCache.get(SubData::class, SubResource::class, SubResource::class)
        assertSame(realPath, cached)
        assertFalse(loadPathCache.isEmptyLoadPath(cached))

        val modelCache = CoreModelToResourceClassCache()
        assertNull(modelCache.get(BaseModel::class, BaseResource::class, BaseResource::class))
        modelCache.put(
            BaseModel::class,
            BaseResource::class,
            BaseResource::class,
            listOf(SubResource::class),
        )
        assertEquals(
            listOf(SubResource::class),
            modelCache.get(BaseModel::class, BaseResource::class, BaseResource::class),
        )
        modelCache.clear()
        assertNull(modelCache.get(BaseModel::class, BaseResource::class, BaseResource::class))

        val parserRegistry = CoreImageHeaderParserRegistry()
        assertTrue(parserRegistry.getParsers().isEmpty())
        val parser = dummyParser()
        parserRegistry.add(parser)
        assertEquals(listOf(parser), parserRegistry.getParsers())
    }

    private fun <T : Any> dummyEncoder(): CoreEncoder<T> =
        object : CoreEncoder<T> {
            override fun encode(data: T, sink: BufferedSink, options: CoreOptions): Boolean = true
        }

    private fun <T : Any> dummyResourceEncoder(): CoreResourceEncoder<T> =
        object : CoreResourceEncoder<T> {
            override fun getEncodeStrategy(options: CoreOptions): CoreEncodeStrategy =
                CoreEncodeStrategy.TRANSFORMED

            override fun encode(
                data: CoreResource<T>,
                sink: BufferedSink,
                options: CoreOptions,
            ): Boolean = true
        }

    private fun <T : Any, R : Any> dummyDecoder(): CoreResourceDecoder<T, R> =
        object : CoreResourceDecoder<T, R> {
            override fun handles(source: T, options: CoreOptions): Boolean = true

            override fun decode(
                source: T,
                width: Int,
                height: Int,
                options: CoreOptions,
            ): CoreResource<R>? = null
        }

    private fun <Z : Any, R : Any> dummyTranscoder(): CoreResourceTranscoder<Z, R> =
        object : CoreResourceTranscoder<Z, R> {
            override fun transcode(
                toTranscode: CoreResource<Z>,
                options: CoreOptions,
            ): CoreResource<R>? = null
        }

    private fun <T : Any> dummyTransformation(id: String): CoreTransformation<T> =
        object : CoreTransformation<T> {
            override fun transform(
                resource: CoreResource<T>,
                outWidth: Int,
                outHeight: Int,
            ): CoreResource<T> = resource

            override fun updateDiskCacheKey(digest: KeyDigest) {
                digest.updateUtf8(id)
            }

            override fun equals(other: Any?): Boolean = this === other

            override fun hashCode(): Int = id.hashCode()
        }

    private fun <M : Any, D : Any> simpleFactory(
        loader: CoreModelLoader<M, D>
    ): CoreModelLoaderFactory<M, D> =
        object : CoreModelLoaderFactory<M, D> {
            override fun build(multiFactory: CoreMultiModelLoaderFactory): CoreModelLoader<M, D> =
                loader

            override fun teardown() = Unit
        }

    private fun failingLoader(
        errorMessage: String,
        @Suppress("UNUSED_PARAMETER") unusedDelegate: CoreModelLoader<BaseModel, BaseData>?,
    ): CoreModelLoader<BaseModel, BaseData> =
        object : CoreModelLoader<BaseModel, BaseData> {
            override fun buildLoadData(
                model: BaseModel,
                width: Int,
                height: Int,
                options: CoreOptions,
            ): CoreModelLoader.LoadData<BaseData> =
                CoreModelLoader.LoadData(
                    CoreObjectKey(model.id),
                    object : CoreDataFetcher<BaseData> {
                        override fun loadData(
                            priority: CorePriority,
                            callback: CoreDataFetcher.DataCallback<in BaseData>,
                        ) {
                            callback.onLoadFailed(IllegalStateException(errorMessage))
                        }

                        override fun cleanup() = Unit

                        override fun cancel() = Unit

                        override val dataClass: KClass<BaseData> = BaseData::class

                        override val dataSource: CoreDataSource = CoreDataSource.LOCAL
                    },
                )

            override fun handles(model: BaseModel): Boolean = true
        }

    private fun succeedingLoader(data: BaseData): CoreModelLoader<BaseModel, BaseData> =
        object : CoreModelLoader<BaseModel, BaseData> {
            override fun buildLoadData(
                model: BaseModel,
                width: Int,
                height: Int,
                options: CoreOptions,
            ): CoreModelLoader.LoadData<BaseData> =
                CoreModelLoader.LoadData(
                    CoreObjectKey(model.id),
                    object : CoreDataFetcher<BaseData> {
                        override fun loadData(
                            priority: CorePriority,
                            callback: CoreDataFetcher.DataCallback<in BaseData>,
                        ) {
                            callback.onDataReady(data)
                        }

                        override fun cleanup() = Unit

                        override fun cancel() = Unit

                        override val dataClass: KClass<BaseData> = BaseData::class

                        override val dataSource: CoreDataSource = CoreDataSource.LOCAL
                    },
                )

            override fun handles(model: BaseModel): Boolean = true
        }

    private fun dummyParser(): CoreImageHeaderParser =
        object : CoreImageHeaderParser {
            override fun getType(data: ByteArray): CoreImageType = CoreImageType.UNKNOWN

            override fun getType(source: BufferedSource): CoreImageType = CoreImageType.UNKNOWN

            override fun getOrientation(data: ByteArray, arrayPool: CoreLruArrayPool): Int =
                CoreImageHeaderParser.UNKNOWN_ORIENTATION

            override fun getOrientation(source: BufferedSource, arrayPool: CoreLruArrayPool): Int =
                CoreImageHeaderParser.UNKNOWN_ORIENTATION

            override fun hasJpegMpf(data: ByteArray, arrayPool: CoreLruArrayPool): Boolean = false

            override fun hasJpegMpf(source: BufferedSource, arrayPool: CoreLruArrayPool): Boolean =
                false
        }
}
