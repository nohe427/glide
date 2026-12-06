package com.bumptech.glide.load.engine.bitmap_recycle;

import androidx.annotation.NonNull;
import androidx.annotation.RestrictTo;
import androidx.annotation.RestrictTo.Scope;
import androidx.annotation.VisibleForTesting;
import com.bumptech.glide.core.MemoryPressure;
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool;
import com.bumptech.glide.corebridge.CoreEnumMappers;
import com.bumptech.glide.util.Preconditions;

/**
 * A fixed size Array Pool that evicts arrays using an LRU strategy to keep the pool under the
 * maximum byte size.
 */
public final class LruArrayPool implements ArrayPool {
  // 4MB.
  private static final int DEFAULT_SIZE = CoreLruArrayPool.DEFAULT_SIZE;

  /**
   * The maximum number of times larger an int array may be to be than a requested size to eligible
   * to be returned from the pool.
   */
  @VisibleForTesting static final int MAX_OVER_SIZE_MULTIPLE = CoreLruArrayPool.MAX_OVER_SIZE_MULTIPLE;

  private final CoreLruArrayPool delegate;

  @VisibleForTesting
  public LruArrayPool() {
    this(DEFAULT_SIZE);
  }

  /**
   * Constructor for a new pool.
   *
   * @param maxSize The maximum size in integers of the pool.
   */
  public LruArrayPool(int maxSize) {
    this.delegate = new CoreLruArrayPool(maxSize);
  }

  /** Returns the underlying {@link CoreLruArrayPool} for zero-alloc internal bridge sharing. */
  @RestrictTo(Scope.LIBRARY_GROUP)
  @NonNull
  public CoreLruArrayPool getCoreArrayPool() {
    return delegate;
  }

  @Deprecated
  @Override
  public <T> void put(T array, Class<T> arrayClass) {
    put(array);
  }

  @Override
  public <T> void put(T array) {
    Preconditions.checkNotNull(array);
    if (array instanceof byte[]) {
      delegate.put((byte[]) array);
    } else if (array instanceof int[]) {
      delegate.put((int[]) array);
    } else {
      throw new IllegalArgumentException(
          "No array pool found for: " + array.getClass().getSimpleName());
    }
  }

  @SuppressWarnings("unchecked")
  @Override
  public <T> T getExact(int size, Class<T> arrayClass) {
    if (arrayClass == byte[].class) {
      return (T) delegate.getExactByteArray(size);
    } else if (arrayClass == int[].class) {
      return (T) delegate.getExactIntArray(size);
    } else {
      throw new IllegalArgumentException(
          "No array pool found for: " + arrayClass.getSimpleName());
    }
  }

  @SuppressWarnings("unchecked")
  @Override
  public <T> T get(int size, Class<T> arrayClass) {
    if (arrayClass == byte[].class) {
      return (T) delegate.getByteArray(size);
    } else if (arrayClass == int[].class) {
      return (T) delegate.getIntArray(size);
    } else {
      throw new IllegalArgumentException(
          "No array pool found for: " + arrayClass.getSimpleName());
    }
  }

  @Override
  public void clearMemory() {
    delegate.clearMemory();
  }

  @Override
  public void trimMemory(int level) {
    MemoryPressure pressure = CoreEnumMappers.trimLevelToMemoryPressure(level);
    if (pressure != null) {
      delegate.trimMemory(pressure);
    }
  }

  // VisibleForTesting
  int getCurrentSize() {
    return delegate.getCurrentSize();
  }
}
