package com.bumptech.glide.load.engine;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.bumptech.glide.GlideContext;
import com.bumptech.glide.GlideExperimentsTestUtil;
import com.bumptech.glide.Priority;
import com.bumptech.glide.Registry;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.EncodeStrategy;
import com.bumptech.glide.load.Encoder;
import com.bumptech.glide.load.Key;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.ResourceDecoder;
import com.bumptech.glide.load.ResourceEncoder;
import com.bumptech.glide.load.Transformation;
import com.bumptech.glide.load.data.DataFetcher;
import com.bumptech.glide.load.data.DataRewinder;
import com.bumptech.glide.load.engine.EngineResource.ResourceListener;
import com.bumptech.glide.load.engine.bitmap_recycle.LruArrayPool;
import com.bumptech.glide.load.engine.cache.DiskCache;
import com.bumptech.glide.load.engine.executor.GlideExecutor;
import com.bumptech.glide.load.engine.executor.MockGlideExecutor;
import com.bumptech.glide.load.model.ModelLoader;
import com.bumptech.glide.load.model.ModelLoaderFactory;
import com.bumptech.glide.load.model.MultiModelLoaderFactory;
import com.bumptech.glide.load.resource.UnitTransformation;
import com.bumptech.glide.load.resource.transcode.ResourceTranscoder;
import com.bumptech.glide.request.ResourceCallback;
import com.bumptech.glide.signature.ObjectKey;
import com.bumptech.glide.testutil.FakeMainThreadDispatcherRule;
import com.bumptech.glide.util.Executors;
import com.bumptech.glide.util.pool.FactoryPools;
import com.bumptech.glide.util.pool.GlidePool;
import com.bumptech.glide.util.pool.SimpleGlidePool;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/** Pure-JVM (non-Robolectric) regression tests for {@link DecodeJob} lifecycle cleanup. */
@RunWith(JUnit4.class)
public final class DecodeJobPureJvmTest {

  @Rule
  public final FakeMainThreadDispatcherRule mainThreadDispatcherRule =
      new FakeMainThreadDispatcherRule();

  @Test
  public void
      notifyEncodeAndRelease_whenDirectCallbackThrows_unlocksResourcesRecyclesAndReturnsJobToPool() {
    TestHarness harness = new TestHarness(/* isCacheable= */ false, /* throwOnEncode= */ false);
    ThrowingResourceCallback throwingCallback =
        new ThrowingResourceCallback(/* throwOnReady= */ true, /* throwOnFailed= */ false);
    harness.engineJob.addCallback(throwingCallback, Executors.directExecutor());

    CallbackException thrown =
        assertThrows(CallbackException.class, () -> harness.engineJob.start(harness.decodeJob));
    assertThat(thrown.getCause()).hasMessageThat().isEqualTo("callback ready boom");
    assertThat(throwingCallback.receivedResource).isNotNull();

    // Both LockedResource instances must have been unlocked so EngineResource recycling reaches the
    // underlying decoded Resource.
    ((EngineResource<?>) throwingCallback.receivedResource).release();
    assertThat(harness.lastDecodedResource.get().recycleCount.get()).isEqualTo(1);
    assertThat(harness.encodeCalls.get()).isEqualTo(0);
    // DecodeJob must be returned cleanly to its pool.
    assertThat(harness.decodeJobPool.acquire()).isSameInstanceAs(harness.decodeJob);
    assertThat(harness.createdJobsCount.get()).isEqualTo(1);
  }

  @Test
  public void
      notifyEncodeAndRelease_whenCallbackRecyclesResourceBeforeThrowing_unlockTriggersDeferredRecycle() {
    TestHarness harness = new TestHarness(/* isCacheable= */ false, /* throwOnEncode= */ false);
    ResourceCallback releasingThenThrowingCallback =
        new ResourceCallback() {
          private final Object lock = new Object();

          @Override
          public void onResourceReady(
              Resource<?> resource, DataSource dataSource, boolean isLoadedFromAlternateCacheKey) {
            // Release synchronously while LockedResource is still locked inside notifyComplete().
            ((EngineResource<?>) resource).release();
            throw new IllegalStateException("boom after synchronous release");
          }

          @Override
          public void onLoadFailed(GlideException e) {}

          @Override
          public Object getLock() {
            return lock;
          }
        };
    harness.engineJob.addCallback(releasingThenThrowingCallback, Executors.directExecutor());

    CallbackException thrown =
        assertThrows(CallbackException.class, () -> harness.engineJob.start(harness.decodeJob));
    assertThat(thrown.getCause()).hasMessageThat().isEqualTo("boom after synchronous release");

    // notifyEncodeAndRelease's finally unlock() must trigger the deferred recycle immediately.
    assertThat(harness.lastDecodedResource.get().recycleCount.get()).isEqualTo(1);
    assertThat(harness.decodeJobPool.acquire()).isSameInstanceAs(harness.decodeJob);
    assertThat(harness.createdJobsCount.get()).isEqualTo(1);
  }

