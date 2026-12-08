package com.bumptech.glide.integration.concurrent;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Looper;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.core.app.ApplicationProvider;
import com.bumptech.glide.Glide;
import com.bumptech.glide.GlideBuilder;
import com.bumptech.glide.RequestBuilder;
import com.bumptech.glide.RequestManager;
import com.bumptech.glide.integration.concurrent.GlideFutures.ResourceConsumer;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.ResourceDecoder;
import com.bumptech.glide.load.engine.DiskCacheStrategy;
import com.bumptech.glide.load.engine.GlideException;
import com.bumptech.glide.load.engine.Resource;
import com.bumptech.glide.load.engine.executor.GlideExecutor;
import com.bumptech.glide.load.engine.executor.MockGlideExecutor;
import com.bumptech.glide.request.RequestListener;
import com.bumptech.glide.request.target.CustomTarget;
import com.bumptech.glide.request.target.Target;
import com.bumptech.glide.request.transition.Transition;
import com.bumptech.glide.testutil.MockModelLoader;
import com.bumptech.glide.util.Executors;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.MoreExecutors;
import com.google.common.util.concurrent.SettableFuture;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.function.ThrowingRunnable;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;

@RunWith(RobolectricTestRunner.class)
public final class GlideFuturesTest {

  private Context app;

  @Before
  public void setUp() {
    app = ApplicationProvider.getApplicationContext();

    GlideExecutor executor = MockGlideExecutor.newMainThreadExecutor();
    Glide.init(
        app,
        new GlideBuilder()
            .setAnimationExecutor(executor)
            .setSourceExecutor(executor)
            .setDiskCacheExecutor(executor));
  }

  @After
  public void tearDown() {
    Glide.tearDown();
  }

  @Test
  public void baseLoad() throws Exception {
    ColorDrawable expected = new ColorDrawable(Color.RED);
    ListenableFuture<Drawable> future = GlideFutures.submit(Glide.with(app).load(expected));
    assertThat(((ColorDrawable) Futures.getDone(future)).getColor()).isEqualTo(expected.getColor());
  }

  @Test
  public void errorLoad() {
    // Load some unsupported model.
    final ListenableFuture<Bitmap> future =
        GlideFutures.submit(Glide.with(app).asBitmap().load(app));
    // Make sure that it throws.
    assertThrows(
        ExecutionException.class,
        new ThrowingRunnable() {
          @Override
          public void run() throws Throwable {
            Futures.getDone(future);
          }
        });
  }

  @Test
  public void toString_containsModel() throws Exception {
    Foo model = new Foo();
    SettableFuture<Bar> bar = setupMockLoader(model);
    ListenableFuture<Baz> future = submitLoad(model);
    assertThat(future.toString()).contains("Foo");
    future.cancel(true);
    assertThat(bar.isCancelled()).isTrue();
  }

  @Test
  public void cancel_falseDoesNotPropagateInterrupt() throws Exception {
    Foo model = new Foo();
    SettableFuture<Bar> bar = setupMockLoader(model);
    ListenableFuture<Baz> future = submitLoad(model);
    future.cancel(false);
    assertThat(bar.isCancelled()).isFalse();
  }

  @Test
  public void submitAndExecute_withDirectExecutors_succeedsAndReleasesResource()
      throws Exception {
    Executor[] directExecutors =
        new Executor[] {
          MoreExecutors.directExecutor(),
          Executors.directExecutor(),
          new Executor() {
            @Override
            public void execute(@NonNull Runnable command) {
              command.run();
            }
          }
        };

    for (Executor executor : directExecutors) {
      Foo model = new Foo();
      final Baz expected = new Baz();
      final AtomicInteger recycledCount = new AtomicInteger();
      setupMockSuccessLoader(model, expected, recycledCount);

      final AtomicReference<Baz> acted = new AtomicReference<>();
      ListenableFuture<Void> future =
          GlideFutures.submitAndExecute(
              Glide.with(app),
              Glide.with(app)
                  .as(Baz.class)
                  .load(model)
                  .skipMemoryCache(true)
                  .diskCacheStrategy(DiskCacheStrategy.NONE),
              new ResourceConsumer<Baz>() {
                @Override
                public void act(Baz resource) {
                  acted.set(resource);
                }
              },
              executor);

      assertThat(Futures.getDone(future)).isNull();
      assertThat(acted.get()).isSameInstanceAs(expected);
      assertThat(recycledCount.get()).isEqualTo(1);
      Glide.tearDown();
      setUp();
    }
  }

