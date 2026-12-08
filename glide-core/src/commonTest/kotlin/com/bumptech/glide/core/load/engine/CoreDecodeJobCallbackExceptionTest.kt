package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.CoreRegistry
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreEncodeStrategy
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.CoreResourceEncoder
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.engine.cache.CoreDiskCache
import com.bumptech.glide.core.load.engine.executor.GlideDispatchers
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.load.resource.transcode.CoreResourceTranscoder
import com.bumptech.glide.core.signature.CoreEmptySignature
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import okio.BufferedSink

@OptIn(ExperimentalCoroutinesApi::class)
public class CoreDecodeJobCallbackExceptionTest {
    private class TrackedStringResource(private val text: String) : CoreResource<String> {
        var recycled: Boolean = false
            private set

        override val resourceClass: KClass<String> = String::class

        override fun get(): String = text

        override val size: Int = text.length

        override fun recycle() {
            recycled = true
        }
    }

    private class CustomDisplay(val text: String)

    private class WrappedDisplayResource(private val delegate: CoreResource<String>) :
        CoreResource<CustomDisplay> {
        var recycled: Boolean = false
            private set

        override val resourceClass: KClass<CustomDisplay> = CustomDisplay::class

        override fun get(): CustomDisplay = CustomDisplay("wrapped:${delegate.get()}")

        override val size: Int = delegate.size

        override fun recycle() {
            recycled = true
            delegate.recycle()
        }
    }

    @Test
    @Suppress("LongMethod")
    public fun notifyCompleteThrowingCoreCallbackExceptionUnlocksDeferredEncodeResource300() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
            var diskPutCalls = 0
            val diskCache =
                object : CoreDiskCache {
                    override suspend fun get(key: CoreKey): CoreDiskCache.Snapshot? = null

                    override suspend fun put(
                        key: CoreKey,
                        writer: suspend (BufferedSink) -> Boolean,
                    ) {
                        diskPutCalls++
                    }

                    override suspend fun delete(key: CoreKey) = Unit

                    override suspend fun clear() = Unit
                }

            suspend fun runCase(
                recycleInsideThrowingCallback: Boolean,
                useCustomTranscoder: Boolean,
            ) {
                lateinit var decodedResource: TrackedStringResource
                var deliveredResource: CoreResource<*>? = null
                var transcodedWrapper: WrappedDisplayResource? = null
                val registry =
                    createTestRegistry(
                        onDecoded = { decodedResource = it },
                        useCustomTranscoder = useCustomTranscoder,
                        onTranscoded = { transcodedWrapper = it },
                    )

                val transcodeClass =
                    if (useCustomTranscoder) CustomDisplay::class else String::class
                val helper =
                    CoreDecodeHelper(
                        registry = registry,
                        model = "m-300-$recycleInsideThrowingCallback-$useCustomTranscoder",
                        signature = CoreEmptySignature,
                        width = 32,
                        height = 32,
                        resourceClass = Any::class,
                        transcodeClass = transcodeClass,
                        transformations = emptyMap(),
                        options = CoreOptions(),
                        diskCacheStrategy = CoreDiskCacheStrategy.RESOURCE,
                        diskCache = diskCache,
                        isTransformationRequired = false,
                        isScaleOnlyOrNoTransform = true,
                        priority = CorePriority.NORMAL,
                    )

                @Suppress("UNCHECKED_CAST")
                val job =
                    CoreDecodeJob(
                        decodeHelper = helper as CoreDecodeHelper<Any>,
                        dispatchers = dispatchers,
                        engineKey = CoreObjectKey("k-300-$recycleInsideThrowingCallback"),
                        onlyRetrieveFromCache = false,
                        useUnlimitedSourcePool = false,
                        useAnimationPool = false,
                        callback =
                            object : CoreDecodeJob.Callback<Any> {
                                override fun onResourceReady(
                                    resource: CoreResource<Any>,
                                    dataSource: CoreDataSource,
                                    isLoadedFromAlternateCacheKey: Boolean,
                                ) {
                                    deliveredResource = resource
                                    if (recycleInsideThrowingCallback) {
                                        resource.recycle()
                                    }
                                    throw CoreCallbackException(IllegalStateException("cb boom"))
                                }

                                override fun onLoadFailed(e: CoreGlideException) {
                                    throw AssertionError("Unexpected onLoadFailed: $e")
                                }
                            },
                    )

                assertFailsWith<CoreCallbackException> { job.run() }

                if (recycleInsideThrowingCallback) {
                    assertTrue(
                        decodedResource.recycled,
                        "CoreLockedResource must unlock and recycle decodedResource after throw",
                    )
                } else {
                    assertFalse(decodedResource.recycled)
                    assertNotNull(deliveredResource).recycle()
                    assertTrue(
                        decodedResource.recycled,
                        "Deferred recycle after CoreCallbackException must not stay locked",
                    )
                }
                if (useCustomTranscoder) {
                    assertTrue(assertNotNull(transcodedWrapper).recycled)
                }
            }

