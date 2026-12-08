package com.bumptech.glide.integration.concurrent;

import android.graphics.drawable.Drawable;
import androidx.annotation.GuardedBy;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.bumptech.glide.RequestBuilder;
import com.bumptech.glide.RequestManager;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.engine.GlideException;
import com.bumptech.glide.request.Request;
import com.bumptech.glide.request.RequestListener;
import com.bumptech.glide.request.target.SizeReadyCallback;
import com.bumptech.glide.request.target.Target;
import com.bumptech.glide.request.transition.Transition;
import com.bumptech.glide.util.Executors;
import com.bumptech.glide.util.Preconditions;
import com.bumptech.glide.util.Util;
import com.google.common.util.concurrent.AbstractFuture;
import com.google.common.util.concurrent.ListenableFuture;
import java.util.concurrent.Executor;

/** Utilities for getting ListenableFutures out of Glide. */
public final class GlideFutures {

  /**
   * Preloads the resource for {@code builder} and returns a {@link ListenableFuture} that can be
   * used to monitor status.
   *
   * <p>Unlike {@link #submitAndExecute(RequestManager, RequestBuilder, ResourceConsumer,
   * Executor)}, {@code preload} does not expose the loaded resource and therefore clears the target
   * and releases resources immediately on completion, failure, or cancellation (regardless of {@code
   * mayInterruptIfRunning}) without scheduling work on {@code executor}.
   */
  public static ListenableFuture<Void> preload(
      final RequestManager requestManager, RequestBuilder<?> builder, Executor executor) {
    Preconditions.checkNotNull(requestManager);
    Preconditions.checkNotNull(executor);
    return preloadInternal(requestManager, builder);
  }

  private static <T> ListenableFuture<Void> preloadInternal(
      RequestManager requestManager, RequestBuilder<T> builder) {
    PreloadFuture<T> future = new PreloadFuture<>(requestManager);
    future.submitRequest(builder);
    return future;
  }

  /**
   * Acts on a resource loaded by Glide.
   *
   * @param <T> The type of resource (Bitmap, Drawable etc).
   */
  public interface ResourceConsumer<T> {
    void act(T resource);
  }

  /**
   * Submits the provided request, performs the provided {@code action} and returns a {@link
   * ListenableFuture} that can be used to cancel the request or monitor its status.
   *
   * <p>Cancellation clears the resource immediately if cancelled before {@code action} begins
   * executing on {@code executor}. If cancelled while {@code action} is already executing, the
   * resource is cleared once {@code action} finishes so the resource is never returned to Glide's
   * pool while still in use.
   *
   * <p>If you do not need to interact with resource, use {@link #preload(RequestManager,
   * RequestBuilder, Executor)}. {@code preload} is more efficient because it knows that the
   * resource is never used and can always clear the resource immediately on cancellation, unlike
   * this method.
   *
   * <p>An example usage:
   *
   * <pre>{@code
   *   ListenableFuture<Void> future =
   *     submitAndExecute(
   *       requestManager,
   *       requestBuilder,
   *       (bitmap) -> doSomethingWithBitmap(bitmap),
   *       backgroundExecutor);
   * ;
   * }</pre>
   *
   * @param <T> The type of resource that will be loaded (Bitmap, Drawable, etc).
   */
  public static <T> ListenableFuture<Void> submitAndExecute(
      final RequestManager requestManager,
      RequestBuilder<T> requestBuilder,
      final ResourceConsumer<T> action,
      Executor executor) {
    Preconditions.checkNotNull(requestManager);
    Preconditions.checkNotNull(action);
    Preconditions.checkNotNull(executor);
    ActionFuture<T> future = new ActionFuture<>(requestManager, action, executor);
    future.submitRequest(requestBuilder);
    return future;
  }

  /**
   * Convert a pending load request into a ListenableFuture.
   *
   * <p>Sample code:
   *
   * <pre>{@code
   * ListenableFuture<File> image =
   *     GlideFutures.submit(requestManager.asFile().load(url));
   * }</pre>
   *
   * @param requestBuilder A request builder for the resource to load. It must be tied to an
   *     application Glide instance, and must not have a listener set.
   * @param <T> The type of resource that will be loaded (Bitmap, Drawable, etc).
   */
  public static <T> ListenableFuture<T> submit(final RequestBuilder<T> requestBuilder) {
    SubmitFuture<T> future = new SubmitFuture<>();
    future.submitRequest(requestBuilder);
    return future;
  }

