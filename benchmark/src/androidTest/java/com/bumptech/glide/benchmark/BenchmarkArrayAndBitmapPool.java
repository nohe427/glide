package com.bumptech.glide.benchmark;

import android.graphics.Bitmap;
import androidx.benchmark.BenchmarkState;
import androidx.benchmark.junit4.BenchmarkRule;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.bumptech.glide.load.engine.bitmap_recycle.LruArrayPool;
import com.bumptech.glide.load.engine.bitmap_recycle.LruBitmapPool;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Microbenchmarks for {@link LruArrayPool} ({@code byte[]} and {@code int[]}) and {@link
 * LruBitmapPool} get/put churn.
 */
@RunWith(AndroidJUnit4.class)
public class BenchmarkArrayAndBitmapPool {
  private static final int ARRAY_POOL_SIZE_BYTES = 4 * 1024 * 1024;
  private static final long BITMAP_POOL_SIZE_BYTES = 20L * 1024L * 1024L;
  private static final int[] BYTE_ARRAY_SIZES = new int[] {4096, 16384, 65536, 262144};
  private static final int[] INT_ARRAY_SIZES = new int[] {256, 1024, 4096, 16384};
  private static final int[] BITMAP_DIMENSIONS = new int[] {64, 128, 256, 512};

  @Rule public final BenchmarkRule benchmarkRule = new BenchmarkRule();

  @Test
  public void lruArrayPoolByteArrayChurn() {
    LruArrayPool arrayPool = new LruArrayPool(ARRAY_POOL_SIZE_BYTES);
    for (int size : BYTE_ARRAY_SIZES) {
      arrayPool.put(new byte[size]);
    }

    int index = 0;
    try {
      BenchmarkState state = benchmarkRule.getState();
      while (state.keepRunning()) {
        int size = BYTE_ARRAY_SIZES[index & (BYTE_ARRAY_SIZES.length - 1)];
        byte[] buffer = arrayPool.get(size, byte[].class);
        arrayPool.put(buffer);
        index++;
      }
    } finally {
      arrayPool.clearMemory();
    }
  }

  @Test
  public void lruArrayPoolIntArrayChurn() {
    LruArrayPool arrayPool = new LruArrayPool(ARRAY_POOL_SIZE_BYTES);
    for (int size : INT_ARRAY_SIZES) {
      arrayPool.put(new int[size]);
    }

    int index = 0;
    try {
      BenchmarkState state = benchmarkRule.getState();
      while (state.keepRunning()) {
        int size = INT_ARRAY_SIZES[index & (INT_ARRAY_SIZES.length - 1)];
        int[] buffer = arrayPool.get(size, int[].class);
        arrayPool.put(buffer);
        index++;
      }
    } finally {
      arrayPool.clearMemory();
    }
  }

  @Test
  public void lruBitmapPoolDirtyGetPutChurn() {
    LruBitmapPool bitmapPool = new LruBitmapPool(BITMAP_POOL_SIZE_BYTES);
    for (int dimension : BITMAP_DIMENSIONS) {
      bitmapPool.put(Bitmap.createBitmap(dimension, dimension, Bitmap.Config.ARGB_8888));
    }

    int index = 0;
    try {
      BenchmarkState state = benchmarkRule.getState();
      while (state.keepRunning()) {
        int dimension = BITMAP_DIMENSIONS[index & (BITMAP_DIMENSIONS.length - 1)];
        Bitmap bitmap = bitmapPool.getDirty(dimension, dimension, Bitmap.Config.ARGB_8888);
        bitmapPool.put(bitmap);
        index++;
      }
    } finally {
      bitmapPool.clearMemory();
    }
  }

  @Test
  public void lruBitmapPoolGetAndEraseChurn() {
    LruBitmapPool bitmapPool = new LruBitmapPool(BITMAP_POOL_SIZE_BYTES);
    for (int dimension : BITMAP_DIMENSIONS) {
      bitmapPool.put(Bitmap.createBitmap(dimension, dimension, Bitmap.Config.ARGB_8888));
    }

    int index = 0;
    try {
      BenchmarkState state = benchmarkRule.getState();
      while (state.keepRunning()) {
        int dimension = BITMAP_DIMENSIONS[index & (BITMAP_DIMENSIONS.length - 1)];
        Bitmap bitmap = bitmapPool.get(dimension, dimension, Bitmap.Config.ARGB_8888);
        bitmapPool.put(bitmap);
        index++;
      }
    } finally {
      bitmapPool.clearMemory();
    }
  }
}
