package com.bumptech.glide.integration.sqljournaldiskcache;

import android.os.HandlerThread;
import android.os.Looper;
import android.os.Process;
import android.util.Log;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import com.bumptech.glide.util.Preconditions;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * An Lru disk cache that stores each entry as a single File and uses a SQL based journal to track
 * sizes and eviction order.
 *
 * <p>Operations are not guaranteed and will silently fail in unexpected cases.
 *
 * <p>The size of the cache is approximate and will be exceeded for short periods of time. Failure
 * cases may leave behind temporary files that should be cleaned up in the future when the cache is
 * re-opened or when operations are attempted again.
 *
 * <p>This class is thread safe and may be accessed from multiple threads simultaneously.
 */
final class JournaledLruDiskCache {
  private static final String TAG = "DiskCache";
  private static final String CANARY_FILE_NAME = "cache_canary";
  // You must restart the app after enabling these logs for the change to take affect.
  // We cache isLoggable to avoid the performance hit of checking repeatedly.
  private static final boolean LOG_WARN = Log.isLoggable(TAG, Log.WARN);
  private static final boolean LOG_VERBOSE = Log.isLoggable(TAG, Log.VERBOSE);
  // The fraction of the maximum byte size of the cache we will allow the cache to go over before
  // triggering an eviction.
  private static final float DEFAULT_EVICTION_SLOP_MULTIPLIER = 0.05f;
  // The number of items we will queue to update the date modified time of in batches.
  private static final int DEFAULT_UPDATE_MODIFIED_TIME_BATCH_SIZE = 20;

  static final String TEMP_FILE_INDICATOR = ".tmp";

  private final File cacheDirectory;
  private final FileSystem fileSystem;
  private final Journal journal;
  // We use this File to determine if the system has wiped out our cache directory, which it may do
  // at any time. If the File is not present, then either we've never opened the cache for the given
  // directory before, or the cache was wiped.
  private final File canaryFile;
  private final EvictionManager evictionManager;
  private final RecoveryManager recoveryManager;
  private final EntryCache entries = new EntryCache();
  private final ReentrantReadWriteLock lifecycleLock = new ReentrantReadWriteLock();

  private volatile boolean isOpen;
  private volatile long clearGeneration;

  /**
   * @param cacheDirectory The directory in which the cache should store its files (Warning: the
   *     cache will delete all Files in the given directory. The directory should not be used to
   *     store any other content).
   * @param maximumSizeBytes The target maximum size in bytes. The cache size may briefly exceed
   *     this size by up to around 25mb depending on the size, thread scheduling, and the number of
   *     failed requests.
   */
  JournaledLruDiskCache(
      File cacheDirectory,
      DiskCacheDbHelper diskCacheDbHelper,
      long maximumSizeBytes,
      long staleEvictionThresholdMs,
      Clock clock) {
    this(
        cacheDirectory,
        diskCacheDbHelper,
        new FileSystem() {},
        maximumSizeBytes,
        getBackgroundLooper(),
        DEFAULT_EVICTION_SLOP_MULTIPLIER,
        DEFAULT_UPDATE_MODIFIED_TIME_BATCH_SIZE,
        staleEvictionThresholdMs,
        clock);
  }

  @VisibleForTesting
  JournaledLruDiskCache(
      File cacheDirectory,
      DiskCacheDbHelper diskCacheDbHelper,
      FileSystem fileSystem,
      long maximumSizeBytes,
      Looper workLooper,
      float slopMultiplier,
      int updateModifiedTimeBatchSize,
      long staleEvictionThresholdMs,
      Clock clock) {
    Preconditions.checkArgument(
        updateModifiedTimeBatchSize >= 1, "updated modified time batch size must be >= 1");
    this.cacheDirectory = cacheDirectory;
    this.fileSystem = fileSystem;

    journal = new Journal(diskCacheDbHelper, workLooper, updateModifiedTimeBatchSize, clock);
    canaryFile = new File(cacheDirectory, CANARY_FILE_NAME);

    evictionManager =
        new EvictionManager(
            this,
            cacheDirectory,
            fileSystem,
            journal,
            workLooper,
            maximumSizeBytes,
            slopMultiplier,
            staleEvictionThresholdMs,
            clock);
    recoveryManager = new RecoveryManager(this, cacheDirectory, journal, workLooper);
  }