  private abstract static class BaseGlideFuture<V, R> extends AbstractFuture<V>
      implements Target<R>, RequestListener<R> {
    @Nullable private volatile Request request;

    @Override
    public final void getSize(@NonNull SizeReadyCallback cb) {
      cb.onSizeReady(Target.SIZE_ORIGINAL, Target.SIZE_ORIGINAL);
    }

    @Override
    public final void removeCallback(@NonNull SizeReadyCallback cb) {
      // Do nothing because we do not retain references to SizeReadyCallbacks.
    }

    @Override
    public final void setRequest(@Nullable Request request) {
      this.request = request;
    }

    @Override
    @Nullable
    public final Request getRequest() {
      return request;
    }

    @Override
    public void onLoadStarted(@Nullable Drawable placeholder) {
      // Do nothing.
    }

    @Override
    public void onLoadFailed(@Nullable Drawable errorDrawable) {
      // Do nothing.
    }

    @Override
    public void onResourceReady(@NonNull R resource, @Nullable Transition<? super R> transition) {
      // Do nothing.
    }

    @Override
    public void onLoadCleared(@Nullable Drawable placeholder) {
      // Do nothing.
    }

    @Override
    public void onStart() {
      // Do nothing.
    }

    @Override
    public void onStop() {
      // Do nothing.
    }

    @Override
    public void onDestroy() {
      // Do nothing.
    }

    @Override
    @Nullable
    protected String pendingToString() {
      Request localRequest = this.request;
      if (localRequest != null) {
        return "request=[" + localRequest + "]";
      }
      return null;
    }

    protected final boolean isTerminalSuccess() {
      Request localRequest = this.request;
      return localRequest == null || localRequest.isComplete();
    }

    protected final boolean isTerminalFailure() {
      Request localRequest = this.request;
      return localRequest == null
          || !localRequest.isRunning()
              && !localRequest.isComplete()
              && !localRequest.isCleared();
    }
  }

  private static final class SubmitFuture<T> extends BaseGlideFuture<T, T> {

    void submitRequest(RequestBuilder<T> requestBuilder) {
      try {
        requestBuilder.into(this, /* targetListener= */ this, Executors.directExecutor());
      } catch (RuntimeException e) {
        setException(e);
      }
    }

    @Override
    public boolean cancel(boolean mayInterruptIfRunning) {
      boolean cancelled = super.cancel(mayInterruptIfRunning);
      if (cancelled && mayInterruptIfRunning) {
        Request localRequest = getRequest();
        setRequest(null);
        if (localRequest != null) {
          localRequest.clear();
        }
      }
      return cancelled;
    }

    @Override
    public boolean onLoadFailed(
        @Nullable GlideException e,
        @Nullable Object model,
        @NonNull Target<T> target,
        boolean isFirst) {
      if (!isDone() && isTerminalFailure()) {
        setException(e != null ? e : new RuntimeException("Unknown error"));
        setRequest(null);
      }
      return true;
    }

    @Override
    public boolean onResourceReady(
        @NonNull T resource,
        @NonNull Object model,
        @NonNull Target<T> target,
        @NonNull DataSource dataSource,
        boolean isFirst) {
      if (!isDone() && isTerminalSuccess()) {
        try {
          set(resource);
        } catch (Throwable t) {
          setException(t);
        } finally {
          setRequest(null);
        }
      }
      return true;
    }
  }

