package com.bumptech.glide.load.engine;

import static com.google.common.truth.Truth.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.bumptech.glide.GlideBuilder.OverrideGlideThreadPriority;
import com.bumptech.glide.GlideContext;
import com.bumptech.glide.GlideExperiments;
import com.bumptech.glide.GlideExperimentsTestUtil;
import com.bumptech.glide.Priority;
import com.bumptech.glide.Registry;
import com.bumptech.glide.load.ContextFreeTransformation;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.EncodeStrategy;
import com.bumptech.glide.load.Key;
import com.bumptech.glide.load.MultiTransformation;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.ResourceDecoder;
import com.bumptech.glide.load.ResourceEncoder;
import com.bumptech.glide.load.TransformServices;
import com.bumptech.glide.load.Transformation;
import com.bumptech.glide.load.data.DataFetcher;
import com.bumptech.glide.load.data.DataRewinder;
import com.bumptech.glide.load.engine.bitmap_recycle.ArrayPool;
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool;
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPoolAdapter;
import com.bumptech.glide.load.engine.bitmap_recycle.LruArrayPool;
import com.bumptech.glide.load.engine.cache.DiskCache;
import com.bumptech.glide.load.engine.cache.DiskCacheAdapter;
import com.bumptech.glide.load.engine.cache.LruResourceCache;
import com.bumptech.glide.load.engine.executor.GlideExecutor;
import com.bumptech.glide.load.model.ModelLoader;
import com.bumptech.glide.load.model.ModelLoaderFactory;
import com.bumptech.glide.load.model.MultiModelLoaderFactory;
import com.bumptech.glide.load.model.StreamEncoder;
import com.bumptech.glide.load.resource.SimpleResource;
import com.bumptech.glide.load.resource.UnitTransformation;
import com.bumptech.glide.platform.android.AndroidEngineCacheHitLogger;
import com.bumptech.glide.request.ResourceCallback;
import com.bumptech.glide.signature.ObjectKey;
import com.bumptech.glide.util.Executors;
import com.bumptech.glide.util.GlideLogger;
import com.bumptech.glide.util.NetworkPolicyEnforcer;
import com.bumptech.glide.util.ThreadPriorityController;
import com.bumptech.glide.util.pool.FactoryPools;
import com.bumptech.glide.util.pool.GlidePool;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/**
 * Pure-JVM (non-Robolectric) unit tests verifying that {@link Engine}, {@link DecodeJob}, {@link
 * ActiveResources}, {@link GlideExecutor}, and their platform SPIs load, instantiate, and execute
 * cleanly without Android runtime mocks.
 */
@RunWith(JUnit4.class)
public final class EnginePlatformSpiPureJvmTest {

  @After
  public void tearDown() {
    GlideLogger.resetBackend();
    EngineCacheHitLogger.resetBackend();
    DecodePlatformPolicy.resetBackend();
    ThreadPriorityController.resetBackend();
    NetworkPolicyEnforcer.resetBackend();
  }

  @Test
  public void defaultPureJvmSpiFallbacks_doNotThrow() {
    Resource<String> resource = new SimpleResource<>("hello");
    Options options = new Options();

    EngineCacheHitLogger.logCacheHit("active", resource);
    assertThat(
            DecodePlatformPolicy.getOptionsWithHardwareConfig(
                options, DataSource.LOCAL, /* isScaleOnlyOrNoTransform= */ true))
        .isSameInstanceAs(options);
    assertThat(DecodePlatformPolicy.isHardwareBitmap(resource)).isFalse();
    assertThat(DecodePlatformPolicy.shouldBypassSoftwareTransformation(resource, options))
        .isFalse();
    ThreadPriorityController.setThreadPriority(GlideExecutor.DEFAULT_PRIORITY);
    ThreadPriorityController.setCurrentThreadPriority(GlideExecutor.DEFAULT_PRIORITY);
    ThreadPriorityController.setBackgroundPriority();
    NetworkPolicyEnforcer.enforceNoNetworkOnThread();
  }

  @Test
  public void spiBackends_installCustomAndResetCleanly() {
    final List<String> cacheHits = new ArrayList<>();
    EngineCacheHitLogger.setBackend(
        new EngineCacheHitLogger.Backend() {
          @Override
          public void logCacheHit(@NonNull String source, @NonNull Resource<?> resource) {
            cacheHits.add(source + ":" + resource.get());
          }
        });
    Resource<String> res = new SimpleResource<>("val");
    EngineCacheHitLogger.logCacheHit("cache", res);
    assertThat(cacheHits).containsExactly("cache:val");
    EngineCacheHitLogger.setBackend(null);
    EngineCacheHitLogger.logCacheHit("cache", res);
    assertThat(cacheHits).hasSize(1);

    final AtomicBoolean policyCalled = new AtomicBoolean(false);
    DecodePlatformPolicy.setBackend(
        new DecodePlatformPolicy.Backend() {
          @NonNull
          @Override
          public Options getOptionsWithHardwareConfig(
              @NonNull Options options,
              @NonNull DataSource dataSource,
              boolean isScaleOnlyOrNoTransform) {
            policyCalled.set(true);
            return options;
          }

          @Override
          public boolean isHardwareBitmap(@NonNull Resource<?> resource) {
            return true;
          }

          @Override
          public boolean shouldBypassSoftwareTransformation(
              @NonNull Resource<?> decoded, @NonNull Options options) {
            return true;
          }
        });
    Options opts = new Options();
    DecodePlatformPolicy.getOptionsWithHardwareConfig(opts, DataSource.LOCAL, false);
    assertThat(policyCalled.get()).isTrue();
    assertThat(DecodePlatformPolicy.isHardwareBitmap(res)).isTrue();
    assertThat(DecodePlatformPolicy.shouldBypassSoftwareTransformation(res, opts)).isTrue();
    DecodePlatformPolicy.resetBackend();
    assertThat(DecodePlatformPolicy.isHardwareBitmap(res)).isFalse();
    assertThat(DecodePlatformPolicy.shouldBypassSoftwareTransformation(res, opts)).isFalse();

    final List<String> priorities = new ArrayList<>();
    ThreadPriorityController.setBackend(
        new ThreadPriorityController.Backend() {
          @Override
          public void setThreadPriority(int priority) {
            priorities.add("thread:" + priority);
          }

          @Override
          public void setCurrentThreadPriority(int priority) {
            priorities.add("tid:" + priority);
          }
        });
    ThreadPriorityController.setThreadPriority(9);
    ThreadPriorityController.setCurrentThreadPriority(5);
    ThreadPriorityController.setBackgroundPriority();
    assertThat(priorities).containsExactly("thread:9", "tid:5", "thread:10").inOrder();
    ThreadPriorityController.resetBackend();
    ThreadPriorityController.setThreadPriority(9);
    assertThat(priorities).hasSize(3);

    final AtomicInteger networkEnforcements = new AtomicInteger();
    NetworkPolicyEnforcer.setBackend(
        new NetworkPolicyEnforcer.Backend() {
          @Override
          public void enforceNoNetworkOnThread() {
            networkEnforcements.incrementAndGet();
          }
        });
    NetworkPolicyEnforcer.enforceNoNetworkOnThread();
    assertThat(networkEnforcements.get()).isEqualTo(1);
    NetworkPolicyEnforcer.setBackend(null);
    NetworkPolicyEnforcer.enforceNoNetworkOnThread();
    assertThat(networkEnforcements.get()).isEqualTo(1);
  }

