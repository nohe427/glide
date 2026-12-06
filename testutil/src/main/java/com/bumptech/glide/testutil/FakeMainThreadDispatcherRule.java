package com.bumptech.glide.testutil;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.bumptech.glide.util.MainThreadDispatcher;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import org.junit.rules.TestRule;
import org.junit.runner.Description;
import org.junit.runners.model.Statement;

/**
 * Pure-JVM JUnit 4 {@link TestRule} that installs a deterministic fake {@link
 * MainThreadDispatcher.Backend} for the duration of a test and restores {@link
 * MainThreadDispatcher#resetBackend()} in a {@code finally} block.
 *
 * <p>This is the pure-JVM replacement for Robolectric's {@code ShadowLooper} / {@code
 * Shadows.shadowOf(Looper.getMainLooper())}: tasks posted through {@link MainThreadDispatcher} (and
 * {@code Util.postOnUiThread} / {@code Executors.mainThreadExecutor()}) are queued deterministically
 * while paused and drained on demand via {@link #runOne()} or {@link #runAll()}.
 *
 * <p>Pure-JVM safe: has zero {@code android.*} or non-annotation {@code androidx.*} dependencies.
 */
@SuppressWarnings("RestrictedApi")
public final class FakeMainThreadDispatcherRule implements TestRule {
  private final Object lock = new Object();
  private final Deque<Runnable> queue = new ArrayDeque<>();
  private final boolean initialPaused;
  private final MainThreadDispatcher.Backend backend = new RuleBackend();

  private volatile boolean paused;
  @Nullable private volatile Boolean onMainThreadOverride;
  @Nullable private volatile Thread mainThread;

  /** Creates a rule that starts in paused (queued) mode. */
  public FakeMainThreadDispatcherRule() {
    this(/* paused= */ true);
  }

  /**
   * Creates a rule with the given initial pause state.
   *
   * @param paused {@code true} to queue posted runnables until {@link #runOne()} or {@link
   *     #runAll()} is called; {@code false} to execute posted runnables immediately.
   */
  public FakeMainThreadDispatcherRule(boolean paused) {
    this.initialPaused = paused;
    this.paused = paused;
  }

  /** Pauses execution so subsequent posted runnables are queued until drained. */
  public void pause() {
    synchronized (lock) {
      paused = true;
    }
  }

  /** Unpauses execution and drains all currently queued runnables. */
  public void unpause() {
    synchronized (lock) {
      paused = false;
    }
    runAll();
  }

  /** Returns whether posted runnables are currently queued instead of executed immediately. */
  public boolean isPaused() {
    return paused;
  }

  /**
   * Executes the next queued runnable, if any.
   *
   * @return {@code true} if a task was dequeued and executed, {@code false} if the queue was empty.
   */
  public boolean runOne() {
    Runnable next;
    synchronized (lock) {
      next = queue.pollFirst();
    }
    if (next == null) {
      return false;
    }
    next.run();
    return true;
  }

  /**
   * Executes all queued runnables in order, including any tasks posted while draining.
   *
   * @return The number of tasks executed.
   */
  public int runAll() {
    int executed = 0;
    while (runOne()) {
      executed++;
    }
    return executed;
  }

  /** Returns the number of runnables currently waiting in the queue. */
  public int pendingTaskCount() {
    synchronized (lock) {
      return queue.size();
    }
  }

  /** Returns an unmodifiable snapshot of currently queued runnables in execution order. */
  @NonNull
  public List<Runnable> getPendingTasks() {
    synchronized (lock) {
      return Collections.unmodifiableList(new ArrayList<>(queue));
    }
  }

  /** Discards all currently queued runnables without executing them. */
  public void clear() {
    synchronized (lock) {
      queue.clear();
    }
  }

  /**
   * Overrides {@link MainThreadDispatcher#isOnMainThread()} to return {@code onMainThread}
   * regardless of the calling thread.
   */
  public void setOnMainThread(boolean onMainThread) {
    onMainThreadOverride = onMainThread;
  }

  /**
   * Restores default main-thread identity checking (returns {@code true} only on the test thread
   * that entered the rule).
   */
  public void resetOnMainThread() {
    onMainThreadOverride = null;
  }

  /** Returns the current main-thread status reported by the installed backend. */
  public boolean isOnMainThread() {
    Boolean override = onMainThreadOverride;
    if (override != null) {
      return override;
    }
    Thread expected = mainThread;
    return expected != null && Thread.currentThread() == expected;
  }

  @Override
  public Statement apply(final Statement base, Description description) {
    return new Statement() {
      @Override
      public void evaluate() throws Throwable {
        resetStateForTest();
        MainThreadDispatcher.setBackend(backend);
        try {
          base.evaluate();
        } finally {
          clear();
          MainThreadDispatcher.resetBackend();
        }
      }
    };
  }

  void resetStateForTest() {
    synchronized (lock) {
      queue.clear();
      paused = initialPaused;
    }
    onMainThreadOverride = null;
    mainThread = Thread.currentThread();
  }

  void handlePost(@NonNull Runnable runnable, boolean front) {
    boolean runImmediately;
    synchronized (lock) {
      runImmediately = !paused;
      if (!runImmediately) {
        if (front) {
          queue.addFirst(runnable);
        } else {
          queue.addLast(runnable);
        }
      }
    }
    if (runImmediately) {
      runnable.run();
    }
  }

  void handleRemoveCallbacks(@NonNull Runnable runnable) {
    synchronized (lock) {
      boolean removed = true;
      while (removed) {
        removed = queue.remove(runnable);
      }
    }
  }

  private final class RuleBackend implements MainThreadDispatcher.Backend {
    @Override
    public void post(@NonNull Runnable runnable) {
      handlePost(runnable, /* front= */ false);
    }

    @Override
    public void postAtFrontOfQueue(@NonNull Runnable runnable) {
      handlePost(runnable, /* front= */ true);
    }

    @Override
    public void removeCallbacks(@NonNull Runnable runnable) {
      handleRemoveCallbacks(runnable);
    }

    @Override
    public boolean isOnMainThread() {
      return FakeMainThreadDispatcherRule.this.isOnMainThread();
    }
  }
}
