package com.bumptech.glide.request;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import androidx.annotation.NonNull;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.request.target.SizeReadyCallback;
import com.bumptech.glide.util.MainThreadDispatcher;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;
import org.mockito.ArgumentCaptor;
import org.mockito.invocation.InvocationOnMock;
import org.mockito.stubbing.Answer;

@RunWith(JUnit4.class)
public class RequestFutureTargetTest {
  private int width;
  private int height;
  private RequestFutureTarget<Object> future;
  private Request request;
  private RequestFutureTarget.Waiter waiter;

  @Before
  public void setUp() {
    final Thread mainThread = Thread.currentThread();
    MainThreadDispatcher.setBackend(
        new MainThreadDispatcher.Backend() {
          @Override
          public void post(@NonNull Runnable runnable) {
            runnable.run();
          }

          @Override
          public void postAtFrontOfQueue(@NonNull Runnable runnable) {
            runnable.run();
          }

          @Override
          public void removeCallbacks(@NonNull Runnable runnable) {}

          @Override
          public boolean isOnMainThread() {
            return Thread.currentThread() == mainThread;
          }
        });
    width = 100;
    height = 100;
    waiter = mock(RequestFutureTarget.Waiter.class);
    future = new RequestFutureTarget<>(width, height, false, waiter);
    request = mock(Request.class);
    future.setRequest(request);
  }

  @After
  public void tearDown() {
    MainThreadDispatcher.resetBackend();
  }

  @Test
  public void callsSizeReadyCallbackOnGetSize() {
    SizeReadyCallback cb = mock(SizeReadyCallback.class);
    future.getSize(cb);
    verify(cb).onSizeReady(eq(width), eq(height));
  }

  @Test
  public void returnsFalseForDoneBeforeDone() {
    assertFalse(future.isDone());
  }

  @Test
  public void returnsTrueFromIsDoneIfDone() {
    future.onResourceReady(
        /* resource= */ new Object(),
        /* model= */ null,
        /* target= */ future,
        DataSource.DATA_DISK_CACHE,
        true /*isFirstResource*/);
    assertTrue(future.isDone());
  }

  @Test
  public void returnsFalseForIsCancelledBeforeCancelled() {
    assertFalse(future.isCancelled());
  }

  @Test
  public void returnsTrueFromCancelIfNotYetDone() {
    assertTrue(future.cancel(false));
  }

  @Test
  public void cancel_withMayInterruptIfRunningTrueAndNotFinishedRequest_clearsFuture() {
    future.cancel(true);

    verify(request).clear();
  }

  @Test
  public void cancel_withInterruptFalseAndNotFinishedRequest_doesNotClearFuture() {
    future.cancel(false);

    verify(request, never()).clear();
  }

  @Test
  public void doesNotRepeatedlyClearRequestIfCancelledRepeatedly() {
    future.cancel(true);
    future.cancel(true);

    verify(request, times(1)).clear();
  }

  @Test
  public void doesNotClearRequestIfCancelledAfterDone() {
    future.onResourceReady(
        /* resource= */ new Object(),
        /* model= */ null,
        /* target= */ future,
        DataSource.DATA_DISK_CACHE,
        true /*isFirstResource*/);
    future.cancel(true);

    verify(request, never()).clear();
  }

  @Test
  public void returnsTrueFromDoneIfCancelled() {
    future.cancel(true);
    assertTrue(future.isDone());
  }

  @Test
  public void returnsFalseFromIsCancelledIfCancelledAfterDone() {
    future.onResourceReady(
        /* resource= */ new Object(),
        /* model= */ null,
        /* target= */ future,
        DataSource.DATA_DISK_CACHE,
        true /*isFirstResource*/);
    future.cancel(true);

    assertFalse(future.isCancelled());
  }

  @Test
  public void returnsTrueFromCancelIfCancelled() {
    future.cancel(true);
    assertTrue(future.isCancelled());
  }

  @Test
  public void returnsFalseFromCancelIfDone() {
    future.onResourceReady(
        /* resource= */ new Object(),
        /* model= */ null,
        /* target= */ future,
        DataSource.DATA_DISK_CACHE,
        true /*isFirstResource*/);
    assertFalse(future.cancel(true));
  }

