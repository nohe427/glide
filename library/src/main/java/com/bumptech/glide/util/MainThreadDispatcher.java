package com.bumptech.glide.util;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RestrictTo;
import androidx.annotation.RestrictTo.Scope;
import com.bumptech.glide.platform.android.AndroidMainThreadDispatcher;
import java.util.concurrent.LinkedBlockingDeque;

/**
 * Internal main-thread dispatching SPI that decouples {@link Util} and {@code ResourceRecycler}
 * from {@code android.os.Handler} and {@code android.os.Looper}.
 *
 * <p>On Android (and Robolectric), delegates to {@code Handler(Looper.getMainLooper())}. On pure
 * JVM environments, uses a lazily started single daemon thread dispatcher that supports FIFO
 * posting, front-of-queue posting, callback removal, and thread-identity checks without preventing
 * JVM exit.
 */
@RestrictTo(Scope.LIBRARY_GROUP)
public final class MainThreadDispatcher {
  private static final Backend JVM_BACKEND = new JvmMainThreadBackend();
  private static final Backend DEFAULT_BACKEND = resolveDefaultBackend();
  @NonNull private static volatile Backend backend = DEFAULT_BACKEND;

  private MainThreadDispatcher() {
    // Utility class.
  }

  /** Platform main-thread dispatcher backend implementation. */
  @RestrictTo(Scope.LIBRARY_GROUP)
  public interface Backend {
    void post(@NonNull Runnable runnable);

    void postAtFrontOfQueue(@NonNull Runnable runnable);

    void removeCallbacks(@NonNull Runnable runnable);

    boolean isOnMainThread();
  }

  private static Backend resolveDefaultBackend() {
    try {
      Backend androidBackend = AndroidMainThreadDispatcher.tryCreate();
      if (androidBackend != null) {
        return androidBackend;
      }
    } catch (RuntimeException | LinkageError ignored) {
      // Fall back to pure-JVM dispatcher when Android Looper/Handler is unavailable or unmocked.
    }
    return JVM_BACKEND;
  }

  /** Installs a custom main-thread backend, or restores the default backend if {@code null}. */
  public static void setBackend(@Nullable Backend newBackend) {
    backend = newBackend != null ? newBackend : DEFAULT_BACKEND;
  }

  /** Restores the default platform main-thread backend. */
  public static void resetBackend() {
    backend = DEFAULT_BACKEND;
  }

  public static void post(@NonNull Runnable runnable) {
    backend.post(runnable);
  }

  public static void postAtFrontOfQueue(@NonNull Runnable runnable) {
    backend.postAtFrontOfQueue(runnable);
  }

  public static void removeCallbacks(@NonNull Runnable runnable) {
    backend.removeCallbacks(runnable);
  }

  public static boolean isOnMainThread() {
    return backend.isOnMainThread();
  }

  private static final class JvmMainThreadBackend implements Backend {
    @Synthetic final LinkedBlockingDeque<Runnable> queue = new LinkedBlockingDeque<>();
    @Synthetic volatile Thread workerThread;

    @Synthetic
    JvmMainThreadBackend() {}

    @Override
    public void post(@NonNull Runnable runnable) {
      queue.addLast(runnable);
      ensureWorkerStarted();
    }

    @Override
    public void postAtFrontOfQueue(@NonNull Runnable runnable) {
      queue.addFirst(runnable);
      ensureWorkerStarted();
    }

    @Override
    public void removeCallbacks(@NonNull Runnable runnable) {
      boolean removed = true;
      while (removed) {
        removed = queue.remove(runnable);
      }
    }

    @Override
    public boolean isOnMainThread() {
      Thread current = workerThread;
      return current != null && Thread.currentThread() == current;
    }

    private void ensureWorkerStarted() {
      Thread existing = workerThread;
      if (existing != null && existing.isAlive()) {
        return;
      }
      synchronized (this) {
        existing = workerThread;
        if (existing != null && existing.isAlive()) {
          return;
        }
        Thread thread =
            new Thread(
                new Runnable() {
                  @Override
                  public void run() {
                    runWorkerLoop();
                  }
                },
                "glide-jvm-main-thread");
        thread.setDaemon(true);
        workerThread = thread;
        thread.start();
      }
    }

    @Synthetic
    void runWorkerLoop() {
      try {
        while (true) {
          Runnable task = queue.take();
          task.run();
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      } finally {
        synchronized (this) {
          if (workerThread == Thread.currentThread()) {
            workerThread = null;
          }
        }
      }
    }
  }
}
