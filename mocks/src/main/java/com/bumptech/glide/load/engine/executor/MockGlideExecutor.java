package com.bumptech.glide.load.engine.executor;

import android.annotation.SuppressLint;
import android.os.Build;
import android.os.StrictMode;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import com.google.common.util.concurrent.ForwardingExecutorService;
import com.google.common.util.concurrent.MoreExecutors;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

/** Creates mock {@link GlideExecutor}s. */
@SuppressLint("SupportAnnotationUsage")
@VisibleForTesting
public final class MockGlideExecutor {
  private MockGlideExecutor() {
    // Utility class.
  }

  // Public API.
  @SuppressWarnings("WeakerAccess")
  public static GlideExecutor newTestExecutor(ExecutorService executorService) {
    return new GlideExecutor(executorService);
  }

  public static GlideExecutor newMainThreadExecutor() {
    return newTestExecutor(new DirectExecutorService());
  }

  /**
   * @deprecated Use {@link #newMainThreadExecutor} instead.
   */
  @Deprecated
  public static GlideExecutor newMainThreadUnlimitedExecutor() {
    return newMainThreadExecutor();
  }

  /**
   * DirectExecutorService that enforces StrictMode when available and converts ExecutionExceptions
   * into RuntimeExceptions.
   */
  private static final class DirectExecutorService extends ForwardingExecutorService {
    private final ExecutorService delegate;

    DirectExecutorService() {
      delegate = MoreExecutors.newDirectExecutorService();
    }

    @Override
    protected ExecutorService delegate() {
      return delegate;
    }

    @NonNull
    @Override
    public <T> Future<T> submit(@NonNull Runnable task, @NonNull T result) {
      return getUninterruptibly(super.submit(task, result));
    }

    @NonNull
    @Override
    public <T> Future<T> submit(@NonNull Callable<T> task) {
      return getUninterruptibly(super.submit(task));
    }

    @NonNull
    @Override
    public Future<?> submit(@NonNull Runnable task) {
      return getUninterruptibly(super.submit(task));
    }

    @Override
    public void execute(@NonNull final Runnable command) {
      delegate.execute(
          new Runnable() {
            @Override
            public void run() {
              StrictMode.ThreadPolicy threadPolicy = StrictModeHelper.THREAD_POLICY;
              if (threadPolicy == null) {
                command.run();
                return;
              }
              StrictMode.ThreadPolicy oldPolicy = StrictMode.getThreadPolicy();
              StrictMode.setThreadPolicy(threadPolicy);
              try {
                command.run();
              } finally {
                StrictMode.setThreadPolicy(oldPolicy);
              }
            }
          });
    }

    private static final class StrictModeHelper {
      @Nullable static final StrictMode.ThreadPolicy THREAD_POLICY = tryCreateThreadPolicy();

      private StrictModeHelper() {}

      @Nullable
      private static StrictMode.ThreadPolicy tryCreateThreadPolicy() {
        try {
          if (Build.VERSION.SDK_INT <= 0) {
            return null;
          }
          // Probe StrictMode to guard against unmocked unit-test android.jar stubs.
          StrictMode.getThreadPolicy();
          return new StrictMode.ThreadPolicy.Builder().detectNetwork().penaltyDeath().build();
        } catch (RuntimeException | LinkageError ignored) {
          // Android StrictMode is unavailable or unmocked on this JVM.
          return null;
        }
      }
    }

    private <T> Future<T> getUninterruptibly(Future<T> future) {
      boolean interrupted = false;
      try {
        while (!future.isDone()) {
          try {
            future.get();
          } catch (ExecutionException e) {
            throw new RuntimeException(e);
          } catch (InterruptedException e) {
            interrupted = true;
          }
        }
      } finally {
        if (interrupted) {
          Thread.currentThread().interrupt();
        }
      }
      return future;
    }
  }
}
