package com.bumptech.glide.core

import com.bumptech.glide.core.load.BufferedSourceEncoder
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreEncodeStrategy
import com.bumptech.glide.core.load.CoreEncoder
import com.bumptech.glide.core.load.CoreImageHeaderParser
import com.bumptech.glide.core.load.CoreImageType
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.CoreResourceEncoder
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.data.CoreDataRewinder
import com.bumptech.glide.core.load.engine.CoreDecodePath
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.load.resource.transcode.CoreResourceTranscoder
import com.bumptech.glide.core.registry.DagTypeHierarchy
import com.bumptech.glide.core.registry.MutableTypeHierarchy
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import okio.Buffer
import okio.BufferedSink
import okio.BufferedSource
import okio.Sink
import okio.Source
import okio.buffer

public class CoreRegistryTest {
    private open class ImageModel(val uri: String)

    private class NetworkModel(uri: String) : ImageModel(uri)

    private open class RawBytes(val payload: String)

    private class DecodedImage(val label: String)

    private class DisplayResult(val text: String)

    private class Unregistered

    private interface CustomStreamPayload

    private interface UnseededDecoderPayload

    private class RealCustomStreamPayload(val value: String) :
        CustomStreamPayload, UnseededDecoderPayload

    private interface CustomResourceContract

    private class RealCustomResource(val tag: String) : CustomResourceContract

    private interface CustomModelContract {
        val key: String
    }

    private class RealCustomModel(override val key: String) : CustomModelContract

    private class DelegatingSource(private val delegate: Source) : Source by delegate

    private fun registryWithHierarchy(): CoreRegistry {
        val hierarchy =
            DagTypeHierarchy(seedBuiltins = true).apply {
                registerSubtype(NetworkModel::class, ImageModel::class)
            }
        return CoreRegistry(hierarchy)
    }

    @Test
    public fun endToEndLoadPathAndModelLoaderResolution() {
        val registry = registryWithHierarchy()
        val invocationOrder = ArrayList<String>()

        registry
            .append(
                CoreRegistry.BUCKET_ANIMATION,
                RawBytes::class,
                DecodedImage::class,
                throwingDecoder(invocationOrder),
            )
            .append(
                CoreRegistry.BUCKET_BITMAP,
                RawBytes::class,
                DecodedImage::class,
                workingDecoder(invocationOrder),
            )
            .register(DecodedImage::class, DisplayResult::class, displayTranscoder())
            .append(ImageModel::class, RawBytes::class, httpsModelLoaderFactory())

        assertEquals(1, registry.getModelLoaders(NetworkModel("https://example.com/a.png")).size)
        assertEquals(
            listOf(DecodedImage::class),
            registry.getRegisteredResourceClasses(
                NetworkModel::class,
                Any::class,
                DisplayResult::class,
            ),
        )

        val loadPath = registry.getLoadPath(RawBytes::class, Any::class, DisplayResult::class)
        assertNotNull(loadPath)
        assertSame(
            loadPath,
            registry.getLoadPath(RawBytes::class, Any::class, DisplayResult::class),
        )

        val raw = RawBytes("img-42")
        val result =
            loadPath.load(
                rewinder = registry.getRewinder(raw),
                options = CoreOptions(),
                width = 100,
                height = 100,
                decodeCallback = identityDecodeCallback(),
            )
        assertEquals(listOf("throwing", "working"), invocationOrder)
        assertEquals("transcoded:decoded:img-42", result.get().text)

        assertNull(registry.getLoadPath(Unregistered::class, Any::class, DisplayResult::class))
        assertNull(registry.getLoadPath(Unregistered::class, Any::class, DisplayResult::class))
    }

    @Test
    public fun encodersAndImageHeaderParsersRegistrationAndLookup() {
        val registry = registryWithHierarchy()
        val sourceEncoder = stubRawEncoder()
        val resultEncoder = stubDecodedEncoder()
        val parser = stubPngParser()

        registry
            .append(RawBytes::class, sourceEncoder)
            .append(DecodedImage::class, resultEncoder)
            .register(parser)

        assertSame(sourceEncoder, registry.getSourceEncoder(RawBytes("img-42")))
        val decodedRes = SimpleResource(DecodedImage::class, DecodedImage("x"))
        assertTrue(registry.isResourceEncoderAvailable(decodedRes))
        assertSame(resultEncoder, registry.getResultEncoder(decodedRes))
        assertFalse(
            registry.isResourceEncoderAvailable(SimpleResource(Unregistered::class, Unregistered()))
        )
        assertEquals(listOf(parser), registry.getImageHeaderParsers())
    }

