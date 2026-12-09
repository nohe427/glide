package com.bumptech.glide.integration.sqljournaldiskcache;

import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.util.Log;
import androidx.annotation.VisibleForTesting;
import com.bumptech.glide.util.Preconditions;
import java.io.File;
import java.util.Collections;
import java.util.List;

final class EvictionManager {
  private static final String TAG = "Evictor";
  // You must restart the app after enabling these logs for the change to take affect.
  // We cache isLoggable to avoid the performance hit of checking repeatedly.
  private static final boolean LOG_DEBUG = Log.isLoggable(TAG, Log.DEBUG);
  private static final boolean LOG_VERBOSE = Log.isLoggable(TAG, Log.VERBOSE);
  private static final boolean LOG_WARN = Log.isLoggable(TAG, Log.WARN);

  // The maximum amount we can go over our cache size before triggering evictions, currently 25mb.
  private static final long MAXIMUM_EVICTION_SLOP = 25 * 1024 * 1024;

  private final Handler evictionHandler;
  private final JournaledLruDiskCache diskCache;
  private final File cacheDirectory;
  private final FileSystem fileSystem;
  private final Journal journal;
  private final Looper workLooper;
  private final Clock clock;
  private final float slopMultiplier;
  private final long staleEvictionThresholdMs;

  private volatile SizeLimits sizeLimits;

  EvictionManager(
      JournaledLruDiskCache diskCache,
      File cacheDirectory,
      FileSystem fileSystem,
      Journal journal,
      Looper workLooper,
      long maximumSizeBytes,
      float slopMultiplier,
      long staleEvictionThresholdMs,
      Clock clock) {
    Preconditions.checkArgument(maximumSizeBytes >= 0, "maximumSizeBytes must be >= 0");
    Preconditions.checkArgument(
        slopMultiplier >= 0f && !Float.isInfinite(slopMultiplier),
        "slopMultiplier must be finite and >= 0");
    this.diskCache = diskCache;
    this.cacheDirectory = cacheDirectory;
    this.fileSystem = fileSystem;
    this.journal = journal;
    this.workLooper = workLooper;
    this.slopMultiplier = slopMultiplier;
    this.clock = clock;
    this.staleEvictionThresholdMs = staleEvictionThresholdMs;

    long slopBytes = computeEvictionSlopBytes(maximumSizeBytes, slopMultiplier);
    sizeLimits = new SizeLimits(maximumSizeBytes, slopBytes);
    evictionHandler = new Handler(workLooper, new EvictionCallback());
  }

  private static long computeEvictionSlopBytes(long maximumSizeBytes, float slopMultiplier) {
    return Math.min(Math.round((double) maximumSizeBytes * slopMultiplier), MAXIMUM_EVICTION_SLOP);
  }

  /**
   * Sets maximumSizeBytes to a new size.
   *
   * <p>Must be called on a background thread.
   *
   * <p>Decreasing the maximumSizeBytes may schedule an eviction if the current cache size exceeds
   * the new maximumSizeBytes. Evictions will be scheduled and executed asynchronously. Therefore,
   * the eviction will happen based on the latest maximum cache size, not the maximum size at
   * scheduling.
   */
  synchronized void setMaximumSizeBytes(long newMaxSizeBytes) {
    Preconditions.checkArgument(newMaxSizeBytes >= 0, "newMaxSizeBytes must be >= 0");
    long originalMaxBytes = sizeLimits.maximumSizeBytes;
    long newSlopBytes = computeEvictionSlopBytes(newMaxSizeBytes, slopMultiplier);
    SizeLimits updatedLimits = new SizeLimits(newMaxSizeBytes, newSlopBytes);
    sizeLimits = updatedLimits;
    if (newMaxSizeBytes < originalMaxBytes) {
      maybeScheduleEviction(updatedLimits);
    }
  }

  @VisibleForTesting
  synchronized long getMaximumSizeBytes() {
    return sizeLimits.maximumSizeBytes;
  }

  @VisibleForTesting
  synchronized long getEvictionSlopBytes() {
    return sizeLimits.evictionSlopBytes;
  }

