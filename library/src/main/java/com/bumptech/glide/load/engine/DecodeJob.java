package com.bumptech.glide.load.engine;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.bumptech.glide.GlideBuilder.OverrideGlideThreadPriority;
import com.bumptech.glide.GlideContext;
import com.bumptech.glide.GlideExperiments;
import com.bumptech.glide.Priority;
import com.bumptech.glide.Registry;
import com.bumptech.glide.load.ContextFreeTransformations;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.EncodeStrategy;
import com.bumptech.glide.load.Key;
import com.bumptech.glide.load.Option;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.ResourceEncoder;
import com.bumptech.glide.load.TransformServices;
import com.bumptech.glide.load.Transformation;
import com.bumptech.glide.load.data.DataFetcher;
import com.bumptech.glide.load.data.DataRewinder;
import com.bumptech.glide.load.engine.cache.DiskCache;
import com.bumptech.glide.load.engine.executor.GlideExecutor;
import com.bumptech.glide.util.GlideLogger;
import com.bumptech.glide.util.LogTime;
import com.bumptech.glide.util.Synthetic;
import com.bumptech.glide.util.ThreadPriorityController;
import com.bumptech.glide.util.pool.FactoryPools.Poolable;
import com.bumptech.glide.util.pool.GlidePool;
import com.bumptech.glide.util.pool.GlideTrace;
import com.bumptech.glide.util.pool.StateVerifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * A class responsible for decoding resources either from cached data or from the original source
 * and applying transformations and transcodes.
 *
 * <p>Note: this class has a natural ordering that is inconsistent with equals.
 *
 * @param <R> The type of resource that will be transcoded from the decoded and transformed
 *     resource.
 */