  private static Looper getBackgroundLooper() {
    HandlerThread workThread =
        new HandlerThread("disk_cache_journal", Process.THREAD_PRIORITY_BACKGROUND);
    workThread.start();
    return workThread.getLooper();
  }

  @SuppressWarnings("checkstyle:UnnecessaryParentheses") // Readability
  private void openIfNotOpen() {
    if (!isOpen) {
      lifecycleLock.writeLock().lock();
      try {
        if (!isOpen) {
          ensureCacheDirectoryExists();
          journal.open();
          isOpen = true;
          recoveryManager.triggerRecovery();
        }
      } finally {
        lifecycleLock.writeLock().unlock();
      }
    }
  }

  @SuppressWarnings("checkstyle:UnnecessaryParentheses") // Readability
  private void ensureCacheDirectoryExists() {
    boolean createdDirectory =
        cacheDirectory.mkdirs() || (cacheDirectory.exists() && cacheDirectory.isDirectory());
    if (!createdDirectory) {
      throw new IllegalStateException("Failed to create cache directory: " + cacheDirectory);
    }
  }

  // TODO(judds): rather than polling, we should use Android's FileObserver.
  private void verifyCanaryOrClear() {
    if (fileSystem.exists(canaryFile)) {
      return;
    }

    lifecycleLock.writeLock().lock();
    try {
      if (fileSystem.exists(canaryFile)) {
        return;
      }
      if (LOG_WARN) {
        Log.w(TAG, "Failed to find canary file, clearing disk cache");
      }
      clear();
    } finally {
      lifecycleLock.writeLock().unlock();
    }
  }

  private void touchCanaryFile() {
    try {
      if (!fileSystem.createNewFile(canaryFile) && LOG_WARN) {
        Log.w(TAG, "Failed to create new canary file");
      }
    } catch (IOException e) {
      if (LOG_WARN) {
        Log.w(TAG, "Threw creating canary", e);
      }
    }
  }

  long getCurrentSizeBytes() {
    openIfNotOpen();
    lifecycleLock.readLock().lock();
    try {
      return journal.getCurrentSizeBytes();
    } finally {
      lifecycleLock.readLock().unlock();
    }
  }

  /**
   * Makes a best effort attempt to delete all Files and clear the journal.
   *
   * <p>In progress writes may still complete and/or leave behind partial data.
   */
  public void clear() {
    lifecycleLock.writeLock().lock();
    try {
      if (LOG_WARN) {
        Log.w(TAG, "Clearing cache and deleting all entries!");
      }
      openIfNotOpen();
      fileSystem.deleteAll(cacheDirectory);
      journal.clear();
      entries.clear();
      ensureCacheDirectoryExists();
      touchCanaryFile();
      clearGeneration++;
    } finally {
      lifecycleLock.writeLock().unlock();
    }
  }

  /**
   * Attempts to delete any content currently in the cache for the given key.
   *
   * <p>If no entry for the given key is found, this method will silently fail. If an entry is
   * found, it is possible the File deletion will fail and be re-attempted in the future.
   */
  public void delete(String key) {
    delete(Collections.singletonList(key));
  }

  List<String> delete(List<String> keys) {
    openIfNotOpen();
    if (keys.isEmpty()) {
      return Collections.emptyList();
    }
    if (keys.size() == 1) {
      return deleteSortedBatch(keys);
    }
    List<String> sortedUniqueKeys = sortAndDeduplicateKeys(keys);
    List<String> successfullyDeleted = new ArrayList<>(sortedUniqueKeys.size());
    for (int start = 0; start < sortedUniqueKeys.size(); start += Journal.DELETE_BATCH_SIZE) {
      int end = Math.min(sortedUniqueKeys.size(), start + Journal.DELETE_BATCH_SIZE);
      List<String> batch =
          start == 0 && end == sortedUniqueKeys.size()
              ? sortedUniqueKeys
              : sortedUniqueKeys.subList(start, end);
      successfullyDeleted.addAll(deleteSortedBatch(batch));
    }
    return successfullyDeleted;
  }

