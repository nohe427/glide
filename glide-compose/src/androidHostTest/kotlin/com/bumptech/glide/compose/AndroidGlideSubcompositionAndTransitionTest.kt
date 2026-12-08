@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.bumptech.glide.compose

import com.bumptech.glide.compose.test.TestPlatformImageFactory
import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.executor.GlideDispatchers
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ANDROID_ROBOLECTRIC_SDK])
class AndroidGlideSubcompositionAndTransitionTest : GlideSubcompositionAndTransitionTest() {
    @Test
    fun defaultImageToPainterRendersRealPlatformImagesAcrossAsyncAndSyncMemoryHit() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val core = createAndroidWiringPlatformCore(dispatcher)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED)
        try {
            val manager = GlideRequestManager(core)
            val model = AndroidWiringImageModel(id = "wiring-android-1", argb = ANDROID_RED)
            val asyncPainter =
                GlidePainter(
                    requestBuilder = manager.load(model).override(ANDROID_WIRING_SIZE),
                    size = ImmediateGlideSize(GlideSize(ANDROID_WIRING_SIZE, ANDROID_WIRING_SIZE)),
                    scope = scope,
                    lifecycleState = lifecycleState,
                )
            asyncPainter.onRemembered()
            advanceUntilIdle()

            assertEquals(GlidePainterStatus.SUCCEEDED, asyncPainter.status)
            assertFalse(asyncPainter.activeDelegatePainter is EmptyPlatformImagePainter)
            assertNotNull(asyncPainter.currentImage)
            asyncPainter.onForgotten()
            advanceUntilIdle()

            val hitPainter =
                GlidePainter(
                    requestBuilder = manager.load(model).override(ANDROID_WIRING_SIZE),
                    size = ImmediateGlideSize(GlideSize(ANDROID_WIRING_SIZE, ANDROID_WIRING_SIZE)),
                    scope = scope,
                    lifecycleState = lifecycleState,
                )
            hitPainter.onRemembered()
            assertEquals(GlidePainterStatus.SUCCEEDED, hitPainter.status)
            val hitSuccess = assertIs<RequestState.Success>(hitPainter.requestState)
            assertEquals(CoreDataSource.MEMORY_CACHE, hitSuccess.dataSource)
            assertFalse(hitPainter.activeDelegatePainter is EmptyPlatformImagePainter)
            hitPainter.onForgotten()
        } finally {
            scope.coroutineContext[Job]?.cancel()
            core.shutdown()
        }
    }
}

private data class AndroidWiringImageModel(val id: String, val argb: Int)

private fun createAndroidWiringPlatformCore(dispatcher: TestDispatcher): GlideCore =
    GlideCore.Builder()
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
            append(
                AndroidWiringImageModel::class,
                AndroidWiringImageModel::class,
                object : CoreModelLoaderFactory<AndroidWiringImageModel, AndroidWiringImageModel> {
                    override fun build(
                        multiFactory: CoreMultiModelLoaderFactory
                    ): CoreModelLoader<AndroidWiringImageModel, AndroidWiringImageModel> =
                        object : CoreModelLoader<AndroidWiringImageModel, AndroidWiringImageModel> {
                            override fun handles(model: AndroidWiringImageModel): Boolean = true

                            override fun buildLoadData(
                                model: AndroidWiringImageModel,
                                width: Int,
                                height: Int,
                                options: CoreOptions,
                            ): CoreModelLoader.LoadData<AndroidWiringImageModel> =
                                CoreModelLoader.LoadData(
                                    sourceKey = CoreObjectKey(model),
                                    fetcher =
                                        object : CoreDataFetcher<AndroidWiringImageModel> {
                                            override val dataClass:
                                                KClass<AndroidWiringImageModel> =
                                                AndroidWiringImageModel::class
                                            override val dataSource: CoreDataSource =
                                                CoreDataSource.LOCAL

                                            override fun loadData(
                                                priority: CorePriority,
                                                callback:
                                                    CoreDataFetcher.DataCallback<
                                                        in AndroidWiringImageModel
                                                    >,
                                            ) {
                                                callback.onDataReady(model)
                                            }

                                            override fun cleanup() = Unit

                                            override fun cancel() = Unit
                                        },
                                )
                        }

                    override fun teardown() = Unit
                },
            )
            append(
                AndroidWiringImageModel::class,
                PlatformImage::class,
                object : CoreResourceDecoder<AndroidWiringImageModel, PlatformImage> {
                    override fun handles(
                        source: AndroidWiringImageModel,
                        options: CoreOptions,
                    ): Boolean = true

                    override fun decode(
                        source: AndroidWiringImageModel,
                        width: Int,
                        height: Int,
                        options: CoreOptions,
                    ): CoreResource<PlatformImage> {
                        val image =
                            TestPlatformImageFactory.createSolid(
                                width = ANDROID_WIRING_SIZE,
                                height = ANDROID_WIRING_SIZE,
                                argb = source.argb,
                            )
                        return object : CoreResource<PlatformImage> {
                            override val resourceClass: KClass<PlatformImage> = PlatformImage::class
                            override val size: Int = image.byteSize

                            override fun get(): PlatformImage = image

                            override fun recycle() = Unit
                        }
                    }
                },
            )
        }
        .build()

private const val ANDROID_ROBOLECTRIC_SDK = 34
private const val ANDROID_WIRING_SIZE = 4
private const val ANDROID_RED = 0xFFFF0000.toInt()