  @Test
  public void androidEngineCacheHitLogger_formatsExactExpectedMessage() {
    String formatted =
        AndroidEngineCacheHitLogger.formatCacheHitMessage(
            /* deviceName= */ "pixel",
            /* bitmapIdentity= */ 12345,
            /* source= */ "active",
            /* width= */ 64,
            /* height= */ 32,
            /* byteSize= */ 8192);
    assertThat(formatted)
        .isEqualTo(
            "Engine [Device: pixel]: Loaded bitmap [ID: 12345] from memory cache (active)."
                + " Size: [64x32] (8192 bytes)");
  }

  @Test
  public void glideExecutor_defaultPriorityIsNine_andExecutesCleanlyOnPureJvm()
      throws InterruptedException {
    assertThat(GlideExecutor.DEFAULT_PRIORITY).isEqualTo(9);
    assertThat(
            ThreadPriorityController.THREAD_PRIORITY_BACKGROUND
                + ThreadPriorityController.THREAD_PRIORITY_MORE_FAVORABLE)
        .isEqualTo(9);

    final List<Integer> observedPriorities = Collections.synchronizedList(new ArrayList<>());
    final AtomicInteger networkEnforcements = new AtomicInteger();
    ThreadPriorityController.setBackend(
        new ThreadPriorityController.Backend() {
          @Override
          public void setThreadPriority(int priority) {
            observedPriorities.add(priority);
          }

          @Override
          public void setCurrentThreadPriority(int priority) {
            observedPriorities.add(priority);
          }
        });
    NetworkPolicyEnforcer.setBackend(
        new NetworkPolicyEnforcer.Backend() {
          @Override
          public void enforceNoNetworkOnThread() {
            networkEnforcements.incrementAndGet();
          }
        });

    GlideExecutor diskExecutor = GlideExecutor.newDiskCacheExecutor();
    GlideExecutor sourceExecutor = GlideExecutor.newSourceExecutor();
    GlideExecutor unlimitedExecutor = GlideExecutor.newUnlimitedSourceExecutor();
    GlideExecutor animationExecutor = GlideExecutor.newAnimationExecutor();
    try {
      final CountDownLatch diskDone = new CountDownLatch(1);
      diskExecutor.execute(diskDone::countDown);
      assertThat(diskDone.await(5, TimeUnit.SECONDS)).isTrue();
      assertThat(networkEnforcements.get()).isEqualTo(1);

      final CountDownLatch sourceDone = new CountDownLatch(1);
      sourceExecutor.execute(sourceDone::countDown);
      assertThat(sourceDone.await(5, TimeUnit.SECONDS)).isTrue();
      // Source executor allows network operations.
      assertThat(networkEnforcements.get()).isEqualTo(1);

      final CountDownLatch unlimitedDone = new CountDownLatch(1);
      unlimitedExecutor.execute(unlimitedDone::countDown);
      assertThat(unlimitedDone.await(5, TimeUnit.SECONDS)).isTrue();

      final CountDownLatch animationDone = new CountDownLatch(1);
      animationExecutor.execute(animationDone::countDown);
      assertThat(animationDone.await(5, TimeUnit.SECONDS)).isTrue();
      assertThat(networkEnforcements.get()).isEqualTo(2);

      assertThat(observedPriorities).contains(GlideExecutor.DEFAULT_PRIORITY);
    } finally {
      diskExecutor.shutdown();
      sourceExecutor.shutdown();
      unlimitedExecutor.shutdown();
      animationExecutor.shutdown();
      diskExecutor.awaitTermination(5, TimeUnit.SECONDS);
      sourceExecutor.awaitTermination(5, TimeUnit.SECONDS);
      unlimitedExecutor.awaitTermination(5, TimeUnit.SECONDS);
      animationExecutor.awaitTermination(5, TimeUnit.SECONDS);
    }
  }

  @Test
  public void glideExecutor_uncaughtThrowableStrategyLog_routesToGlideLogger() {
    RecordingLogger logger = new RecordingLogger(/* loggable= */ true);
    GlideLogger.setBackend(logger);

    RuntimeException error = new RuntimeException("executor boom");
    GlideExecutor.UncaughtThrowableStrategy.LOG.handle(error);

    assertThat(logger.entries)
        .containsExactly("E/GlideExecutor:Request threw uncaught throwable:executor boom");
  }

  @Test
  public void activeResources_runsOnPureJvmAndSetsBackgroundPriority() throws InterruptedException {
    final CountDownLatch prioritySet = new CountDownLatch(1);
    final AtomicInteger appliedPriority = new AtomicInteger(-1);
    ThreadPriorityController.setBackend(
        new ThreadPriorityController.Backend() {
          @Override
          public void setThreadPriority(int priority) {
            appliedPriority.set(priority);
            prioritySet.countDown();
          }

          @Override
          public void setCurrentThreadPriority(int priority) {
            appliedPriority.set(priority);
            prioritySet.countDown();
          }
        });

    ActiveResources activeResources =
        new ActiveResources(/* isActiveResourceRetentionAllowed= */ true);
    try {
      assertThat(prioritySet.await(5, TimeUnit.SECONDS)).isTrue();
      assertThat(appliedPriority.get())
          .isEqualTo(ThreadPriorityController.THREAD_PRIORITY_BACKGROUND);

      EngineKey key = newEngineKey("active-model");
      EngineResource.ResourceListener listener = mock(EngineResource.ResourceListener.class);
      EngineResource<String> engineResource =
          new EngineResource<>(
              new SimpleResource<>("active-value"),
              /* isMemoryCacheable= */ true,
              /* isRecyclable= */ false,
              key,
              listener);
      activeResources.setListener(listener);
      activeResources.activate(key, engineResource);
      assertThat(activeResources.get(key)).isSameInstanceAs(engineResource);
      activeResources.deactivate(key);
      assertThat(activeResources.get(key)).isNull();
    } finally {
      activeResources.shutdown();
    }
  }