    private fun stubRawEncoder(): CoreEncoder<RawBytes> =
        object : CoreEncoder<RawBytes> {
            override fun encode(data: RawBytes, sink: BufferedSink, options: CoreOptions): Boolean =
                true
        }

    private fun stubDecodedEncoder(): CoreResourceEncoder<DecodedImage> =
        object : CoreResourceEncoder<DecodedImage> {
            override fun getEncodeStrategy(options: CoreOptions): CoreEncodeStrategy =
                CoreEncodeStrategy.TRANSFORMED

            override fun encode(
                data: CoreResource<DecodedImage>,
                sink: BufferedSink,
                options: CoreOptions,
            ): Boolean = true
        }

    private fun throwingDecoder(
        invocationOrder: MutableList<String>
    ): CoreResourceDecoder<RawBytes, DecodedImage> =
        object : CoreResourceDecoder<RawBytes, DecodedImage> {
            override fun handles(source: RawBytes, options: CoreOptions): Boolean = true

            override fun decode(
                source: RawBytes,
                width: Int,
                height: Int,
                options: CoreOptions,
            ): CoreResource<DecodedImage> {
                invocationOrder.add("throwing")
                throw IllegalStateException("corrupt header")
            }
        }

    private fun workingDecoder(
        invocationOrder: MutableList<String>
    ): CoreResourceDecoder<RawBytes, DecodedImage> =
        object : CoreResourceDecoder<RawBytes, DecodedImage> {
            override fun handles(source: RawBytes, options: CoreOptions): Boolean = true

            override fun decode(
                source: RawBytes,
                width: Int,
                height: Int,
                options: CoreOptions,
            ): CoreResource<DecodedImage> {
                invocationOrder.add("working")
                return SimpleResource(
                    DecodedImage::class,
                    DecodedImage("decoded:${source.payload}"),
                )
            }
        }

    private fun displayTranscoder(): CoreResourceTranscoder<DecodedImage, DisplayResult> =
        object : CoreResourceTranscoder<DecodedImage, DisplayResult> {
            override fun transcode(
                toTranscode: CoreResource<DecodedImage>,
                options: CoreOptions,
            ): CoreResource<DisplayResult> =
                SimpleResource(
                    DisplayResult::class,
                    DisplayResult("transcoded:${toTranscode.get().label}"),
                )
        }

    private fun stubPngParser(): CoreImageHeaderParser =
        object : CoreImageHeaderParser {
            override fun getType(data: ByteArray): CoreImageType = CoreImageType.PNG

            override fun getType(source: BufferedSource): CoreImageType = CoreImageType.PNG

            override fun getOrientation(data: ByteArray, arrayPool: CoreLruArrayPool): Int = 0

            override fun getOrientation(source: BufferedSource, arrayPool: CoreLruArrayPool): Int =
                0

            override fun hasJpegMpf(data: ByteArray, arrayPool: CoreLruArrayPool): Boolean = false

            override fun hasJpegMpf(source: BufferedSource, arrayPool: CoreLruArrayPool): Boolean =
                false
        }

    private fun httpsModelLoaderFactory(): CoreModelLoaderFactory<ImageModel, RawBytes> =
        object : CoreModelLoaderFactory<ImageModel, RawBytes> {
            override fun build(
                multiFactory: CoreMultiModelLoaderFactory
            ): CoreModelLoader<ImageModel, RawBytes> =
                object : CoreModelLoader<ImageModel, RawBytes> {
                    override fun buildLoadData(
                        model: ImageModel,
                        width: Int,
                        height: Int,
                        options: CoreOptions,
                    ): CoreModelLoader.LoadData<RawBytes> =
                        CoreModelLoader.LoadData(
                            CoreObjectKey(model.uri),
                            object : CoreDataFetcher<RawBytes> {
                                override fun loadData(
                                    priority: CorePriority,
                                    callback: CoreDataFetcher.DataCallback<in RawBytes>,
                                ) {
                                    callback.onDataReady(RawBytes(model.uri))
                                }

                                override fun cleanup() = Unit

                                override fun cancel() = Unit

                                override val dataClass: KClass<RawBytes> = RawBytes::class

                                override val dataSource: CoreDataSource = CoreDataSource.REMOTE
                            },
                        )