  @Test
  public void
      notifyEncodeAndRelease_whenCacheableAndDirectCallbackThrows_unlocksAndRecyclesOnEviction() {
    TestHarness harness = new TestHarness(/* isCacheable= */ true, /* throwOnEncode= */ false);
    ThrowingResourceCallback throwingCallback =
        new ThrowingResourceCallback(/* throwOnReady= */ true, /* throwOnFailed= */ false);
    harness.engineJob.addCallback(throwingCallback, Executors.directExecutor());

    assertThrows(CallbackException.class, () -> harness.engineJob.start(harness.decodeJob));
    assertThat(throwingCallback.receivedResource).isNotNull();
    ((EngineResource<?>) throwingCallback.receivedResource).release();

    assertThat(harness.evictedCacheableResources).hasSize(1);
    assertThat(harness.lastDecodedResource.get().recycleCount.get()).isEqualTo(0);

    // Evicting the cached EngineResource must recycle the underlying Resource (no LockedResource
    // stuck locked).
    harness.evictedCacheableResources.get(0).recycle();
    assertThat(harness.lastDecodedResource.get().recycleCount.get()).isEqualTo(1);
    assertThat(harness.decodeJobPool.acquire()).isSameInstanceAs(harness.decodeJob);
    assertThat(harness.createdJobsCount.get()).isEqualTo(1);

    // Subsequent job using the same pools succeeds and encodes cleanly.
    EngineJob<String> secondEngineJob = harness.newEngineJob(/* isCacheable= */ false);
    DecodeJob<String> reused =
        harness.initNewJob("second", String.class, DiskCacheStrategy.RESOURCE, secondEngineJob);
    RecordingResourceCallback okCallback = new RecordingResourceCallback();
    secondEngineJob.addCallback(okCallback, Executors.directExecutor());
    secondEngineJob.start(reused);
    assertThat(okCallback.readyResource).isNotNull();
    assertThat(harness.encodeCalls.get()).isEqualTo(1);
    ((EngineResource<?>) okCallback.readyResource).release();
    assertThat(harness.lastDecodedResource.get().recycleCount.get()).isEqualTo(1);
  }

  @Test
  public void
      notifyEncodeAndRelease_whenCallbackExecutorRejects_preservesExceptionAndReleasesResources() {
    TestHarness harness = new TestHarness(/* isCacheable= */ false, /* throwOnEncode= */ false);
    RecordingResourceCallback callback = new RecordingResourceCallback();
    Executor rejectingExecutor =
        command -> {
          throw new RejectedExecutionException("executor shut down");
        };
    harness.engineJob.addCallback(callback, rejectingExecutor);

    RejectedExecutionException thrown =
        assertThrows(
            RejectedExecutionException.class, () -> harness.engineJob.start(harness.decodeJob));
    assertThat(thrown).hasMessageThat().isEqualTo("executor shut down");

    assertThat(harness.lastDecodedResource.get().recycleCount.get()).isEqualTo(1);
    assertThat(harness.decodeJobPool.acquire()).isSameInstanceAs(harness.decodeJob);
  }

  @Test
  public void notifyEncodeAndRelease_whenEncodeThrowsAfterCallback_unlocksAndReleasesJob() {
    TestHarness harness = new TestHarness(/* isCacheable= */ false, /* throwOnEncode= */ true);
    RecordingResourceCallback callback = new RecordingResourceCallback();
    harness.engineJob.addCallback(callback, Executors.directExecutor());

    IllegalStateException thrown =
        assertThrows(IllegalStateException.class, () -> harness.engineJob.start(harness.decodeJob));
    assertThat(thrown).hasMessageThat().isEqualTo("encode boom");

    assertThat(callback.readyResource).isNotNull();
    assertThat(harness.lastDecodedResource.get().recycleCount.get()).isEqualTo(0);

    ((EngineResource<?>) callback.readyResource).release();
    assertThat(harness.lastDecodedResource.get().recycleCount.get()).isEqualTo(1);
    assertThat(harness.decodeJobPool.acquire()).isSameInstanceAs(harness.decodeJob);
  }

  @Test
  public void
      notifyEncodeAndRelease_whenAsyncAndThrowingDirectCallbacksMixed_releasesAfterAsyncFinishes() {
    TestHarness harness = new TestHarness(/* isCacheable= */ false, /* throwOnEncode= */ false);
    List<Runnable> pendingAsync = new ArrayList<>();
    RecordingResourceCallback asyncCallback = new RecordingResourceCallback();
    ThrowingResourceCallback throwingCallback =
        new ThrowingResourceCallback(/* throwOnReady= */ true, /* throwOnFailed= */ false);
    harness.engineJob.addCallback(asyncCallback, pendingAsync::add);
    harness.engineJob.addCallback(throwingCallback, Executors.directExecutor());

    assertThrows(CallbackException.class, () -> harness.engineJob.start(harness.decodeJob));
    assertThat(pendingAsync).hasSize(1);
    assertThat(throwingCallback.receivedResource).isNotNull();
    ((EngineResource<?>) throwingCallback.receivedResource).release();
    // Async callback still holds EngineJob and EngineResource.
    assertThat(harness.lastDecodedResource.get().recycleCount.get()).isEqualTo(0);
    assertThat(harness.decodeJobPool.acquire()).isNotSameInstanceAs(harness.decodeJob);
    // Return the newly created extra instance and clear count tracking back to 1.
    assertThat(harness.createdJobsCount.get()).isEqualTo(2);

    pendingAsync.remove(0).run();
    assertThat(asyncCallback.readyResource).isNotNull();
    ((EngineResource<?>) asyncCallback.readyResource).release();

    assertThat(harness.lastDecodedResource.get().recycleCount.get()).isEqualTo(1);
    assertThat(harness.decodeJobPool.acquire()).isSameInstanceAs(harness.decodeJob);
  }