  @Test
  public void engine_loadsMemoryCacheAndActiveHitsOnPureJvm_andRoutesLoggingSpi() {
    assertThat(Engine.GLIDE_MEMORY_TRACKING_TAG).isEqualTo("GlideMemoryTracking");

    LruResourceCache memoryCache = new LruResourceCache(1024 * 1024);
    Engine engine =
        new Engine(
            memoryCache,
            new DiskCacheAdapter.Factory(),
            GlideExecutor.newDiskCacheExecutor(),
            GlideExecutor.newSourceExecutor(),
            GlideExecutor.newUnlimitedSourceExecutor(),
            GlideExecutor.newAnimationExecutor(),
            /* isActiveResourceRetentionAllowed= */ true);
    try {
      GlideContext glideContext = mock(GlideContext.class);
      when(glideContext.getExperiments()).thenReturn(GlideExperimentsTestUtil.empty());

      Key signature = new ObjectKey("sig");
      Options options = new Options();
      Map<Class<?>, Transformation<?>> transformations = Collections.emptyMap();
      EngineKey engineKey =
          new EngineKeyFactory()
              .buildKey(
                  "model-1",
                  signature,
                  10,
                  10,
                  String.class,
                  String.class,
                  transformations,
                  options);
      EngineResource<String> cachedResource =
          new EngineResource<>(
              new SimpleResource<>("payload"),
              /* isMemoryCacheable= */ true,
              /* isRecyclable= */ false,
              engineKey,
              engine);
      memoryCache.put(engineKey, cachedResource);

      final List<String> loggedCacheHits = new ArrayList<>();
      EngineCacheHitLogger.setBackend(
          new EngineCacheHitLogger.Backend() {
            @Override
            public void logCacheHit(@NonNull String source, @NonNull Resource<?> resource) {
              loggedCacheHits.add(source + ":" + resource.get());
            }
          });

      // With default pure-JVM no-op GlideLogger, memory tracking logging stays off.
      CaptureCallback callback = new CaptureCallback();
      Engine.LoadStatus cacheHitStatus =
          engine.load(
              glideContext,
              "model-1",
              signature,
              10,
              10,
              String.class,
              String.class,
              Priority.NORMAL,
              DiskCacheStrategy.NONE,
              transformations,
              /* isTransformationRequired= */ false,
              /* isScaleOnlyOrNoTransform= */ true,
              options,
              /* isMemoryCacheable= */ true,
              /* useUnlimitedSourceExecutorPool= */ false,
              /* useAnimationPool= */ false,
              /* onlyRetrieveFromCache= */ false,
              callback,
              Executors.directExecutor());
      assertThat(cacheHitStatus).isNull();
      assertThat(callback.lastResource).isSameInstanceAs(cachedResource);
      assertThat(callback.lastDataSource).isEqualTo(DataSource.MEMORY_CACHE);
      assertThat(loggedCacheHits).isEmpty();

      // Enable GlideLogger dynamically and verify active hit + cache hit route to SPIs.
      RecordingLogger recordingLogger = new RecordingLogger(/* loggable= */ true);
      GlideLogger.setBackend(recordingLogger);

      callback.lastResource = null;
      Engine.LoadStatus activeHitStatus =
          engine.load(
              glideContext,
              "model-1",
              signature,
              10,
              10,
              String.class,
              String.class,
              Priority.NORMAL,
              DiskCacheStrategy.NONE,
              transformations,
              /* isTransformationRequired= */ false,
              /* isScaleOnlyOrNoTransform= */ true,
              options,
              /* isMemoryCacheable= */ true,
              /* useUnlimitedSourceExecutorPool= */ false,
              /* useAnimationPool= */ false,
              /* onlyRetrieveFromCache= */ false,
              callback,
              Executors.directExecutor());
      assertThat(activeHitStatus).isNull();
      assertThat(callback.lastResource).isSameInstanceAs(cachedResource);
      assertThat(loggedCacheHits).containsExactly("active:payload");
      assertThat(recordingLogger.entries).hasSize(1);
      assertThat(recordingLogger.entries.get(0))
          .startsWith("V/Engine:Loaded resource from active resources in ");

      // Release both holds to return to memory cache, then verify cache hit logs "cache".
      engine.release(cachedResource);
      engine.release(cachedResource);
      loggedCacheHits.clear();
      recordingLogger.entries.clear();

      callback.lastResource = null;
      engine.load(
          glideContext,
          "model-1",
          signature,
          10,
          10,
          String.class,
          String.class,
          Priority.NORMAL,
          DiskCacheStrategy.NONE,
          transformations,
          /* isTransformationRequired= */ false,
          /* isScaleOnlyOrNoTransform= */ true,
          options,
          /* isMemoryCacheable= */ true,
          /* useUnlimitedSourceExecutorPool= */ false,
          /* useAnimationPool= */ false,
          /* onlyRetrieveFromCache= */ false,
          callback,
          Executors.directExecutor());
      assertThat(loggedCacheHits).containsExactly("cache:payload");
      assertThat(recordingLogger.entries).hasSize(1);
      assertThat(recordingLogger.entries.get(0))
          .startsWith("V/Engine:Loaded resource from cache in ");

      engine.release(cachedResource);
    } finally {
      engine.shutdown();
    }
  }

  @Test
  public void decodeJob_executesOnPureJvm_andAppliesAndRestoresThreadPriority() {
    final List<Integer> priorities = new ArrayList<>();
    ThreadPriorityController.setBackend(
        new ThreadPriorityController.Backend() {
          @Override
          public void setThreadPriority(int priority) {
            priorities.add(priority);
          }

          @Override
          public void setCurrentThreadPriority(int priority) {
            priorities.add(priority);
          }
        });

    Options options = new Options();
    options.set(DecodeJob.GLIDE_THREAD_PRIORITY_OVERRIDE, () -> 5);

    DecodeJobRunResult result =
        runDecodeJobOnPureJvm(
            GlideExperimentsTestUtil.withExperiment(new OverrideGlideThreadPriority()),
            options,
            /* transformation= */ UnitTransformation.get());

    assertThat(result.failedException).isNull();
    assertThat(result.readyResource).isNotNull();
    assertThat(result.readyResource.get()).isEqualTo("decoded:pure-jvm");
    assertThat(priorities).containsExactly(5, GlideExecutor.DEFAULT_PRIORITY).inOrder();
  }

  @Test
  public void decodeJob_threadPriorityIllegalArgument_clearsOverrideAndLogsOnce() {
    verifyDecodeJobPriorityFailureFallback(new IllegalArgumentException("invalid priority"));
  }

  @Test
  public void decodeJob_threadPrioritySecurityException_clearsOverrideAndLogsOnce() {
    verifyDecodeJobPriorityFailureFallback(new SecurityException("not permitted"));
  }

  @Test
  public void decodeJob_delegatesToDecodePlatformPolicy_forHardwareOptionsAndBypass() {
    RecordingLogger logger = new RecordingLogger(/* loggable= */ true);
    GlideLogger.setBackend(logger);

    final AtomicBoolean optionsPolicyCalled = new AtomicBoolean(false);
    final AtomicBoolean bypassPolicyCalled = new AtomicBoolean(false);
    final AtomicBoolean transformationRan = new AtomicBoolean(false);

    DecodePlatformPolicy.setBackend(
        new DecodePlatformPolicy.Backend() {
          @NonNull
          @Override
          public Options getOptionsWithHardwareConfig(
              @NonNull Options options,
              @NonNull DataSource dataSource,
              boolean isScaleOnlyOrNoTransform) {
            optionsPolicyCalled.set(true);
            return options;
          }

          @Override
          public boolean isHardwareBitmap(@NonNull Resource<?> resource) {
            return true;
          }

          @Override
          public boolean shouldBypassSoftwareTransformation(
              @NonNull Resource<?> decoded, @NonNull Options options) {
            bypassPolicyCalled.set(true);
            return true;
          }
        });

    Transformation<String> trackingTransform =
        new Transformation<String>() {
          @NonNull
          @Override
          public Resource<String> transform(
              @NonNull android.content.Context context,
              @NonNull Resource<String> resource,
              int outWidth,
              int outHeight) {
            transformationRan.set(true);
            return resource;
          }

          @Override
          public void updateDiskCacheKey(@NonNull MessageDigest messageDigest) {}
        };

    DecodeJobRunResult result =
        runDecodeJobOnPureJvm(
            GlideExperimentsTestUtil.empty(), new Options(), trackingTransform);

    assertThat(result.failedException).isNull();
    assertThat(result.readyResource).isNotNull();
    assertThat(optionsPolicyCalled.get()).isTrue();
    assertThat(bypassPolicyCalled.get()).isTrue();
    assertThat(transformationRan.get()).isFalse();
    boolean sawBypassLog = false;
    for (String entry : logger.entries) {
      if (entry.startsWith("V/DecodeJob:Bypassing software transformations for resource:")) {
        sawBypassLog = true;
        break;
      }
    }
    assertThat(sawBypassLog).isTrue();
  }