  private static List<String> sortAndDeduplicateKeys(List<String> keys) {
    List<String> sorted = new ArrayList<>(keys);
    Collections.sort(sorted);
    int writeIdx = 0;
    String prev = null;
    for (int i = 0; i < sorted.size(); i++) {
      String key = sorted.get(i);
      if (prev == null || !prev.equals(key)) {
        if (writeIdx != i) {
          sorted.set(writeIdx, key);
        }
        writeIdx++;
        prev = key;
      }
    }
    return writeIdx == sorted.size() ? sorted : sorted.subList(0, writeIdx);
  }

  private List<String> deleteSortedBatch(List<String> batch) {
    List<EntryCache.Entry> lockedEntries = new ArrayList<>(batch.size());
    try {
      for (int i = 0; i < batch.size(); i++) {
        lockedEntries.add(entries.acquireWriteLock(batch.get(i)));
      }
      lifecycleLock.readLock().lock();
      try {
        journal.markPendingDelete(batch);
        List<String> successfullyDeleted = new ArrayList<>(batch.size());
        for (int i = 0; i < batch.size(); i++) {
          String key = batch.get(i);
          File file = getCacheFile(key);
          if (fileSystem.delete(file) || !fileSystem.exists(file)) {
            successfullyDeleted.add(key);
          } else if (LOG_WARN) {
            Log.w(TAG, "Failed to delete file: " + file);
          }
          lockedEntries.get(i).setNotPresent();
        }
        journal.delete(successfullyDeleted);
        return successfullyDeleted;
      } finally {
        lifecycleLock.readLock().unlock();
      }
    } finally {
      for (int i = lockedEntries.size() - 1; i >= 0; i--) {
        lockedEntries.get(i).releaseWriteLock();
      }
    }
  }

  /**
   * Returns a File committed previously for the given key, or {@code null} if no such File exists.
   *
   * <p>If a write is in progress but not yet committed for the given key, this method will return
   * {@code null} immediately, just as if the key were simply not present.
   */
  public File get(String key) {
    long startTime = LOG_VERBOSE ? getLogTime() : 0L;
    openIfNotOpen();
    final File result;
    boolean canaryMissing = false;
    EntryCache.Entry entry = entries.acquireReadLock(key);
    try {
      final boolean isStateKnown;
      final boolean isPresent;
      final File cachedFile;
      final int generation;
      synchronized (entry) {
        isStateKnown = entry.isStateKnown();
        isPresent = entry.isPresent();
        cachedFile = entry.getFile();
        generation = entry.getGeneration();
      }
      if (isStateKnown) {
        if (isPresent) {
          if (fileSystem.exists(canaryFile)) {
            result = cachedFile;
          } else {
            canaryMissing = true;
            result = null;
          }
        } else {
          result = null;
        }
      } else {
        File cacheFile = getCacheFile(key);
        if (fileSystem.exists(cacheFile)) {
          result = entry.setPresentIfGenerationMatches(cacheFile, generation) ? cacheFile : null;
        } else {
          entry.setNotPresentIfGenerationMatches(generation);
          result = null;
        }
      }
      if (result != null) {
        journal.get(key);
      }

      if (LOG_VERBOSE) {
        Log.v(TAG, "Completed get in: " + getElapsedTime(startTime) + ", key: " + key);
      }
    } finally {
      entry.releaseReadLock();
    }
    if (canaryMissing) {
      verifyCanaryOrClear();
      return null;
    }

    return result;
  }