  @Test
  public void submitAndExecute_withDirectExecutor_memoryCacheHit_succeedsAndReleasesActive()
      throws Exception {
    Foo model = new Foo();
    final Baz expected = new Baz();
    final AtomicInteger recycledCount = new AtomicInteger();
    setupMockSuccessLoader(model, expected, recycledCount);
    RequestManager requestManager = Glide.with(app);
    RequestBuilder<Baz> builder =
        requestManager.as(Baz.class).load(model).diskCacheStrategy(DiskCacheStrategy.NONE);

    // Populate memory cache and release active hold via preload.
    assertThat(
            Futures.getDone(
                GlideFutures.preload(requestManager, builder, MoreExecutors.directExecutor())))
        .isNull();
    // submitAndExecute hits memory cache synchronously inside into() and must release its target.
    final AtomicReference<Baz> acted = new AtomicReference<>();
    ListenableFuture<Void> future =
        GlideFutures.submitAndExecute(
            requestManager,
            builder,
            new ResourceConsumer<Baz>() {
              @Override
              public void act(Baz resource) {
                acted.set(resource);
              }
            },
            MoreExecutors.directExecutor());

    assertThat(Futures.getDone(future)).isNull();
    assertThat(acted.get()).isSameInstanceAs(expected);
    Glide.get(app).clearMemory();
    Shadows.shadowOf(Looper.getMainLooper()).idle();
    assertThat(recycledCount.get()).isEqualTo(1);
  }

  @Test
  public void submitAndExecute_whenActionThrowsWithDirectExecutor_stillReleasesResource() {
    Foo model = new Foo();
    final AtomicInteger recycledCount = new AtomicInteger();
    setupMockSuccessLoader(model, new Baz(), recycledCount);

    final ListenableFuture<Void> future =
        GlideFutures.submitAndExecute(
            Glide.with(app),
            Glide.with(app)
                .as(Baz.class)
                .load(model)
                .skipMemoryCache(true)
                .diskCacheStrategy(DiskCacheStrategy.NONE),
            new ResourceConsumer<Baz>() {
              @Override
              public void act(Baz resource) {
                throw new IllegalStateException("action failure");
              }
            },
            MoreExecutors.directExecutor());

    ExecutionException ex =
        assertThrows(
            ExecutionException.class,
            new ThrowingRunnable() {
              @Override
              public void run() throws Throwable {
                Futures.getDone(future);
              }
            });
    assertThat(ex).hasCauseThat().isInstanceOf(IllegalStateException.class);
    assertThat(recycledCount.get()).isEqualTo(1);
  }

  @Test
  public void submitAndExecute_pausedThenResumed_withDirectExecutor_succeedsAndReleases()
      throws Exception {
    Foo model = new Foo();
    final Baz expected = new Baz();
    final AtomicInteger recycledCount = new AtomicInteger();
    setupMockSuccessLoader(model, expected, recycledCount);

    RequestManager requestManager = Glide.with(app);
    RequestBuilder<Baz> builder =
        requestManager.as(Baz.class).load(model).diskCacheStrategy(DiskCacheStrategy.NONE);
    // Populate memory cache and move resource out of active resources via preload.
    Futures.getDone(GlideFutures.preload(requestManager, builder, MoreExecutors.directExecutor()));

    requestManager.pauseRequests();
    final AtomicReference<Baz> acted = new AtomicReference<>();
    ListenableFuture<Void> future =
        GlideFutures.submitAndExecute(
            requestManager,
            builder,
            new ResourceConsumer<Baz>() {
              @Override
              public void act(Baz resource) {
                acted.set(resource);
              }
            },
            MoreExecutors.directExecutor());
    assertThat(future.isDone()).isFalse();

    requestManager.resumeRequests();
    Shadows.shadowOf(Looper.getMainLooper()).idle();

    assertThat(Futures.getDone(future)).isNull();
    assertThat(acted.get()).isSameInstanceAs(expected);
    Glide.get(app).clearMemory();
    Shadows.shadowOf(Looper.getMainLooper()).idle();
    assertThat(recycledCount.get()).isEqualTo(1);
  }

