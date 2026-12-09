package com.bumptech.glide.load.engine;

import androidx.annotation.GuardedBy;
import androidx.annotation.NonNull;
import androidx.annotation.VisibleForTesting;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.engine.EngineResource.ResourceListener;
import com.bumptech.glide.load.engine.executor.GlideExecutor;
import com.bumptech.glide.request.ResourceCallback;
import com.bumptech.glide.util.Executors;
import com.bumptech.glide.util.Preconditions;
import com.bumptech.glide.util.Synthetic;
import com.bumptech.glide.util.pool.FactoryPools.Poolable;
import com.bumptech.glide.util.pool.GlidePool;
import com.bumptech.glide.util.pool.StateVerifier;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A class that manages a load by adding and removing callbacks for for the load and notifying
 * callbacks when the load completes.
 */
class EngineJob<R> implements DecodeJob.Callback<R>, Poolable {
  private static final EngineResourceFactory DEFAULT_FACTORY = new EngineResourceFactory();

  @SuppressWarnings("WeakerAccess")
  @Synthetic
  final ResourceCallbacksAndExecutors cbs = new ResourceCallbacksAndExecutors();

  private final StateVerifier stateVerifier = StateVerifier.newInstance();
  private final ResourceListener resourceListener;
  private final GlidePool<EngineJob<?>> pool;
  private final EngineResourceFactory engineResourceFactory;
  private final EngineJobListener engineJobListener;
  private final GlideExecutor diskCacheExecutor;
  private final GlideExecutor sourceExecutor;
  private final GlideExecutor sourceUnlimitedExecutor;
  private final GlideExecutor animationExecutor;
  private final AtomicInteger pendingCallbacks = new AtomicInteger();

  private EngineKey key;
  private boolean isCacheable;
  private boolean useUnlimitedSourceGeneratorPool;
  private boolean useAnimationPool;
  private boolean onlyRetrieveFromCache;
  private Resource<?> resource;

  @SuppressWarnings("WeakerAccess")
  @Synthetic
  DataSource dataSource;

  private boolean hasResource;

  @SuppressWarnings("WeakerAccess")
  @Synthetic
  GlideException exception;

  private boolean hasLoadFailed;

  @SuppressWarnings("WeakerAccess")
  @Synthetic
  EngineResource<?> engineResource;

  private DecodeJob<R> decodeJob;

  // Checked primarily on the main thread, but also on other threads in reschedule.
  private volatile boolean isCancelled;
  private boolean isLoadedFromAlternateCacheKey;
  private boolean isDecodeJobRemovedFromQueue;

  EngineJob(
      GlideExecutor diskCacheExecutor,
      GlideExecutor sourceExecutor,
      GlideExecutor sourceUnlimitedExecutor,
      GlideExecutor animationExecutor,
      EngineJobListener engineJobListener,
      ResourceListener resourceListener,
      GlidePool<EngineJob<?>> pool) {
    this(
        diskCacheExecutor,
        sourceExecutor,
        sourceUnlimitedExecutor,
        animationExecutor,
        engineJobListener,
        resourceListener,
        pool,
        DEFAULT_FACTORY);
  }

  @VisibleForTesting
  EngineJob(
      GlideExecutor diskCacheExecutor,
      GlideExecutor sourceExecutor,
      GlideExecutor sourceUnlimitedExecutor,
      GlideExecutor animationExecutor,
      EngineJobListener engineJobListener,
      ResourceListener resourceListener,
      GlidePool<EngineJob<?>> pool,
      EngineResourceFactory engineResourceFactory) {
    this.diskCacheExecutor = diskCacheExecutor;
    this.sourceExecutor = sourceExecutor;
    this.sourceUnlimitedExecutor = sourceUnlimitedExecutor;
    this.animationExecutor = animationExecutor;
    this.engineJobListener = engineJobListener;
    this.resourceListener = resourceListener;
    this.pool = pool;
    this.engineResourceFactory = engineResourceFactory;
  }

  @VisibleForTesting
  synchronized EngineJob<R> init(
      EngineKey key,
      boolean isCacheable,
      boolean useUnlimitedSourceGeneratorPool,
      boolean useAnimationPool,
      boolean onlyRetrieveFromCache) {
    this.key = key;
    this.isCacheable = isCacheable;
    this.useUnlimitedSourceGeneratorPool = useUnlimitedSourceGeneratorPool;
    this.useAnimationPool = useAnimationPool;
    this.onlyRetrieveFromCache = onlyRetrieveFromCache;
    return this;
  }

