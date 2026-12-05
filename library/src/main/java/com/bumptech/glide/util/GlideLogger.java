package com.bumptech.glide.util;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RestrictTo;
import androidx.annotation.RestrictTo.Scope;
import com.bumptech.glide.platform.android.AndroidGlideLogger;

/**
 * Internal logging SPI that decouples Glide's core classes from {@code android.util.Log}.
 *
 * <p>On Android (and Robolectric), delegates to {@code android.util.Log}. On pure JVM environments
 * without a mocked Android runtime, falls back to a zero-allocation no-op backend unless a custom
 * {@link Backend} is installed.
 */
@RestrictTo(Scope.LIBRARY_GROUP)
public final class GlideLogger {
  public static final int VERBOSE = 2;
  public static final int DEBUG = 3;
  public static final int INFO = 4;
  public static final int WARN = 5;
  public static final int ERROR = 6;

  private static final Backend NO_OP_BACKEND = new NoOpBackend();
  private static final Backend DEFAULT_BACKEND = resolveDefaultBackend();
  @NonNull private static volatile Backend backend = DEFAULT_BACKEND;

  private GlideLogger() {
    // Utility class.
  }

  /** Platform logging backend implementation. */
  @RestrictTo(Scope.LIBRARY_GROUP)
  public interface Backend {
    boolean isLoggable(@NonNull String tag, int level);

    void v(@NonNull String tag, @NonNull String message);

    void v(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable);

    void d(@NonNull String tag, @NonNull String message);

    void d(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable);

    void i(@NonNull String tag, @NonNull String message);

    void i(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable);

    void w(@NonNull String tag, @NonNull String message);

    void w(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable);

    void e(@NonNull String tag, @NonNull String message);

    void e(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable);
  }

  private static Backend resolveDefaultBackend() {
    try {
      Backend androidBackend = AndroidGlideLogger.tryCreate();
      if (androidBackend != null) {
        return androidBackend;
      }
    } catch (RuntimeException | LinkageError ignored) {
      // Fall back to pure-JVM no-op logger when Android Log is unavailable or unmocked.
    }
    return NO_OP_BACKEND;
  }

  /** Installs a custom logging backend, or restores the default backend if {@code null}. */
  public static void setBackend(@Nullable Backend newBackend) {
    backend = newBackend != null ? newBackend : DEFAULT_BACKEND;
  }

  /** Restores the default platform logging backend. */
  public static void resetBackend() {
    backend = DEFAULT_BACKEND;
  }

  public static boolean isLoggable(@NonNull String tag, int level) {
    return backend.isLoggable(tag, level);
  }

  public static void v(@NonNull String tag, @NonNull String message) {
    backend.v(tag, message);
  }

  public static void v(@NonNull String tag, @NonNull String message, @Nullable Throwable tr) {
    backend.v(tag, message, tr);
  }

  public static void d(@NonNull String tag, @NonNull String message) {
    backend.d(tag, message);
  }

  public static void d(@NonNull String tag, @NonNull String message, @Nullable Throwable tr) {
    backend.d(tag, message, tr);
  }

  public static void i(@NonNull String tag, @NonNull String message) {
    backend.i(tag, message);
  }

  public static void i(@NonNull String tag, @NonNull String message, @Nullable Throwable tr) {
    backend.i(tag, message, tr);
  }

  public static void w(@NonNull String tag, @NonNull String message) {
    backend.w(tag, message);
  }

  public static void w(@NonNull String tag, @NonNull String message, @Nullable Throwable tr) {
    backend.w(tag, message, tr);
  }

  public static void e(@NonNull String tag, @NonNull String message) {
    backend.e(tag, message);
  }

  public static void e(@NonNull String tag, @NonNull String message, @Nullable Throwable tr) {
    backend.e(tag, message, tr);
  }

  private static final class NoOpBackend implements Backend {
    @Synthetic
    NoOpBackend() {}

    @Override
    public boolean isLoggable(@NonNull String tag, int level) {
      return false;
    }

    @Override
    public void v(@NonNull String tag, @NonNull String message) {
      // No-op on pure JVM unless a custom Backend is installed.
    }

    @Override
    public void v(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable) {
      // No-op on pure JVM unless a custom Backend is installed.
    }

    @Override
    public void d(@NonNull String tag, @NonNull String message) {
      // No-op on pure JVM unless a custom Backend is installed.
    }

    @Override
    public void d(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable) {
      // No-op on pure JVM unless a custom Backend is installed.
    }

    @Override
    public void i(@NonNull String tag, @NonNull String message) {
      // No-op on pure JVM unless a custom Backend is installed.
    }

    @Override
    public void i(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable) {
      // No-op on pure JVM unless a custom Backend is installed.
    }

    @Override
    public void w(@NonNull String tag, @NonNull String message) {
      // No-op on pure JVM unless a custom Backend is installed.
    }

    @Override
    public void w(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable) {
      // No-op on pure JVM unless a custom Backend is installed.
    }

    @Override
    public void e(@NonNull String tag, @NonNull String message) {
      // No-op on pure JVM unless a custom Backend is installed.
    }

    @Override
    public void e(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable) {
      // No-op on pure JVM unless a custom Backend is installed.
    }
  }
}