  /**
   * Starts a put for the given key and returns a temporary {@link File} to which the caller can
   * write data, or {@code null} if an edit is already in progress for the given Key, or if a
   * committed entry already exists for the given key.
   *
   * <p>Callers should call {@link #commitPut(String, File)} with the given key and the {@link File}
   * returned from this method after they finish writing data to make the data they have written
   * available to calls to {@link #get(String)}. If an error occurs while writing data, callers can
   * omit calling {@link #commitPut(String, File)} and use {@link #abortPutIfNotCommitted(String,
   * File)} to cleanup any partial {@link File Files}.
   *
   * <p>Callers must call {@link #abortPutIfNotCommitted(String, File)} regardless of whether or not
   * their write succeeds. The expected pattern is as follows:
   *
   * <pre>{@code
   * File tempFile = cache.beginPut(key);
   * try {
   *   if (tempFile != null && writeToFile(someData, tempFile)) {
   *    cache.commitPut(key, tempFile);
   *   }
   * } finally {
   *   cache.abortIfNotCommitted(key, tempFile);
   * }
   * }</pre>
   *
   * <p>Until the caller calls {@link #abortPutIfNotCommitted(String, File)}, a lock is held that
   * will block future calls to this method for the given key.
   *
   * <p>The returned {@link File} may contain partial data if a previous write to this key failed.
   * Callers should not assume it is safe to append to the File without first clearing it.
   */
  @Nullable
  public File beginPut(String key) {
    long startTime = LOG_VERBOSE ? getLogTime() : 0L;
    openIfNotOpen();
    verifyCanaryOrClear();
    EntryCache.Entry entry = entries.acquireWriteLock(key);
    boolean lockHandedOff = false;
    try {
      // Hold lifecycleLock.readLock() after entry's write lock (matching commitPut/delete) so
      // clear() cannot delete files, reset EntryCache, and increment clearGeneration between
      // exists() and updating entry state.
      lifecycleLock.readLock().lock();
      try {
        File permanentFile = getCacheFile(key);
        if (fileSystem.exists(permanentFile)) {
          entry.setPresent(permanentFile);
          lockHandedOff = true;
          return null;
        }

        entry.beginWrite(clearGeneration);
      } finally {
        lifecycleLock.readLock().unlock();
      }
      File result = getTempFile(key);
      if (LOG_VERBOSE) {
        Log.v(TAG, "Completed begin put in: " + getElapsedTime(startTime) + ", key: " + key);
      }
      lockHandedOff = true;
      return result;
    } finally {
      if (!lockHandedOff) {
        entry.releaseWriteLock();
      }
    }
  }

  /**
   * Updates the size of the cache based on the data in the given temporary file and renames the
   * given temporary File to its permanent equivalent and makes it available to calls from {@link
   * #get(String)}.
   *
   * <p>The given {@link File} must be a {@link File} returned from {@link #get(String)} for the
   * given key. No validation is performed to verify either that the given {@link File} is a
   * legitimate temporary file from this cache or that the given {@link File} matches the given key.
   *
   * <p>It is possible this commit may fail silently, there is no guarantee that the data in the
   * given {@link File} will actually be available from {@link #get(String)}} when this method
   * completes. In practice commits should fail rarely unless insufficient storage is available or
   * the cache's directory or files are manipulated by a third party.
   *
   * <p>If the commit does fail, it will do so in one of two ways:
   *
   * <ul>
   *   <li>Prior to or while writing the entry to the journal
   *   <li>After writing the entry to the journal prior to or while renaming the temporary file to
   *       the permanent file.
   * </ul>
   *
   * If the commit fails prior to writing the entry to the journal, the dangling temporary File will
   * be found during recovery and deleted. If the commit fails after writing the entry to the
   * journal, the temporary file will be found during recovery and deleted and the corresponding
   * journal entry will also be deleted. The absence of a temporary File for a given key is assumed
   * to mean that either no entry exists, or the entry is committed and may be read.
   *
   * @throws IllegalStateException If this method wasn't preceded by a call to {@link
   *     #beginPut(String)} for the given key.
   */
  public void commitPut(String key, File temp) {
    long startTime = LOG_VERBOSE ? getLogTime() : 0L;
    EntryCache.Entry entry = entries.get(key);
    lifecycleLock.readLock().lock();
    try {
      long totalBytesAdded = fileSystem.length(temp);
      boolean shouldVerifyTempExists =
          totalBytesAdded == 0L || entry.getBeginPutClearGeneration() != clearGeneration;
      if (shouldVerifyTempExists && !fileSystem.exists(temp)) {
        return;
      }

      journal.put(key, totalBytesAdded);
      entry.setHasUncommittedJournalPut();

      if (LOG_VERBOSE) {
        Log.v(TAG, "Completed insertIntoDb in: " + getElapsedTime(startTime));
      }

      long startRenameTime = LOG_VERBOSE ? getLogTime() : 0L;
      File permanentFile = getCacheFile(key);

      boolean isRenameSuccessful = fileSystem.rename(temp, permanentFile);
      // If we fail to rename the file, we will try to recover in our next recovery phase.
      if (isRenameSuccessful) {
        if (LOG_VERBOSE) {
          Log.v(TAG, "Successfully renamed in: " + getElapsedTime(startRenameTime));
        }
        entry.setPresent(permanentFile);
      } else if (LOG_WARN) {
        Log.w(TAG, "Failed to rename file" + ", from: " + temp + ", to: " + permanentFile);
      }
    } finally {
      lifecycleLock.readLock().unlock();
    }

    evictionManager.maybeScheduleEviction();

    if (LOG_VERBOSE) {
      Log.v(
          TAG,
          "Completed commitPut in: "
              + getElapsedTime(startTime)
              + ", current size: "
              + journal.getCurrentSizeBytes()
              + ", key: "
              + key);
    }
  }