  @Test
  public void preload_withDirectExecutor_succeedsAndReleasesResource() throws Exception {
    Foo model = new Foo();
    final AtomicInteger recycledCount = new AtomicInteger();
    setupMockSuccessLoader(model, new Baz(), recycledCount);

    RequestManager requestManager = Glide.with(app);
    RequestBuilder<Baz> builder =
        requestManager
            .as(Baz.class)
            .load(model)
            .skipMemoryCache(true)
            .diskCacheStrategy(DiskCacheStrategy.NONE);

    ListenableFuture<Void> future =
        GlideFutures.preload(requestManager, builder, MoreExecutors.directExecutor());
    assertThat(Futures.getDone(future)).isNull();
    assertThat(recycledCount.get()).isEqualTo(1);
  }

  @Test
  public void preload_withDirectExecutor_memoryCacheHit_succeedsAndReleasesActive()
      throws Exception {
    Foo cachedModel = new Foo();
    final AtomicInteger cachedRecycledCount = new AtomicInteger();
    setupMockSuccessLoader(cachedModel, new Baz(), cachedRecycledCount);

    RequestManager requestManager = Glide.with(app);
    RequestBuilder<Baz> cachedBuilder =
        requestManager.as(Baz.class).load(cachedModel).diskCacheStrategy(DiskCacheStrategy.NONE);

    Futures.getDone(
        GlideFutures.preload(requestManager, cachedBuilder, Executors.directExecutor()));
    // Second preload hits MEMORY_CACHE synchronously inside into().
    Futures.getDone(
        GlideFutures.preload(requestManager, cachedBuilder, MoreExecutors.directExecutor()));
    Glide.get(app).clearMemory();
    Shadows.shadowOf(Looper.getMainLooper()).idle();
    assertThat(cachedRecycledCount.get()).isEqualTo(1);
  }

  @Test
  public void preload_doesNotDispatchToExecutor() throws Exception {
    Foo model = new Foo();
    final AtomicInteger recycledCount = new AtomicInteger();
    setupMockSuccessLoader(model, new Baz(), recycledCount);

    final AtomicInteger executorDispatches = new AtomicInteger();
    Executor countingExecutor =
        new Executor() {
          @Override
          public void execute(@NonNull Runnable command) {
            executorDispatches.incrementAndGet();
            command.run();
          }
        };

    ListenableFuture<Void> future =
        GlideFutures.preload(
            Glide.with(app),
            Glide.with(app)
                .as(Baz.class)
                .load(model)
                .skipMemoryCache(true)
                .diskCacheStrategy(DiskCacheStrategy.NONE),
            countingExecutor);

    assertThat(Futures.getDone(future)).isNull();
    assertThat(executorDispatches.get()).isEqualTo(0);
    assertThat(recycledCount.get()).isEqualTo(1);
  }

  @Test
  public void preload_cancelFalse_immediatelyClearsInFlightLoad() {
    Foo model = new Foo();
    SettableFuture<Bar> bar = setupMockLoader(model);

    ListenableFuture<Void> future =
        GlideFutures.preload(
            Glide.with(app),
            Glide.with(app)
                .as(Baz.class)
                .load(model)
                .skipMemoryCache(true)
                .diskCacheStrategy(DiskCacheStrategy.NONE),
            MoreExecutors.directExecutor());

    assertThat(future.cancel(false)).isTrue();
    assertThat(future.isCancelled()).isTrue();
    assertThat(bar.isCancelled()).isTrue();
  }

  @Test
  public void preload_cancelFalseAfterPausedMemoryCacheLoad_immediatelyClearsResource()
      throws Exception {
    Foo model = new Foo();
    final AtomicInteger recycledCount = new AtomicInteger();
    setupMockSuccessLoader(model, new Baz(), recycledCount);

    RequestManager requestManager = Glide.with(app);
    RequestBuilder<Baz> builder =
        requestManager.as(Baz.class).load(model).diskCacheStrategy(DiskCacheStrategy.NONE);

    // Populate memory cache first so resumeRequests() hits MEMORY_CACHE synchronously outside
    // into()/callbackExecutor.
    Futures.getDone(GlideFutures.preload(requestManager, builder, MoreExecutors.directExecutor()));

    requestManager.pauseRequests();
    ListenableFuture<Void> future =
        GlideFutures.preload(requestManager, builder, MoreExecutors.directExecutor());
    requestManager.resumeRequests();

    assertThat(future.isDone()).isFalse();
    assertThat(future.cancel(false)).isTrue();
    Glide.get(app).clearMemory();
    Shadows.shadowOf(Looper.getMainLooper()).idle();
    assertThat(recycledCount.get()).isEqualTo(1);
  }

