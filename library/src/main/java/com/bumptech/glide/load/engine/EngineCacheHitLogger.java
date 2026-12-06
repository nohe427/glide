package com.bumptech.glide.load.engine;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RestrictTo;
import androidx.annotation.RestrictTo.Scope;
import com.bumptech.glide.platform.android.AndroidEngineCacheHitLogger;
import com.bumptech.glide.util.Synthetic;

/**
 * Internal SPI for logging {@link Engine} memory cache hits without coupling {@link Engine} to
 * Android bitmap or device APIs.
 *
 * <p>On Android (and Robolectric), delegates to {@link AndroidEngineCacheHitLogger}. On pure JVM
 * environments without an Android runtime, falls back to a zero-allocation no-op backend unless a
 * custom {@link Backend} is installed.
 */
@RestrictTo(Scope.LIBRARY_GROUP)
public final class EngineCacheHitLogger {
  private static final Backend NO_OP_BACKEND = new NoOpBackend();
  private static final Backend DEFAULT_BACKEND = resolveDefaultBackend();
  @NonNull private static volatile Backend backend = DEFAULT_BACKEND;

  private EngineCacheHitLogger() {
    // Utility class.
  }

  /** Platform cache-hit logging backend implementation. */
  @RestrictTo(Scope.LIBRARY_GROUP)
  public interface Backend {
    void logCacheHit(@NonNull String source, @NonNull Resource<?> resource);
  }

  private static Backend resolveDefaultBackend() {
    try {
      Backend androidBackend = AndroidEngineCacheHitLogger.tryCreate();
      if (androidBackend != null) {
        return androidBackend;
      }
    } catch (RuntimeException | LinkageError ignored) {
      // Fall back to pure-JVM no-op logger when Android runtime APIs are unavailable or unmocked.
    }
    return NO_OP_BACKEND;
  }

  /** Installs a custom cache-hit logging backend, or restores the default if {@code null}. */
  public static void setBackend(@Nullable Backend newBackend) {
    backend = newBackend != null ? newBackend : DEFAULT_BACKEND;
  }

  /** Restores the default platform cache-hit logging backend. */
  public static void resetBackend() {
    backend = DEFAULT_BACKEND;
  }

  /** Logs a memory cache hit from either active resources or the memory cache. */
  public static void logCacheHit(@NonNull String source, @NonNull Resource<?> resource) {
    backend.logCacheHit(source, resource);
  }

  private static final class NoOpBackend implements Backend {
    @Synthetic
    NoOpBackend() {}

    @Override
    public void logCacheHit(@NonNull String source, @NonNull Resource<?> resource) {
      // No-op on pure JVM unless a custom Backend is installed.
    }
  }
}