            runCase(recycleInsideThrowingCallback = true, useCustomTranscoder = false)
            runCase(recycleInsideThrowingCallback = false, useCustomTranscoder = false)
            runCase(recycleInsideThrowingCallback = true, useCustomTranscoder = true)
            runCase(recycleInsideThrowingCallback = false, useCustomTranscoder = true)
            assertEquals(0, diskPutCalls)
        }

    private fun createTestRegistry(
        onDecoded: (TrackedStringResource) -> Unit,
        useCustomTranscoder: Boolean,
        onTranscoded: (WrappedDisplayResource) -> Unit,
    ): CoreRegistry =
        CoreRegistry().apply {
            append(
                String::class,
                ByteArray::class,
                object : CoreModelLoaderFactory<String, ByteArray> {
                    override fun build(
                        multiFactory: CoreMultiModelLoaderFactory
                    ): CoreModelLoader<String, ByteArray> =
                        object : CoreModelLoader<String, ByteArray> {
                            override fun buildLoadData(
                                model: String,
                                width: Int,
                                height: Int,
                                options: CoreOptions,
                            ): CoreModelLoader.LoadData<ByteArray> =
                                CoreModelLoader.LoadData(
                                    CoreObjectKey(model),
                                    object : CoreDataFetcher<ByteArray> {
                                        override fun loadData(
                                            priority: CorePriority,
                                            callback: CoreDataFetcher.DataCallback<in ByteArray>,
                                        ) = callback.onDataReady("payload".encodeToByteArray())

                                        override fun cleanup() = Unit

                                        override fun cancel() = Unit

                                        override val dataClass: KClass<ByteArray> = ByteArray::class

                                        override val dataSource: CoreDataSource =
                                            CoreDataSource.LOCAL
                                    },
                                )

                            override fun handles(model: String): Boolean = true
                        }

                    override fun teardown() = Unit
                },
            )
            append(
                ByteArray::class,
                String::class,
                object : CoreResourceDecoder<ByteArray, String> {
                    override fun handles(source: ByteArray, options: CoreOptions): Boolean = true

                    override fun decode(
                        source: ByteArray,
                        width: Int,
                        height: Int,
                        options: CoreOptions,
                    ): CoreResource<String> =
                        TrackedStringResource(source.decodeToString()).also(onDecoded)
                },
            )
            append(
                String::class,
                object : CoreResourceEncoder<String> {
                    override fun getEncodeStrategy(options: CoreOptions): CoreEncodeStrategy =
                        CoreEncodeStrategy.TRANSFORMED

                    override fun encode(
                        data: CoreResource<String>,
                        sink: BufferedSink,
                        options: CoreOptions,
                    ): Boolean {
                        sink.writeUtf8(data.get())
                        return true
                    }
                },
            )
            if (useCustomTranscoder) {
                register(
                    String::class,
                    CustomDisplay::class,
                    object : CoreResourceTranscoder<String, CustomDisplay> {
                        override fun transcode(
                            toTranscode: CoreResource<String>,
                            options: CoreOptions,
                        ): CoreResource<CustomDisplay> =
                            WrappedDisplayResource(toTranscode).also(onTranscoded)
                    },
                )
            }
        }
}
