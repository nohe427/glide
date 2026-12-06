package com.bumptech.glide.util.pool;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RestrictTo;
import androidx.annotation.RestrictTo.Scope;
import com.bumptech.glide.util.Preconditions;

/**
 * Pure-JVM fixed-capacity non-thread-safe object pool mirroring {@code
 * androidx.core.util.Pools.SimplePool}.
 *
 * @param <T> The type of object stored in the pool.
 */
@RestrictTo(Scope.LIBRARY_GROUP)
public class SimpleGlidePool<T> implements GlidePool<T> {
  private final Object[] pool;
  private int poolSize;

  /**
   * Creates a new pool with the given maximum capacity.
   *
   * @param maxPoolSize The maximum number of instances retained in the pool.
   * @throws IllegalArgumentException If {@code maxPoolSize <= 0}.
   */
  public SimpleGlidePool(int maxPoolSize) {
    if (maxPoolSize <= 0) {
      throw new IllegalArgumentException("The max pool size must be > 0");
    }
    this.pool = new Object[maxPoolSize];
  }

  @Override
  @Nullable
  @SuppressWarnings("unchecked")
  public T acquire() {
    if (poolSize > 0) {
      int lastPooledIndex = poolSize - 1;
      T instance = (T) pool[lastPooledIndex];
      pool[lastPooledIndex] = null;
      poolSize--;
      return instance;
    }
    return null;
  }

  @Override
  public boolean release(@NonNull T instance) {
    Preconditions.checkNotNull(instance);
    if (isInPool(instance)) {
      throw new IllegalStateException("Already in the pool!");
    }
    if (poolSize < pool.length) {
      pool[poolSize] = instance;
      poolSize++;
      return true;
    }
    return false;
  }

  private boolean isInPool(@NonNull T instance) {
    for (int i = 0; i < poolSize; i++) {
      if (pool[i] == instance) {
        return true;
      }
    }
    return false;
  }
}
