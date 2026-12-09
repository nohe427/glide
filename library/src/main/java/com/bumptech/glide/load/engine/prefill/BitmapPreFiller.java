package com.bumptech.glide.load.engine.prefill;

import android.graphics.Bitmap;
import androidx.annotation.VisibleForTesting;
import com.bumptech.glide.load.DecodeFormat;
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool;
import com.bumptech.glide.load.engine.cache.MemoryCache;
import com.bumptech.glide.util.Util;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * A class for pre-filling {@link android.graphics.Bitmap Bitmaps} in a {@link
 * com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool}.
 */
public final class BitmapPreFiller {

  private final MemoryCache memoryCache;
  private final BitmapPool bitmapPool;
  private final DecodeFormat defaultFormat;

  private BitmapPreFillRunner current;

  public BitmapPreFiller(
      MemoryCache memoryCache, BitmapPool bitmapPool, DecodeFormat defaultFormat) {
    this.memoryCache = memoryCache;
    this.bitmapPool = bitmapPool;
    this.defaultFormat = defaultFormat;
  }

  public void preFill(PreFillType.Builder... bitmapAttributeBuilders) {
    if (current != null) {
      current.cancel();
    }

    PreFillType[] bitmapAttributes = new PreFillType[bitmapAttributeBuilders.length];
    for (int i = 0; i < bitmapAttributeBuilders.length; i++) {
      PreFillType.Builder builder = bitmapAttributeBuilders[i];
      if (builder.getConfig() == null) {
        builder.setConfig(
            defaultFormat == DecodeFormat.PREFER_ARGB_8888
                ? Bitmap.Config.ARGB_8888
                : Bitmap.Config.RGB_565);
      }
      bitmapAttributes[i] = builder.build();
    }

    PreFillQueue allocationOrder = generateAllocationOrder(bitmapAttributes);
    current = new BitmapPreFillRunner(bitmapPool, memoryCache, allocationOrder);
    Util.postOnUiThread(current);
  }

  @VisibleForTesting
  PreFillQueue generateAllocationOrder(PreFillType... preFillSizes) {
    final long maxSize =
        memoryCache.getMaxSize() - memoryCache.getCurrentSize() + bitmapPool.getMaxSize();
    if (maxSize <= 0 || preFillSizes.length == 0) {
      return new PreFillQueue(Collections.<PreFillType, Integer>emptyMap());
    }

    long totalWeight = 0;
    for (PreFillType size : preFillSizes) {
      if (size.getWeight() > 0) {
        totalWeight += size.getWeight();
      }
    }
    if (totalWeight <= 0) {
      return new PreFillQueue(Collections.<PreFillType, Integer>emptyMap());
    }

    Map<PreFillType, Integer> attributeToCount = new HashMap<>(preFillSizes.length);
    for (PreFillType size : preFillSizes) {
      int weight = size.getWeight();
      int width = size.getWidth();
      int height = size.getHeight();
      if (weight <= 0 || width <= 0 || height <= 0) {
        continue;
      }

      long bytesForSize = computeWeightedBytes(maxSize, weight, totalWeight);
      int bytesPerPixel = Util.getBytesPerPixel(size.getConfig());
      long pixelCount = (long) width * height;
      // Avoid 32-bit/64-bit multiplication overflow when dimensions are very large.
      if (bytesForSize <= 0 || pixelCount > bytesForSize / bytesPerPixel) {
        continue;
      }

      long bytesPerBitmap = pixelCount * bytesPerPixel;
      long bitmapsForSizeLong = bytesForSize / bytesPerBitmap;
      if (bitmapsForSizeLong > 0) {
        int bitmapsForSize = (int) Math.min(bitmapsForSizeLong, Integer.MAX_VALUE);
        Integer existingCount = attributeToCount.get(size);
        if (existingCount != null) {
          long combined = (long) existingCount + bitmapsForSize;
          bitmapsForSize = (int) Math.min(combined, Integer.MAX_VALUE);
        }
        attributeToCount.put(size, bitmapsForSize);
      }
    }

    return new PreFillQueue(attributeToCount);
  }

  private static long computeWeightedBytes(long maxSize, int weight, long totalWeight) {
    if (maxSize <= Long.MAX_VALUE / weight) {
      return (maxSize * weight) / totalWeight;
    }
    return Math.min(maxSize, (long) ((double) maxSize * ((double) weight / (double) totalWeight)));
  }
}