  @Test
  public void returnsResourceOnGetIfAlreadyDone() throws ExecutionException, InterruptedException {
    Object expected = new Object();
    future.onResourceReady(
        /* resource= */ expected,
        /* model= */ null,
        /* target= */ future,
        DataSource.DATA_DISK_CACHE,
        true /*isFirstResource*/);

    assertEquals(expected, future.get());
  }

  @Test
  public void returnsResourceOnGetWithTimeoutIfAlreadyDone()
      throws InterruptedException, ExecutionException, TimeoutException {
    Object expected = new Object();
    future.onResourceReady(
        /* resource= */ expected,
        /* model= */ null,
        /* target= */ future,
        DataSource.DATA_DISK_CACHE,
        true /*isFirstResource*/);

    assertEquals(expected, future.get(1, TimeUnit.MILLISECONDS));
  }

  @Test
  public void throwsCancellationExceptionIfCancelledBeforeGet() {
    future.cancel(true);
    assertThrows(CancellationException.class, () -> future.get());
  }

  @Test
  public void throwsCancellationExceptionIfCancelledBeforeGetWithTimeout() {
    future.cancel(true);
    assertThrows(CancellationException.class, () -> future.get(100, TimeUnit.MILLISECONDS));
  }

  @Test
  public void throwsExecutionExceptionOnGetIfExceptionBeforeGet() {
    future.onLoadFailed(/* e= */ null, /* model= */ null, future, /* isFirstResource= */ true);
    assertThrows(ExecutionException.class, () -> future.get());
  }

  @Test
  public void throwsExecutionExceptionOnGetIfExceptionWithNullValueBeforeGet() {
    future.onLoadFailed(/* e= */ null, /* model= */ null, future, /* isFirstResource= */ true);
    assertThrows(ExecutionException.class, () -> future.get(100, TimeUnit.MILLISECONDS));
  }

  @Test
  public void throwsExecutionExceptionOnGetIfExceptionBeforeGetWithTimeout() {
    future.onLoadFailed(/* e= */ null, /* model= */ null, future, /* isFirstResource= */ true);
    assertThrows(ExecutionException.class, () -> future.get(100, TimeUnit.MILLISECONDS));
  }

  @Test
  public void throwsTimeoutExceptionOnGetIfFailedToReceiveResourceInTime() {
    assertThrows(TimeoutException.class, () -> future.get(1, TimeUnit.MILLISECONDS));
  }

  @Test
  public void throwsExceptionIfGetCalledOnMainThread() {
    future = new RequestFutureTarget<>(width, height, true, waiter);
    assertThrows(IllegalArgumentException.class, () -> future.get());
  }

  @Test
  public void getSucceedsOnMainThreadIfDone() throws ExecutionException, InterruptedException {
    future = new RequestFutureTarget<>(width, height, true, waiter);
    future.onResourceReady(
        /* resource= */ new Object(),
        /* model= */ null,
        /* target= */ future,
        DataSource.DATA_DISK_CACHE,
        true /*isFirstResource*/);
    future.get();
  }

  @Test
  public void throwsInterruptedExceptionIfThreadInterruptedWhenDoneWaiting()
      throws InterruptedException {
    doAnswer(
            new Answer<Void>() {
              @Override
              public Void answer(InvocationOnMock invocationOnMock) {
                Thread.currentThread().interrupt();
                return null;
              }
            })
        .when(waiter)
        .waitForTimeout(eq(future), anyLong());

    assertThrows(InterruptedException.class, () -> future.get());
  }

  @Test
  public void throwsExecutionExceptionIfLoadFailsWhileWaiting() throws InterruptedException {
    doAnswer(
            new Answer<Void>() {
              @Override
              public Void answer(InvocationOnMock invocationOnMock) {
                future.onLoadFailed(
                    /* e= */ null, /* model= */ null, future, /* isFirstResource= */ true);
                return null;
              }
            })
        .when(waiter)
        .waitForTimeout(eq(future), anyLong());
    assertThrows(ExecutionException.class, () -> future.get());
  }

  @Test
  public void throwsCancellationExceptionIfCancelledWhileWaiting() throws InterruptedException {
    doAnswer(
            new Answer<Void>() {
              @Override
              public Void answer(InvocationOnMock invocationOnMock) {
                future.cancel(false);
                return null;
              }
            })
        .when(waiter)
        .waitForTimeout(eq(future), anyLong());
    assertThrows(CancellationException.class, () -> future.get());
  }

