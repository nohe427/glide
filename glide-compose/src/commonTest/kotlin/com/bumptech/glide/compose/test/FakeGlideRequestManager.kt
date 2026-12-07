package com.bumptech.glide.compose.test

import com.bumptech.glide.compose.GlideRequestBuilder
import com.bumptech.glide.compose.GlideRequestManager
import com.bumptech.glide.compose.GlideSize
import com.bumptech.glide.compose.isValidGlideDimension
import com.bumptech.glide.compose.overrideSize
import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.LoadState
import com.bumptech.glide.core.MemoryPressure
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.concurrent.AtomicBoolean
import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.coroutines.flow
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreEncoder
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.CoreTransformation
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.engine.CoreDataCacheKey
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.engine.CoreEngineKey
import com.bumptech.glide.core.load.engine.CoreGlideException
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.CoreResourceCacheKey
import com.bumptech.glide.core.load.engine.cache.CoreDiskCache
import com.bumptech.glide.core.load.engine.cache.CoreMemoryCache
import com.bumptech.glide.core.load.engine.cache.LruCoreMemoryCache
import com.bumptech.glide.core.load.engine.cache.NoOpDiskCache
import com.bumptech.glide.core.load.engine.executor.GlideDispatchers
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.registry.MutableTypeHierarchy
import com.bumptech.glide.core.request.CoreExperimentalRequestListener
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.core.request.target.CoreTarget
import com.bumptech.glide.core.signature.CoreEmptySignature
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.math.roundToInt
import kotlin.reflect.KClass
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import okio.BufferedSink

/**
 * Snapshot of a single image request observed by [FakeGlideRequestManager].
 *
 * Captures the requested [model], target pixel dimensions ([width], [height], [size]), effective
 * [config], lifecycle outcome counts, cancellation status, and resolved [dataSource].
 */
@Suppress("LongParameterList")
public data class RecordedRequest(
    public val model: Any?,
    public val width: Int,
    public val height: Int,
    public val config: RequestConfig,
    public val isCancelled: Boolean = false,
    public val startCount: Int = 0,
    public val completionCount: Int = 0,
    public val failureCount: Int = 0,
    public val dataSource: CoreDataSource? = null,
) {
    /** Valid [GlideSize] corresponding to [width] and [height]. */
    public val size: GlideSize
        get() =
            GlideSize(
                width = if (width.isValidGlideDimension()) width else CoreTarget.SIZE_ORIGINAL,
                height = if (height.isValidGlideDimension()) height else CoreTarget.SIZE_ORIGINAL,
            )
}

/** Scripted outcome behavior for requests handled by [FakeGlideRequestManager]. */
public sealed interface FakeRequestBehavior {
    /**
     * Serves [image] synchronously from memory cache with [CoreDataSource.MEMORY_CACHE] and zero
     * coroutine suspension (allowing transitions such as `CrossFade` to snap immediately).
     */
    public data class MemoryCacheHit(public val image: PlatformImage) : FakeRequestBehavior

    /**
     * Completes the load immediately through the decode pipeline with [image] and [dataSource].
     *
     * When [dataSource] is [CoreDataSource.MEMORY_CACHE] and memory caching is enabled, requests
     * also hit synchronously via the memory cache fast path.
     */
    public data class ImmediateSuccess(
        public val image: PlatformImage,
        public val dataSource: CoreDataSource = CoreDataSource.LOCAL,
    ) : FakeRequestBehavior

    /** Fails the load immediately with [throwable]. */
    public data class ImmediateFailure(
        public val throwable: Throwable = IllegalStateException("Simulated failure")
    ) : FakeRequestBehavior

    /**
     * Pauses the load on [gate] so callers can assert `Loading` state deterministically before
     * calling [ControlledLoadGate.complete], [ControlledLoadGate.fail], or
     * [ControlledLoadGate.cancel].
     *
     * Note: `:glide-core`'s source stage binds [CoreDataFetcher.dataSource] when fetching begins,
     * so set [dataSource] here when gating non-`REMOTE` source stages in `GlideImage` /
     * `GlidePainter`.
     */
    public data class Gated(
        public val gate: ControlledLoadGate = ControlledLoadGate(),
        public val dataSource: CoreDataSource = CoreDataSource.REMOTE,
    ) : FakeRequestBehavior

    /**
     * Emits a sequence of [emissions] (for example thumbnail followed by full-size image).
     *
     * [FakeGlideRequestManager.loadFlow] emits every step in order. Single-shot `GlideCore`
     * pipelines (`GlideImage` / `GlidePainter` / `GlideCore.execute`) deliver the final full-size
     * entry in [emissions].
     */
    public data class Progressive(public val emissions: List<Emission>) : FakeRequestBehavior {
        public constructor(vararg emissions: Emission) : this(emissions.toList())

        /** Single emission step paired with its [CoreDataSource]. */
        public data class Emission(
            public val image: PlatformImage,
            public val dataSource: CoreDataSource = CoreDataSource.REMOTE,
        )
    }
}

/**
 * Suspendable, single-thread-safe (including `wasmJs`) load gate backed by [CompletableDeferred]
 * and an unbounded [Channel].
 *
 * Deterministically pauses loads in `Loading` until [complete], [fail], or [cancel] is called.
 */
@Suppress("TooManyFunctions")
public class ControlledLoadGate {
    internal sealed interface GateEvent {
        data class Emission(val image: PlatformImage, val dataSource: CoreDataSource) : GateEvent

        data class Completed(val image: PlatformImage, val dataSource: CoreDataSource) : GateEvent

        data class Failed(val throwable: Throwable) : GateEvent

        data object Cancelled : GateEvent
    }

    internal sealed interface GateResolution {
        data class Success(val image: PlatformImage, val dataSource: CoreDataSource) :
            GateResolution

        data class Failure(val throwable: Throwable) : GateResolution

        data object Cancelled : GateResolution
    }

    internal fun interface OutcomeHandle {
        fun dispose()
    }

    private val lock = ReentrantLock()
    private var startedDeferred = CompletableDeferred<Unit>()
    private var eventsChannel = Channel<GateEvent>(Channel.UNLIMITED)
    private val emissions = ArrayList<Pair<PlatformImage, CoreDataSource>>()
    private val observers = ArrayList<(GateResolution) -> Unit>()
    private var imageTypeRegistrar: ((PlatformImage) -> Unit)? = null

    private var startedFlag: Boolean = false
    private var completedFlag: Boolean = false
    private var failedFlag: Boolean = false
    private var cancelledFlag: Boolean = false
    private var lastEmissionDataSource: CoreDataSource? = null
    private var terminalResolution: GateResolution? = null

    /** `true` once a request has entered the fetcher/loader for this gate. */
    public val isStarted: Boolean
        get() = lock.withLock { startedFlag }

    /** `true` once [complete] or [fail] has terminated this gate. */
    public val isCompleted: Boolean
        get() = lock.withLock { completedFlag }

    /** `true` if this gate terminated via [fail]. */
    public val isFailed: Boolean
        get() = lock.withLock { failedFlag }

    /** `true` if this gate or its owning request was cancelled before completion. */
    public val isCancelled: Boolean
        get() = lock.withLock { cancelledFlag }

    /** Snapshot of all `(PlatformImage, CoreDataSource)` pairs emitted through this gate. */
    public val emittedResults: List<Pair<PlatformImage, CoreDataSource>>
        get() = lock.withLock { ArrayList(emissions) }

    /** Suspends until the request enters the loader/fetcher (or throws if the gate cancels). */
    public suspend fun awaitStarted() {
        val deferred = lock.withLock { startedDeferred }
        deferred.await()
    }

    /**
     * Emits an intermediate [image] (such as a thumbnail) from [dataSource].
     *
     * Call [complete] afterwards to finish the load with the final full-size image (or call no-arg
     * [complete] to finish with the most recently emitted image).
     */
    public fun emit(image: PlatformImage, dataSource: CoreDataSource = CoreDataSource.REMOTE) {
        var registrar: ((PlatformImage) -> Unit)? = null
        val shouldSend =
            lock.withLock {
                if (completedFlag || cancelledFlag) {
                    false
                } else {
                    registrar = imageTypeRegistrar
                    emissions.add(image to dataSource)
                    lastEmissionDataSource = dataSource
                    eventsChannel.trySend(GateEvent.Emission(image, dataSource))
                    true
                }
            }
        if (shouldSend) {
            registrar?.invoke(image)
        }
    }

