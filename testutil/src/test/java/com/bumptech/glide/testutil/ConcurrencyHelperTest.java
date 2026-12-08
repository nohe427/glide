package com.bumptech.glide.testutil;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;

import android.os.Handler;
import android.os.HandlerThread;
import java.io.IOException;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

@RunWith(RobolectricTestRunner.class)
public final class ConcurrencyHelperTest {
  private static final long FAST_FAIL_BUDGET_MS = 2_000L;

  private HandlerThread looperThread;
  private Handler handler;
  private ConcurrencyHelper concurrencyHelper;

  @Before
  public void setUp() {
    looperThread = new HandlerThread("concurrency-helper-test");
    looperThread.start();
    handler = new Handler(looperThread.getLooper());
    concurrencyHelper = new ConcurrencyHelper(handler);
  }

  @After
  public void tearDown() {
    looperThread.quit();
  }

  @Test
  public void runOnMainThread_succeedsOnLooperThread() {
    AtomicReference<Thread> observedThread = new AtomicReference<>();
    concurrencyHelper.runOnMainThread(() -> observedThread.set(Thread.currentThread()));
    assertThat(observedThread.get()).isSameInstanceAs(looperThread);
  }

  @Test
  public void runOnMainThread_whenRuntimeExceptionThrown_failsFastAndKeepsLooperAlive() {
    IllegalStateException expected = new IllegalStateException("handler runtime failure");
    long startNanos = System.nanoTime();

    IllegalStateException thrown =
        assertThrows(
            IllegalStateException.class,
            () ->
                concurrencyHelper.runOnMainThread(
                    () -> {
                      throw expected;
                    }));

    long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    assertThat(thrown).isSameInstanceAs(expected);
    assertThat(elapsedMs).isLessThan(FAST_FAIL_BUDGET_MS);

    AtomicBoolean stillAlive = new AtomicBoolean();
    concurrencyHelper.runOnMainThread(() -> stillAlive.set(true));
    assertThat(stillAlive.get()).isTrue();
  }

  @Test
  public void runOnMainThread_whenAssertionErrorThrown_failsFastAndKeepsLooperAlive() {
    AssertionError expected = new AssertionError("handler assertion failure");
    long startNanos = System.nanoTime();

    AssertionError thrown =
        assertThrows(
            AssertionError.class,
            () ->
                concurrencyHelper.runOnMainThread(
                    () -> {
                      throw expected;
                    }));

    long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    assertThat(thrown).isSameInstanceAs(expected);
    assertThat(elapsedMs).isLessThan(FAST_FAIL_BUDGET_MS);

    AtomicBoolean stillAlive = new AtomicBoolean();
    concurrencyHelper.runOnMainThread(() -> stillAlive.set(true));
    assertThat(stillAlive.get()).isTrue();
  }

  @Test
  public void callOnMainThread_whenCheckedExceptionThrown_failsFastAndWrapsCause() {
    IOException expected = new IOException("checked failure");
    long startNanos = System.nanoTime();

    RuntimeException thrown =
        assertThrows(
            RuntimeException.class,
            () ->
                concurrencyHelper.callOnMainThread(
                    new Callable<Void>() {
                      @Override
                      public Void call() throws Exception {
                        throw expected;
                      }
                    }));

    long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    assertThat(thrown).hasCauseThat().isSameInstanceAs(expected);
    assertThat(elapsedMs).isLessThan(FAST_FAIL_BUDGET_MS);
  }

  @Test
  public void runOnMainThread_whenHandlerBlockedPastTimeout_throwsWaiterException() {
    ConcurrencyHelper shortTimeout = new ConcurrencyHelper(handler, 50, TimeUnit.MILLISECONDS);
    CountDownLatch blockHandler = new CountDownLatch(1);
    handler.post(
        () -> {
          try {
            blockHandler.await(5, TimeUnit.SECONDS);
          } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
          }
        });

