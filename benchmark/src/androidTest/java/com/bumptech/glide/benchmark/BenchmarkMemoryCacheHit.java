package com.bumptech.glide.benchmark;

import android.app.Application;
import android.graphics.Bitmap;
import android.util.Log;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.benchmark.BenchmarkState;
import androidx.benchmark.junit4.BenchmarkRule;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.bumptech.glide.Glide;
import com.bumptech.glide.GlideBenchmarkContextHelper;
import com.bumptech.glide.GlideContext;
import com.bumptech.glide.Priority;
import com.bumptech.glide.Registry;
import com.bumptech.glide.TransitionOptions;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.Key;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.Transformation;
import com.bumptech.glide.load.engine.DiskCacheStrategy;
import com.bumptech.glide.load.engine.Engine;
import com.bumptech.glide.load.engine.EngineBenchmarkSupport;
import com.bumptech.glide.load.engine.GlideException;
import com.bumptech.glide.load.engine.Resource;
import com.bumptech.glide.load.engine.bitmap_recycle.LruArrayPool;
import com.bumptech.glide.load.engine.cache.DiskCacheAdapter;
import com.bumptech.glide.load.engine.cache.LruResourceCache;
import com.bumptech.glide.load.engine.executor.GlideExecutor;
import com.bumptech.glide.request.RequestListener;
import com.bumptech.glide.request.RequestOptions;
import com.bumptech.glide.request.ResourceCallback;
import com.bumptech.glide.request.target.ImageViewTargetFactory;
import com.bumptech.glide.signature.EmptySignature;
import com.bumptech.glide.signature.ObjectKey;
import com.bumptech.glide.util.Executors;
import com.bumptech.glide.util.GlideSuppliers;
import com.bumptech.glide.util.GlideSuppliers.GlideSupplier;
import com.google.common.base.Preconditions;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.Executor;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Microbenchmarks for Glide's in-memory cache hit hot paths: {@link Engine} active resources,
 * {@link Engine} {@link LruResourceCache} memory cache hits, and direct {@link LruResourceCache}
 * lookups.
 */
@RunWith(AndroidJUnit4.class)
public class BenchmarkMemoryCacheHit {
  private static final long MEMORY_CACHE_SIZE_BYTES = 16L * 1024L * 1024L;
  private static final int RESOURCE_WIDTH = 128;
  private static final int RESOURCE_HEIGHT = 128;
  private static final int ACTIVE_RELEASE_BATCH_SIZE = 1024;
  private static final int CACHE_BATCH_SIZE = 128;

  private final Application app = ApplicationProvider.getApplicationContext();
  @Rule public final BenchmarkRule benchmarkRule = new BenchmarkRule();

  private LruResourceCache memoryCache;
  private Engine engine;
  private GlideContext glideContext;
  private Bitmap bitmap;
  private Resource<Bitmap> bitmapResource;

  private final Key signature = EmptySignature.obtain();
  private final Map<Class<?>, Transformation<?>> transformations = Collections.emptyMap();
  private final Options options = new Options();
  private final Executor directExecutor = Executors.directExecutor();
  private final CapturingResourceCallback callback = new CapturingResourceCallback();

