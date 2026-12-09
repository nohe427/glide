package com.bumptech.glide;

import static com.google.common.truth.Truth.assertThat;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Looper;
import android.widget.ImageView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.core.app.ApplicationProvider;
import com.bumptech.glide.instrumentation.R;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.EncodeStrategy;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.ResourceEncoder;
import com.bumptech.glide.load.engine.GlideException;
import com.bumptech.glide.load.engine.Resource;
import com.bumptech.glide.load.engine.executor.GlideExecutor;
import com.bumptech.glide.load.engine.executor.GlideExecutor.UncaughtThrowableStrategy;
import com.bumptech.glide.load.resource.bitmap.BitmapDrawableEncoder;
import com.bumptech.glide.request.ErrorRequestCoordinator;
import com.bumptech.glide.request.FutureTarget;
import com.bumptech.glide.request.Request;
import com.bumptech.glide.request.RequestListener;
import com.bumptech.glide.request.target.Target;
import com.bumptech.glide.test.GlideApp;
import com.bumptech.glide.test.TrackedGlideExecutors;
import com.bumptech.glide.testutil.ConcurrencyHelper;
import com.bumptech.glide.testutil.WaitModelLoader;
import com.bumptech.glide.testutil.WaitModelLoader.WaitModel;
import java.io.File;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.GraphicsMode.Mode;

