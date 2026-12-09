@file:OptIn(InternalGlideApi::class, ExperimentGlideFlows::class, ExperimentalCoroutinesApi::class)

package com.bumptech.glide.integration.ktx

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.onIdle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bumptech.glide.Glide
import com.bumptech.glide.GlideBuilder
import com.bumptech.glide.RequestBuilder
import com.bumptech.glide.RequestManager
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.Key
import com.bumptech.glide.load.Options
import com.bumptech.glide.load.ResourceDecoder
import com.bumptech.glide.load.data.DataFetcher
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.load.engine.Resource as GlideEngineResource
import com.bumptech.glide.load.engine.cache.MemoryCache
import com.bumptech.glide.load.engine.executor.GlideExecutor
import com.bumptech.glide.load.engine.executor.GlideIdlingResources
import com.bumptech.glide.load.model.ModelLoader
import com.bumptech.glide.load.model.ModelLoaderFactory
import com.bumptech.glide.load.model.MultiModelLoaderFactory
import com.bumptech.glide.load.resource.drawable.DrawableResource
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.SizeReadyCallback
import com.bumptech.glide.request.target.Target
import com.bumptech.glide.signature.ObjectKey
import com.google.common.truth.Correspondence
import com.google.common.truth.IterableSubject
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.InputStream
import java.lang.RuntimeException
import java.util.Collections
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.reflect.KClass
import kotlin.test.assertFailsWith
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