  public void start(DecodeJob<R> decodeJob) {
    GlideExecutor executor;
    synchronized (this) {
      stateVerifier.throwIfRecycled();
      this.decodeJob = decodeJob;
      if (isCancelled) {
        decodeJob.cancel();
      }
      executor = decodeJob.willDecodeFromCache() ? diskCacheExecutor : getActiveSourceExecutor();
    }
    try {
      executor.execute(decodeJob);
    } catch (Throwable t) {
      handleExecutionFailure(/* rescheduleJob= */ null, t, /* wasAlreadyTerminal= */ false);
    }
  }

  void addCallback(final ResourceCallback cb, Executor callbackExecutor) {
    EngineResource<?> toRelease = null;
    try {
      synchronized (this) {
        stateVerifier.throwIfRecycled();
        cbs.add(cb, callbackExecutor);
        if (hasResource || hasLoadFailed) {
          // Acquire early so that the resource isn't recycled while the Runnable below is still
          // sitting in the executors queue.
          incrementPendingCallbacks(1);
          PendingCallbackRunnable task =
              hasResource ? new CallResourceReady(cb) : new CallLoadFailed(cb);
          try {
            callbackExecutor.execute(task);
          } catch (Throwable t) {
            if (!task.ran) {
              cbs.remove(cb);
              toRelease = decrementPendingCallbacksLocked(1);
            }
            throw t;
          }
        } else {
          Preconditions.checkArgument(!isCancelled, "Cannot add callbacks to a cancelled EngineJob");
        }
      }
    } finally {
      if (toRelease != null) {
        toRelease.release();
      }
    }
  }

  @SuppressWarnings("WeakerAccess")
  @Synthetic
  @GuardedBy("this")
  void callCallbackOnResourceReady(ResourceCallback cb) {
    try {
      // This is overly broad, some Glide code is actually called here, but it's much
      // simpler to encapsulate here than to do so at the actual call point in the
      // Request implementation.
      cb.onResourceReady(engineResource, dataSource, isLoadedFromAlternateCacheKey);
    } catch (Throwable t) {
      throw new CallbackException(t);
    }
  }

  @SuppressWarnings("WeakerAccess")
  @Synthetic
  @GuardedBy("this")
  void callCallbackOnLoadFailed(ResourceCallback cb) {
    // This is overly broad, some Glide code is actually called here, but it's much
    // simpler to encapsulate here than to do so at the actual call point in the Request
    // implementation.
    try {
      cb.onLoadFailed(exception);
    } catch (Throwable t) {
      throw new CallbackException(t);
    }
  }

  synchronized void removeCallback(ResourceCallback cb) {
    stateVerifier.throwIfRecycled();
    cbs.remove(cb);
    if (cbs.isEmpty()) {
      cancel();
      boolean isFinishedRunning = hasResource || hasLoadFailed;
      if (isFinishedRunning && pendingCallbacks.get() == 0) {
        release();
      }
    }
  }

  boolean onlyRetrieveFromCache() {
    return onlyRetrieveFromCache;
  }

  private GlideExecutor getActiveSourceExecutor() {
    return useUnlimitedSourceGeneratorPool
        ? sourceUnlimitedExecutor
        : (useAnimationPool ? animationExecutor : sourceExecutor);
  }

  // Exposed for testing.
  void cancel() {
    if (isDone()) {
      return;
    }

    isCancelled = true;
    if (decodeJob != null) {
      decodeJob.cancel();
    }
    engineJobListener.onEngineJobCancelled(this, key);
  }

  // Exposed for testing.
  synchronized boolean isCancelled() {
    return isCancelled;
  }

  private boolean isDone() {
    return hasLoadFailed || hasResource || isCancelled;
  }