    /** Completes this gate successfully with [image] from [dataSource]. */
    public fun complete(image: PlatformImage, dataSource: CoreDataSource = CoreDataSource.REMOTE) {
        val resolution = GateResolution.Success(image, dataSource)
        var registrar: ((PlatformImage) -> Unit)? = null
        var snapshotObservers: List<(GateResolution) -> Unit> = emptyList()

        lock.withLock {
            if (!completedFlag && !cancelledFlag) {
                completedFlag = true
                terminalResolution = resolution
                registrar = imageTypeRegistrar
                emissions.add(image to dataSource)
                lastEmissionDataSource = dataSource
                eventsChannel.trySend(GateEvent.Completed(image, dataSource))
                eventsChannel.close()
                snapshotObservers = ArrayList(observers)
                observers.clear()
            }
        }

        registrar?.invoke(image)
        notifyObservers(snapshotObservers, resolution)
    }

    /**
     * Completes this gate using the most recently [emit]ted image and data source.
     *
     * @throws IllegalStateException if [emit] has not been called yet and the gate is still
     *   pending.
     */
    public fun complete() {
        val finalPair =
            lock.withLock {
                if (completedFlag || cancelledFlag) {
                    null
                } else {
                    emissions.lastOrNull()
                        ?: throw IllegalStateException(
                            "ControlledLoadGate.complete() requires a prior emit() call or an " +
                                "explicit complete(image, dataSource)."
                        )
                }
            }
        if (finalPair != null) {
            val resolution = GateResolution.Success(finalPair.first, finalPair.second)
            var snapshotObservers: List<(GateResolution) -> Unit> = emptyList()

            lock.withLock {
                if (!completedFlag && !cancelledFlag) {
                    completedFlag = true
                    terminalResolution = resolution
                    eventsChannel.trySend(GateEvent.Completed(finalPair.first, finalPair.second))
                    eventsChannel.close()
                    snapshotObservers = ArrayList(observers)
                    observers.clear()
                }
            }

            notifyObservers(snapshotObservers, resolution)
        }
    }

    /** Terminates this gate with a failure carrying [throwable]. */
    public fun fail(throwable: Throwable = IllegalStateException("Simulated failure")) {
        val resolution = GateResolution.Failure(throwable)
        var snapshotObservers: List<(GateResolution) -> Unit> = emptyList()

        lock.withLock {
            if (!completedFlag && !cancelledFlag) {
                completedFlag = true
                failedFlag = true
                terminalResolution = resolution
                eventsChannel.trySend(GateEvent.Failed(throwable))
                eventsChannel.close()
                snapshotObservers = ArrayList(observers)
                observers.clear()
            }
        }

        notifyObservers(snapshotObservers, resolution)
    }

    /** Cancels this gate and unblocks any callers awaiting [awaitStarted] or completion. */
    public fun cancel() {
        cancelInternal()
    }

    /** Resets all state and channels on this gate so it can be reused across subsequent loads. */
    public fun reset() {
        var previousStarted: CompletableDeferred<Unit>? = null
        var previousChannel: Channel<GateEvent>? = null
        lock.withLock {
            previousStarted = startedDeferred
            previousChannel = eventsChannel
            startedDeferred = CompletableDeferred()
            eventsChannel = Channel(Channel.UNLIMITED)
            emissions.clear()
            observers.clear()
            startedFlag = false
            completedFlag = false
            failedFlag = false
            cancelledFlag = false
            lastEmissionDataSource = null
            terminalResolution = null
        }
        previousStarted?.cancel()
        previousChannel?.close()
    }

    internal fun bindImageTypeRegistrar(registrar: (PlatformImage) -> Unit) {
        val existingImages =
            lock.withLock {
                imageTypeRegistrar = registrar
                emissions.map { it.first }
            }
        for (image in existingImages) {
            registrar(image)
        }
    }

    internal fun currentDataSourceOrNull(): CoreDataSource? =
        lock.withLock { lastEmissionDataSource }

    internal fun markStarted() {
        val deferred =
            lock.withLock {
                startedFlag = true
                startedDeferred
            }
        deferred.complete(Unit)
    }

    internal fun cancelFromRequest() {
        cancelInternal()
    }

    internal fun attachOutcomeObserver(observer: (GateResolution) -> Unit): OutcomeHandle {
        val immediateResolution: GateResolution? =
            lock.withLock {
                val existing = terminalResolution
                if (existing != null) {
                    existing
                } else {
                    observers.add(observer)
                    null
                }
            }
        return if (immediateResolution != null) {
            observer(immediateResolution)
            OutcomeHandle {}
        } else {
            OutcomeHandle { lock.withLock { observers.remove(observer) } }
        }
    }

    internal fun eventsChannelSnapshot(): Channel<GateEvent> = lock.withLock { eventsChannel }

    private fun notifyObservers(
        snapshotObservers: List<(GateResolution) -> Unit>,
        resolution: GateResolution,
    ) {
        for (observer in snapshotObservers) {
            observer(resolution)
        }
    }

    private fun cancelInternal() {
        var startedToCancel: CompletableDeferred<Unit>? = null
        var snapshotObservers: List<(GateResolution) -> Unit> = emptyList()

        lock.withLock {
            if (!completedFlag && !cancelledFlag) {
                cancelledFlag = true
                terminalResolution = GateResolution.Cancelled
                if (!startedDeferred.isCompleted) {
                    startedToCancel = startedDeferred
                }
                eventsChannel.trySend(GateEvent.Cancelled)
                eventsChannel.close()
                snapshotObservers = ArrayList(observers)
                observers.clear()
            }
        }

        startedToCancel?.cancel(CancellationException("ControlledLoadGate cancelled"))
        notifyObservers(snapshotObservers, GateResolution.Cancelled)
    }
}

/**
 * Multiplatform test harness wrapping a controlled [GlideCore] instance and exposing a
 * [GlideRequestManager] (`requestManager`) for deterministic Compose Multiplatform and unit tests.
 *
 * Works across `jvmTest`, `androidHostTest`, `appleTest`, and `wasmJsNodeTest` without threads,
 * `CountDownLatch`, `Thread.sleep`, or `runBlocking`.
 */