  @Test
  public void throwsTimeoutExceptionIfFinishesWaitingWithTimeoutAndDoesNotReceiveResult() {
    assertThrows(TimeoutException.class, () -> future.get(1, TimeUnit.MILLISECONDS));
  }

  @Test
  public void get_retriesOnSpuriousWakeupUntilResourceReady()
      throws ExecutionException, InterruptedException {
    final Object expected = new Object();
    final AtomicInteger waitCalls = new AtomicInteger();
    doAnswer(
            new Answer<Void>() {
              @Override
              public Void answer(InvocationOnMock invocationOnMock) {
                if (waitCalls.incrementAndGet() >= 3) {
                  future.onResourceReady(
                      /* resource= */ expected,
                      /* model= */ null,
                      /* target= */ future,
                      DataSource.DATA_DISK_CACHE,
                      /* isFirstResource= */ true);
                }
                return null;
              }
            })
        .when(waiter)
        .waitForTimeout(eq(future), anyLong());

    assertEquals(expected, future.get());
    verify(waiter, times(3)).waitForTimeout(eq(future), eq(0L));
  }

  @Test
  public void get_retriesOnSpuriousWakeupUntilCancelled() throws InterruptedException {
    final AtomicInteger waitCalls = new AtomicInteger();
    doAnswer(
            new Answer<Void>() {
              @Override
              public Void answer(InvocationOnMock invocationOnMock) {
                if (waitCalls.incrementAndGet() >= 2) {
                  future.cancel(false);
                }
                return null;
              }
            })
        .when(waiter)
        .waitForTimeout(eq(future), anyLong());

    assertThrows(CancellationException.class, () -> future.get());
    verify(waiter, times(2)).waitForTimeout(eq(future), eq(0L));
  }

  @Test
  public void get_retriesOnSpuriousWakeupUntilLoadFailed() throws InterruptedException {
    final AtomicInteger waitCalls = new AtomicInteger();
    doAnswer(
            new Answer<Void>() {
              @Override
              public Void answer(InvocationOnMock invocationOnMock) {
                if (waitCalls.incrementAndGet() >= 2) {
                  future.onLoadFailed(
                      /* e= */ null, /* model= */ null, future, /* isFirstResource= */ true);
                }
                return null;
              }
            })
        .when(waiter)
        .waitForTimeout(eq(future), anyLong());

    assertThrows(ExecutionException.class, () -> future.get());
    verify(waiter, times(2)).waitForTimeout(eq(future), eq(0L));
  }

  @Test
  public void notifiesAllWhenLoadFails() {
    future.onLoadFailed(/* e= */ null, /* model= */ null, future, /* isFirstResource= */ true);
    verify(waiter).notifyAll(eq(future));
  }

  @Test
  public void notifiesAllWhenResourceReady() {
    future.onResourceReady(
        /* resource= */ new Object(),
        /* model= */ null,
        /* target= */ future,
        DataSource.DATA_DISK_CACHE,
        true /*isFirstResource*/);
    verify(waiter).notifyAll(eq(future));
  }

  @Test
  public void notifiesAllOnCancelIfNotCancelled() {
    future.cancel(false);
    verify(waiter).notifyAll(eq(future));
  }

  @Test
  public void doesNotNotifyAllOnSecondCancel() {
    future.cancel(true);
    verify(waiter).notifyAll(eq(future));
    future.cancel(true);
    verify(waiter, times(1)).notifyAll(eq(future));
  }

  @Test
  public void returnsResourceIfReceivedWhileWaiting()
      throws ExecutionException, InterruptedException {
    final Object expected = new Object();
    doAnswer(
            new Answer<Void>() {
              @Override
              public Void answer(InvocationOnMock invocationOnMock) {
                future.onResourceReady(
                    /* resource= */ expected,
                    /* model= */ null,
                    /* target= */ future,
                    DataSource.DATA_DISK_CACHE,
                    true /*isFirstResource*/);
                return null;
              }
            })
        .when(waiter)
        .waitForTimeout(eq(future), anyLong());
    assertEquals(expected, future.get());
  }

  @Test
  public void waitsForeverIfNoTimeoutSet() throws ExecutionException, InterruptedException {
    final Object expected = new Object();
    doAnswer(
            new Answer<Void>() {
              @Override
              public Void answer(InvocationOnMock invocationOnMock) {
                future.onResourceReady(
                    /* resource= */ expected,
                    /* model= */ null,
                    /* target= */ future,
                    DataSource.DATA_DISK_CACHE,
                    /* isFirstResource= */ true);
                return null;
              }
            })
        .when(waiter)
        .waitForTimeout(eq(future), anyLong());

    assertEquals(expected, future.get());
    verify(waiter).waitForTimeout(eq(future), eq(0L));
  }

