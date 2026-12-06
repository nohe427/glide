package com.bumptech.glide.corebridge;

import android.content.ComponentCallbacks2;
import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.RestrictTo;
import androidx.annotation.RestrictTo.Scope;
import com.bumptech.glide.Glide;
import com.bumptech.glide.core.AndroidGlideCoreDefaultsKt;
import com.bumptech.glide.core.CoreMemoryPoolCleaner;
import com.bumptech.glide.core.GlideCore;
import com.bumptech.glide.core.MemoryPressure;
import com.bumptech.glide.core.load.engine.cache.AndroidDiskCacheKt;
import com.bumptech.glide.load.engine.bitmap_recycle.ArrayPool;
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool;
import com.bumptech.glide.load.engine.bitmap_recycle.LruArrayPool;
import com.bumptech.glide.util.Synthetic;

/**
 * Internal integration bridge constructing a {@link GlideCore} instance wired to an Android {@link
 * Glide} singleton's {@link Context}, shared {@link LruArrayPool} backing {@code CoreLruArrayPool},
 * and {@link BitmapPool} cleanup hook in strict {@code #687} order.
 *
 * <p>Only instantiated lazily via {@link Glide#getGlideCore()} so pure-Java R8 consumers that never
 * touch {@link GlideCore} tree-shake coroutine and multiplatform pipeline classes completely.
 */
@RestrictTo(Scope.LIBRARY_GROUP)
public final class GlideCoreBridge {

  private GlideCoreBridge() {
    // Utility class.
  }

  /** Creates a {@link GlideCore} configured with Android defaults and shared pools from {@code glide}. */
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
        AndroidDiskCacheKt.DEFAULT_ANDROID_DISK_CACHE_DIR,
        AndroidDiskCacheKt.DEFAULT_ANDROID_DISK_CACHE_SIZE,
        /* registerMemoryPressureBridge= */ false);

    ArrayPool arrayPool = glide.getArrayPool();
    if (arrayPool instanceof LruArrayPool) {
      builder.arrayPool(((LruArrayPool) arrayPool).getCoreArrayPool());
    }

    builder.registerPoolCleaner(new BitmapPoolCleaner(glide.getBitmapPool()));
    return builder.build();
  }

  private static final class BitmapPoolCleaner implements CoreMemoryPoolCleaner {
    private final BitmapPool bitmapPool;

    @Synthetic
    BitmapPoolCleaner(BitmapPool bitmapPool) {
      this.bitmapPool = bitmapPool;
    }

    @Override
    public void clearMemory() {
      bitmapPool.clearMemory();
    }

    @Override
    public void trimMemory(@NonNull MemoryPressure pressure) {
      switch (pressure) {
        case BACKGROUND:
          bitmapPool.trimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND);
          break;
        case UI_HIDDEN:
          bitmapPool.trimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN);
          break;
        case RUNNING_CRITICAL:
          bitmapPool.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL);
          break;
        default:
          break;
      }
    }

    @Override
    public void setSizeMultiplier(float multiplier) {
      bitmapPool.setSizeMultiplier(multiplier);
    }
  }
}