  // AccessorMethod seems to be a false positive
  @SuppressWarnings({"WeakerAccess", "PMD.AccessorMethodGeneration"})
  @Synthetic
  void notifyCallbacksOfResult() {
    ResourceCallbacksAndExecutors copy;
    EngineKey localKey;
    EngineResource<?> localResource;
    synchronized (this) {
      stateVerifier.throwIfRecycled();
      if (isCancelled) {
        // TODO: Seems like we might as well put this in the memory cache instead of just recycling
        // it since we've gotten this far...
        resource.recycle();
        release();
        return;
      } else if (cbs.isEmpty()) {
        throw new IllegalStateException("Received a resource without any callbacks to notify");
      } else if (hasResource) {
        throw new IllegalStateException("Already have resource");
      }
      engineResource = engineResourceFactory.build(resource, isCacheable, key, resourceListener);
      // Hold on to resource for duration of our callbacks below so we don't recycle it in the
      // middle of notifying if it synchronously released by one of the callbacks. Acquire it under
      // a lock here so that any newly added callback that executes before the next locked section
      // below can't recycle the resource before we call the callbacks.
      hasResource = true;
      copy = cbs.copy();
      incrementPendingCallbacks(copy.size() + 1);

      localKey = key;
      localResource = engineResource;
    }

    engineJobListener.onEngineJobComplete(this, localKey, localResource);
    dispatchCallbacks(copy, /* isResult= */ true);
  }

  // We have to post Runnables in a loop. Typically there will be very few callbacks.
  @SuppressWarnings("PMD.AvoidInstantiatingObjectsInLoops")
  private void dispatchCallbacks(ResourceCallbacksAndExecutors copy, boolean isResult) {
    int count = copy.size();
    int dispatched = 0;
    boolean currentRan = false;
    try {
      for (ResourceCallbackAndExecutor entry : copy) {
        PendingCallbackRunnable task =
            isResult ? new CallResourceReady(entry.cb) : new CallLoadFailed(entry.cb);
        try {
          entry.executor.execute(task);
          dispatched++;
        } catch (Throwable t) {
          currentRan = task.ran;
          throw t;
        }
      }
    } finally {
      int unsubmittedIndex = dispatched + (currentRan ? 1 : 0);
      int unsubmittedCount = count - unsubmittedIndex;
      if (unsubmittedCount > 0) {
        synchronized (this) {
          for (int i = unsubmittedIndex; i < count; i++) {
            cbs.remove(copy.get(i).cb);
          }
        }
      }
      decrementPendingCallbacks(1 + unsubmittedCount);
    }
  }

  @SuppressWarnings("WeakerAccess")
  @Synthetic
  synchronized void incrementPendingCallbacks(int count) {
    Preconditions.checkArgument(isDone(), "Not yet complete!");
    if (pendingCallbacks.getAndAdd(count) == 0 && engineResource != null) {
      engineResource.acquire();
    }
  }

  @SuppressWarnings("WeakerAccess")
  @Synthetic
  void decrementPendingCallbacks() {
    decrementPendingCallbacks(1);
  }

  private void decrementPendingCallbacks(int count) {
    EngineResource<?> toRelease;
    synchronized (this) {
      toRelease = decrementPendingCallbacksLocked(count);
    }

    if (toRelease != null) {
      toRelease.release();
    }
  }

  @GuardedBy("this")
  private EngineResource<?> decrementPendingCallbacksLocked(int count) {
    stateVerifier.throwIfRecycled();
    Preconditions.checkArgument(isDone(), "Not yet complete!");
    int decremented = pendingCallbacks.addAndGet(-count);
    Preconditions.checkArgument(decremented >= 0, "Can't decrement below 0");
    if (decremented == 0) {
      EngineResource<?> toRelease = engineResource;
      release();
      return toRelease;
    }
    return null;
  }

  private synchronized void release() {
    if (key == null) {
      throw new IllegalArgumentException();
    }
    cbs.clear();
    key = null;
    engineResource = null;
    resource = null;
    hasLoadFailed = false;
    isCancelled = false;
    hasResource = false;
    isLoadedFromAlternateCacheKey = false;
    boolean removedFromQueue = isDecodeJobRemovedFromQueue;
    isDecodeJobRemovedFromQueue = false;
    if (decodeJob != null) {
      decodeJob.release(removedFromQueue);
    }
    decodeJob = null;
    exception = null;
    dataSource = null;
    pool.release(this);
  }

