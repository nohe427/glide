package com.bumptech.glide.integration.sqljournaldiskcache;

import static com.google.common.truth.Truth.assertThat;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.Assert.assertThrows;

import com.bumptech.glide.integration.sqljournaldiskcache.EntryCache.Entry;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

@RunWith(JUnit4.class)
public final class EntryCacheTest {
  private static final int INACTIVE_EVICTION_OVERFLOW_COUNT = 6500;

  private final EntryCache entryCache = new EntryCache();
  private final List<ExecutorService> executorsToShutdown = new ArrayList<>();

  @After
  public void tearDown() {
    for (ExecutorService executor : executorsToShutdown) {
      executor.shutdownNow();
    }
  }

  private ExecutorService newExecutor(int threads) {
    ExecutorService executor = Executors.newFixedThreadPool(threads);
    executorsToShutdown.add(executor);
    return executor;
  }

  @Test
  public void get_fromInactiveEntries_isNotEvictedBeforeLocking() {
    String targetKey = "target";
    Entry initial = entryCache.get(targetKey);
    initial.acquireReadLock();
    initial.releaseReadLock();

    // Retrieve from inactiveEntries without locking yet.
    Entry retrieved = entryCache.get(targetKey);
    assertThat(retrieved).isSameInstanceAs(initial);

    // Overflow inactiveEntries beyond its 6000-entry capacity.
    for (int i = 0; i < INACTIVE_EVICTION_OVERFLOW_COUNT; i++) {
      Entry other = entryCache.get("overflow-" + i);
      other.acquireReadLock();
      other.releaseReadLock();
    }

    retrieved.acquireWriteLock();
    try {
      assertThat(entryCache.get(targetKey)).isSameInstanceAs(initial);
    } finally {
      retrieved.releaseWriteLock();
    }
  }

  @Test
  public void inactiveEntry_beyondLruCapacity_isEvicted() {
    String evictableKey = "evictable";
    Entry initial = entryCache.acquireReadLock(evictableKey);
    initial.setPresent(new File("evictable"));
    initial.releaseReadLock();

    for (int i = 0; i < INACTIVE_EVICTION_OVERFLOW_COUNT; i++) {
      Entry other = entryCache.acquireReadLock("overflow-" + i);
      other.releaseReadLock();
    }

    Entry reallocated = entryCache.get(evictableKey);
    assertThat(reallocated).isNotSameInstanceAs(initial);
    assertThat(reallocated.isStateKnown()).isFalse();
  }

  @Test
  public void acquireReadAndWriteLocks_pinEntriesAcrossInactiveEviction() {
    String readKey = "readKey";
    String writeKey = "writeKey";

    // Seed both into inactiveEntries first.
    entryCache.acquireReadLock(readKey).releaseReadLock();
    entryCache.acquireReadLock(writeKey).releaseReadLock();

    Entry readEntry = entryCache.acquireReadLock(readKey);
    Entry writeEntry = entryCache.acquireWriteLock(writeKey);
    try {
      for (int i = 0; i < INACTIVE_EVICTION_OVERFLOW_COUNT; i++) {
        Entry other = entryCache.acquireReadLock("filler-" + i);
        other.releaseReadLock();
      }

      assertThat(entryCache.get(readKey)).isSameInstanceAs(readEntry);
      assertThat(entryCache.get(writeKey)).isSameInstanceAs(writeEntry);
    } finally {
      writeEntry.releaseWriteLock();
      readEntry.releaseReadLock();
    }
  }