  @Test
  public void waitsForGivenTimeoutMillisIfTimeoutSet() throws InterruptedException {
    long timeout = 2;
    try {
      future.get(timeout, TimeUnit.MILLISECONDS);
    } catch (InterruptedException | ExecutionException e) {
      throw new RuntimeException(e);
    } catch (TimeoutException e) {
      // Expected.
    }

    verify(waiter, atLeastOnce()).waitForTimeout(eq(future), eq(timeout));
  }

  @Test
  public void convertsOtherTimeUnitsToMillisForWaiter() throws InterruptedException {
    long timeoutMicros = 1000;
    try {
      future.get(timeoutMicros, TimeUnit.MICROSECONDS);
    } catch (InterruptedException | ExecutionException e) {
      throw new RuntimeException(e);
    } catch (TimeoutException e) {
      // Expected.
    }

    verify(waiter, atLeastOnce())
        .waitForTimeout(eq(future), eq(TimeUnit.MICROSECONDS.toMillis(timeoutMicros)));
  }

  @Test
  public void doesNotWaitIfGivenTimeOutEqualToZero() throws InterruptedException {
    try {
      future.get(0, TimeUnit.MILLISECONDS);
    } catch (InterruptedException | ExecutionException e) {
      throw new RuntimeException(e);
    } catch (TimeoutException e) {
      // Expected.
    }

    verify(waiter, never()).waitForTimeout(eq(future), anyLong());
  }

  @Test
  public void getWithTimeout_largeTimeout_doesNotOverflowDeadline()
      throws ExecutionException, InterruptedException, TimeoutException {
    final Object expected = new Object();
    final AtomicInteger waitCalls = new AtomicInteger();
    doAnswer(
            new Answer<Void>() {
              @Override
              public Void answer(InvocationOnMock invocationOnMock) {
                if (waitCalls.incrementAndGet() >= 2) {
                  future.onResourceReady(
                      /* resource= */ expected,
                      /* model= */ null,
                      /* target= */ future,
                      DataSource.DATA_DISK_CACHE,
                      /* isFirstResource= */ true);
                }
                return null;
              }
            })
        .when(waiter)
        .waitForTimeout(eq(future), anyLong());

    assertEquals(expected, future.get(Long.MAX_VALUE, TimeUnit.MILLISECONDS));
    ArgumentCaptor<Long> timeoutCaptor = ArgumentCaptor.forClass(Long.class);
    verify(waiter, times(2)).waitForTimeout(eq(future), timeoutCaptor.capture());
    List<Long> timeouts = timeoutCaptor.getAllValues();
    assertEquals(Long.MAX_VALUE, (long) timeouts.get(0));
    assertTrue(timeouts.get(1) > Long.MAX_VALUE - 60_000L && timeouts.get(1) <= Long.MAX_VALUE);
  }

  @Test
  public void getWithTimeout_daysSaturation_waitsWithMaxMillis()
      throws ExecutionException, InterruptedException, TimeoutException {
    final Object expected = new Object();
    doAnswer(
            new Answer<Void>() {
              @Override
              public Void answer(InvocationOnMock invocationOnMock) {
                future.onResourceReady(
                    /* resource= */ expected,
                    /* model= */ null,
                    /* target= */ future,
                    DataSource.DATA_DISK_CACHE,
                    /* isFirstResource= */ true);
                return null;
              }
            })
        .when(waiter)
        .waitForTimeout(eq(future), anyLong());

    assertEquals(expected, future.get(Long.MAX_VALUE, TimeUnit.DAYS));
    verify(waiter).waitForTimeout(eq(future), eq(Long.MAX_VALUE));
  }