  @Test
  public void notifyFailed_whenDirectCallbackThrows_releasesJobCleanly() {
    TestHarness harness =
        new TestHarness(
            /* isCacheable= */ false,
            /* throwOnEncode= */ false,
            /* failDecode= */ true,
            /* throwInInitialize= */ false);
    ResourceCallback throwingCallback =
        new ThrowingResourceCallback(/* throwOnReady= */ false, /* throwOnFailed= */ true);
    harness.engineJob.addCallback(throwingCallback, Executors.directExecutor());

    CallbackException thrown =
        assertThrows(CallbackException.class, () -> harness.engineJob.start(harness.decodeJob));
    assertThat(thrown.getCause()).hasMessageThat().isEqualTo("callback failed boom");
    assertThat(harness.decodeJobPool.acquire()).isSameInstanceAs(harness.decodeJob);
  }

  @Test
  public void notifyFailed_whenCallbackExecutorRejects_preservesRejectedExecutionAndReleasesJob() {
    TestHarness harness =
        new TestHarness(
            /* isCacheable= */ false,
            /* throwOnEncode= */ false,
            /* failDecode= */ true,
            /* throwInInitialize= */ false);
    RecordingResourceCallback callback = new RecordingResourceCallback();
    Executor rejectingExecutor =
        command -> {
          throw new RejectedExecutionException("failed executor shut down");
        };
    harness.engineJob.addCallback(callback, rejectingExecutor);

    RejectedExecutionException thrown =
        assertThrows(
            RejectedExecutionException.class, () -> harness.engineJob.start(harness.decodeJob));
    assertThat(thrown).hasMessageThat().isEqualTo("failed executor shut down");
    assertThat(harness.decodeJobPool.acquire()).isSameInstanceAs(harness.decodeJob);
  }

  @Test
  public void notifyEncodeAndRelease_whenInitializableThrowsBeforeNotify_unlocksAndRecycles() {
    TestHarness harness =
        new TestHarness(
            /* isCacheable= */ false,
            /* throwOnEncode= */ false,
            /* failDecode= */ false,
            /* throwInInitialize= */ true);
    assertThat(harness.createdJobsCount.get()).isEqualTo(1);
    // Release pre-built String job so we can acquire a CharSequence job from the 1-slot pool.
    harness.decodeJobPool.release(harness.decodeJob);

    EngineJob<Integer> transcodeEngineJob = harness.newEngineJob(/* isCacheable= */ false);
    DecodeJob<Integer> transcodeDecodeJob =
        harness.initNewJob(
            "init-fail", Integer.class, DiskCacheStrategy.RESOURCE, transcodeEngineJob);
    RecordingResourceCallback callback = new RecordingResourceCallback();
    transcodeEngineJob.addCallback(callback, Executors.directExecutor());

    IllegalStateException thrown =
        assertThrows(
            IllegalStateException.class, () -> transcodeEngineJob.start(transcodeDecodeJob));
    assertThat(thrown).hasMessageThat().isEqualTo("init boom");

    assertThat(callback.failedException).isNotNull();
    assertThat(harness.lastDecodedResource.get().recycleCount.get()).isEqualTo(1);
    assertThat(harness.decodeJobPool.acquire()).isSameInstanceAs(transcodeDecodeJob);
    assertThat(harness.createdJobsCount.get()).isEqualTo(1);
  }

  @Test
  public void
      transcodeReturnsNull_withoutResourceCaching_recyclesDecodedAndTransformedOnceAndFails() {
    for (DiskCacheStrategy strategy :
        new DiskCacheStrategy[] {DiskCacheStrategy.NONE, DiskCacheStrategy.DATA}) {
      TestHarness harness = new TestHarness(/* isCacheable= */ false, /* throwOnEncode= */ false);
      harness.decodeJobPool.release(harness.decodeJob);
      harness.registry.register(
          String.class,
          byte[].class,
          new ResourceTranscoder<String, byte[]>() {
            @Nullable
            @Override
            public Resource<byte[]> transcode(
                @NonNull Resource<String> toTranscode, @NonNull Options options) {
              return null;
            }
          });

      AtomicReference<TrackingResource> transformedRef = new AtomicReference<>();
      Transformation<String> replacingTransformation =
          new Transformation<String>() {
            @NonNull
            @Override
            public Resource<String> transform(
                @NonNull android.content.Context context,
                @NonNull Resource<String> resource,
                int outWidth,
                int outHeight) {
              TrackingResource transformed =
                  new TrackingResource("transformed:" + resource.get(), /* strictSingle= */ true);
              transformedRef.set(transformed);
              return transformed;
            }

            @Override
            public void updateDiskCacheKey(@NonNull java.security.MessageDigest messageDigest) {}
          };

      EngineJob<byte[]> byteEngineJob = harness.newEngineJob(/* isCacheable= */ false);
      DecodeJob<byte[]> byteDecodeJob =
          harness.initNewJob(
              "null-transcode",
              byte[].class,
              strategy,
              byteEngineJob,
              replacingTransformation);
      RecordingResourceCallback callback = new RecordingResourceCallback();
      byteEngineJob.addCallback(callback, Executors.directExecutor());

      byteEngineJob.start(byteDecodeJob);

      assertThat(callback.readyResource).isNull();
      assertThat(callback.failedException).isNotNull();
      assertThat(harness.lastDecodedResource.get().recycleCount.get()).isEqualTo(1);
      assertThat(transformedRef.get().recycleCount.get()).isEqualTo(1);
      assertThat(harness.encodeCalls.get()).isEqualTo(0);
      assertThat(harness.decodeJobPool.acquire()).isSameInstanceAs(byteDecodeJob);
      assertThat(harness.createdJobsCount.get()).isEqualTo(1);
    }
  }