  @Test
  public void decodeJob_routesContextFreeTransformationThroughSpiWithProvidedTransformServices() {
    final BitmapPool customBitmapPool = new BitmapPoolAdapter();
    final ArrayPool customArrayPool = new LruArrayPool();
    TransformServices customServices =
        TransformServices.builder()
            .setBitmapPool(customBitmapPool)
            .setArrayPool(customArrayPool)
            .build();

    final AtomicBoolean spiCalled = new AtomicBoolean(false);
    final AtomicBoolean contextCalled = new AtomicBoolean(false);

    class SpiOnlyTransformation implements Transformation<String>, ContextFreeTransformation<String> {
      @NonNull
      @Override
      public Resource<String> transform(
          @NonNull android.content.Context context,
          @NonNull Resource<String> resource,
          int outWidth,
          int outHeight) {
        contextCalled.set(true);
        throw new AssertionError("Legacy Context transform should not be called");
      }

      @NonNull
      @Override
      public Resource<String> transform(
          @NonNull TransformServices services,
          @NonNull Resource<String> resource,
          int outWidth,
          int outHeight) {
        spiCalled.set(true);
        assertThat(services.getBitmapPool()).isSameInstanceAs(customBitmapPool);
        assertThat(services.getArrayPool()).isSameInstanceAs(customArrayPool);
        assertThat(services.getPlatformContext()).isNull();
        return new SimpleResource<>(resource.get() + ":spi");
      }

      @Override
      public void updateDiskCacheKey(@NonNull MessageDigest messageDigest) {}
    }

    DecodeJobRunResult result =
        runDecodeJobOnPureJvm(
            GlideExperimentsTestUtil.empty(),
            new Options(),
            new SpiOnlyTransformation(),
            customServices);

    assertThat(result.failedException).isNull();
    assertThat(result.readyResource).isNotNull();
    assertThat(result.readyResource.get()).isEqualTo("decoded:pure-jvm:spi");
    assertThat(spiCalled.get()).isTrue();
    assertThat(contextCalled.get()).isFalse();
  }

  @Test
  public void decodeJob_routesMultiTransformationThroughSpiOnPureJvm_includingLegacyChildFallback() {
    final AtomicBoolean contextFreeStepRan = new AtomicBoolean(false);
    final AtomicBoolean legacyStepRan = new AtomicBoolean(false);

    class PrefixSpiTransformation
        implements Transformation<String>, ContextFreeTransformation<String> {
      @NonNull
      @Override
      public Resource<String> transform(
          @NonNull android.content.Context context,
          @NonNull Resource<String> resource,
          int outWidth,
          int outHeight) {
        throw new AssertionError("Legacy Context transform should not be called for SPI child");
      }

      @NonNull
      @Override
      public Resource<String> transform(
          @NonNull TransformServices services,
          @NonNull Resource<String> resource,
          int outWidth,
          int outHeight) {
        contextFreeStepRan.set(true);
        assertThat(services.getArrayPool()).isNotNull();
        return new SimpleResource<>(resource.get() + ":cf");
      }

      @Override
      public void updateDiskCacheKey(@NonNull MessageDigest messageDigest) {}
    }

    Transformation<String> legacyChild =
        new Transformation<String>() {
          @NonNull
          @Override
          public Resource<String> transform(
              @NonNull android.content.Context context,
              @NonNull Resource<String> resource,
              int outWidth,
              int outHeight) {
            legacyStepRan.set(true);
            assertThat(context).isNotNull();
            return new SimpleResource<>(resource.get() + ":legacy");
          }

          @Override
          public void updateDiskCacheKey(@NonNull MessageDigest messageDigest) {}
        };

    MultiTransformation<String> multi =
        new MultiTransformation<>(
            UnitTransformation.<String>get(), new PrefixSpiTransformation(), legacyChild);

    DecodeJobRunResult result =
        runDecodeJobOnPureJvm(
            GlideExperimentsTestUtil.empty(),
            new Options(),
            multi,
            /* customTransformServices= */ null);

    assertThat(result.failedException).isNull();
    assertThat(result.readyResource).isNotNull();
    assertThat(result.readyResource.get()).isEqualTo("decoded:pure-jvm:cf:legacy");
    assertThat(contextFreeStepRan.get()).isTrue();
    assertThat(legacyStepRan.get()).isTrue();
  }

  @Test
  public void decodeJob_fallsBackToLegacyContextTransformForExternalTransformations() {
    final AtomicBoolean legacyCalled = new AtomicBoolean(false);
    Transformation<String> externalLegacy =
        new Transformation<String>() {
          @NonNull
          @Override
          public Resource<String> transform(
              @NonNull android.content.Context context,
              @NonNull Resource<String> resource,
              int outWidth,
              int outHeight) {
            legacyCalled.set(true);
            assertThat(context).isNotNull();
            return new SimpleResource<>(resource.get() + ":external");
          }

          @Override
          public void updateDiskCacheKey(@NonNull MessageDigest messageDigest) {}
        };

    DecodeJobRunResult result =
        runDecodeJobOnPureJvm(GlideExperimentsTestUtil.empty(), new Options(), externalLegacy);

    assertThat(result.failedException).isNull();
    assertThat(result.readyResource).isNotNull();
    assertThat(result.readyResource.get()).isEqualTo("decoded:pure-jvm:external");
    assertThat(legacyCalled.get()).isTrue();
  }

  @Test
  public void sourceGenerator_cacheData_cleansUpRewinderOnDiskCacheSuccess() throws IOException {
    final File tempDir = Files.createTempDirectory("sg-cache-success").toFile();
    try {
      final File cachedFile = new File(tempDir, "cached.bin");
      final AtomicInteger poolGets = new AtomicInteger();
      final AtomicInteger poolPuts = new AtomicInteger();
      final ArrayPool arrayPool = newTrackingArrayPool(poolGets, poolPuts);
      final AtomicInteger rewinderCleanups = new AtomicInteger();
      final AtomicInteger fetcherCleanups = new AtomicInteger();

      Registry registry = new Registry();
      registry.append(InputStream.class, new StreamEncoder(arrayPool));
      final com.bumptech.glide.load.data.InputStreamRewinder.Factory delegate =
          new com.bumptech.glide.load.data.InputStreamRewinder.Factory(arrayPool);
      registry.register(
          new DataRewinder.Factory<InputStream>() {
            @NonNull
            @Override
            public DataRewinder<InputStream> build(@NonNull InputStream data) {
              final DataRewinder<InputStream> inner = delegate.build(data);
              return new DataRewinder<InputStream>() {
                @NonNull
                @Override
                public InputStream rewindAndGet() throws IOException {
                  return inner.rewindAndGet();
                }

                @Override
                public void cleanup() {
                  rewinderCleanups.incrementAndGet();
                  inner.cleanup();
                }
              };
            }

            @NonNull
            @Override
            public Class<InputStream> getDataClass() {
              return InputStream.class;
            }
          });
      registerConstantModelLoader(
          registry, File.class, String.class, "from-cache-file", DataSource.DATA_DISK_CACHE);
      registerStringDecoder(registry, /* rejectCorrupt= */ false);
      registerModelLoader(
          registry,
          String.class,
          InputStream.class,
          new SimpleDataFetcher<>(
              InputStream.class,
              DataSource.REMOTE,
              () -> new ByteArrayInputStream("payload-bytes".getBytes(StandardCharsets.UTF_8)),
              fetcherCleanups,
              null));

      final AtomicBoolean hasCachedFile = new AtomicBoolean(false);
      DiskCache diskCache =
          new DiskCache() {
            @Nullable
            @Override
            public File get(Key key) {
              return hasCachedFile.get() ? cachedFile : null;
            }

            @Override
            public void put(Key key, Writer writer) {
              if (writer.write(cachedFile)) {
                hasCachedFile.set(true);
              }
            }

            @Override
            public void delete(Key key) {}

            @Override
            public void clear() {}
          };

      DecodeHelper<String> helper = newDecodeHelper(registry, diskCache, DiskCacheStrategy.DATA);
      final AtomicReference<Object> readyData = new AtomicReference<>();
      final AtomicInteger reschedules = new AtomicInteger();
      SourceGenerator generator =
          new SourceGenerator(
              helper,
              new DataFetcherGenerator.FetcherReadyCallback() {
                @Override
                public void reschedule() {
                  reschedules.incrementAndGet();
                }

                @Override
                public void onDataFetcherReady(
                    Key sourceKey,
                    @Nullable Object data,
                    DataFetcher<?> fetcher,
                    DataSource dataSource,
                    Key attemptedKey) {
                  readyData.set(data);
                }

                @Override
                public void onDataFetcherFailed(
                    Key attemptedKey, Exception e, DataFetcher<?> fetcher, DataSource dataSource) {}
              });

      assertThat(generator.startNext()).isTrue();
      assertThat(reschedules.get()).isEqualTo(1);
      assertThat(generator.startNext()).isTrue();
      assertThat(rewinderCleanups.get()).isEqualTo(1);
      assertThat(fetcherCleanups.get()).isEqualTo(1);
      assertThat(readyData.get()).isEqualTo("from-cache-file");
      assertThat(poolGets.get()).isGreaterThan(0);
      assertThat(poolPuts.get()).isEqualTo(poolGets.get());
    } finally {
      deleteRecursively(tempDir);
    }
  }

