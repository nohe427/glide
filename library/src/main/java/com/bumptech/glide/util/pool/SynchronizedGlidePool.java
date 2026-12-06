package com.bumptech.glide.util.pool;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RestrictTo;
import androidx.annotation.RestrictTo.Scope;

/**
 * Pure-JVM synchronized fixed-capacity object pool mirroring {@code
 * androidx.core.util.Pools.SynchronizedPool}.
 *
 * @param <T> The type of object stored in the pool.
 */
@RestrictTo(Scope.LIBRARY_GROUP)
public class SynchronizedGlidePool<T> extends SimpleGlidePool<T> {
  private final Object lock = new Object();

  /**
   * Creates a new thread-safe pool with the given maximum capacity.
   *
   * @param maxPoolSize The maximum number of instances retained in the pool.
   * @throws IllegalArgumentException If {@code maxPoolSize <= 0}.
   */
  public SynchronizedGlidePool(int maxPoolSize) {
    super(maxPoolSize);
  }

  @Override
  @Nullable
  public T acquire() {
    synchronized (lock) {
      return super.acquire();
    }
  }

  @Override
  public boolean release(@NonNull T instance) {
    synchronized (lock) {
      return super.release(instance);
    }
  }
}
