package com.bumptech.glide.integration.sqljournaldiskcache;

import static com.google.common.truth.Truth.assertThat;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.spy;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.Looper;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.bumptech.glide.integration.sqljournaldiskcache.DiskCacheUtils.DiskCacheDirRule;
import com.bumptech.glide.load.Key;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public final class JournaledLruDiskCacheClearRaceTest {
  private static final int CACHE_SIZE_BYTES = 1024;

  @Rule public final DiskCacheDirRule diskCacheDirRule = new DiskCacheDirRule();

  private final Context context = ApplicationProvider.getApplicationContext();
  private final TestClock testClock = new TestClock();

  private DiskCacheDbHelper dbHelper;
  private File cacheDir;
  private FileSystem fileSystem;
  private JournaledLruDiskCache cache;

  @Before
  public void setUp() {
    dbHelper = DiskCacheDbHelper.forTesting(context);
    cacheDir = diskCacheDirRule.diskCacheDir();
    fileSystem = spy(new FileSystem() {});
    cache = newCache();
  }

  @After
  public void tearDown() {
    dbHelper.close();
  }

  private JournaledLruDiskCache newCache() {
    return new JournaledLruDiskCache(
        cacheDir,
        dbHelper,
        fileSystem,
        CACHE_SIZE_BYTES,
        Looper.getMainLooper(),
        /* slopMultiplier= */ 0f,
        /* updateModifiedTimeBatchSize= */ 1,
        /* staleEvictionThresholdMs= */ Long.MAX_VALUE,
        testClock::currentTimeMillis);
  }

  @Test
  public void beginPut_whenClearRunsDuringExistsCheckOnUnknownEntry_doesNotPoisonEntryCache()
      throws Exception {
    assertBeginPutClearDuringExistsDoesNotPoison(/* reopenBeforeBeginPut= */ true);
  }

  @Test
  public void beginPut_whenClearRunsDuringExistsCheckOnPresentEntry_doesNotPoisonEntryCache()
      throws Exception {
    assertBeginPutClearDuringExistsDoesNotPoison(/* reopenBeforeBeginPut= */ false);
  }

  private void assertBeginPutClearDuringExistsDoesNotPoison(boolean reopenBeforeBeginPut)
      throws Exception {
    String key =
        reopenBeforeBeginPut ? "beginPutClearRaceUnknownKey" : "beginPutClearRacePresentKey";
    putEntry(key, "initial");
    if (reopenBeforeBeginPut) {
      cache = newCache();
    }

    File permanentFile = new File(cacheDir, key);
    File canaryFile = new File(cacheDir, "cache_canary");
    CountDownLatch startClear = new CountDownLatch(1);
    CountDownLatch clearEntering = new CountDownLatch(1);
    CountDownLatch clearDone = new CountDownLatch(1);
    AtomicBoolean hooked = new AtomicBoolean(false);
    AtomicReference<Throwable> clearerError = new AtomicReference<>();

    Thread clearer =
        new Thread(
            () -> {
              try {
                assertThat(startClear.await(10, SECONDS)).isTrue();
                clearEntering.countDown();
                cache.clear();
              } catch (Throwable t) {
                clearerError.set(t);
              } finally {
                clearDone.countDown();
              }
            },
            "disk-cache-begin-put-clearer");
    clearer.start();

    doAnswer(
            invocation -> {
              boolean exists = (boolean) invocation.callRealMethod();
              if (hooked.compareAndSet(false, true)) {
                startClear.countDown();
                assertThat(clearEntering.await(10, SECONDS)).isTrue();
                awaitWaitingOrFinished(clearer, clearDone);
              }
              return exists;
            })
        .when(fileSystem)
        .exists(permanentFile);

    File temp = cache.beginPut(key);
    try {
      assertThat(temp).isNull();
    } finally {
      cache.abortPutIfNotCommitted(key, temp);
    }

    assertThat(clearDone.await(10, SECONDS)).isTrue();
    clearer.join(SECONDS.toMillis(10));
    assertThat(clearerError.get()).isNull();
    assertThat(hooked.get()).isTrue();
    assertThat(canaryFile.exists()).isTrue();
    assertThat(permanentFile.exists()).isFalse();
    assertThat(cache.get(key)).isNull();
    assertThat(cache.getCurrentSizeBytes()).isEqualTo(0L);
    assertThat(querySizeTableBytes()).isEqualTo(0L);
    assertThat(countJournalRows(key)).isEqualTo(0);

    putEntry(key, "repopulated");
    File reloaded = cache.get(key);
    assertThat(reloaded).isNotNull();
    assertThat(readFromFile(reloaded)).isEqualTo("repopulated");
    assertThat(cache.getCurrentSizeBytes()).isEqualTo(11L);
  }

  @Test
  public void beginPut_whenClearRunsBeforeLifecycleReadLock_allowsSubsequentWriteAfterClear()
      throws Exception {
    String key = "beginPutAfterVerifyCanaryRaceKey";
    putEntry(key, "initial");
    cache = newCache();

    File canaryFile = new File(cacheDir, "cache_canary");
    CountDownLatch startClear = new CountDownLatch(1);
    CountDownLatch clearDone = new CountDownLatch(1);
    AtomicBoolean hooked = new AtomicBoolean(false);
    AtomicReference<Throwable> clearerError = new AtomicReference<>();

    Thread clearer =
        new Thread(
            () -> {
              try {
                assertThat(startClear.await(10, SECONDS)).isTrue();
                cache.clear();
              } catch (Throwable t) {
                clearerError.set(t);
              } finally {
                clearDone.countDown();
              }
            },
            "disk-cache-pre-readlock-clearer");
    clearer.start();

    doAnswer(
            invocation -> {
              boolean exists = (boolean) invocation.callRealMethod();
              if (hooked.compareAndSet(false, true)) {
                startClear.countDown();
                assertThat(clearDone.await(10, SECONDS)).isTrue();
              }
              return exists;
            })
        .when(fileSystem)
        .exists(canaryFile);

    File temp = cache.beginPut(key);
    assertThat(temp).isNotNull();
    try {
      DiskCacheUtils.writeToFile(temp, "fresh");
      cache.commitPut(key, temp);
    } finally {
      cache.abortPutIfNotCommitted(key, temp);
    }

    clearer.join(SECONDS.toMillis(10));
    assertThat(clearerError.get()).isNull();
    assertThat(hooked.get()).isTrue();
    File result = cache.get(key);
    assertThat(result).isNotNull();
    assertThat(readFromFile(result)).isEqualTo("fresh");
    assertThat(cache.getCurrentSizeBytes()).isEqualTo(5L);
    assertThat(querySizeTableBytes()).isEqualTo(5L);
    assertThat(queryNonPendingJournalSum()).isEqualTo(5L);
  }

  @Test
  public void beginPut_concurrentWithClear_neverLeavesPresentEntryForDeletedFile()
      throws Exception {
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      for (int round = 0; round < 60; round++) {
        String key = "concurrentBeginPutClearKey-" + round;
        putEntry(key, "initial");
        if (round % 2 == 0) {
          cache = newCache();
        }

        CyclicBarrier barrier = new CyclicBarrier(2);
        Future<Void> putFuture =
            executor.submit(
                () -> {
                  barrier.await(10, SECONDS);
                  File temp = cache.beginPut(key);
                  try {
                    if (temp != null) {
                      DiskCacheUtils.writeToFile(temp, "updated");
                      cache.commitPut(key, temp);
                    }
                  } finally {
                    cache.abortPutIfNotCommitted(key, temp);
                  }
                  return null;
                });
        Future<Void> clearFuture =
            executor.submit(
                () -> {
                  barrier.await(10, SECONDS);
                  cache.clear();
                  return null;
                });

        putFuture.get(10, SECONDS);
        clearFuture.get(10, SECONDS);

        File cached = cache.get(key);
        if (cached != null) {
          assertThat(cached.exists()).isTrue();
          assertThat(readFromFile(cached)).isEqualTo("updated");
          assertThat(cache.getCurrentSizeBytes()).isEqualTo(7L);
          assertThat(querySizeTableBytes()).isEqualTo(7L);
          cache.delete(key);
        } else {
          assertThat(new File(cacheDir, key).exists()).isFalse();
          assertThat(cache.getCurrentSizeBytes()).isEqualTo(0L);
          assertThat(querySizeTableBytes()).isEqualTo(0L);
          assertThat(countJournalRows(key)).isEqualTo(0);
        }
      }
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  public void wrapperPut_concurrentWithClear_neverReturnsDeletedFile() throws Exception {
    GlideJournaledLruDiskCacheWrapper wrapper =
        new GlideJournaledLruDiskCacheWrapper(
            cacheDir,
            dbHelper,
            Looper.getMainLooper(),
            /* staleEvictionThresholdMs= */ Long.MAX_VALUE,
            testClock);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      for (int round = 0; round < 40; round++) {
        Key key = new TestKey("wrapperConcurrentClearKey-" + round);
        wrapper.put(
            key,
            file -> {
              DiskCacheUtils.writeToFile(file, "initial");
              return true;
            });
        if (round % 2 == 0) {
          wrapper =
              new GlideJournaledLruDiskCacheWrapper(
                  cacheDir,
                  dbHelper,
                  Looper.getMainLooper(),
                  /* staleEvictionThresholdMs= */ Long.MAX_VALUE,
                  testClock);
        }
        final GlideJournaledLruDiskCacheWrapper activeWrapper = wrapper;

        CyclicBarrier barrier = new CyclicBarrier(2);
        Future<Void> putFuture =
            executor.submit(
                () -> {
                  barrier.await(10, SECONDS);
                  activeWrapper.put(
                      key,
                      file -> {
                        DiskCacheUtils.writeToFile(file, "updated");
                        return true;
                      });
                  return null;
                });
        Future<Void> clearFuture =
            executor.submit(
                () -> {
                  barrier.await(10, SECONDS);
                  activeWrapper.clear();
                  return null;
                });

        putFuture.get(10, SECONDS);
        clearFuture.get(10, SECONDS);

        File cached = activeWrapper.get(key);
        if (cached != null) {
          assertThat(cached.exists()).isTrue();
          assertThat(readFromFile(cached)).isEqualTo("updated");
          assertThat(activeWrapper.getCurrentSizeBytes()).isEqualTo(7L);
          assertThat(querySizeTableBytes()).isEqualTo(7L);
          activeWrapper.delete(key);
        } else {
          assertThat(activeWrapper.getCurrentSizeBytes()).isEqualTo(0L);
          assertThat(querySizeTableBytes()).isEqualTo(0L);
        }
      }
    } finally {
      executor.shutdownNow();
    }
  }

  private void putEntry(String key, String data) {
    File temp = cache.beginPut(key);
    assertThat(temp).isNotNull();
    try {
      DiskCacheUtils.writeToFile(temp, data.getBytes(StandardCharsets.UTF_8));
      cache.commitPut(key, temp);
    } finally {
      cache.abortPutIfNotCommitted(key, temp);
    }
  }

  private static String readFromFile(File file) {
    return new String(DiskCacheUtils.readFromFile(file), StandardCharsets.UTF_8);
  }

  private static void awaitWaitingOrFinished(Thread thread, CountDownLatch doneLatch) {
    long deadlineNanos = System.nanoTime() + SECONDS.toNanos(10);
    while (doneLatch.getCount() > 0
        && thread.getState() != Thread.State.WAITING
        && thread.getState() != Thread.State.TIMED_WAITING) {
      assertThat(System.nanoTime()).isLessThan(deadlineNanos);
      Thread.yield();
    }
  }

  private long querySizeTableBytes() {
    try (Cursor cursor =
        dbHelper
            .getReadableDatabase()
            .rawQuery(
                "SELECT " + SizeTable.Columns.SIZE + " FROM " + SizeTable.TABLE_NAME, null)) {
      assertThat(cursor.moveToFirst()).isTrue();
      return cursor.getLong(0);
    }
  }

  private long queryNonPendingJournalSum() {
    try (Cursor cursor =
        dbHelper
            .getReadableDatabase()
            .rawQuery(
                "SELECT COALESCE(SUM("
                    + JournalTable.Columns.SIZE
                    + "), 0) FROM "
                    + JournalTable.TABLE_NAME
                    + " WHERE "
                    + JournalTable.Columns.PENDING_DELETE
                    + " = 0",
                null)) {
      assertThat(cursor.moveToFirst()).isTrue();
      return cursor.getLong(0);
    }
  }

  private int countJournalRows(String key) {
    SQLiteDatabase db = dbHelper.getReadableDatabase();
    try (Cursor cursor =
        db.query(
            JournalTable.TABLE_NAME,
            new String[] {JournalTable.Columns.KEY},
            JournalTable.Columns.KEY + " = ?",
            new String[] {key},
            null,
            null,
            null)) {
      return cursor.getCount();
    }
  }

  private static final class TestKey implements Key {
    private final String id;

    TestKey(String id) {
      this.id = id;
    }

    @Override
    public void updateDiskCacheKey(MessageDigest messageDigest) {
      messageDigest.update(id.getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public boolean equals(Object other) {
      return other instanceof TestKey && id.equals(((TestKey) other).id);
    }

    @Override
    public int hashCode() {
      return id.hashCode();
    }
  }
}
