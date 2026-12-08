package com.bumptech.glide.testutil;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.os.Debug;
import android.os.Handler;
import android.os.Looper;
import android.widget.ImageView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.core.app.ApplicationProvider;
import com.bumptech.glide.Glide;
import com.bumptech.glide.RequestBuilder;
import com.bumptech.glide.request.FutureTarget;
import com.bumptech.glide.request.Request;
import com.bumptech.glide.request.target.DrawableImageViewTarget;
import com.bumptech.glide.request.target.SizeReadyCallback;
import com.bumptech.glide.request.target.Target;
import com.bumptech.glide.request.transition.Transition;
import com.bumptech.glide.util.Executors;
import com.bumptech.glide.util.Preconditions;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Helper for running sections of code on the main thread in emulator tests.
 *
 * <p>Android / Robolectric-only: depends on Android {@code Handler}, {@code Looper}, and {@code
 * ApplicationProvider}.
 */
public class ConcurrencyHelper {
  private static final long TIMEOUT_SECONDS = 10;
  private static final TimeUnit TIMEOUT_UNIT = TimeUnit.SECONDS;
  private static final Runnable NO_OP =
      new Runnable() {
        @Override
        public void run() {
          // Do nothing.
        }
      };

  private final Handler handler;
  @Nullable private final Thread handlerThread;
  private final long timeout;
  private final TimeUnit timeoutUnit;

  public ConcurrencyHelper() {
    this(new Handler(Looper.getMainLooper()), TIMEOUT_SECONDS, TIMEOUT_UNIT);
  }

  ConcurrencyHelper(@NonNull Handler handler) {
    this(handler, TIMEOUT_SECONDS, TIMEOUT_UNIT);
  }

  ConcurrencyHelper(@NonNull Handler handler, long timeout, @NonNull TimeUnit timeoutUnit) {
    this.handler = Preconditions.checkNotNull(handler);
    Looper looper = handler.getLooper();
    this.handlerThread = looper == null ? null : looper.getThread();
    this.timeout = timeout;
    this.timeoutUnit = Preconditions.checkNotNull(timeoutUnit);
  }

  public <T> T get(final Future<T> future) {
    final AtomicReference<T> reference = new AtomicReference<>();
    wait(
        new Waiter() {
          @Override
          public boolean await(long timeout, TimeUnit timeUnit) throws InterruptedException {
            try {
              reference.set(future.get(timeout, timeUnit));
              return true;
            } catch (ExecutionException e) {
              throw new RuntimeException(e.getCause());
            } catch (TimeoutException e) {
              return false;
            }
          }
        },
        timeout,
        timeoutUnit);
    return reference.get();
  }

  public <T> Target<T> wait(FutureTarget<T> future) {
    get(future);
    return future;
  }

  public void loadOnOtherThread(final Runnable runnable) {
    Preconditions.checkNotNull(runnable);
    final OtherThreadTask task = new OtherThreadTask(runnable);
    final Thread thread = new Thread(task);
    task.setThread(thread);
    thread.start();

    wait(task, timeout, timeoutUnit);
    task.rethrowIfFailed();
  }

  public void loadOnMainThread(final RequestBuilder<Drawable> builder, ImageView imageView) {
    loadOnMainThread(builder, new DrawableImageViewTarget(imageView));
  }

  public void clearOnMainThread(final ImageView imageView) {
    runOnMainThread(
        new Runnable() {
          @Override
          // Required to avoid a weird emulator issue where the Application passed here is otherwise
          // cast to a FragmentActivity...
          @SuppressWarnings("cast")
          public void run() {
            Glide.with((Context) ApplicationProvider.getApplicationContext()).clear(imageView);
          }
        });
  }

  public void loadUntilFirstFinish(final RequestBuilder<Drawable> builder, ImageView imageView) {
    loadUntilFirstFinish(builder, new DrawableImageViewTarget(imageView));
  }