  @Test
  public void submitAndExecute_cancelBetweenLoadAndExecutor_clearsResourceImmediately() {
    Foo model = new Foo();
    final AtomicInteger recycledCount = new AtomicInteger();
    setupMockSuccessLoader(model, new Baz(), recycledCount);

    final List<Runnable> queued = new ArrayList<>();
    Executor queuingExecutor =
        new Executor() {
          @Override
          public void execute(@NonNull Runnable command) {
            queued.add(command);
          }
        };
    final AtomicBoolean actionRan = new AtomicBoolean();

    ListenableFuture<Void> future =
        GlideFutures.submitAndExecute(
            Glide.with(app),
            Glide.with(app)
                .as(Baz.class)
                .load(model)
                .skipMemoryCache(true)
                .diskCacheStrategy(DiskCacheStrategy.NONE),
            new ResourceConsumer<Baz>() {
              @Override
              public void act(Baz resource) {
                actionRan.set(true);
              }
            },
            queuingExecutor);

    assertThat(queued).hasSize(1);
    assertThat(recycledCount.get()).isEqualTo(0);

    assertThat(future.cancel(false)).isTrue();
    assertThat(recycledCount.get()).isEqualTo(1);

    for (Runnable r : queued) {
      r.run();
    }
    assertThat(actionRan.get()).isFalse();
    assertThat(recycledCount.get()).isEqualTo(1);
  }

  @Test
  public void submitAndExecute_cancelWhileActionExecuting_waitsForActionBeforeClearing()
      throws Exception {
    Foo model = new Foo();
    final AtomicInteger recycledCount = new AtomicInteger();
    setupMockSuccessLoader(model, new Baz(), recycledCount);

    final CountDownLatch actionStarted = new CountDownLatch(1);
    final CountDownLatch allowActionFinish = new CountDownLatch(1);
    final AtomicInteger recycledDuringAction = new AtomicInteger(-1);
    ExecutorService bgExecutor = java.util.concurrent.Executors.newSingleThreadExecutor();
    try {
      ListenableFuture<Void> future =
          GlideFutures.submitAndExecute(
              Glide.with(app),
              Glide.with(app)
                  .as(Baz.class)
                  .load(model)
                  .skipMemoryCache(true)
                  .diskCacheStrategy(DiskCacheStrategy.NONE),
              new ResourceConsumer<Baz>() {
                @Override
                public void act(Baz resource) {
                  actionStarted.countDown();
                  try {
                    allowActionFinish.await(5, TimeUnit.SECONDS);
                  } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                  }
                  recycledDuringAction.set(recycledCount.get());
                }
              },
              bgExecutor);

      assertThat(actionStarted.await(5, TimeUnit.SECONDS)).isTrue();
      assertThat(future.cancel(true)).isTrue();
      assertThat(recycledCount.get()).isEqualTo(0);

      allowActionFinish.countDown();
      bgExecutor.shutdown();
      assertThat(bgExecutor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();

      assertThat(recycledDuringAction.get()).isEqualTo(0);
      assertThat(recycledCount.get()).isEqualTo(1);
    } finally {
      bgExecutor.shutdownNow();
    }
  }

