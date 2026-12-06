package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.CoreRegistry
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.CoreSuspendResourceDecoder
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield

public class CoreSuspendResourceDecoderTest {
    private class SimpleResource(private val value: String) : CoreResource<String> {
        override val resourceClass: KClass<String> = String::class

        override fun get(): String = value

        override val size: Int = value.length

        override fun recycle() {
            // No-op test stub.
        }
    }

    private fun registerStringSource(registry: CoreRegistry) {
        registry.append(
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
                                sourceKey = CoreObjectKey(model),
                                fetcher =
                                    object : CoreDataFetcher<ByteArray> {
                                        override fun loadData(
                                            priority: com.bumptech.glide.core.CorePriority,
                                            callback: CoreDataFetcher.DataCallback<in ByteArray>,
                                        ) {
                                            callback.onDataReady(model.encodeToByteArray())
                                        }

                                        override fun cleanup() {
                                            // No-op test stub.
                                        }

                                        override fun cancel() {
                                            // No-op test stub.
                                        }

                                        override val dataClass: KClass<ByteArray> = ByteArray::class

                                        override val dataSource: CoreDataSource =
                                            CoreDataSource.LOCAL
                                    },
                            )

                        override fun handles(model: String): Boolean = true
                    }

                override fun teardown() {
                    // No-op test stub.
                }
            },
        )
    }

    @Test
    public fun suspendDecoderDecodesAsynchronouslyAndFallbackWorksOnNonCancellationFailure() =
        runTest {
            val failingSuspendDecoder =
                object : CoreSuspendResourceDecoder<ByteArray, String> {
                    override fun handles(source: ByteArray, options: CoreOptions): Boolean = true

                    override suspend fun decodeSuspending(
                        source: ByteArray,
                        width: Int,
                        height: Int,
                        options: CoreOptions,
                    ): CoreResource<String>? {
                        yield()
                        throw IllegalStateException("first decoder failed")
                    }
                }
            val succeedingSuspendDecoder =
                object : CoreSuspendResourceDecoder<ByteArray, String> {
                    override fun handles(source: ByteArray, options: CoreOptions): Boolean = true

                    override suspend fun decodeSuspending(
                        source: ByteArray,
                        width: Int,
                        height: Int,
                        options: CoreOptions,
                    ): CoreResource<String> {
                        yield()
                        return SimpleResource("decoded:${source.decodeToString()}")
                    }
                }

            // Calling synchronous decode() directly throws UnsupportedOperationException.
            assertFailsWith<UnsupportedOperationException> {
                succeedingSuspendDecoder.decode(ByteArray(0), 10, 10, CoreOptions())
            }

            val core =
                GlideCore.Builder()
                    .components {
                        registerStringSource(this)
                        append(ByteArray::class, String::class, failingSuspendDecoder)
                        append(ByteArray::class, String::class, succeedingSuspendDecoder)
                    }
                    .build()
            try {
                val result = core.execute(ImageRequest("hello", String::class))
                val success = assertIs<GlideResult.Success<String>>(result)
                assertEquals("decoded:hello", success.value)
                success.release()
            } finally {
                core.shutdown()
            }
        }

    @Test
    public fun suspendDecoderPropagatesCancellationExceptionWithoutSwallowing() = runTest {
        val started = CompletableDeferred<Unit>()
        val neverFinishes = CompletableDeferred<Unit>()
        var fallbackInvoked = false

        val cancellingDecoder =
            object : CoreSuspendResourceDecoder<ByteArray, String> {
                override fun handles(source: ByteArray, options: CoreOptions): Boolean = true

                override suspend fun decodeSuspending(
                    source: ByteArray,
                    width: Int,
                    height: Int,
                    options: CoreOptions,
                ): CoreResource<String>? {
                    started.complete(Unit)
                    neverFinishes.await()
                    return null
                }
            }
        val fallbackDecoder =
            object : CoreResourceDecoder<ByteArray, String> {
                override fun handles(source: ByteArray, options: CoreOptions): Boolean {
                    fallbackInvoked = true
                    return true
                }

                override fun decode(
                    source: ByteArray,
                    width: Int,
                    height: Int,
                    options: CoreOptions,
                ): CoreResource<String> = SimpleResource("fallback")
            }

        val core =
            GlideCore.Builder()
                .components {
                    registerStringSource(this)
                    append(ByteArray::class, String::class, cancellingDecoder)
                    append(ByteArray::class, String::class, fallbackDecoder)
                }
                .build()
        try {
            val job = async { core.execute(ImageRequest("cancel-me", String::class)) }
            started.await()
            job.cancel()
            assertFailsWith<CancellationException> { job.await() }
            assertEquals(false, fallbackInvoked)
        } finally {
            core.shutdown()
        }
    }
}
