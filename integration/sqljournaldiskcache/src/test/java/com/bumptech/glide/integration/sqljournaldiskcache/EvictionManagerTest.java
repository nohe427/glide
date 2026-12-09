package com.bumptech.glide.integration.sqljournaldiskcache;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.bumptech.glide.integration.sqljournaldiskcache.DiskCacheUtils.DiskCacheDirRule;
import java.io.File;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class EvictionManagerTest {
  private static final long MB = 1024L * 1024L;
  private static final long KB = 1024L;
  private static final float DEFAULT_SLOP_MULTIPLIER = 0.05f;
  private static final long DEFAULT_INITIAL_SIZE = 500L * MB;

  @Rule public final DiskCacheDirRule diskCacheDirRule = new DiskCacheDirRule();

  private final Context context = ApplicationProvider.getApplicationContext();
  private final TestClock testClock = new TestClock();

  private DiskCacheDbHelper dbHelper;
  private File cacheDir;
  private FileSystem fileSystem;
  private Journal journal;
  private JournaledLruDiskCache diskCache;

  @Before
  public void setUp() {
    dbHelper = DiskCacheDbHelper.forTesting(context);
    cacheDir = diskCacheDirRule.diskCacheDir();
    fileSystem = mock(FileSystem.class);
    journal =
        spy(
            new Journal(
                dbHelper,
                Looper.getMainLooper(),
                /* updateModifiedTimeBatchSize= */ 1,
                testClock));
    journal.open();
    diskCache = mock(JournaledLruDiskCache.class);
    when(diskCache.delete(anyList()))
        .thenAnswer(
            invocation -> {
              List<String> keys = invocation.getArgument(0);
              journal.markPendingDelete(keys);
              journal.delete(keys);
              return keys;
            });
  }

  @After
  public void tearDown() {
    dbHelper.close();
  }

  private EvictionManager newEvictionManager(long maximumSizeBytes, float slopMultiplier) {
    return newEvictionManager(maximumSizeBytes, slopMultiplier, Looper.getMainLooper());
  }

  private EvictionManager newEvictionManager(
      long maximumSizeBytes, float slopMultiplier, Looper workLooper) {
    return new EvictionManager(
        diskCache,
        cacheDir,
        fileSystem,
        journal,
        workLooper,
        maximumSizeBytes,
        slopMultiplier,
        /* staleEvictionThresholdMs= */ Long.MAX_VALUE,
        testClock);
  }

  private void putEntry(String key, long sizeBytes) {
    journal.put(key, sizeBytes);
    testClock.advance(Duration.ofMillis(1));
  }

  @Test
  public void constructor_capsEvictionSlopAtMaximum() {
    EvictionManager manager = newEvictionManager(1000L * MB, DEFAULT_SLOP_MULTIPLIER);

    assertThat(manager.getEvictionSlopBytes()).isEqualTo(25L * MB);
  }

  @Test
  public void constructor_invalidArguments_throws() {
    assertThrows(
        IllegalArgumentException.class,
        () -> newEvictionManager(-1L, DEFAULT_SLOP_MULTIPLIER));
    assertThrows(IllegalArgumentException.class, () -> newEvictionManager(1024L, -0.1f));
    assertThrows(IllegalArgumentException.class, () -> newEvictionManager(1024L, Float.NaN));
    assertThrows(
        IllegalArgumentException.class,
        () -> newEvictionManager(1024L, Float.POSITIVE_INFINITY));
  }

  @Test
  public void setMaximumSizeBytes_negativeSize_throws() {
    EvictionManager manager = newEvictionManager(DEFAULT_INITIAL_SIZE, DEFAULT_SLOP_MULTIPLIER);

    assertThrows(IllegalArgumentException.class, () -> manager.setMaximumSizeBytes(-1L));
  }

  @Test
  public void setMaximumSizeBytes_lowerBelowInitialSlop_updatesSlopAndEvictsWithoutCrash() {
    EvictionManager manager = newEvictionManager(DEFAULT_INITIAL_SIZE, DEFAULT_SLOP_MULTIPLIER);
    assertThat(manager.getEvictionSlopBytes()).isEqualTo(25L * MB);

    for (int i = 0; i < 4; i++) {
      putEntry("k" + i, 10L * MB);
    }

    long newMaxBytes = 10L * MB;
    manager.setMaximumSizeBytes(newMaxBytes);

    assertThat(manager.getMaximumSizeBytes()).isEqualTo(newMaxBytes);
    assertThat(manager.getEvictionSlopBytes()).isEqualTo(512L * KB);

    shadowOf(Looper.getMainLooper()).idle();

    verify(diskCache).delete(Arrays.asList("k0", "k1", "k2", "k3"));
    assertThat(journal.getCurrentSizeBytes()).isEqualTo(0L);
  }

  @Test
  public void setMaximumSizeBytes_lowerBelowInitialSlop_evictsUsingUpdatedSlopThreshold() {
    EvictionManager manager = newEvictionManager(DEFAULT_INITIAL_SIZE, DEFAULT_SLOP_MULTIPLIER);

    // 12 MB total exceeds 10 MB + 512 KB (updated slop), whereas old 25 MB slop would not trigger.
    putEntry("k0", 4L * MB);
    putEntry("k1", 4L * MB);
    putEntry("k2", 4L * MB);

    manager.setMaximumSizeBytes(10L * MB);
    assertThat(manager.getEvictionSlopBytes()).isEqualTo(512L * KB);

    shadowOf(Looper.getMainLooper()).idle();

    // Target size is 10 MB - 512 KB = 9.5 MB; evicting k0 (4 MB) leaves 8 MB <= 9.5 MB.
    verify(diskCache).delete(Arrays.asList("k0"));
    assertThat(journal.getCurrentSizeBytes()).isEqualTo(8L * MB);
  }

  @Test
  public void setMaximumSizeBytes_slopMultiplierExceedingOne_clampsTargetSizeToZero() {
    EvictionManager manager = newEvictionManager(DEFAULT_INITIAL_SIZE, /* slopMultiplier= */ 2.0f);

    for (int i = 0; i < 4; i++) {
      putEntry("k" + i, 8L * MB);
    }

    // New max = 10 MB, slop = min(20 MB, 25 MB) = 20 MB -> unclamped targetSize would be -10 MB.
    manager.setMaximumSizeBytes(10L * MB);
    assertThat(manager.getEvictionSlopBytes()).isEqualTo(20L * MB);

    shadowOf(Looper.getMainLooper()).idle();

    verify(diskCache).delete(Arrays.asList("k0", "k1", "k2", "k3"));
    assertThat(journal.getCurrentSizeBytes()).isEqualTo(0L);
  }

  @Test
  public void setMaximumSizeBytes_zero_evictsAllEntriesWithoutCrash() {
    EvictionManager manager = newEvictionManager(DEFAULT_INITIAL_SIZE, DEFAULT_SLOP_MULTIPLIER);
    putEntry("k0", 1L * MB);
    putEntry("k1", 2L * MB);

    manager.setMaximumSizeBytes(0L);
    assertThat(manager.getEvictionSlopBytes()).isEqualTo(0L);

    shadowOf(Looper.getMainLooper()).idle();

    verify(diskCache).delete(Arrays.asList("k0", "k1"));
    assertThat(journal.getCurrentSizeBytes()).isEqualTo(0L);
  }

  @Test
  public void setMaximumSizeBytes_increaseSize_recomputesSlopAndAppliesNewThreshold() {
    EvictionManager manager = newEvictionManager(10L * MB, DEFAULT_SLOP_MULTIPLIER);
    assertThat(manager.getEvictionSlopBytes()).isEqualTo(512L * KB);

    manager.setMaximumSizeBytes(DEFAULT_INITIAL_SIZE);
    assertThat(manager.getEvictionSlopBytes()).isEqualTo(25L * MB);

    // 515 MB exceeds 500 MB but stays within the recomputed 25 MB slop (525 MB).
    putEntry("large", 515L * MB);
    manager.maybeScheduleEviction();
    shadowOf(Looper.getMainLooper()).idle();

    verify(diskCache, never()).delete(anyList());
    assertThat(journal.getCurrentSizeBytes()).isEqualTo(515L * MB);

    // Pushing past 525 MB triggers eviction.
    putEntry("extra", 15L * MB);
    manager.maybeScheduleEviction();
    shadowOf(Looper.getMainLooper()).idle();

    verify(diskCache).delete(Arrays.asList("large"));
    assertThat(journal.getCurrentSizeBytes()).isEqualTo(15L * MB);
  }

  @Test
  public void setMaximumSizeBytes_longMaxValue_doesNotOverflowOrEvict() {
    EvictionManager manager = newEvictionManager(Long.MAX_VALUE, DEFAULT_SLOP_MULTIPLIER);
    assertThat(manager.getEvictionSlopBytes()).isEqualTo(25L * MB);

    putEntry("k0", KB);
    manager.maybeScheduleEviction();
    shadowOf(Looper.getMainLooper()).idle();

    verify(diskCache, never()).delete(anyList());

    manager.setMaximumSizeBytes(10L * MB);
    manager.setMaximumSizeBytes(Long.MAX_VALUE);
    assertThat(manager.getEvictionSlopBytes()).isEqualTo(25L * MB);
    manager.maybeScheduleEviction();
    shadowOf(Looper.getMainLooper()).idle();

    verify(diskCache, never()).delete(anyList());
    assertThat(journal.getCurrentSizeBytes()).isEqualTo(KB);
  }

  @Test
  public void evictOnWorkThread_concurrentClearBeforeGetLru_doesNotCrash() {
    EvictionManager manager = newEvictionManager(DEFAULT_INITIAL_SIZE, DEFAULT_SLOP_MULTIPLIER);
    putEntry("k0", 20L * MB);

    doAnswer(
            invocation -> {
              journal.clear();
              return invocation.callRealMethod();
            })
        .when(journal)
        .getLeastRecentlyUsed(anyLong());

    manager.setMaximumSizeBytes(10L * MB);
    shadowOf(Looper.getMainLooper()).idle();

    verify(journal).getLeastRecentlyUsed(anyLong());
    verify(diskCache, never()).delete(anyList());
    assertThat(journal.getCurrentSizeBytes()).isEqualTo(0L);
  }

  @Test
  public void evictOnWorkThread_concurrentPartialDeleteBeforeGetLru_evictsRemainingSafely() {
    EvictionManager manager = newEvictionManager(DEFAULT_INITIAL_SIZE, DEFAULT_SLOP_MULTIPLIER);
    putEntry("k0", 5L * MB);
    putEntry("k1", 5L * MB);
    putEntry("k2", 5L * MB);

    doAnswer(
            invocation -> {
              List<String> concurrentlyDeleted = Arrays.asList("k0", "k1");
              journal.markPendingDelete(concurrentlyDeleted);
              journal.delete(concurrentlyDeleted);
              return invocation.callRealMethod();
            })
        .when(journal)
        .getLeastRecentlyUsed(anyLong());

    manager.setMaximumSizeBytes(10L * MB);
    shadowOf(Looper.getMainLooper()).idle();

    verify(diskCache).delete(Arrays.asList("k2"));
    assertThat(journal.getCurrentSizeBytes()).isEqualTo(0L);
  }

  @Test
  public void evictOnWorkThread_concurrentClearBeforeSecondEvictionCheck_doesNotCrash() {
    EvictionManager manager = newEvictionManager(DEFAULT_INITIAL_SIZE, DEFAULT_SLOP_MULTIPLIER);
    putEntry("k0", 20L * MB);

    AtomicInteger callCount = new AtomicInteger();
    doAnswer(
            invocation -> {
              int call = callCount.incrementAndGet();
              if (call == 2) {
                // First call was inside maybeScheduleEviction; second call is the first check in
                // evictOnWorkThread. Clear concurrently before the second check runs.
                long size = (long) invocation.callRealMethod();
                journal.clear();
                return size;
              }
              return invocation.callRealMethod();
            })
        .when(journal)
        .getCurrentSizeBytes();

    manager.setMaximumSizeBytes(10L * MB);
    shadowOf(Looper.getMainLooper()).idle();

    verify(diskCache, never()).delete(anyList());
    assertThat(journal.getCurrentSizeBytes()).isEqualTo(0L);
  }

  @Test
  public void setMaximumSizeBytes_onBackgroundHandlerThread_evictsWithoutUncaughtException()
      throws InterruptedException {
    HandlerThread workThread = new HandlerThread("disk_cache_journal_test");
    AtomicReference<Throwable> uncaughtException = new AtomicReference<>();
    workThread.setUncaughtExceptionHandler((thread, throwable) -> uncaughtException.set(throwable));
    workThread.start();
    try {
      EvictionManager manager =
          newEvictionManager(
              DEFAULT_INITIAL_SIZE, DEFAULT_SLOP_MULTIPLIER, workThread.getLooper());
      for (int i = 0; i < 4; i++) {
        putEntry("k" + i, 10L * MB);
      }

      manager.setMaximumSizeBytes(10L * MB);

      CountDownLatch latch = new CountDownLatch(1);
      new Handler(workThread.getLooper()).post(latch::countDown);
      assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
      assertThat(uncaughtException.get()).isNull();
      assertThat(journal.getCurrentSizeBytes()).isEqualTo(0L);
    } finally {
      workThread.quitSafely();
    }
  }

  @Test
  public void diskCache_setMaximumSizeBytesBelowInitialSlop_evictsEndToEndWithoutCrash() {
    FileSystem spyFileSystem = spy(new FileSystem() {});
    doReturn(10L * MB).when(spyFileSystem).length(any(File.class));
    JournaledLruDiskCache realCache =
        new JournaledLruDiskCache(
            cacheDir,
            dbHelper,
            spyFileSystem,
            DEFAULT_INITIAL_SIZE,
            Looper.getMainLooper(),
            DEFAULT_SLOP_MULTIPLIER,
            /* updateModifiedTimeBatchSize= */ 1,
            /* staleEvictionThresholdMs= */ Long.MAX_VALUE,
            testClock);

    for (int i = 0; i < 4; i++) {
      String key = "k" + i;
      File temp = realCache.beginPut(key);
      assertThat(temp).isNotNull();
      try {
        DiskCacheUtils.writeToFile(temp, "payload");
        realCache.commitPut(key, temp);
      } finally {
        realCache.abortPutIfNotCommitted(key, temp);
      }
      testClock.advance(Duration.ofMillis(1));
    }
    assertThat(realCache.getCurrentSizeBytes()).isEqualTo(40L * MB);

    realCache.setMaximumSizeBytes(10L * MB);
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(realCache.getCurrentSizeBytes()).isEqualTo(0L);
    for (int i = 0; i < 4; i++) {
      assertThat(realCache.get("k" + i)).isNull();
    }
  }

  @Test
  public void evictOnWorkThread_withFiniteStaleThreshold_evictsOnlyStaleEntries() {
    EvictionManager manager =
        new EvictionManager(
            diskCache,
            cacheDir,
            fileSystem,
            journal,
            Looper.getMainLooper(),
            DEFAULT_INITIAL_SIZE,
            DEFAULT_SLOP_MULTIPLIER,
            /* staleEvictionThresholdMs= */ 1000L,
            testClock);

    testClock.set(100L);
    journal.put("stale1", 10L * MB);
    testClock.set(200L);
    journal.put("stale2", 10L * MB);
    testClock.set(1500L);
    journal.put("fresh", 10L * MB);

    // Advance past 1200ms so stale1 (100) and stale2 (200) are < (1500 - 1000 = 500),
    // while fresh (1500) is not stale. Also make size exceed max briefly to trigger EVICT.
    manager.setMaximumSizeBytes(25L * MB);
    shadowOf(Looper.getMainLooper()).idle();

    verify(diskCache).delete(Arrays.asList("stale1", "stale2"));
    assertThat(journal.getCurrentSizeBytes()).isEqualTo(10L * MB);
  }
}