  @Test
  public void clear_preservesLockedEntriesAndResetsState_whileDroppingInactiveEntries() {
    String readKey = "readKey";
    String writeKey = "writeKey";
    String inactiveKey = "inactiveKey";

    Entry readEntry = entryCache.acquireReadLock(readKey);
    readEntry.setPresent(new File("read"));

    Entry writeEntry = entryCache.acquireWriteLock(writeKey);
    writeEntry.setPresent(new File("write"));

    Entry inactiveEntry = entryCache.acquireReadLock(inactiveKey);
    inactiveEntry.setPresent(new File("inactive"));
    inactiveEntry.releaseReadLock();

    entryCache.clear();

    try {
      assertThat(entryCache.get(readKey)).isSameInstanceAs(readEntry);
      assertThat(readEntry.isStateKnown()).isFalse();
      assertThat(readEntry.isPresent()).isFalse();
      assertThat(readEntry.getFile()).isNull();

      assertThat(entryCache.get(writeKey)).isSameInstanceAs(writeEntry);
      assertThat(writeEntry.isStateKnown()).isFalse();
      assertThat(writeEntry.isPresent()).isFalse();
      assertThat(writeEntry.getFile()).isNull();

      assertThat(entryCache.get(inactiveKey)).isNotSameInstanceAs(inactiveEntry);
    } finally {
      writeEntry.releaseWriteLock();
      readEntry.releaseReadLock();
    }
  }

  @Test
  public void clear_preservesWriteLockIdentityAndExclusivityAcrossThreads() throws Exception {
    String key = "shared";
    Entry firstEntry = entryCache.acquireWriteLock(key);
    entryCache.clear();

    AtomicBoolean firstReleased = new AtomicBoolean(false);
    AtomicBoolean secondObservedFirstReleased = new AtomicBoolean(false);
    AtomicReference<Entry> secondEntryRef = new AtomicReference<>();
    CountDownLatch workerStarted = new CountDownLatch(1);
    CountDownLatch workerDone = new CountDownLatch(1);

    Thread worker =
        new Thread(
            () -> {
              workerStarted.countDown();
              Entry second = entryCache.acquireWriteLock(key);
              try {
                secondEntryRef.set(second);
                secondObservedFirstReleased.set(firstReleased.get());
              } finally {
                second.releaseWriteLock();
                workerDone.countDown();
              }
            },
            "entry-cache-clear-writer");
    worker.start();

    assertThat(workerStarted.await(10, SECONDS)).isTrue();
    // Wait until the worker thread actually parks on firstEntry's writeLock.
    long deadlineNanos = System.nanoTime() + SECONDS.toNanos(10);
    while (worker.getState() != Thread.State.WAITING
        && worker.getState() != Thread.State.TIMED_WAITING) {
      assertThat(System.nanoTime()).isLessThan(deadlineNanos);
      Thread.yield();
    }

    assertThat(entryCache.get(key)).isSameInstanceAs(firstEntry);
    firstReleased.set(true);
    firstEntry.releaseWriteLock();

    assertThat(workerDone.await(10, SECONDS)).isTrue();
    worker.join(SECONDS.toMillis(10));
    assertThat(secondEntryRef.get()).isSameInstanceAs(firstEntry);
    assertThat(secondObservedFirstReleased.get()).isTrue();
  }

  @Test
  public void releaseWithoutAcquire_throwsIllegalMonitorStateAndKeepsLifecycleIntact()
      throws Exception {
    Entry fresh = entryCache.get("fresh");
    assertThrows(IllegalMonitorStateException.class, fresh::releaseWriteLock);
    assertThrows(IllegalMonitorStateException.class, fresh::releaseReadLock);

    Entry freshLocked = entryCache.acquireWriteLock("fresh");
    freshLocked.releaseWriteLock();

    Entry reused = entryCache.acquireReadLock("reused");
    reused.releaseReadLock();
    Entry retrieved = entryCache.get("reused");
    assertThrows(IllegalMonitorStateException.class, retrieved::releaseReadLock);
    assertThrows(IllegalMonitorStateException.class, retrieved::releaseWriteLock);
    Entry relocked = entryCache.acquireWriteLock("reused");
    assertThat(relocked).isSameInstanceAs(reused);
    relocked.releaseWriteLock();

    // Another thread releasing an active entry it does not own must not corrupt lockCount.
    ExecutorService executor = newExecutor(1);
    CountDownLatch locked = new CountDownLatch(1);
    CountDownLatch allowUnlock = new CountDownLatch(1);
    AtomicReference<Entry> heldEntry = new AtomicReference<>();
    Future<Void> holder =
        executor.submit(
            () -> {
              Entry entry = entryCache.acquireWriteLock("held");
              heldEntry.set(entry);
              locked.countDown();
              assertThat(allowUnlock.await(10, SECONDS)).isTrue();
              entry.releaseWriteLock();
              return null;
            });

    assertThat(locked.await(10, SECONDS)).isTrue();
    assertThrows(
        IllegalMonitorStateException.class, () -> entryCache.get("held").releaseWriteLock());

    entryCache.clear();
    assertThat(entryCache.get("held")).isSameInstanceAs(heldEntry.get());

    allowUnlock.countDown();
    holder.get(10, SECONDS);
  }

