package com.bumptech.glide.benchmark;

import android.content.Context;
import android.graphics.Bitmap;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RawRes;
import com.bumptech.glide.Glide;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.engine.DiskCacheStrategy;
import com.bumptech.glide.load.engine.GlideException;
import com.bumptech.glide.request.FutureTarget;
import com.bumptech.glide.request.RequestListener;
import com.bumptech.glide.request.target.Target;
import com.bumptech.glide.testutil.ConcurrencyHelper;
import com.google.common.base.Preconditions;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Shared runner for disk-cache read microbenchmarks, ensuring {@code pauseTiming}/{@code
 * resumeTiming} are only invoked inside {@link BenchmarkLoopCondition#keepRunning()}.
 */
public final class FromCacheBenchmarkSupport {
  private FromCacheBenchmarkSupport() {}

  public static void runBenchmark(
      Context app,
      ConcurrencyHelper concurrencyHelper,
      BenchmarkLoopCondition loop,
      BenchmarkTimingController timing,
      @RawRes int resourceId,
      int targetSize)
      throws Exception {
    // Writes to the disk cache happen asynchronously after a request completes. Wait until the
    // disk cache entry is populated before entering the measured benchmark loop; pre-loop warmup
    // runs outside keepRunning(), so timing must not be paused or resumed here.
    try {
      while (true) {
        loadImageWithExpectedDataSource(
            app, /* timing= */ null, resourceId, targetSize, DataSource.LOCAL);
      }
    } catch (IllegalStateException e) {
      // Now that we're no longer getting LOCAL as our data source, it's safe to proceed.
    }

    while (loop.keepRunning()) {
      timing.pauseTiming();
      try {
        clearMemoryCache(app, concurrencyHelper);
      } finally {
        timing.resumeTiming();
      }

      loadImageWithExpectedDataSource(
          app, timing, resourceId, targetSize, DataSource.RESOURCE_DISK_CACHE);
    }
  }

  static void loadImageWithExpectedDataSource(
      Context app,
      @Nullable BenchmarkTimingController timing,
      @RawRes int resourceId,
      int targetSize,
      DataSource expectedDataSource)
      throws InterruptedException, ExecutionException, TimeoutException {
    final AtomicReference<DataSource> dataSourceRef = new AtomicReference<>();
    FutureTarget<Bitmap> target =
        Glide.with(app)
            .asBitmap()
            .diskCacheStrategy(DiskCacheStrategy.RESOURCE)
            .skipMemoryCache(true)
            .override(targetSize)
            .load(resourceId)
            .listener(
                new RequestListener<Bitmap>() {
                  @Override
                  public boolean onLoadFailed(
                      @Nullable GlideException e,
                      @Nullable Object model,
                      @NonNull Target<Bitmap> target,
                      boolean isFirstResource) {
                    return false;
                  }

                  @Override
                  public boolean onResourceReady(
                      @NonNull Bitmap resource,
                      @NonNull Object model,
                      @NonNull Target<Bitmap> target,
                      @NonNull DataSource dataSource,
                      boolean isFirstResource) {
                    dataSourceRef.set(dataSource);
                    return false;
                  }
                })
            .submit();

    boolean resumed = timing != null;
    boolean tryCompleted = false;
    Throwable primaryFailure = null;
    try {
      target.get(15, TimeUnit.SECONDS);
      if (timing != null) {
        timing.pauseTiming();
        resumed = false;
      }
      Preconditions.checkState(dataSourceRef.get() == expectedDataSource, dataSourceRef.get());
      tryCompleted = true;
    } catch (Throwable t) {
      primaryFailure = t;
      throw t;
    } finally {
      Throwable cleanupFailure = null;
      if (resumed) {
        try {
          timing.pauseTiming();
        } catch (Throwable t) {
          cleanupFailure = t;
        }
      }
      try {
        Glide.with(app).clear(target);
      } catch (Throwable t) {
        if (cleanupFailure == null) {
          cleanupFailure = t;
        }
      }
      if (timing != null) {
        try {
          timing.resumeTiming();
        } catch (Throwable t) {
          if (cleanupFailure == null) {
            cleanupFailure = t;
          }
        }
      }
      if (cleanupFailure != null) {
        if (!tryCompleted && primaryFailure != null) {
          primaryFailure.addSuppressed(cleanupFailure);
        } else {
          rethrowCleanup(cleanupFailure);
        }
      }
    }
  }

  private static void clearMemoryCache(final Context app, ConcurrencyHelper concurrencyHelper) {
    concurrencyHelper.runOnMainThread(
        new Runnable() {
          @Override
          public void run() {
            Glide.get(app).clearMemory();
          }
        });
  }

  private static void rethrowCleanup(Throwable t)
      throws InterruptedException, ExecutionException, TimeoutException {
    if (t instanceof InterruptedException) {
      throw (InterruptedException) t;
    }
    if (t instanceof ExecutionException) {
      throw (ExecutionException) t;
    }
    if (t instanceof TimeoutException) {
      throw (TimeoutException) t;
    }
    if (t instanceof RuntimeException) {
      throw (RuntimeException) t;
    }
    if (t instanceof Error) {
      throw (Error) t;
    }
    throw new RuntimeException(t);
  }
}