  @Test
  public void
      transcodeReturnsNull_withEncodeStrategyNone_recyclesTransformedOnceAndFailsCleanly() {
    TestHarness harness = new TestHarness(/* isCacheable= */ false, /* throwOnEncode= */ false);
    harness.decodeJobPool.release(harness.decodeJob);
    harness.encodeStrategy.set(EncodeStrategy.NONE);
    harness.registry.register(
        String.class,
        byte[].class,
        new ResourceTranscoder<String, byte[]>() {
          @Nullable
          @Override
          public Resource<byte[]> transcode(
              @NonNull Resource<String> toTranscode, @NonNull Options options) {
            return null;
          }
        });

    EngineJob<byte[]> byteEngineJob = harness.newEngineJob(/* isCacheable= */ false);
    DecodeJob<byte[]> byteDecodeJob =
        harness.initNewJob(
            "encode-none", byte[].class, DiskCacheStrategy.AUTOMATIC, byteEngineJob);
    RecordingResourceCallback callback = new RecordingResourceCallback();
    byteEngineJob.addCallback(callback, Executors.directExecutor());

    byteEngineJob.start(byteDecodeJob);

    assertThat(callback.failedException).isNotNull();
    assertThat(harness.lastDecodedResource.get().recycleCount.get()).isEqualTo(1);
    assertThat(harness.encodeCalls.get()).isEqualTo(0);
    assertThat(harness.decodeJobPool.acquire()).isSameInstanceAs(byteDecodeJob);
  }

  @Test
  public void
      transcodeThrowsRuntimeException_withoutResourceCaching_recyclesOnceAndReleasesJob() {
    for (DiskCacheStrategy strategy :
        new DiskCacheStrategy[] {DiskCacheStrategy.NONE, DiskCacheStrategy.DATA}) {
      TestHarness harness = new TestHarness(/* isCacheable= */ false, /* throwOnEncode= */ false);
      harness.decodeJobPool.release(harness.decodeJob);
      harness.strictSingleRecycle.set(true);
      harness.registry.register(
          String.class,
          byte[].class,
          new ResourceTranscoder<String, byte[]>() {
            @Nullable
            @Override
            public Resource<byte[]> transcode(
                @NonNull Resource<String> toTranscode, @NonNull Options options) {
              throw new IllegalStateException("transcode runtime boom");
            }
          });

      EngineJob<byte[]> byteEngineJob = harness.newEngineJob(/* isCacheable= */ false);
      DecodeJob<byte[]> byteDecodeJob =
          harness.initNewJob(
              "throw-transcode", byte[].class, strategy, byteEngineJob);
      RecordingResourceCallback callback = new RecordingResourceCallback();
      byteEngineJob.addCallback(callback, Executors.directExecutor());

      IllegalStateException thrown =
          assertThrows(
              IllegalStateException.class, () -> byteEngineJob.start(byteDecodeJob));
      assertThat(thrown).hasMessageThat().isEqualTo("transcode runtime boom");

      assertThat(callback.failedException).isNotNull();
      assertThat(callback.failedException.getRootCauses()).contains(thrown);
      assertThat(harness.lastDecodedResource.get().recycleCount.get()).isEqualTo(1);
      assertThat(harness.encodeCalls.get()).isEqualTo(0);
      assertThat(harness.decodeJobPool.acquire()).isSameInstanceAs(byteDecodeJob);
      assertThat(harness.createdJobsCount.get()).isEqualTo(1);
    }
  }