  @Test
  public void sourceGenerator_cacheData_cleansUpRewinderAndFetcherWhenSecondRewindFails() {
    verifySourceGeneratorFallbackRewinder(
        /* failSecondRewind= */ true,
        /* expectedStartResult= */ false,
        /* expectedReadyData= */ null,
        /* expectedFetcherCleanups= */ 1);
  }

  @Test
  public void sourceGenerator_cacheData_cleansUpRewinderOnFallbackDirectDecodeSuccess() {
    verifySourceGeneratorFallbackRewinder(
        /* failSecondRewind= */ false,
        /* expectedStartResult= */ true,
        /* expectedReadyData= */ "fallback-data",
        /* expectedFetcherCleanups= */ 0);
  }

  private static void verifySourceGeneratorFallbackRewinder(
      boolean failSecondRewind,
      boolean expectedStartResult,
      @Nullable String expectedReadyData,
      int expectedFetcherCleanups) {
    final AtomicInteger rewinderCleanups = new AtomicInteger();
    final AtomicInteger fetcherCleanups = new AtomicInteger();
    final AtomicInteger rewindCalls = new AtomicInteger();
    final AtomicReference<Object> readyData = new AtomicReference<>();

    Registry registry = new Registry();
    registry.append(String.class, (data, file, options) -> false);
    registry.register(
        new DataRewinder.Factory<String>() {
          @NonNull
          @Override
          public DataRewinder<String> build(@NonNull final String data) {
            return new DataRewinder<String>() {
              @NonNull
              @Override
              public String rewindAndGet() throws IOException {
                if (failSecondRewind && rewindCalls.incrementAndGet() > 1) {
                  throw new IOException("mark invalidated");
                }
                return data;
              }

              @Override
              public void cleanup() {
                rewinderCleanups.incrementAndGet();
              }
            };
          }

          @NonNull
          @Override
          public Class<String> getDataClass() {
            return String.class;
          }
        });
    registerModelLoader(
        registry,
        String.class,
        String.class,
        new SimpleDataFetcher<>(
            String.class, DataSource.REMOTE, () -> "fallback-data", fetcherCleanups, null));

    DecodeHelper<String> helper =
        newDecodeHelper(registry, new DiskCacheAdapter(), DiskCacheStrategy.DATA);
    SourceGenerator generator =
        new SourceGenerator(
            helper,
            new DataFetcherGenerator.FetcherReadyCallback() {
              @Override
              public void reschedule() {}

              @Override
              public void onDataFetcherReady(
                  Key sourceKey,
                  @Nullable Object data,
                  DataFetcher<?> fetcher,
                  DataSource dataSource,
                  Key attemptedKey) {
                readyData.set(data);
              }

              @Override
              public void onDataFetcherFailed(
                  Key attemptedKey, Exception e, DataFetcher<?> fetcher, DataSource dataSource) {}
            });

    assertThat(generator.startNext()).isTrue();
    assertThat(generator.startNext()).isEqualTo(expectedStartResult);
    assertThat(readyData.get()).isEqualTo(expectedReadyData);
    assertThat(rewinderCleanups.get()).isEqualTo(1);
    assertThat(fetcherCleanups.get()).isEqualTo(expectedFetcherCleanups);
  }

  @Test
  public void decodeJob_cancelBetweenSourceRescheduleAndRun_cleansUpFetcher() {
    verifyDecodeJobSourceCancelCleanup(/* cancelBeforeDataReady= */ false);
  }

  @Test
  public void decodeJob_cancelBeforeAsyncDataReady_cleansUpFetcherAfterReschedule() {
    verifyDecodeJobSourceCancelCleanup(/* cancelBeforeDataReady= */ true);
  }

  private static void verifyDecodeJobSourceCancelCleanup(boolean cancelBeforeDataReady) {
    final AtomicInteger cancelCalls = new AtomicInteger();
    final AtomicInteger cleanupCalls = new AtomicInteger();
    final AtomicInteger encoderCalls = new AtomicInteger();
    final AtomicReference<DataFetcher.DataCallback<? super String>> pendingCallback =
        new AtomicReference<>();

    Registry registry = new Registry();
    registry.append(
        String.class,
        (data, file, options) -> {
          encoderCalls.incrementAndGet();
          return true;
        });
    registerModelLoader(
        registry,
        String.class,
        String.class,
        new DataFetcher<String>() {
          @Override
          public void loadData(
              @NonNull Priority priority, @NonNull DataCallback<? super String> callback) {
            pendingCallback.set(callback);
          }

          @Override
          public void cleanup() {
            cleanupCalls.incrementAndGet();
          }

          @Override
          public void cancel() {
            cancelCalls.incrementAndGet();
          }

          @NonNull
          @Override
          public Class<String> getDataClass() {
            return String.class;
          }

          @NonNull
          @Override
          public DataSource getDataSource() {
            return DataSource.REMOTE;
          }
        });
    registerStringDecoder(registry, /* rejectCorrupt= */ false);

    final DecodeJobRunResult runResult = new DecodeJobRunResult();
    final List<DecodeJob<?>> rescheduledJobs = new ArrayList<>();
    DecodeJob<String> job =
        acquireAndInitDecodeJob(
            registry,
            GlideExperimentsTestUtil.empty(),
            new DiskCacheAdapter(),
            "async-source",
            new Options(),
            DiskCacheStrategy.DATA,
            /* onlyRetrieveFromCache= */ false,
            runResult,
            rescheduledJobs,
            null);

    // Initial run schedules Stage.SOURCE -> SourceGenerator starts async fetcher.
    job.run();
    assertThat(rescheduledJobs).hasSize(1);
    rescheduledJobs.remove(0).run();
    assertThat(pendingCallback.get()).isNotNull();
    assertThat(cleanupCalls.get()).isEqualTo(0);

    if (cancelBeforeDataReady) {
      job.cancel();
      assertThat(cancelCalls.get()).isEqualTo(1);
      // cancel() runs on main thread and must not invoke blocking cleanup() directly.
      assertThat(cleanupCalls.get()).isEqualTo(0);
      pendingCallback.get().onDataReady("open-stream");
    } else {
      pendingCallback.get().onDataReady("open-stream");
      assertThat(rescheduledJobs).hasSize(1);
      job.cancel();
      assertThat(cancelCalls.get()).isEqualTo(1);
      assertThat(cleanupCalls.get()).isEqualTo(0);
    }

    assertThat(rescheduledJobs).hasSize(1);
    rescheduledJobs.remove(0).run();

    assertThat(cleanupCalls.get()).isEqualTo(1);
    assertThat(encoderCalls.get()).isEqualTo(0);
    assertThat(runResult.readyResource).isNull();
    assertThat(runResult.failedException).isNotNull();
  }

