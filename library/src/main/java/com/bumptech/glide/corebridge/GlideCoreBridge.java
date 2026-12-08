package com.bumptech.glide.corebridge;

import android.content.ComponentCallbacks2;
import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RestrictTo;
import androidx.annotation.RestrictTo.Scope;
import com.bumptech.glide.Glide;
import com.bumptech.glide.MemoryCategory;
import com.bumptech.glide.core.AndroidGlideCoreDefaultsKt;
import com.bumptech.glide.core.CoreMemoryPoolCleaner;
import com.bumptech.glide.core.GlideCore;
import com.bumptech.glide.core.MemoryPressure;
import com.bumptech.glide.core.load.engine.CoreGlideException;
import com.bumptech.glide.core.load.engine.cache.AndroidDiskCacheKt;
import com.bumptech.glide.load.engine.bitmap_recycle.ArrayPool;
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool;
import com.bumptech.glide.load.engine.bitmap_recycle.LruArrayPool;
import com.bumptech.glide.util.Synthetic;
import kotlin.Unit;
import kotlin.coroutines.EmptyCoroutineContext;
import kotlinx.coroutines.BuildersKt;

/**
 * Internal integration bridge constructing a {@link GlideCore} instance wired to an Android {@link
 * Glide} singleton's {@link Context}, shared {@link LruArrayPool} backing {@code CoreLruArrayPool},
 * isolated disk cache directory, and synchronized memory/disk lifecycle hooks in strict {@code
 * #687} order.
 *
 * <p>Only instantiated lazily via {@link Glide#getGlideCore()} so pure-Java R8 consumers that never
 * touch {@link GlideCore} tree-shake coroutine and multiplatform pipeline classes completely.
 */
@RestrictTo(Scope.LIBRARY_GROUP)
public final class GlideCoreBridge {
  /**
   * Isolated disk cache directory name under {@link Context#getCacheDir()} used by {@link
   * Glide#getGlideCore()} so {@code :glide-core}'s {@code OkioDiskLruCache} never collides with
   * legacy {@code :library}'s {@code "image_manager_disk_cache"} directory.
   */
  static final String DEFAULT_GLIDE_CORE_DISK_CACHE_DIR = "glide_core_disk_cache";

  @Synthetic static final int INVALID_TRIM_LEVEL = -1;
  private static final MemoryCategory[] MEMORY_CATEGORIES = MemoryCategory.values();
  private static final ThreadLocal<Boolean> SYNCING_FROM_GLIDE = new ThreadLocal<>();

  private GlideCoreBridge() {
    // Utility class.
  }

  /**
   * Creates a {@link GlideCore} configured with Android defaults and shared pools from {@code
   * glide}.
   */
  @NonNull
  public static GlideCore create(@NonNull Glide glide) {
    Context appContext = glide.getContext().getApplicationContext();
    if (appContext == null) {
      appContext = glide.getContext();
    }

    GlideCore.Builder builder = new GlideCore.Builder();
    AndroidGlideCoreDefaultsKt.withAndroidDefaults(
        builder,
        appContext,
        DEFAULT_GLIDE_CORE_DISK_CACHE_DIR,
        AndroidDiskCacheKt.DEFAULT_ANDROID_DISK_CACHE_SIZE,
        /* registerMemoryPressureBridge= */ false);

    ArrayPool arrayPool = glide.getArrayPool();
    if (arrayPool instanceof LruArrayPool) {
      builder.arrayPool(((LruArrayPool) arrayPool).getCoreArrayPool());
    }

    BitmapPoolCleaner poolCleaner = new BitmapPoolCleaner(glide);
    builder.registerPoolCleaner(poolCleaner);
    GlideCore glideCore = builder.build();

    MemoryCategory currentCategory = glide.getMemoryCategory();
    if (currentCategory != MemoryCategory.NORMAL) {
      poolCleaner.setSkipNextSetSizeMultiplier(true);
      try {
        glideCore.setMemoryCategory(CoreEnumMappers.toCore(currentCategory));
      } finally {
        poolCleaner.setSkipNextSetSizeMultiplier(false);
      }
    }
    return glideCore;
  }

  /**
   * Clears {@code glideCore}'s memory cache, {@code BitmapPool}, and {@code ArrayPool} after {@link
   * Glide}'s own {@code MemoryCache} has already been cleared, preserving strict {@code #687}
   * ordering without double-clearing.
   */
  public static void clearMemoryAfterGlideMemoryCache(
      @NonNull GlideCore glideCore, @NonNull ArrayPool arrayPool) {
    Boolean previous = SYNCING_FROM_GLIDE.get();
    SYNCING_FROM_GLIDE.set(Boolean.TRUE);
    try {
      glideCore.clearMemory();
    } finally {
      restoreSyncingFlag(previous);
    }
    if (!(arrayPool instanceof LruArrayPool)) {
      arrayPool.clearMemory();
    }
  }