  /**
   * Schedules a journal eviction on a work thread if the journal size currently exceeds the allowed
   * cache size.
   */
  void maybeScheduleEviction() {
    maybeScheduleEviction(sizeLimits);
  }

  private void maybeScheduleEviction(SizeLimits currentLimits) {
    if (isEvictionRequired(currentLimits) && !evictionHandler.hasMessages(MessageIds.EVICT)) {
      evictionHandler.obtainMessage(MessageIds.EVICT).sendToTarget();
    }
  }

  private boolean isEvictionRequired(SizeLimits currentLimits) {
    return journal.getCurrentSizeBytes() > currentLimits.maxAllowedSizeWithSlop;
  }

  private void evictOnWorkThread() {
    if (!workLooper.equals(Looper.myLooper())) {
      throw new IllegalStateException(
          "Cannot call evictOnWorkThread on thread: " + Thread.currentThread().getName());
    }
    SizeLimits currentLimits = sizeLimits;
    List<String> staleEntriesKeys =
        staleEvictionThresholdMs == Long.MAX_VALUE
            ? Collections.emptyList()
            : journal.getStaleEntries(clock.currentTimeMillis() - staleEvictionThresholdMs);
    // Writes may queue up a number of eviction messages. After the first one runs, eviction may no
    // longer be necessary, so we simply ignore the message.
    if (!isEvictionRequired(currentLimits) && staleEntriesKeys.isEmpty()) {
      if (LOG_VERBOSE) {
        Log.v(TAG, "Ignoring eviction, not needed");
      }
      return;
    }
    if (LOG_DEBUG) {
      Log.d(TAG, "Starting eviction on work thread");
    }

    int successfullyDeletedCount = 0;
    int triedToDeleteEntries = staleEntriesKeys.size();
    if (!staleEntriesKeys.isEmpty()) {
      successfullyDeletedCount += diskCache.delete(staleEntriesKeys).size();
    }

    currentLimits = sizeLimits;
    long targetSize = currentLimits.targetSize;
    if (isEvictionRequired(currentLimits)) {
      long bytesToEvict = journal.getCurrentSizeBytes() - targetSize;
      if (bytesToEvict > 0) {
        List<String> leastRecentlyUsedKeys = journal.getLeastRecentlyUsed(bytesToEvict);
        triedToDeleteEntries += leastRecentlyUsedKeys.size();
        if (!leastRecentlyUsedKeys.isEmpty()) {
          successfullyDeletedCount += diskCache.delete(leastRecentlyUsedKeys).size();
        }
      }
    }

    if (triedToDeleteEntries == 0) {
      if (LOG_WARN) {
        Log.w(TAG, "Failed to find entries to evict.");
      }
      return;
    }

    if (LOG_DEBUG) {
      Log.d(
          TAG,
          "Ran eviction"
              + ", tried to delete: "
              + triedToDeleteEntries
              + " entries"
              + ", actually deleted: "
              + successfullyDeletedCount
              + " entries"
              + ", target journal : "
              + targetSize
              + ", journal size: "
              + journal.getCurrentSizeBytes()
              + ", file size: "
              + fileSystem.getDirectorySize(cacheDirectory));
    }
  }

  private static final class SizeLimits {
    final long maximumSizeBytes;
    final long evictionSlopBytes;
    final long maxAllowedSizeWithSlop;
    final long targetSize;

    SizeLimits(long maximumSizeBytes, long evictionSlopBytes) {
      this.maximumSizeBytes = maximumSizeBytes;
      this.evictionSlopBytes = evictionSlopBytes;
      this.maxAllowedSizeWithSlop =
          maximumSizeBytes > Long.MAX_VALUE - evictionSlopBytes
              ? Long.MAX_VALUE
              : maximumSizeBytes + evictionSlopBytes;
      this.targetSize = Math.max(0L, maximumSizeBytes - evictionSlopBytes);
    }
  }

  private class EvictionCallback implements Handler.Callback {
    @Override
    public boolean handleMessage(Message msg) {
      if (msg.what != MessageIds.EVICT) {
        return false;
      }
      evictOnWorkThread();
      return true;
    }
  }
}
