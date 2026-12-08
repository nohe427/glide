package com.bumptech.glide.integration.sqljournaldiskcache;

import androidx.annotation.GuardedBy;
import androidx.annotation.Nullable;
import androidx.collection.ArrayMap;
import com.bumptech.glide.util.LruCache;
import com.bumptech.glide.util.Preconditions;
import com.bumptech.glide.util.Synthetic;
import java.io.File;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Maintains an LRU cache of {@link String} keys to {@link Entry Entrys} where each entry contains a
 * read/write lock used to guarantee state and entries that are currently locked are guaranteed not
 * to be evicted.
 */
final class EntryCache {
  @GuardedBy("this")
  private final ArrayMap<String, Entry> activeEntries = new ArrayMap<>();

  @GuardedBy("this")
  private final LruCache<String, Entry> inactiveEntries = new LruCache<>(6000);

  synchronized void clear() {
    for (int i = activeEntries.size() - 1; i >= 0; i--) {
      Entry entry = activeEntries.valueAt(i);
      if (entry.lockCount > 0) {
        entry.clearState();
      } else {
        activeEntries.removeAt(i);
      }
    }
    inactiveEntries.clearMemory();
  }

  synchronized Entry get(String key) {
    Entry entry = activeEntries.get(key);
    if (entry == null) {
      entry = inactiveEntries.remove(key);
      if (entry == null) {
        entry = new Entry(key, this);
      }
      activeEntries.put(key, entry);
    }
    return entry;
  }

  Entry acquireReadLock(String key) {
    Entry entry = pinForLock(key);
    boolean locked = false;
    try {
      entry.lockRead();
      locked = true;
    } finally {
      if (!locked) {
        decrementLockCount(entry);
      }
    }
    return entry;
  }

  Entry acquireWriteLock(String key) {
    Entry entry = pinForLock(key);
    boolean locked = false;
    try {
      entry.lockWrite();
      locked = true;
    } finally {
      if (!locked) {
        decrementLockCount(entry);
      }
    }
    return entry;
  }

  private synchronized Entry pinForLock(String key) {
    Entry entry = get(key);
    entry.lockCount++;
    return entry;
  }

  @Synthetic
  synchronized void incrementLockCount(Entry entry) {
    entry.lockCount++;
    if (entry.lockCount == 1) {
      inactiveEntries.remove(entry.key);
      activeEntries.put(entry.key, entry);
    }
  }

  @Synthetic
  synchronized void decrementLockCount(Entry entry) {
    entry.lockCount--;
    demoteIfUnlocked(entry);
  }

  @Synthetic
  synchronized void demoteIfUnlocked(Entry entry) {
    if (entry.lockCount == 0 && activeEntries.get(entry.key) == entry) {
      activeEntries.remove(entry.key);
      inactiveEntries.put(entry.key, entry);
    }
  }

  static final class Entry {
    private final ReentrantReadWriteLock readWriteLock = new ReentrantReadWriteLock();
    @Synthetic final String key;
    private final EntryCache cache;

    // Guarded by cache's intrinsic monitor.
    @Synthetic int lockCount;

    @GuardedBy("this")
    private State state = State.UNKNOWN;

    @GuardedBy("this")
    @Nullable
    private File file;

    @GuardedBy("this")
    private int generation;

    @GuardedBy("this")
    private boolean hasUncommittedJournalPut;

    @GuardedBy("this")
    private long beginPutClearGeneration;

    Entry(String key, EntryCache cache) {
      this.key = key;
      this.cache = cache;
    }

    @Nullable
    synchronized File getFile() {
      return file;
    }

    synchronized boolean isStateKnown() {
      return state != State.UNKNOWN;
    }

    synchronized boolean isPresent() {
      return state == State.PRESENT;
    }

    synchronized int getGeneration() {
      return generation;
    }

    synchronized void setPresent(File file) {
      Preconditions.checkNotNull(file);
      this.file = file;
      state = State.PRESENT;
      hasUncommittedJournalPut = false;
    }

    synchronized boolean setPresentIfGenerationMatches(File file, int expectedGeneration) {
      Preconditions.checkNotNull(file);
      if (generation != expectedGeneration) {
        return false;
      }
      if (state == State.UNKNOWN) {
        this.file = file;
        state = State.PRESENT;
        hasUncommittedJournalPut = false;
      }
      return true;
    }

    synchronized void beginWrite(long clearGeneration) {
      if (state == State.PRESENT) {
        state = State.NOT_PRESENT;
        file = null;
      }
      hasUncommittedJournalPut = false;
      beginPutClearGeneration = clearGeneration;
    }

    synchronized long getBeginPutClearGeneration() {
      return beginPutClearGeneration;
    }

    synchronized void setHasUncommittedJournalPut() {
      hasUncommittedJournalPut = true;
    }

    synchronized boolean hasUncommittedJournalPut() {
      return hasUncommittedJournalPut;
    }

    synchronized void setUnknown() {
      state = State.UNKNOWN;
      file = null;
      hasUncommittedJournalPut = false;
    }

    synchronized void setNotPresent() {
      state = State.NOT_PRESENT;
      file = null;
      hasUncommittedJournalPut = false;
    }

    synchronized void setNotPresentIfGenerationMatches(int expectedGeneration) {
      if (generation == expectedGeneration && state == State.UNKNOWN) {
        setNotPresent();
      }
    }

    synchronized void clearState() {
      state = State.UNKNOWN;
      file = null;
      hasUncommittedJournalPut = false;
      generation++;
    }

    void acquireReadLock() {
      cache.incrementLockCount(this);
      boolean locked = false;
      try {
        lockRead();
        locked = true;
      } finally {
        if (!locked) {
          cache.decrementLockCount(this);
        }
      }
    }

    void releaseReadLock() {
      try {
        readWriteLock.readLock().unlock();
      } catch (IllegalMonitorStateException e) {
        cache.demoteIfUnlocked(this);
        throw e;
      }
      cache.decrementLockCount(this);
    }

    void acquireWriteLock() {
      cache.incrementLockCount(this);
      boolean locked = false;
      try {
        lockWrite();
        locked = true;
      } finally {
        if (!locked) {
          cache.decrementLockCount(this);
        }
      }
    }

    void releaseWriteLock() {
      try {
        readWriteLock.writeLock().unlock();
      } catch (IllegalMonitorStateException e) {
        cache.demoteIfUnlocked(this);
        throw e;
      }
      cache.decrementLockCount(this);
    }

    @Synthetic
    void lockRead() {
      readWriteLock.readLock().lock();
    }

    @Synthetic
    void lockWrite() {
      readWriteLock.writeLock().lock();
    }

    private enum State {
      UNKNOWN,
      PRESENT,
      NOT_PRESENT,
    }
  }
}