// newFile throws IOException, which triggers this warning even though there's no reasonable
// alternative :/.
@Suppress("BlockingMethodInNonBlockingContext", "LargeClass", "RedundantSuppression")
@RunWith(AndroidJUnit4::class)
class FlowsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    @get:Rule val temporaryFolder = TemporaryFolder()

    @Before
    fun setUp() {
        GlideIdlingResources.initGlide()
    }

    @After
    fun tearDown() {
        Glide.tearDown()
    }

    @Test
    fun flow_withPlaceholderDrawable_emitsPlaceholderDrawableFirst() = runTest {
        val placeholderDrawable = ColorDrawable(Color.RED)
        val first =
            Glide.with(context)
                .load(temporaryFolder.newFile())
                .placeholder(placeholderDrawable)
                .flow(100)
                .first()

        assertThat(first).isEqualTo(Placeholder<Drawable>(Status.RUNNING, placeholderDrawable))
    }

    @Test
    fun flow_withNoPlaceholderDrawable_emitsNullPlaceholderFirst() = runTest {
        val first = Glide.with(context).load(temporaryFolder.newFile()).flow(100).first()

        assertThat(first).isEqualTo(Placeholder<Drawable>(Status.RUNNING, placeholder = null))
    }

    @Test
    fun flow_failingNonNullModel_emitsRunningThenFailed() = runTest {
        val missingResourceId = 123
        val results = Glide.with(context).load(missingResourceId).flow(100).firstLoad().toList()

        assertThat(results)
            .containsExactly(
                Placeholder<Drawable>(Status.RUNNING, placeholder = null),
                Placeholder<Drawable>(Status.FAILED, placeholder = null),
            )
            .inOrder()
    }

    @Test
    fun flow_failingNonNullModel_whenRestartedAfterFailure_emitsSecondLoad() = runTest {
        val requestManager = Glide.with(context)
        val missingResourceId = 123

        val flow =
            requestManager
                .load(missingResourceId)
                .listener(onFailure(atMostOnce { restartAllRequestsOnNewThread(requestManager) }))
                .flow(100)

        assertThat(flow.take(4).toList())
            .comparingStatus()
            .containsExactly(Status.RUNNING, Status.FAILED, Status.RUNNING, Status.FAILED)
    }

    @Test
    fun flow_successfulNonNullModel_emitsRunningThenSuccess() = runTest {
        val results = Glide.with(context).load(newImageFile()).flow(100).firstLoad().toList()

        assertThat(results)
            .compareStatusAndType()
            .containsExactly(placeholder(Status.RUNNING), resource(Status.SUCCEEDED))
            .inOrder()
    }

    @Test
    fun flow_withNullModel_andFallbackDrawable_emitsFailureWithFallbackDrawable() = runTest {
        val fallbackDrawable = ColorDrawable(Color.BLUE)
        val first =
            Glide.with(context).load(null as Uri?).fallback(fallbackDrawable).flow(100).first()
        assertThat(first).isEqualTo(Placeholder<Drawable>(Status.FAILED, fallbackDrawable))
    }

    @Test
    fun flow_successfulNonNullModel_whenRestartedAfterSuccess_emitsSecondLoad() = runTest {
        val requestManager = Glide.with(context)

        val flow =
            requestManager
                .load(newImageFile())
                .listener(onSuccess(atMostOnce { restartAllRequestsOnNewThread(requestManager) }))
                .flow(100)

        assertThat(flow.take(4).toList())
            .comparingStatus()
            .containsExactly(
                Status.RUNNING,
                Status.SUCCEEDED,
                Status.CLEARED, // See the TODO in RequestTracker#pauseAllRequests
                Status
                    .SUCCEEDED, // The request completes from in memory, so it never goes to RUNNING
            )
    }

    @Test
    fun flow_successfulNonNullModel_oneSuccessfulThumbnail_emitsThumbnailAndMainResources() =
        runTest {
            makeGlideSingleThreadedToOrderThumbnailRequests()

            val output =
                Glide.with(context)
                    .load(newImageFile())
                    .thumbnail(Glide.with(context).load(newImageFile()))
                    .flow(100)
                    .firstLoad()
                    .toList()
            assertThat(output)
                .compareStatusAndType()
                .containsExactly(
                    placeholder(Status.RUNNING),
                    resource(Status.RUNNING),
                    resource(Status.SUCCEEDED),
                )
        }

    @Test
    fun flow_successfulNonNullModel_oneFailingThumbnail_emitMainResourceOnly() = runTest {
        makeGlideSingleThreadedToOrderThumbnailRequests()

        val missingResourceId = 123
        val output =
            Glide.with(context)
                .load(newImageFile())
                .thumbnail(Glide.with(context).load(missingResourceId))
                .flow(100)
                .firstLoad()
                .toList()
        assertThat(output)
            .compareStatusAndType()
            .containsExactly(placeholder(Status.RUNNING), resource(Status.SUCCEEDED))
    }

    @Test
    fun flow_failingNonNullModel_successfulThumbnail_emitsThumbnailWithFailedStatus() = runTest {
        makeGlideSingleThreadedToOrderThumbnailRequests()

        val missingResourceId = 123
        val output =
            Glide.with(context)
                .load(missingResourceId)
                .thumbnail(Glide.with(context).load(newImageFile()))
                .flow(100)
                .firstLoad()
                .toList()
        assertThat(output)
            .compareStatusAndType()
            .containsExactly(
                placeholder(Status.RUNNING),
                resource(Status.RUNNING),
                resource(Status.FAILED),
            )
    }

    @Test
    fun flow_failingNonNullModel_failingNonNullThumbnail_emitsRunningThenFailed() = runTest {
        makeGlideSingleThreadedToOrderThumbnailRequests()

        val missingResourceId = 123
        val output =
            Glide.with(context)
                .load(missingResourceId)
                .thumbnail(Glide.with(context).load(missingResourceId))
                .flow(100)
                .firstLoad()
                .toList()

        assertThat(output)
            .compareStatusAndType()
            .containsExactly(placeholder(Status.RUNNING), placeholder(Status.FAILED))
    }

    @Test
    fun flow_failingNonNullModel_succeedingNonNullError_emitsRunningThenSuccess() = runTest {
        makeGlideSingleThreadedToOrderThumbnailRequests()

        val missingResourceId = 123
        val output =
            Glide.with(context)
                .load(missingResourceId)
                .error(Glide.with(context).load(newImageFile()))
                .flow(100)
                .firstLoad()
                .toList()

        assertThat(output)
            .compareStatusAndType()
            .containsExactly(
                placeholder(Status.RUNNING),
                // TODO(judds): This is probably another case where resource(Status.FAILURE) is more
                //  appropriate. TO do so, we'd need to avoid passing TargetListener in
                // RequestBuilder into
                // thumbnails (and probably error request builders). That's a larger change
                resource(Status.SUCCEEDED),
            )
    }

    @Test
    fun flow_failingNonNullModel_failingNonNullError_emitsRunningThenFailure() = runTest {
        makeGlideSingleThreadedToOrderThumbnailRequests()

        val missingResourceId = 123
        val output =
            Glide.with(context)
                .load(missingResourceId)
                .error(Glide.with(context).load(missingResourceId))
                .flow(100)
                .firstLoad()
                .toList()

        assertThat(output)
            .compareStatusAndType()
            .containsExactly(placeholder(Status.RUNNING), placeholder(Status.FAILED))
    }

    @Test
    fun flow_failingNonNullModel_failingNonNullError_succeedingErrorThumbnail_emitsRunningThenRunningWithResourceThenFailureWithResource() =
        runTest {
            makeGlideSingleThreadedToOrderThumbnailRequests()

            val missingResourceId = 123
            val output =
                Glide.with(context)
                    .load(missingResourceId)
                    .error(
                        Glide.with(context)
                            .load(missingResourceId)
                            .thumbnail(Glide.with(context).load(newImageFile()))
                    )
                    .flow(100)
                    .firstLoad()
                    .toList()

            assertThat(output)
                .compareStatusAndType()
                .containsExactly(
                    placeholder(Status.RUNNING),
                    resource(Status.RUNNING),
                    resource(Status.FAILED),
                )
        }

    @Test
    fun flow_onClose_clearsTarget() = runTest {
        val inCache = AtomicReference<com.bumptech.glide.load.engine.Resource<*>?>()
        GlideIdlingResources.initGlide(
            GlideBuilder()
                .setMemoryCache(
                    object : MemoryCache {
                        override fun getCurrentSize(): Long = 0

                        override fun getMaxSize(): Long = 0

                        override fun setSizeMultiplier(multiplier: Float) {}

                        override fun remove(key: Key): com.bumptech.glide.load.engine.Resource<*>? {
                            return null
                        }

                        override fun setResourceRemovedListener(
                            listener: MemoryCache.ResourceRemovedListener
                        ) {}

                        override fun clearMemory() {}

                        override fun trimMemory(level: Int) {}

                        override fun put(
                            key: Key,
                            resource: com.bumptech.glide.load.engine.Resource<*>?,
                        ): com.bumptech.glide.load.engine.Resource<*>? {
                            inCache.set(resource)
                            return null
                        }
                    }
                )
        )
        val data = Glide.with(context).load(newImageFile()).flow(100, 100).firstLoad().toList()
        assertThat(data).isNotEmpty()
        // Glide's executor (in EngineJob's notify loop) and the coroutine race to close the
        // resource.
        // If Glide's executor wins, then the coroutine will be able to put the resource in the
        // cache,
        // but if not, the item won't be cached until after the coroutine starts back up.
        onIdle()
        assertThat(inCache.get()).isNotNull()
    }

    @Test
    fun flow_withOverrideSize_andProvidedSize_prefersOverrideSize() = runTest {
        val requestedSizeReference = registerSizeCapturingFakeModelLoader()

        Glide.with(context).load(FakeModel()).override(50, 60).flow(200, 100).firstLoad().toList()

        assertThat(requestedSizeReference.get()).isEqualTo(Size(50, 60))
    }

    @Test
    fun flow_withOnlyProvidedSize_usesProvidedSize() = runTest {
        val requestedSizeReference = registerSizeCapturingFakeModelLoader()

        Glide.with(context).load(FakeModel()).flow(100, 200).firstLoad().toList()

        assertThat(requestedSizeReference.get()).isEqualTo(Size(100, 200))
    }

    @Test
    fun flow_withOnlySingleDimension_usesProvidedSize() = runTest {
        val requestedSizeReference = registerSizeCapturingFakeModelLoader()

        Glide.with(context).load(FakeModel()).flow(150).firstLoad().toList()

        assertThat(requestedSizeReference.get()).isEqualTo(Size(150, 150))
    }

    @Test
    fun flow_withSizeOriginal_usesSizeOriginal() = runTest {
        val requestedSizeReference = registerSizeCapturingFakeModelLoader()

        Glide.with(context)
            .load(FakeModel())
            .flow(Target.SIZE_ORIGINAL, Target.SIZE_ORIGINAL)
            .firstLoad()
            .toList()

        assertThat(requestedSizeReference.get())
            .isEqualTo(Size(Target.SIZE_ORIGINAL, Target.SIZE_ORIGINAL))
    }

    @Test
    fun flow_withSizeOriginalOverride_concreteProvidedSize_usesSizeOriginal() = runTest {
        val requestedSizeReference = registerSizeCapturingFakeModelLoader()

        Glide.with(context)
            .load(FakeModel())
            .override(Target.SIZE_ORIGINAL, Target.SIZE_ORIGINAL)
            .flow(200, 300)
            .firstLoad()
            .toList()

        assertThat(requestedSizeReference.get())
            .isEqualTo(Size(Target.SIZE_ORIGINAL, Target.SIZE_ORIGINAL))
    }

    @Test
    fun flow_withConcreteOverride_sizeOriginalProvidedSize_usesConcreteSize() = runTest {
        val requestedSizeReference = registerSizeCapturingFakeModelLoader()

        Glide.with(context)
            .load(FakeModel())
            .override(200, 300)
            .flow(Target.SIZE_ORIGINAL, Target.SIZE_ORIGINAL)
            .firstLoad()
            .toList()

        assertThat(requestedSizeReference.get()).isEqualTo(Size(200, 300))
    }

    @Test
    fun flow_withThumbnailWithOverrideSize_usesOverrideSizeForThumbnail() = runTest {
        makeGlideSingleThreadedToOrderThumbnailRequests()

        val requestedSizeReference = registerSizeCapturingFakeModelLoader()

        Glide.with(context)
            .load(newImageFile())
            .thumbnail(Glide.with(context).load(FakeModel()).override(100, 200))
            .flow(Target.SIZE_ORIGINAL)
            .firstLoad()
            .toList()

        assertThat(requestedSizeReference.get()).isEqualTo(Size(100, 200))
    }

    @Test
    fun flow_withThumbnailWithoutOverrideSize_usesProvidedSizeForThumbnail() = runTest {
        makeGlideSingleThreadedToOrderThumbnailRequests()
        val requestedSizeReference = registerSizeCapturingFakeModelLoader()

        Glide.with(context)
            .load(newImageFile())
            .thumbnail(Glide.with(context).load(FakeModel()))
            .flow(300, 400)
            .firstLoad()
            .toList()

        assertThat(requestedSizeReference.get()).isEqualTo(Size(300, 400))
    }

    @Test
    fun flow_withInvalidProvidedWith_throws() = runTest {
        val missingResourceId = 123
        val requestBuilder = Glide.with(context).load(missingResourceId)

        assertFailsWith<IllegalArgumentException> { requestBuilder.flow(-100, 100) }
    }

    @Test
    fun flow_withInvalidProvidedHeight_throws() {
        val missingResourceId = 123
        val requestBuilder = Glide.with(context).load(missingResourceId)

        assertFailsWith<IllegalArgumentException> { requestBuilder.flow(100, -100) }
    }

    @Test
    fun flow_withAsyncSize_immediatelyEmitsPlaceholder() = runTest {
        val placeholder = ColorDrawable(Color.GREEN)

        val missingResourceId = 123
        val result =
            Glide.with(context)
                .load(missingResourceId)
                .placeholder(placeholder)
                .flow(delayForever)
                .first()

        assertThat(result).isEqualTo(Placeholder<Drawable>(Status.RUNNING, placeholder))
    }

    @Test
    fun flow_withAsyncSizeThatNeverCompletes_andOverrideSize_finishesSuccessfully() = runTest {
        val result =
            Glide.with(context)
                .load(newImageFile())
                .override(100, 100)
                .flow(delayForever)
                .firstLoad()
                .toList()

        assertThat(result)
            .comparingStatus()
            .containsExactly(Status.RUNNING, Status.SUCCEEDED)
            .inOrder()
    }

    @Test
    fun flow_withAsyncSize_andOverrideSize_usesOverrideSize() = runTest {
        val requestedSizeReference = registerSizeCapturingFakeModelLoader()

        Glide.with(context)
            .load(FakeModel())
            .override(200, 100)
            .flow { Size(1, 2) }
            .firstLoad()
            .toList()

        assertThat(requestedSizeReference.get()).isEqualTo(Size(200, 100))
    }

    @Test
    fun flow_withAsyncSize_thumbnailWithConcreteSize_startsThumbnailWithoutWaitingForSize() =
        runTest {
            val result =
                Glide.with(context)
                    .load(newImageFile())
                    .thumbnail(Glide.with(context).load(newImageFile()).override(25, 50))
                    .flow(delayForever)
                    .take(2)
                    .toList()

            assertThat(result)
                .compareStatusAndType()
                .containsExactly(placeholder(Status.RUNNING), resource(Status.RUNNING))
                .inOrder()
        }

    @Test
    fun flow_withAsyncSize_concreteSizeForThumbnail_startsMainRequestWhenAsyncSizeIsAvailable() =
        runTest {
            val waitForThumbnailToFinishChannel = Channel<Boolean>()
            val waitForThumbnailToFinishSize: suspend () -> Size = {
                waitForThumbnailToFinishChannel.receive()
                Size(100, 200)
            }

            val result =
                Glide.with(context)
                    .load(newImageFile())
                    .thumbnail(
                        Glide.with(context)
                            .load(newImageFile())
                            .override(75, 50)
                            .listener(
                                onSuccess { launch { waitForThumbnailToFinishChannel.send(true) } }
                            )
                    )
                    .flow(waitForThumbnailToFinishSize)
                    .firstLoad()
                    .toList()

            assertThat(result)
                .compareStatusAndType()
                .containsExactly(
                    placeholder(Status.RUNNING),
                    resource(Status.RUNNING),
                    resource(Status.SUCCEEDED),
                )
        }

    // TODO(judds): Consider adding a test for invalid async sizes. It doesn't seem like Glide
    // asserts on this in the existing framework, so it's probably not super important to do for
    // flows, but it might be nice.

    @Test
    fun flow_withNoProvidedSize_overrideSizePresent_usesOverrideSize() = runTest {
        val requestedSizeReference = registerSizeCapturingFakeModelLoader()

        Glide.with(context).load(FakeModel()).override(4, 5).flow().firstLoad().toList()

        assertThat(requestedSizeReference.get()).isEqualTo(Size(4, 5))
    }

    @Test
    fun flow_withNoProvidedSize_overrideSizeMissing_throws() = runTest {
        val requestBuilder = Glide.with(context).load(FakeModel())

        assertFailsWith<IllegalArgumentException> { requestBuilder.flow() }
    }

    @Test
    fun compiledClasses_targetJava8Bytecode() {
        val classNames =
            listOf(
                Status::class.java.name,
                Class.forName("com.bumptech.glide.integration.ktx.FlowsKt").name,
            )
        val classLoader = checkNotNull(Status::class.java.classLoader)
        for (className in classNames) {
            val resourcePath = className.replace('.', '/') + ".class"
            val bytes =
                checkNotNull(classLoader.getResourceAsStream(resourcePath)) {
                        "Missing compiled class resource: $resourcePath"
                    }
                    .use { it.readBytes() }
            assertThat(bytes.size).isAtLeast(8)
            val magic =
                ((bytes[0].toLong() and 0xFF) shl 24) or
                    ((bytes[1].toLong() and 0xFF) shl 16) or
                    ((bytes[2].toLong() and 0xFF) shl 8) or
                    (bytes[3].toLong() and 0xFF)
            assertThat(magic).isEqualTo(0xCAFEBABEL)
            val majorVersion = ((bytes[6].toInt() and 0xFF) shl 8) or (bytes[7].toInt() and 0xFF)
            assertThat(majorVersion).isEqualTo(52)
        }
    }

    @Test
    @Suppress("LongMethod", "TooGenericExceptionCaught")
    fun flowTarget_concurrentAsyncSizeResolutionAndCallbacks_isThreadSafe() = runBlocking {
        val iterations = 400
        val callbacksPerWorker = 10
        val expectedWidth = 120
        val expectedHeight = 240
        val workerPool = Executors.newFixedThreadPool(2)
        val errors = ConcurrentLinkedQueue<Throwable>()

        try {
            val baseBuilder = Glide.with(context).load(FakeModel())
            repeat(iterations) {
                val capturedTarget = CompletableDeferred<Target<Drawable>>()
                val capturingBuilder = TargetCapturingRequestBuilder(baseBuilder, capturedTarget)
                val startBarrier = CyclicBarrier(3)
                val persistentCallbacks = mutableListOf<RecordingSizeCallback>()
                val removableCallbacks = mutableListOf<SizeReadyCallback>()
                val allPersistentNotified = CountDownLatch(callbacksPerWorker * 2)

                repeat(callbacksPerWorker * 2) {
                    persistentCallbacks.add(RecordingSizeCallback(allPersistentNotified))
                }
                repeat(callbacksPerWorker) { removableCallbacks.add(SizeReadyCallback { _, _ -> }) }

                val collectorJob =
                    launch(Dispatchers.Default) {
                        try {
                            capturingBuilder
                                .flowResolvable(
                                    AsyncGlideSize {
                                        startBarrier.await(10, TimeUnit.SECONDS)
                                        Size(expectedWidth, expectedHeight)
                                    }
                                )
                                .collect {}
                        } catch (t: Throwable) {
                            if (t !is kotlinx.coroutines.CancellationException) {
                                errors.add(t)
                            }
                        }
                    }

                val target = withTimeout(10_000L) { capturedTarget.await() }
                val workersDone = CountDownLatch(2)

                workerPool.execute {
                    try {
                        startBarrier.await(10, TimeUnit.SECONDS)
                        for (i in 0 until callbacksPerWorker) {
                            target.getSize(removableCallbacks[i])
                            target.getSize(persistentCallbacks[i])
                        }
                    } catch (t: Throwable) {
                        errors.add(t)
                    } finally {
                        workersDone.countDown()
                    }
                }

                workerPool.execute {
                    try {
                        startBarrier.await(10, TimeUnit.SECONDS)
                        for (i in 0 until callbacksPerWorker) {
                            target.removeCallback(removableCallbacks[i])
                            target.getSize(persistentCallbacks[callbacksPerWorker + i])
                        }
                    } catch (t: Throwable) {
                        errors.add(t)
                    } finally {
                        workersDone.countDown()
                    }
                }

                assertThat(workersDone.await(10, TimeUnit.SECONDS)).isTrue()
                assertThat(allPersistentNotified.await(10, TimeUnit.SECONDS)).isTrue()
                collectorJob.cancelAndJoin()

                assertThat(errors).isEmpty()
                for (cb in persistentCallbacks) {
                    assertThat(cb.callCount.get()).isEqualTo(1)
                    assertThat(cb.lastSize.get()).isEqualTo(Size(expectedWidth, expectedHeight))
                }
            }
        } finally {
            workerPool.shutdownNow()
        }
    }

    @Test
    @Suppress("LongMethod")
    fun flowTarget_reentrantAndCrossThreadRemoveCallbackDuringOnSizeReady_neverDeadlocks() =
        runBlocking {
            val workerPool = Executors.newSingleThreadExecutor()
            try {
                val baseBuilder = Glide.with(context).load(FakeModel())
                val capturedTarget = CompletableDeferred<Target<Drawable>>()
                val capturingBuilder = TargetCapturingRequestBuilder(baseBuilder, capturedTarget)
                val releaseSize = CompletableDeferred<Size>()

                val collectorJob =
                    launch(Dispatchers.Default) {
                        capturingBuilder
                            .flowResolvable(AsyncGlideSize { releaseSize.await() })
                            .collect {}
                    }

                val target = withTimeout(10_000L) { capturedTarget.await() }
                val dummyCallback = SizeReadyCallback { _, _ -> }
                val asyncPathDone = CountDownLatch(1)
                val asyncPathCrossThreadSucceeded = AtomicReference<Boolean>(false)

                lateinit var reentrantCallback: SizeReadyCallback
                reentrantCallback = SizeReadyCallback { width, height ->
                    assertThat(Size(width, height)).isEqualTo(Size(64, 96))
                    // Re-entrant call on the same thread plus cross-thread removeCallback while
                    // onSizeReady executes would deadlock if sizeLock were held during dispatch.
                    target.removeCallback(reentrantCallback)
                    val crossThreadDone = CountDownLatch(1)
                    workerPool.execute {
                        target.removeCallback(dummyCallback)
                        crossThreadDone.countDown()
                    }
                    asyncPathCrossThreadSucceeded.set(crossThreadDone.await(5, TimeUnit.SECONDS))
                    asyncPathDone.countDown()
                }
                target.getSize(reentrantCallback)

                releaseSize.complete(Size(64, 96))
                assertThat(asyncPathDone.await(10, TimeUnit.SECONDS)).isTrue()
                assertThat(asyncPathCrossThreadSucceeded.get()).isTrue()

                // Also verify getSize() after size resolution dispatches outside sizeLock.
                val resolvedPathDone = CountDownLatch(1)
                val resolvedPathCrossThreadSucceeded = AtomicReference<Boolean>(false)
                target.getSize { width, height ->
                    assertThat(Size(width, height)).isEqualTo(Size(64, 96))
                    val crossThreadDone = CountDownLatch(1)
                    workerPool.execute {
                        target.removeCallback(dummyCallback)
                        crossThreadDone.countDown()
                    }
                    resolvedPathCrossThreadSucceeded.set(crossThreadDone.await(5, TimeUnit.SECONDS))
                    resolvedPathDone.countDown()
                }
                assertThat(resolvedPathDone.await(10, TimeUnit.SECONDS)).isTrue()
                assertThat(resolvedPathCrossThreadSucceeded.get()).isTrue()

                collectorJob.cancelAndJoin()
            } finally {
                workerPool.shutdownNow()
            }
        }

    @Test
    fun flowResolvable_withAsyncSizeUnderConcurrentCancellation_completesOrCancelsCleanly() =
        runBlocking {
            val imageFile = newImageFile()
            val iterations = 40
            val completedCount = AtomicInteger(0)

            repeat(iterations) { index ->
                if (index % 2 == 0) {
                    val result =
                        withTimeout(10_000L) {
                            Glide.with(context)
                                .load(imageFile)
                                .flowResolvable(
                                    AsyncGlideSize {
                                        kotlinx.coroutines.yield()
                                        Size(80, 80)
                                    }
                                )
                                .firstLoad()
                                .toList()
                        }
                    assertThat(result.last().status).isEqualTo(Status.SUCCEEDED)
                    completedCount.incrementAndGet()
                } else {
                    val started = CompletableDeferred<Unit>()
                    val job =
                        launch(Dispatchers.Default) {
                            Glide.with(context)
                                .load(imageFile)
                                .flowResolvable(
                                    AsyncGlideSize {
                                        started.complete(Unit)
                                        delay(1)
                                        Size(80, 80)
                                    }
                                )
                                .collect {}
                        }
                    withTimeout(10_000L) { started.await() }
                    job.cancelAndJoin()
                }
            }
            assertThat(completedCount.get()).isEqualTo(iterations / 2)
        }

    @Test
    fun flow_failingPrimaryBeforeThumbFinishes_emitsFailedNotRunningForThumb() = runBlocking {
        Glide.tearDown()
        Glide.init(
            context,
            GlideBuilder()
                .setSourceExecutor(GlideExecutor.newSourceBuilder().setThreadCount(4).build()),
        )
        registerGatedFakeModelLoader()
        val requestManager = Glide.with(context)
        val thumbGate = CountDownLatch(1)
        val thumbModel = GatedFakeModel(thumbGate, newImageFile())
        val errorDrawable = ColorDrawable(Color.RED)
        val missingResourceId = 123

        val emissions = Collections.synchronizedList(mutableListOf<GlideFlowInstant<Drawable>>())
        val primaryFailed = CompletableDeferred<Unit>()
        val thumbEmitted = CompletableDeferred<Unit>()

        val job =
            launch(Dispatchers.Default) {
                requestManager
                    .load(missingResourceId)
                    .error(errorDrawable)
                    .thumbnail(requestManager.load(thumbModel))
                    .flow(100)
                    .collect { instant ->
                        emissions.add(instant)
                        if (emissions.size == 2) {
                            primaryFailed.complete(Unit)
                        } else if (emissions.size == 3) {
                            thumbEmitted.complete(Unit)
                        }
                    }
            }

        withTimeout(10_000L) { primaryFailed.await() }
        assertThat(emissions.toList())
            .containsExactly(
                Placeholder<Drawable>(Status.RUNNING, null),
                Placeholder<Drawable>(Status.FAILED, errorDrawable),
            )
            .inOrder()

        thumbGate.countDown()
        withTimeout(10_000L) { thumbEmitted.await() }
        job.cancelAndJoin()

        assertThat(emissions.toList())
            .compareStatusAndType()
            .containsExactly(
                placeholder(Status.RUNNING),
                placeholder(Status.FAILED),
                resource(Status.FAILED),
            )
            .inOrder()
    }

    @Test
    fun flow_failingPrimaryWithErrorAndSlowThumb_tracksRunningWhileErrorRunsThenFailed() =
        runBlocking {
            Glide.tearDown()
            Glide.init(
                context,
                GlideBuilder()
                    .setSourceExecutor(GlideExecutor.newSourceBuilder().setThreadCount(4).build()),
            )
            registerGatedFakeModelLoader()
            val requestManager = Glide.with(context)
            val primaryGate = CountDownLatch(1)
            val errorGate = CountDownLatch(1)
            val thumbGate = CountDownLatch(1)
            val errorStarted = CompletableDeferred<Unit>()
            val primaryModel = GatedFakeModel(primaryGate, null)
            val errorModel = GatedFakeModel(errorGate, null, errorStarted)
            val thumbModel = GatedFakeModel(thumbGate, newImageFile())

            val emissions =
                Collections.synchronizedList(mutableListOf<GlideFlowInstant<Drawable>>())
            val runningReceived = CompletableDeferred<Unit>()
            val thumbReceived = CompletableDeferred<Unit>()
            val failedReceived = CompletableDeferred<Unit>()

            val job =
                launch(Dispatchers.Default) {
                    requestManager
                        .load(primaryModel)
                        .thumbnail(requestManager.load(thumbModel))
                        .error(requestManager.load(errorModel))
                        .flow(100)
                        .collect { instant ->
                            emissions.add(instant)
                            when (emissions.size) {
                                1 -> runningReceived.complete(Unit)
                                2 -> thumbReceived.complete(Unit)
                                3 -> failedReceived.complete(Unit)
                            }
                        }
                }

            withTimeout(10_000L) { runningReceived.await() }
            primaryGate.countDown()
            withTimeout(10_000L) { errorStarted.await() }
            thumbGate.countDown()
            withTimeout(10_000L) { thumbReceived.await() }
            errorGate.countDown()
            withTimeout(10_000L) { failedReceived.await() }
            onIdle()
            job.cancelAndJoin()

            assertThat(emissions.toList())
                .compareStatusAndType()
                .containsExactly(
                    placeholder(Status.RUNNING),
                    resource(Status.RUNNING),
                    resource(Status.FAILED),
                )
                .inOrder()
        }

    @Test
    fun flow_failingPrimaryWithSucceededThumbAndFailingError_omitsPlaceholderFailed() =
        runBlocking {
            registerGatedFakeModelLoader()
            val requestManager = Glide.with(context)
            val primaryGate = CountDownLatch(1)
            val primaryModel = GatedFakeModel(primaryGate, null)
            val thumbImage = newImageFile()
            val missingResourceId = 123
            val errorDrawable = ColorDrawable(Color.MAGENTA)

            val emissions =
                Collections.synchronizedList(mutableListOf<GlideFlowInstant<Drawable>>())
            val thumbReceived = CompletableDeferred<Unit>()
            val failedReceived = CompletableDeferred<Unit>()

            val job =
                launch(Dispatchers.Default) {
                    requestManager
                        .load(primaryModel)
                        .thumbnail(requestManager.load(thumbImage))
                        .error(requestManager.load(missingResourceId).error(errorDrawable))
                        .flow(100)
                        .collect { instant ->
                            emissions.add(instant)
                            if (instant is Resource && instant.status == Status.RUNNING) {
                                thumbReceived.complete(Unit)
                            } else if (instant.status == Status.FAILED) {
                                failedReceived.complete(Unit)
                            }
                        }
                }

            withTimeout(10_000L) { thumbReceived.await() }
            primaryGate.countDown()
            withTimeout(10_000L) { failedReceived.await() }
            onIdle()
            delay(50)
            job.cancelAndJoin()

            assertThat(emissions.toList())
                .compareStatusAndType()
                .containsExactly(
                    placeholder(Status.RUNNING),
                    resource(Status.RUNNING),
                    resource(Status.FAILED),
                )
                .inOrder()
        }

    @Test
    fun flow_failingPrimaryWithSucceededThumb_onStartRestart_emitsRunningNotFailed() = runBlocking {
        initMultiThreadedAttemptLoader()
        val requestManager = Glide.with(context)
        val attempt1Gate = CountDownLatch(1)
        val attempt2Gate = CountDownLatch(1)
        val primaryModel =
            AttemptGatedModel(listOf(Attempt(attempt1Gate, null), Attempt(attempt2Gate, null)))
        val emissions = Collections.synchronizedList(mutableListOf<GlideFlowInstant<Drawable>>())
        val signals = List(4) { CompletableDeferred<Unit>() }
        val job = launchAttemptFlow(requestManager, primaryModel, emissions, signals, offset = 2)

        withTimeout(10_000L) { signals[0].await() }
        attempt1Gate.countDown()
        withTimeout(10_000L) { signals[1].await() }
        onIdle()

        requestManager.onStart()
        withTimeout(10_000L) { signals[2].await() }
        assertThat(emissions.toList())
            .compareStatusAndType()
            .containsExactly(
                placeholder(Status.RUNNING),
                resource(Status.RUNNING),
                resource(Status.FAILED),
                resource(Status.RUNNING),
            )
            .inOrder()

        attempt2Gate.countDown()
        withTimeout(10_000L) { signals[3].await() }
        onIdle()
        job.cancelAndJoin()
        assertThat(emissions.toList())
            .compareStatusAndType()
            .containsExactly(
                placeholder(Status.RUNNING),
                resource(Status.RUNNING),
                resource(Status.FAILED),
                resource(Status.RUNNING),
                resource(Status.FAILED),
            )
            .inOrder()
    }

    @Test
    fun flow_pausedPrimaryWithSucceededThumb_onStartRestart_emitsRunningNotFailed() = runBlocking {
        initMultiThreadedAttemptLoader()
        val requestManager = Glide.with(context)
        val attempt1Gate = CountDownLatch(1)
        val attempt2Gate = CountDownLatch(1)
        val attempt1Started = CompletableDeferred<Unit>()
        val primaryModel =
            AttemptGatedModel(
                listOf(
                    Attempt(attempt1Gate, null, attempt1Started),
                    Attempt(attempt2Gate, newImageFile()),
                )
            )
        val emissions = Collections.synchronizedList(mutableListOf<GlideFlowInstant<Drawable>>())
        val signals = List(3) { CompletableDeferred<Unit>() }
        val job = launchAttemptFlow(requestManager, primaryModel, emissions, signals, offset = 2)

        withTimeout(10_000L) {
            signals[0].await()
            attempt1Started.await()
        }
        requestManager.onStop()
        onIdle()

        requestManager.onStart()
        withTimeout(10_000L) { signals[1].await() }
        assertThat(emissions.toList())
            .compareStatusAndType()
            .containsExactly(
                placeholder(Status.RUNNING),
                resource(Status.RUNNING),
                resource(Status.RUNNING),
            )
            .inOrder()

        attempt2Gate.countDown()
        withTimeout(10_000L) { signals[2].await() }
        onIdle()
        job.cancelAndJoin()
        assertThat(emissions.toList())
            .compareStatusAndType()
            .containsExactly(
                placeholder(Status.RUNNING),
                resource(Status.RUNNING),
                resource(Status.RUNNING),
                resource(Status.SUCCEEDED),
            )
            .inOrder()
    }

    @Test
    fun flowResolvable_withOnLoadClearedHook_invokesHookSynchronouslyBeforeResourceRecycle() =
        runBlocking {
            val recycled = AtomicBoolean(false)
            val hookCalled = AtomicBoolean(false)
            val hookSawUnrecycled = AtomicBoolean(false)
            val recycleSawHookCalled = AtomicBoolean(false)
            registerTrackingDrawableLoader(recycled, hookCalled, recycleSawHookCalled)

            val succeeded = CompletableDeferred<Unit>()
            val job =
                launch(Dispatchers.Default) {
                    Glide.with(context)
                        .load(TrackingResourceModel())
                        .skipMemoryCache(true)
                        .diskCacheStrategy(DiskCacheStrategy.NONE)
                        .flowResolvable(ImmediateGlideSize(Size(100, 100))) {
                            hookSawUnrecycled.set(!recycled.get())
                            hookCalled.set(true)
                        }
                        .collect { instant ->
                            if (instant.status == Status.SUCCEEDED) {
                                succeeded.complete(Unit)
                            }
                        }
                }

            withTimeout(10_000L) { succeeded.await() }
            job.cancelAndJoin()

            assertThat(hookCalled.get()).isTrue()
            assertThat(hookSawUnrecycled.get()).isTrue()
            assertThat(recycled.get()).isTrue()
            assertThat(recycleSawHookCalled.get()).isTrue()
        }

    @Test
    fun flowResolvable_withOnLoadClearedHook_pauseAllRequestsStillEmitsClearedAfterHook() =
        runBlocking {
            val recycled = AtomicBoolean(false)
            val hookCalled = AtomicBoolean(false)
            val recycleSawHookCalled = AtomicBoolean(false)
            registerTrackingDrawableLoader(recycled, hookCalled, recycleSawHookCalled)

            val requestManager = Glide.with(context)
            val succeeded = CompletableDeferred<Unit>()
            val cleared = CompletableDeferred<Unit>()
            val placeholderDrawable = ColorDrawable(Color.CYAN)

            val job =
                launch(Dispatchers.Default) {
                    requestManager
                        .load(TrackingResourceModel())
                        .placeholder(placeholderDrawable)
                        .skipMemoryCache(true)
                        .diskCacheStrategy(DiskCacheStrategy.NONE)
                        .flowResolvable(ImmediateGlideSize(Size(100, 100))) { hookCalled.set(true) }
                        .collect { instant ->
                            when (instant.status) {
                                Status.SUCCEEDED -> succeeded.complete(Unit)
                                Status.CLEARED -> cleared.complete(Unit)
                                else -> Unit
                            }
                        }
                }

            withTimeout(10_000L) { succeeded.await() }
            requestManager.pauseAllRequests()
            withTimeout(10_000L) { cleared.await() }
            job.cancelAndJoin()

            assertThat(hookCalled.get()).isTrue()
            assertThat(recycled.get()).isTrue()
            assertThat(recycleSawHookCalled.get()).isTrue()
        }

    @Test
    fun flow_withRendezvousOrSmallBuffer_doesNotDropStartupEmissions() = runBlocking {
        val placeholderDrawable = ColorDrawable(Color.RED)
        val fallbackDrawable = ColorDrawable(Color.BLUE)

        val successEmissions =
            withTimeout(10_000L) {
                Glide.with(context)
                    .load(newImageFile())
                    .placeholder(placeholderDrawable)
                    .flow(100)
                    .buffer(Channel.RENDEZVOUS)
                    .firstLoad()
                    .toList()
            }
        assertThat(successEmissions)
            .compareStatusAndType()
            .containsExactly(placeholder(Status.RUNNING), resource(Status.SUCCEEDED))
            .inOrder()

        val fallbackEmission =
            withTimeout(10_000L) {
                Glide.with(context)
                    .load(null as Uri?)
                    .fallback(fallbackDrawable)
                    .flow(100)
                    .buffer(Channel.RENDEZVOUS)
                    .first()
            }
        assertThat(fallbackEmission)
            .isEqualTo(Placeholder<Drawable>(Status.FAILED, fallbackDrawable))

        makeGlideSingleThreadedToOrderThumbnailRequests()
        val bufferedOneEmissions =
            withTimeout(10_000L) {
                Glide.with(context)
                    .load(newImageFile())
                    .thumbnail(Glide.with(context).load(newImageFile()))
                    .flow(100)
                    .buffer(1)
                    .firstLoad()
                    .toList()
            }
        assertThat(bufferedOneEmissions)
            .compareStatusAndType()
            .containsExactly(
                placeholder(Status.RUNNING),
                resource(Status.RUNNING),
                resource(Status.SUCCEEDED),
            )
            .inOrder()
    }

    @Test
    fun flow_withSlowCollectorUnderOver64Restarts_doesNotDropEmissions() = runBlocking {
        val requestManager = Glide.with(context)
        val imageFile = newImageFile()
        val firstSucceeded = CompletableDeferred<Unit>()
        val firstSeen = CompletableDeferred<Unit>()
        val releaseCollector = CompletableDeferred<Unit>()
        val emissions = Collections.synchronizedList(mutableListOf<GlideFlowInstant<Drawable>>())
        val restartCycles = 40
        val expectedCount = 2 + restartCycles * 2
        val allReceived = CompletableDeferred<Unit>()

        val job =
            launch(Dispatchers.Default) {
                requestManager
                    .load(imageFile)
                    .listener(onSuccess(atMostOnce { firstSucceeded.complete(Unit) }))
                    .flow(100)
                    .collect { instant ->
                        emissions.add(instant)
                        if (emissions.size == 1) {
                            firstSeen.complete(Unit)
                            releaseCollector.await()
                        }
                        if (emissions.size >= expectedCount) {
                            allReceived.complete(Unit)
                        }
                    }
            }

        withTimeout(10_000L) {
            firstSeen.await()
            firstSucceeded.await()
        }
        onIdle()
        repeat(restartCycles) {
            requestManager.pauseAllRequests()
            requestManager.resumeRequests()
            onIdle()
        }
        releaseCollector.complete(Unit)
        withTimeout(10_000L) { allReceived.await() }
        job.cancelAndJoin()

        val snapshot = emissions.toList()
        assertThat(snapshot.size).isAtLeast(expectedCount)
        assertThat(snapshot.count { it.status == Status.SUCCEEDED }).isEqualTo(1 + restartCycles)
        assertThat(snapshot.count { it.status == Status.CLEARED }).isEqualTo(restartCycles)
    }

    @Test
    fun flow_withConflate_stillDeliversCompletion() = runBlocking {
        val results =
            withTimeout(10_000L) {
                Glide.with(context).load(newImageFile()).flow(100).conflate().firstLoad().toList()
            }
        assertThat(results.last().status).isEqualTo(Status.SUCCEEDED)
    }

    private class RecordingSizeCallback(private val latch: CountDownLatch) : SizeReadyCallback {
        val callCount = AtomicInteger(0)
        val lastSize = AtomicReference<Size?>()

        override fun onSizeReady(width: Int, height: Int) {
            lastSize.set(Size(width, height))
            callCount.incrementAndGet()
            latch.countDown()
        }
    }

    private class TargetCapturingRequestBuilder(
        delegate: RequestBuilder<Drawable>,
        private val capturedTarget: CompletableDeferred<Target<Drawable>>,
    ) : RequestBuilder<Drawable>(Drawable::class.java, delegate) {
        override fun <Y : Target<Drawable>> into(
            target: Y,
            targetListener: RequestListener<Drawable>?,
            callbackExecutor: Executor,
        ): Y {
            capturedTarget.complete(target)
            return target
        }
    }

    private val delayForever: suspend () -> Size = {
        delay(kotlin.time.Duration.INFINITE)
        throw RuntimeException()
    }

    private fun registerSizeCapturingFakeModelLoader(): AtomicReference<Size> {
        val result = AtomicReference<Size>()
        Glide.get(context)
            .registry
            .append(
                FakeModel::class.java,
                File::class.java,
                SizeObservingFakeModelLoader.Factory(newImageFile(), result),
            )
        return result
    }

    // Avoid race conditions where the main request finishes first by making sure they execute
    // sequentially using a single threaded executor.
    private fun makeGlideSingleThreadedToOrderThumbnailRequests() {
        Glide.init(
            context,
            GlideBuilder()
                .setSourceExecutor(GlideExecutor.newSourceBuilder().setThreadCount(1).build()),
        )
    }

    // Robolectric will produce a Bitmap from any File, but this is relatively easy and will work on
    // emulators as well as robolectric.
    private fun newImageFile(): File {
        val file = temporaryFolder.newFile()
        val bitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.GREEN)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 75, it) }
        return file
    }

    private fun registerGatedFakeModelLoader() {
        Glide.get(context)
            .registry
            .append(
                GatedFakeModel::class.java,
                InputStream::class.java,
                GatedFakeModelLoader.Factory(),
            )
    }

    private fun initMultiThreadedAttemptLoader() {
        Glide.tearDown()
        Glide.init(
            context,
            GlideBuilder()
                .setSourceExecutor(GlideExecutor.newSourceBuilder().setThreadCount(4).build()),
        )
        Glide.get(context)
            .registry
            .append(
                AttemptGatedModel::class.java,
                InputStream::class.java,
                AttemptGatedModelLoader.Factory(),
            )
    }

    private fun kotlinx.coroutines.CoroutineScope.launchAttemptFlow(
        requestManager: RequestManager,
        primaryModel: AttemptGatedModel,
        emissions: MutableList<GlideFlowInstant<Drawable>>,
        signals: List<CompletableDeferred<Unit>>,
        offset: Int,
    ) =
        launch(Dispatchers.Default) {
            requestManager
                .load(primaryModel)
                .thumbnail(requestManager.load(newImageFile()))
                .flow(100)
                .collect { instant ->
                    emissions.add(instant)
                    val signalIndex = emissions.size - offset
                    if (signalIndex in signals.indices) {
                        signals[signalIndex].complete(Unit)
                    }
                }
        }

    private fun registerTrackingDrawableLoader(
        recycled: AtomicBoolean,
        hookCalled: AtomicBoolean,
        recycleSawHookCalled: AtomicBoolean,
    ) {
        Glide.get(context)
            .registry
            .append(
                TrackingResourceModel::class.java,
                TrackingResourceModel::class.java,
                TrackingModelLoader.Factory(),
            )
            .append(
                TrackingResourceModel::class.java,
                Drawable::class.java,
                TrackingResourceDecoder(recycled, hookCalled, recycleSawHookCalled),
            )
    }

    private class GatedFakeModel(
        val gate: CountDownLatch,
        val file: File?,
        val loadStarted: CompletableDeferred<Unit>? = null,
    )

    private class GatedFakeModelLoader(private val fileLoader: ModelLoader<File, InputStream>) :
        ModelLoader<GatedFakeModel, InputStream> {
        override fun buildLoadData(
            model: GatedFakeModel,
            width: Int,
            height: Int,
            options: Options,
        ): ModelLoader.LoadData<InputStream> {
            val file = model.file
            if (file != null) {
                val delegate = checkNotNull(fileLoader.buildLoadData(file, width, height, options))
                return ModelLoader.LoadData(
                    delegate.sourceKey,
                    GatingDataFetcher(model.gate, delegate.fetcher, model.loadStarted),
                )
            }
            return ModelLoader.LoadData(
                ObjectKey(model),
                FailingGatedDataFetcher(model.gate, model.loadStarted),
            )
        }

        override fun handles(model: GatedFakeModel): Boolean = true

        class Factory : ModelLoaderFactory<GatedFakeModel, InputStream> {
            override fun build(
                multiFactory: MultiModelLoaderFactory
            ): ModelLoader<GatedFakeModel, InputStream> =
                GatedFakeModelLoader(multiFactory.build(File::class.java, InputStream::class.java))

            override fun teardown() {
                // No-op.
            }
        }
    }

    private class GatingDataFetcher<T>(
        private val gate: CountDownLatch,
        private val delegate: DataFetcher<T>,
        private val loadStarted: CompletableDeferred<Unit>?,
    ) : DataFetcher<T> {
        override fun loadData(
            priority: com.bumptech.glide.Priority,
            callback: DataFetcher.DataCallback<in T>,
        ) {
            loadStarted?.complete(Unit)
            if (!gate.await(10, TimeUnit.SECONDS)) {
                callback.onLoadFailed(RuntimeException("Timed out waiting on test gate"))
                return
            }
            delegate.loadData(priority, callback)
        }

        override fun cleanup() {
            delegate.cleanup()
        }

        override fun cancel() {
            delegate.cancel()
        }

        override fun getDataClass(): Class<T> = delegate.dataClass

        override fun getDataSource(): DataSource = delegate.dataSource
    }

    private class FailingGatedDataFetcher(
        private val gate: CountDownLatch,
        private val loadStarted: CompletableDeferred<Unit>?,
    ) : DataFetcher<InputStream> {
        override fun loadData(
            priority: com.bumptech.glide.Priority,
            callback: DataFetcher.DataCallback<in InputStream>,
        ) {
            loadStarted?.complete(Unit)
            gate.await(10, TimeUnit.SECONDS)
            callback.onLoadFailed(RuntimeException("Intentional gated failure"))
        }

        override fun cleanup() {
            // No-op.
        }

        override fun cancel() {
            // No-op.
        }

        override fun getDataClass(): Class<InputStream> = InputStream::class.java

        override fun getDataSource(): DataSource = DataSource.LOCAL
    }

    private class Attempt(
        val gate: CountDownLatch,
        val file: File?,
        val loadStarted: CompletableDeferred<Unit>? = null,
    )

    private class AttemptGatedModel(private val attempts: List<Attempt>) {
        private val nextIndex = AtomicInteger(0)

        fun nextAttempt(): Attempt {
            val index = nextIndex.getAndIncrement().coerceAtMost(attempts.lastIndex)
            return attempts[index]
        }
    }

    private class AttemptGatedModelLoader(private val fileLoader: ModelLoader<File, InputStream>) :
        ModelLoader<AttemptGatedModel, InputStream> {
        override fun buildLoadData(
            model: AttemptGatedModel,
            width: Int,
            height: Int,
            options: Options,
        ): ModelLoader.LoadData<InputStream> {
            val attempt = model.nextAttempt()
            val file = attempt.file
            if (file != null) {
                val delegate = checkNotNull(fileLoader.buildLoadData(file, width, height, options))
                return ModelLoader.LoadData(
                    ObjectKey(model),
                    CancellableGatingFetcher(attempt.gate, delegate.fetcher, attempt.loadStarted),
                )
            }
            return ModelLoader.LoadData(
                ObjectKey(model),
                CancellableFailingFetcher(attempt.gate, attempt.loadStarted),
            )
        }

        override fun handles(model: AttemptGatedModel): Boolean = true

        class Factory : ModelLoaderFactory<AttemptGatedModel, InputStream> {
            override fun build(
                multiFactory: MultiModelLoaderFactory
            ): ModelLoader<AttemptGatedModel, InputStream> =
                AttemptGatedModelLoader(
                    multiFactory.build(File::class.java, InputStream::class.java)
                )

            override fun teardown() {
                // No-op.
            }
        }
    }

    private class CancellableGatingFetcher<T>(
        private val gate: CountDownLatch,
        private val delegate: DataFetcher<T>,
        private val loadStarted: CompletableDeferred<Unit>?,
    ) : DataFetcher<T> {
        private val cancelled = AtomicBoolean(false)

        override fun loadData(
            priority: com.bumptech.glide.Priority,
            callback: DataFetcher.DataCallback<in T>,
        ) {
            loadStarted?.complete(Unit)
            if (!gate.await(10, TimeUnit.SECONDS) || cancelled.get()) {
                callback.onLoadFailed(RuntimeException("Cancelled or timed out"))
                return
            }
            delegate.loadData(priority, callback)
        }

        override fun cleanup() {
            delegate.cleanup()
        }

        override fun cancel() {
            cancelled.set(true)
            gate.countDown()
            delegate.cancel()
        }

        override fun getDataClass(): Class<T> = delegate.dataClass

        override fun getDataSource(): DataSource = delegate.dataSource
    }

    private class CancellableFailingFetcher(
        private val gate: CountDownLatch,
        private val loadStarted: CompletableDeferred<Unit>?,
    ) : DataFetcher<InputStream> {
        override fun loadData(
            priority: com.bumptech.glide.Priority,
            callback: DataFetcher.DataCallback<in InputStream>,
        ) {
            loadStarted?.complete(Unit)
            gate.await(10, TimeUnit.SECONDS)
            callback.onLoadFailed(RuntimeException("Intentional gated failure"))
        }

        override fun cleanup() {
            // No-op.
        }

        override fun cancel() {
            gate.countDown()
        }

        override fun getDataClass(): Class<InputStream> = InputStream::class.java

        override fun getDataSource(): DataSource = DataSource.LOCAL
    }

    private class TrackingResourceModel

    private class TrackingModelLoader : ModelLoader<TrackingResourceModel, TrackingResourceModel> {
        override fun buildLoadData(
            model: TrackingResourceModel,
            width: Int,
            height: Int,
            options: Options,
        ): ModelLoader.LoadData<TrackingResourceModel> =
            ModelLoader.LoadData(ObjectKey(model), TrackingDataFetcher(model))

        override fun handles(model: TrackingResourceModel): Boolean = true

        class Factory : ModelLoaderFactory<TrackingResourceModel, TrackingResourceModel> {
            override fun build(
                multiFactory: MultiModelLoaderFactory
            ): ModelLoader<TrackingResourceModel, TrackingResourceModel> = TrackingModelLoader()

            override fun teardown() {
                // No-op.
            }
        }
    }

    private class TrackingDataFetcher(private val model: TrackingResourceModel) :
        DataFetcher<TrackingResourceModel> {
        override fun loadData(
            priority: com.bumptech.glide.Priority,
            callback: DataFetcher.DataCallback<in TrackingResourceModel>,
        ) {
            callback.onDataReady(model)
        }

        override fun cleanup() {
            // No-op.
        }

        override fun cancel() {
            // No-op.
        }

        override fun getDataClass(): Class<TrackingResourceModel> =
            TrackingResourceModel::class.java

        override fun getDataSource(): DataSource = DataSource.LOCAL
    }

    private class TrackingResourceDecoder(
        private val recycled: AtomicBoolean,
        private val hookCalled: AtomicBoolean,
        private val recycleSawHookCalled: AtomicBoolean,
    ) : ResourceDecoder<TrackingResourceModel, Drawable> {
        override fun handles(source: TrackingResourceModel, options: Options): Boolean = true

        override fun decode(
            source: TrackingResourceModel,
            width: Int,
            height: Int,
            options: Options,
        ): GlideEngineResource<Drawable> {
            val drawable: Drawable = ColorDrawable(Color.GREEN)
            return object : DrawableResource<Drawable>(drawable) {
                override fun getResourceClass(): Class<Drawable> = Drawable::class.java

                override fun getSize(): Int = 1

                override fun recycle() {
                    recycleSawHookCalled.set(hookCalled.get())
                    recycled.set(true)
                }
            }
        }
    }

    class FakeModel

    class SizeObservingFakeModelLoader(
        private val fileLoader: ModelLoader<File, File>,
        private val fakeResult: File,
        private val sizeReference: AtomicReference<Size>,
    ) : ModelLoader<FakeModel, File> {

        override fun buildLoadData(
            model: FakeModel,
            width: Int,
            height: Int,
            options: Options,
        ): ModelLoader.LoadData<File>? {
            sizeReference.set(Size(width, height))
            return fileLoader.buildLoadData(fakeResult, width, height, options)
        }

        override fun handles(model: FakeModel): Boolean = true

        class Factory(
            private val fakeResult: File,
            private val sizeReference: AtomicReference<Size>,
        ) : ModelLoaderFactory<FakeModel, File> {
            override fun build(
                multiFactory: MultiModelLoaderFactory
            ): ModelLoader<FakeModel, File> {
                return SizeObservingFakeModelLoader(
                    multiFactory.build(File::class.java, File::class.java),
                    fakeResult,
                    sizeReference,
                )
            }

            override fun teardown() {}
        }
    }
}