class DecodeJob<R>
    implements DataFetcherGenerator.FetcherReadyCallback,
        Runnable,
        Comparable<DecodeJob<?>>,
        Poolable {
  private static final String TAG = "DecodeJob";
  private static final Object RESCHEDULING_MARKER = new Object();
  private static final ThreadLocal<Object> RUN_STATE = new ThreadLocal<>();
  private static final ThreadLocal<Throwable> HANDLED_NESTED_THROWABLE = new ThreadLocal<>();

  /**
   * {@link com.bumptech.glide.load.Option} to override the OS thread priority of the thread
   * handling the decode job.
   *
   * <p>Acceptable values are integer constants defined in {@link android.os.Process}, ranging from
   * {@link android.os.Process#THREAD_PRIORITY_LOWEST} to (-20). Any exceptions thrown will cause
   * the override to fail silently and disable overrides on any subsequent jobs.
   *
   * <p>Must have {@link com.bumptech.glide.GlideBuilder#setOverrideGlideThreadPriority(boolean)}
   * experiment enabled to be used.
   *
   * <p>This is used for a highly experimental API that may be removed in the future. Please use at
   * your own risk.
   */
  public static final Option<Supplier<Integer>> GLIDE_THREAD_PRIORITY_OVERRIDE =
      Option.memory("glide_thread_priority_override");

  private final DecodeHelper<R> decodeHelper = new DecodeHelper<>();
  private final List<Throwable> throwables = new ArrayList<>();
  private final StateVerifier stateVerifier = StateVerifier.newInstance();
  private final DiskCacheProvider diskCacheProvider;
  private final GlidePool<DecodeJob<?>> pool;
  private final DeferredEncodeManager<?> deferredEncodeManager = new DeferredEncodeManager<>();
  private final ReleaseManager releaseManager = new ReleaseManager();

  private GlideContext glideContext;

  // Description of the resource being loaded/decoded.
  private EngineKey engineKey;
  private Object model;
  private Key signature;
  private int width;
  private int height;
  private Options options;

  // How we're loading it.
  private DiskCacheStrategy diskCacheStrategy;
  private boolean onlyRetrieveFromCache;
  private Callback<R> callback;
  private Priority priority;
  private int creationOrder; // for tie-breaking with priority.

  // GlideContext and Options contain the canonical versions; these should not be here.
  @Nullable private Supplier<Integer> glideThreadPriorityOverride;
  private boolean isThreadPriorityOverridden;

  // Internal bookkeeping.
  private Stage stage;
  private RunReason runReason;
  private long startFetchTime;
  private Thread currentThread;
  private Key currentSourceKey;
  private Key currentAttemptingKey;
  private Object currentData;
  private DataSource currentDataSource;
  private DataFetcher<?> currentFetcher;

  private volatile DataFetcherGenerator currentGenerator;
  private volatile boolean isCallbackNotified;
  private volatile boolean isCancelled;
  private boolean isLoadingFromAlternateCacheKey;

  DecodeJob(DiskCacheProvider diskCacheProvider, GlidePool<DecodeJob<?>> pool) {
    this.diskCacheProvider = diskCacheProvider;
    this.pool = pool;
  }

  DecodeJob<R> init(
      GlideContext glideContext,
      EngineKey engineKey,
      Object model,
      Key signature,
      int width,
      int height,
      Class<?> resourceClass,
      Class<R> transcodeClass,
      Map<Class<?>, Transformation<?>> transformations,
      Options options,
      DiskCacheStrategy diskCacheStrategy,
      boolean isTransformationRequired,
      boolean isScaleOnlyOrNoTransform,
      boolean onlyRetrieveFromCache,
      Callback<R> callback,
      Priority priority,
      int creationOrder) {
    decodeHelper.init(
        glideContext,
        model,
        signature,
        width,
        height,
        resourceClass,
        transcodeClass,
        transformations,
        options,
        diskCacheStrategy,
        diskCacheProvider,
        isTransformationRequired,
        isScaleOnlyOrNoTransform,
        priority);
    this.glideContext = glideContext;
    this.engineKey = engineKey;
    this.model = model;
    this.signature = signature;
    this.width = width;
    this.height = height;
    this.options = options;
    this.diskCacheStrategy = diskCacheStrategy;
    this.onlyRetrieveFromCache = onlyRetrieveFromCache;
    this.callback = callback;
    this.priority = priority;
    this.creationOrder = creationOrder;
    GlideExperiments experiments = glideContext.getExperiments();
    this.glideThreadPriorityOverride =
        experiments != null && experiments.isEnabled(OverrideGlideThreadPriority.class)
            ? options.get(GLIDE_THREAD_PRIORITY_OVERRIDE)
            : null;
    this.isThreadPriorityOverridden = false;
    this.runReason = RunReason.INITIALIZE;
    return this;
  }

  /**
   * Returns true if this job will attempt to decode a resource from the disk cache, and false if it
   * will always decode from source.
   */
  boolean willDecodeFromCache() {
    Stage firstStage = getNextStage(Stage.INITIALIZE);
    return firstStage == Stage.RESOURCE_CACHE || firstStage == Stage.DATA_CACHE;
  }

  /**
   * Called when this object is no longer in use externally.
   *
   * @param isRemovedFromQueue {@code true} if we've been removed from the queue and {@link #run} is
   *     neither in progress nor will ever be called again.
   */
  void release(boolean isRemovedFromQueue) {
    if (releaseManager.release(isRemovedFromQueue)) {
      releaseInternal();
    }
  }

  /**
   * Called when we've finished encoding (either because the encode process is complete, or because
   * we don't have anything to encode).
   */
  private void onEncodeComplete() {
    if (releaseManager.onEncodeComplete()) {
      releaseInternal();
    }
  }

  /** Called when the load has failed due to a an error or a series of errors. */
  private void onLoadFailed() {
    if (releaseManager.onFailed()) {
      releaseInternal();
    }
  }

  private void releaseInternal() {
    releaseManager.reset();
    deferredEncodeManager.clear();
    decodeHelper.clear();
    isCallbackNotified = false;
    glideContext = null;
    signature = null;
    options = null;
    priority = null;
    engineKey = null;
    callback = null;
    stage = null;
    currentGenerator = null;
    currentThread = null;
    currentSourceKey = null;
    currentAttemptingKey = null;
    currentData = null;
    currentDataSource = null;
    currentFetcher = null;
    startFetchTime = 0L;
    isCancelled = false;
    isLoadingFromAlternateCacheKey = false;
    glideThreadPriorityOverride = null;
    isThreadPriorityOverridden = false;
    model = null;
    throwables.clear();
    pool.release(this);
  }

  @Override
  public int compareTo(@NonNull DecodeJob<?> other) {
    int result = priority.compareTo(other.priority);
    if (result == 0) {
      result = creationOrder - other.creationOrder;
    }
    return result;
  }

  public void cancel() {
    isCancelled = true;
    DataFetcherGenerator local = currentGenerator;
    if (local != null) {
      local.cancel();
    }
  }

  // We need to rethrow only CallbackException, but not other types of Throwables.
  @SuppressWarnings({"PMD.AvoidRethrowingException", "PMD.CompareObjectsWithEquals"})
  @Override
  public void run() {
    // This should be much more fine grained, but since Java's thread pool implementation silently
    // swallows all otherwise fatal exceptions, this will at least make it obvious to developers
    // that something is failing.
    GlideTrace.beginSectionFormat("DecodeJob#run(reason=%s, model=%s)", runReason, model);
    // Methods in the try statement can invalidate currentFetcher, so set a local variable here to
    // ensure that the fetcher is cleaned up either way.
    DataFetcher<?> localFetcher = currentFetcher;
    DataFetcherGenerator localGenerator = currentGenerator;
    Object previousRunState = RUN_STATE.get();
    RUN_STATE.set(this);
    try {
      if (isCancelled) {
        cleanupPendingGeneratorData(localGenerator);
        notifyFailed();
        return;
      }
      runWrapped();
    } catch (CallbackException e) {
      if (HANDLED_NESTED_THROWABLE.get() == e) {
        if (previousRunState != RESCHEDULING_MARKER) {
          HANDLED_NESTED_THROWABLE.remove();
        }
        throw e;
      }
      // If a callback not controlled by Glide throws an exception, we should avoid the Glide
      // specific debug logic below.
      markTerminalCompletionAfterException();
      if (previousRunState == RESCHEDULING_MARKER) {
        HANDLED_NESTED_THROWABLE.set(e);
      }
      throw e;
    } catch (Throwable t) {
      if (HANDLED_NESTED_THROWABLE.get() == t) {
        if (previousRunState != RESCHEDULING_MARKER) {
          HANDLED_NESTED_THROWABLE.remove();
        }
        throw t;
      }
      // Catch Throwable and not Exception to handle OOMs. Throwables are swallowed by our
      // usage of .submit() in GlideExecutor so we're not silently hiding crashes by doing this. We
      // are however ensuring that our callbacks are always notified when a load fails. Without this
      // notification, uncaught throwables never notify the corresponding callbacks, which can cause
      // loads to silently hang forever, a case that's especially bad for users using Futures on
      // background threads.
      if (GlideLogger.isLoggable(TAG, GlideLogger.DEBUG)) {
        GlideLogger.d(
            TAG,
            "DecodeJob threw unexpectedly" + ", isCancelled: " + isCancelled + ", stage: " + stage,
            t);
      }
      // When we're encoding or have already notified our callback, it isn't safe to notify again.
      if (stage != Stage.ENCODE && !isCallbackNotified) {
        cleanupPendingGeneratorData(localGenerator);
        if (currentGenerator != localGenerator) {
          cleanupPendingGeneratorData(currentGenerator);
        }
        deferredEncodeManager.recycleAndUnlockIfPending();
        throwables.add(t);
        boolean failedCallbackCompleted = false;
        try {
          notifyFailed();
          failedCallbackCompleted = true;
        } catch (Throwable notifyThrowable) {
          if (previousRunState == RESCHEDULING_MARKER) {
            HANDLED_NESTED_THROWABLE.set(notifyThrowable);
          }
          throw notifyThrowable;
        } finally {
          if (!failedCallbackCompleted) {
            onLoadFailed();
          }
        }
      } else {
        markTerminalCompletionAfterException();
      }
      if (previousRunState == RESCHEDULING_MARKER) {
        HANDLED_NESTED_THROWABLE.set(t);
      }
      throw t;
    } finally {
      if (previousRunState == null) {
        RUN_STATE.remove();
      } else {
        RUN_STATE.set(previousRunState);
      }
      // Keeping track of the fetcher here and calling cleanup is excessively paranoid, we call
      // close in all cases anyway.
      if (localFetcher != null) {
        localFetcher.cleanup();
      }
      GlideTrace.endSection();
    }
  }

  private void runWrapped() {
    switch (runReason) {
      case INITIALIZE:
        stage = getNextStage(Stage.INITIALIZE);
        currentGenerator = getNextGenerator();
        runGenerators();
        break;
      case SWITCH_TO_SOURCE_SERVICE:
        runGenerators();
        break;
      case DECODE_DATA:
        decodeFromRetrievedData();
        break;
      default:
        throw new IllegalStateException("Unrecognized run reason: " + runReason);
    }
  }

  private DataFetcherGenerator getNextGenerator() {
    switch (stage) {
      case RESOURCE_CACHE:
        return new ResourceCacheGenerator(decodeHelper, this);
      case DATA_CACHE:
        return new DataCacheGenerator(decodeHelper, this);
      case SOURCE:
        return new SourceGenerator(decodeHelper, this);
      case FINISHED:
        return null;
      default:
        throw new IllegalStateException("Unrecognized stage: " + stage);
    }
  }

  private void runGenerators() {
    currentThread = Thread.currentThread();
    startFetchTime = LogTime.getLogTime();
    boolean isStarted = false;
    while (!isCancelled
        && currentGenerator != null
        && !(isStarted = currentGenerator.startNext())) {
      stage = getNextStage(stage);
      currentGenerator = getNextGenerator();

      if (stage == Stage.SOURCE) {
        reschedule(RunReason.SWITCH_TO_SOURCE_SERVICE);
        return;
      }
    }
    // We've run out of stages and generators, give up.
    if ((stage == Stage.FINISHED || isCancelled) && !isStarted) {
      cleanupPendingGeneratorData(currentGenerator);
      notifyFailed();
    }

    // Otherwise a generator started a new load and we expect to be called back in
    // onDataFetcherReady.
  }

  private static void cleanupPendingGeneratorData(@Nullable DataFetcherGenerator generator) {
    if (generator instanceof SourceGenerator) {
      ((SourceGenerator) generator).cleanupPendingData();
    }
  }

  private void applyThreadPriorityOverride() {
    if (glideThreadPriorityOverride == null) {
      return;
    }
    Integer overridePriority = glideThreadPriorityOverride.get();
    if (overridePriority == null) {
      return;
    }
    int targetPriority = overridePriority.intValue();
    if (targetPriority == GlideExecutor.DEFAULT_PRIORITY) {
      return;
    }
    try {
      ThreadPriorityController.setCurrentThreadPriority(targetPriority);
      isThreadPriorityOverridden = true;
    } catch (IllegalArgumentException | SecurityException e) {
      handleThreadPriorityFailure(e);
    }
  }

  /**
   * Restores the OS priority of the Glide thread to the default thread priority of {@link
   * com.bumptech.glide.load.engine.executor.GlideExecutor} if it was overridden.
   */
  private void restoreThreadPriority() {
    if (!isThreadPriorityOverridden) {
      return;
    }
    isThreadPriorityOverridden = false;
    try {
      ThreadPriorityController.setCurrentThreadPriority(GlideExecutor.DEFAULT_PRIORITY);
    } catch (IllegalArgumentException | SecurityException e) {
      handleThreadPriorityFailure(e);
    }
  }

  private void handleThreadPriorityFailure(RuntimeException e) {
    glideThreadPriorityOverride = null;
    if (GlideLogger.isLoggable(TAG, GlideLogger.VERBOSE)) {
      GlideLogger.v(
          TAG,
          "Failed to set thread priority; using default priority for any subsequent jobs.",
          e);
    }
  }

  private void markTerminalCompletionAfterException() {
    if (stage == Stage.ENCODE) {
      onEncodeComplete();
    } else {
      onLoadFailed();
    }
  }

  private void notifyFailed() {
    restoreThreadPriority();
    setNotifiedOrThrow();
    GlideException e = new GlideException("Failed to load resource", new ArrayList<>(throwables));
    callback.onLoadFailed(e);
    onLoadFailed();
  }

  private void notifyComplete(
      Resource<R> resource, DataSource dataSource, boolean isLoadedFromAlternateCacheKey) {
    restoreThreadPriority();
    setNotifiedOrThrow();
    callback.onResourceReady(resource, dataSource, isLoadedFromAlternateCacheKey);
  }

  private void setNotifiedOrThrow() {
    stateVerifier.throwIfRecycled();
    if (isCallbackNotified) {
      Throwable lastThrown = throwables.isEmpty() ? null : throwables.get(throwables.size() - 1);
      throw new IllegalStateException("Already notified", lastThrown);
    }
    isCallbackNotified = true;
  }

  private Stage getNextStage(Stage current) {
    switch (current) {
      case INITIALIZE:
        return diskCacheStrategy.decodeCachedResource()
            ? Stage.RESOURCE_CACHE
            : getNextStage(Stage.RESOURCE_CACHE);
      case RESOURCE_CACHE:
        return diskCacheStrategy.decodeCachedData()
            ? Stage.DATA_CACHE
            : getNextStage(Stage.DATA_CACHE);
      case DATA_CACHE:
        // Skip loading from source if the user opted to only retrieve the resource from cache.
        return onlyRetrieveFromCache ? Stage.FINISHED : Stage.SOURCE;
      case SOURCE:
      case FINISHED:
        return Stage.FINISHED;
      default:
        throw new IllegalArgumentException("Unrecognized stage: " + current);
    }
  }

  @SuppressWarnings("PMD.CompareObjectsWithEquals")
  private void reschedule(RunReason runReason) {
    this.runReason = runReason;
    if (RUN_STATE.get() != this) {
      callback.reschedule(this);
      return;
    }
    RUN_STATE.set(RESCHEDULING_MARKER);
    try {
      callback.reschedule(this);
    } finally {
      RUN_STATE.set(this);
    }
  }

  @SuppressWarnings("PMD.CompareObjectsWithEquals")
  boolean isReschedulingOnCurrentThread() {
    return RUN_STATE.get() == RESCHEDULING_MARKER;
  }

  @Nullable
  GlideException prepareRescheduleFailure(Throwable t) {
    cleanupPendingGeneratorData(currentGenerator);
    if (currentFetcher != null) {
      currentFetcher.cleanup();
      currentFetcher = null;
    }
    deferredEncodeManager.recycleAndUnlockIfPending();
    restoreThreadPriority();
    if (isCallbackNotified) {
      return null;
    }
    setNotifiedOrThrow();
    throwables.add(t);
    return new GlideException("Failed to load resource", new ArrayList<>(throwables));
  }

  void completeRescheduleFailure() {
    onLoadFailed();
  }

  // This is used by SourceGenerator to ask us to switch back to our thread. Internal methods in
  // this class should call reschedule with a specific RunReason.
  @Override
  public void reschedule() {
    reschedule(RunReason.SWITCH_TO_SOURCE_SERVICE);
  }

  @Override
  public void onDataFetcherReady(
      Key sourceKey, Object data, DataFetcher<?> fetcher, DataSource dataSource, Key attemptedKey) {
    this.currentSourceKey = sourceKey;
    this.currentData = data;
    this.currentFetcher = fetcher;
    this.currentDataSource = dataSource;
    this.currentAttemptingKey = attemptedKey;
    this.isLoadingFromAlternateCacheKey = sourceKey != decodeHelper.getCacheKeys().get(0);

    if (Thread.currentThread() != currentThread) {
      reschedule(RunReason.DECODE_DATA);
    } else {
      GlideTrace.beginSection("DecodeJob.decodeFromRetrievedData");
      try {
        decodeFromRetrievedData();
      } finally {
        GlideTrace.endSection();
      }
    }
  }

  @Override
  public void onDataFetcherFailed(
      Key attemptedKey, Exception e, DataFetcher<?> fetcher, DataSource dataSource) {
    fetcher.cleanup();
    GlideException exception = new GlideException("Fetching data failed", e);
    exception.setLoggingDetails(attemptedKey, dataSource, fetcher.getDataClass());
    throwables.add(exception);
    if (Thread.currentThread() != currentThread) {
      reschedule(RunReason.SWITCH_TO_SOURCE_SERVICE);
    } else {
      runGenerators();
    }
  }

  private void decodeFromRetrievedData() {
    if (GlideLogger.isLoggable(TAG, GlideLogger.VERBOSE)) {
      logWithTimeAndKey(
          "Retrieved data",
          startFetchTime,
          "data: "
              + currentData
              + ", cache key: "
              + currentSourceKey
              + ", fetcher: "
              + currentFetcher);
    }
    applyThreadPriorityOverride();
    Resource<R> resource = null;
    try {
      try {
        resource = decodeFromData(currentFetcher, currentData, currentDataSource);
      } catch (GlideException e) {
        e.setLoggingDetails(currentAttemptingKey, currentDataSource);
        throwables.add(e);
      }
      if (resource != null) {
        notifyEncodeAndRelease(resource, currentDataSource, isLoadingFromAlternateCacheKey);
      } else {
        deferredEncodeManager.recycleAndUnlockIfPending();
        // Restore before runGenerators() so rescheduling to Stage.SOURCE or starting an async
        // fetcher cannot race or leak the overridden OS thread priority.
        restoreThreadPriority();
        runGenerators();
      }
    } finally {
      restoreThreadPriority();
    }
  }

  private void notifyEncodeAndRelease(
      Resource<R> resource, DataSource dataSource, boolean isLoadedFromAlternateCacheKey) {
    GlideTrace.beginSection("DecodeJob.notifyEncodeAndRelease");
    LockedResource<R> lockedResource = null;
    boolean notified = false;
    try {
      if (resource instanceof Initializable) {
        ((Initializable) resource).initialize();
      }

      Resource<R> result = resource;
      if (deferredEncodeManager.hasResourceToEncode()) {
        lockedResource = LockedResource.obtain(resource);
        result = lockedResource;
      }

      notified = true;
      notifyComplete(result, dataSource, isLoadedFromAlternateCacheKey);

      stage = Stage.ENCODE;
      if (deferredEncodeManager.hasResourceToEncode()) {
        deferredEncodeManager.encode(diskCacheProvider, options);
      }
    } finally {
      if (!notified && resource != null) {
        resource.recycle();
      }
      if (lockedResource != null) {
        lockedResource.unlock();
      }
      if (notified) {
        deferredEncodeManager.unlockIfPending();
      } else {
        deferredEncodeManager.recycleAndUnlockIfPending();
      }
      GlideTrace.endSection();
    }
    // Call onEncodeComplete outside the finally block so that it's not called before DecodeJob.run()
    // finishes handling any exception thrown above.
    onEncodeComplete();
  }

  private <Data> Resource<R> decodeFromData(
      DataFetcher<?> fetcher, Data data, DataSource dataSource) throws GlideException {
    try {
      if (data == null) {
        return null;
      }
      long startTime = LogTime.getLogTime();
      Resource<R> result = decodeFromFetcher(data, dataSource);
      if (GlideLogger.isLoggable(TAG, GlideLogger.VERBOSE)) {
        logWithTimeAndKey("Decoded result " + result, startTime);
      }
      return result;
    } finally {
      fetcher.cleanup();
      currentFetcher = null;
    }
  }

  @SuppressWarnings("unchecked")
  private <Data> Resource<R> decodeFromFetcher(Data data, DataSource dataSource)
      throws GlideException {
    LoadPath<Data, ?, R> path = decodeHelper.getLoadPath((Class<Data>) data.getClass());
    return runLoadPath(data, dataSource, path);
  }

  @NonNull
  private Options getOptionsWithHardwareConfig(DataSource dataSource) {
    return DecodePlatformPolicy.getOptionsWithHardwareConfig(
        this.options, dataSource, decodeHelper.isScaleOnlyOrNoTransform());
  }

  private <Data, ResourceType> Resource<R> runLoadPath(
      Data data, DataSource dataSource, LoadPath<Data, ResourceType, R> path)
      throws GlideException {
    Options options = getOptionsWithHardwareConfig(dataSource);
    DataRewinder<Data> rewinder = glideContext.getRegistry().getRewinder(data);
    try {
      // ResourceType in DecodeCallback below is required for compilation to work with gradle.
      return path.load(
          rewinder, options, width, height, new DecodeCallback<ResourceType>(dataSource));
    } finally {
      rewinder.cleanup();
    }
  }

  private void logWithTimeAndKey(String message, long startTime) {
    logWithTimeAndKey(message, startTime, null /*extraArgs*/);
  }

  private void logWithTimeAndKey(String message, long startTime, String extraArgs) {
    GlideLogger.v(
        TAG,
        message
            + " in "
            + LogTime.getElapsedMillis(startTime)
            + ", load key: "
            + engineKey
            + (extraArgs != null ? ", " + extraArgs : "")
            + ", thread: "
            + Thread.currentThread().getName());
  }

  @NonNull
  @Override
  public StateVerifier getVerifier() {
    return stateVerifier;
  }

  @Synthetic
  @NonNull
  <Z> Resource<Z> onResourceDecoded(DataSource dataSource, @NonNull Resource<Z> decoded) {
    deferredEncodeManager.recycleAndUnlockIfPending();
    @SuppressWarnings("unchecked")
    Class<Z> resourceSubClass = (Class<Z>) decoded.get().getClass();
    Transformation<Z> appliedTransformation = null;
    Resource<Z> transformed = decoded;
    if (dataSource != DataSource.RESOURCE_DISK_CACHE) {
      appliedTransformation = decodeHelper.getTransformation(resourceSubClass);
      if (shouldBypassSoftwareTransformation(decoded)) {
        if (GlideLogger.isLoggable(TAG, GlideLogger.VERBOSE)) {
          GlideLogger.v(
              TAG,
              "Bypassing software transformations for resource: "
                  + decoded.get()
                  + " with transformation: "
                  + appliedTransformation);
        }
      } else if (ContextFreeTransformations.isContextFree(appliedTransformation)) {
        transformed =
            ContextFreeTransformations.transform(
                appliedTransformation, getTransformServices(), decoded, width, height);
      } else {
        transformed = appliedTransformation.transform(glideContext, decoded, width, height);
      }
    }
    // TODO: Make this the responsibility of the Transformation.
    if (!decoded.equals(transformed)) {
      decoded.recycle();
    }

    final EncodeStrategy encodeStrategy;
    final ResourceEncoder<Z> encoder;
    if (decodeHelper.isResourceEncoderAvailable(transformed)) {
      encoder = decodeHelper.getResultEncoder(transformed);
      encodeStrategy = encoder.getEncodeStrategy(options);
    } else {
      encoder = null;
      encodeStrategy = EncodeStrategy.NONE;
    }

    Resource<Z> result = transformed;
    boolean isFromAlternateCacheKey = !decodeHelper.isSourceKey(currentSourceKey);
    if (diskCacheStrategy.isResourceCacheable(
        isFromAlternateCacheKey, dataSource, encodeStrategy)) {
      if (encoder == null) {
        throw new Registry.NoResultEncoderAvailableException(transformed.get().getClass());
      }
      final Key key;
      switch (encodeStrategy) {
        case SOURCE:
          key = new DataCacheKey(currentSourceKey, signature);
          break;
        case TRANSFORMED:
          key =
              new ResourceCacheKey(
                  decodeHelper.getArrayPool(),
                  currentSourceKey,
                  signature,
                  width,
                  height,
                  appliedTransformation,
                  resourceSubClass,
                  options);
          break;
        default:
          throw new IllegalArgumentException("Unknown strategy: " + encodeStrategy);
      }

      LockedResource<Z> lockedResult = LockedResource.obtain(transformed);
      deferredEncodeManager.init(key, encoder, lockedResult);
      result = lockedResult;
    }
    return result;
  }

  /**
   * Returns {@code true} if we should bypass applying software transformations to the decoded
   * resource.
   *
   * <p>Delegates to {@link DecodePlatformPolicy}, which on Android O+ checks whether the resource
   * is a hardware bitmap and both hardware-config and bypass options are enabled.
   */
  private <Z> boolean shouldBypassSoftwareTransformation(Resource<Z> decoded) {
    return DecodePlatformPolicy.shouldBypassSoftwareTransformation(decoded, options);
  }

  @NonNull
  private TransformServices getTransformServices() {
    TransformServices services = glideContext != null ? glideContext.getTransformServices() : null;
    if (services != null) {
      return services;
    }
    return TransformServices.builder()
        .setArrayPool(glideContext != null ? decodeHelper.getArrayPool() : null)
        .setPlatformContext(glideContext)
        .build();
  }

  private final class DecodeCallback<Z> implements DecodePath.DecodeCallback<Z> {

    private final DataSource dataSource;

    @Synthetic
    DecodeCallback(DataSource dataSource) {
      this.dataSource = dataSource;
    }

    @NonNull
    @Override
    public Resource<Z> onResourceDecoded(@NonNull Resource<Z> decoded) {
      return DecodeJob.this.onResourceDecoded(dataSource, decoded);
    }
  }

  /**
   * Responsible for indicating when it is safe for the job to be cleared and returned to the pool.
   */
  private static class ReleaseManager {
    private boolean isReleased;
    private boolean isEncodeComplete;
    private boolean isFailed;

    @Synthetic
    ReleaseManager() {}

    synchronized boolean release(boolean isRemovedFromQueue) {
      isReleased = true;
      return isComplete(isRemovedFromQueue);
    }

    synchronized boolean onEncodeComplete() {
      isEncodeComplete = true;
      return isComplete(false /*isRemovedFromQueue*/);
    }

    synchronized boolean onFailed() {
      isFailed = true;
      return isComplete(false /*isRemovedFromQueue*/);
    }

    synchronized void reset() {
      isEncodeComplete = false;
      isReleased = false;
      isFailed = false;
    }

    private boolean isComplete(boolean isRemovedFromQueue) {
      return (isFailed || isRemovedFromQueue || isEncodeComplete) && isReleased;
    }
  }

  /**
   * Allows transformed resources to be encoded after the transcoded result is already delivered to
   * requestors.
   */
  private static class DeferredEncodeManager<Z> {
    private Key key;
    private ResourceEncoder<Z> encoder;
    private LockedResource<Z> toEncode;

    @Synthetic
    DeferredEncodeManager() {}

    // We just need the encoder and resource type to match, which this will enforce.
    @SuppressWarnings("unchecked")
    <X> void init(Key key, ResourceEncoder<X> encoder, LockedResource<X> toEncode) {
      recycleAndUnlockIfPending();
      this.key = key;
      this.encoder = (ResourceEncoder<Z>) encoder;
      this.toEncode = (LockedResource<Z>) toEncode;
    }

    void encode(DiskCacheProvider diskCacheProvider, Options options) {
      GlideTrace.beginSection("DecodeJob.encode");
      try {
        diskCacheProvider
            .getDiskCache()
            .put(key, new DataCacheWriter<>(encoder, toEncode, options));
      } finally {
        unlockIfPending();
        GlideTrace.endSection();
      }
    }

    void unlockIfPending() {
      LockedResource<Z> pending = toEncode;
      if (pending != null) {
        clear();
        pending.unlock();
      }
    }

    void recycleAndUnlockIfPending() {
      LockedResource<Z> pending = toEncode;
      if (pending != null) {
        clear();
        pending.recycle();
        pending.unlock();
      }
    }

    boolean hasResourceToEncode() {
      return toEncode != null;
    }

    void clear() {
      key = null;
      encoder = null;
      toEncode = null;
    }
  }

  interface Callback<R> {

    void onResourceReady(
        Resource<R> resource, DataSource dataSource, boolean isLoadedFromAlternateCacheKey);

    void onLoadFailed(GlideException e);

    void reschedule(DecodeJob<?> job);
  }

  interface DiskCacheProvider {
    DiskCache getDiskCache();
  }

  /** Why we're being executed again. */
  private enum RunReason {
    /** The first time we've been submitted. */
    INITIALIZE,
    /** We want to switch from the disk cache service to the source executor. */
    SWITCH_TO_SOURCE_SERVICE,
    /**
     * We retrieved some data on a thread we don't own and want to switch back to our thread to
     * process the data.
     */
    DECODE_DATA,
  }

  /** Where we're trying to decode data from. */
  private enum Stage {
    /** The initial stage. */
    INITIALIZE,
    /** Decode from a cached resource. */
    RESOURCE_CACHE,
    /** Decode from cached source data. */
    DATA_CACHE,
    /** Decode from retrieved source. */
    SOURCE,
    /** Encoding transformed resources after a successful load. */
    ENCODE,
    /** No more viable stages. */
    FINISHED,
  }
}