                    override fun handles(model: ImageModel): Boolean =
                        model.uri.startsWith("https://")
                }

            override fun teardown() = Unit
        }

    private fun <T : Any> identityDecodeCallback(): CoreDecodePath.DecodeCallback<T> =
        object : CoreDecodePath.DecodeCallback<T> {
            override fun onResourceDecoded(resource: CoreResource<T>): CoreResource<T> = resource
        }

    @Test
    public fun bucketPriorityReorderingKeepsPrependFirstAndAppendLast() {
        val registry = registryWithHierarchy()
        val order = ArrayList<String>()

        fun recordingDecoder(label: String): CoreResourceDecoder<RawBytes, DecodedImage> =
            object : CoreResourceDecoder<RawBytes, DecodedImage> {
                override fun handles(source: RawBytes, options: CoreOptions): Boolean {
                    order.add(label)
                    return false
                }

                override fun decode(
                    source: RawBytes,
                    width: Int,
                    height: Int,
                    options: CoreOptions,
                ): CoreResource<DecodedImage>? = null
            }

        registry
            .append(RawBytes::class, DecodedImage::class, recordingDecoder("append_all"))
            .prepend(RawBytes::class, DecodedImage::class, recordingDecoder("prepend_all"))
            .append(
                CoreRegistry.BUCKET_ANIMATION,
                RawBytes::class,
                DecodedImage::class,
                recordingDecoder("anim"),
            )
            .append(
                CoreRegistry.BUCKET_BITMAP,
                RawBytes::class,
                DecodedImage::class,
                recordingDecoder("bitmap"),
            )
            .setResourceDecoderBucketPriorityList(
                listOf(CoreRegistry.BUCKET_BITMAP, CoreRegistry.BUCKET_ANIMATION)
            )

        val loadPath =
            registry.getLoadPath(RawBytes::class, DecodedImage::class, DecodedImage::class)
        assertNotNull(loadPath)
        assertFailsWith<Exception> {
            loadPath.load(
                rewinder = registry.getRewinder(RawBytes("data")),
                options = CoreOptions(),
                width = 10,
                height = 10,
                decodeCallback =
                    object : CoreDecodePath.DecodeCallback<DecodedImage> {
                        override fun onResourceDecoded(
                            resource: CoreResource<DecodedImage>
                        ): CoreResource<DecodedImage> = resource
                    },
            )
        }
        assertEquals(listOf("prepend_all", "bitmap", "anim", "append_all"), order)
    }

    @Test
    public fun missingComponentsThrowTypedExceptions() {
        val registry = registryWithHierarchy()

        val noLoader: CoreRegistry.MissingComponentException =
            assertFailsWith<CoreRegistry.NoModelLoaderAvailableException> {
                registry.getModelLoaders(Unregistered())
            }
        assertTrue(noLoader.message.orEmpty().contains("ModelLoaders"))

        val noSourceEncoder: CoreRegistry.MissingComponentException =
            assertFailsWith<CoreRegistry.NoSourceEncoderAvailableException> {
                registry.getSourceEncoder(Unregistered())
            }
        assertTrue(noSourceEncoder.message.orEmpty().contains("source encoder"))

        val noResultEncoder: CoreRegistry.MissingComponentException =
            assertFailsWith<CoreRegistry.NoResultEncoderAvailableException> {
                registry.getResultEncoder(SimpleResource(Unregistered::class, Unregistered()))
            }
        assertTrue(noResultEncoder.message.orEmpty().contains("result encoder"))

        val noParser: CoreRegistry.MissingComponentException =
            assertFailsWith<CoreRegistry.NoImageHeaderParserException> {
                registry.getImageHeaderParsers()
            }
        assertTrue(noParser.message.orEmpty().contains("image header parser"))
    }