  @Test
  public void concurrentAcquireReleaseAndClear_preservesReadWriteMutualExclusion() throws Exception {
    int threadCount = 4;
    int iterationsPerThread = 400;
    String hotKey = "hotKey";
    File expectedFile = new File("hotFile");
    ExecutorService executor = newExecutor(threadCount);
    CyclicBarrier startBarrier = new CyclicBarrier(threadCount);
    AtomicInteger activeReaders = new AtomicInteger(0);
    AtomicInteger activeWriters = new AtomicInteger(0);

    List<Callable<Void>> tasks = new ArrayList<>(threadCount);
    for (int t = 0; t < threadCount; t++) {
      final int threadIdx = t;
      tasks.add(
          () -> {
            startBarrier.await(10, SECONDS);
            for (int i = 0; i < iterationsPerThread; i++) {
              if ((i + threadIdx) % 5 == 0) {
                Entry entry = entryCache.acquireWriteLock(hotKey);
                try {
                  assertThat(activeWriters.incrementAndGet()).isEqualTo(1);
                  assertThat(activeReaders.get()).isEqualTo(0);
                  if (i % 10 == 0) {
                    entry.setPresent(expectedFile);
                  } else {
                    entry.setNotPresent();
                  }
                  assertThat(activeReaders.get()).isEqualTo(0);
                  assertThat(activeWriters.decrementAndGet()).isEqualTo(0);
                } finally {
                  entry.releaseWriteLock();
                }
              } else {
                Entry entry = entryCache.acquireReadLock(hotKey);
                try {
                  activeReaders.incrementAndGet();
                  assertThat(activeWriters.get()).isEqualTo(0);
                  synchronized (entry) {
                    if (entry.isStateKnown() && entry.isPresent()) {
                      assertThat(entry.getFile()).isEqualTo(expectedFile);
                    }
                  }
                  assertThat(activeWriters.get()).isEqualTo(0);
                  activeReaders.decrementAndGet();
                } finally {
                  entry.releaseReadLock();
                }
              }
              if ((i + threadIdx) % 29 == 0) {
                entryCache.clear();
              }
            }
            return null;
          });
    }

    List<Future<Void>> futures = executor.invokeAll(tasks);
    for (Future<Void> future : futures) {
      future.get(10, SECONDS);
    }
  }

  @Test
  public void concurrentReaders_setPresentUnderReadLock_neverObserveNullFile() throws Exception {
    int readerThreads = 3;
    int rounds = 200;
    String key = "raceKey";
    File expectedFile = new File("raceFile");
    ExecutorService executor = newExecutor(readerThreads);

    for (int round = 0; round < rounds; round++) {
      Entry resetEntry = entryCache.acquireWriteLock(key);
      resetEntry.setUnknown();
      resetEntry.releaseWriteLock();

      CyclicBarrier barrier = new CyclicBarrier(readerThreads);
      List<Callable<Void>> readers = new ArrayList<>(readerThreads);
      for (int r = 0; r < readerThreads; r++) {
        final int readerIdx = r;
        readers.add(
            () -> {
              Entry entry = entryCache.acquireReadLock(key);
              try {
                barrier.await(10, SECONDS);
                if (readerIdx == 0) {
                  entry.setPresent(expectedFile);
                } else {
                  for (int spin = 0; spin < 200; spin++) {
                    if (entry.isPresent()) {
                      assertThat(entry.getFile()).isEqualTo(expectedFile);
                      break;
                    }
                  }
                }
              } finally {
                entry.releaseReadLock();
              }
              return null;
            });
      }

      List<Future<Void>> futures = executor.invokeAll(readers);
      for (Future<Void> future : futures) {
        future.get(10, SECONDS);
      }
    }
  }
}