@Suppress("TooManyFunctions")
public class FakeGlideRequestManager(
    dispatcher: CoroutineDispatcher? = null,
    memoryCacheSizeBytes: Long = GlideCore.DEFAULT_MEMORY_CACHE_BYTES,
) {
    private val lock = ReentrantLock()
    private val isTornDown = AtomicBoolean(false)
    private val registeredImageTypes = HashSet<KClass<*>>()
    private val pendingMainFrameJobs = HashSet<Job>()

    private val effectiveDispatcher: CoroutineDispatcher = dispatcher ?: Dispatchers.Unconfined
    private val schedulerDispatcher: CoroutineDispatcher = dispatcher ?: Dispatchers.Default
    private val schedulerScope: CoroutineScope =
        CoroutineScope(SupervisorJob() + schedulerDispatcher)

    private val behaviors = BehaviorRegistry(::registerPlatformImageInstance)
    private val recorder = RequestRecorder()
    private val trackingMemoryCache =
        TrackingMemoryCache(
            maxSizeBytes = memoryCacheSizeBytes,
            behaviorResolver = behaviors::resolveForMemoryCacheHit,
            onMemoryLookup = recorder::onMemoryCacheLookup,
            onRegisterImageType = ::registerPlatformImageInstance,
        )
    private val trackingDiskCache = TrackingDiskCache(recorder::onDiskCacheProbe)
    private val trackingRequestListener = TrackingRequestListener(recorder)

    /** The controlled [GlideCore] instance backing [requestManager]. */
    public val glideCore: GlideCore =
        GlideCore.builder()
            .dispatchers(
                GlideDispatchers(
                    diskDispatcher = effectiveDispatcher,
                    sourceDispatcher = effectiveDispatcher,
                    sourceUnlimitedDispatcher = effectiveDispatcher,
                    animationDispatcher = effectiveDispatcher,
                )
            )
            .memoryCache(trackingMemoryCache)
            .diskCache(trackingDiskCache)
            .mainFrameScheduler { action -> scheduleMainFrameAction(action) }
            .components {
                append(
                    Any::class,
                    FakeFetchData::class,
                    FakeModelLoaderFactory(behaviors, recorder, ::registerPlatformImageInstance),
                )
                append(
                    FakeFetchData::class,
                    PlatformImage::class,
                    FakePlatformImageDecoder(::registerPlatformImageInstance),
                )
                append(FakeFetchData::class, FakeFetchSourceEncoder())
            }
            .build()

    /**
     * [GlideRequestManager] wired to [glideCore] for `LocalGlideRequestManager provides
     * fakeRequestManager.requestManager`.
     */
    public val requestManager: GlideRequestManager =
        GlideRequestManager(
            glideCore = glideCore,
            defaultConfig = RequestConfig.builder().addListener(trackingRequestListener).build(),
        )

    /** Snapshot of all recorded requests in chronological order. */
    public val recordedRequests: List<RecordedRequest>
        get() = recorder.recordedRequests

    /** Starts a new [GlideRequestBuilder] for [model] backed by [requestManager]. */
    public fun load(model: Any?): GlideRequestBuilder = requestManager.load(model)

    /**
     * Returns a cold [Flow] of [LoadState] for [model] at optional [size].
     *
     * Supports progressive multi-step emissions from [FakeRequestBehavior.Progressive] and
     * [ControlledLoadGate.emit] -> [ControlledLoadGate.complete], while delegating standard
     * behaviors to [GlideCore.loadFlow].
     */
    public fun loadFlow(model: Any?, size: GlideSize? = null): Flow<LoadState<PlatformImage>> =
        loadFlow(load(model), size)

    /**
     * Returns a cold [Flow] of [LoadState] for [requestBuilder] at optional [size].
     *
     * Supports progressive multi-step emissions from [FakeRequestBehavior.Progressive] and
     * [ControlledLoadGate.emit] -> [ControlledLoadGate.complete], while delegating standard
     * behaviors to [GlideCore.loadFlow].
     */
    public fun loadFlow(
        requestBuilder: GlideRequestBuilder,
        size: GlideSize? = null,
    ): Flow<LoadState<PlatformImage>> {
        val effectiveSize = resolveBuilderSize(requestBuilder, size)
        val imageRequest = requestBuilder.buildImageRequest(effectiveSize)
        val canHandleInMemory =
            imageRequest.config.isMemoryCacheable && isInMemoryCache(requestBuilder, effectiveSize)
        val shouldDelegateToCore = imageRequest.config.onlyRetrieveFromCache || canHandleInMemory
        val peeked =
            if (shouldDelegateToCore) {
                null
            } else {
                behaviors.peekWithoutInvokingProviders(requestBuilder.model)
            }
        return when (peeked) {
            is FakeRequestBehavior.Progressive -> {
                val behavior =
                    behaviors.consume(requestBuilder.model) as FakeRequestBehavior.Progressive
                progressiveFlow(
                    model = requestBuilder.model,
                    size = effectiveSize,
                    config = sanitizeConfig(imageRequest.config),
                    behavior = behavior,
                )
            }
            is FakeRequestBehavior.Gated -> {
                val behavior = behaviors.consume(requestBuilder.model) as FakeRequestBehavior.Gated
                gatedProgressiveFlow(
                    model = requestBuilder.model,
                    size = effectiveSize,
                    config = sanitizeConfig(imageRequest.config),
                    behavior = behavior,
                )
            }
            else -> imageRequest.flow(glideCore)
        }
    }

    /** Registers a scripted [behavior] for exact [model] equality. */
    public fun setBehavior(model: Any?, behavior: FakeRequestBehavior): FakeGlideRequestManager =
        apply {
            behaviors.setExact(model, behavior)
        }

    /** Registers a scripted [behavior] for any model matching [predicate]. */
    public fun setBehavior(
        predicate: (Any?) -> Boolean,
        behavior: FakeRequestBehavior,
    ): FakeGlideRequestManager = apply { behaviors.setPredicate(predicate, behavior) }

    /** Registers a dynamic [provider] invoked once per request for models matching [predicate]. */
    public fun setBehaviorProvider(
        predicate: (Any?) -> Boolean,
        provider: (Any?) -> FakeRequestBehavior,
    ): FakeGlideRequestManager = apply { behaviors.setPredicateProvider(predicate, provider) }

    /** Queues one or more sequential [behaviors] consumed FIFO by successive loads of [model]. */
    public fun enqueueBehavior(
        model: Any?,
        vararg behaviors: FakeRequestBehavior,
    ): FakeGlideRequestManager = apply { this.behaviors.enqueue(model, behaviors.toList()) }

    /** Sets a fallback [behavior] applied when no exact or predicate rule matches a model. */
    public fun setDefaultBehavior(behavior: FakeRequestBehavior?): FakeGlideRequestManager = apply {
        behaviors.setDefault(behavior)
    }

    /** Sets a dynamic fallback [provider] invoked when no exact or predicate rule matches. */
    public fun setDefaultBehaviorProvider(
        provider: ((Any?) -> FakeRequestBehavior?)?
    ): FakeGlideRequestManager = apply { behaviors.setDefaultProvider(provider) }

    /** Removes exact, queued, and pending behaviors configured for [model]. */
    public fun clearBehavior(model: Any?): Unit = behaviors.clear(model)

    /** Clears all exact, queued, predicate, and default behaviors. */
    public fun clearBehaviors(): Unit = behaviors.clearAll()

    /** Configures [model] to succeed immediately with [image] from [dataSource]. */
    public fun succeed(
        model: Any?,
        image: PlatformImage,
        dataSource: CoreDataSource = CoreDataSource.LOCAL,
    ): FakeGlideRequestManager =
        setBehavior(model, FakeRequestBehavior.ImmediateSuccess(image, dataSource))

    /** Configures [model] to hit synchronously from [CoreDataSource.MEMORY_CACHE] with [image]. */
    public fun succeedFromMemory(model: Any?, image: PlatformImage): FakeGlideRequestManager =
        setBehavior(model, FakeRequestBehavior.MemoryCacheHit(image))

    /** Configures [model] to fail immediately with [throwable]. */
    public fun fail(
        model: Any?,
        throwable: Throwable = IllegalStateException("Simulated failure"),
    ): FakeGlideRequestManager = setBehavior(model, FakeRequestBehavior.ImmediateFailure(throwable))

    /**
     * Creates and registers a [ControlledLoadGate] for [model] with [dataSource] and returns it so
     * tests can await start and complete/fail/cancel deterministically.
     */
    public fun gate(
        model: Any?,
        dataSource: CoreDataSource = CoreDataSource.REMOTE,
    ): ControlledLoadGate =
        ControlledLoadGate().also { gate ->
            setBehavior(model, FakeRequestBehavior.Gated(gate, dataSource))
        }

    /** Creates and registers a [ControlledLoadGate] for models matching [predicate]. */
    public fun gate(
        predicate: (Any?) -> Boolean,
        dataSource: CoreDataSource = CoreDataSource.REMOTE,
    ): ControlledLoadGate =
        ControlledLoadGate().also { gate ->
            setBehavior(predicate, FakeRequestBehavior.Gated(gate, dataSource))
        }

    /**
     * Registers [imageClass] as a subtype of [PlatformImage] when running on a
     * [MutableTypeHierarchy] (such as Apple or WasmJs).
     */
    public fun registerPlatformImageType(imageClass: KClass<out PlatformImage>) {
        if (imageClass == PlatformImage::class || imageClass == Any::class) {
            return
        }
        val shouldRegister = lock.withLock { registeredImageTypes.add(imageClass) }
        if (shouldRegister) {
            (glideCore.registry.typeHierarchy as? MutableTypeHierarchy)?.registerSubtype(
                imageClass,
                PlatformImage::class,
            )
        }
    }

    /**
     * Pre-populates [glideCore]'s memory cache with [image] under the exact [CoreEngineKey] for
     * [model], [width], [height], and [config].
     */
    public fun seedMemoryCache(
        model: Any,
        image: PlatformImage,
        width: Int = CoreTarget.SIZE_ORIGINAL,
        height: Int = CoreTarget.SIZE_ORIGINAL,
        config: RequestConfig = RequestConfig.DEFAULT,
    ) {
        registerPlatformImageInstance(image)
        val key = buildEngineKey(model, width, height, config)
        glideCore.memoryCache.put(key, SimplePlatformImageResource(image))
    }

    /** Pre-populates [glideCore]'s memory cache for [model], [size], and [config]. */
    public fun seedMemoryCache(
        model: Any,
        image: PlatformImage,
        size: GlideSize,
        config: RequestConfig = RequestConfig.DEFAULT,
    ): Unit = seedMemoryCache(model, image, size.width, size.height, config)

    /** Pre-populates [glideCore]'s memory cache matching [requestBuilder] and its override size. */
    public fun seedMemoryCache(requestBuilder: GlideRequestBuilder, image: PlatformImage) {
        val model =
            requireNotNull(requestBuilder.model) {
                "Cannot seed memory cache for a GlideRequestBuilder with null model"
            }
        val effectiveSize = resolveBuilderSize(requestBuilder, explicitSize = null)
        seedMemoryCache(
            model = model,
            image = image,
            width = effectiveSize.width,
            height = effectiveSize.height,
            config = requestBuilder.config,
        )
    }

    /** Pre-populates [glideCore]'s memory cache matching [requestBuilder] and explicit [size]. */
    public fun seedMemoryCache(
        requestBuilder: GlideRequestBuilder,
        image: PlatformImage,
        size: GlideSize,
    ) {
        val model =
            requireNotNull(requestBuilder.model) {
                "Cannot seed memory cache for a GlideRequestBuilder with null model"
            }
        seedMemoryCache(
            model = model,
            image = image,
            width = size.width,
            height = size.height,
            config = requestBuilder.config,
        )
    }

    /** Returns `true` if any cached entry or scripted memory-cache hit exists for [model]. */
    public fun isInMemoryCache(model: Any?): Boolean =
        model != null &&
            (trackingMemoryCache.containsAnyForModel(model) ||
                trackingMemoryCache.recentKeysFor(model).any(::isKeyInActiveResources) ||
                behaviors.isStaticMemoryHit(model))

    /** Returns `true` if [model] is cached in memory at [size]. */
    public fun isInMemoryCache(model: Any?, size: GlideSize): Boolean =
        isInMemoryCache(model, size.width, size.height)

    /** Returns `true` if [model] is cached in memory at [width] x [height]. */
    public fun isInMemoryCache(model: Any?, width: Int, height: Int): Boolean =
        model != null &&
            (trackingMemoryCache.containsForModelAndSize(model, width, height) ||
                trackingMemoryCache
                    .recentKeysFor(model, width, height)
                    .any(::isKeyInActiveResources) ||
                behaviors.isStaticMemoryHit(model))

    /**
     * Returns `true` if [model] is cached in memory under the exact [CoreEngineKey] derived from
     * [width], [height], and [config].
     */
    public fun isInMemoryCache(
        model: Any?,
        width: Int,
        height: Int,
        config: RequestConfig,
    ): Boolean {
        if (model == null || !config.isMemoryCacheable) {
            return false
        }
        val key = buildEngineKey(model, width, height, config)
        return trackingMemoryCache.containsExact(key) ||
            isKeyInActiveResources(key) ||
            behaviors.isStaticMemoryHit(model)
    }

    /** Returns `true` if [requestBuilder] matches an entry in memory cache. */
    public fun isInMemoryCache(requestBuilder: GlideRequestBuilder): Boolean {
        val effectiveSize = resolveBuilderSize(requestBuilder, explicitSize = null)
        return isInMemoryCache(
            model = requestBuilder.model,
            width = effectiveSize.width,
            height = effectiveSize.height,
            config = requestBuilder.config,
        )
    }

    /** Returns `true` if [requestBuilder] at [size] matches an entry in memory cache. */
    public fun isInMemoryCache(requestBuilder: GlideRequestBuilder, size: GlideSize): Boolean =
        isInMemoryCache(
            model = requestBuilder.model,
            width = size.width,
            height = size.height,
            config = requestBuilder.config,
        )

    /** Returns all recorded [RecordedRequest] snapshots matching [model]. */
    public fun requestsFor(model: Any?): List<RecordedRequest> = recorder.requestsFor(model)

    /** Clears all recorded requests captured by this fake request manager. */
    public fun clearRecordedRequests(): Unit = recorder.clear()

    /** Suspends until all currently scheduled main-frame tasks (such as preload clears) finish. */
    public suspend fun awaitIdle() {
        while (true) {
            val snapshot = lock.withLock { pendingMainFrameJobs.toList() }
            if (snapshot.isEmpty()) {
                return
            }
            for (job in snapshot) {
                job.join()
            }
        }
    }

    /**
     * Idempotently cancels all pending [ControlledLoadGate]s, shuts down internal scheduler
     * coroutines, clears memory caches, and shuts down [glideCore].
     */
    public fun tearDown() {
        if (!isTornDown.compareAndSet(false, true)) {
            return
        }
        behaviors.cancelAllTrackedGates()
        schedulerScope.cancel()
        glideCore.clearMemory()
        glideCore.shutdown()
    }

    private fun scheduleMainFrameAction(action: () -> Unit) {
        if (isTornDown.value) {
            return
        }
        val job = schedulerScope.launch { action() }
        lock.withLock { pendingMainFrameJobs.add(job) }
        job.invokeOnCompletion { lock.withLock { pendingMainFrameJobs.remove(job) } }
    }

    private fun isKeyInActiveResources(key: CoreEngineKey): Boolean {
        val hit = glideCore.engine.tryLoadFromMemory(key, isMemoryCacheable = true)
        return if (hit != null) {
            glideCore.engine.release(hit)
            true
        } else {
            false
        }
    }

    private fun registerPlatformImageInstance(image: PlatformImage) {
        registerPlatformImageType(image::class)
    }

    private fun resolveBuilderSize(
        requestBuilder: GlideRequestBuilder,
        explicitSize: GlideSize?,
    ): GlideSize =
        explicitSize
            ?: requestBuilder.overrideSize()
            ?: GlideSize(CoreTarget.SIZE_ORIGINAL, CoreTarget.SIZE_ORIGINAL)

    private fun buildEngineKey(
        model: Any,
        width: Int,
        height: Int,
        config: RequestConfig,
    ): CoreEngineKey {
        val effectiveWidth = maybeApplySizeMultiplier(width, config.sizeMultiplier)
        val effectiveHeight = maybeApplySizeMultiplier(height, config.sizeMultiplier)
        return CoreEngineKey(
            model = model,
            signature = config.signature,
            width = effectiveWidth,
            height = effectiveHeight,
            resourceClass = Any::class,
            transcodeClass = PlatformImage::class,
            transformations = config.transformations,
            options = config.options,
        )
    }

    private fun sanitizeConfig(config: RequestConfig): RequestConfig {
        val filteredListeners = config.requestListeners.filter { it !== trackingRequestListener }
        return if (filteredListeners.size == config.requestListeners.size) {
            config
        } else {
            config.copy { listeners(filteredListeners) }
        }
    }

    private fun progressiveFlow(
        model: Any?,
        size: GlideSize,
        config: RequestConfig,
        behavior: FakeRequestBehavior.Progressive,
    ): Flow<LoadState<PlatformImage>> = callbackFlow {
        val entry = recorder.recordManualStart(model, size.width, size.height, config)
        trySend(LoadState.Loading(config.placeholderToken))
        if (behavior.emissions.isEmpty()) {
            val exception = CoreGlideException("Progressive behavior has no emissions for [$model]")
            recorder.recordManualFailure(entry)
            trySend(LoadState.Failure(exception = exception, errorToken = config.errorToken))
            close()
        } else {
            for ((index, emission) in behavior.emissions.withIndex()) {
                registerPlatformImageInstance(emission.image)
                trySend(
                    LoadState.Success(
                        value = emission.image,
                        dataSource = emission.dataSource,
                        isFirstResource = index == 0,
                    )
                )
                if (index == behavior.emissions.lastIndex) {
                    recorder.recordManualSuccess(entry, emission.dataSource)
                }
            }
        }
        awaitClose {}
    }

    private fun gatedProgressiveFlow(
        model: Any?,
        size: GlideSize,
        config: RequestConfig,
        behavior: FakeRequestBehavior.Gated,
    ): Flow<LoadState<PlatformImage>> = callbackFlow {
        val entry = recorder.recordManualStart(model, size.width, size.height, config)
        trySend(LoadState.Loading(config.placeholderToken))
        val gate = behavior.gate
        gate.markStarted()

        val state = GateFlowCollectionState()
        val collectorJob = launch {
            for (event in gate.eventsChannelSnapshot()) {
                emitGateEvent(event, model, config, entry, state)
            }
        }

        awaitClose {
            collectorJob.cancel()
            finalizeGateFlow(entry, gate, state.lastDataSource)
        }
    }

    private fun ProducerScope<LoadState<PlatformImage>>.emitGateEvent(
        event: ControlledLoadGate.GateEvent,
        model: Any?,
        config: RequestConfig,
        entry: MutableRecordedRequest,
        state: GateFlowCollectionState,
    ) {
        when (event) {
            is ControlledLoadGate.GateEvent.Emission -> {
                registerPlatformImageInstance(event.image)
                state.lastDataSource = event.dataSource
                trySend(
                    LoadState.Success(
                        value = event.image,
                        dataSource = event.dataSource,
                        isFirstResource = state.consumeIsFirst(),
                    )
                )
            }
            is ControlledLoadGate.GateEvent.Completed -> {
                registerPlatformImageInstance(event.image)
                state.lastDataSource = event.dataSource
                trySend(
                    LoadState.Success(
                        value = event.image,
                        dataSource = event.dataSource,
                        isFirstResource = state.consumeIsFirst(),
                    )
                )
                recorder.recordManualSuccess(entry, event.dataSource)
            }
            is ControlledLoadGate.GateEvent.Failed -> {
                recorder.recordManualFailure(entry)
                trySend(
                    LoadState.Failure(
                        exception = toGlideException(event.throwable, model),
                        errorToken = config.errorToken,
                    )
                )
                close()
            }
            is ControlledLoadGate.GateEvent.Cancelled -> {
                recorder.recordManualCancel(entry)
                trySend(
                    LoadState.Failure(
                        exception = CoreGlideException("Load cancelled for [$model]"),
                        errorToken = config.errorToken,
                    )
                )
                close()
            }
        }
    }

    private fun finalizeGateFlow(
        entry: MutableRecordedRequest,
        gate: ControlledLoadGate,
        lastDataSource: CoreDataSource?,
    ) {
        if (!recorder.isCompletedOrFailed(entry)) {
            recorder.recordManualCancel(entry)
            gate.cancelFromRequest()
        } else if (lastDataSource != null) {
            recorder.updateDataSource(entry, lastDataSource)
        }
    }

    private fun toGlideException(throwable: Throwable, model: Any?): CoreGlideException =
        throwable as? CoreGlideException
            ?: CoreGlideException(throwable.message ?: "Load failed for [$model]", throwable)

    private class GateFlowCollectionState {
        var isFirst: Boolean = true
        var lastDataSource: CoreDataSource? = null

        fun consumeIsFirst(): Boolean {
            val current = isFirst
            isFirst = false
            return current
        }
    }

    private companion object {
        private fun maybeApplySizeMultiplier(size: Int, sizeMultiplier: Float): Int =
            if (size == CoreTarget.SIZE_ORIGINAL) size else (sizeMultiplier * size).roundToInt()
    }
}