  /**
   * Releases the write lock for the given key and, if the write was not committed, cleans up the
   * given temporary File and the corresponding journal entry for the given Key.
   *
   * <p>A write is assumed to have not been committed if the given temporary File still exists.
   */
  public void abortPutIfNotCommitted(String key, File temp) {
    abortPutIfNotCommitted(key, temp, /* staleTempDeleted= */ false);
  }

  void abortPutIfNotCommitted(String key, File temp, boolean staleTempDeleted) {
    EntryCache.Entry entry = entries.get(key);
    try {
      if (temp != null && !entry.isPresent()) {
        lifecycleLock.readLock().lock();
        try {
          // If the temporary File still exists, or we inserted a journal entry whose rename did
          // not succeed, or a stale temporary File was deleted before a failed write, roll back
          // the journal entry and clear any stale Entry state.
          if (fileSystem.delete(temp) || entry.hasUncommittedJournalPut() || staleTempDeleted) {
            journal.abortPut(key);
            entry.setUnknown();
          }
        } finally {
          lifecycleLock.readLock().unlock();
        }
      }
    } finally {
      entry.releaseWriteLock();
    }
  }

  void recoverPartialWrite(File temp) {
    String key = keyFromFile(temp);
    EntryCache.Entry entry = entries.acquireWriteLock(key);
    try {
      // Try to delete the temporary file, if it fails, we will try again in the next recovery
      // phase.
      boolean deleted = temp.delete();
      if (!deleted) {
        if (LOG_WARN) {
          Log.w(TAG, "Failed to cleanup in progress write: " + temp);
        }
        // The write lock prevents us from directly racing with an in progress write. However when
        // the write lock is released, we will get to run. If the write completed successfully,
        // the
        // temp file will no longer exist, but the entry will. We do not want to delete the entry
        // just because we happened to try to run recovery during the write.
        return;
      }
      delete(key);
    } finally {
      entry.releaseWriteLock();
    }
  }

  private String keyFromFile(File file) {
    String name = file.getName();
    final String key;
    if (name.endsWith(TEMP_FILE_INDICATOR)) {
      key = name.substring(0, name.length() - TEMP_FILE_INDICATOR.length());
    } else {
      key = name;
    }
    return key;
  }

  /**
   * Sets the maximum size of the cache to a new size in bytes.
   *
   * <p>Must be called on a background thread.
   *
   * <p>The EvictionManager manages the sizing of the cache. Decreasing the size may schedule an
   * eviction if the current cache size exceeds newMaximumSizeBytes. Evictions will be scheduled and
   * executed asynchronously. Therefore, the eviction will happen based on the latest maximum cache
   * size, not the maximum size at scheduling.
   */
  public void setMaximumSizeBytes(long newMaximumSizeBytes) {
    Preconditions.checkArgument(newMaximumSizeBytes >= 0, "newMaximumSizeBytes must be >= 0");
    openIfNotOpen();
    evictionManager.setMaximumSizeBytes(newMaximumSizeBytes);
  }

  private File getCacheFile(String key) {
    return new File(cacheDirectory, key);
  }

  private File getTempFile(String key) {
    return new File(cacheDirectory, key + TEMP_FILE_INDICATOR);
  }

  private static long getLogTime() {
    return System.currentTimeMillis();
  }

  private static long getElapsedTime(long startTime) {
    return getLogTime() - startTime;
  }
}