  /**
   * Trims {@code glideCore}'s memory cache (when {@code level} maps to a {@link MemoryPressure})
   * before trimming {@code bitmapPool} and {@code arrayPool} with exact {@code level}, preserving
   * strict {@code #687} ordering without double-trimming.
   */
  public static void trimMemoryAfterGlideMemoryCache(
      @NonNull GlideCore glideCore,
      int level,
      @NonNull BitmapPool bitmapPool,
      @NonNull ArrayPool arrayPool) {
    MemoryPressure pressure = CoreEnumMappers.trimLevelToMemoryPressure(level);
    if (pressure != null) {
      glideCore.getMemoryCache().trimMemory(pressure);
    }
    bitmapPool.trimMemory(level);
    arrayPool.trimMemory(level);
    if (pressure != null && !(arrayPool instanceof LruArrayPool)) {
      glideCore.getArrayPool().trimMemory(pressure);
    }
  }

  /**
   * Applies {@code memoryCategory} to {@code glideCore} (and via its registered cleaner to {@code
   * BitmapPool}) after {@link Glide}'s own {@code MemoryCache} has already been resized, preserving
   * strict {@code #687} ordering without double-resizing.
   */
  public static void setMemoryCategoryAfterGlideMemoryCache(
      @NonNull GlideCore glideCore, @NonNull MemoryCategory memoryCategory) {
    Boolean previous = SYNCING_FROM_GLIDE.get();
    SYNCING_FROM_GLIDE.set(Boolean.TRUE);
    try {
      glideCore.setMemoryCategory(CoreEnumMappers.toCore(memoryCategory));
    } finally {
      restoreSyncingFlag(previous);
    }
  }

  /** Clears {@code glideCore}'s persistent disk cache synchronously on the calling thread. */
  public static void clearDiskCache(@NonNull GlideCore glideCore) {
    try {
      BuildersKt.<Unit>runBlocking(
          EmptyCoroutineContext.INSTANCE,
          (scope, continuation) -> {
            try {
              return glideCore.clearDiskCache(continuation);
            } catch (CoreGlideException e) {
              throw new IllegalStateException(e);
            }
          });
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  @Synthetic
  static boolean isSyncingFromGlide() {
    return Boolean.TRUE.equals(SYNCING_FROM_GLIDE.get());
  }

  private static void restoreSyncingFlag(@Nullable Boolean previous) {
    if (previous == null) {
      SYNCING_FROM_GLIDE.remove();
    } else {
      SYNCING_FROM_GLIDE.set(previous);
    }
  }

  @Synthetic
  static int memoryPressureToTrimLevel(@NonNull MemoryPressure pressure) {
    switch (pressure) {
      case BACKGROUND:
        return ComponentCallbacks2.TRIM_MEMORY_BACKGROUND;
      case UI_HIDDEN:
        return ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN;
      case RUNNING_CRITICAL:
        return ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL;
      default:
        return INVALID_TRIM_LEVEL;
    }
  }

  @Synthetic
  @Nullable
  static MemoryCategory multiplierToMemoryCategory(float multiplier) {
    for (MemoryCategory category : MEMORY_CATEGORIES) {
      if (Float.compare(category.getMultiplier(), multiplier) == 0) {
        return category;
      }
    }
    return null;
  }

  private static final class BitmapPoolCleaner implements CoreMemoryPoolCleaner {
    private final Glide glide;
    private boolean skipNextSetSizeMultiplier;

    @Synthetic
    BitmapPoolCleaner(@NonNull Glide glide) {
      this.glide = glide;
    }

    @Synthetic
    void setSkipNextSetSizeMultiplier(boolean skip) {
      this.skipNextSetSizeMultiplier = skip;
    }

    @Override
    public void clearMemory() {
      if (!isSyncingFromGlide()) {
        glide.getMemoryCache().clearMemory();
      }
      glide.getBitmapPool().clearMemory();
      if (!isSyncingFromGlide() && !(glide.getArrayPool() instanceof LruArrayPool)) {
        glide.getArrayPool().clearMemory();
      }
    }

    @Override
    public void trimMemory(@NonNull MemoryPressure pressure) {
      int level = memoryPressureToTrimLevel(pressure);
      if (level == INVALID_TRIM_LEVEL) {
        return;
      }
      if (!isSyncingFromGlide()) {
        glide.getMemoryCache().trimMemory(level);
      }
      glide.getBitmapPool().trimMemory(level);
      if (!isSyncingFromGlide() && !(glide.getArrayPool() instanceof LruArrayPool)) {
        glide.getArrayPool().trimMemory(level);
      }
    }

    @Override
    public void setSizeMultiplier(float multiplier) {
      if (skipNextSetSizeMultiplier) {
        return;
      }
      if (!isSyncingFromGlide()) {
        glide.getMemoryCache().setSizeMultiplier(multiplier);
        MemoryCategory mapped = multiplierToMemoryCategory(multiplier);
        if (mapped != null) {
          glide.updateMemoryCategoryFromCore(mapped);
        }
      }
      glide.getBitmapPool().setSizeMultiplier(multiplier);
    }
  }
}
