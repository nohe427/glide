package com.bumptech.glide.util;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RestrictTo;
import androidx.annotation.RestrictTo.Scope;
import com.bumptech.glide.platform.android.AndroidMonotonicClock;

/**
 * Internal monotonic clock SPI that decouples {@link LogTime} from {@code android.os.SystemClock}.
 *
 * <p>On Android (and Robolectric), delegates to {@code SystemClock.elapsedRealtimeNanos()}. On pure
 * JVM environments, falls back to {@link System#nanoTime()}.
 */
@RestrictTo(Scope.LIBRARY_GROUP)
public final class MonotonicClock {
  private static final Backend JVM_BACKEND = new JvmBackend();
  private static final Backend DEFAULT_BACKEND = resolveDefaultBackend();
  @NonNull private static volatile Backend backend = DEFAULT_BACKEND;

  private MonotonicClock() {
    // Utility class.
  }

  /** Platform monotonic clock backend implementation. */
  @RestrictTo(Scope.LIBRARY_GROUP)
  public interface Backend {
    long elapsedRealtimeNanos();
  }

  private static Backend resolveDefaultBackend() {
    try {
      Backend androidBackend = AndroidMonotonicClock.tryCreate();
      if (androidBackend != null) {
        return androidBackend;
      }
    } catch (RuntimeException | LinkageError ignored) {
      // Fall back to System.nanoTime() when Android SystemClock is unavailable or unmocked.
    }
    return JVM_BACKEND;
  }

  /** Installs a custom clock backend, or restores the default backend if {@code null}. */
  public static void setBackend(@Nullable Backend newBackend) {
    backend = newBackend != null ? newBackend : DEFAULT_BACKEND;
  }

  /** Restores the default platform clock backend. */
  public static void resetBackend() {
    backend = DEFAULT_BACKEND;
  }

  /** Returns the current monotonic time in nanoseconds. */
  public static long elapsedRealtimeNanos() {
    return backend.elapsedRealtimeNanos();
  }

  private static final class JvmBackend implements Backend {
    @Synthetic
    JvmBackend() {}

    @Override
    public long elapsedRealtimeNanos() {
      return System.nanoTime();
    }
  }
}
