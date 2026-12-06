package com.bumptech.glide.util;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RestrictTo;
import androidx.annotation.RestrictTo.Scope;
import com.bumptech.glide.platform.android.AndroidThreadPriorityController;

/**
 * Internal thread-priority SPI that decouples Glide's engine and executor classes from {@code
 * android.os.Process}.
 *
 * <p>On Android (and Robolectric), delegates to {@code android.os.Process.setThreadPriority(...)}.
 * On pure JVM environments without an Android runtime, safely no-ops unless a custom {@link
 * Backend} is installed.
 */
@RestrictTo(Scope.LIBRARY_GROUP)
public final class ThreadPriorityController {
  /** Matches {@code android.os.Process.THREAD_PRIORITY_BACKGROUND}. */
  public static final int THREAD_PRIORITY_BACKGROUND = 10;

  /** Matches {@code android.os.Process.THREAD_PRIORITY_MORE_FAVORABLE}. */
  public static final int THREAD_PRIORITY_MORE_FAVORABLE = -1;

  private static final Backend NO_OP_BACKEND = new NoOpBackend();
  private static final Backend DEFAULT_BACKEND = resolveDefaultBackend();
  @NonNull private static volatile Backend backend = DEFAULT_BACKEND;

  private ThreadPriorityController() {
    // Utility class.
  }

  /** Platform thread-priority backend implementation. */
  @RestrictTo(Scope.LIBRARY_GROUP)
  public interface Backend {
    /** Sets the OS thread priority of the calling thread. */
    void setThreadPriority(int priority);

    /** Sets the OS thread priority of the calling thread by thread ID. */
    void setCurrentThreadPriority(int priority);
  }

  private static Backend resolveDefaultBackend() {
    try {
      Backend androidBackend = AndroidThreadPriorityController.tryCreate();
      if (androidBackend != null) {
        return androidBackend;
      }
    } catch (RuntimeException | LinkageError ignored) {
      // Fall back to pure-JVM no-op when Android Process APIs are unavailable or unmocked.
    }
    return NO_OP_BACKEND;
  }

  /** Installs a custom thread-priority backend, or restores the default if {@code null}. */
  public static void setBackend(@Nullable Backend newBackend) {
    backend = newBackend != null ? newBackend : DEFAULT_BACKEND;
  }

  /** Restores the default platform thread-priority backend. */
  public static void resetBackend() {
    backend = DEFAULT_BACKEND;
  }

  /** Sets the priority of the calling thread. */
  public static void setThreadPriority(int priority) {
    backend.setThreadPriority(priority);
  }

  /** Sets the priority of the calling thread using its thread ID on platforms that support it. */
  public static void setCurrentThreadPriority(int priority) {
    backend.setCurrentThreadPriority(priority);
  }

  /** Sets the calling thread to {@link #THREAD_PRIORITY_BACKGROUND}. */
  public static void setBackgroundPriority() {
    backend.setThreadPriority(THREAD_PRIORITY_BACKGROUND);
  }

  private static final class NoOpBackend implements Backend {
    @Synthetic
    NoOpBackend() {}

    @Override
    public void setThreadPriority(int priority) {
      // No-op on pure JVM unless a custom Backend is installed.
    }

    @Override
    public void setCurrentThreadPriority(int priority) {
      // No-op on pure JVM unless a custom Backend is installed.
    }
  }
}