  private abstract static class ClearableGlideFuture<V, R> extends BaseGlideFuture<V, R>
      implements Executor {
    // Tracks whether the current thread is inside our own into() or SingleRequest callback
    // dispatch so target clearing is deferred until SingleRequest unwinds isCallingCallbacks.
    private static final ThreadLocal<ClearableGlideFuture<?, ?>> ACTIVE_CALLBACK =
        new ThreadLocal<>();

    static final int OUTCOME_NONE = 0;
    static final int OUTCOME_SUCCESS = 1;
    static final int OUTCOME_FAILURE = 2;
    static final int OUTCOME_CANCELLED_CLEAR = 3;

    final RequestManager requestManager;

    @Nullable private volatile Thread intoThread;
    private volatile boolean anyExecuteEntered;

    @GuardedBy("this")
    int pendingOutcome = OUTCOME_NONE;

    @GuardedBy("this")
    @Nullable
    Throwable pendingFailure;

    @GuardedBy("this")
    boolean clearRequested;

    @GuardedBy("this")
    boolean cleared;

    ClearableGlideFuture(RequestManager requestManager) {
      this.requestManager = requestManager;
    }

    final void submitRequest(RequestBuilder<R> builder) {
      Thread current = Thread.currentThread();
      Thread previousInto = intoThread;
      boolean enteredTopLevel = previousInto != current;
      if (enteredTopLevel) {
        intoThread = current;
      }
      try {
        builder.into(this, /* targetListener= */ this, /* callbackExecutor= */ this);
      } catch (RuntimeException e) {
        recordSubmissionFailure(e);
      } finally {
        if (enteredTopLevel) {
          intoThread = previousInto;
        }
      }
      if (enteredTopLevel) {
        drainPending();
      }
    }

    @Override
    public final void execute(@NonNull Runnable command) {
      Thread current = Thread.currentThread();
      if (intoThread == current) {
        command.run();
        return;
      }
      if (!anyExecuteEntered) {
        anyExecuteEntered = true;
      }
      ClearableGlideFuture<?, ?> previous = ACTIVE_CALLBACK.get();
      boolean enteredTopLevel = previous != this;
      if (enteredTopLevel) {
        ACTIVE_CALLBACK.set(this);
      }
      try {
        command.run();
      } finally {
        if (enteredTopLevel) {
          ACTIVE_CALLBACK.set(previous);
        }
      }
      if (enteredTopLevel) {
        drainPending();
      }
    }

    final boolean isInDispatchScope() {
      Thread localInto = intoThread;
      if (localInto != null && localInto == Thread.currentThread()) {
        return true;
      }
      return anyExecuteEntered && ACTIVE_CALLBACK.get() == this;
    }

    final void postDrainToUiThread() {
      Util.postOnUiThread(
          new Runnable() {
            @Override
            public void run() {
              drainPending();
            }
          });
    }

    @Nullable
    final Throwable clearTargetIfNeeded() {
      try {
        if (getRequest() != null) {
          requestManager.clear(this);
        }
        return null;
      } catch (Throwable t) {
        return t;
      } finally {
        setRequest(null);
      }
    }

    abstract void recordSubmissionFailure(RuntimeException e);

    abstract void drainPending();
  }

  private static final class PreloadFuture<T> extends ClearableGlideFuture<Void, T> {
    @GuardedBy("this")
    private boolean settled;

    PreloadFuture(RequestManager requestManager) {
      super(requestManager);
    }

    @Override
    void recordSubmissionFailure(RuntimeException e) {
      synchronized (this) {
        if (!settled && pendingOutcome == OUTCOME_NONE) {
          pendingOutcome = OUTCOME_FAILURE;
          pendingFailure = e;
        }
      }
    }

    @Override
    public boolean onLoadFailed(
        @Nullable GlideException e,
        @Nullable Object model,
        @NonNull Target<T> target,
        boolean isFirst) {
      if (!isTerminalFailure()) {
        return true;
      }
      Throwable error = e != null ? e : new RuntimeException("Unknown error");
      boolean inScope = isInDispatchScope();
      synchronized (this) {
        if (settled || pendingOutcome != OUTCOME_NONE) {
          return true;
        }
        pendingOutcome = OUTCOME_FAILURE;
        pendingFailure = error;
      }
      if (!inScope) {
        postDrainToUiThread();
      }
      return true;
    }

    @Override
    public boolean onResourceReady(
        @NonNull T resource,
        @NonNull Object model,
        @NonNull Target<T> target,
        @NonNull DataSource dataSource,
        boolean isFirst) {
      if (!isTerminalSuccess()) {
        return true;
      }
      boolean inScope = isInDispatchScope();
      synchronized (this) {
        if (settled || pendingOutcome != OUTCOME_NONE) {
          return true;
        }
        pendingOutcome = OUTCOME_SUCCESS;
      }
      if (!inScope) {
        postDrainToUiThread();
      }
      return true;
    }