  @Override
  public void onResourceReady(
      Resource<R> resource, DataSource dataSource, boolean isLoadedFromAlternateCacheKey) {
    synchronized (this) {
      this.resource = resource;
      this.dataSource = dataSource;
      this.isLoadedFromAlternateCacheKey = isLoadedFromAlternateCacheKey;
    }
    notifyCallbacksOfResult();
  }

  @Override
  public void onLoadFailed(GlideException e) {
    synchronized (this) {
      this.exception = e;
    }
    notifyCallbacksOfException();
  }

  @Override
  public void reschedule(DecodeJob<?> job) {
    // Even if the job is cancelled here, it still needs to be scheduled so that it can clean itself
    // up.
    boolean wasAlreadyTerminal;
    synchronized (this) {
      wasAlreadyTerminal = key == null || hasResource || hasLoadFailed;
    }
    try {
      getActiveSourceExecutor().execute(job);
    } catch (Throwable t) {
      handleExecutionFailure(job, t, wasAlreadyTerminal);
    }
  }

  private void handleExecutionFailure(
      DecodeJob<?> rescheduleJob, Throwable t, boolean wasAlreadyTerminal) {
    if (wasAlreadyTerminal) {
      if (t instanceof CallbackException) {
        throw (CallbackException) t;
      }
      return;
    }
    EngineKey localKey;
    boolean notifyCancelled = false;
    boolean shouldRelease = false;
    boolean shouldReleaseJobDirectly;
    synchronized (this) {
      if (key == null || hasResource || hasLoadFailed) {
        // DecodeJob.run() executed synchronously inside executor.execute() and already
        // transitioned this EngineJob; propagate the thrown Throwable.
        throwIfUnchecked(t);
        return;
      }
      localKey = key;
      if (rescheduleJob == null) {
        isDecodeJobRemovedFromQueue = true;
      }
      shouldReleaseJobDirectly = rescheduleJob != null && decodeJob == null;
      if (isCancelled || cbs.isEmpty()) {
        notifyCancelled = !isCancelled;
        isCancelled = true;
        shouldRelease = true;
      }
    }

    boolean isReschedulingOnCurrentThread =
        rescheduleJob != null && rescheduleJob.isReschedulingOnCurrentThread();
    GlideException failureException =
        rescheduleJob != null ? rescheduleJob.prepareRescheduleFailure(t) : null;
    boolean completed = false;
    try {
      if (notifyCancelled) {
        engineJobListener.onEngineJobCancelled(this, localKey);
      }
      if (shouldRelease) {
        release();
      } else {
        if (failureException == null) {
          failureException = new GlideException("Failed to execute decode job", t);
        }
        onLoadFailed(failureException);
      }
      completed = true;
    } finally {
      if (rescheduleJob != null) {
        if (shouldReleaseJobDirectly) {
          rescheduleJob.release(/* isRemovedFromQueue= */ false);
        }
        if (!isReschedulingOnCurrentThread || completed) {
          rescheduleJob.completeRescheduleFailure();
        }
      }
    }
  }

  private static void throwIfUnchecked(Throwable t) {
    if (t instanceof RuntimeException) {
      throw (RuntimeException) t;
    }
    if (t instanceof Error) {
      throw (Error) t;
    }
    throw new RuntimeException(t);
  }

  // Acessor method warning seems to be false positive.
  @SuppressWarnings({"WeakerAccess", "PMD.AccessorMethodGeneration"})
  @Synthetic
  void notifyCallbacksOfException() {
    ResourceCallbacksAndExecutors copy;
    EngineKey localKey;
    synchronized (this) {
      stateVerifier.throwIfRecycled();
      if (isCancelled) {
        release();
        return;
      } else if (cbs.isEmpty()) {
        throw new IllegalStateException("Received an exception without any callbacks to notify");
      } else if (hasLoadFailed) {
        throw new IllegalStateException("Already failed once");
      }
      hasLoadFailed = true;

      localKey = key;

      copy = cbs.copy();
      // One for each callback below, plus one for ourselves so that we finish if a callback runs on
      // another thread before we finish scheduling all of them.
      incrementPendingCallbacks(copy.size() + 1);
    }

    engineJobListener.onEngineJobComplete(this, localKey, /* resource= */ null);
    dispatchCallbacks(copy, /* isResult= */ false);
  }

  @NonNull
  @Override
  public StateVerifier getVerifier() {
    return stateVerifier;
  }