  @Test
  public void decodeJob_reschedulingFromDataCacheToSource_restoresThreadPriorityBeforeReschedule()
      throws IOException {
    final File tempDir = Files.createTempDirectory("dj-priority-reschedule").toFile();
    try {
      final File cachedFile = new File(tempDir, "cached.bin");
      assertThat(cachedFile.createNewFile()).isTrue();
      final List<Integer> priorities = recordThreadPriorities();
      final List<Integer> observedPrioritiesAtReschedule = new ArrayList<>();

      Registry registry = new Registry();
      registerConstantModelLoader(
          registry, File.class, String.class, "corrupt-cached-payload", DataSource.DATA_DISK_CACHE);
      registerConstantModelLoader(
          registry, String.class, String.class, "fresh-source-payload", DataSource.LOCAL);
      registerStringRewinder(registry);
      registerStringDecoder(registry, /* rejectCorrupt= */ true);
      registry.append(
          String.class,
          new ResourceEncoder<String>() {
            @NonNull
            @Override
            public EncodeStrategy getEncodeStrategy(@NonNull Options options) {
              return EncodeStrategy.TRANSFORMED;
            }

            @Override
            public boolean encode(
                @NonNull Resource<String> data, @NonNull File file, @NonNull Options options) {
              return true;
            }
          });

      DiskCache diskCache =
          new DiskCache() {
            @Override
            public File get(Key key) {
              return key instanceof DataCacheKey ? cachedFile : null;
            }

            @Override
            public void put(Key key, Writer writer) {}

            @Override
            public void delete(Key key) {}

            @Override
            public void clear() {}
          };

      final DecodeJobRunResult runResult = new DecodeJobRunResult();
      final List<DecodeJob<?>> rescheduledJobs = new ArrayList<>();
      Options options = new Options();
      options.set(DecodeJob.GLIDE_THREAD_PRIORITY_OVERRIDE, () -> 5);

      DecodeJob<String> job =
          acquireAndInitDecodeJob(
              registry,
              GlideExperimentsTestUtil.withExperiment(new OverrideGlideThreadPriority()),
              diskCache,
              "cache-then-source",
              options,
              DiskCacheStrategy.ALL,
              /* onlyRetrieveFromCache= */ false,
              runResult,
              rescheduledJobs,
              () -> observedPrioritiesAtReschedule.addAll(priorities));

      job.run();
      assertThat(observedPrioritiesAtReschedule)
          .containsExactly(5, GlideExecutor.DEFAULT_PRIORITY)
          .inOrder();
      assertThat(rescheduledJobs).hasSize(1);
      rescheduledJobs.remove(0).run();
      assertThat(runResult.readyResource).isNotNull();
      assertThat(runResult.readyResource.get()).isEqualTo("decoded:fresh-source-payload");
      assertThat(priorities)
          .containsExactly(5, GlideExecutor.DEFAULT_PRIORITY, 5, GlideExecutor.DEFAULT_PRIORITY)
          .inOrder();
    } finally {
      deleteRecursively(tempDir);
    }
  }

  @Test
  public void decodeJob_throwingInEncodeStage_restoresThreadPriorityOnce() {
    final List<Integer> priorities = recordThreadPriorities();

    Options options = new Options();
    options.set(DecodeJob.GLIDE_THREAD_PRIORITY_OVERRIDE, () -> 5);

    ResourceEncoder<String> throwingEncoder =
        new ResourceEncoder<String>() {
          @NonNull
          @Override
          public EncodeStrategy getEncodeStrategy(@NonNull Options opts) {
            return EncodeStrategy.TRANSFORMED;
          }

          @Override
          public boolean encode(
              @NonNull Resource<String> data, @NonNull File file, @NonNull Options opts) {
            throw new IllegalStateException("encode boom");
          }
        };

    Throwable thrown = null;
    try {
      runDecodeJobOnPureJvm(
          GlideExperimentsTestUtil.withExperiment(new OverrideGlideThreadPriority()),
          options,
          UnitTransformation.<String>get(),
          /* customTransformServices= */ null,
          DiskCacheStrategy.RESOURCE,
          /* onlyRetrieveFromCache= */ false,
          throwingEncoder);
    } catch (IllegalStateException expected) {
      thrown = expected;
    }

    assertThat(thrown).hasMessageThat().isEqualTo("encode boom");
    assertThat(priorities).containsExactly(5, GlideExecutor.DEFAULT_PRIORITY).inOrder();
  }

  @Test
  public void decodeJob_unchangedOrUnusedThreadPriority_skipsRedundantSetPriorityCalls() {
    final List<Integer> priorities = recordThreadPriorities();

    Options sameAsDefaultOptions = new Options();
    sameAsDefaultOptions.set(
        DecodeJob.GLIDE_THREAD_PRIORITY_OVERRIDE, () -> GlideExecutor.DEFAULT_PRIORITY);
    DecodeJobRunResult samePriorityResult =
        runDecodeJobOnPureJvm(
            GlideExperimentsTestUtil.withExperiment(new OverrideGlideThreadPriority()),
            sameAsDefaultOptions,
            UnitTransformation.<String>get());
    assertThat(samePriorityResult.readyResource).isNotNull();
    assertThat(priorities).isEmpty();

    final AtomicInteger supplierCalls = new AtomicInteger();
    Options neverDecodedOptions = new Options();
    neverDecodedOptions.set(
        DecodeJob.GLIDE_THREAD_PRIORITY_OVERRIDE,
        () -> {
          supplierCalls.incrementAndGet();
          return 5;
        });
    DecodeJobRunResult cacheMissResult =
        runDecodeJobOnPureJvm(
            GlideExperimentsTestUtil.withExperiment(new OverrideGlideThreadPriority()),
            neverDecodedOptions,
            UnitTransformation.<String>get(),
            /* customTransformServices= */ null,
            DiskCacheStrategy.NONE,
            /* onlyRetrieveFromCache= */ true,
            /* resourceEncoder= */ null);
    assertThat(cacheMissResult.failedException).isNotNull();
    assertThat(supplierCalls.get()).isEqualTo(0);
    assertThat(priorities).isEmpty();
  }

  private static List<Integer> recordThreadPriorities() {
    final List<Integer> priorities = new ArrayList<>();
    ThreadPriorityController.setBackend(
        new ThreadPriorityController.Backend() {
          @Override
          public void setThreadPriority(int priority) {
            priorities.add(priority);
          }

          @Override
          public void setCurrentThreadPriority(int priority) {
            priorities.add(priority);
          }
        });
    return priorities;
  }

  private static ArrayPool newTrackingArrayPool(
      final AtomicInteger gets, final AtomicInteger puts) {
    final LruArrayPool delegate = new LruArrayPool();
    return new ArrayPool() {
      @Override
      public <T> void put(T array, Class<T> arrayClass) {
        puts.incrementAndGet();
        delegate.put(array);
      }

      @Override
      public <T> void put(T array) {
        puts.incrementAndGet();
        delegate.put(array);
      }

      @Override
      public <T> T get(int size, Class<T> arrayClass) {
        gets.incrementAndGet();
        return delegate.get(size, arrayClass);
      }

      @Override
      public <T> T getExact(int size, Class<T> arrayClass) {
        gets.incrementAndGet();
        return delegate.getExact(size, arrayClass);
      }

      @Override
      public void clearMemory() {
        delegate.clearMemory();
      }

      @Override
      public void trimMemory(int level) {
        delegate.trimMemory(level);
      }
    };
  }