    @Override
    public boolean cancel(boolean mayInterruptIfRunning) {
      boolean cancelled = super.cancel(mayInterruptIfRunning);
      if (!cancelled) {
        return false;
      }
      boolean inScope = isInDispatchScope();
      boolean shouldClear = false;
      synchronized (this) {
        settled = true;
        pendingOutcome = OUTCOME_NONE;
        pendingFailure = null;
        if (inScope) {
          if (!cleared) {
            clearRequested = true;
          }
        } else if (!cleared) {
          cleared = true;
          shouldClear = true;
        }
      }
      if (shouldClear) {
        clearTargetIfNeeded();
      }
      return true;
    }

    @Override
    void drainPending() {
      boolean shouldClear = false;
      int outcome = OUTCOME_NONE;
      Throwable failure = null;

      synchronized (this) {
        if (clearRequested && !cleared) {
          clearRequested = false;
          cleared = true;
          shouldClear = true;
        } else if (!settled && pendingOutcome != OUTCOME_NONE) {
          settled = true;
          outcome = pendingOutcome;
          failure = pendingFailure;
          pendingOutcome = OUTCOME_NONE;
          pendingFailure = null;
          if (!cleared) {
            cleared = true;
            shouldClear = true;
          }
        } else {
          return;
        }
      }

      Throwable clearFailure = null;
      if (shouldClear) {
        clearFailure = clearTargetIfNeeded();
      }

      if (outcome == OUTCOME_SUCCESS) {
        if (clearFailure != null) {
          setException(clearFailure);
        } else {
          set(null);
        }
      } else if (outcome == OUTCOME_FAILURE) {
        setException(failure != null ? failure : clearFailure);
      }
    }
  }

