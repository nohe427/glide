package com.bumptech.glide.load.engine;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import com.bumptech.glide.load.engine.EngineResource.ResourceListener;
import com.bumptech.glide.util.Executors;
import com.bumptech.glide.util.Preconditions;
import com.bumptech.glide.util.Synthetic;
import com.bumptech.glide.util.ThreadPriorityController;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadFactory;

final class ActiveResources {
  private final boolean isActiveResourceRetentionAllowed;
  private final Executor monitorClearedResourcesExecutor;

  @VisibleForTesting
  final Map<EngineKey, ResourceWeakReference> activeEngineResources = new HashMap<>();

  private final Map<EngineKey, ReclaimTicket> inFlightReclaims = new HashMap<>();

  private final ReferenceQueue<EngineResource<?>> resourceReferenceQueue = new ReferenceQueue<>();

  private ResourceListener listener;

  private volatile boolean isShutdown;
  @Nullable private volatile DequeuedResourceCallback cb;

  ActiveResources(boolean isActiveResourceRetentionAllowed) {
    this(
        isActiveResourceRetentionAllowed,
        java.util.concurrent.Executors.newSingleThreadExecutor(
            new ThreadFactory() {
              @Override
              public Thread newThread(@NonNull final Runnable r) {
                return new Thread(
                    new Runnable() {
                      @Override
                      public void run() {
                        ThreadPriorityController.setBackgroundPriority();
                        r.run();
                      }
                    },
                    "glide-active-resources");
              }
            }));
  }

  @VisibleForTesting
  ActiveResources(
      boolean isActiveResourceRetentionAllowed, Executor monitorClearedResourcesExecutor) {
    this.isActiveResourceRetentionAllowed = isActiveResourceRetentionAllowed;
    this.monitorClearedResourcesExecutor = monitorClearedResourcesExecutor;

    monitorClearedResourcesExecutor.execute(
        new Runnable() {
          @Override
          public void run() {
            cleanReferenceQueue();
          }
        });
  }

  void setListener(ResourceListener listener) {
    synchronized (listener) {
      synchronized (this) {
        this.listener = listener;
      }
    }
  }

  void activate(EngineKey key, EngineResource<?> resource) {
    ResourceWeakReference toPut =
        new ResourceWeakReference(
            key, resource, resourceReferenceQueue, isActiveResourceRetentionAllowed);

    synchronized (this) {
      if (!inFlightReclaims.isEmpty()) {
        ReclaimTicket pendingTicket = inFlightReclaims.remove(key);
        if (pendingTicket != null) {
          pendingTicket.isSuperseded = true;
        }
      }
      ResourceWeakReference removed = activeEngineResources.put(key, toPut);
      if (removed != null) {
        if (removed.get() != resource) {
          removed.isSuperseded = true;
        }
        removed.reset();
      }
      resource.activeResourceToken = toPut;
    }
  }

  synchronized void deactivate(EngineKey key) {
    if (!inFlightReclaims.isEmpty()) {
      ReclaimTicket pendingTicket = inFlightReclaims.remove(key);
      if (pendingTicket != null) {
        pendingTicket.isSuperseded = true;
      }
    }
    ResourceWeakReference removed = activeEngineResources.remove(key);
    if (removed != null) {
      removed.reset();
    }
  }

  @SuppressWarnings("PMD.CompareObjectsWithEquals")
  synchronized boolean deactivateIfCurrent(EngineKey key, EngineResource<?> resource) {
    Object token = resource.activeResourceToken;
    resource.activeResourceToken = null;

    if (token instanceof ReclaimTicket) {
      ReclaimTicket ticket = (ReclaimTicket) token;
      if (!ticket.isSuperseded
          && !activeEngineResources.containsKey(key)
          && inFlightReclaims.get(key) == ticket) {
        inFlightReclaims.remove(key);
        return true;
      }
      return false;
    }

    ResourceWeakReference removed = activeEngineResources.remove(key);
    if (removed == token) {
      if (removed != null) {
        removed.reset();
      }
      return true;
    }

    if (removed != null) {
      // A different resource replaced this one under `key`; restore it atomically under the lock.
      activeEngineResources.put(key, removed);
      return false;
    }

    if (token instanceof ResourceWeakReference) {
      return !((ResourceWeakReference) token).isSuperseded;
    }
    return true;
  }