private fun atMostOnce(function: () -> Unit): () -> Unit {
    var isCalled = false
    return {
        if (!isCalled) {
            isCalled = true
            function()
        }
    }
}

private fun <ResourceT : Any> onSuccess(onSuccess: () -> Unit) =
    simpleRequestListener<ResourceT>(onSuccess) {}

private fun <ResourceT : Any> onFailure(onFailure: () -> Unit) =
    simpleRequestListener<ResourceT>({}, onFailure)

private fun <ResourceT : Any> simpleRequestListener(
    onSuccess: () -> Unit,
    onFailure: () -> Unit,
): RequestListener<ResourceT> =
    object : RequestListener<ResourceT> {
        override fun onResourceReady(
            resource: ResourceT,
            model: Any,
            target: Target<ResourceT>,
            dataSource: DataSource,
            isFirstResource: Boolean,
        ): Boolean {
            onSuccess()
            return false
        }

        override fun onLoadFailed(
            e: GlideException?,
            model: Any?,
            target: Target<ResourceT>,
            isFirstResource: Boolean,
        ): Boolean {
            onFailure()
            return false
        }
    }

// TODO(judds): This function may be useful in production code as well, consider exposing it.
private fun <ResourceT> Flow<GlideFlowInstant<ResourceT>>.firstLoad():
    Flow<GlideFlowInstant<ResourceT>> {
    val originalFlow = this
    return flow {
        var completion: GlideFlowInstant<ResourceT>? = null
        originalFlow
            .takeWhile {
                if (it.status != Status.SUCCEEDED && it.status != Status.FAILED) {
                    true
                } else {
                    completion = it
                    false
                }
            }
            .collect { emit(it) }

        emit(completion!!)
    }
}