  private static final class ActionFuture<T> extends ClearableGlideFuture<Void, T>
      implements Runnable {
    private static final int STATE_PENDING = 0;
    private static final int STATE_CANCELLED_PENDING = 1;
    private static final int STATE_LOADED = 2;
    private static final int STATE_EXECUTING = 3;
    private static final int STATE_DONE = 4;

    private final ResourceConsumer<T> action;
    private final Executor executor;

    @GuardedBy("this")
    private int state = STATE_PENDING;

    @GuardedBy("this")
    @Nullable
    private T result;

    ActionFuture(
        RequestManager requestManager, ResourceConsumer<T> action, Executor executor) {
      super(requestManager);
      this.action = action;
      this.executor = executor;
    }

    @Override
    void recordSubmissionFailure(RuntimeException e) {
      synchronized (this) {
        if (state == STATE_PENDING && pendingOutcome == OUTCOME_NONE) {
          pendingOutcome = OUTCOME_FAILURE;
          pendingFailure = e;
        }
      }
    }

    @Override
    public boolean onLoadFailed(
        @Nullable GlideException e,
        @Nullable Object model,
        @NonNull Target<T> target,
        boolean isFirst) {
      if (!isTerminalFailure()) {
        return true;
      }
      Throwable error = e != null ? e : new RuntimeException("Unknown error");
      boolean inScope = isInDispatchScope();
      synchronized (this) {
        if (state == STATE_PENDING && pendingOutcome == OUTCOME_NONE) {
          pendingOutcome = OUTCOME_FAILURE;
          pendingFailure = error;
        } else if (state == STATE_CANCELLED_PENDING && !cleared) {
          pendingOutcome = OUTCOME_CANCELLED_CLEAR;
        } else {
          return true;
        }
      }
      if (!inScope) {
        postDrainToUiThread();
      }
      return true;
    }

    @Override
    public boolean onResourceReady(
        @NonNull T resource,
        @NonNull Object model,
        @NonNull Target<T> target,
        @NonNull DataSource dataSource,
        boolean isFirst) {
      if (!isTerminalSuccess()) {
        return true;
      }
      boolean inScope = isInDispatchScope();
      synchronized (this) {
        if (state == STATE_PENDING && pendingOutcome == OUTCOME_NONE) {
          pendingOutcome = OUTCOME_SUCCESS;
          result = resource;
        } else if (state == STATE_CANCELLED_PENDING && !cleared) {
          pendingOutcome = OUTCOME_CANCELLED_CLEAR;
        } else {
          return true;
        }
      }
      if (!inScope) {
        postDrainToUiThread();
      }
      return true;
    }

    @Override
    public boolean cancel(boolean mayInterruptIfRunning) {
      boolean cancelled = super.cancel(mayInterruptIfRunning);
      if (!cancelled) {
        return false;
      }

      boolean inScope = isInDispatchScope();
      boolean shouldClear = false;
      synchronized (this) {
        if (state == STATE_PENDING) {
          if (mayInterruptIfRunning || pendingOutcome != OUTCOME_NONE) {
            state = STATE_DONE;
            pendingOutcome = OUTCOME_NONE;
            result = null;
            pendingFailure = null;
            if (inScope) {
              if (!cleared) {
                clearRequested = true;
              }
            } else if (!cleared) {
              cleared = true;
              shouldClear = true;
            }
          } else {
            state = STATE_CANCELLED_PENDING;
          }
        } else if (state == STATE_LOADED) {
          state = STATE_DONE;
          result = null;
          if (!cleared) {
            cleared = true;
            shouldClear = true;
          }
        }
      }

      if (shouldClear) {
        clearTargetIfNeeded();
      }
      return true;
    }

    @Override
    void drainPending() {
      boolean shouldClear = false;
      boolean dispatchExecutor = false;
      boolean failFuture = false;
      Throwable localFailure = null;

      synchronized (this) {
        if (clearRequested && !cleared) {
          clearRequested = false;
          cleared = true;
          shouldClear = true;
        } else if (state == STATE_CANCELLED_PENDING && pendingOutcome == OUTCOME_CANCELLED_CLEAR) {
          state = STATE_DONE;
          pendingOutcome = OUTCOME_NONE;
          result = null;
          pendingFailure = null;
          if (!cleared) {
            cleared = true;
            shouldClear = true;
          }
        } else if (state == STATE_PENDING && pendingOutcome != OUTCOME_NONE) {
          int outcome = pendingOutcome;
          pendingOutcome = OUTCOME_NONE;
          if (outcome == OUTCOME_SUCCESS) {
            if (isCancelled()) {
              state = STATE_DONE;
              result = null;
              if (!cleared) {
                cleared = true;
                shouldClear = true;
              }
            } else {
              state = STATE_LOADED;
              dispatchExecutor = true;
            }
          } else if (outcome == OUTCOME_FAILURE) {
            state = STATE_DONE;
            localFailure = pendingFailure;
            pendingFailure = null;
            failFuture = true;
            if (!cleared) {
              cleared = true;
              shouldClear = true;
            }
          }
        }
      }

      if (shouldClear) {
        Throwable clearFailure = clearTargetIfNeeded();
        if (failFuture) {
          setException(localFailure != null ? localFailure : clearFailure);
        }
        return;
      }

      if (failFuture) {
        setException(localFailure != null ? localFailure : new RuntimeException("Unknown error"));
        return;
      }

      if (dispatchExecutor) {
        try {
          executor.execute(this);
        } catch (Throwable t) {
          boolean clearOnReject = false;
          synchronized (this) {
            if (state == STATE_LOADED) {
              state = STATE_DONE;
              result = null;
              if (!cleared) {
                cleared = true;
                clearOnReject = true;
              }
            }
          }
          if (clearOnReject) {
            clearTargetIfNeeded();
          }
          setException(t);
        }
      }
    }

    @Override
    public void run() {
      T localResult;
      synchronized (this) {
        if (state != STATE_LOADED) {
          return;
        }
        state = STATE_EXECUTING;
        localResult = result;
        result = null;
      }

      Throwable failure = null;
      try {
        action.act(localResult);
      } catch (Throwable t) {
        failure = t;
      } finally {
        localResult = null;
      }

      boolean shouldClear = false;
      synchronized (this) {
        state = STATE_DONE;
        if (!cleared) {
          cleared = true;
          shouldClear = true;
        }
      }
      if (shouldClear) {
        Throwable clearFailure = clearTargetIfNeeded();
        if (failure == null) {
          failure = clearFailure;
        }
      }

      if (failure != null) {
        setException(failure);
      } else {
        set(null);
      }
    }
  }

  private GlideFutures() {}
}
