package com.bumptech.glide.ktor

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.CoreRegistry
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideCoreModule
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.concurrent.AtomicInt
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.model.CoreGlideUrl
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.request.RequestConfig
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.plugins.cookies.AcceptAllCookiesStorage
import io.ktor.client.plugins.cookies.CookiesStorage
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.http.Cookie
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import okio.BufferedSource

public class GlideKtorIntegrationTest {
    private class ByteArrayResource(private val bytes: ByteArray) : CoreResource<ByteArray> {
        override val resourceClass: KClass<ByteArray> = ByteArray::class

        override val size: Int = bytes.size

        override fun get(): ByteArray = bytes

        override fun recycle() {
            // No-op for test byte array resource.
        }
    }

    private class BufferedSourceToByteArrayDecoder :
        CoreResourceDecoder<BufferedSource, ByteArray> {
        override fun handles(source: BufferedSource, options: CoreOptions): Boolean = true

        override fun decode(
            source: BufferedSource,
            width: Int,
            height: Int,
            options: CoreOptions,
        ): CoreResource<ByteArray> = ByteArrayResource(source.readByteArray())
    }

    private class FailingStubUrlLoaderFactory :
        CoreModelLoaderFactory<CoreGlideUrl, BufferedSource> {
        var tornDown: Boolean = false
            private set

        override fun build(
            multiFactory: CoreMultiModelLoaderFactory
        ): CoreModelLoader<CoreGlideUrl, BufferedSource> =
            object : CoreModelLoader<CoreGlideUrl, BufferedSource> {
                override fun handles(model: CoreGlideUrl): Boolean = true

                override fun buildLoadData(
                    model: CoreGlideUrl,
                    width: Int,
                    height: Int,
                    options: CoreOptions,
                ): CoreModelLoader.LoadData<BufferedSource> =
                    CoreModelLoader.LoadData(
                        sourceKey = model,
                        fetcher =
                            object : CoreDataFetcher<BufferedSource> {
                                override val dataClass: KClass<BufferedSource> =
                                    BufferedSource::class
                                override val dataSource: CoreDataSource = CoreDataSource.REMOTE

                                override fun loadData(
                                    priority: CorePriority,
                                    callback: CoreDataFetcher.DataCallback<in BufferedSource>,
                                ) {
                                    callback.onLoadFailed(
                                        IllegalStateException("Stub loader should be replaced!")
                                    )
                                }

                                override fun cleanup() = Unit

                                override fun cancel() = Unit
                            },
                    )
            }

        override fun teardown() {
            tornDown = true
        }
    }

    private suspend fun GlideCore.executeRemoteBytes(model: Any): ByteArray {
        val result =
            execute(
                ImageRequest(
                    model = model,
                    transcodeClass = ByteArray::class,
                    config =
                        RequestConfig.builder()
                            .diskCacheStrategy(CoreDiskCacheStrategy.NONE)
                            .build(),
                )
            )
        val success = assertIs<GlideResult.Success<ByteArray>>(result)
        return try {
            assertEquals(CoreDataSource.REMOTE, success.dataSource)
            success.value
        } finally {
            success.release()
        }
    }

    @Test
    public fun installKtor_loadsCoreGlideUrlAndStringUrlEndToEndThroughCoreEngine() = runTest {
        val urlBytes = "from-core-glide-url".encodeToByteArray()
        val stringBytes = "from-string-url".encodeToByteArray()
        val requestCount = AtomicInt(0)
        val mockClient =
            HttpClient(
                MockEngine { request ->
                    requestCount.incrementAndGet()
                    when (request.url.encodedPath) {
                        "/glide-url.png" -> respond(content = urlBytes, status = HttpStatusCode.OK)
                        "/string-url.png" ->
                            respond(content = stringBytes, status = HttpStatusCode.OK)
                        else -> respond(content = "missing", status = HttpStatusCode.NotFound)
                    }
                }
            )

        val core =
            GlideCore.Builder()
                .installKtor(mockClient)
                .components {
                    append(
                        BufferedSource::class,
                        ByteArray::class,
                        BufferedSourceToByteArrayDecoder(),
                    )
                }
                .build()
        try {
            assertContentEquals(
                urlBytes,
                core.executeRemoteBytes(CoreGlideUrl("https://cdn.example.com/glide-url.png")),
            )
            assertContentEquals(
                stringBytes,
                core.executeRemoteBytes("https://cdn.example.com/string-url.png"),
            )
            assertEquals(2, requestCount.value)
        } finally {
            core.shutdown()
            mockClient.close()
        }
    }