/**
 * Local Robolectric regression tests covering the synchronization fixes for {@code RequestTest} and
 * {@code ErrorHandlingTest}.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
@GraphicsMode(Mode.NATIVE)
public final class RequestAndErrorHandlingRobolectricTest {

  private Context context;

  @Before
  public void setUp() {
    context = ApplicationProvider.getApplicationContext();
  }

  @After
  public void tearDown() {
    Shadows.shadowOf(Looper.getMainLooper()).idle();
    Glide.tearDown();
  }

  @Test
  public void
      onStop_withWaitModelSingleRequestInProgress_clearsRunningRequestAndKeepsViewNull() {
    Glide.init(
        context, new GlideBuilder().setSourceExecutor(GlideExecutor.newUnlimitedSourceExecutor()));

    ImageView imageView = new ImageView(context);
    imageView.measure(100, 100);
    imageView.layout(0, 0, 100, 100);

    WaitModel<Integer> model = WaitModelLoader.waitOn(R.raw.canonical);
    CountingRequestListener listener = new CountingRequestListener();
    try {
      Target<Drawable> target =
          GlideApp.with(context).load(model).listener(listener).into(imageView);
      Request request = target.getRequest();
      assertThat(request).isNotNull();
      assertThat(request.isRunning()).isTrue();

      Shadows.shadowOf(Looper.getMainLooper()).idle();
      assertThat(listener.readyCount.get()).isEqualTo(0);
      assertThat(imageView.getDrawable()).isNull();

      GlideApp.with(context).onStop();
      Shadows.shadowOf(Looper.getMainLooper()).idle();

      assertThat(request.isRunning()).isFalse();
      assertThat(request.isCleared()).isTrue();
      assertThat(imageView.getDrawable()).isNull();
      assertThat(listener.readyCount.get()).isEqualTo(0);
      assertThat(listener.failedCount.get()).isEqualTo(0);
    } finally {
      model.countDown();
    }

    Shadows.shadowOf(Looper.getMainLooper()).idle();
    assertThat(imageView.getDrawable()).isNull();
    assertThat(listener.readyCount.get()).isEqualTo(0);
    assertThat(listener.failedCount.get()).isEqualTo(0);
  }

  @Test
  public void load_whenLoadSucceeds_butEncoderFails_awaitsErrorWithoutCallingOnLoadFailed()
      throws Exception {
    WaitForErrorStrategy strategy = new WaitForErrorStrategy();
    Glide.init(
        context,
        new GlideBuilder()
            .setAnimationExecutor(
                GlideExecutor.newAnimationExecutor(/* threadCount= */ 1, strategy))
            .setSourceExecutor(GlideExecutor.newSourceExecutor(strategy))
            .setDiskCacheExecutor(GlideExecutor.newDiskCacheExecutor(strategy)));
    Glide.get(context)
        .getRegistry()
        .prepend(Bitmap.class, new FailEncoder())
        .prepend(
            BitmapDrawable.class,
            new BitmapDrawableEncoder(Glide.get(context).getBitmapPool(), new FailEncoder()));

    CountingRequestListener listener = new CountingRequestListener();
    ConcurrencyHelper concurrency = new ConcurrencyHelper();
    FutureTarget<Drawable> future =
        Glide.with(context).load(R.raw.canonical).listener(listener).submit();

    ExecutorService executor = Executors.newSingleThreadExecutor();
    try {
      Drawable result = executor.submit(() -> concurrency.get(future)).get(10, TimeUnit.SECONDS);
      assertThat(result).isNotNull();
    } finally {
      executor.shutdownNow();
    }

    ConcurrencyHelper.waitOnLatch(strategy.latch);
    assertThat(strategy.error).isSameInstanceAs(FailEncoder.TO_THROW);
    assertThat(listener.readyCount.get()).isEqualTo(1);
    assertThat(listener.failedCount.get()).isEqualTo(0);
  }

  @Test
  public void clear_withError_afterPrimaryFails_clearsErrorRequestAndNeverDeliversResource()
      throws Exception {
    TrackedGlideExecutors trackedExecutors = new TrackedGlideExecutors();
    Glide.init(context, trackedExecutors.applyTo(new GlideBuilder()));

    ImageView imageView = newMeasuredImageView();
    WaitModel<Integer> errorModel = WaitModelLoader.waitOn(R.raw.canonical);
    CountingRequestListener listener = new CountingRequestListener();
    Request request;
    try {
      Target<Drawable> target =
          GlideApp.with(context)
              .load((Object) null)
              .error(GlideApp.with(context).load(errorModel).listener(listener))
              .into(imageView);
      request = target.getRequest();
      assertThat(request).isInstanceOf(ErrorRequestCoordinator.class);
      assertThat(request.isRunning()).isTrue();
      assertThat(request.isCleared()).isFalse();

      Shadows.shadowOf(Looper.getMainLooper()).idle();
      assertThat(listener.readyCount.get()).isEqualTo(0);
      assertThat(listener.failedCount.get()).isEqualTo(0);
      assertThat(imageView.getDrawable()).isNull();

      GlideApp.with(context).clear(target);
      Shadows.shadowOf(Looper.getMainLooper()).idle();

      assertThat(target.getRequest()).isNull();
      assertThat(request.isRunning()).isFalse();
      assertThat(request.isCleared()).isTrue();
      assertThat(imageView.getDrawable()).isNull();
    } finally {
      errorModel.countDown();
    }

    awaitIdleAndAssertErrorNotDelivered(trackedExecutors, request, listener);
    assertThat(imageView.getDrawable()).isNull();
  }

  @Test
  public void
      clear_withError_afterPrimaryFails_withFutureTarget_clearsErrorRequestAndNeverDelivers()
          throws Exception {
    TrackedGlideExecutors trackedExecutors = new TrackedGlideExecutors();
    Glide.init(context, trackedExecutors.applyTo(new GlideBuilder()));

    WaitModel<Integer> errorModel = WaitModelLoader.waitOn(R.raw.canonical);
    CountingRequestListener listener = new CountingRequestListener();
    Request request;
    try {
      FutureTarget<Drawable> target =
          Glide.with(context)
              .load((Object) null)
              .error(Glide.with(context).load(errorModel).listener(listener))
              .submit();
      request = target.getRequest();
      assertThat(request).isInstanceOf(ErrorRequestCoordinator.class);
      assertThat(request.isRunning()).isTrue();
      assertThat(request.isCleared()).isFalse();

      Glide.with(context).clear(target);
      assertThat(target.getRequest()).isNull();
      assertThat(request.isCleared()).isTrue();
      assertThat(request.isRunning()).isFalse();
    } finally {
      errorModel.countDown();
    }

    awaitIdleAndAssertErrorNotDelivered(trackedExecutors, request, listener);
    Glide.tearDown();
    Shadows.shadowOf(Looper.getMainLooper()).idle();
  }

  @Test
  public void onStop_thenClear_withError_afterPrimaryFails_clearsPausedErrorRequest()
      throws Exception {
    TrackedGlideExecutors trackedExecutors = new TrackedGlideExecutors();
    Glide.init(context, trackedExecutors.applyTo(new GlideBuilder()));

    ImageView imageView = newMeasuredImageView();
    WaitModel<Integer> errorModel = WaitModelLoader.waitOn(R.raw.canonical);
    CountingRequestListener listener = new CountingRequestListener();
    Request request;
    try {
      Target<Drawable> target =
          GlideApp.with(context)
              .load((Object) null)
              .error(GlideApp.with(context).load(errorModel).listener(listener))
              .into(imageView);
      request = target.getRequest();
      assertThat(request).isInstanceOf(ErrorRequestCoordinator.class);
      assertThat(request.isRunning()).isTrue();

      GlideApp.with(context).onStop();
      Shadows.shadowOf(Looper.getMainLooper()).idle();
      assertThat(request.isRunning()).isFalse();
      assertThat(request.isCleared()).isFalse();
      assertThat(imageView.getDrawable()).isNull();

      GlideApp.with(context).clear(target);
      Shadows.shadowOf(Looper.getMainLooper()).idle();
      assertThat(target.getRequest()).isNull();
      assertThat(request.isCleared()).isTrue();
      assertThat(request.isRunning()).isFalse();
    } finally {
      errorModel.countDown();
    }

    awaitIdleAndAssertErrorNotDelivered(trackedExecutors, request, listener);
    assertThat(imageView.getDrawable()).isNull();
  }

  private static void awaitIdleAndAssertErrorNotDelivered(
      TrackedGlideExecutors trackedExecutors, Request request, CountingRequestListener listener)
      throws Exception {
    trackedExecutors.awaitIdle(10, TimeUnit.SECONDS);
    Shadows.shadowOf(Looper.getMainLooper()).idle();

    assertThat(request.isComplete()).isFalse();
    assertThat(request.isAnyResourceSet()).isFalse();
    assertThat(listener.readyCount.get()).isEqualTo(0);
    assertThat(listener.failedCount.get()).isEqualTo(0);
  }

  private ImageView newMeasuredImageView() {
    ImageView imageView = new ImageView(context);
    imageView.measure(100, 100);
    imageView.layout(0, 0, 100, 100);
    return imageView;
  }

  private static final class CountingRequestListener implements RequestListener<Drawable> {
    final AtomicInteger readyCount = new AtomicInteger();
    final AtomicInteger failedCount = new AtomicInteger();

    @Override
    public boolean onLoadFailed(
        @Nullable GlideException e,
        @Nullable Object model,
        @NonNull Target<Drawable> target,
        boolean isFirstResource) {
      failedCount.incrementAndGet();
      return false;
    }

    @Override
    public boolean onResourceReady(
        @NonNull Drawable resource,
        @NonNull Object model,
        @NonNull Target<Drawable> target,
        @NonNull DataSource dataSource,
        boolean isFirstResource) {
      readyCount.incrementAndGet();
      return false;
    }
  }

  private static final class WaitForErrorStrategy implements UncaughtThrowableStrategy {
    final CountDownLatch latch = new CountDownLatch(1);
    @Nullable Throwable error = null;

    @Override
    public void handle(Throwable t) {
      if (error != null) {
        throw new IllegalArgumentException("Received second error", t);
      }
      error = t;
      latch.countDown();
    }
  }

  private static final class FailEncoder implements ResourceEncoder<Bitmap> {
    static final RuntimeException TO_THROW = new RuntimeException();

    @NonNull
    @Override
    public EncodeStrategy getEncodeStrategy(@NonNull Options options) {
      return EncodeStrategy.TRANSFORMED;
    }

    @Override
    public boolean encode(
        @NonNull Resource<Bitmap> data, @NonNull File file, @NonNull Options options) {
      throw TO_THROW;
    }
  }
}