private class PredicateRule(
    val predicate: (Any?) -> Boolean,
    val fixedBehavior: FakeRequestBehavior? = null,
    val provider: ((Any?) -> FakeRequestBehavior)? = null,
) {
    fun resolve(model: Any?): FakeRequestBehavior? = fixedBehavior ?: provider?.invoke(model)
}

@Suppress("TooManyFunctions")
private class BehaviorRegistry(private val onRegisterImage: (PlatformImage) -> Unit) {
    private val lock = ReentrantLock()
    private val exactBehaviors = HashMap<Any?, FakeRequestBehavior>()
    private val queuedBehaviors = HashMap<Any?, ArrayDeque<FakeRequestBehavior>>()
    private val pendingResolvedBehaviors = HashMap<Any?, ArrayDeque<FakeRequestBehavior>>()
    private val predicateRules = ArrayList<PredicateRule>()
    private val trackedGates = LinkedHashSet<ControlledLoadGate>()
    private var defaultBehaviorProvider: ((Any?) -> FakeRequestBehavior?)? = null

    fun setExact(model: Any?, behavior: FakeRequestBehavior) {
        prepareBehavior(behavior)
        lock.withLock { exactBehaviors[model] = behavior }
    }

    fun setPredicate(predicate: (Any?) -> Boolean, behavior: FakeRequestBehavior) {
        prepareBehavior(behavior)
        lock.withLock { predicateRules.add(PredicateRule(predicate, fixedBehavior = behavior)) }
    }