@OptIn(DelicateCoroutinesApi::class)
private fun restartAllRequestsOnNewThread(requestManager: RequestManager) =
    newSingleThreadContext("restart").use {
        it.executor.execute {
            requestManager.pauseAllRequests()
            requestManager.resumeRequests()
        }
    }

private fun placeholder(status: Status) = StatusAndType(status, Placeholder::class)

private fun resource(status: Status) = StatusAndType(status, Resource::class)

private data class StatusAndType(val status: Status, val type: KClass<out GlideFlowInstant<*>>)

private fun IterableSubject.compareStatusAndType() = comparingElementsUsing(statusAndType())

private fun statusAndType(): Correspondence<GlideFlowInstant<*>, StatusAndType> =
    ktCorrespondenceFrom("statusAndType") { actual, expected -> actual.statusAndType() == expected }

private fun GlideFlowInstant<*>.statusAndType() =
    StatusAndType(
        status,
        when (this) {
            is Placeholder<*> -> Placeholder::class
            is Resource<*> -> Resource::class
        },
    )

private fun IterableSubject.comparingStatus() = comparingElementsUsing(status())

private fun status(): Correspondence<GlideFlowInstant<*>, Status> =
    ktCorrespondenceFrom("status") { actual, expected -> actual.status == expected }

private fun <A, E> ktCorrespondenceFrom(
    description: String,
    predicate: Correspondence.BinaryPredicate<A, E>,
) = Correspondence.from(predicate, description)