    @Test
    public fun customDataRewinderFactoryUsedByRegistry() {
        val registry = registryWithHierarchy()
        var rewindCalls = 0
        registry.register(
            object : CoreDataRewinder.Factory<RawBytes> {
                override val dataClass: KClass<RawBytes> = RawBytes::class

                override fun build(data: RawBytes): CoreDataRewinder<RawBytes> =
                    object : CoreDataRewinder<RawBytes> {
                        override fun rewindAndGet(): RawBytes {
                            rewindCalls++
                            return data
                        }

                        override fun cleanup() = Unit
                    }
            }
        )
        val raw = RawBytes("abc")
        val rewinder = registry.getRewinder(raw)
        assertSame(raw, rewinder.rewindAndGet())
        assertEquals(1, rewindCalls)
    }

    @Test
    public fun dagHierarchyResolvesRealBufferedSourceAndSinkForDecodersAndEncoders() {
        val registry = CoreRegistry(DagTypeHierarchy(seedBuiltins = true))
        val sourceEncoder = BufferedSourceEncoder()
        val sinkEncoder =
            object : CoreEncoder<BufferedSink> {
                override fun encode(
                    data: BufferedSink,
                    sink: BufferedSink,
                    options: CoreOptions,
                ): Boolean = true
            }
        val bufferedSourceDecoder =
            object : CoreResourceDecoder<BufferedSource, DecodedImage> {
                override fun handles(source: BufferedSource, options: CoreOptions): Boolean = true

                override fun decode(
                    source: BufferedSource,
                    width: Int,
                    height: Int,
                    options: CoreOptions,
                ): CoreResource<DecodedImage> =
                    SimpleResource(DecodedImage::class, DecodedImage(source.readUtf8()))
            }

        registry
            .append(BufferedSource::class, sourceEncoder)
            .append(BufferedSink::class, sinkEncoder)
            .append(BufferedSource::class, DecodedImage::class, bufferedSourceDecoder)
            .register(DecodedImage::class, DisplayResult::class, displayTranscoder())

        val streamingSource = (Buffer().writeUtf8("okio-stream") as Source).buffer()
        val peekSource = (Buffer().writeUtf8("peek-stream") as BufferedSource).peek()
        val streamingSink = (Buffer() as Sink).buffer()

        assertSame<Any?>(sourceEncoder, registry.getSourceEncoder(streamingSource))
        assertSame<Any?>(sourceEncoder, registry.getSourceEncoder(peekSource))
        assertSame<Any?>(sinkEncoder, registry.getSourceEncoder(streamingSink))

        val encodedSinkBuffer = Buffer()
        assertTrue(
            registry
                .getSourceEncoder(streamingSource)
                .encode(streamingSource, encodedSinkBuffer, CoreOptions())
        )
        assertEquals("okio-stream", encodedSinkBuffer.readUtf8())

        @Suppress("UNCHECKED_CAST")
        val streamingSourceClass = streamingSource::class as KClass<BufferedSource>
        val loadPath = registry.getLoadPath(streamingSourceClass, Any::class, DisplayResult::class)
        assertNotNull(loadPath)
        val decoded =
            loadPath.load(
                rewinder = registry.getRewinder(streamingSource),
                options = CoreOptions(),
                width = 16,
                height = 16,
                decodeCallback = identityDecodeCallback(),
            )
        assertEquals("transcoded:okio-stream", decoded.get().text)
    }