  @Test
  public void getWithTimeout_spuriousWakeup_retriesWithPositiveRemainingMillis()
      throws ExecutionException, InterruptedException, TimeoutException {
    final Object expected = new Object();
    final AtomicInteger waitCalls = new AtomicInteger();
    doAnswer(
            new Answer<Void>() {
              @Override
              public Void answer(InvocationOnMock invocationOnMock) {
                if (waitCalls.incrementAndGet() >= 3) {
                  future.onResourceReady(
                      /* resource= */ expected,
                      /* model= */ null,
                      /* target= */ future,
                      DataSource.DATA_DISK_CACHE,
                      /* isFirstResource= */ true);
                }
                return null;
              }
            })
        .when(waiter)
        .waitForTimeout(eq(future), anyLong());

    assertEquals(expected, future.get(60_000L, TimeUnit.MILLISECONDS));

    ArgumentCaptor<Long> timeoutCaptor = ArgumentCaptor.forClass(Long.class);
    verify(waiter, times(3)).waitForTimeout(eq(future), timeoutCaptor.capture());
    List<Long> timeouts = timeoutCaptor.getAllValues();
    assertEquals(60_000L, (long) timeouts.get(0));
    for (Long timeout : timeouts) {
      assertTrue(timeout > 0L && timeout <= 60_000L);
    }
  }

  @Test
  public void get_withRealWaiter_survivesSpuriousNotifyAll() throws Exception {
    final RequestFutureTarget<Object> realFuture =
        new RequestFutureTarget<>(
            width, height, /* assertBackgroundThread= */ false, new RequestFutureTarget.Waiter());
    final Object expected = new Object();
    final CountDownLatch started = new CountDownLatch(1);
    final AtomicReference<Object> result = new AtomicReference<>();
    final AtomicReference<Throwable> failure = new AtomicReference<>();

    Thread getter =
        new Thread(
            new Runnable() {
              @Override
              public void run() {
                started.countDown();
                try {
                  result.set(realFuture.get());
                } catch (Throwable t) {
                  failure.set(t);
                }
              }
            });
    getter.start();
    assertTrue(started.await(5, TimeUnit.SECONDS));

    long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (getter.getState() != Thread.State.WAITING && System.nanoTime() < deadlineNanos) {
      Thread.yield();
    }
    assertEquals(Thread.State.WAITING, getter.getState());

    synchronized (realFuture) {
      realFuture.notifyAll();
    }
    while (getter.getState() != Thread.State.WAITING && System.nanoTime() < deadlineNanos) {
      Thread.yield();
    }
    assertTrue(getter.isAlive());
    assertFalse(realFuture.isDone());

    realFuture.onResourceReady(
        /* resource= */ expected,
        /* model= */ null,
        /* target= */ realFuture,
        DataSource.DATA_DISK_CACHE,
        /* isFirstResource= */ true);
    getter.join(5000);
    assertFalse(getter.isAlive());
    if (failure.get() != null) {
      throw new AssertionError(failure.get());
    }
    assertEquals(expected, result.get());
  }

  @Test
  public void getWithTimeout_withRealWaiter_survivesSpuriousNotifyAll() throws Exception {
    final RequestFutureTarget<Object> realFuture =
        new RequestFutureTarget<>(
            width, height, /* assertBackgroundThread= */ false, new RequestFutureTarget.Waiter());
    final Object expected = new Object();
    final CountDownLatch started = new CountDownLatch(1);
    final AtomicReference<Object> result = new AtomicReference<>();
    final AtomicReference<Throwable> failure = new AtomicReference<>();

    Thread getter =
        new Thread(
            new Runnable() {
              @Override
              public void run() {
                started.countDown();
                try {
                  result.set(realFuture.get(30, TimeUnit.SECONDS));
                } catch (Throwable t) {
                  failure.set(t);
                }
              }
            });
    getter.start();
    assertTrue(started.await(5, TimeUnit.SECONDS));

    long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (getter.getState() != Thread.State.TIMED_WAITING && System.nanoTime() < deadlineNanos) {
      Thread.yield();
    }
    assertEquals(Thread.State.TIMED_WAITING, getter.getState());

    synchronized (realFuture) {
      realFuture.notifyAll();
    }
    while (getter.getState() != Thread.State.TIMED_WAITING && System.nanoTime() < deadlineNanos) {
      Thread.yield();
    }
    assertTrue(getter.isAlive());
    assertFalse(realFuture.isDone());

    realFuture.onResourceReady(
        /* resource= */ expected,
        /* model= */ null,
        /* target= */ realFuture,
        DataSource.DATA_DISK_CACHE,
        /* isFirstResource= */ true);
    getter.join(5000);
    assertFalse(getter.isAlive());
    if (failure.get() != null) {
      throw new AssertionError(failure.get());
    }
    assertEquals(expected, result.get());
  }
}