  @Nullable
  EngineResource<?> get(EngineKey key) {
    EngineResource<?> active;
    ResourceWeakReference clearedRef = null;
    synchronized (this) {
      ResourceWeakReference activeRef = activeEngineResources.get(key);
      if (activeRef == null) {
        return null;
      }

      active = activeRef.get();
      if (active == null) {
        clearedRef = activeRef;
      }
    }
    // Clean up outside `this` so ResourceListener.onResourceReleased preserves Engine ->
    // ActiveResources lock order.
    if (clearedRef != null) {
      cleanupActiveReference(clearedRef);
    }
    return active;
  }

  @SuppressWarnings("WeakerAccess")
  @Synthetic
  void cleanupActiveReference(@NonNull ResourceWeakReference ref) {
    Resource<?> retained = null;
    ReclaimTicket ticket = null;
    ResourceListener currentListener;
    synchronized (this) {
      if (activeEngineResources.get(ref.key) == ref) {
        activeEngineResources.remove(ref.key);
      }
      currentListener = listener;
      if (ref.isCacheable && !isShutdown && ref.resource != null) {
        retained = ref.resource;
        ticket = new ReclaimTicket();
        inFlightReclaims.put(ref.key, ticket);
      }
      ref.isSuperseded = true;
      ref.reset();
    }

    if (retained == null) {
      return;
    }

    EngineResource<?> newResource =
        new EngineResource<>(
            retained,
            /* isMemoryCacheable= */ true,
            /* isRecyclable= */ false,
            ref.key,
            currentListener);
    newResource.activeResourceToken = ticket;
    try {
      currentListener.onResourceReleased(ref.key, newResource);
    } finally {
      synchronized (this) {
        if (inFlightReclaims.get(ref.key) == ticket) {
          inFlightReclaims.remove(ref.key);
        }
      }
    }
  }

  @SuppressWarnings("WeakerAccess")
  @Synthetic
  void cleanReferenceQueue() {
    while (!isShutdown) {
      try {
        ResourceWeakReference ref = (ResourceWeakReference) resourceReferenceQueue.remove();
        cleanupActiveReference(ref);

        // This section for testing only.
        DequeuedResourceCallback current = cb;
        if (current != null) {
          current.onResourceDequeued();
        }
        // End for testing only.
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }
  }

  @VisibleForTesting
  void setDequeuedResourceCallback(DequeuedResourceCallback cb) {
    this.cb = cb;
  }

  @VisibleForTesting
  interface DequeuedResourceCallback {
    void onResourceDequeued();
  }

  @VisibleForTesting
  void shutdown() {
    isShutdown = true;
    if (monitorClearedResourcesExecutor instanceof ExecutorService) {
      ExecutorService service = (ExecutorService) monitorClearedResourcesExecutor;
      Executors.shutdownAndAwaitTermination(service);
    }
    synchronized (this) {
      for (ResourceWeakReference ref : activeEngineResources.values()) {
        ref.reset();
      }
      activeEngineResources.clear();
      if (!inFlightReclaims.isEmpty()) {
        for (ReclaimTicket ticket : inFlightReclaims.values()) {
          ticket.isSuperseded = true;
        }
        inFlightReclaims.clear();
      }
    }
  }

  private static final class ReclaimTicket {
    @Synthetic boolean isSuperseded;

    @Synthetic
    ReclaimTicket() {}
  }

  @VisibleForTesting
  static final class ResourceWeakReference extends WeakReference<EngineResource<?>> {
    @SuppressWarnings("WeakerAccess")
    @Synthetic
    final EngineKey key;

    @SuppressWarnings("WeakerAccess")
    @Synthetic
    final boolean isCacheable;

    @Synthetic boolean isSuperseded;

    @Nullable
    @SuppressWarnings("WeakerAccess")
    @Synthetic
    Resource<?> resource;

    @Synthetic
    @SuppressWarnings("WeakerAccess")
    ResourceWeakReference(
        @NonNull EngineKey key,
        @NonNull EngineResource<?> referent,
        @NonNull ReferenceQueue<? super EngineResource<?>> queue,
        boolean isActiveResourceRetentionAllowed) {
      super(referent, queue);
      this.key = Preconditions.checkNotNull(key);
      this.resource =
          referent.isMemoryCacheable() && isActiveResourceRetentionAllowed
              ? Preconditions.checkNotNull(referent.getResource())
              : null;
      isCacheable = referent.isMemoryCacheable();
    }

    void reset() {
      resource = null;
      clear();
    }
  }
}