    @Test
    public fun dagHierarchyFallsBackToKClassIsInstanceForUnregisteredInterfaceSubtypes() {
        val registry = CoreRegistry(DagTypeHierarchy(seedBuiltins = true))
        val rawSourceEncoder =
            object : CoreEncoder<Source> {
                override fun encode(
                    data: Source,
                    sink: BufferedSink,
                    options: CoreOptions,
                ): Boolean = true
            }
        val payloadEncoder =
            object : CoreEncoder<CustomStreamPayload> {
                override fun encode(
                    data: CustomStreamPayload,
                    sink: BufferedSink,
                    options: CoreOptions,
                ): Boolean = true
            }
        val resourceEncoder = stubDecodedEncoder()
        val customResourceEncoder =
            object : CoreResourceEncoder<CustomResourceContract> {
                override fun getEncodeStrategy(options: CoreOptions): CoreEncodeStrategy =
                    CoreEncodeStrategy.TRANSFORMED

                override fun encode(
                    data: CoreResource<CustomResourceContract>,
                    sink: BufferedSink,
                    options: CoreOptions,
                ): Boolean = true
            }
        val customModelLoaderFactory =
            object : CoreModelLoaderFactory<CustomModelContract, RawBytes> {
                override fun build(
                    multiFactory: CoreMultiModelLoaderFactory
                ): CoreModelLoader<CustomModelContract, RawBytes> =
                    object : CoreModelLoader<CustomModelContract, RawBytes> {
                        override fun buildLoadData(
                            model: CustomModelContract,
                            width: Int,
                            height: Int,
                            options: CoreOptions,
                        ): CoreModelLoader.LoadData<RawBytes> =
                            CoreModelLoader.LoadData(
                                CoreObjectKey(model.key),
                                object : CoreDataFetcher<RawBytes> {
                                    override fun loadData(
                                        priority: CorePriority,
                                        callback: CoreDataFetcher.DataCallback<in RawBytes>,
                                    ) = callback.onDataReady(RawBytes(model.key))

                                    override fun cleanup() = Unit

                                    override fun cancel() = Unit

                                    override val dataClass: KClass<RawBytes> = RawBytes::class

                                    override val dataSource: CoreDataSource = CoreDataSource.LOCAL
                                },
                            )

                        override fun handles(model: CustomModelContract): Boolean = true
                    }

                override fun teardown() = Unit
            }

        registry
            .append(Source::class, rawSourceEncoder)
            .append(CustomStreamPayload::class, payloadEncoder)
            .append(DecodedImage::class, resourceEncoder)
            .append(CustomResourceContract::class, customResourceEncoder)
            .append(CustomModelContract::class, RawBytes::class, customModelLoaderFactory)
            .append(RawBytes::class, DecodedImage::class, workingDecoder(ArrayList()))

        val customSource = DelegatingSource(Buffer().writeUtf8("wrapped"))
        assertSame<Any?>(rawSourceEncoder, registry.getSourceEncoder(customSource))

        val payload = RealCustomStreamPayload("p")
        assertSame<Any?>(payloadEncoder, registry.getSourceEncoder(payload))

        val customRes = SimpleResource(RealCustomResource::class, RealCustomResource("r"))
        assertTrue(registry.isResourceEncoderAvailable(customRes))
        assertSame<Any?>(customResourceEncoder, registry.getResultEncoder(customRes))

        val customModel = RealCustomModel("m-1")
        assertEquals(1, registry.getModelLoaders(customModel).size)
        assertEquals(
            listOf(DecodedImage::class),
            registry.getRegisteredResourceClasses(
                RealCustomModel::class,
                Any::class,
                DecodedImage::class,
            ),
        )
    }

    @Test
    public fun findFallbackSourceEncoderInvalidatesNegativeLoadPathCacheEntry302() {
        val registry = CoreRegistry(DagTypeHierarchy(seedBuiltins = true))
        val payloadEncoder =
            object : CoreEncoder<CustomStreamPayload> {
                override fun encode(
                    data: CustomStreamPayload,
                    sink: BufferedSink,
                    options: CoreOptions,
                ): Boolean = true
            }
        val payloadDecoder =
            object : CoreResourceDecoder<CustomStreamPayload, DecodedImage> {
                override fun handles(source: CustomStreamPayload, options: CoreOptions): Boolean =
                    true

                override fun decode(
                    source: CustomStreamPayload,
                    width: Int,
                    height: Int,
                    options: CoreOptions,
                ): CoreResource<DecodedImage> =
                    SimpleResource(DecodedImage::class, DecodedImage(source.toString()))
            }

        registry
            .append(CustomStreamPayload::class, payloadEncoder)
            .append(CustomStreamPayload::class, DecodedImage::class, payloadDecoder)
            .register(DecodedImage::class, DisplayResult::class, displayTranscoder())

        // Pre-populate negative NO_PATHS_SIGNAL in loadPathCache for RealCustomStreamPayload.
        assertNull(
            registry.getLoadPath(RealCustomStreamPayload::class, Any::class, DisplayResult::class)
        )

        // Fallback source encoder learns RealCustomStreamPayload -> CustomStreamPayload and must
        // invalidate loadPathCache so getLoadPath resolves on the next lookup.
        assertSame<Any?>(payloadEncoder, registry.getSourceEncoder(RealCustomStreamPayload("v")))
        val resolved =
            registry.getLoadPath(RealCustomStreamPayload::class, Any::class, DisplayResult::class)
        assertNotNull(resolved)
    }

