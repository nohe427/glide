package com.bumptech.glide.corebridge;

import static com.google.common.truth.Truth.assertThat;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import android.content.ComponentCallbacks2;
import android.content.Context;
import android.graphics.Bitmap;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.core.app.ApplicationProvider;
import com.bumptech.glide.Glide;
import com.bumptech.glide.GlideBuilder;
import com.bumptech.glide.MemoryCategory;
import com.bumptech.glide.core.CoreMemoryCategory;
import com.bumptech.glide.core.GlideCore;
import com.bumptech.glide.core.MemoryPressure;
import com.bumptech.glide.core.load.CoreKey;
import com.bumptech.glide.core.load.engine.CoreGlideException;
import com.bumptech.glide.core.load.engine.CoreResource;
import com.bumptech.glide.core.load.engine.cache.AndroidDiskCacheKt;
import com.bumptech.glide.core.load.engine.cache.CoreDiskCache;
import com.bumptech.glide.core.signature.CoreObjectKey;
import com.bumptech.glide.load.Key;
import com.bumptech.glide.load.engine.Resource;
import com.bumptech.glide.load.engine.bitmap_recycle.ArrayPool;
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool;
import com.bumptech.glide.load.engine.bitmap_recycle.LruArrayPool;
import com.bumptech.glide.load.engine.bitmap_recycle.LruBitmapPool;
import com.bumptech.glide.load.engine.cache.DiskCache;
import com.bumptech.glide.load.engine.cache.InternalCacheDiskCacheFactory;
import com.bumptech.glide.load.engine.cache.LruResourceCache;
import com.bumptech.glide.load.engine.cache.MemoryCache;
import com.bumptech.glide.signature.ObjectKey;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import kotlin.Unit;
import kotlin.coroutines.EmptyCoroutineContext;
import kotlin.jvm.JvmClassMappingKt;
import kotlin.reflect.KClass;
import kotlinx.coroutines.BuildersKt;
import okio.BufferedSource;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InOrder;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/**
 * Verifies Glide's lazy {@link GlideCore} integration hook, isolated disk cache directory,
 * lifecycle synchronization, and strict {@code #687} clear order.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public final class GlideCoreIntegrationHookTest {
  private static final String LEGACY_DISK_CACHE_DIR = "image_manager_disk_cache";
  private static final String CORE_DISK_CACHE_DIR = "glide_core_disk_cache";

  private Context context;

  @Before
  public void setUp() {
    context = ApplicationProvider.getApplicationContext();
    cleanCacheDirs();
  }

  @After
  public void tearDown() {
    Glide.tearDown();
    cleanCacheDirs();
  }

  private void cleanCacheDirs() {
    File cacheDir = context.getCacheDir();
    if (cacheDir != null) {
      deleteRecursively(new File(cacheDir, LEGACY_DISK_CACHE_DIR));
      deleteRecursively(new File(cacheDir, CORE_DISK_CACHE_DIR));
    }
  }

  private static void deleteRecursively(File target) {
    if (!target.exists()) {
      return;
    }
    File[] children = target.listFiles();
    if (children != null) {
      for (File child : children) {
        deleteRecursively(child);
      }
    }
    target.delete();
  }

  @Test
  public void glide_getGlideCore_returnsSingletonSharingLruArrayPool() {
    LruArrayPool arrayPool = new LruArrayPool(1024 * 1024);
    Glide.init(context, new GlideBuilder().setArrayPool(arrayPool));

    Glide glide = Glide.get(context);
    GlideCore first = glide.getGlideCore();
    GlideCore second = glide.getGlideCore();

    assertThat(first).isSameInstanceAs(second);
    assertThat(first.getArrayPool()).isSameInstanceAs(arrayPool.getCoreArrayPool());
  }

  @Test
  public void glide_clearMemory_preservesIssue687OrderMemoryCacheBeforePools() {
    MemoryCache memoryCache = mock(MemoryCache.class);
    BitmapPool bitmapPool = mock(BitmapPool.class);
    LruArrayPool arrayPool = new LruArrayPool(1024);
    Glide.init(
        context,
        new GlideBuilder()
            .setMemoryCache(memoryCache)
            .setBitmapPool(bitmapPool)
            .setArrayPool(arrayPool));

    Glide.get(context).clearMemory();

    InOrder order = inOrder(memoryCache, bitmapPool);
    order.verify(memoryCache).clearMemory();
    order.verify(bitmapPool).clearMemory();
  }

  @Test
  public void glide_getGlideCore_usesIsolatedDiskCacheDirectoryWithoutLegacyCollision()
      throws Exception {
    assertThat(AndroidDiskCacheKt.DEFAULT_ANDROID_DISK_CACHE_DIR).isEqualTo(LEGACY_DISK_CACHE_DIR);

    Glide.init(context, new GlideBuilder());
    GlideCore core = Glide.get(context).getGlideCore();

    CoreKey coreKey = new CoreObjectKey("isolated-core-entry");
    putCoreDiskCacheEntry(core.getDiskCache(), coreKey, "core-payload");

    File coreDir = new File(context.getCacheDir(), CORE_DISK_CACHE_DIR);
    File legacyDir = new File(context.getCacheDir(), LEGACY_DISK_CACHE_DIR);
    assertThat(coreDir.isDirectory()).isTrue();
    assertThat(legacyDir.exists()).isFalse();

    DiskCache legacyDiskCache = new InternalCacheDiskCacheFactory(context).build();
    assertThat(legacyDiskCache).isNotNull();
    Key legacyKey = new ObjectKey("legacy-entry");
    legacyDiskCache.put(
        legacyKey,
        file -> {
          try (FileOutputStream fos = new FileOutputStream(file)) {
            fos.write("legacy-payload".getBytes(StandardCharsets.UTF_8));
            return true;
          } catch (IOException e) {
            return false;
          }
        });

    assertThat(legacyDir.isDirectory()).isTrue();
    assertThat(new File(coreDir, "journal").isFile()).isTrue();
    assertThat(new File(legacyDir, "journal").isFile()).isTrue();
    assertThat(legacyDiskCache.get(legacyKey)).isNotNull();
    assertThat(readCoreDiskCacheEntry(core.getDiskCache(), coreKey)).isEqualTo("core-payload");

    // Clearing GlideCore's disk cache must leave legacy "image_manager_disk_cache" untouched.
    BuildersKt.<Unit>runBlocking(
        EmptyCoroutineContext.INSTANCE,
        (scope, cont) -> {
          try {
            return core.clearDiskCache(cont);
          } catch (CoreGlideException e) {
            throw new RuntimeException(e);
          }
        });
    assertThat(readCoreDiskCacheEntry(core.getDiskCache(), coreKey)).isNull();
    assertThat(legacyDiskCache.get(legacyKey)).isNotNull();
    legacyDiskCache.clear();
  }

  @Test
  public void glide_lifecycleCalls_doNotLazilyInitializeGlideCore() throws Exception {
    Glide.init(context, new GlideBuilder());
    Glide glide = Glide.get(context);

    assertThat(glide.isGlideCoreInitialized()).isFalse();

    glide.clearMemory();
    glide.trimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND);
    glide.trimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN);
    glide.setMemoryCategory(MemoryCategory.LOW);
    glide.setMemoryCategory(MemoryCategory.NORMAL);
    runOnBackgroundThread(glide::clearDiskCache);

    assertThat(glide.isGlideCoreInitialized()).isFalse();
    assertThat(new File(context.getCacheDir(), CORE_DISK_CACHE_DIR).exists()).isFalse();
  }

  @Test
  public void glide_clearMemory_withInitializedCore_clearsCoreCacheIn687OrderWithoutDoubleClear() {
    MemoryCache memoryCache = mock(MemoryCache.class);
    BitmapPool bitmapPool = mock(BitmapPool.class);
    LruArrayPool arrayPool = new LruArrayPool(1024);
    Glide.init(
        context,
        new GlideBuilder()
            .setMemoryCache(memoryCache)
            .setBitmapPool(bitmapPool)
            .setArrayPool(arrayPool));

    Glide glide = Glide.get(context);
    GlideCore core = glide.getGlideCore();
    core.getMemoryCache().put(new CoreObjectKey("core-mem-key"), fixedSizeCoreResource(1024));
    arrayPool.put(new byte[128]);
    assertThat(core.getMemoryCache().getCurrentSize()).isEqualTo(1024L);
    assertThat(arrayPool.getCoreArrayPool().getCurrentSize()).isEqualTo(128);

    glide.clearMemory();

    assertThat(core.getMemoryCache().getCurrentSize()).isEqualTo(0L);
    assertThat(arrayPool.getCoreArrayPool().getCurrentSize()).isEqualTo(0);

    InOrder order = inOrder(memoryCache, bitmapPool);
    order.verify(memoryCache, times(1)).clearMemory();
    order.verify(bitmapPool, times(1)).clearMemory();
  }

  @Test
  public void glide_clearMemory_withCustomArrayPool_clearsBothGlideAndCoreArrayPools() {
    MemoryCache memoryCache = mock(MemoryCache.class);
    BitmapPool bitmapPool = mock(BitmapPool.class);
    ArrayPool customArrayPool = mock(ArrayPool.class);
    Glide.init(
        context,
        new GlideBuilder()
            .setMemoryCache(memoryCache)
            .setBitmapPool(bitmapPool)
            .setArrayPool(customArrayPool));

    Glide glide = Glide.get(context);
    GlideCore core = glide.getGlideCore();
    core.getMemoryCache().put(new CoreObjectKey("core-mem-key"), fixedSizeCoreResource(512));
    core.getArrayPool().put(new byte[128]);

    glide.clearMemory();

    assertThat(core.getMemoryCache().getCurrentSize()).isEqualTo(0L);
    assertThat(core.getArrayPool().getCurrentSize()).isEqualTo(0);

    InOrder order = inOrder(memoryCache, bitmapPool, customArrayPool);
    order.verify(memoryCache, times(1)).clearMemory();
    order.verify(bitmapPool, times(1)).clearMemory();
    order.verify(customArrayPool, times(1)).clearMemory();
  }

  @Test
  @SuppressWarnings("deprecation")
  public void glide_trimMemory_withInitializedCore_forwardsLevelsAndPreserves687Order() {
    MemoryCache memoryCache = mock(MemoryCache.class);
    BitmapPool bitmapPool = mock(BitmapPool.class);
    LruArrayPool arrayPool = new LruArrayPool(1024 * 1024);
    Glide.init(
        context,
        new GlideBuilder()
            .setMemoryCache(memoryCache)
            .setBitmapPool(bitmapPool)
            .setArrayPool(arrayPool));

    Glide glide = Glide.get(context);
    GlideCore core = glide.getGlideCore();
    long initialMax = core.getMemoryCache().getMaxSize();
    assertThat(initialMax).isGreaterThan(0L);
    int entrySize = (int) (initialMax / 3L);
    assertThat(entrySize).isGreaterThan(0);
    core.getMemoryCache().put(new CoreObjectKey("k1"), fixedSizeCoreResource(entrySize));
    core.getMemoryCache().put(new CoreObjectKey("k2"), fixedSizeCoreResource(entrySize));
    assertThat(core.getMemoryCache().getCurrentSize()).isEqualTo(2L * entrySize);

    glide.trimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN);
    assertThat(core.getMemoryCache().getCurrentSize()).isEqualTo(entrySize);

    InOrder uiHiddenOrder = inOrder(memoryCache, bitmapPool);
    uiHiddenOrder.verify(memoryCache, times(1)).trimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN);
    uiHiddenOrder.verify(bitmapPool, times(1)).trimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN);

    arrayPool.put(new byte[256]);
    glide.trimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE);
    assertThat(core.getMemoryCache().getCurrentSize()).isEqualTo(0L);
    assertThat(arrayPool.getCoreArrayPool().getCurrentSize()).isEqualTo(0);

    InOrder completeOrder = inOrder(memoryCache, bitmapPool);
    completeOrder.verify(memoryCache, times(1)).trimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE);
    completeOrder.verify(bitmapPool, times(1)).trimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE);

    core.getMemoryCache().put(new CoreObjectKey("k3"), fixedSizeCoreResource(1024));
    glide.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW);
    assertThat(core.getMemoryCache().getCurrentSize()).isEqualTo(1024L);
    verify(memoryCache, times(1)).trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW);
    verify(bitmapPool, times(1)).trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW);
  }

  @Test
  public void glide_setMemoryCategory_syncsBeforeAndAfterCoreInitIn687Order() {
    MemoryCache memoryCache = mock(MemoryCache.class);
    BitmapPool bitmapPool = mock(BitmapPool.class);
    Glide.init(
        context, new GlideBuilder().setMemoryCache(memoryCache).setBitmapPool(bitmapPool));

    Glide glide = Glide.get(context);
    assertThat(glide.setMemoryCategory(MemoryCategory.LOW)).isEqualTo(MemoryCategory.NORMAL);
    assertThat(glide.isGlideCoreInitialized()).isFalse();

    InOrder beforeInitOrder = inOrder(memoryCache, bitmapPool);
    beforeInitOrder.verify(memoryCache, times(1)).setSizeMultiplier(MemoryCategory.LOW.getMultiplier());
    beforeInitOrder.verify(bitmapPool, times(1)).setSizeMultiplier(MemoryCategory.LOW.getMultiplier());

    GlideCore core = glide.getGlideCore();
    assertThat(core.getMemoryCategory()).isEqualTo(CoreMemoryCategory.LOW);
    long lowMaxSize = core.getMemoryCache().getMaxSize();
    assertThat(lowMaxSize).isGreaterThan(0L);
    // Initial sync must not double-resize BitmapPool.
    verify(bitmapPool, times(1)).setSizeMultiplier(MemoryCategory.LOW.getMultiplier());

    assertThat(glide.setMemoryCategory(MemoryCategory.HIGH)).isEqualTo(MemoryCategory.LOW);
    assertThat(core.getMemoryCategory()).isEqualTo(CoreMemoryCategory.HIGH);
    long highMaxSize = core.getMemoryCache().getMaxSize();

    InOrder afterInitOrder = inOrder(memoryCache, bitmapPool);
    afterInitOrder.verify(memoryCache, times(1)).setSizeMultiplier(MemoryCategory.HIGH.getMultiplier());
    afterInitOrder.verify(bitmapPool, times(1)).setSizeMultiplier(MemoryCategory.HIGH.getMultiplier());

    assertThat(glide.setMemoryCategory(MemoryCategory.NORMAL)).isEqualTo(MemoryCategory.HIGH);
    assertThat(core.getMemoryCategory()).isEqualTo(CoreMemoryCategory.NORMAL);
    long normalMaxSize = core.getMemoryCache().getMaxSize();
    assertThat(normalMaxSize).isGreaterThan(0L);
    assertThat(lowMaxSize)
        .isEqualTo(Math.round((double) normalMaxSize * MemoryCategory.LOW.getMultiplier()));
    assertThat(highMaxSize)
        .isEqualTo(Math.round((double) normalMaxSize * MemoryCategory.HIGH.getMultiplier()));
    afterInitOrder
        .verify(memoryCache, times(1))
        .setSizeMultiplier(MemoryCategory.NORMAL.getMultiplier());
    afterInitOrder
        .verify(bitmapPool, times(1))
        .setSizeMultiplier(MemoryCategory.NORMAL.getMultiplier());
  }

  @Test
  public void glide_clearDiskCache_clearsInitializedCoreDiskCache() throws Exception {
    DiskCache legacyDiskCache = mock(DiskCache.class);
    Glide.init(context, new GlideBuilder().setDiskCache(() -> legacyDiskCache));
    Glide glide = Glide.get(context);
    GlideCore core = glide.getGlideCore();

    CoreKey key = new CoreObjectKey("to-be-cleared");
    putCoreDiskCacheEntry(core.getDiskCache(), key, "cached-bytes");
    assertThat(readCoreDiskCacheEntry(core.getDiskCache(), key)).isEqualTo("cached-bytes");

    runOnBackgroundThread(glide::clearDiskCache);

    verify(legacyDiskCache, times(1)).clear();
    assertThat(readCoreDiskCacheEntry(core.getDiskCache(), key)).isNull();
  }

  @Test
  public void glideCore_directLifecycleCalls_preserveIssue687OrderAndRepoolCleanup() {
    LruResourceCache memoryCache = new LruResourceCache(1024);
    LruBitmapPool bitmapPool = new LruBitmapPool(1024);
    LruArrayPool arrayPool = new LruArrayPool(1024);
    Bitmap bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888);
    memoryCache.setResourceRemovedListener(
        removed -> {
          // Simulate synchronous #687 re-pooling into bitmapPool upon memory cache eviction.
          if (removed.get() instanceof Bitmap) {
            bitmapPool.put((Bitmap) removed.get());
          }
        });
    memoryCache.put(
        new ObjectKey("legacy-bitmap"),
        new Resource<Bitmap>() {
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
            return 256;
          }

          @Override
          public void recycle() {
            // No-op in test.
          }
        });

    Glide.init(
        context,
        new GlideBuilder()
            .setMemoryCache(memoryCache)
            .setBitmapPool(bitmapPool)
            .setArrayPool(arrayPool));

    Glide glide = Glide.get(context);
    GlideCore core = glide.getGlideCore();
    core.getMemoryCache().put(new CoreObjectKey("core-item"), fixedSizeCoreResource(128));
    arrayPool.put(new byte[128]);

    core.clearMemory();

    assertThat(memoryCache.getCurrentSize()).isEqualTo(0L);
    assertThat(core.getMemoryCache().getCurrentSize()).isEqualTo(0L);
    // Because memoryCache was cleared before bitmapPool (#687), the re-pooled bitmap was evicted.
    assertThat(bitmapPool.getCurrentSize()).isEqualTo(0L);
    assertThat(arrayPool.getCoreArrayPool().getCurrentSize()).isEqualTo(0);

    core.setMemoryCategory(CoreMemoryCategory.LOW);
    assertThat(glide.getMemoryCategory()).isEqualTo(MemoryCategory.LOW);
    assertThat(memoryCache.getMaxSize()).isEqualTo(512L);
    assertThat(bitmapPool.getMaxSize()).isEqualTo(512L);
  }

  @Test
  public void glideCore_directTrimAndSetCategory_verifyInOrderMemoryCacheBeforeBitmapPool() {
    MemoryCache memoryCache = mock(MemoryCache.class);
    BitmapPool bitmapPool = mock(BitmapPool.class);
    Glide.init(
        context, new GlideBuilder().setMemoryCache(memoryCache).setBitmapPool(bitmapPool));

    GlideCore core = Glide.get(context).getGlideCore();
    core.trimMemory(MemoryPressure.BACKGROUND);
    core.setMemoryCategory(CoreMemoryCategory.LOW);

    InOrder trimOrder = inOrder(memoryCache, bitmapPool);
    trimOrder.verify(memoryCache, times(1)).trimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND);
    trimOrder.verify(bitmapPool, times(1)).trimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND);

    InOrder categoryOrder = inOrder(memoryCache, bitmapPool);
    categoryOrder.verify(memoryCache, times(1)).setSizeMultiplier(MemoryCategory.LOW.getMultiplier());
    categoryOrder.verify(bitmapPool, times(1)).setSizeMultiplier(MemoryCategory.LOW.getMultiplier());
  }

  private static CoreResource<String> fixedSizeCoreResource(int sizeBytes) {
    return new CoreResource<String>() {
      @NonNull
      @Override
      public KClass<String> getResourceClass() {
        return JvmClassMappingKt.getKotlinClass(String.class);
      }

      @NonNull
      @Override
      public String get() {
        return "payload";
      }

      @Override
      public int getSize() {
        return sizeBytes;
      }

      @Override
      public void recycle() {
        // No-op in test.
      }
    };
  }

  private static void putCoreDiskCacheEntry(
      CoreDiskCache diskCache, CoreKey key, String content) throws InterruptedException {
    BuildersKt.<Unit>runBlocking(
        EmptyCoroutineContext.INSTANCE,
        (scope, cont) ->
            diskCache.put(
                key,
                (sink, writerCont) -> {
                  try {
                    sink.writeUtf8(content);
                    return Boolean.TRUE;
                  } catch (IOException e) {
                    throw new RuntimeException(e);
                  }
                },
                cont));
  }

  @Nullable
  private static String readCoreDiskCacheEntry(CoreDiskCache diskCache, CoreKey key)
      throws InterruptedException, IOException {
    CoreDiskCache.Snapshot snapshot =
        BuildersKt.<CoreDiskCache.Snapshot>runBlocking(
            EmptyCoroutineContext.INSTANCE, (scope, cont) -> diskCache.get(key, cont));
    if (snapshot == null) {
      return null;
    }
    try {
      BufferedSource source = snapshot.openSource();
      try {
        return source.readUtf8();
      } finally {
        source.close();
      }
    } finally {
      try {
        snapshot.close();
      } catch (Exception ignored) {
        // Ignore close exception in test cleanup.
      }
    }
  }

  private static void runOnBackgroundThread(Runnable action) throws Exception {
    CountDownLatch latch = new CountDownLatch(1);
    AtomicReference<Throwable> error = new AtomicReference<>();
    Thread worker =
        new Thread(
            () -> {
              try {
                action.run();
              } catch (Throwable t) {
                error.set(t);
              } finally {
                latch.countDown();
              }
            },
            "glide-test-bg");
    worker.start();
    assertThat(latch.await(15, TimeUnit.SECONDS)).isTrue();
    Throwable failure = error.get();
    if (failure != null) {
      if (failure instanceof Exception) {
        throw (Exception) failure;
      }
      if (failure instanceof Error) {
        throw (Error) failure;
      }
      throw new RuntimeException(failure);
    }
  }
}