  @Test
  public void submit_doesNotMutateRequestBuilder_andAllowsReuseWithIntoTarget() throws Exception {
    ColorDrawable expected = new ColorDrawable(Color.BLUE);
    final AtomicInteger listenerCalls = new AtomicInteger();
    RequestManager requestManager = Glide.with(app);
    RequestBuilder<Drawable> builder =
        requestManager
            .load(expected)
            .addListener(
                new RequestListener<Drawable>() {
                  @Override
                  public boolean onLoadFailed(
                      @Nullable GlideException e,
                      @Nullable Object model,
                      @NonNull Target<Drawable> target,
                      boolean isFirstResource) {
                    return false;
                  }

                  @Override
                  public boolean onResourceReady(
                      @NonNull Drawable resource,
                      @NonNull Object model,
                      @NonNull Target<Drawable> target,
                      @NonNull DataSource dataSource,
                      boolean isFirstResource) {
                    listenerCalls.incrementAndGet();
                    return false;
                  }
                });

    assertThat(Futures.getDone(GlideFutures.submit(builder))).isNotNull();
    assertThat(Futures.getDone(GlideFutures.submit(builder))).isNotNull();
    assertThat(
            Futures.getDone(
                GlideFutures.preload(requestManager, builder, MoreExecutors.directExecutor())))
        .isNull();
    assertThat(
            Futures.getDone(
                GlideFutures.submitAndExecute(
                    requestManager,
                    builder,
                    new ResourceConsumer<Drawable>() {
                      @Override
                      public void act(Drawable resource) {
                        // Do nothing.
                      }
                    },
                    MoreExecutors.directExecutor())))
        .isNull();

    // Locked RequestBuilder must also work without throwing IllegalStateException.
    builder.lock();
    assertThat(Futures.getDone(GlideFutures.submit(builder))).isNotNull();

    final AtomicInteger targetReadyCalls = new AtomicInteger();
    builder.into(
        new CustomTarget<Drawable>() {
          @Override
          public void onResourceReady(
              @NonNull Drawable resource, @Nullable Transition<? super Drawable> transition) {
            targetReadyCalls.incrementAndGet();
          }

          @Override
          public void onLoadCleared(@Nullable Drawable placeholder) {}
        });

    assertThat(targetReadyCalls.get()).isEqualTo(1);
    assertThat(listenerCalls.get()).isEqualTo(6);
  }

  @Test
  public void submit_withThumbnail_resolvesWithFullResourceNotThumbnail() throws Exception {
    Foo fullModel = new Foo();
    AltFoo thumbModel = new AltFoo();
    final Baz fullBaz = new Baz();
    final Baz thumbBaz = new Baz();

    SettableFuture<Bar> fullBar = SettableFuture.create();
    MockModelLoader.mockAsync(fullModel, Bar.class, fullBar);
    MockModelLoader.mock(thumbModel, new Bar());

    Glide.get(app)
        .getRegistry()
        .prepend(
            Bar.class,
            Baz.class,
            new ResourceDecoder<Bar, Baz>() {
              private int call;

              @Override
              public boolean handles(Bar source, Options options) {
                return true;
              }

              @Override
              public Resource<Baz> decode(Bar source, int width, int height, Options options) {
                final Baz result = call++ == 0 ? thumbBaz : fullBaz;
                return new SimpleBazResource(result, new AtomicInteger());
              }
            });

    RequestManager requestManager = Glide.with(app);
    RequestBuilder<Baz> thumbBuilder =
        requestManager
            .as(Baz.class)
            .load(thumbModel)
            .skipMemoryCache(true)
            .diskCacheStrategy(DiskCacheStrategy.NONE);
    RequestBuilder<Baz> fullBuilder =
        requestManager
            .as(Baz.class)
            .load(fullModel)
            .thumbnail(thumbBuilder)
            .skipMemoryCache(true)
            .diskCacheStrategy(DiskCacheStrategy.NONE);

    ListenableFuture<Baz> future = GlideFutures.submit(fullBuilder);
    assertThat(future.isDone()).isFalse();

    fullBar.set(new Bar());
    assertThat(Futures.getDone(future)).isSameInstanceAs(fullBaz);
  }