    @Test
    @Suppress("LongMethod")
    public fun concurrentSubtypeLearningDoesNotPoisonModelToResourceClassCache338() {
        fun setupBaseRegistry(hierarchy: MutableTypeHierarchy): CoreRegistry =
            CoreRegistry(hierarchy).apply {
                append(
                    CustomModelContract::class,
                    RawBytes::class,
                    object : CoreModelLoaderFactory<CustomModelContract, RawBytes> {
                        override fun build(
                            multiFactory: CoreMultiModelLoaderFactory
                        ): CoreModelLoader<CustomModelContract, RawBytes> =
                            object : CoreModelLoader<CustomModelContract, RawBytes> {
                                override fun buildLoadData(
                                    model: CustomModelContract,
                                    width: Int,
                                    height: Int,
                                    options: CoreOptions,
                                ): CoreModelLoader.LoadData<RawBytes>? = null

                                override fun handles(model: CustomModelContract): Boolean = true
                            }

                        override fun teardown() = Unit
                    },
                )
                append(RawBytes::class, DecodedImage::class, workingDecoder(ArrayList()))
                register(DecodedImage::class, DisplayResult::class, displayTranscoder())
            }

        // Case 1: getRegisteredResourceClasses misses while getModelLoaders learns Model subtype.
        val delegateA = DagTypeHierarchy(seedBuiltins = true)
        var hookTriggeredA = false
        lateinit var registryA: CoreRegistry
        val hookedHierarchyA =
            object : MutableTypeHierarchy by delegateA {
                override fun isAssignableFrom(superType: KClass<*>, subType: KClass<*>): Boolean {
                    val result = delegateA.isAssignableFrom(superType, subType)
                    if (
                        !hookTriggeredA &&
                            superType == CustomModelContract::class &&
                            subType == RealCustomModel::class
                    ) {
                        hookTriggeredA = true
                        registryA.getModelLoaders(RealCustomModel("race"))
                    }
                    return result
                }
            }
        registryA = setupBaseRegistry(hookedHierarchyA)
        assertTrue(
            registryA
                .getRegisteredResourceClasses(
                    RealCustomModel::class,
                    Any::class,
                    DisplayResult::class,
                )
                .isEmpty()
        )
        assertTrue(hookTriggeredA)
        assertEquals(
            listOf(DecodedImage::class),
            registryA.getRegisteredResourceClasses(
                RealCustomModel::class,
                Any::class,
                DisplayResult::class,
            ),
        )

        // Case 2: getRegisteredResourceClasses misses while learnDataSubtypesIfMutable learns Data.
        val delegateB = DagTypeHierarchy(seedBuiltins = true)
        var hookTriggeredB = false
        lateinit var registryB: CoreRegistry
        val hookedHierarchyB =
            object : MutableTypeHierarchy by delegateB {
                override fun isAssignableFrom(superType: KClass<*>, subType: KClass<*>): Boolean {
                    val result = delegateB.isAssignableFrom(superType, subType)
                    if (
                        !hookTriggeredB &&
                            superType == CustomStreamPayload::class &&
                            subType == RealCustomStreamPayload::class
                    ) {
                        hookTriggeredB = true
                        registryB.learnDataSubtypesIfMutable(
                            RealCustomStreamPayload("race"),
                            CustomStreamPayload::class,
                        )
                    }
                    return result
                }
            }
        registryB =
            CoreRegistry(hookedHierarchyB).apply {
                append(
                    RealCustomModel::class,
                    RealCustomStreamPayload::class,
                    object : CoreModelLoaderFactory<RealCustomModel, RealCustomStreamPayload> {
                        override fun build(
                            multiFactory: CoreMultiModelLoaderFactory
                        ): CoreModelLoader<RealCustomModel, RealCustomStreamPayload> =
                            object : CoreModelLoader<RealCustomModel, RealCustomStreamPayload> {
                                override fun buildLoadData(
                                    model: RealCustomModel,
                                    width: Int,
                                    height: Int,
                                    options: CoreOptions,
                                ): CoreModelLoader.LoadData<RealCustomStreamPayload>? = null

                                override fun handles(model: RealCustomModel): Boolean = true
                            }

                        override fun teardown() = Unit
                    },
                )
                append(
                    CustomStreamPayload::class,
                    DecodedImage::class,
                    object : CoreResourceDecoder<CustomStreamPayload, DecodedImage> {
                        override fun handles(
                            source: CustomStreamPayload,
                            options: CoreOptions,
                        ): Boolean = true

                        override fun decode(
                            source: CustomStreamPayload,
                            width: Int,
                            height: Int,
                            options: CoreOptions,
                        ): CoreResource<DecodedImage> =
                            SimpleResource(DecodedImage::class, DecodedImage("ok"))
                    },
                )
                register(DecodedImage::class, DisplayResult::class, displayTranscoder())
            }
        assertTrue(
            registryB
                .getRegisteredResourceClasses(
                    RealCustomModel::class,
                    Any::class,
                    DisplayResult::class,
                )
                .isEmpty()
        )
        assertTrue(hookTriggeredB)
        assertEquals(
            listOf(DecodedImage::class),
            registryB.getRegisteredResourceClasses(
                RealCustomModel::class,
                Any::class,
                DisplayResult::class,
            ),
        )
    }