    fun setPredicateProvider(
        predicate: (Any?) -> Boolean,
        provider: (Any?) -> FakeRequestBehavior,
    ) {
        lock.withLock { predicateRules.add(PredicateRule(predicate, provider = provider)) }
    }

    fun enqueue(model: Any?, behaviors: List<FakeRequestBehavior>) {
        for (behavior in behaviors) {
            prepareBehavior(behavior)
        }
        lock.withLock {
            val queue = queuedBehaviors.getOrPut(model) { ArrayDeque() }
            for (behavior in behaviors) {
                queue.addLast(behavior)
            }
        }
    }

    fun setDefault(behavior: FakeRequestBehavior?) {
        if (behavior != null) {
            prepareBehavior(behavior)
        }
        lock.withLock { defaultBehaviorProvider = behavior?.let { fixed -> { _ -> fixed } } }
    }

    fun setDefaultProvider(provider: ((Any?) -> FakeRequestBehavior?)?) {
        lock.withLock { defaultBehaviorProvider = provider }
    }

    fun clear(model: Any?) {
        lock.withLock {
            exactBehaviors.remove(model)
            queuedBehaviors.remove(model)
            pendingResolvedBehaviors.remove(model)
        }
    }

    fun clearAll() {
        lock.withLock {
            exactBehaviors.clear()
            queuedBehaviors.clear()
            pendingResolvedBehaviors.clear()
            predicateRules.clear()
            defaultBehaviorProvider = null
        }
    }

    fun cancelAllTrackedGates() {
        val snapshot =
            lock.withLock {
                val list = ArrayList(trackedGates)
                trackedGates.clear()
                list
            }
        for (gate in snapshot) {
            gate.cancel()
        }
    }

    fun isStaticMemoryHit(model: Any): Boolean =
        when (val behavior = peekWithoutInvokingProviders(model)) {
            is FakeRequestBehavior.MemoryCacheHit -> true
            is FakeRequestBehavior.ImmediateSuccess ->
                behavior.dataSource == CoreDataSource.MEMORY_CACHE
            else -> false
        }

    fun peekWithoutInvokingProviders(model: Any?): FakeRequestBehavior? =
        lock.withLock {
            pendingResolvedBehaviors[model]?.firstOrNull()
                ?: queuedBehaviors[model]?.firstOrNull()
                ?: exactBehaviors[model]
                ?: matchingFixedPredicateLocked(model)
        }

    fun resolveForMemoryCacheHit(model: Any): PlatformImage? {
        val behavior =
            lock.withLock {
                val pendingQueue = pendingResolvedBehaviors[model]
                val resolved =
                    if (pendingQueue != null && pendingQueue.isNotEmpty()) {
                        pendingQueue.first()
                    } else {
                        val next = resolveNextBehaviorLocked(model)
                        if (next != null && !isMemoryHitBehavior(next)) {
                            val shouldCache =
                                queuedBehaviors[model]?.isEmpty() != false &&
                                    !exactBehaviors.containsKey(model)
                            if (shouldCache) {
                                pendingResolvedBehaviors
                                    .getOrPut(model) { ArrayDeque() }
                                    .addLast(next)
                            }
                        }
                        next
                    }
                if (resolved != null && isMemoryHitBehavior(resolved)) {
                    consumeMemoryHitLocked(model, resolved)
                    resolved
                } else {
                    null
                }
            }
        if (behavior != null) {
            prepareBehavior(behavior)
        }
        return extractMemoryHitImage(behavior)
    }

    fun consume(model: Any?): FakeRequestBehavior? {
        val resolved =
            lock.withLock {
                val pendingQueue = pendingResolvedBehaviors[model]
                val queue = queuedBehaviors[model]
                when {
                    pendingQueue != null && pendingQueue.isNotEmpty() -> {
                        val item = pendingQueue.removeFirst()
                        if (pendingQueue.isEmpty()) {
                            pendingResolvedBehaviors.remove(model)
                        }
                        item
                    }
                    queue != null && queue.isNotEmpty() -> {
                        val item = queue.removeFirst()
                        if (queue.isEmpty()) {
                            queuedBehaviors.remove(model)
                        }
                        item
                    }
                    else -> resolveNextBehaviorLocked(model)
                }
            }
        if (resolved != null) {
            prepareBehavior(resolved)
        }
        return resolved
    }

    private fun prepareBehavior(behavior: FakeRequestBehavior) {
        when (behavior) {
            is FakeRequestBehavior.MemoryCacheHit -> onRegisterImage(behavior.image)
            is FakeRequestBehavior.ImmediateSuccess -> onRegisterImage(behavior.image)
            is FakeRequestBehavior.ImmediateFailure -> Unit
            is FakeRequestBehavior.Gated -> {
                behavior.gate.bindImageTypeRegistrar(onRegisterImage)
                lock.withLock { trackedGates.add(behavior.gate) }
            }
            is FakeRequestBehavior.Progressive -> {
                for (emission in behavior.emissions) {
                    onRegisterImage(emission.image)
                }
            }
        }
    }

    private fun consumeMemoryHitLocked(model: Any, resolved: FakeRequestBehavior) {
        val pendingQueue = pendingResolvedBehaviors[model]
        if (pendingQueue != null && pendingQueue.firstOrNull() === resolved) {
            pendingQueue.removeFirst()
            if (pendingQueue.isEmpty()) {
                pendingResolvedBehaviors.remove(model)
            }
        } else {
            val queue = queuedBehaviors[model]
            if (queue != null && queue.firstOrNull() === resolved) {
                queue.removeFirst()
                if (queue.isEmpty()) {
                    queuedBehaviors.remove(model)
                }
            }
        }
    }

    private fun matchingFixedPredicateLocked(model: Any?): FakeRequestBehavior? {
        var matched: FakeRequestBehavior? = null
        for (i in predicateRules.lastIndex downTo 0) {
            val rule = predicateRules[i]
            if (rule.fixedBehavior != null && rule.predicate(model)) {
                matched = rule.fixedBehavior
                break
            }
        }
        return matched
    }

    private fun resolveNextBehaviorLocked(model: Any?): FakeRequestBehavior? {
        val queued = queuedBehaviors[model]?.firstOrNull()
        val exact = if (exactBehaviors.containsKey(model)) exactBehaviors[model] else null
        var matchedPredicate: FakeRequestBehavior? = null
        if (queued == null && exact == null) {
            for (i in predicateRules.lastIndex downTo 0) {
                val rule = predicateRules[i]
                if (rule.predicate(model)) {
                    matchedPredicate = rule.resolve(model)
                    break
                }
            }
        }
        return queued ?: exact ?: matchedPredicate ?: defaultBehaviorProvider?.invoke(model)
    }

