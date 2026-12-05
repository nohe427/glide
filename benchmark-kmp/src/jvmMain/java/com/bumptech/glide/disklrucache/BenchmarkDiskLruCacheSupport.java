package com.bumptech.glide.disklrucache;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

/** Helper to close DiskLruCache and shut down its background cleanup executor cleanly. */
public final class BenchmarkDiskLruCacheSupport {
  private BenchmarkDiskLruCacheSupport() {}

  public static void closeAndShutdown(DiskLruCache cache) throws IOException {
    if (cache == null) {
      return;
    }
    try {
      cache.close();
    } finally {
      cache.executorService.shutdownNow();
      try {
        cache.executorService.awaitTermination(5L, TimeUnit.SECONDS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }
  }
}