    @Test
    public fun installKtor_replacesDefaultModuleLoaderRegardlessOfBuilderOrder() = runTest {
        val expected = "ktor-replaced-default".encodeToByteArray()
        val mockClient =
            HttpClient(MockEngine { respond(content = expected, status = HttpStatusCode.OK) })
        val stubFactory = FailingStubUrlLoaderFactory()
        val defaultsModule =
            object : GlideCoreModule {
                override fun registerComponents(core: GlideCore, registry: CoreRegistry) {
                    registry.append(CoreGlideUrl::class, BufferedSource::class, stubFactory)
                }
            }

        // Register installKtor BEFORE the module that appends the default loader.
        val core =
            GlideCore.Builder()
                .installKtor(mockClient)
                .registerModule(defaultsModule)
                .components {
                    append(
                        BufferedSource::class,
                        ByteArray::class,
                        BufferedSourceToByteArrayDecoder(),
                    )
                }
                .build()
        try {
            assertTrue(stubFactory.tornDown)
            val result =
                core.execute(
                    ImageRequest(
                        model = CoreGlideUrl("https://cdn.example.com/order.png"),
                        transcodeClass = ByteArray::class,
                        config =
                            RequestConfig.builder()
                                .diskCacheStrategy(CoreDiskCacheStrategy.NONE)
                                .build(),
                    )
                )
            val success = assertIs<GlideResult.Success<ByteArray>>(result)
            try {
                assertContentEquals(expected, success.value)
            } finally {
                success.release()
            }
        } finally {
            core.shutdown()
            mockClient.close()
        }
    }

    @Test
    public fun shutdown_defaultCloseClientFalse_keepsCallerClientActive() = runTest {
        val mockClient =
            HttpClient(MockEngine { respond(content = byteArrayOf(1), status = HttpStatusCode.OK) })
        val core = GlideCore.Builder().installKtor(mockClient).build()
        assertTrue(mockClient.coroutineContext[Job]?.isActive == true)

        core.shutdown()

        assertTrue(mockClient.coroutineContext[Job]?.isActive == true)
        mockClient.close()
        assertFalse(mockClient.coroutineContext[Job]?.isActive == true)
    }

    @Test
    public fun shutdown_closeClientOnShutdownTrue_closesCallerClient() = runTest {
        val mockClient =
            HttpClient(MockEngine { respond(content = byteArrayOf(1), status = HttpStatusCode.OK) })
        val core =
            GlideCore.Builder()
                .installKtor(httpClient = mockClient, closeClientOnShutdown = true)
                .build()
        assertTrue(mockClient.coroutineContext[Job]?.isActive == true)

        core.shutdown()

        assertFalse(mockClient.coroutineContext[Job]?.isActive == true)
    }