  private static <M, D> void registerConstantModelLoader(
      Registry registry,
      Class<M> modelClass,
      Class<D> dataClass,
      final D result,
      DataSource dataSource) {
    registerModelLoader(
        registry,
        modelClass,
        dataClass,
        new SimpleDataFetcher<>(dataClass, dataSource, () -> result, null, null));
  }

  private static <M, D> void registerModelLoader(
      Registry registry, Class<M> modelClass, Class<D> dataClass, final DataFetcher<D> fetcher) {
    registry.append(
        modelClass,
        dataClass,
        new ModelLoaderFactory<M, D>() {
          @NonNull
          @Override
          public ModelLoader<M, D> build(@NonNull MultiModelLoaderFactory multiFactory) {
            return new ModelLoader<M, D>() {
              @Override
              public LoadData<D> buildLoadData(
                  @NonNull M model, int width, int height, @NonNull Options options) {
                return new LoadData<>(new ObjectKey(model), fetcher);
              }

              @Override
              public boolean handles(@NonNull M model) {
                return true;
              }
            };
          }

          @Override
          public void teardown() {}
        });
  }

  private static void registerStringRewinder(Registry registry) {
    registry.register(
        new DataRewinder.Factory<String>() {
          @NonNull
          @Override
          public DataRewinder<String> build(@NonNull final String data) {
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
  }

  private static void registerStringDecoder(Registry registry, final boolean rejectCorrupt) {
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
            if (rejectCorrupt && "corrupt-cached-payload".equals(source)) {
              return null;
            }
            return new SimpleResource<>("decoded:" + source);
          }
        });
  }

  private static DecodeJob<String> acquireAndInitDecodeJob(
      Registry registry,
      GlideExperiments experiments,
      final DiskCache diskCache,
      String model,
      Options options,
      DiskCacheStrategy diskCacheStrategy,
      boolean onlyRetrieveFromCache,
      final DecodeJobRunResult runResult,
      final List<DecodeJob<?>> rescheduledJobs,
      @Nullable final Runnable onReschedule) {
    GlideContext glideContext = mock(GlideContext.class);
    when(glideContext.getRegistry()).thenReturn(registry);
    when(glideContext.getArrayPool()).thenReturn(new LruArrayPool());
    when(glideContext.getExperiments()).thenReturn(experiments);

    DecodeJob.DiskCacheProvider diskCacheProvider = () -> diskCache;
    final AtomicReference<GlidePool<DecodeJob<?>>> poolRef = new AtomicReference<>();
    GlidePool<DecodeJob<?>> pool =
        FactoryPools.threadSafeGlidePool(
            1, () -> new DecodeJob<>(diskCacheProvider, poolRef.get()));
    poolRef.set(pool);

    @SuppressWarnings("unchecked")
    DecodeJob<String> job = (DecodeJob<String>) pool.acquire();
    assertThat(job).isNotNull();
    job.init(
        glideContext,
        newEngineKey(model),
        model,
        new ObjectKey("sig"),
        10,
        10,
        String.class,
        String.class,
        Collections.<Class<?>, Transformation<?>>singletonMap(
            String.class, UnitTransformation.<String>get()),
        options,
        diskCacheStrategy,
        /* isTransformationRequired= */ false,
        /* isScaleOnlyOrNoTransform= */ false,
        onlyRetrieveFromCache,
        new DecodeJob.Callback<String>() {
          @Override
          public void onResourceReady(
              Resource<String> resource,
              DataSource dataSource,
              boolean isLoadedFromAlternateCacheKey) {
            runResult.readyResource = resource;
          }

          @Override
          public void onLoadFailed(GlideException e) {
            runResult.failedException = e;
          }

          @Override
          public void reschedule(DecodeJob<?> rescheduled) {
            if (onReschedule != null) {
              onReschedule.run();
            }
            rescheduledJobs.add(rescheduled);
          }
        },
        Priority.NORMAL,
        /* creationOrder= */ 0);
    return job;
  }

  private static DecodeHelper<String> newDecodeHelper(
      Registry registry, final DiskCache diskCache, DiskCacheStrategy diskCacheStrategy) {
    GlideContext glideContext = mock(GlideContext.class);
    when(glideContext.getRegistry()).thenReturn(registry);
    when(glideContext.getArrayPool()).thenReturn(new LruArrayPool());
    when(glideContext.getExperiments()).thenReturn(GlideExperimentsTestUtil.empty());

    DecodeHelper<String> helper = new DecodeHelper<>();
    helper.init(
        glideContext,
        "pure-jvm",
        new ObjectKey("sig"),
        10,
        10,
        String.class,
        String.class,
        Collections.<Class<?>, Transformation<?>>singletonMap(
            String.class, UnitTransformation.<String>get()),
        new Options(),
        diskCacheStrategy,
        () -> diskCache,
        /* isTransformationRequired= */ false,
        /* isScaleOnlyOrNoTransform= */ false,
        Priority.NORMAL);
    return helper;
  }

  private static void deleteRecursively(File file) {
    File[] children = file.listFiles();
    if (children != null) {
      for (File child : children) {
        deleteRecursively(child);
      }
    }
    file.delete();
  }

  private static final class SimpleDataFetcher<T> implements DataFetcher<T> {
    private final Class<T> dataClass;
    private final DataSource dataSource;
    private final Supplier<T> supplier;
    @Nullable private final AtomicInteger cleanupCalls;
    @Nullable private final AtomicInteger cancelCalls;

    SimpleDataFetcher(
        Class<T> dataClass,
        DataSource dataSource,
        Supplier<T> supplier,
        @Nullable AtomicInteger cleanupCalls,
        @Nullable AtomicInteger cancelCalls) {
      this.dataClass = dataClass;
      this.dataSource = dataSource;
      this.supplier = supplier;
      this.cleanupCalls = cleanupCalls;
      this.cancelCalls = cancelCalls;
    }

    @Override
    public void loadData(@NonNull Priority priority, @NonNull DataCallback<? super T> callback) {
      callback.onDataReady(supplier.get());
    }

    @Override
    public void cleanup() {
      if (cleanupCalls != null) {
        cleanupCalls.incrementAndGet();
      }
    }

    @Override
    public void cancel() {
      if (cancelCalls != null) {
        cancelCalls.incrementAndGet();
      }
    }

    @NonNull
    @Override
    public Class<T> getDataClass() {
      return dataClass;
    }

    @NonNull
    @Override
    public DataSource getDataSource() {
      return dataSource;
    }
  }

  private void verifyDecodeJobPriorityFailureFallback(final RuntimeException failureToThrow) {
    RecordingLogger logger = new RecordingLogger(/* loggable= */ true);
    GlideLogger.setBackend(logger);

    final AtomicInteger attempts = new AtomicInteger();
    ThreadPriorityController.setBackend(
        new ThreadPriorityController.Backend() {
          @Override
          public void setThreadPriority(int priority) {
            attempts.incrementAndGet();
            throw failureToThrow;
          }

          @Override
          public void setCurrentThreadPriority(int priority) {
            attempts.incrementAndGet();
            throw failureToThrow;
          }
        });

    final AtomicInteger supplierCalls = new AtomicInteger();
    Options options = new Options();
    options.set(
        DecodeJob.GLIDE_THREAD_PRIORITY_OVERRIDE,
        new Supplier<Integer>() {
          @Override
          public Integer get() {
            supplierCalls.incrementAndGet();
            return -20;
          }
        });

    DecodeJobRunResult result =
        runDecodeJobOnPureJvm(
            GlideExperimentsTestUtil.withExperiment(new OverrideGlideThreadPriority()),
            options,
            /* transformation= */ UnitTransformation.get());

    assertThat(result.failedException).isNull();
    assertThat(result.readyResource).isNotNull();
    // Only attempted once in decodeFromRetrievedData; override cleared so restoreThreadPriority
    // does not call setCurrentThreadPriority again.
    assertThat(attempts.get()).isEqualTo(1);
    int priorityFailureLogs = 0;
    for (String entry : logger.entries) {
      if (entry.equals(
          "V/DecodeJob:Failed to set thread priority; using default priority for any subsequent"
              + " jobs.:"
              + failureToThrow.getMessage())) {
        priorityFailureLogs++;
      }
    }
    assertThat(priorityFailureLogs).isEqualTo(1);
  }