  private <T> void loadUntilFirstFinish(final RequestBuilder<T> builder, final Target<T> target) {
    final CountDownLatch latch = new CountDownLatch(1);
    callOnMainThread(
        new Callable<Target<T>>() {
          @Override
          public Target<T> call() {
            builder.into(
                new Target<T>() {
                  @Override
                  public void onStart() {
                    target.onStart();
                  }

                  @Override
                  public void onStop() {
                    target.onStop();
                  }

                  @Override
                  public void onDestroy() {
                    target.onDestroy();
                  }

                  @Override
                  public void onResourceReady(
                      @NonNull T resource, @Nullable Transition<? super T> transition) {
                    target.onResourceReady(resource, transition);
                    latch.countDown();
                  }

                  @Override
                  public void onLoadCleared(@Nullable Drawable placeholder) {
                    target.onLoadCleared(placeholder);
                  }

                  @Override
                  public void onLoadStarted(@Nullable Drawable placeholder) {
                    target.onLoadStarted(placeholder);
                  }

                  @Override
                  public void onLoadFailed(@Nullable Drawable errorDrawable) {
                    target.onLoadFailed(errorDrawable);
                    latch.countDown();
                  }

                  @Override
                  public void getSize(@NonNull SizeReadyCallback cb) {
                    target.getSize(cb);
                  }

                  @Override
                  public void removeCallback(@NonNull SizeReadyCallback cb) {
                    target.removeCallback(cb);
                  }

                  @Override
                  public void setRequest(@Nullable Request request) {
                    target.setRequest(request);
                  }

                  @Nullable
                  @Override
                  public Request getRequest() {
                    return target.getRequest();
                  }
                });
            return target;
          }
        });
    waitOnLatch(latch);
  }

  private <T> void loadOnMainThread(final RequestBuilder<T> builder, final Target<T> target) {
    final CountDownLatch latch = new CountDownLatch(1);
    callOnMainThread(
        new Callable<Target<T>>() {
          @Override
          public Target<T> call() {
            builder.into(
                new Target<T>() {
                  @Override
                  public void onStart() {
                    target.onStart();
                  }

                  @Override
                  public void onStop() {
                    target.onStop();
                  }

                  @Override
                  public void onDestroy() {
                    target.onDestroy();
                  }

                  @Override
                  public void onResourceReady(
                      @NonNull T resource, @Nullable Transition<? super T> transition) {
                    target.onResourceReady(resource, transition);
                    checkRequestAndMaybeReleaseLatch();
                  }

                  @Override
                  public void onLoadCleared(@Nullable Drawable placeholder) {
                    target.onLoadCleared(placeholder);
                  }

                  @Override
                  public void onLoadStarted(@Nullable Drawable placeholder) {
                    target.onLoadStarted(placeholder);
                  }

                  @Override
                  public void onLoadFailed(@Nullable Drawable errorDrawable) {
                    target.onLoadFailed(errorDrawable);
                    checkRequestAndMaybeReleaseLatch();
                  }

                  @Override
                  public void getSize(@NonNull SizeReadyCallback cb) {
                    target.getSize(cb);
                  }

                  @Override
                  public void removeCallback(@NonNull SizeReadyCallback cb) {
                    target.removeCallback(cb);
                  }

                  @Override
                  public void setRequest(@Nullable Request request) {
                    target.setRequest(request);
                  }

                  @Nullable
                  @Override
                  public Request getRequest() {
                    return target.getRequest();
                  }

                  // We can't guarantee the ordering of when this callback is called and when the
                  // request's state is updated, so it's safer to post the check back to the UI
                  // thread.
                  private void checkRequestAndMaybeReleaseLatch() {
                    Executors.mainThreadExecutor()
                        .execute(
                            new Runnable() {
                              @Override
                              public void run() {
                                if (!Preconditions.checkNotNull(getRequest()).isRunning()) {
                                  latch.countDown();
                                }
                              }
                            });
                  }
                });
            return target;
          }
        });
    waitOnLatch(latch);
  }

  public void pokeMainThread() {
    runOnMainThread(NO_OP);
  }

  public void runOnMainThread(final Runnable runnable) {
    Preconditions.checkNotNull(runnable);
    if (handlerThread == Thread.currentThread()) {
      runnable.run();
      return;
    }
    executeOnHandlerAndWait(new SyncTask(runnable));
  }