    private fun isMemoryHitBehavior(behavior: FakeRequestBehavior): Boolean =
        behavior is FakeRequestBehavior.MemoryCacheHit ||
            (behavior is FakeRequestBehavior.ImmediateSuccess &&
                behavior.dataSource == CoreDataSource.MEMORY_CACHE)

    private fun extractMemoryHitImage(behavior: FakeRequestBehavior?): PlatformImage? =
        when (behavior) {
            is FakeRequestBehavior.MemoryCacheHit -> behavior.image
            is FakeRequestBehavior.ImmediateSuccess ->
                if (behavior.dataSource == CoreDataSource.MEMORY_CACHE) behavior.image else null
            else -> null
        }
}

@Suppress("LongParameterList")
private class MutableRecordedRequest(
    val id: Long,
    val model: Any?,
    var width: Int,
    var height: Int,
    var rawTargetWidth: Int,
    var rawTargetHeight: Int,
    var config: RequestConfig,
    var isCancelled: Boolean = false,
    var startCount: Int = 0,
    var completionCount: Int = 0,
    var failureCount: Int = 0,
    var dataSource: CoreDataSource? = null,
    var engineKeyAttached: Boolean = false,
    var fetcherAttached: Boolean = false,
    var pendingMemoryHit: Boolean = false,
    var priority: CorePriority = CorePriority.NORMAL,
    var signature: CoreKey = CoreEmptySignature,
    var options: CoreOptions = CoreOptions(),
    var transformations: Map<KClass<*>, CoreTransformation<*>> = emptyMap(),
    var isMemoryCacheable: Boolean = true,
    var probedResourceDiskCache: Boolean = false,
    var probedDataDiskCache: Boolean = false,
) {
    fun applyEngineKey(key: CoreEngineKey, isMemoryCacheable: Boolean) {
        this.width = key.width
        this.height = key.height
        this.signature = key.signature
        this.options = key.options
        this.transformations = key.transformations
        this.isMemoryCacheable = isMemoryCacheable
        this.engineKeyAttached = true
    }

    fun toSnapshot(): RecordedRequest {
        val targetWidth = width
        val targetHeight = height
        val targetPriority = priority
        val targetSignature = signature
        val targetOptions = options
        val targetTransformations = transformations
        val targetMemoryCacheable = isMemoryCacheable
        val targetDiskCacheStrategy = inferDiskCacheStrategy()
        val builtConfig =
            RequestConfig.builder()
                .apply {
                    if (
                        targetWidth != CoreTarget.SIZE_ORIGINAL ||
                            targetHeight != CoreTarget.SIZE_ORIGINAL
                    ) {
                        override(targetWidth, targetHeight)
                    }
                    priority(targetPriority)
                    signature(targetSignature)
                    options(targetOptions)
                    if (targetTransformations.isNotEmpty()) {
                        transformations(targetTransformations)
                    }
                    memoryCacheable(targetMemoryCacheable)
                    diskCacheStrategy(targetDiskCacheStrategy)
                }
                .build()
        return RecordedRequest(
            model = model,
            width = width,
            height = height,
            config = builtConfig,
            isCancelled = isCancelled,
            startCount = startCount,
            completionCount = completionCount,
            failureCount = failureCount,
            dataSource = dataSource,
        )
    }

    private fun inferDiskCacheStrategy(): CoreDiskCacheStrategy =
        when {
            !probedResourceDiskCache && !probedDataDiskCache && fetcherAttached ->
                CoreDiskCacheStrategy.NONE
            probedResourceDiskCache && !probedDataDiskCache -> CoreDiskCacheStrategy.RESOURCE
            !probedResourceDiskCache && probedDataDiskCache -> CoreDiskCacheStrategy.DATA
            else -> config.diskCacheStrategy
        }
}

@Suppress("TooManyFunctions")
private class RequestRecorder {
    private val lock = ReentrantLock()
    private val recordedEntries = ArrayList<MutableRecordedRequest>()
    private val pendingEngineKeyAttach = ArrayList<MutableRecordedRequest>()
    private var nextRequestId: Long = 1L

    val recordedRequests: List<RecordedRequest>
        get() = lock.withLock { recordedEntries.map { it.toSnapshot() } }

    fun requestsFor(model: Any?): List<RecordedRequest> =
        lock.withLock { recordedEntries.filter { it.model == model }.map { it.toSnapshot() } }

    fun clear() {
        lock.withLock {
            recordedEntries.clear()
            pendingEngineKeyAttach.clear()
        }
    }

    fun recordManualStart(
        model: Any?,
        width: Int,
        height: Int,
        config: RequestConfig,
    ): MutableRecordedRequest =
        lock.withLock {
            MutableRecordedRequest(
                    id = nextRequestId++,
                    model = model,
                    width = width,
                    height = height,
                    rawTargetWidth = width,
                    rawTargetHeight = height,
                    config = config,
                    startCount = 1,
                    engineKeyAttached = true,
                    fetcherAttached = true,
                )
                .also { recordedEntries.add(it) }
        }

    fun recordManualSuccess(entry: MutableRecordedRequest, dataSource: CoreDataSource) {
        lock.withLock {
            entry.completionCount++
            entry.dataSource = dataSource
        }
    }

    fun recordManualFailure(entry: MutableRecordedRequest) {
        lock.withLock { entry.failureCount++ }
    }

    fun recordManualCancel(entry: MutableRecordedRequest) {
        lock.withLock { entry.isCancelled = true }
    }

    fun isCompletedOrFailed(entry: MutableRecordedRequest): Boolean =
        lock.withLock { entry.completionCount > 0 || entry.failureCount > 0 }

    fun updateDataSource(entry: MutableRecordedRequest, dataSource: CoreDataSource) {
        lock.withLock { entry.dataSource = dataSource }
    }

    fun updatePriority(entry: MutableRecordedRequest, priority: CorePriority) {
        lock.withLock { entry.priority = priority }
    }

    fun markCancelled(entry: MutableRecordedRequest) {
        lock.withLock { entry.isCancelled = true }
    }

    fun onListenerRequestStarted(model: Any?) {
        lock.withLock {
            val entry =
                MutableRecordedRequest(
                    id = nextRequestId++,
                    model = model,
                    width = CoreTarget.SIZE_ORIGINAL,
                    height = CoreTarget.SIZE_ORIGINAL,
                    rawTargetWidth = CoreTarget.SIZE_ORIGINAL,
                    rawTargetHeight = CoreTarget.SIZE_ORIGINAL,
                    config = RequestConfig.DEFAULT,
                    startCount = 1,
                )
            recordedEntries.add(entry)
            pendingEngineKeyAttach.add(entry)
        }
    }

    fun onMemoryCacheLookup(key: CoreKey, isHit: Boolean, hitImage: PlatformImage? = null) {
        if (key !is CoreEngineKey) {
            return
        }
        lock.withLock {
            val pending =
                pendingEngineKeyAttach.firstOrNull {
                    !it.engineKeyAttached && it.model == key.model
                }
            if (pending != null) {
                pending.applyEngineKey(key, isMemoryCacheable = true)
                pendingEngineKeyAttach.remove(pending)
                if (isHit && hitImage != null) {
                    pending.pendingMemoryHit = true
                }
            } else if (isHit && hitImage != null && !hasPendingRequestForKeyLocked(key)) {
                recordedEntries.add(createDirectMemoryHitEntryLocked(key))
            }
        }
    }

    fun onDiskCacheProbe(key: CoreKey) {
        val signature =
            when (key) {
                is CoreResourceCacheKey -> key.signature
                is CoreDataCacheKey -> key.signature
                else -> return
            }
        val width = (key as? CoreResourceCacheKey)?.width
        val height = (key as? CoreResourceCacheKey)?.height
        lock.withLock {
            val match =
                recordedEntries.lastOrNull { entry ->
                    entry.completionCount == 0 &&
                        entry.failureCount == 0 &&
                        !entry.isCancelled &&
                        (width == null || entry.width == width) &&
                        (height == null || entry.height == height)
                }
            if (match != null) {
                match.signature = signature
                when (key) {
                    is CoreResourceCacheKey -> match.probedResourceDiskCache = true
                    is CoreDataCacheKey -> match.probedDataDiskCache = true
                }
            }
        }
    }