  @Test
  public void submit_withErrorFallback_resolvesWithFallbackWhenPrimaryFails() throws Exception {
    Foo primaryModel = new Foo();
    AltFoo fallbackModel = new AltFoo();
    final Baz fallbackBaz = new Baz();

    SettableFuture<Bar> primaryBar = SettableFuture.create();
    MockModelLoader.mockAsync(primaryModel, Bar.class, primaryBar);
    MockModelLoader.mock(fallbackModel, new Bar());

    Glide.get(app)
        .getRegistry()
        .prepend(
            Bar.class,
            Baz.class,
            new ResourceDecoder<Bar, Baz>() {
              @Override
              public boolean handles(Bar source, Options options) {
                return true;
              }

              @Override
              public Resource<Baz> decode(Bar source, int width, int height, Options options) {
                return new SimpleBazResource(fallbackBaz, new AtomicInteger());
              }
            });

    RequestManager requestManager = Glide.with(app);
    RequestBuilder<Baz> fallbackBuilder =
        requestManager
            .as(Baz.class)
            .load(fallbackModel)
            .skipMemoryCache(true)
            .diskCacheStrategy(DiskCacheStrategy.NONE);
    RequestBuilder<Baz> primaryBuilder =
        requestManager
            .as(Baz.class)
            .load(primaryModel)
            .error(fallbackBuilder)
            .skipMemoryCache(true)
            .diskCacheStrategy(DiskCacheStrategy.NONE);

    ListenableFuture<Baz> future = GlideFutures.submit(primaryBuilder);
    primaryBar.setException(new IOException("primary failed"));
    assertThat(Futures.getDone(future)).isSameInstanceAs(fallbackBaz);
  }