    @Test
    public fun loaderTeardownAndClientCancel_duringInFlightCoreExecute_failCleanlyWithoutHanging() =
        runTest {
            val started = CompletableDeferred<Unit>()
            val mockClient =
                HttpClient(
                    MockEngine {
                        started.complete(Unit)
                        awaitCancellation()
                    }
                )
            val factory = KtorUrlLoader.Factory(mockClient)
            val core =
                GlideCore.Builder()
                    .components {
                        replace(CoreGlideUrl::class, BufferedSource::class, factory)
                        append(
                            BufferedSource::class,
                            ByteArray::class,
                            BufferedSourceToByteArrayDecoder(),
                        )
                    }
                    .build()
            try {
                val deferred = async {
                    core.execute(
                        ImageRequest(
                            model = CoreGlideUrl("https://cdn.example.com/slow.png"),
                            transcodeClass = ByteArray::class,
                            config =
                                RequestConfig.builder()
                                    .diskCacheStrategy(CoreDiskCacheStrategy.NONE)
                                    .build(),
                        )
                    )
                }
                started.await()
                factory.teardown()
                assertIs<GlideResult.Failure>(deferred.await())
                assertTrue(mockClient.coroutineContext[Job]?.isActive == true)

                // Subsequent load after teardown also fails immediately instead of hanging.
                val postTeardown =
                    core.execute(
                        ImageRequest(
                            model = CoreGlideUrl("https://cdn.example.com/after-teardown.png"),
                            transcodeClass = ByteArray::class,
                            config =
                                RequestConfig.builder()
                                    .diskCacheStrategy(CoreDiskCacheStrategy.NONE)
                                    .build(),
                        )
                    )
                assertIs<GlideResult.Failure>(postTeardown)
            } finally {
                core.shutdown()
                mockClient.close()
            }
        }

    @Test
    public fun installKtor_clientCancelDuringInFlightCoreExecute_failsCleanlyWithoutHanging() =
        runTest {
            val started = CompletableDeferred<Unit>()
            val mockClient =
                HttpClient(
                    MockEngine {
                        started.complete(Unit)
                        awaitCancellation()
                    }
                )
            val core =
                GlideCore.Builder()
                    .installKtor(mockClient)
                    .components {
                        append(
                            BufferedSource::class,
                            ByteArray::class,
                            BufferedSourceToByteArrayDecoder(),
                        )
                    }
                    .build()
            try {
                val deferred = async {
                    core.execute(
                        ImageRequest(
                            model = CoreGlideUrl("https://cdn.example.com/client-cancel.png"),
                            transcodeClass = ByteArray::class,
                            config =
                                RequestConfig.builder()
                                    .diskCacheStrategy(CoreDiskCacheStrategy.NONE)
                                    .build(),
                        )
                    )
                }
                started.await()
                mockClient.cancel()
                assertIs<GlideResult.Failure>(deferred.await())
            } finally {
                core.shutdown()
                mockClient.close()
            }
        }

    @Test
    public fun shutdown_defaultCloseClientFalse_preservesCallerPluginsAndCookiesStorage() =
        runTest {
            var storageClosed = false
            val delegate = AcceptAllCookiesStorage()
            val trackingStorage =
                object : CookiesStorage {
                    override suspend fun get(requestUrl: Url) = delegate.get(requestUrl)

                    override suspend fun addCookie(requestUrl: Url, cookie: Cookie) =
                        delegate.addCookie(requestUrl, cookie)

                    override fun close() {
                        storageClosed = true
                        delegate.close()
                    }
                }
            var pluginClosed = false
            val trackerPlugin =
                createClientPlugin("ShutdownTracker") { onClose { pluginClosed = true } }
            val mockClient =
                HttpClient(
                    MockEngine { respond(content = byteArrayOf(1), status = HttpStatusCode.OK) }
                ) {
                    install(HttpCookies) { storage = trackingStorage }
                    install(trackerPlugin)
                }
            val core =
                GlideCore.Builder()
                    .installKtor(mockClient)
                    .components {
                        append(
                            BufferedSource::class,
                            ByteArray::class,
                            BufferedSourceToByteArrayDecoder(),
                        )
                    }
                    .build()
            try {
                assertContentEquals(
                    byteArrayOf(1),
                    core.executeRemoteBytes("https://cdn.example.com/item.png"),
                )
                core.shutdown()
                assertFalse(storageClosed)
                assertFalse(pluginClosed)
                assertTrue(mockClient.coroutineContext[Job]?.isActive == true)
            } finally {
                mockClient.close()
                assertTrue(storageClosed)
                assertTrue(pluginClosed)
            }
        }
}