  <T> void callOnMainThread(final Callable<T> callable) {
    Preconditions.checkNotNull(callable);
    if (handlerThread == Thread.currentThread()) {
      try {
        callable.call();
        return;
      } catch (Throwable t) {
        rethrow(t);
      }
    }
    executeOnHandlerAndWait(new SyncTask(callable));
  }

  private void executeOnHandlerAndWait(SyncTask task) {
    if (!handler.post(task)) {
      throw new IllegalStateException("Failed to post task to Handler: " + handler);
    }
    wait(task, timeout, timeoutUnit);
    task.rethrowIfFailed();
  }

  public static void waitOnLatch(final CountDownLatch latch) {
    if (latch.getCount() == 0 && !Thread.currentThread().isInterrupted()) {
      return;
    }
    wait(
        new Waiter() {
          @Override
          public boolean await(long timeout, TimeUnit timeUnit) throws InterruptedException {
            return latch.await(timeout, timeUnit);
          }
        },
        TIMEOUT_SECONDS,
        TIMEOUT_UNIT);
  }

  static void rethrow(Throwable t) {
    if (t instanceof RuntimeException) {
      throw (RuntimeException) t;
    }
    if (t instanceof Error) {
      throw (Error) t;
    }
    throw new RuntimeException(t);
  }

  private interface Waiter {
    boolean await(long timeout, TimeUnit timeUnit) throws InterruptedException;
  }

  private static void wait(Waiter waiter, long timeout, TimeUnit timeoutUnit) {
    boolean isFinished = false;
    do {
      try {
        try {
          isFinished = waiter.await(timeout, timeoutUnit);
          if (!isFinished) {
            throw new WaiterException("Timed out while waiting");
          }
        } catch (InterruptedException e) {
          throw new WaiterException(e);
        }
      } catch (WaiterException e) {
        if (Debug.isDebuggerConnected()) {
          continue;
        }
        throw e;
      }
    } while (Debug.isDebuggerConnected() && !isFinished);
  }

  private static final class OtherThreadTask implements Runnable, Waiter {
    private final Runnable runnable;
    private Thread thread;
    @Nullable private Throwable error;
    private volatile boolean isDone;

    OtherThreadTask(Runnable runnable) {
      this.runnable = runnable;
    }

    void setThread(Thread thread) {
      this.thread = thread;
    }

    @Override
    public void run() {
      try {
        runnable.run();
      } catch (Throwable t) {
        error = t;
      } finally {
        isDone = true;
      }
    }

    @Override
    public boolean await(long timeout, TimeUnit timeUnit) throws InterruptedException {
      long timeoutNanos = timeUnit.toNanos(timeout);
      if (timeoutNanos <= 0L) {
        return isDone;
      }
      thread.join(timeoutNanos / 1_000_000L, (int) (timeoutNanos % 1_000_000L));
      return isDone;
    }

    void rethrowIfFailed() {
      if (isDone && error != null) {
        rethrow(error);
      }
    }
  }

  private static final class SyncTask extends CountDownLatch implements Runnable, Waiter {
    @Nullable private final Runnable runnable;
    @Nullable private final Callable<?> callable;
    @Nullable private volatile Throwable error;

    SyncTask(Runnable runnable) {
      super(1);
      this.runnable = runnable;
      this.callable = null;
    }

    SyncTask(Callable<?> callable) {
      super(1);
      this.runnable = null;
      this.callable = callable;
    }

    @Override
    public void run() {
      try {
        if (runnable != null) {
          runnable.run();
        } else if (callable != null) {
          callable.call();
        }
      } catch (Throwable t) {
        error = t;
      } finally {
        countDown();
      }
    }

    @Override
    public boolean await(long timeout, TimeUnit timeUnit) throws InterruptedException {
      return super.await(timeout, timeUnit);
    }

    void rethrowIfFailed() {
      Throwable captured = error;
      if (captured != null) {
        rethrow(captured);
      }
    }
  }

  private static final class WaiterException extends RuntimeException {
    private static final long serialVersionUID = -627297254223169728L;

    WaiterException(String message) {
      super(message);
    }

    WaiterException(Throwable cause) {
      super(cause);
    }
  }
}