  @Test
  public void submitAndExecute_missingLoad_failsFutureWithIllegalArgumentException() {
    final ListenableFuture<Void> future =
        GlideFutures.submitAndExecute(
            Glide.with(app),
            Glide.with(app).as(Baz.class),
            new ResourceConsumer<Baz>() {
              @Override
              public void act(Baz resource) {}
            },
            MoreExecutors.directExecutor());

    ExecutionException ex =
        assertThrows(
            ExecutionException.class,
            new ThrowingRunnable() {
              @Override
              public void run() throws Throwable {
                Futures.getDone(future);
              }
            });
    assertThat(ex).hasCauseThat().isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  public void submitAndExecute_cancelFalseWhilePending_doesNotRunActionAndClearsOnCompletion() {
    Foo model = new Foo();
    SettableFuture<Bar> bar = SettableFuture.create();
    MockModelLoader.mockAsync(model, Bar.class, bar);
    final AtomicInteger recycledCount = new AtomicInteger();
    Glide.get(app)
        .getRegistry()
        .prepend(
            Bar.class,
            Baz.class,
            new ResourceDecoder<Bar, Baz>() {
              @Override
              public boolean handles(Bar source, Options options) {
                return true;
              }

              @Override
              public Resource<Baz> decode(Bar source, int width, int height, Options options) {
                return new SimpleBazResource(new Baz(), recycledCount);
              }
            });

    final AtomicBoolean actionRan = new AtomicBoolean();
    final ListenableFuture<Void> future =
        GlideFutures.submitAndExecute(
            Glide.with(app),
            Glide.with(app)
                .as(Baz.class)
                .load(model)
                .skipMemoryCache(true)
                .diskCacheStrategy(DiskCacheStrategy.NONE),
            new ResourceConsumer<Baz>() {
              @Override
              public void act(Baz resource) {
                actionRan.set(true);
              }
            },
            MoreExecutors.directExecutor());

    assertThat(future.cancel(false)).isTrue();
    assertThat(bar.isCancelled()).isFalse();

    bar.set(new Bar());
    assertThat(actionRan.get()).isFalse();
    assertThat(recycledCount.get()).isEqualTo(1);
    assertThrows(
        CancellationException.class,
        new ThrowingRunnable() {
          @Override
          public void run() throws Throwable {
            Futures.getDone(future);
          }
        });
  }

  @Test
  public void submitAndExecute_asyncCompletionWithDirectExecutor_succeedsAndReleasesResource()
      throws Exception {
    Foo model = new Foo();
    SettableFuture<Bar> bar = SettableFuture.create();
    MockModelLoader.mockAsync(model, Bar.class, bar);
    final Baz expected = new Baz();
    final AtomicInteger recycledCount = new AtomicInteger();
    Glide.get(app)
        .getRegistry()
        .prepend(
            Bar.class,
            Baz.class,
            new ResourceDecoder<Bar, Baz>() {
              @Override
              public boolean handles(Bar source, Options options) {
                return true;
              }

              @Override
              public Resource<Baz> decode(Bar source, int width, int height, Options options) {
                return new SimpleBazResource(expected, recycledCount);
              }
            });

    final AtomicReference<Baz> acted = new AtomicReference<>();
    ListenableFuture<Void> future =
        GlideFutures.submitAndExecute(
            Glide.with(app),
            Glide.with(app)
                .as(Baz.class)
                .load(model)
                .skipMemoryCache(true)
                .diskCacheStrategy(DiskCacheStrategy.NONE),
            new ResourceConsumer<Baz>() {
              @Override
              public void act(Baz resource) {
                acted.set(resource);
              }
            },
            MoreExecutors.directExecutor());

    assertThat(future.isDone()).isFalse();
    // Completing asynchronously triggers EngineJob -> SingleRequest.onResourceReady while
    // isCallingCallbacks is true; before the #239 fix this threw IllegalStateException and leaked.
    bar.set(new Bar());

    assertThat(Futures.getDone(future)).isNull();
    assertThat(acted.get()).isSameInstanceAs(expected);
    assertThat(recycledCount.get()).isEqualTo(1);
  }

  @Test
  public void preload_asyncCompletionWithDirectExecutor_succeedsAndReleasesResource()
      throws Exception {
    Foo model = new Foo();
    SettableFuture<Bar> bar = SettableFuture.create();
    MockModelLoader.mockAsync(model, Bar.class, bar);
    final AtomicInteger recycledCount = new AtomicInteger();
    Glide.get(app)
        .getRegistry()
        .prepend(
            Bar.class,
            Baz.class,
            new ResourceDecoder<Bar, Baz>() {
              @Override
              public boolean handles(Bar source, Options options) {
                return true;
              }

              @Override
              public Resource<Baz> decode(Bar source, int width, int height, Options options) {
                return new SimpleBazResource(new Baz(), recycledCount);
              }
            });

    ListenableFuture<Void> future =
        GlideFutures.preload(
            Glide.with(app),
            Glide.with(app)
                .as(Baz.class)
                .load(model)
                .skipMemoryCache(true)
                .diskCacheStrategy(DiskCacheStrategy.NONE),
            MoreExecutors.directExecutor());

    assertThat(future.isDone()).isFalse();
    bar.set(new Bar());

    assertThat(Futures.getDone(future)).isNull();
    assertThat(recycledCount.get()).isEqualTo(1);
  }

  @Test
  public void submitAndExecute_backgroundGlideExecutorWithDirectExecutor_succeedsAndReleases()
      throws Exception {
    Glide.tearDown();
    ExecutorService bgService = java.util.concurrent.Executors.newSingleThreadExecutor();
    GlideExecutor bgGlideExecutor = MockGlideExecutor.newTestExecutor(bgService);
    try {
      Glide.init(
          app,
          new GlideBuilder()
              .setAnimationExecutor(bgGlideExecutor)
              .setSourceExecutor(bgGlideExecutor)
              .setDiskCacheExecutor(bgGlideExecutor));

      Foo model = new Foo();
      final Baz expected = new Baz();
      final AtomicInteger recycledCount = new AtomicInteger();
      setupMockSuccessLoader(model, expected, recycledCount);

      final AtomicReference<Baz> acted = new AtomicReference<>();
      ListenableFuture<Void> future =
          GlideFutures.submitAndExecute(
              Glide.with(app),
              Glide.with(app)
                  .as(Baz.class)
                  .load(model)
                  .skipMemoryCache(true)
                  .diskCacheStrategy(DiskCacheStrategy.NONE),
              new ResourceConsumer<Baz>() {
                @Override
                public void act(Baz resource) {
                  acted.set(resource);
                }
              },
              MoreExecutors.directExecutor());

      assertThat(future.get(5, TimeUnit.SECONDS)).isNull();
      // Wait for bgService to finish unwinding EngineJob.notifyCallbacksOfResult() after set(null).
      bgService.submit(() -> {}).get(5, TimeUnit.SECONDS);
      assertThat(acted.get()).isSameInstanceAs(expected);
      assertThat(recycledCount.get()).isEqualTo(1);
    } finally {
      bgService.shutdownNow();
    }
  }

  @Test
  public void submitAndExecute_withThumbnail_runsActionOnceWithFullResourceAndReleasesBoth()
      throws Exception {
    Foo fullModel = new Foo();
    AltFoo thumbModel = new AltFoo();
    final Baz fullBaz = new Baz();
    final Baz thumbBaz = new Baz();
    final AtomicInteger thumbRecycled = new AtomicInteger();
    final AtomicInteger fullRecycled = new AtomicInteger();

    SettableFuture<Bar> fullBar = SettableFuture.create();
    MockModelLoader.mockAsync(fullModel, Bar.class, fullBar);
    MockModelLoader.mock(thumbModel, new Bar());

    Glide.get(app)
        .getRegistry()
        .prepend(
            Bar.class,
            Baz.class,
            new ResourceDecoder<Bar, Baz>() {
              private int call;

              @Override
              public boolean handles(Bar source, Options options) {
                return true;
              }

              @Override
              public Resource<Baz> decode(Bar source, int width, int height, Options options) {
                if (call++ == 0) {
                  return new SimpleBazResource(thumbBaz, thumbRecycled);
                }
                return new SimpleBazResource(fullBaz, fullRecycled);
              }
            });

    RequestManager requestManager = Glide.with(app);
    RequestBuilder<Baz> thumbBuilder =
        requestManager
            .as(Baz.class)
            .load(thumbModel)
            .skipMemoryCache(true)
            .diskCacheStrategy(DiskCacheStrategy.NONE);
    RequestBuilder<Baz> fullBuilder =
        requestManager
            .as(Baz.class)
            .load(fullModel)
            .thumbnail(thumbBuilder)
            .skipMemoryCache(true)
            .diskCacheStrategy(DiskCacheStrategy.NONE);

    final List<Baz> acted = new ArrayList<>();
    ListenableFuture<Void> future =
        GlideFutures.submitAndExecute(
            requestManager,
            fullBuilder,
            new ResourceConsumer<Baz>() {
              @Override
              public void act(Baz resource) {
                acted.add(resource);
              }
            },
            MoreExecutors.directExecutor());

    assertThat(future.isDone()).isFalse();
    assertThat(acted).isEmpty();

    fullBar.set(new Bar());
    assertThat(Futures.getDone(future)).isNull();
    assertThat(acted).containsExactly(fullBaz);
    assertThat(fullRecycled.get()).isEqualTo(1);
    assertThat(thumbRecycled.get()).isEqualTo(1);
  }

  private void setupMockSuccessLoader(
      Foo model, final Baz result, final AtomicInteger recycledCount) {
    Glide.get(app)
        .getRegistry()
        .prepend(
            Bar.class,
            Baz.class,
            new ResourceDecoder<Bar, Baz>() {
              @Override
              public boolean handles(Bar source, Options options) {
                return true;
              }

              @Override
              public Resource<Baz> decode(Bar source, int width, int height, Options options) {
                return new SimpleBazResource(result, recycledCount);
              }
            });
    MockModelLoader.mock(model, new Bar());
  }

  private SettableFuture<Bar> setupMockLoader(Foo model) {
    SettableFuture<Bar> bar = SettableFuture.create();
    Glide.get(app)
        .getRegistry()
        .prepend(
            Bar.class,
            Baz.class,
            new ResourceDecoder<Bar, Baz>() {

              @Override
              public boolean handles(Bar source, Options options) throws IOException {
                return true;
              }

              @Override
              public Resource<Baz> decode(Bar source, int width, int height, Options options)
                  throws IOException {
                throw new IOException();
              }
            });
    MockModelLoader.mockAsync(model, Bar.class, bar);
    return bar;
  }

  private ListenableFuture<Baz> submitLoad(Foo model) {
    return GlideFutures.submit(
        Glide.with(app)
            .as(Baz.class)
            .load(model)
            .skipMemoryCache(true)
            .diskCacheStrategy(DiskCacheStrategy.NONE));
  }

  private static final class SimpleBazResource implements Resource<Baz> {
    private final Baz value;
    private final AtomicInteger recycledCount;

    SimpleBazResource(Baz value, AtomicInteger recycledCount) {
      this.value = value;
      this.recycledCount = recycledCount;
    }

    @NonNull
    @Override
    public Class<Baz> getResourceClass() {
      return Baz.class;
    }

    @NonNull
    @Override
    public Baz get() {
      return value;
    }

    @Override
    public int getSize() {
      return 1;
    }

    @Override
    public void recycle() {
      recycledCount.incrementAndGet();
    }
  }

  private static final class Foo {}

  private static final class AltFoo {}

  private static final class Bar {}

  private static final class Baz {}
}