    try {
      RuntimeException thrown =
          assertThrows(RuntimeException.class, () -> shortTimeout.runOnMainThread(() -> {}));
      assertThat(thrown).hasMessageThat().contains("Timed out while waiting");
    } finally {
      blockHandler.countDown();
    }
  }

  @Test
  public void runOnMainThread_whenNestedOnHandlerThread_runsDirectlyWithoutDeadlocking() {
    AtomicBoolean nestedRan = new AtomicBoolean();
    concurrencyHelper.runOnMainThread(
        () -> concurrencyHelper.runOnMainThread(() -> nestedRan.set(true)));
    assertThat(nestedRan.get()).isTrue();
  }

  @Test
  public void pokeMainThread_flushesPriorHandlerMessages() {
    AtomicBoolean priorRan = new AtomicBoolean();
    handler.post(() -> priorRan.set(true));

    concurrencyHelper.pokeMainThread();

    assertThat(priorRan.get()).isTrue();
  }

  @Test
  public void loadOnOtherThread_succeedsOnDifferentThread() {
    Thread caller = Thread.currentThread();
    AtomicReference<Thread> worker = new AtomicReference<>();

    concurrencyHelper.loadOnOtherThread(() -> worker.set(Thread.currentThread()));

    assertThat(worker.get()).isNotNull();
    assertThat(worker.get()).isNotSameInstanceAs(caller);
  }

  @Test
  public void loadOnOtherThread_whenRuntimeExceptionThrown_failsFastWithExactException() {
    IllegalArgumentException expected = new IllegalArgumentException("worker runtime failure");
    long startNanos = System.nanoTime();

    IllegalArgumentException thrown =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                concurrencyHelper.loadOnOtherThread(
                    () -> {
                      throw expected;
                    }));

    long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    assertThat(thrown).isSameInstanceAs(expected);
    assertThat(elapsedMs).isLessThan(FAST_FAIL_BUDGET_MS);
  }

  @Test
  public void loadOnOtherThread_whenAssertionErrorThrown_failsFastWithExactError() {
    AssertionError expected = new AssertionError("worker assertion failure");
    long startNanos = System.nanoTime();

    AssertionError thrown =
        assertThrows(
            AssertionError.class,
            () ->
                concurrencyHelper.loadOnOtherThread(
                    () -> {
                      throw expected;
                    }));

    long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    assertThat(thrown).isSameInstanceAs(expected);
    assertThat(elapsedMs).isLessThan(FAST_FAIL_BUDGET_MS);
  }

  @Test
  public void loadOnOtherThread_whenWorkerHangsPastTimeout_throwsWaiterException() {
    ConcurrencyHelper shortTimeout = new ConcurrencyHelper(handler, 50, TimeUnit.MILLISECONDS);
    CountDownLatch blockWorker = new CountDownLatch(1);
    try {
      RuntimeException thrown =
          assertThrows(
              RuntimeException.class,
              () ->
                  shortTimeout.loadOnOtherThread(
                      () -> {
                        try {
                          blockWorker.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException ignored) {
                          Thread.currentThread().interrupt();
                        }
                      }));
      assertThat(thrown).hasMessageThat().contains("Timed out while waiting");
    } finally {
      blockWorker.countDown();
    }
  }

  @Test
  public void waitOnLatch_whenAlreadyZero_returnsImmediately() {
    CountDownLatch latch = new CountDownLatch(0);
    ConcurrencyHelper.waitOnLatch(latch);
  }

  @Test
  public void waitOnLatch_whenInterrupted_throwsWaiterException() {
    CountDownLatch latch = new CountDownLatch(0);
    Thread.currentThread().interrupt();
    try {
      RuntimeException thrown =
          assertThrows(RuntimeException.class, () -> ConcurrencyHelper.waitOnLatch(latch));
      assertThat(thrown).hasCauseThat().isInstanceOf(InterruptedException.class);
    } finally {
      assertThat(Thread.interrupted()).isFalse();
    }
  }
}