  @Before
  public void setUp() {
    memoryCache = new LruResourceCache(MEMORY_CACHE_SIZE_BYTES);
    engine =
        new Engine(
            memoryCache,
            new DiskCacheAdapter.Factory(),
            GlideExecutor.newDiskCacheExecutor(),
            GlideExecutor.newSourceExecutor(),
            GlideExecutor.newUnlimitedSourceExecutor(),
            GlideExecutor.newAnimationExecutor(),
            /* isActiveResourceRetentionAllowed= */ true);
    glideContext =
        new GlideContext(
            app,
            new LruArrayPool(),
            GlideSuppliers.memorize(
                new GlideSupplier<Registry>() {
                  @Override
                  public Registry get() {
                    return new Registry();
                  }
                }),
            new ImageViewTargetFactory(),
            new Glide.RequestOptionsFactory() {
              @NonNull
              @Override
              public RequestOptions build() {
                return new RequestOptions();
              }
            },
            Collections.<Class<?>, TransitionOptions<?, ?>>emptyMap(),
            Collections.<RequestListener<Object>>emptyList(),
            engine,
            GlideBenchmarkContextHelper.emptyExperiments(),
            Log.ERROR);
    bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888);
    bitmapResource = new NonRecyclingBitmapResource(bitmap);
  }

  @After
  public void tearDown() {
    if (engine != null) {
      engine.shutdown();
    }
    if (memoryCache != null) {
      memoryCache.clearMemory();
    }
    if (bitmap != null && !bitmap.isRecycled()) {
      bitmap.recycle();
    }
  }

  @Test
  public void engineActiveResourceHit() {
    final Object model = "benchmark-active-resource-model";
    EngineBenchmarkSupport.seedMemoryCache(
        engine,
        memoryCache,
        model,
        signature,
        RESOURCE_WIDTH,
        RESOURCE_HEIGHT,
        Bitmap.class,
        Bitmap.class,
        transformations,
        options,
        bitmapResource);

    // Promote entry from LruResourceCache into ActiveResources and keep it strongly referenced.
    Engine.LoadStatus warmupStatus = loadFromEngine(model);
    Preconditions.checkState(warmupStatus == null, "Expected synchronous cache hit during warmup");
    Preconditions.checkState(callback.lastDataSource == DataSource.MEMORY_CACHE);
    Preconditions.checkState(memoryCache.getCurrentSize() == 0);
    final Resource<?> activeHold = Preconditions.checkNotNull(callback.lastResource);

    int pendingReleases = 0;
    try {
      BenchmarkState state = benchmarkRule.getState();
      while (state.keepRunning()) {
        loadFromEngine(model);
        pendingReleases++;
        if (pendingReleases == ACTIVE_RELEASE_BATCH_SIZE) {
          state.pauseTiming();
          for (int i = 0; i < pendingReleases; i++) {
            engine.release(activeHold);
          }
          pendingReleases = 0;
          state.resumeTiming();
        }
      }
    } finally {
      for (int i = 0; i < pendingReleases; i++) {
        engine.release(activeHold);
      }
      engine.release(activeHold);
    }
  }

  @Test
  public void engineMemoryCacheHit() {
    final String[] models = new String[CACHE_BATCH_SIZE];
    final Resource<?>[] acquiredBatch = new Resource<?>[CACHE_BATCH_SIZE];
    for (int i = 0; i < CACHE_BATCH_SIZE; i++) {
      models[i] = "benchmark-memory-cache-model-" + i;
      EngineBenchmarkSupport.seedMemoryCache(
          engine,
          memoryCache,
          models[i],
          signature,
          RESOURCE_WIDTH,
          RESOURCE_HEIGHT,
          Bitmap.class,
          Bitmap.class,
          transformations,
          options,
          bitmapResource);
    }

    // Verify a genuine LruResourceCache hit + release cycle before measuring.
    final long expectedWarmCacheSize = memoryCache.getCurrentSize();
    Preconditions.checkState(expectedWarmCacheSize > 0);
    Engine.LoadStatus warmupStatus = loadFromEngine(models[0]);
    Preconditions.checkState(warmupStatus == null, "Expected synchronous memory cache hit");
    Preconditions.checkState(callback.lastDataSource == DataSource.MEMORY_CACHE);
    Preconditions.checkState(memoryCache.getCurrentSize() < expectedWarmCacheSize);
    engine.release(Preconditions.checkNotNull(callback.lastResource));
    Preconditions.checkState(memoryCache.getCurrentSize() == expectedWarmCacheSize);

    int index = 0;
    try {
      BenchmarkState state = benchmarkRule.getState();
      while (state.keepRunning()) {
        loadFromEngine(models[index]);
        acquiredBatch[index] = callback.lastResource;
        index++;
        if (index == CACHE_BATCH_SIZE) {
          state.pauseTiming();
          for (int i = 0; i < CACHE_BATCH_SIZE; i++) {
            engine.release(acquiredBatch[i]);
            acquiredBatch[i] = null;
          }
          index = 0;
          state.resumeTiming();
        }
      }
    } finally {
      for (int i = 0; i < index; i++) {
        if (acquiredBatch[i] != null) {
          engine.release(acquiredBatch[i]);
          acquiredBatch[i] = null;
        }
      }
    }
  }

  @Test
  public void lruResourceCacheDirectHit() {
    final Key[] keys = new Key[CACHE_BATCH_SIZE];
    for (int i = 0; i < CACHE_BATCH_SIZE; i++) {
      keys[i] = new ObjectKey("lru-cache-key-" + i);
      memoryCache.put(keys[i], bitmapResource);
    }
    Preconditions.checkNotNull(memoryCache.get(keys[0]));

    int index = 0;
    BenchmarkState state = benchmarkRule.getState();
    while (state.keepRunning()) {
      Resource<?> hit = memoryCache.get(keys[index]);
      if (hit == null) {
        throw new IllegalStateException("Unexpected LruResourceCache miss");
      }
      index = (index + 1) & (CACHE_BATCH_SIZE - 1);
    }
  }

  @Nullable
  private Engine.LoadStatus loadFromEngine(Object model) {
    return engine.load(
        glideContext,
        model,
        signature,
        RESOURCE_WIDTH,
        RESOURCE_HEIGHT,
        Bitmap.class,
        Bitmap.class,
        Priority.NORMAL,
        DiskCacheStrategy.NONE,
        transformations,
        /* isTransformationRequired= */ false,
        /* isScaleOnlyOrNoTransform= */ true,
        options,
        /* isMemoryCacheable= */ true,
        /* useUnlimitedSourceExecutorPool= */ false,
        /* useAnimationPool= */ false,
        /* onlyRetrieveFromCache= */ true,
        callback,
        directExecutor);
  }

  private static final class CapturingResourceCallback implements ResourceCallback {
    private final Object lock = new Object();
    @Nullable Resource<?> lastResource;
    @Nullable DataSource lastDataSource;

    @Override
    public void onResourceReady(
        Resource<?> resource, DataSource dataSource, boolean isLoadedFromAlternateCacheKey) {
      this.lastResource = resource;
      this.lastDataSource = dataSource;
    }

    @Override
    public void onLoadFailed(GlideException e) {
      throw new IllegalStateException("Unexpected load failure in cache hit benchmark", e);
    }

    @Override
    public Object getLock() {
      return lock;
    }
  }

  private static final class NonRecyclingBitmapResource implements Resource<Bitmap> {
    private final Bitmap bitmap;

    NonRecyclingBitmapResource(Bitmap bitmap) {
      this.bitmap = bitmap;
    }

    @NonNull
    @Override
    public Class<Bitmap> getResourceClass() {
      return Bitmap.class;
    }

    @NonNull
    @Override
    public Bitmap get() {
      return bitmap;
    }

    @Override
    public int getSize() {
      return 1024;
    }

    @Override
    public void recycle() {
      // Managed explicitly by benchmark tearDown.
    }
  }
}