  @Test
  public void
      transcodeReturnsNull_withResourceCaching_recyclesAndUnlocksLockedResourceOnce() {
    TestHarness harness = new TestHarness(/* isCacheable= */ false, /* throwOnEncode= */ false);
    harness.decodeJobPool.release(harness.decodeJob);
    harness.strictSingleRecycle.set(true);
    AtomicReference<Resource<String>> passedToTranscoder = new AtomicReference<>();
    harness.registry.register(
        String.class,
        byte[].class,
        new ResourceTranscoder<String, byte[]>() {
          @Nullable
          @Override
          public Resource<byte[]> transcode(
              @NonNull Resource<String> toTranscode, @NonNull Options options) {
            passedToTranscoder.set(toTranscode);
            return null;
          }
        });

    EngineJob<byte[]> byteEngineJob = harness.newEngineJob(/* isCacheable= */ false);
    DecodeJob<byte[]> byteDecodeJob =
        harness.initNewJob(
            "cacheable-null-transcode", byte[].class, DiskCacheStrategy.RESOURCE, byteEngineJob);
    RecordingResourceCallback callback = new RecordingResourceCallback();
    byteEngineJob.addCallback(callback, Executors.directExecutor());

    byteEngineJob.start(byteDecodeJob);

    assertThat(passedToTranscoder.get()).isInstanceOf(LockedResource.class);
    assertThat(callback.failedException).isNotNull();
    assertThat(harness.lastDecodedResource.get().recycleCount.get()).isEqualTo(1);
    assertThat(harness.encodeCalls.get()).isEqualTo(0);
    assertThat(harness.decodeJobPool.acquire()).isSameInstanceAs(byteDecodeJob);
    assertThat(harness.createdJobsCount.get()).isEqualTo(1);

    // Subsequent cacheable load reuses LockedResource and DecodeJob cleanly.
    harness.decodeJobPool.release(byteDecodeJob);
    EngineJob<String> okJob = harness.newEngineJob(/* isCacheable= */ false);
    DecodeJob<String> reused =
        harness.initNewJob("ok-after-null", String.class, DiskCacheStrategy.RESOURCE, okJob);
    RecordingResourceCallback okCallback = new RecordingResourceCallback();
    okJob.addCallback(okCallback, Executors.directExecutor());
    okJob.start(reused);
    assertThat(okCallback.readyResource).isNotNull();
    assertThat(harness.encodeCalls.get()).isEqualTo(1);
    ((EngineResource<?>) okCallback.readyResource).release();
    assertThat(harness.lastDecodedResource.get().recycleCount.get()).isEqualTo(1);
  }

  @Test
  public void
      transcodeThrowsRuntimeException_withResourceCaching_recyclesAndUnlocksWithoutDoubleRecycle() {
    TestHarness harness = new TestHarness(/* isCacheable= */ false, /* throwOnEncode= */ false);
    harness.decodeJobPool.release(harness.decodeJob);
    harness.strictSingleRecycle.set(true);
    AtomicReference<Resource<String>> passedToTranscoder = new AtomicReference<>();
    harness.registry.register(
        String.class,
        byte[].class,
        new ResourceTranscoder<String, byte[]>() {
          @Nullable
          @Override
          public Resource<byte[]> transcode(
              @NonNull Resource<String> toTranscode, @NonNull Options options) {
            passedToTranscoder.set(toTranscode);
            throw new IllegalStateException("cacheable transcode boom");
          }
        });

    EngineJob<byte[]> byteEngineJob = harness.newEngineJob(/* isCacheable= */ false);
    DecodeJob<byte[]> byteDecodeJob =
        harness.initNewJob(
            "cacheable-throw-transcode", byte[].class, DiskCacheStrategy.RESOURCE, byteEngineJob);
    RecordingResourceCallback callback = new RecordingResourceCallback();
    byteEngineJob.addCallback(callback, Executors.directExecutor());

    IllegalStateException thrown =
        assertThrows(IllegalStateException.class, () -> byteEngineJob.start(byteDecodeJob));
    assertThat(thrown).hasMessageThat().isEqualTo("cacheable transcode boom");

    assertThat(passedToTranscoder.get()).isInstanceOf(LockedResource.class);
    assertThat(callback.failedException).isNotNull();
    assertThat(callback.failedException.getRootCauses()).contains(thrown);
    assertThat(harness.lastDecodedResource.get().recycleCount.get()).isEqualTo(1);
    assertThat(harness.encodeCalls.get()).isEqualTo(0);
    assertThat(harness.decodeJobPool.acquire()).isSameInstanceAs(byteDecodeJob);
    assertThat(harness.createdJobsCount.get()).isEqualTo(1);

    // Subsequent cacheable load reuses LockedResource and DecodeJob without LockedResource errors.
    harness.decodeJobPool.release(byteDecodeJob);
    EngineJob<String> okJob = harness.newEngineJob(/* isCacheable= */ false);
    DecodeJob<String> reused =
        harness.initNewJob("ok-after-throw", String.class, DiskCacheStrategy.RESOURCE, okJob);
    RecordingResourceCallback okCallback = new RecordingResourceCallback();
    okJob.addCallback(okCallback, Executors.directExecutor());
    okJob.start(reused);
    assertThat(okCallback.readyResource).isNotNull();
    assertThat(harness.encodeCalls.get()).isEqualTo(1);
    ((EngineResource<?>) okCallback.readyResource).release();
    assertThat(harness.lastDecodedResource.get().recycleCount.get()).isEqualTo(1);
  }

