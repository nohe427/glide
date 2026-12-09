package com.bumptech.glide.test;

import androidx.annotation.NonNull;
import com.bumptech.glide.GlideBuilder;
import com.bumptech.glide.load.engine.executor.GlideExecutor;
import com.bumptech.glide.util.Preconditions;
import java.util.concurrent.Phaser;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;

/**
 * Tracks tasks dispatched to Glide's disk-cache and source executors so tests can deterministically
 * await completion of any unblocked background work before assertions and teardown.
 */
public final class TrackedGlideExecutors {
  private final Phaser activeTasks = new Phaser(1);
  private final GlideExecutor diskCacheExecutor;
  private final GlideExecutor sourceExecutor;

  public TrackedGlideExecutors() {
    Function<Runnable, Runnable> trackTasks =
        runnable -> {
          activeTasks.register();
          return () -> {
            try {
              runnable.run();
            } finally {
              activeTasks.arriveAndDeregister();
            }
          };
        };
    this.diskCacheExecutor =
        GlideExecutor.newDiskCacheBuilder()
            .setThreadCount(1)
            .experimentalSetOnExecuteDecorator(trackTasks)
            .build();
    this.sourceExecutor =
        GlideExecutor.newSourceBuilder()
            .setThreadCount(1)
            .experimentalSetOnExecuteDecorator(trackTasks)
            .build();
  }

  /** Configures {@code builder} to use the tracked disk-cache and source executors. */
  @NonNull
  public GlideBuilder applyTo(@NonNull GlideBuilder builder) {
    return Preconditions.checkNotNull(builder)
        .setDiskCacheExecutor(diskCacheExecutor)
        .setSourceExecutor(sourceExecutor);
  }

  /**
   * Waits up to {@code timeout} {@code unit} for all currently queued or active disk-cache and
   * source tasks to complete.
   */
  public void awaitIdle(long timeout, @NonNull TimeUnit unit)
      throws InterruptedException, TimeoutException {
    int phase = activeTasks.arrive();
    activeTasks.awaitAdvanceInterruptibly(phase, timeout, unit);
  }
}