  private abstract class PendingCallbackRunnable implements Runnable {
    final ResourceCallback cb;
    @Synthetic volatile boolean ran;

    PendingCallbackRunnable(ResourceCallback cb) {
      this.cb = cb;
    }

    @Override
    public final void run() {
      ran = true;
      // Make sure we always acquire the request lock, then the EngineJob lock to avoid deadlock
      // (b/136032534), and release both before decrementing pending callbacks / releasing the
      // resource so EngineJob.this -> Engine.this lock inversion cannot occur.
      try {
        synchronized (cb.getLock()) {
          synchronized (EngineJob.this) {
            if (cbs.contains(cb)) {
              try {
                deliverLocked();
              } finally {
                removeCallback(cb);
              }
            }
          }
        }
      } finally {
        decrementPendingCallbacks();
      }
    }

    @GuardedBy("EngineJob.this")
    abstract void deliverLocked();
  }

  private final class CallLoadFailed extends PendingCallbackRunnable {

    CallLoadFailed(ResourceCallback cb) {
      super(cb);
    }

    @Override
    @GuardedBy("EngineJob.this")
    void deliverLocked() {
      callCallbackOnLoadFailed(cb);
    }
  }

  private final class CallResourceReady extends PendingCallbackRunnable {

    CallResourceReady(ResourceCallback cb) {
      super(cb);
    }

    @Override
    @GuardedBy("EngineJob.this")
    void deliverLocked() {
      // Acquire for this particular callback.
      engineResource.acquire();
      callCallbackOnResourceReady(cb);
    }
  }

  static final class ResourceCallbacksAndExecutors
      implements Iterable<ResourceCallbackAndExecutor> {
    private final List<ResourceCallbackAndExecutor> callbacksAndExecutors;

    ResourceCallbacksAndExecutors() {
      this(new ArrayList<ResourceCallbackAndExecutor>(2));
    }

    ResourceCallbacksAndExecutors(List<ResourceCallbackAndExecutor> callbacksAndExecutors) {
      this.callbacksAndExecutors = callbacksAndExecutors;
    }

    void add(ResourceCallback cb, Executor executor) {
      callbacksAndExecutors.add(new ResourceCallbackAndExecutor(cb, executor));
    }

    void remove(ResourceCallback cb) {
      callbacksAndExecutors.remove(defaultCallbackAndExecutor(cb));
    }

    boolean contains(ResourceCallback cb) {
      return callbacksAndExecutors.contains(defaultCallbackAndExecutor(cb));
    }

    boolean isEmpty() {
      return callbacksAndExecutors.isEmpty();
    }

    int size() {
      return callbacksAndExecutors.size();
    }

    ResourceCallbackAndExecutor get(int index) {
      return callbacksAndExecutors.get(index);
    }

    void clear() {
      callbacksAndExecutors.clear();
    }

    ResourceCallbacksAndExecutors copy() {
      return new ResourceCallbacksAndExecutors(new ArrayList<>(callbacksAndExecutors));
    }

    private static ResourceCallbackAndExecutor defaultCallbackAndExecutor(ResourceCallback cb) {
      return new ResourceCallbackAndExecutor(cb, Executors.directExecutor());
    }

    @NonNull
    @Override
    public Iterator<ResourceCallbackAndExecutor> iterator() {
      return callbacksAndExecutors.iterator();
    }
  }

  static final class ResourceCallbackAndExecutor {
    final ResourceCallback cb;
    final Executor executor;

    ResourceCallbackAndExecutor(ResourceCallback cb, Executor executor) {
      this.cb = cb;
      this.executor = executor;
    }

    @Override
    public boolean equals(Object o) {
      if (o instanceof ResourceCallbackAndExecutor) {
        ResourceCallbackAndExecutor other = (ResourceCallbackAndExecutor) o;
        return cb.equals(other.cb);
      }
      return false;
    }

    @Override
    public int hashCode() {
      return cb.hashCode();
    }
  }

  @VisibleForTesting
  static class EngineResourceFactory {
    public <R> EngineResource<R> build(
        Resource<R> resource, boolean isMemoryCacheable, EngineKey key, ResourceListener listener) {
      return new EngineResource<>(
          resource, isMemoryCacheable, /* isRecyclable= */ true, key, listener);
    }
  }
}