  private static DecodeJobRunResult runDecodeJobOnPureJvm(
      GlideExperiments experiments, Options options, Transformation<String> transformation) {
    return runDecodeJobOnPureJvm(
        experiments, options, transformation, /* customTransformServices= */ null);
  }

  private static DecodeJobRunResult runDecodeJobOnPureJvm(
      GlideExperiments experiments,
      Options options,
      Transformation<String> transformation,
      @Nullable TransformServices customTransformServices) {
    return runDecodeJobOnPureJvm(
        experiments,
        options,
        transformation,
        customTransformServices,
        DiskCacheStrategy.NONE,
        /* onlyRetrieveFromCache= */ false,
        /* resourceEncoder= */ null);
  }

  private static DecodeJobRunResult runDecodeJobOnPureJvm(
      GlideExperiments experiments,
      Options options,
      Transformation<String> transformation,
      @Nullable TransformServices customTransformServices,
      DiskCacheStrategy diskCacheStrategy,
      boolean onlyRetrieveFromCache,
      @Nullable ResourceEncoder<String> resourceEncoder) {
    Registry registry = new Registry();
    if (resourceEncoder != null) {
      registry.append(String.class, resourceEncoder);
    }
    registry.append(
        String.class,
        String.class,
        new ModelLoaderFactory<String, String>() {
          @NonNull
          @Override
          public ModelLoader<String, String> build(@NonNull MultiModelLoaderFactory multiFactory) {
            return new ModelLoader<String, String>() {
              @Nullable
              @Override
              public LoadData<String> buildLoadData(
                  @NonNull final String model, int width, int height, @NonNull Options opts) {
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
          public DataRewinder<String> build(@NonNull final String data) {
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
        new com.bumptech.glide.load.ResourceDecoder<String, String>() {
          @Override
          public boolean handles(@NonNull String source, @NonNull Options opts) {
            return true;
          }

          @NonNull
          @Override
          public Resource<String> decode(
              @NonNull String source, int width, int height, @NonNull Options opts) {
            return new SimpleResource<>("decoded:" + source);
          }
        });

    GlideContext glideContext = mock(GlideContext.class);
    when(glideContext.getRegistry()).thenReturn(registry);
    when(glideContext.getArrayPool()).thenReturn(new LruArrayPool());
    when(glideContext.getExperiments()).thenReturn(experiments);
    if (customTransformServices != null) {
      when(glideContext.getTransformServices()).thenReturn(customTransformServices);
    }

    DecodeJob.DiskCacheProvider diskCacheProvider =
        new DecodeJob.DiskCacheProvider() {
          private final DiskCache adapter =
              resourceEncoder == null
                  ? new DiskCacheAdapter()
                  : new DiskCache() {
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

          @Override
          public DiskCache getDiskCache() {
            return adapter;
          }
        };
    final AtomicReference<GlidePool<DecodeJob<?>>> poolRef = new AtomicReference<>();
    GlidePool<DecodeJob<?>> pool =
        FactoryPools.threadSafeGlidePool(
            1,
            new FactoryPools.Factory<DecodeJob<?>>() {
              @Override
              public DecodeJob<?> create() {
                return new DecodeJob<>(diskCacheProvider, poolRef.get());
              }
            });
    poolRef.set(pool);

    final DecodeJobRunResult runResult = new DecodeJobRunResult();
    DecodeJob.Callback<String> callback =
        new DecodeJob.Callback<String>() {
          @Override
          public void onResourceReady(
              Resource<String> resource,
              DataSource dataSource,
              boolean isLoadedFromAlternateCacheKey) {
            runResult.readyResource = resource;
          }

          @Override
          public void onLoadFailed(GlideException e) {
            runResult.failedException = e;
          }

          @Override
          public void reschedule(DecodeJob<?> job) {
            job.run();
          }
        };

    @SuppressWarnings("unchecked")
    DecodeJob<String> job = (DecodeJob<String>) pool.acquire();
    assertThat(job).isNotNull();

    Map<Class<?>, Transformation<?>> transformations =
        Collections.<Class<?>, Transformation<?>>singletonMap(String.class, transformation);
    job.init(
        glideContext,
        newEngineKey("pure-jvm"),
        "pure-jvm",
        new ObjectKey("sig"),
        10,
        10,
        String.class,
        String.class,
        transformations,
        options,
        diskCacheStrategy,
        /* isTransformationRequired= */ false,
        /* isScaleOnlyOrNoTransform= */ false,
        onlyRetrieveFromCache,
        callback,
        Priority.NORMAL,
        /* creationOrder= */ 0);

    job.run();
    return runResult;
  }

  private static EngineKey newEngineKey(String model) {
    return new EngineKeyFactory()
        .buildKey(
            model,
            new ObjectKey("sig"),
            10,
            10,
            String.class,
            String.class,
            Collections.emptyMap(),
            new Options());
  }

  private static final class DecodeJobRunResult {
    @Nullable Resource<String> readyResource;
    @Nullable GlideException failedException;
  }

  private static final class CaptureCallback implements ResourceCallback {
    @Nullable Resource<?> lastResource;
    @Nullable DataSource lastDataSource;

    @Override
    public void onResourceReady(
        Resource<?> resource, DataSource dataSource, boolean isLoadedFromAlternateCacheKey) {
      lastResource = resource;
      lastDataSource = dataSource;
    }

    @Override
    public void onLoadFailed(GlideException e) {
      throw new AssertionError("Unexpected load failure", e);
    }

    @Override
    public Object getLock() {
      return this;
    }
  }

  private static final class RecordingLogger implements GlideLogger.Backend {
    final List<String> entries = Collections.synchronizedList(new ArrayList<>());
    private final boolean loggable;

    RecordingLogger(boolean loggable) {
      this.loggable = loggable;
    }

    @Override
    public boolean isLoggable(@NonNull String tag, int level) {
      return loggable;
    }

    @Override
    public void v(@NonNull String tag, @NonNull String message) {
      record("V", tag, message, null);
    }

    @Override
    public void v(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable) {
      record("V", tag, message, throwable);
    }

    @Override
    public void d(@NonNull String tag, @NonNull String message) {
      record("D", tag, message, null);
    }

    @Override
    public void d(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable) {
      record("D", tag, message, throwable);
    }

    @Override
    public void i(@NonNull String tag, @NonNull String message) {
      record("I", tag, message, null);
    }

    @Override
    public void i(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable) {
      record("I", tag, message, throwable);
    }

    @Override
    public void w(@NonNull String tag, @NonNull String message) {
      record("W", tag, message, null);
    }

    @Override
    public void w(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable) {
      record("W", tag, message, throwable);
    }

    @Override
    public void e(@NonNull String tag, @NonNull String message) {
      record("E", tag, message, null);
    }

    @Override
    public void e(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable) {
      record("E", tag, message, throwable);
    }

    private void record(String level, String tag, String message, @Nullable Throwable tr) {
      entries.add(
          level + "/" + tag + ":" + message + ":" + (tr == null ? "null" : tr.getMessage()));
    }
  }
}