  @Test
  public void
      transcodeReturnsNull_onFirstCacheableDecodePath_clearsDeferredEncodeBeforeFallbackPath() {
    TestHarness harness = new TestHarness(/* isCacheable= */ false, /* throwOnEncode= */ false);
    harness.decodeJobPool.release(harness.decodeJob);
    harness.strictSingleRecycle.set(true);

    AtomicReference<TrackingResource> cacheableRes = new AtomicReference<>();
    AtomicReference<TrackingResource> fallbackRes = new AtomicReference<>();
    // Register two DecodePaths from String -> CharSequence -> Double:
    // Path 1 decodes String (cacheable via String ResourceEncoder) and transcodes to Double -> null.
    // Path 2 decodes StringBuilder (no encoder -> EncodeStrategy.NONE) and transcodes to Double -> ok.
    harness.registry.append(
        String.class,
        StringBuilder.class,
        new ResourceDecoder<String, StringBuilder>() {
          @Override
          public boolean handles(@NonNull String source, @NonNull Options options) {
            return true;
          }

          @Override
          public Resource<StringBuilder> decode(
              @NonNull String source, int width, int height, @NonNull Options options) {
            TrackingResource res = new TrackingResource("fallback:" + source, true);
            fallbackRes.set(res);
            return new Resource<StringBuilder>() {
              @NonNull
              @Override
              public Class<StringBuilder> getResourceClass() {
                return StringBuilder.class;
              }

              @NonNull
              @Override
              public StringBuilder get() {
                return new StringBuilder(res.get());
              }

              @Override
              public int getSize() {
                return res.getSize();
              }

              @Override
              public void recycle() {
                res.recycle();
              }
            };
          }
        });
    harness.registry.append(
        StringBuilder.class,
        new ResourceEncoder<StringBuilder>() {
          @NonNull
          @Override
          public EncodeStrategy getEncodeStrategy(@NonNull Options options) {
            return EncodeStrategy.NONE;
          }

          @Override
          public boolean encode(
              @NonNull Resource<StringBuilder> data,
              @NonNull File file,
              @NonNull Options options) {
            return false;
          }
        });
    harness.registry.register(
        String.class,
        Double.class,
        (toTranscode, options) -> {
          cacheableRes.set(harness.lastDecodedResource.get());
          return null;
        });
    harness.registry.register(
        StringBuilder.class,
        Double.class,
        (toTranscode, options) ->
            new Resource<Double>() {
              @NonNull
              @Override
              public Class<Double> getResourceClass() {
                return Double.class;
              }

              @NonNull
              @Override
              public Double get() {
                return 42.0;
              }

              @Override
              public int getSize() {
                return 8;
              }

              @Override
              public void recycle() {
                toTranscode.recycle();
              }
            });

    EngineJob<Double> doubleEngineJob = harness.newEngineJob(/* isCacheable= */ false);
    DecodeJob<Double> doubleDecodeJob =
        harness.initNewJob(
            "two-path",
            CharSequence.class,
            Double.class,
            DiskCacheStrategy.AUTOMATIC,
            doubleEngineJob,
            UnitTransformation.<String>get());
    RecordingResourceCallback callback = new RecordingResourceCallback();
    doubleEngineJob.addCallback(callback, Executors.directExecutor());

    doubleEngineJob.start(doubleDecodeJob);

    assertThat(callback.readyResource).isNotNull();
    assertThat(callback.readyResource.get()).isEqualTo(42.0);
    assertThat(cacheableRes.get().recycleCount.get()).isEqualTo(1);
    assertThat(harness.encodeCalls.get()).isEqualTo(0);
    assertThat(fallbackRes.get().recycleCount.get()).isEqualTo(0);

    ((EngineResource<?>) callback.readyResource).release();
    assertThat(fallbackRes.get().recycleCount.get()).isEqualTo(1);
    assertThat(harness.decodeJobPool.acquire()).isSameInstanceAs(doubleDecodeJob);
  }

  private static final class TestHarness {
    final AtomicReference<TrackingResource> lastDecodedResource = new AtomicReference<>();
    final AtomicBoolean strictSingleRecycle = new AtomicBoolean(false);
    final AtomicReference<EncodeStrategy> encodeStrategy =
        new AtomicReference<>(EncodeStrategy.TRANSFORMED);
    final AtomicInteger encodeCalls = new AtomicInteger();
    final AtomicInteger createdJobsCount = new AtomicInteger();
    final List<EngineResource<?>> evictedCacheableResources = new ArrayList<>();
    final GlidePool<DecodeJob<?>> decodeJobPool;
    final GlidePool<EngineJob<?>> engineJobPool = new SimpleGlidePool<>(4);
    final GlideExecutor directGlideExecutor = MockGlideExecutor.newMainThreadExecutor();
    final EngineJobListener engineJobListener =
        new EngineJobListener() {
          @Override
          public void onEngineJobComplete(
              EngineJob<?> job, EngineKey key, EngineResource<?> resource) {}

          @Override
          public void onEngineJobCancelled(EngineJob<?> job, EngineKey key) {}
        };
    final ResourceListener resourceListener =
        (key, resource) -> {
          if (!resource.isMemoryCacheable()) {
            resource.recycle();
          } else {
            evictedCacheableResources.add(resource);
          }
        };
    final Registry registry = new Registry();
    final GlideContext glideContext = mock(GlideContext.class);
    final DecodeJob.DiskCacheProvider diskCacheProvider;
    final EngineJob<String> engineJob;
    final DecodeJob<String> decodeJob;