    fun attachFetcherRequest(
        model: Any,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): MutableRecordedRequest =
        lock.withLock {
            val pendingUnattached =
                pendingEngineKeyAttach.firstOrNull { !it.engineKeyAttached && it.model == model }
            val existingAttached =
                if (pendingUnattached == null) {
                    findUnattachedFetcherEntryLocked(model, width, height, options)
                } else {
                    null
                }
            when {
                pendingUnattached != null -> {
                    pendingUnattached.width = width
                    pendingUnattached.height = height
                    pendingUnattached.options = options
                    pendingUnattached.isMemoryCacheable = false
                    pendingUnattached.engineKeyAttached = true
                    pendingUnattached.fetcherAttached = true
                    pendingEngineKeyAttach.remove(pendingUnattached)
                    pendingUnattached
                }
                existingAttached != null -> {
                    existingAttached.fetcherAttached = true
                    existingAttached
                }
                else ->
                    MutableRecordedRequest(
                            id = nextRequestId++,
                            model = model,
                            width = width,
                            height = height,
                            rawTargetWidth = width,
                            rawTargetHeight = height,
                            config =
                                RequestConfig.builder()
                                    .override(width, height)
                                    .options(options)
                                    .build(),
                            startCount = 1,
                            engineKeyAttached = true,
                            fetcherAttached = true,
                        )
                        .also {
                            it.options = options
                            recordedEntries.add(it)
                        }
            }
        }

    fun onListenerResourceReady(
        model: Any,
        targetWidth: Int,
        targetHeight: Int,
        dataSource: CoreDataSource,
    ) {
        lock.withLock {
            val entry = findMatchingActiveEntryLocked(model, targetWidth, targetHeight)
            if (entry != null) {
                pendingEngineKeyAttach.remove(entry)
                if (!entry.engineKeyAttached) {
                    entry.width = targetWidth
                    entry.height = targetHeight
                    entry.engineKeyAttached = true
                }
                entry.rawTargetWidth = targetWidth
                entry.rawTargetHeight = targetHeight
                entry.completionCount++
                entry.dataSource = dataSource
                entry.pendingMemoryHit = false
            } else {
                recordedEntries.add(
                    MutableRecordedRequest(
                        id = nextRequestId++,
                        model = model,
                        width = targetWidth,
                        height = targetHeight,
                        rawTargetWidth = targetWidth,
                        rawTargetHeight = targetHeight,
                        config =
                            RequestConfig.builder().override(targetWidth, targetHeight).build(),
                        startCount = 1,
                        completionCount = 1,
                        dataSource = dataSource,
                        engineKeyAttached = true,
                        fetcherAttached = true,
                    )
                )
            }
        }
    }

    fun onListenerLoadFailed(model: Any?, targetWidth: Int, targetHeight: Int) {
        lock.withLock {
            if (model == null) {
                recordedEntries.add(
                    MutableRecordedRequest(
                        id = nextRequestId++,
                        model = null,
                        width = targetWidth,
                        height = targetHeight,
                        rawTargetWidth = targetWidth,
                        rawTargetHeight = targetHeight,
                        config =
                            RequestConfig.builder().override(targetWidth, targetHeight).build(),
                        startCount = 1,
                        failureCount = 1,
                        engineKeyAttached = true,
                        fetcherAttached = true,
                    )
                )
            } else {
                val entry = findMatchingActiveEntryLocked(model, targetWidth, targetHeight)
                if (entry != null) {
                    pendingEngineKeyAttach.remove(entry)
                    if (!entry.engineKeyAttached) {
                        entry.width = targetWidth
                        entry.height = targetHeight
                        entry.engineKeyAttached = true
                    }
                    entry.rawTargetWidth = targetWidth
                    entry.rawTargetHeight = targetHeight
                    entry.failureCount++
                }
            }
        }
    }

    private fun hasPendingRequestForKeyLocked(key: CoreEngineKey): Boolean =
        recordedEntries.any {
            it.model == key.model &&
                it.width == key.width &&
                it.height == key.height &&
                it.completionCount == 0 &&
                it.failureCount == 0 &&
                !it.isCancelled
        }

    private fun createDirectMemoryHitEntryLocked(key: CoreEngineKey): MutableRecordedRequest =
        MutableRecordedRequest(
            id = nextRequestId++,
            model = key.model,
            width = key.width,
            height = key.height,
            rawTargetWidth = key.width,
            rawTargetHeight = key.height,
            config =
                RequestConfig.builder()
                    .override(key.width, key.height)
                    .signature(key.signature)
                    .options(key.options)
                    .transformations(key.transformations)
                    .memoryCacheable(true)
                    .build(),
            startCount = 1,
            completionCount = 1,
            dataSource = CoreDataSource.MEMORY_CACHE,
            engineKeyAttached = true,
            fetcherAttached = true,
        )

    private fun findUnattachedFetcherEntryLocked(
        model: Any,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): MutableRecordedRequest? =
        recordedEntries.firstOrNull { entry ->
            !entry.fetcherAttached &&
                entry.model == model &&
                entry.width == width &&
                entry.height == height &&
                entry.options == options &&
                entry.completionCount == 0 &&
                entry.failureCount == 0 &&
                !entry.isCancelled
        }

    private fun findMatchingActiveEntryLocked(
        model: Any,
        targetWidth: Int,
        targetHeight: Int,
    ): MutableRecordedRequest? =
        recordedEntries.firstOrNull { entry ->
            entry.model == model &&
                entry.completionCount == 0 &&
                entry.failureCount == 0 &&
                !entry.isCancelled &&
                (!entry.engineKeyAttached ||
                    (entry.width == targetWidth && entry.height == targetHeight) ||
                    entry.rawTargetWidth == targetWidth)
        }
            ?: recordedEntries.firstOrNull { entry ->
                entry.model == model &&
                    entry.completionCount == 0 &&
                    entry.failureCount == 0 &&
                    !entry.isCancelled
            }
}

private class TrackingRequestListener(private val recorder: RequestRecorder) :
    CoreExperimentalRequestListener<PlatformImage> {
    override fun onRequestStarted(model: Any?) {
        recorder.onListenerRequestStarted(model)
    }

    override fun onResourceReady(
        resource: PlatformImage,
        model: Any,
        target: CoreTarget<PlatformImage, *>,
        dataSource: CoreDataSource,
        isFirstResource: Boolean,
    ): Boolean {
        var targetWidth = CoreTarget.SIZE_ORIGINAL
        var targetHeight = CoreTarget.SIZE_ORIGINAL
        target.getSize { w, h ->
            targetWidth = w
            targetHeight = h
        }
        recorder.onListenerResourceReady(model, targetWidth, targetHeight, dataSource)
        return false
    }

    override fun onLoadFailed(
        e: CoreGlideException?,
        model: Any?,
        target: CoreTarget<PlatformImage, *>,
        isFirstResource: Boolean,
    ): Boolean {
        var targetWidth = CoreTarget.SIZE_ORIGINAL
        var targetHeight = CoreTarget.SIZE_ORIGINAL
        target.getSize { w, h ->
            targetWidth = w
            targetHeight = h
        }
        recorder.onListenerLoadFailed(model, targetWidth, targetHeight)
        return false
    }
}

private class TrackingLruMemoryCache(maxSizeBytes: Long, private val onEvicted: (CoreKey) -> Unit) :
    LruCoreMemoryCache(maxSizeBytes) {
    override fun onItemEvicted(key: CoreKey, item: CoreResource<*>?) {
        onEvicted(key)
        super.onItemEvicted(key, item)
    }
}

