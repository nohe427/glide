package com.bumptech.glide.platform.android;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RestrictTo;
import androidx.annotation.RestrictTo.Scope;
import androidx.core.util.Pools.Pool;
import com.bumptech.glide.util.Preconditions;
import com.bumptech.glide.util.Synthetic;
import com.bumptech.glide.util.pool.GlidePool;

/**
 * Bridges Glide's pure-JVM internal {@link GlidePool} and AndroidX {@link Pool} at public API
 * boundaries.
 */
@RestrictTo(Scope.LIBRARY_GROUP)
public final class GlidePoolAdapter {

  private GlidePoolAdapter() {
    // Utility class.
  }

  /**
   * Wraps a {@link GlidePool} as an AndroidX {@link Pool}, unwrapping if the given pool already
   * wraps an AndroidX {@link Pool}.
   */
  @NonNull
  public static <T> Pool<T> asAndroidxPool(@NonNull GlidePool<T> pool) {
    Preconditions.checkNotNull(pool);
    if (pool instanceof AndroidxToGlidePool) {
      return ((AndroidxToGlidePool<T>) pool).delegate;
    }
    return new GlideToAndroidxPool<>(pool);
  }

  /**
   * Wraps an AndroidX {@link Pool} as a {@link GlidePool}, unwrapping if the given pool already
   * wraps a {@link GlidePool}.
   */
  @NonNull
  public static <T> GlidePool<T> asGlidePool(@NonNull Pool<T> pool) {
    Preconditions.checkNotNull(pool);
    if (pool instanceof GlideToAndroidxPool) {
      return ((GlideToAndroidxPool<T>) pool).delegate;
    }
    return new AndroidxToGlidePool<>(pool);
  }

  private static final class GlideToAndroidxPool<T> implements Pool<T> {
    @Synthetic final GlidePool<T> delegate;

    @Synthetic
    GlideToAndroidxPool(@NonNull GlidePool<T> delegate) {
      this.delegate = delegate;
    }

    @Override
    @Nullable
    public T acquire() {
      return delegate.acquire();
    }

    @Override
    public boolean release(@NonNull T instance) {
      return delegate.release(instance);
    }
  }

  private static final class AndroidxToGlidePool<T> implements GlidePool<T> {
    @Synthetic final Pool<T> delegate;

    @Synthetic
    AndroidxToGlidePool(@NonNull Pool<T> delegate) {
      this.delegate = delegate;
    }

    @Override
    @Nullable
    public T acquire() {
      return delegate.acquire();
    }

    @Override
    public boolean release(@NonNull T instance) {
      return delegate.release(instance);
    }
  }
}