    TestHarness(boolean isCacheable, boolean throwOnEncode) {
      this(isCacheable, throwOnEncode, /* failDecode= */ false, /* throwInInitialize= */ false);
    }

    TestHarness(
        boolean isCacheable,
        boolean throwOnEncode,
        boolean failDecode,
        boolean throwInInitialize) {
      AtomicBoolean encodeError = new AtomicBoolean(throwOnEncode);
      registry.prepend(
          String.class,
          new Encoder<String>() {
            @Override
            public boolean encode(
                @NonNull String data, @NonNull File file, @NonNull Options options) {
              return false;
            }
          });
      registry.append(
          String.class,
          new ResourceEncoder<String>() {
            @NonNull
            @Override
            public EncodeStrategy getEncodeStrategy(@NonNull Options options) {
              return encodeStrategy.get();
            }

            @Override
            public boolean encode(
                @NonNull Resource<String> data, @NonNull File file, @NonNull Options options) {
              if (encodeError.get()) {
                throw new IllegalStateException("encode boom");
              }
              encodeCalls.incrementAndGet();
              return true;
            }
          });
      registry.append(
          String.class,
          String.class,
          new ModelLoaderFactory<String, String>() {
            @NonNull
            @Override
            public ModelLoader<String, String> build(@NonNull MultiModelLoaderFactory multiFactory) {
              return new ModelLoader<String, String>() {
                @NonNull
                @Override
                public LoadData<String> buildLoadData(
                    @NonNull String model, int width, int height, @NonNull Options options) {
                  return new LoadData<>(
                      new ObjectKey(model),
                      new DataFetcher<String>() {
                        @Override
                        public void loadData(
                            @NonNull Priority priority,
                            @NonNull DataCallback<? super String> callback) {
                          callback.onDataReady(model);
                        }

                        @Override
                        public void cleanup() {}

                        @Override
                        public void cancel() {}

                        @NonNull
                        @Override
                        public Class<String> getDataClass() {
                          return String.class;
                        }

                        @NonNull
                        @Override
                        public DataSource getDataSource() {
                          return DataSource.LOCAL;
                        }
                      });
                }

                @Override
                public boolean handles(@NonNull String model) {
                  return true;
                }
              };
            }

            @Override
            public void teardown() {}
          });
      registry.register(
          new DataRewinder.Factory<String>() {
            @NonNull
            @Override
            public DataRewinder<String> build(@NonNull String data) {
              return new DataRewinder<String>() {
                @NonNull
                @Override
                public String rewindAndGet() {
                  return data;
                }

                @Override
                public void cleanup() {}
              };
            }

            @NonNull
            @Override
            public Class<String> getDataClass() {
              return String.class;
            }
          });
      registry.append(
          String.class,
          String.class,
          new ResourceDecoder<String, String>() {
            @Override
            public boolean handles(@NonNull String source, @NonNull Options options) {
              return true;
            }

            @Nullable
            @Override
            public Resource<String> decode(
                @NonNull String source, int width, int height, @NonNull Options options) {
              if (failDecode) {
                return null;
              }
              TrackingResource res =
                  new TrackingResource("decoded:" + source, strictSingleRecycle.get());
              lastDecodedResource.set(res);
              return res;
            }
          });
      registry.register(
          String.class,
          Integer.class,
          new ResourceTranscoder<String, Integer>() {
            @Nullable
            @Override
            public Resource<Integer> transcode(
                @NonNull Resource<String> toTranscode, @NonNull Options options) {
              return new InitializableWrapperResource(toTranscode, throwInInitialize);
            }
          });

      when(glideContext.getRegistry()).thenReturn(registry);
      when(glideContext.getArrayPool()).thenReturn(new LruArrayPool());
      when(glideContext.getExperiments()).thenReturn(GlideExperimentsTestUtil.empty());

      DiskCache diskCache =
          new DiskCache() {
            @Nullable
            @Override
            public File get(Key key) {
              return null;
            }

            @Override
            public void put(Key key, Writer writer) {
              writer.write(new File("ignored"));
            }

            @Override
            public void delete(Key key) {}

            @Override
            public void clear() {}
          };
      diskCacheProvider = () -> diskCache;

      AtomicReference<GlidePool<DecodeJob<?>>> poolRef = new AtomicReference<>();
      GlidePool<DecodeJob<?>> pool =
          FactoryPools.threadSafeGlidePool(
              1,
              () -> {
                createdJobsCount.incrementAndGet();
                return new DecodeJob<>(diskCacheProvider, poolRef.get());
              });
      poolRef.set(pool);
      decodeJobPool = pool;

      engineJob = newEngineJob(isCacheable);
      decodeJob = initNewJob("model", String.class, DiskCacheStrategy.RESOURCE, engineJob);
    }

    <R> EngineJob<R> newEngineJob(boolean isCacheable) {
      EngineJob<R> job =
          new EngineJob<>(
              directGlideExecutor,
              directGlideExecutor,
              directGlideExecutor,
              directGlideExecutor,
              engineJobListener,
              resourceListener,
              engineJobPool);
      job.init(
          newEngineKey("model", Object.class),
          isCacheable,
          /* useUnlimitedSourceGeneratorPool= */ false,
          /* useAnimationPool= */ false,
          /* onlyRetrieveFromCache= */ false);
      return job;
    }