@Suppress("TooManyFunctions")
private class TrackingMemoryCache(
    maxSizeBytes: Long,
    private val behaviorResolver: (Any) -> PlatformImage?,
    private val onMemoryLookup: (CoreKey, Boolean, PlatformImage?) -> Unit,
    private val onRegisterImageType: (PlatformImage) -> Unit,
) : CoreMemoryCache {
    private val cacheLock = ReentrantLock()
    private val lru =
        TrackingLruMemoryCache(maxSizeBytes) { key ->
            cacheLock.withLock { cachedKeys.remove(key) }
        }
    private val cachedKeys = LinkedHashSet<CoreKey>()
    private val recentEngineKeys = LinkedHashSet<CoreEngineKey>()

    override val currentSize: Long
        get() = lru.currentSize

    override val maxSize: Long
        get() = lru.maxSize

    override fun setSizeMultiplier(multiplier: Float) {
        lru.setSizeMultiplier(multiplier)
    }

    override fun remove(key: CoreKey): CoreResource<*>? {
        recordEngineKey(key)
        val fromLru =
            cacheLock.withLock {
                cachedKeys.remove(key)
                lru.remove(key)
            }
        var result: CoreResource<*>? = fromLru
        if (fromLru != null) {
            onMemoryLookup(key, true, fromLru.get() as? PlatformImage)
        } else {
            val scriptedImage = if (key is CoreEngineKey) behaviorResolver(key.model) else null
            if (scriptedImage != null) {
                onRegisterImageType(scriptedImage)
                onMemoryLookup(key, true, scriptedImage)
                result = SimplePlatformImageResource(scriptedImage)
            } else {
                onMemoryLookup(key, false, null)
            }
        }
        return result
    }

    override fun put(key: CoreKey, resource: CoreResource<*>?): CoreResource<*>? =
        cacheLock.withLock {
            if (resource != null) {
                cachedKeys.add(key)
            } else {
                cachedKeys.remove(key)
            }
            lru.put(key, resource)
        }

    override fun setResourceRemovedListener(listener: CoreMemoryCache.ResourceRemovedListener?) {
        lru.setResourceRemovedListener(listener)
    }

    override fun clearMemory() {
        cacheLock.withLock {
            cachedKeys.clear()
            recentEngineKeys.clear()
            lru.clearMemory()
        }
    }

    override fun trimMemory(pressure: MemoryPressure) {
        cacheLock.withLock { lru.trimMemory(pressure) }
    }

    fun containsExact(key: CoreEngineKey): Boolean =
        cacheLock.withLock { key in cachedKeys && lru.contains(key) }

    fun containsAnyForModel(model: Any): Boolean =
        cacheLock.withLock {
            cachedKeys.any { it is CoreEngineKey && it.model == model && lru.contains(it) }
        }

    fun containsForModelAndSize(model: Any, width: Int, height: Int): Boolean =
        cacheLock.withLock {
            cachedKeys.any {
                it is CoreEngineKey &&
                    it.model == model &&
                    it.width == width &&
                    it.height == height &&
                    lru.contains(it)
            }
        }

    fun recentKeysFor(model: Any): List<CoreEngineKey> =
        cacheLock.withLock { recentEngineKeys.filter { it.model == model } }

    fun recentKeysFor(model: Any, width: Int, height: Int): List<CoreEngineKey> =
        cacheLock.withLock {
            recentEngineKeys.filter {
                it.model == model && it.width == width && it.height == height
            }
        }

    private fun recordEngineKey(key: CoreKey) {
        if (key is CoreEngineKey) {
            cacheLock.withLock {
                if (recentEngineKeys.size >= MAX_TRACKED_KEYS) {
                    val oldest = recentEngineKeys.firstOrNull()
                    if (oldest != null) {
                        recentEngineKeys.remove(oldest)
                    }
                }
                recentEngineKeys.add(key)
            }
        }
    }

    private companion object {
        private const val MAX_TRACKED_KEYS = 1024
    }
}

private class TrackingDiskCache(private val onProbe: (CoreKey) -> Unit) :
    CoreDiskCache by NoOpDiskCache() {
    override suspend fun get(key: CoreKey): CoreDiskCache.Snapshot? {
        onProbe(key)
        return null
    }
}

private class FakeFetchData(
    val model: Any,
    val resolvedImage: PlatformImage,
    val recordedRequest: MutableRecordedRequest,
)

private class FakeModelLoaderFactory(
    private val behaviors: BehaviorRegistry,
    private val recorder: RequestRecorder,
    private val onRegisterImage: (PlatformImage) -> Unit,
) : CoreModelLoaderFactory<Any, FakeFetchData> {
    override fun build(
        multiFactory: CoreMultiModelLoaderFactory
    ): CoreModelLoader<Any, FakeFetchData> =
        object : CoreModelLoader<Any, FakeFetchData> {
            override fun handles(model: Any): Boolean = true

            override fun buildLoadData(
                model: Any,
                width: Int,
                height: Int,
                options: CoreOptions,
            ): CoreModelLoader.LoadData<FakeFetchData> {
                val recorded = recorder.attachFetcherRequest(model, width, height, options)
                val behavior = behaviors.consume(model)
                return CoreModelLoader.LoadData(
                    sourceKey = CoreObjectKey(model),
                    fetcher = FakeDataFetcher(model, behavior, recorded, recorder, onRegisterImage),
                )
            }
        }

    override fun teardown() = Unit
}

private class FakeDataFetcher(
    private val model: Any,
    private val behavior: FakeRequestBehavior?,
    private val recorded: MutableRecordedRequest,
    private val recorder: RequestRecorder,
    private val onRegisterImage: (PlatformImage) -> Unit,
) : CoreDataFetcher<FakeFetchData> {
    private val cancelledByFetcher = AtomicBoolean(false)
    private var gateHandle: ControlledLoadGate.OutcomeHandle? = null

    override val dataClass: KClass<FakeFetchData> = FakeFetchData::class

    override val dataSource: CoreDataSource =
        when (behavior) {
            is FakeRequestBehavior.MemoryCacheHit -> CoreDataSource.MEMORY_CACHE
            is FakeRequestBehavior.ImmediateSuccess -> behavior.dataSource
            is FakeRequestBehavior.ImmediateFailure -> CoreDataSource.REMOTE
            is FakeRequestBehavior.Gated ->
                behavior.gate.currentDataSourceOrNull() ?: behavior.dataSource
            is FakeRequestBehavior.Progressive ->
                behavior.emissions.lastOrNull()?.dataSource ?: CoreDataSource.REMOTE
            null -> CoreDataSource.REMOTE
        }

    override fun loadData(
        priority: CorePriority,
        callback: CoreDataFetcher.DataCallback<in FakeFetchData>,
    ) {
        recorder.updatePriority(recorded, priority)
        when (behavior) {
            is FakeRequestBehavior.MemoryCacheHit -> deliverImage(behavior.image, callback)
            is FakeRequestBehavior.ImmediateSuccess -> deliverImage(behavior.image, callback)
            is FakeRequestBehavior.ImmediateFailure ->
                callback.onLoadFailed(toException(behavior.throwable))
            is FakeRequestBehavior.Progressive -> deliverProgressive(behavior, callback)
            is FakeRequestBehavior.Gated -> attachGate(behavior.gate, callback)
            null ->
                callback.onLoadFailed(
                    IllegalStateException("No FakeRequestBehavior configured for model: $model")
                )
        }
    }

    override fun cleanup() {
        gateHandle?.dispose()
        gateHandle = null
    }

    override fun cancel() {
        cancelledByFetcher.value = true
        recorder.markCancelled(recorded)
        gateHandle?.dispose()
        gateHandle = null
        if (behavior is FakeRequestBehavior.Gated) {
            behavior.gate.cancelFromRequest()
        }
    }

    private fun deliverImage(
        image: PlatformImage,
        callback: CoreDataFetcher.DataCallback<in FakeFetchData>,
    ) {
        onRegisterImage(image)
        callback.onDataReady(FakeFetchData(model, image, recorded))
    }

    private fun deliverProgressive(
        progressive: FakeRequestBehavior.Progressive,
        callback: CoreDataFetcher.DataCallback<in FakeFetchData>,
    ) {
        val last = progressive.emissions.lastOrNull()
        if (last == null) {
            callback.onLoadFailed(
                IllegalStateException("Progressive behavior has no emissions for $model")
            )
        } else {
            deliverImage(last.image, callback)
        }
    }

    private fun attachGate(
        gate: ControlledLoadGate,
        callback: CoreDataFetcher.DataCallback<in FakeFetchData>,
    ) {
        gate.markStarted()
        gateHandle =
            gate.attachOutcomeObserver { resolution ->
                when (resolution) {
                    is ControlledLoadGate.GateResolution.Success ->
                        deliverImage(resolution.image, callback)
                    is ControlledLoadGate.GateResolution.Failure ->
                        callback.onLoadFailed(toException(resolution.throwable))
                    is ControlledLoadGate.GateResolution.Cancelled -> {
                        recorder.markCancelled(recorded)
                        if (!cancelledByFetcher.value) {
                            callback.onLoadFailed(
                                IllegalStateException(
                                    "Load cancelled via ControlledLoadGate for $model"
                                )
                            )
                        }
                    }
                }
            }
    }

    private fun toException(throwable: Throwable): Exception =
        throwable as? Exception
            ?: CoreGlideException(throwable.message ?: "Simulated failure", throwable)
}

private class FakePlatformImageDecoder(private val onRegisterImage: (PlatformImage) -> Unit) :
    CoreResourceDecoder<FakeFetchData, PlatformImage> {
    override fun handles(source: FakeFetchData, options: CoreOptions): Boolean = true

    override fun decode(
        source: FakeFetchData,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreResource<PlatformImage> {
        onRegisterImage(source.resolvedImage)
        return SimplePlatformImageResource(source.resolvedImage)
    }
}

private class FakeFetchSourceEncoder : CoreEncoder<FakeFetchData> {
    override fun encode(data: FakeFetchData, sink: BufferedSink, options: CoreOptions): Boolean {
        sink.writeUtf8(data.model.toString())
        return true
    }
}

private class SimplePlatformImageResource(private val image: PlatformImage) :
    CoreResource<PlatformImage> {
    override val resourceClass: KClass<PlatformImage> = PlatformImage::class

    override val size: Int = image.byteSize.coerceAtLeast(0)

    override fun get(): PlatformImage = image

    override fun recycle() = Unit
}

private inline fun <T> ReentrantLock.withLock(block: () -> T): T {
    lock()
    try {
        return block()
    } finally {
        unlock()
    }
}
