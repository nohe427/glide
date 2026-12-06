package com.bumptech.glide.util.pool;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RestrictTo;
import androidx.annotation.RestrictTo.Scope;

/**
 * Pure-JVM internal object pool interface mirroring {@code androidx.core.util.Pools.Pool}.
 *
 * @param <T> The type of object stored in the pool.
 */
@RestrictTo(Scope.LIBRARY_GROUP)
public interface GlidePool<T> {

  /**
   * Returns an instance from the pool if one is available, or {@code null} if the pool is empty.
   */
  @Nullable
  T acquire();

  /**
   * Releases an instance back to the pool.
   *
   * @param instance The instance to release.
   * @return {@code true} if the instance was placed in the pool, or {@code false} if the pool is
   *     full.
   * @throws IllegalStateException If the instance is already in the pool.
   */
  boolean release(@NonNull T instance);
}