    @SuppressWarnings("unchecked")
    <R> DecodeJob<R> initNewJob(
        String model,
        Class<R> transcodeClass,
        DiskCacheStrategy strategy,
        EngineJob<R> targetEngineJob) {
      return initNewJob(
          model, transcodeClass, strategy, targetEngineJob, UnitTransformation.<String>get());
    }

    @SuppressWarnings("unchecked")
    <R> DecodeJob<R> initNewJob(
        String model,
        Class<R> transcodeClass,
        DiskCacheStrategy strategy,
        EngineJob<R> targetEngineJob,
        Transformation<String> stringTransformation) {
      return initNewJob(
          model,
          String.class,
          transcodeClass,
          strategy,
          targetEngineJob,
          stringTransformation);
    }

    @SuppressWarnings("unchecked")
    <R> DecodeJob<R> initNewJob(
        String model,
        Class<?> resourceClass,
        Class<R> transcodeClass,
        DiskCacheStrategy strategy,
        EngineJob<R> targetEngineJob,
        Transformation<String> stringTransformation) {
      DecodeJob<R> job = (DecodeJob<R>) decodeJobPool.acquire();
      assertThat(job).isNotNull();
      job.init(
          glideContext,
          newEngineKey(model, transcodeClass),
          model,
          new ObjectKey("sig"),
          10,
          10,
          resourceClass,
          transcodeClass,
          Collections.<Class<?>, Transformation<?>>singletonMap(
              String.class, stringTransformation),
          new Options(),
          strategy,
          /* isTransformationRequired= */ false,
          /* isScaleOnlyOrNoTransform= */ false,
          /* onlyRetrieveFromCache= */ false,
          targetEngineJob,
          Priority.NORMAL,
          /* creationOrder= */ 0);
      return job;
    }

    private static EngineKey newEngineKey(String model, Class<?> transcodeClass) {
      return new EngineKeyFactory()
          .buildKey(
              model,
              new ObjectKey("sig"),
              10,
              10,
              String.class,
              transcodeClass,
              Collections.emptyMap(),
              new Options());
    }
  }

  private static final class InitializableWrapperResource
      implements Resource<Integer>, Initializable {
    private final Resource<String> delegate;
    private final boolean throwOnInitialize;

    InitializableWrapperResource(Resource<String> delegate, boolean throwOnInitialize) {
      this.delegate = delegate;
      this.throwOnInitialize = throwOnInitialize;
    }

    @Override
    public void initialize() {
      if (throwOnInitialize) {
        throw new IllegalStateException("init boom");
      }
    }

    @NonNull
    @Override
    public Class<Integer> getResourceClass() {
      return Integer.class;
    }

    @NonNull
    @Override
    public Integer get() {
      return delegate.get().length();
    }

    @Override
    public int getSize() {
      return delegate.getSize();
    }

    @Override
    public void recycle() {
      delegate.recycle();
    }
  }

  private static final class TrackingResource implements Resource<String> {
    final AtomicInteger recycleCount = new AtomicInteger();
    private final String value;
    private final boolean strictSingle;

    TrackingResource(String value) {
      this(value, /* strictSingle= */ false);
    }

    TrackingResource(String value, boolean strictSingle) {
      this.value = value;
      this.strictSingle = strictSingle;
    }

    @NonNull
    @Override
    public Class<String> getResourceClass() {
      return String.class;
    }

    @NonNull
    @Override
    public String get() {
      return value;
    }

    @Override
    public int getSize() {
      return value.length();
    }

    @Override
    public void recycle() {
      int count = recycleCount.incrementAndGet();
      if (strictSingle && count > 1) {
        throw new IllegalStateException("Double recycle detected");
      }
    }
  }

  private static final class ThrowingResourceCallback implements ResourceCallback {
    private final Object lock = new Object();
    private final boolean throwOnReady;
    private final boolean throwOnFailed;
    @Nullable Resource<?> receivedResource;

    ThrowingResourceCallback(boolean throwOnReady, boolean throwOnFailed) {
      this.throwOnReady = throwOnReady;
      this.throwOnFailed = throwOnFailed;
    }

    @Override
    public void onResourceReady(
        Resource<?> resource, DataSource dataSource, boolean isLoadedFromAlternateCacheKey) {
      this.receivedResource = resource;
      if (throwOnReady) {
        throw new IllegalStateException("callback ready boom");
      }
    }

    @Override
    public void onLoadFailed(GlideException e) {
      if (throwOnFailed) {
        throw new IllegalStateException("callback failed boom");
      }
    }

    @Override
    public Object getLock() {
      return lock;
    }
  }

  private static final class RecordingResourceCallback implements ResourceCallback {
    private final Object lock = new Object();
    @Nullable Resource<?> readyResource;
    @Nullable GlideException failedException;

    @Override
    public void onResourceReady(
        Resource<?> resource, DataSource dataSource, boolean isLoadedFromAlternateCacheKey) {
      this.readyResource = resource;
    }

    @Override
    public void onLoadFailed(GlideException e) {
      this.failedException = e;
    }

    @Override
    public Object getLock() {
      return lock;
    }
  }
}