    @Test
    public fun concurrentDagTypeHierarchyLearningNeverLeavesPoisonedResourceClassCache338() =
        runTest {
            withContext(Dispatchers.Default) {
                repeat(CONCURRENT_REGISTRY_ITERATIONS) { iteration ->
                    val registry =
                        CoreRegistry(DagTypeHierarchy(seedBuiltins = true)).apply {
                            append(
                                CustomModelContract::class,
                                RealCustomStreamPayload::class,
                                object :
                                    CoreModelLoaderFactory<
                                        CustomModelContract,
                                        RealCustomStreamPayload,
                                    > {
                                    override fun build(
                                        multiFactory: CoreMultiModelLoaderFactory
                                    ): CoreModelLoader<
                                        CustomModelContract,
                                        RealCustomStreamPayload,
                                    > =
                                        object :
                                            CoreModelLoader<
                                                CustomModelContract,
                                                RealCustomStreamPayload,
                                            > {
                                            override fun buildLoadData(
                                                model: CustomModelContract,
                                                width: Int,
                                                height: Int,
                                                options: CoreOptions,
                                            ): CoreModelLoader.LoadData<RealCustomStreamPayload>? =
                                                null

                                            override fun handles(
                                                model: CustomModelContract
                                            ): Boolean = true
                                        }

                                    override fun teardown() = Unit
                                },
                            )
                            append(
                                UnseededDecoderPayload::class,
                                DecodedImage::class,
                                object : CoreResourceDecoder<UnseededDecoderPayload, DecodedImage> {
                                    override fun handles(
                                        source: UnseededDecoderPayload,
                                        options: CoreOptions,
                                    ): Boolean = true

                                    override fun decode(
                                        source: UnseededDecoderPayload,
                                        width: Int,
                                        height: Int,
                                        options: CoreOptions,
                                    ): CoreResource<DecodedImage> =
                                        SimpleResource(DecodedImage::class, DecodedImage("ok"))
                                },
                            )
                            register(DecodedImage::class, DisplayResult::class, displayTranscoder())
                        }

                    coroutineScope {
                        repeat(3) {
                            launch {
                                repeat(16) {
                                    registry.getRegisteredResourceClasses(
                                        RealCustomModel::class,
                                        Any::class,
                                        DisplayResult::class,
                                    )
                                }
                            }
                        }
                        launch { registry.getModelLoaders(RealCustomModel("m-$iteration")) }
                        launch {
                            registry.learnDataSubtypesIfMutable(
                                RealCustomStreamPayload("d-$iteration")
                            )
                        }
                    }

                    assertEquals(
                        listOf(DecodedImage::class),
                        registry.getRegisteredResourceClasses(
                            RealCustomModel::class,
                            Any::class,
                            DisplayResult::class,
                        ),
                    )
                }
            }
        }

    private companion object {
        private const val CONCURRENT_REGISTRY_ITERATIONS = 25
    }

    private class SimpleResource<Z : Any>(
        override val resourceClass: KClass<Z>,
        private val value: Z,
    ) : CoreResource<Z> {
        override fun get(): Z = value

        override val size: Int = 1

        override fun recycle() = Unit
    }
}
