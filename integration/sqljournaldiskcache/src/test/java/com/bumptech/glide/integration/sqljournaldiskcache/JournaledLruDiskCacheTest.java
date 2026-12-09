package com.bumptech.glide.integration.sqljournaldiskcache;

import static com.google.common.truth.Truth.assertThat;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.Assert.assertThrows;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.Looper;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.bumptech.glide.integration.sqljournaldiskcache.DiskCacheUtils.DiskCacheDirRule;
import com.bumptech.glide.load.Key;
import com.bumptech.glide.load.engine.cache.SafeKeyGenerator;
import com.bumptech.glide.util.ByteBufferUtil;
import com.bumptech.glide.util.Preconditions;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class JournaledLruDiskCacheTest {
  private final Context context = ApplicationProvider.getApplicationContext();

  @Rule public final DiskCacheDirRule diskCacheDirRule = new DiskCacheDirRule();

  private final TestClock testClock = new TestClock();
  private JournaledLruDiskCache cache;
  private int size;
  private FileSystem fileSystem;
  private DiskCacheDbHelper dbHelper;
  private File cacheDir;

  @Before
  public void setUp() {
    dbHelper = DiskCacheDbHelper.forTesting(context);

    cacheDir = diskCacheDirRule.diskCacheDir();
    fileSystem = spy(new FileSystem() {});
    size = 1024;
    cache = newCache();
  }

  private JournaledLruDiskCache newCache() {
    return newCache(/* evictionSlopMultiplier= */ 0f);
  }

  private JournaledLruDiskCache newCache(float evictionSlopMultiplier) {
    return new JournaledLruDiskCache(
        cacheDir,
        dbHelper,
        fileSystem,
        size,
        Looper.getMainLooper(),
        evictionSlopMultiplier,
        /* updateModifiedTimeBatchSize= */ 1,
        /* staleEvictionThresholdMs= */ Long.MAX_VALUE,
        testClock::currentTimeMillis);
  }

  @After
  public void tearDown() {
    dbHelper.close();
  }

  @Test
  public void beginPut_createsCanaryFile() {
    cache.beginPut("key");
    assertThat(cacheDir.listFiles()).hasLength(1);
  }

  @Test
  public void beginPut_withExistingFileForKey_returnsNull() {
    String key = "key";
    File file = cache.beginPut(key);
    try {
      DiskCacheUtils.writeToFile(file, "data");
      cache.commitPut(key, file);
    } finally {
      cache.abortPutIfNotCommitted(key, file);
    }
    File secondPutFile = cache.beginPut(key);
    assertThat(secondPutFile).isNull();
  }

  @Test
  public void commitPut_withFailedPreviousWrite_leavesSizeConsistent() {
    String key = "key";

    File temp = cache.beginPut(key);
    try {
      when(fileSystem.rename(temp, new File(cacheDir, key))).thenReturn(false).thenCallRealMethod();
      // Write a file so large it should get evicted immediately
      byte[] bytes = new byte[size * 2];
      DiskCacheUtils.writeToFile(temp, bytes);
      cache.commitPut(key, temp);
    } finally {
      cache.abortPutIfNotCommitted(key, temp);
    }

    // Verify file was evicted and size is 0 since the big file was evicted.
    assertThat(getSize(cacheDir)).isEqualTo(0);
    assertThat(cache.getCurrentSizeBytes()).isEqualTo(0);
  }

  @Test
  public void commitPut_withFailedPreviousWrite_replacesContent() {
    String key = "key";

    File temp = cache.beginPut(key);
    // This is a spy, rename below actually performs the rename (which just renames nothing to
    // nothing in this case), it must come before writeToFile or commitPut.
    when(fileSystem.rename(temp, new File(cacheDir, key))).thenReturn(false).thenCallRealMethod();
    DiskCacheUtils.writeToFile(temp, "first data");
    cache.commitPut(key, temp);

    // If the app crashes prior to abortIfNotCommitted:
    cache = newCache();

    String expectedData = "second data";
    temp = cache.beginPut(key);
    try {
      DiskCacheUtils.writeToFile(temp, expectedData);
      cache.commitPut(key, temp);
    } finally {
      cache.abortPutIfNotCommitted(key, temp);
    }

    assertThat(cache.get(key)).isNotNull();
    assertThat(readFromFile(cache.get(key))).isEqualTo(expectedData);
  }

  @Test
  public void abortPutIfNotCommitted_handlesNullFiles() {
    String key = "key";
    cache.beginPut(key);
    cache.abortPutIfNotCommitted(key, null);
  }

  @Test
  public void abortPutIfNotCommitted_decrementsSizeIfRenameToFails() {
    // Write a large File and then fail to rename it so the journal size temporarily doesn't match
    // the file system size. The slop multiplier will then cause the cache to calculate an amount
    // to delete that is more than the number of Files available, unless we've properly accounted
    // for the rename failure.
    cache = newCache(/* evictionSlopMultiplier= */ 0.5f);

    String largeKey = "large";
    File file = cache.beginPut(largeKey);
    try {
      // This is a spy, rename below actually performs the rename (which just renames nothing to
      // nothing in this case), it must come before writeToFile or commitPut.
      when(fileSystem.rename(file, new File(cacheDir, largeKey))).thenReturn(false);
      byte[] bytes = new byte[size - 1];
      DiskCacheUtils.writeToFile(file, bytes);
      cache.commitPut(largeKey, file);
    } finally {
      cache.abortPutIfNotCommitted(largeKey, file);
    }

    String smallKey = "key";
    int totalSmallFiles = 2;
    for (int i = 0; i < totalSmallFiles; i++) {
      String key = smallKey + i;
      File smallFile = cache.beginPut(key);
      try {
        byte[] bytes = new byte[(size / totalSmallFiles) - 1];
        DiskCacheUtils.writeToFile(smallFile, bytes);
        cache.commitPut(key, smallFile);
      } finally {
        cache.abortPutIfNotCommitted(key, smallFile);
      }
    }

    for (int i = 0; i < totalSmallFiles; i++) {
      assertThat(cache.get(smallKey + i)).isNotNull();
    }
  }

  @Test
  public void abortPutIfNotCommitted_decrementsSizeInJournalIfRenameToFails() {
    cache = newCache(/* evictionSlopMultiplier= */ 0.5f);

    String largeKey = "large";
    File file = cache.beginPut(largeKey);
    try {
      // This is a spy, rename below actually performs the rename (which just renames nothing to
      // nothing in this case), it must come before writeToFile or commitPut.
      when(fileSystem.rename(file, new File(cacheDir, largeKey))).thenReturn(false);
      byte[] bytes = new byte[size - 1];
      DiskCacheUtils.writeToFile(file, bytes);
      cache.commitPut(largeKey, file);
    } finally {
      cache.abortPutIfNotCommitted(largeKey, file);
    }

    // Re-open the cache.
    cache = newCache(/* evictionSlopMultiplier= */ 0.5f);

    String smallKey = "key";
    int totalSmallFiles = 2;
    for (int i = 0; i < totalSmallFiles; i++) {
      String key = smallKey + i;
      File smallFile = cache.beginPut(key);
      try {
        byte[] bytes = new byte[(size / totalSmallFiles) - 1];
        DiskCacheUtils.writeToFile(smallFile, bytes);
        cache.commitPut(key, smallFile);
      } finally {
        cache.abortPutIfNotCommitted(key, smallFile);
      }
    }

    for (int i = 0; i < totalSmallFiles; i++) {
      assertThat(cache.get(smallKey + i)).isNotNull();
    }
  }

  @Test
  public void abortPutIfNotCommitted_withoutBeginPut_throws() {
    File fakeFile = new File(cacheDir, "fakeFile");
    assertThrows(
        IllegalMonitorStateException.class,
        () -> cache.abortPutIfNotCommitted("fakeKey", fakeFile));
  }

  @Test
  public void get_afterCommittedPut_returnsFileWithData() {
    String key = "myKey";
    String data = "data";

    File toPut = cache.beginPut(key);
    try {
      DiskCacheUtils.writeToFile(toPut, data);
      cache.commitPut(key, toPut);
    } finally {
      cache.abortPutIfNotCommitted(key, toPut);
    }

    File fromGet = cache.get(key);

    assertThat(readFromFile(fromGet)).isEqualTo(data);
  }

  @Test
  public void get_beforePut_returnsNull() {
    assertThat(cache.get("key")).isNull();
  }

  @Test
  public void get_afterAbortedPut_returnsNull() {
    String key = "key";
    File toPut = cache.beginPut(key);
    try {
      String data = "data";
      DiskCacheUtils.writeToFile(toPut, data);
    } finally {
      cache.abortPutIfNotCommitted(key, toPut);
    }

    File fromGet = cache.get(key);
    assertThat(fromGet).isNull();
  }

  @Test
  public void abortPutIfNotCommitted_whenNotCommitted_discardsData() {
    String key = "key";
    File toPut = cache.beginPut(key);
    try {
      String data = "data";
      DiskCacheUtils.writeToFile(toPut, data);
    } finally {
      cache.abortPutIfNotCommitted(key, toPut);
    }

    assertThat(cacheDir.listFiles()).hasLength(1);
    assertThat(getSize(cacheDir)).isEqualTo(0L);
  }

  @Test
  public void commitPut_runsEvictionIfNecessary() {
    int totalFiles = 5;
    byte[] data = new byte[size / 3];
    for (int i = 0; i < totalFiles; i++) {
      String key = "key" + i;
      File file = cache.beginPut(key);
      try {
        DiskCacheUtils.writeToFile(file, data);
        cache.commitPut(key, file);
      } finally {
        cache.abortPutIfNotCommitted(key, file);
      }
    }

    onIdleWorkerThread();
    assertThat(getSize(cacheDir)).isLessThan((long) size);
  }

  @Test
  public void eviction_removesFirstPutFile() {
    int totalFiles = 3;
    byte[] data = new byte[(size / totalFiles) + 1];
    String keyBase = "key";
    for (int i = 0; i < totalFiles; i++) {
      String key = keyBase + i;
      File file = cache.beginPut(key);
      try {
        DiskCacheUtils.writeToFile(file, data);
        cache.commitPut(key, file);
      } finally {
        cache.abortPutIfNotCommitted(key, file);
      }
      testClock.advance(Duration.ofMillis(1));
    }

    onIdleWorkerThread();

    assertThat(cache.get(keyBase + 0)).isNull();
    assertThat(cache.get(keyBase + 1)).isNotNull();
    assertThat(cache.get(keyBase + 2)).isNotNull();
  }

  // Eviction is triggered by posts.
  private static void onIdleWorkerThread() {
    shadowOf(Looper.getMainLooper()).idle();
  }

  @Test
  public void eviction_withGets_removesLeastRecentlyUsedFile() {
    int totalFiles = 3;
    byte[] data = new byte[(size / totalFiles) + 1];
    String keyBase = "key";
    for (int i = 0; i < totalFiles; i++) {
      String key = keyBase + i;
      File file = cache.beginPut(key);
      try {
        DiskCacheUtils.writeToFile(file, data);
        cache.commitPut(key, file);
      } finally {
        cache.abortPutIfNotCommitted(key, file);
      }

      if (i == 1) {
        testClock.advance(Duration.ofMillis(1));
        cache.get(keyBase + 0);
      }
      testClock.advance(Duration.ofMillis(1));
    }

    onIdleWorkerThread();

    assertThat(cache.get(keyBase + 0)).isNotNull();
    assertThat(cache.get(keyBase + 1)).isNull();
    assertThat(cache.get(keyBase + 2)).isNotNull();
  }

  @Test
  public void eviction_withManyEntries_updatesSizeCorrectly() {
    int numSmallFiles = 3;
    byte[] largeData = new byte[size - 1];
    byte[] smallData = new byte[(size / numSmallFiles) - 1];
    String largeKey = "largeKey";

    for (int i = 0; i < 2; i++) {
      String key = largeKey + i;
      File largeFile = cache.beginPut(key);
      try {
        DiskCacheUtils.writeToFile(largeFile, largeData);
        cache.commitPut(key, largeFile);
      } finally {
        cache.abortPutIfNotCommitted(key, largeFile);
      }
      testClock.advance(Duration.ofMillis(1));
    }

    String smallkey = "smallKey";
    for (int i = 0; i < numSmallFiles; i++) {
      String key = smallkey + i;
      File file = cache.beginPut(key);
      try {
        DiskCacheUtils.writeToFile(file, smallData);
        cache.commitPut(key, file);
      } finally {
        cache.abortPutIfNotCommitted(key, file);
      }
      testClock.advance(Duration.ofMillis(1));
    }

    onIdleWorkerThread();

    for (int i = 0; i < numSmallFiles; i++) {
      assertThat(cache.get(smallkey + i)).isNotNull();
    }
  }

  // The goal here is to ensure our sql batching works as expected. We aim for more than 999 files
  // because sql only allows 999 arguments for a single query.
  @Test
  public void eviction_writeManyFiles_evictsManyEntries() throws IOException {
    String smallKey = "small";
    for (int i = 0; i < 1000; i++) {
      String key = smallKey + i;
      File file = cache.beginPut(key);
      try {
        if (!file.createNewFile()) {
          throw new IllegalStateException("Failed to create: " + file);
        }
        cache.commitPut(key, file);
      } finally {
        cache.abortPutIfNotCommitted(key, file);
      }
      testClock.advance(Duration.ofMillis(1));
    }

    String largeKey = "large";
    File largeFile = cache.beginPut(largeKey);
    try {
      byte[] bytes = new byte[size + 1];
      DiskCacheUtils.writeToFile(largeFile, bytes);
      cache.commitPut(largeKey, largeFile);
    } finally {
      cache.abortPutIfNotCommitted(largeKey, largeFile);
    }

    onIdleWorkerThread();

    assertThat(cacheDir.listFiles()).hasLength(1);
  }

  @Test
  public void delete_missingFile_ignored() {
    cache.delete("fakeKey");
  }

  @Test
  public void delete_removesEntryForKey() {
    String key = "key";
    File temp = cache.beginPut(key);
    try {
      DiskCacheUtils.writeToFile(temp, "data");
      cache.commitPut(key, temp);
    } finally {
      cache.abortPutIfNotCommitted(key, temp);
    }

    assertThat(cache.get(key)).isNotNull();
    assertThat(cacheDir.listFiles()).hasLength(2);

    cache.delete(key);

    assertThat(cache.get(key)).isNull();
    assertThat(cacheDir.listFiles()).hasLength(1);
  }

  @Test
  public void delete_withInProgressWriteForKey_doesNotDeleteKey() {
    String key = "key";
    File file = new File(cacheDir, key);
    when(fileSystem.delete(file)).thenReturn(false);
    when(fileSystem.exists(file)).thenReturn(true);

    assertThat(cache.delete(Collections.singletonList(key))).isEmpty();
  }

  @Test
  public void delete_whenFileMissing_removesPendingDeleteRowFromJournal() {
    String key = "missingFileKey";
    putEntry(key, "data");
    assertThat(countJournalRows(key)).isEqualTo(1);

    File backingFile = new File(cacheDir, key);
    assertThat(backingFile.delete()).isTrue();

    assertThat(cache.delete(Collections.singletonList(key))).containsExactly(key);
    assertThat(countJournalRows(key)).isEqualTo(0);
    assertThat(countPendingDeleteRows()).isEqualTo(0);

    // Reopen and run recovery to confirm no pending_delete row remains stuck.
    cache = newCache();
    onIdleWorkerThread();
    assertThat(countPendingDeleteRows()).isEqualTo(0);
    assertThat(cache.get(key)).isNull();
  }

  @Test
  public void delete_onPreviouslyFailedKey_doesNotDecrementCacheSizeTwice() {
    String key = "key";
    File file = new File(cacheDir, key);
    // first delete attempt, second delete attempt.
    when(fileSystem.delete(file)).thenReturn(false).thenCallRealMethod();

    File temp = cache.beginPut(key);
    try {
      byte[] bytes = new byte[size - 1];
      DiskCacheUtils.writeToFile(temp, bytes);
      cache.commitPut(key, temp);
    } finally {
      cache.abortPutIfNotCommitted(key, temp);
    }

    cache.delete(key);
    cache.delete(key);

    // We should have successfully deleted the file.
    assertThat(cacheDir.listFiles()).hasLength(1);

    String otherKey = "other";
    for (int i = 0; i < 2; i++) {
      String currentKey = otherKey + i;
      temp = cache.beginPut(currentKey);
      try {
        byte[] bytes = new byte[size - 1];
        DiskCacheUtils.writeToFile(temp, bytes);
        cache.commitPut(currentKey, temp);
      } finally {
        cache.abortPutIfNotCommitted(currentKey, file);
      }
    }

    onIdleWorkerThread();
    // Only one File should remain. Two will if we double counted the delete of the single key.
    assertThat(cacheDir.listFiles()).hasLength(2);
  }

  @Test
  public void clear_removesAllEntriesAndFiles() {
    String firstKey = "key1";
    File temp = cache.beginPut(firstKey);
    try {
      DiskCacheUtils.writeToFile(temp, "data1");
      cache.commitPut(firstKey, temp);
    } finally {
      cache.abortPutIfNotCommitted(firstKey, temp);
    }
    testClock.advance(Duration.ofMillis(1));

    String secondKey = "key2";
    temp = cache.beginPut(secondKey);
    try {
      DiskCacheUtils.writeToFile(temp, secondKey);
      cache.commitPut(secondKey, temp);
    } finally {
      cache.abortPutIfNotCommitted(secondKey, temp);
    }

    assertThat(cache.get(firstKey)).isNotNull();
    assertThat(cache.get(secondKey)).isNotNull();
    assertThat(cacheDir.listFiles()).hasLength(3);

    cache.clear();

    assertThat(cache.get(firstKey)).isNull();
    assertThat(cache.get(secondKey)).isNull();
    // Now it should just contain the canary.
    assertThat(cacheDir.listFiles()).hasLength(1);
  }

  @Test
  public void recovery_withPartialWriteAndJournalEntry_deletesTempFileAndDecrementsSize() {
    String successKey = "success";
    File successTemp = cache.beginPut(successKey);
    try {
      byte[] bytes = new byte[size / 2];
      DiskCacheUtils.writeToFile(successTemp, bytes);
      cache.commitPut(successKey, successTemp);
    } finally {
      cache.abortPutIfNotCommitted(successKey, successTemp);
    }
    onIdleWorkerThread();
    Preconditions.checkNotNull(cache.get(successKey));

    String failKey = "fail";
    File failPermanent = new File(cacheDir, failKey);
    File failTemp = cache.beginPut(failKey);
    when(fileSystem.rename(failTemp, failPermanent)).thenReturn(false).thenCallRealMethod();

    // Simulate a crash by failing to calll abortPutIfNotCommitted.
    byte[] bytes1 = new byte[(size / 2) - 1];
    DiskCacheUtils.writeToFile(failTemp, bytes1);
    cache.commitPut(failKey, failTemp);

    // We should have the success permanent file, the failed temp file, and the canary file.
    assertThat(cacheDir.listFiles()).hasLength(3);

    // Re-open the cache.
    cache = newCache();

    String secondSuccessKey = "secondSuccess";
    File secondSuccessTemp = cache.beginPut(secondSuccessKey);
    try {
      byte[] bytes = new byte[(size / 2) - 1];
      DiskCacheUtils.writeToFile(secondSuccessTemp, bytes);
      cache.commitPut(secondSuccessKey, secondSuccessTemp);
    } finally {
      cache.abortPutIfNotCommitted(secondSuccessKey, secondSuccessTemp);
    }

    onIdleWorkerThread();
    assertThat(cache.get(successKey)).isNotNull();
    assertThat(cache.get(failKey)).isNull();
    assertThat(cache.get(secondSuccessKey)).isNotNull();
  }

  @Test
  public void recovery_withPartialWriteAndNoJournalEntry_deletesTempFile() {
    String partialWriteKey = "partialWriteKey";
    File partialWriteTemp = cache.beginPut(partialWriteKey);
    byte[] bytes1 = new byte[size];
    DiskCacheUtils.writeToFile(partialWriteTemp, bytes1);

    cache = newCache();

    // Verify we haven't done unexpected things to the cache size.
    String baseKey = "key";
    for (int i = 0; i < 4; i++) {
      String key = baseKey + i;
      File temp = cache.beginPut(key);
      try {
        byte[] bytes = new byte[(size / 4) + 1];
        DiskCacheUtils.writeToFile(temp, bytes);
        cache.commitPut(key, temp);
      } finally {
        cache.abortPutIfNotCommitted(key, temp);
      }
      testClock.advance(Duration.ofMillis(1));
    }

    onIdleWorkerThread();

    // Canary + 3 smaller files.
    assertThat(cacheDir.listFiles()).hasLength(4);

    for (int i = 0; i < 4; i++) {
      String key = baseKey + i;
      if (i == 0) {
        assertThat(cache.get(key)).isNull();
      } else {
        assertThat(cache.get(key)).isNotNull();
      }
    }
  }

  @Test
  public void recovery_withPendingDeleteForFile_deletesFileAndEntry() {
    String key = "key";
    File permanentFile = new File(cacheDir, key);
    when(fileSystem.delete(permanentFile)).thenReturn(false).thenCallRealMethod();

    File temp = cache.beginPut(key);
    try {
      DiskCacheUtils.writeToFile(temp, "data");
      cache.commitPut(key, temp);
    } finally {
      cache.abortPutIfNotCommitted(key, temp);
    }

    // Failed delete.
    cache.delete(key);

    // Failed delete + canary.
    assertThat(cacheDir.listFiles()).hasLength(2);

    cache = newCache();

    String otherKey = "other";
    temp = cache.beginPut(otherKey);
    try {
      DiskCacheUtils.writeToFile(temp, "otherData");
      cache.commitPut(otherKey, temp);
    } finally {
      cache.abortPutIfNotCommitted(otherKey, temp);
    }

    onIdleWorkerThread();
    assertThat(cache.get(key)).isNull();
    // Canary + second key.
    assertThat(cacheDir.listFiles()).hasLength(2);
  }

  @Test
  public void recovery_withInProgressWrite_doesNotDeleteFile() {
    String key = "key";
    String data = "data";
    File temp = cache.beginPut(key);
    try {
      DiskCacheUtils.writeToFile(temp, data);
      cache.commitPut(key, temp);
    } finally {
      cache.abortPutIfNotCommitted(key, temp);
    }
    // Simulate a concurrent recovery attempt now obtaining the write lock.
    cache.recoverPartialWrite(temp);
    // Make sure that it doesn't delete the fully written file
    File cacheFile = cache.get(key);
    assertThat(cacheFile).isNotNull();
    assertThat(readFromFile(cacheFile)).isEqualTo(data);
  }

  @Test
  public void setMaximumSizeBytes_increaseCacheSize_doesNotEvictEntries() {
    String key = "key";
    File toPut = cache.beginPut(key);

    cache.setMaximumSizeBytes(size * 3);
    try {
      // write a file that exceeds the old maximum
      byte[] bytes = new byte[size * 3];
      DiskCacheUtils.writeToFile(toPut, bytes);
      cache.commitPut(key, toPut);
    } finally {
      cache.abortPutIfNotCommitted(key, toPut);
    }

    assertThat(getSize(cacheDir)).isEqualTo(size * 3);
    assertThat(cache.getCurrentSizeBytes()).isEqualTo(size * 3);
  }

  @Test
  public void setMaximumSizeBytes_increaseCacheSize_evictEntries() {
    String key = "key";
    File toPut = cache.beginPut(key);

    cache.setMaximumSizeBytes(size * 2);
    try {
      // write a file that exceeds the new max
      byte[] bytes = new byte[size * 3];
      DiskCacheUtils.writeToFile(toPut, bytes);
      cache.commitPut(key, toPut);
    } finally {
      cache.abortPutIfNotCommitted(key, toPut);
    }

    onIdleWorkerThread();
    assertThat(getSize(cacheDir)).isEqualTo(0);
    assertThat(cache.getCurrentSizeBytes()).isEqualTo(0);
  }

  @Test
  public void setMaximumSizeBytes_decreaseCacheSize_doesNotEvictEntries() {
    String key = "key";
    File toPut = cache.beginPut(key);
    int tinySize = 20;
    try {
      // write a file that satisfies original and new cache space
      byte[] bytes = new byte[tinySize];
      DiskCacheUtils.writeToFile(toPut, bytes);
      cache.commitPut(key, toPut);
    } finally {
      cache.abortPutIfNotCommitted(key, toPut);
    }

    onIdleWorkerThread();
    assertThat(getSize(cacheDir)).isEqualTo(tinySize);
    assertThat(cache.getCurrentSizeBytes()).isEqualTo(tinySize);

    // shrinking size should not evict
    int newMax = size - 100;
    assertThat(newMax).isLessThan(size);
    cache.setMaximumSizeBytes(newMax);

    onIdleWorkerThread();
    assertThat(getSize(cacheDir)).isAtMost(tinySize);
    assertThat(cache.getCurrentSizeBytes()).isAtMost(tinySize);
  }

  @Test
  public void setMaximumSizeBytes_decreaseCacheSize_evictEntries() {
    String key = "key";
    File toPut = cache.beginPut(key);

    try {
      // write a file that satisfies original cache space
      byte[] bytes = new byte[size];
      DiskCacheUtils.writeToFile(toPut, bytes);
      cache.commitPut(key, toPut);
    } finally {
      cache.abortPutIfNotCommitted(key, toPut);
    }

    onIdleWorkerThread();
    assertThat(getSize(cacheDir)).isEqualTo(size);
    assertThat(cache.getCurrentSizeBytes()).isEqualTo(size);

    // shrinking size should evict cache as needed
    int newMax = size - 100;
    assertThat(newMax).isLessThan(size);
    cache.setMaximumSizeBytes(newMax);

    onIdleWorkerThread();
    assertThat(getSize(cacheDir)).isAtMost(newMax);
    assertThat(cache.getCurrentSizeBytes()).isAtMost(newMax);
  }

  @Test
  public void setMaximumSizeBytes_decreaseCacheSize_evictStaleEntries() {
    String keyStale = "keyStale";
    String keyLru = "keyLru";
    File toPutStale = cache.beginPut(keyStale);
    File toPutLru = cache.beginPut(keyLru);
    int smallSizeBytes = 1;

    try {
      byte[] bytes = new byte[size - smallSizeBytes];
      DiskCacheUtils.writeToFile(toPutStale, bytes);
      cache.commitPut(keyStale, toPutStale);
    } finally {
      cache.abortPutIfNotCommitted(keyStale, toPutStale);
    }

    // make the next entry far ahead in the future
    testClock.set(90);

    try {
      byte[] bytes = new byte[smallSizeBytes];
      DiskCacheUtils.writeToFile(toPutLru, bytes);
      cache.commitPut(keyLru, toPutLru);
    } finally {
      cache.abortPutIfNotCommitted(keyLru, toPutLru);
    }

    onIdleWorkerThread();
    assertThat(getSize(cacheDir)).isEqualTo(size);
    assertThat(cache.getCurrentSizeBytes()).isEqualTo(size);

    // shrinking size should evict cache as needed
    int newMax = size - 100;
    assertThat(newMax).isLessThan(size);
    assertThat(smallSizeBytes).isLessThan(newMax);
    cache.setMaximumSizeBytes(newMax);

    onIdleWorkerThread();
    assertThat(getSize(cacheDir)).isAtMost(smallSizeBytes);
    assertThat(cache.getCurrentSizeBytes()).isAtMost(smallSizeBytes);
  }

  @Test
  public void setMaximumSizeBytes_decreaseCacheSize_evictLruEntries() {
    String keyStale = "keyStale";
    String keyLru = "keyLru";
    File toPutStale = cache.beginPut(keyStale);
    File toPutLru = cache.beginPut(keyLru);
    int smallSizeBytes = 1;

    try {
      byte[] bytes = new byte[smallSizeBytes];
      DiskCacheUtils.writeToFile(toPutStale, bytes);
      cache.commitPut(keyStale, toPutStale);
    } finally {
      cache.abortPutIfNotCommitted(keyStale, toPutStale);
    }

    // make the next entry far ahead in the future
    testClock.set(90);

    try {
      byte[] bytes = new byte[size - smallSizeBytes];
      DiskCacheUtils.writeToFile(toPutLru, bytes);
      cache.commitPut(keyLru, toPutLru);
    } finally {
      cache.abortPutIfNotCommitted(keyLru, toPutLru);
    }

    onIdleWorkerThread();
    assertThat(getSize(cacheDir)).isEqualTo(size);
    assertThat(cache.getCurrentSizeBytes()).isEqualTo(size);

    // shrinking size should evict cache as needed
    int newMax = size - 100;
    assertThat(newMax).isLessThan(size);
    assertThat(smallSizeBytes).isLessThan(newMax);
    cache.setMaximumSizeBytes(newMax);

    onIdleWorkerThread();
    assertThat(getSize(cacheDir)).isAtMost(smallSizeBytes);
    assertThat(cache.getCurrentSizeBytes()).isAtMost(smallSizeBytes);
  }

  @Test
  public void recovery_withPartialWrite_removesTempFileAndLeavesNoPendingDeleteRow() {
    String failKey = "partialFailKey";
    File permanentFile = new File(cacheDir, failKey);
    File tempFile = cache.beginPut(failKey);
    when(fileSystem.rename(tempFile, permanentFile)).thenReturn(false).thenCallRealMethod();

    DiskCacheUtils.writeToFile(tempFile, "partial-data");
    cache.commitPut(failKey, tempFile);
    // Simulate process death before abortPutIfNotCommitted: .tmp exists, permanent does not,
    // journal row exists with pending_delete = 0.
    assertThat(tempFile.exists()).isTrue();
    assertThat(permanentFile.exists()).isFalse();
    assertThat(countJournalRows(failKey)).isEqualTo(1);

    cache = newCache();
    onIdleWorkerThread();

    assertThat(tempFile.exists()).isFalse();
    assertThat(cache.getCurrentSizeBytes()).isEqualTo(0L);
    assertThat(countJournalRows(failKey)).isEqualTo(0);
    assertThat(countPendingDeleteRows()).isEqualTo(0);

    // A second restart must not find or retry any stuck pending_delete rows.
    clearInvocations(fileSystem);
    cache = newCache();
    onIdleWorkerThread();
    assertThat(countPendingDeleteRows()).isEqualTo(0);
    verify(fileSystem, never()).delete(permanentFile);
  }

  @Test
  public void recovery_withPendingDeleteAndMissingFile_clearsStuckPendingDeleteRow() {
    String key = "externallyDeleted";
    File permanentFile = new File(cacheDir, key);
    when(fileSystem.delete(permanentFile)).thenReturn(false).thenCallRealMethod();

    putEntry(key, "data");
    cache.delete(key);
    assertThat(countPendingDeleteRows()).isEqualTo(1);

    assertThat(permanentFile.delete()).isTrue();

    cache = newCache();
    onIdleWorkerThread();

    assertThat(countJournalRows(key)).isEqualTo(0);
    assertThat(countPendingDeleteRows()).isEqualTo(0);
  }

  @Test
  public void get_concurrentReadersOnUnknownEntry_neverObserveNullFile() throws Exception {
    String key = "concurrentReadKey";
    String data = "expected-data";
    putEntry(key, data);
    File permanentFile = new File(cacheDir, key);

    ExecutorService executor = Executors.newFixedThreadPool(4);
    try {
      for (int round = 0; round < 50; round++) {
        cache = newCache();
        onIdleWorkerThread();

        CyclicBarrier existsBarrier = new CyclicBarrier(2);
        AtomicInteger existsCalls = new AtomicInteger(0);
        when(fileSystem.exists(permanentFile))
            .thenAnswer(
                invocation -> {
                  if (existsCalls.incrementAndGet() <= 2) {
                    existsBarrier.await(10, SECONDS);
                  }
                  return invocation.callRealMethod();
                });

        CyclicBarrier startBarrier = new CyclicBarrier(4);
        List<Callable<File>> readers = new ArrayList<>(4);
        for (int i = 0; i < 4; i++) {
          readers.add(
              () -> {
                startBarrier.await(10, SECONDS);
                return cache.get(key);
              });
        }

        List<Future<File>> futures = executor.invokeAll(readers);
        for (Future<File> future : futures) {
          File result = future.get(10, SECONDS);
          assertThat(result).isNotNull();
          assertThat(readFromFile(result)).isEqualTo(data);
        }
      }
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  public void clear_whilePutInProgress_preservesWriteLockAndPreventsSplitBrain()
      throws Exception {
    String key = "inProgressKey";
    File firstTemp = cache.beginPut(key);
    assertThat(firstTemp).isNotNull();
    DiskCacheUtils.writeToFile(firstTemp, "first");

    cache.clear();

    AtomicBoolean firstReleased = new AtomicBoolean(false);
    AtomicBoolean secondObservedFirstReleased = new AtomicBoolean(false);
    CountDownLatch secondStarted = new CountDownLatch(1);
    CountDownLatch secondDone = new CountDownLatch(1);

    Thread secondWriter =
        new Thread(
            () -> {
              secondStarted.countDown();
              File secondTemp = cache.beginPut(key);
              try {
                secondObservedFirstReleased.set(firstReleased.get());
                assertThat(secondTemp).isNotNull();
                DiskCacheUtils.writeToFile(secondTemp, "second");
                cache.commitPut(key, secondTemp);
              } finally {
                cache.abortPutIfNotCommitted(key, secondTemp);
                secondDone.countDown();
              }
            },
            "disk-cache-second-writer");
    secondWriter.start();

    assertThat(secondStarted.await(10, SECONDS)).isTrue();
    long deadlineNanos = System.nanoTime() + SECONDS.toNanos(10);
    while (secondWriter.getState() != Thread.State.WAITING
        && secondWriter.getState() != Thread.State.TIMED_WAITING) {
      assertThat(System.nanoTime()).isLessThan(deadlineNanos);
      Thread.yield();
    }

    try {
      cache.commitPut(key, firstTemp);
    } finally {
      firstReleased.set(true);
      cache.abortPutIfNotCommitted(key, firstTemp);
    }

    assertThat(secondDone.await(10, SECONDS)).isTrue();
    secondWriter.join(SECONDS.toMillis(10));
    assertThat(secondObservedFirstReleased.get()).isTrue();
    assertThat(readFromFile(cache.get(key))).isEqualTo("second");
  }

  @Test
  public void concurrentGetPutDeleteClear_acrossInactiveEviction_neverSplitBrainsOrThrows()
      throws Exception {
    // Prime EntryCache beyond its 6000 inactive-entry capacity first.
    for (int i = 0; i < 6100; i++) {
      assertThat(cache.get("prime-" + i)).isNull();
    }

    String[] hotKeys = new String[] {"hot0", "hot1", "hot2"};
    AtomicInteger[] activeWriters = new AtomicInteger[hotKeys.length];
    for (int i = 0; i < hotKeys.length; i++) {
      activeWriters[i] = new AtomicInteger(0);
    }

    int threadCount = 4;
    int iterations = 120;
    ExecutorService executor = Executors.newFixedThreadPool(threadCount);
    CyclicBarrier startBarrier = new CyclicBarrier(threadCount);
    try {
      List<Callable<Void>> workers = new ArrayList<>(threadCount);
      for (int t = 0; t < threadCount; t++) {
        final int threadIdx = t;
        workers.add(
            () -> {
              startBarrier.await(10, SECONDS);
              for (int i = 0; i < iterations; i++) {
                int keyIdx = (i + threadIdx) % hotKeys.length;
                String key = hotKeys[keyIdx];
                int op = (i + threadIdx) % 6;
                if (op == 0 || op == 1) {
                  File temp = cache.beginPut(key);
                  try {
                    assertThat(activeWriters[keyIdx].incrementAndGet()).isEqualTo(1);
                    if (temp != null) {
                      DiskCacheUtils.writeToFile(temp, key);
                      cache.commitPut(key, temp);
                    }
                  } finally {
                    try {
                      assertThat(activeWriters[keyIdx].decrementAndGet()).isEqualTo(0);
                    } finally {
                      cache.abortPutIfNotCommitted(key, temp);
                    }
                  }
                } else if (op == 2 || op == 3) {
                  File result = cache.get(key);
                  if (result != null) {
                    assertThat(result.getName()).isEqualTo(key);
                  }
                } else if (op == 4) {
                  cache.delete(key);
                } else if (threadIdx == 0 && i % 18 == 0) {
                  cache.clear();
                }
              }
              return null;
            });
      }

      List<Future<Void>> futures = executor.invokeAll(workers);
      for (Future<Void> future : futures) {
        future.get(10, SECONDS);
      }
    } finally {
      executor.shutdownNow();
    }
    onIdleWorkerThread();
    assertThat(querySizeTableRowCount()).isEqualTo(1L);
    assertThat(cache.getCurrentSizeBytes()).isEqualTo(querySizeTableBytes());
    assertThat(queryNonPendingJournalSum()).isEqualTo(cache.getCurrentSizeBytes());
    assertThat(countPendingDeleteRows()).isEqualTo(0);
    assertThat(getSize(cacheDir)).isEqualTo(cache.getCurrentSizeBytes());
  }

  @Test
  public void delete_whilePutInProgress_blocksUntilPutCommitsAndKeepsSizeConsistent()
      throws Exception {
    String key = "raceDeletePutKey";
    File temp = cache.beginPut(key);
    assertThat(temp).isNotNull();
    DiskCacheUtils.writeToFile(temp, "hello");

    CountDownLatch deleteStarted = new CountDownLatch(1);
    CountDownLatch deleteDone = new CountDownLatch(1);
    Thread deleter =
        new Thread(
            () -> {
              deleteStarted.countDown();
              cache.delete(Collections.singletonList(key));
              deleteDone.countDown();
            },
            "disk-cache-deleter");
    deleter.start();

    assertThat(deleteStarted.await(10, SECONDS)).isTrue();
    awaitWaitingOrFinished(deleter, deleteDone);

    try {
      cache.commitPut(key, temp);
    } finally {
      cache.abortPutIfNotCommitted(key, temp);
    }

    assertThat(deleteDone.await(10, SECONDS)).isTrue();
    deleter.join(SECONDS.toMillis(10));

    assertThat(cache.get(key)).isNull();
    assertThat(cache.getCurrentSizeBytes()).isEqualTo(0L);
    assertThat(querySizeTableBytes()).isEqualTo(0L);
    assertThat(countJournalRows(key)).isEqualTo(0);
    assertThat(new File(cacheDir, key).exists()).isFalse();
  }

  @Test
  public void delete_multiKeyBatch_blocksConcurrentPutUntilJournalDeleteCompletes()
      throws Exception {
    putEntry("k1", "first");
    putEntry("k2", "secon");

    File k2File = new File(cacheDir, "k2");
    CountDownLatch startPut = new CountDownLatch(1);
    CountDownLatch putDone = new CountDownLatch(1);
    Thread putter =
        new Thread(
            () -> {
              try {
                assertThat(startPut.await(10, SECONDS)).isTrue();
                putEntry("k1", "new-data");
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RuntimeException(e);
              } finally {
                putDone.countDown();
              }
            },
            "disk-cache-putter");
    putter.start();

    doAnswer(
            invocation -> {
              startPut.countDown();
              awaitWaitingOrFinished(putter, putDone);
              return invocation.callRealMethod();
            })
        .when(fileSystem)
        .delete(k2File);

    cache.delete(Arrays.asList("k1", "k2"));

    assertThat(putDone.await(10, SECONDS)).isTrue();
    putter.join(SECONDS.toMillis(10));

    File result = cache.get("k1");
    assertThat(result).isNotNull();
    assertThat(readFromFile(result)).isEqualTo("new-data");
    assertThat(countJournalRows("k1")).isEqualTo(1);
    assertThat(cache.getCurrentSizeBytes()).isEqualTo(8L);
    assertThat(querySizeTableBytes()).isEqualTo(8L);
    assertThat(queryNonPendingJournalSum()).isEqualTo(8L);
  }

  @Test
  public void delete_concurrentMultiKeyReversedOrder_neverDeadlocks() throws Exception {
    List<String> forward = Arrays.asList("a", "b", "c", "d");
    List<String> reversed = Arrays.asList("d", "c", "b", "a");
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      for (int round = 0; round < 30; round++) {
        for (String key : forward) {
          putEntry(key, "val-" + key);
        }
        CyclicBarrier barrier = new CyclicBarrier(2);
        Future<List<String>> f1 =
            executor.submit(
                () -> {
                  barrier.await(10, SECONDS);
                  return cache.delete(forward);
                });
        Future<List<String>> f2 =
            executor.submit(
                () -> {
                  barrier.await(10, SECONDS);
                  return cache.delete(reversed);
                });
        f1.get(10, SECONDS);
        f2.get(10, SECONDS);
        assertThat(cache.getCurrentSizeBytes()).isEqualTo(0L);
        assertThat(querySizeTableBytes()).isEqualTo(0L);
      }
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  public void clear_whilePutInProgressWithoutSecondWriter_leavesNoPhantomJournalRowOrSize() {
    String key = "phantomKey";
    File temp = cache.beginPut(key);
    assertThat(temp).isNotNull();
    DiskCacheUtils.writeToFile(temp, "first");

    cache.clear();

    try {
      cache.commitPut(key, temp);
    } finally {
      cache.abortPutIfNotCommitted(key, temp);
    }

    assertThat(cache.get(key)).isNull();
    assertThat(countJournalRows(key)).isEqualTo(0);
    assertThat(cache.getCurrentSizeBytes()).isEqualTo(0L);
    assertThat(querySizeTableBytes()).isEqualTo(0L);
    assertThat(querySizeTableRowCount()).isEqualTo(1L);
  }

  @Test
  public void clear_whileCommitPutInProgress_neverLeavesEmptySizeTableOrPhantomSize()
      throws Exception {
    String key = "commitClearRace";
    File temp = cache.beginPut(key);
    assertThat(temp).isNotNull();
    DiskCacheUtils.writeToFile(temp, "payload");
    File permanentFile = new File(cacheDir, key);

    CountDownLatch startClear = new CountDownLatch(1);
    CountDownLatch clearDone = new CountDownLatch(1);
    Thread clearer =
        new Thread(
            () -> {
              try {
                assertThat(startClear.await(10, SECONDS)).isTrue();
                cache.clear();
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RuntimeException(e);
              } finally {
                clearDone.countDown();
              }
            },
            "disk-cache-clearer");
    clearer.start();

    doAnswer(
            invocation -> {
              startClear.countDown();
              awaitWaitingOrFinished(clearer, clearDone);
              return invocation.callRealMethod();
            })
        .when(fileSystem)
        .rename(temp, permanentFile);

    try {
      cache.commitPut(key, temp);
    } finally {
      cache.abortPutIfNotCommitted(key, temp);
    }

    assertThat(clearDone.await(10, SECONDS)).isTrue();
    clearer.join(SECONDS.toMillis(10));

    assertThat(querySizeTableRowCount()).isEqualTo(1L);
    assertThat(querySizeTableBytes()).isEqualTo(0L);
    assertThat(cache.getCurrentSizeBytes()).isEqualTo(0L);
    assertThat(countJournalRows(key)).isEqualTo(0);
    assertThat(permanentFile.exists()).isFalse();
    assertThat(temp.exists()).isFalse();

    putEntry("afterClear", "ok");
    assertThat(cache.getCurrentSizeBytes()).isEqualTo(2L);
    assertThat(querySizeTableBytes()).isEqualTo(2L);
  }

  @Test
  public void commitPut_afterFailedPreviousRename_updatesSizeToReplacementSize() {
    String key = "replaceKey";
    File temp = cache.beginPut(key);
    assertThat(temp).isNotNull();
    when(fileSystem.rename(temp, new File(cacheDir, key))).thenReturn(false).thenCallRealMethod();
    DiskCacheUtils.writeToFile(temp, "first data");
    cache.commitPut(key, temp);

    // Simulate process crash before abortPutIfNotCommitted and immediate overwrite on restart.
    cache = newCache();
    String expectedData = "second data";
    temp = cache.beginPut(key);
    assertThat(temp).isNotNull();
    try {
      DiskCacheUtils.writeToFile(temp, expectedData);
      cache.commitPut(key, temp);
    } finally {
      cache.abortPutIfNotCommitted(key, temp);
    }

    assertThat(cache.getCurrentSizeBytes()).isEqualTo((long) expectedData.length());
    assertThat(querySizeTableBytes()).isEqualTo((long) expectedData.length());
    assertThat(queryNonPendingJournalSum()).isEqualTo((long) expectedData.length());
  }

  @Test
  public void getCurrentSizeBytes_onNewlyConstructedCache_returnsPersistedSize() {
    putEntry("k1", "persisted");
    assertThat(cache.getCurrentSizeBytes()).isEqualTo(9L);

    cache = newCache();
    assertThat(cache.getCurrentSizeBytes()).isEqualTo(9L);
  }

  @Test
  public void setMaximumSizeBytes_onNewlyConstructedCache_evictsPersistedEntries() {
    byte[] payload = new byte[size / 2];
    putBytes("k1", payload);
    testClock.advance(Duration.ofMillis(1));
    putBytes("k2", payload);

    cache = newCache();
    cache.setMaximumSizeBytes(size / 2);
    onIdleWorkerThread();

    assertThat(cache.getCurrentSizeBytes()).isAtMost((long) (size / 2));
    assertThat(querySizeTableBytes()).isEqualTo(cache.getCurrentSizeBytes());
  }

  @Test
  public void delete_onNewlyConstructedCache_updatesPersistedSizeWithoutClobbering() {
    putEntry("k1", "12345");
    putEntry("k2", "1234567890");

    cache = newCache();
    cache.delete("k1");

    assertThat(cache.get("k1")).isNull();
    assertThat(cache.get("k2")).isNotNull();
    assertThat(cache.getCurrentSizeBytes()).isEqualTo(10L);
    assertThat(querySizeTableBytes()).isEqualTo(10L);
  }

  @Test
  public void concurrentFirstAccess_acrossGetDeleteAndGetSize_neverClobbersSizeJournal()
      throws Exception {
    for (int round = 0; round < 20; round++) {
      cache.clear();
      for (int i = 0; i < 4; i++) {
        putEntry("k" + i, "0123456789");
      }

      JournaledLruDiskCache freshCache = newCache();
      CyclicBarrier barrier = new CyclicBarrier(3);
      ExecutorService executor = Executors.newFixedThreadPool(3);
      try {
        Future<Long> sizeFuture =
            executor.submit(
                () -> {
                  barrier.await(10, SECONDS);
                  return freshCache.getCurrentSizeBytes();
                });
        Future<File> getFuture =
            executor.submit(
                () -> {
                  barrier.await(10, SECONDS);
                  return freshCache.get("k1");
                });
        Future<Void> deleteFuture =
            executor.submit(
                () -> {
                  barrier.await(10, SECONDS);
                  freshCache.delete("k0");
                  return null;
                });

        long observedSize = sizeFuture.get(10, SECONDS);
        assertThat(observedSize).isAnyOf(30L, 40L);
        assertThat(getFuture.get(10, SECONDS)).isNotNull();
        deleteFuture.get(10, SECONDS);
      } finally {
        executor.shutdownNow();
      }

      assertThat(freshCache.getCurrentSizeBytes()).isEqualTo(30L);
      assertThat(querySizeTableBytes()).isEqualTo(30L);
      assertThat(queryNonPendingJournalSum()).isEqualTo(30L);
    }
  }

  @Test
  public void get_warmEntryCacheHitAfterOsCacheWipe_returnsNullAndResetsSize() {
    putEntry("k1", "hello-data");
    putEntry("k2", "world-data");

    assertThat(cache.get("k1")).isNotNull();
    assertThat(cache.get("k2")).isNotNull();
    assertThat(cache.get("missing")).isNull();

    File canaryFile = new File(cacheDir, "cache_canary");
    File k1File = new File(cacheDir, "k1");
    File missingFile = new File(cacheDir, "missing");
    clearInvocations(fileSystem);

    assertThat(cache.get("k1")).isNotNull();
    verify(fileSystem, times(1)).exists(canaryFile);
    verify(fileSystem, never()).exists(k1File);

    assertThat(cache.get("missing")).isNull();
    verify(fileSystem, times(1)).exists(canaryFile);
    verify(fileSystem, never()).exists(missingFile);

    // Simulate OS wiping cache directory while process stays alive with warm EntryCache.
    diskCacheDirRule.cleanup();

    assertThat(cache.get("k1")).isNull();
    assertThat(cache.getCurrentSizeBytes()).isEqualTo(0L);
    assertThat(querySizeTableBytes()).isEqualTo(0L);
    assertThat(countJournalRows("k1")).isEqualTo(0);
    assertThat(countJournalRows("k2")).isEqualTo(0);
    assertThat(cache.get("k2")).isNull();
    assertThat(canaryFile.exists()).isTrue();

    putEntry("k1", "fresh");
    assertThat(cache.get("k1")).isNotNull();
    assertThat(cache.getCurrentSizeBytes()).isEqualTo(5L);
  }

  @Test
  public void wrapper_getCurrentSizeBytesAndDeleteBeforeGetOrPut_initializesFromPersistedDb()
      throws Exception {
    GlideJournaledLruDiskCacheWrapper firstWrapper =
        new GlideJournaledLruDiskCacheWrapper(
            cacheDir,
            dbHelper,
            Looper.getMainLooper(),
            /* staleEvictionThresholdMs= */ Long.MAX_VALUE,
            testClock);
    Key firstKey = new TestKey("key1");
    Key secondKey = new TestKey("key2");

    firstWrapper.put(
        firstKey,
        file -> {
          DiskCacheUtils.writeToFile(file, "12345");
          return true;
        });
    firstWrapper.put(
        secondKey,
        file -> {
          DiskCacheUtils.writeToFile(file, "1234567");
          return true;
        });
    assertThat(firstWrapper.getCurrentSizeBytes()).isEqualTo(12L);

    // Re-instantiate wrapper over existing persisted database and files.
    GlideJournaledLruDiskCacheWrapper reopened =
        new GlideJournaledLruDiskCacheWrapper(
            cacheDir,
            dbHelper,
            Looper.getMainLooper(),
            /* staleEvictionThresholdMs= */ Long.MAX_VALUE,
            testClock);
    assertThat(reopened.getCurrentSizeBytes()).isEqualTo(12L);

    GlideJournaledLruDiskCacheWrapper reopenedForDelete =
        new GlideJournaledLruDiskCacheWrapper(
            cacheDir,
            dbHelper,
            Looper.getMainLooper(),
            /* staleEvictionThresholdMs= */ Long.MAX_VALUE,
            testClock);
    reopenedForDelete.delete(firstKey);
    assertThat(reopenedForDelete.getCurrentSizeBytes()).isEqualTo(7L);
    assertThat(reopenedForDelete.get(firstKey)).isNull();
    assertThat(reopenedForDelete.get(secondKey)).isNotNull();

    // Calling setMaximumSizeBytes from a background thread also initializes persisted state.
    GlideJournaledLruDiskCacheWrapper reopenedForSetMax =
        new GlideJournaledLruDiskCacheWrapper(
            cacheDir,
            dbHelper,
            Looper.getMainLooper(),
            /* staleEvictionThresholdMs= */ Long.MAX_VALUE,
            testClock);
    ExecutorService bg = Executors.newSingleThreadExecutor();
    try {
      bg.submit(() -> reopenedForSetMax.setMaximumSizeBytes(100L)).get(10, SECONDS);
    } finally {
      bg.shutdownNow();
    }
    assertThat(reopenedForSetMax.getCurrentSizeBytes()).isEqualTo(7L);
  }

  @Test
  public void wrapperPut_withStaleTempFileAndByteBufferToFile_overwritesCleanlyAndTracksSize() {
    Key key = new TestKey("staleTempKey");
    String safeKey = new SafeKeyGenerator().getSafeKey(key);

    // Initialize cache_canary so reopening does not wipe cacheDir before recovery runs.
    File seedTemp = cache.beginPut("seedKey");
    cache.abortPutIfNotCommitted("seedKey", seedTemp);
    assertThat(new File(cacheDir, "cache_canary").exists()).isTrue();

    // Write a 5000-byte leftover .tmp file simulating a prior crashed write.
    File staleTempFile = new File(cacheDir, safeKey + JournaledLruDiskCache.TEMP_FILE_INDICATOR);
    byte[] staleBytes = new byte[5000];
    Arrays.fill(staleBytes, (byte) 0x5A);
    DiskCacheUtils.writeToFile(staleTempFile, staleBytes);
    assertThat(staleTempFile.length()).isEqualTo(5000L);

    // Reopen wrapper; do NOT idle workLooper so RecoveryManager has not cleaned up stale .tmp yet.
    GlideJournaledLruDiskCacheWrapper wrapper =
        new GlideJournaledLruDiskCacheWrapper(
            cacheDir,
            dbHelper,
            Looper.getMainLooper(),
            /* staleEvictionThresholdMs= */ Long.MAX_VALUE,
            testClock);

    byte[] expectedBytes = new byte[100];
    for (int i = 0; i < expectedBytes.length; i++) {
      expectedBytes[i] = (byte) (i + 1);
    }
    ByteBuffer payload = ByteBuffer.wrap(expectedBytes);
    AtomicBoolean fileClearedBeforeWrite = new AtomicBoolean(false);
    wrapper.put(
        key,
        file -> {
          fileClearedBeforeWrite.set(!file.exists());
          try {
            ByteBufferUtil.toFile(payload, file);
            return true;
          } catch (IOException e) {
            throw new RuntimeException(e);
          }
        });

    assertThat(fileClearedBeforeWrite.get()).isTrue();
    File cached = wrapper.get(key);
    assertThat(cached).isNotNull();
    assertThat(cached.length()).isEqualTo(100L);
    assertThat(DiskCacheUtils.readFromFile(cached)).isEqualTo(expectedBytes);
    assertThat(staleTempFile.exists()).isFalse();
    assertThat(wrapper.getCurrentSizeBytes()).isEqualTo(100L);
    assertThat(querySizeTableBytes()).isEqualTo(100L);
    assertThat(queryNonPendingJournalSum()).isEqualTo(100L);

    onIdleWorkerThread();
    assertThat(wrapper.get(key)).isNotNull();
    assertThat(wrapper.getCurrentSizeBytes()).isEqualTo(100L);
    assertThat(querySizeTableBytes()).isEqualTo(100L);
  }

  @Test
  public void wrapperPut_whenStaleTempFileHasPriorJournalRow_updatesSizeToNewByteBufferLength() {
    Key key = new TestKey("staleTempWithJournalKey");
    String safeKey = new SafeKeyGenerator().getSafeKey(key);

    // Simulate a crashed commitPut that recorded 5000 bytes in the journal before rename failed.
    File temp = cache.beginPut(safeKey);
    assertThat(temp).isNotNull();
    when(fileSystem.rename(temp, new File(cacheDir, safeKey)))
        .thenReturn(false)
        .thenCallRealMethod();
    byte[] staleBytes = new byte[5000];
    Arrays.fill(staleBytes, (byte) 0x7E);
    DiskCacheUtils.writeToFile(temp, staleBytes);
    cache.commitPut(safeKey, temp);
    assertThat(cache.getCurrentSizeBytes()).isEqualTo(5000L);
    assertThat(temp.exists()).isTrue();

    // Reopen wrapper before RecoveryManager runs on workLooper, then write 100 bytes via
    // ByteBufferUtil.toFile().
    GlideJournaledLruDiskCacheWrapper wrapper =
        new GlideJournaledLruDiskCacheWrapper(
            cacheDir,
            dbHelper,
            Looper.getMainLooper(),
            /* staleEvictionThresholdMs= */ Long.MAX_VALUE,
            testClock);

    byte[] expectedBytes = new byte[100];
    for (int i = 0; i < expectedBytes.length; i++) {
      expectedBytes[i] = (byte) (100 - i);
    }
    ByteBuffer payload = ByteBuffer.wrap(expectedBytes);
    wrapper.put(
        key,
        file -> {
          try {
            ByteBufferUtil.toFile(payload, file);
            return true;
          } catch (IOException e) {
            throw new RuntimeException(e);
          }
        });

    File cached = wrapper.get(key);
    assertThat(cached).isNotNull();
    assertThat(cached.length()).isEqualTo(100L);
    assertThat(DiskCacheUtils.readFromFile(cached)).isEqualTo(expectedBytes);
    assertThat(wrapper.getCurrentSizeBytes()).isEqualTo(100L);
    assertThat(querySizeTableBytes()).isEqualTo(100L);
    assertThat(queryNonPendingJournalSum()).isEqualTo(100L);
  }

  @Test
  public void wrapperPut_whenStaleTempFileDeletionFails_skipsWriteAndCommitPut()
      throws IOException {
    Key key = new TestKey("undeletableTempKey");
    String safeKey = new SafeKeyGenerator().getSafeKey(key);

    // Initialize cache_canary so verifyCanaryOrClear() does not wipe cacheDir before delete().
    File seedTemp = cache.beginPut("seedKey");
    cache.abortPutIfNotCommitted("seedKey", seedTemp);
    assertThat(new File(cacheDir, "cache_canary").exists()).isTrue();

    // Non-empty directory at <safeKey>.tmp makes exists() == true and delete() == false.
    File staleTempDir = new File(cacheDir, safeKey + JournaledLruDiskCache.TEMP_FILE_INDICATOR);
    assertThat(staleTempDir.mkdirs()).isTrue();
    File child = new File(staleTempDir, "pinned");
    assertThat(child.createNewFile()).isTrue();

    GlideJournaledLruDiskCacheWrapper wrapper =
        new GlideJournaledLruDiskCacheWrapper(
            cacheDir,
            dbHelper,
            Looper.getMainLooper(),
            /* staleEvictionThresholdMs= */ Long.MAX_VALUE,
            testClock);

    AtomicBoolean writerInvoked = new AtomicBoolean(false);
    wrapper.put(
        key,
        file -> {
          writerInvoked.set(true);
          return true;
        });

    assertThat(writerInvoked.get()).isFalse();
    assertThat(wrapper.get(key)).isNull();
    assertThat(wrapper.getCurrentSizeBytes()).isEqualTo(0L);
    assertThat(querySizeTableBytes()).isEqualTo(0L);
    assertThat(countJournalRows(safeKey)).isEqualTo(0);

    // Clean up directory so cache teardown succeeds cleanly.
    assertThat(child.delete()).isTrue();
    assertThat(staleTempDir.delete()).isTrue();
  }

  @Test
  public void wrapperPut_whenStaleTempDeletedAndWriterReturnsFalse_rollsBackPriorJournalEntry() {
    Key key = new TestKey("staleTempWriterFailKey");
    String safeKey = new SafeKeyGenerator().getSafeKey(key);

    File temp = cache.beginPut(safeKey);
    assertThat(temp).isNotNull();
    when(fileSystem.rename(temp, new File(cacheDir, safeKey)))
        .thenReturn(false)
        .thenCallRealMethod();
    DiskCacheUtils.writeToFile(temp, new byte[5000]);
    cache.commitPut(safeKey, temp);
    assertThat(cache.getCurrentSizeBytes()).isEqualTo(5000L);

    GlideJournaledLruDiskCacheWrapper wrapper =
        new GlideJournaledLruDiskCacheWrapper(
            cacheDir,
            dbHelper,
            Looper.getMainLooper(),
            /* staleEvictionThresholdMs= */ Long.MAX_VALUE,
            testClock);

    wrapper.put(key, file -> false);

    assertThat(temp.exists()).isFalse();
    assertThat(wrapper.get(key)).isNull();
    assertThat(wrapper.getCurrentSizeBytes()).isEqualTo(0L);
    assertThat(querySizeTableBytes()).isEqualTo(0L);
    assertThat(countJournalRows(safeKey)).isEqualTo(0);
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

  private void putEntry(String key, String data) {
    putBytes(key, data.getBytes());
  }

  private void putBytes(String key, byte[] bytes) {
    File temp = cache.beginPut(key);
    try {
      DiskCacheUtils.writeToFile(temp, bytes);
      cache.commitPut(key, temp);
    } finally {
      cache.abortPutIfNotCommitted(key, temp);
    }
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
            .rawQuery("SELECT " + SizeTable.Columns.SIZE + " FROM " + SizeTable.TABLE_NAME, null)) {
      assertThat(cursor.moveToFirst()).isTrue();
      return cursor.getLong(0);
    }
  }

  private long querySizeTableRowCount() {
    try (Cursor cursor =
        dbHelper
            .getReadableDatabase()
            .rawQuery("SELECT COUNT(*) FROM " + SizeTable.TABLE_NAME, null)) {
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
    return countJournalRows(JournalTable.Columns.KEY + " = ?", new String[] {key});
  }

  private int countPendingDeleteRows() {
    return countJournalRows(JournalTable.Columns.PENDING_DELETE + " != 0", null);
  }

  private int countJournalRows(String selection, String[] selectionArgs) {
    SQLiteDatabase db = dbHelper.getReadableDatabase();
    try (Cursor cursor =
        db.query(
            JournalTable.TABLE_NAME,
            new String[] {JournalTable.Columns.KEY},
            selection,
            selectionArgs,
            null,
            null,
            null)) {
      return cursor.getCount();
    }
  }

  private static long getSize(File file) {
    long result = 0;
    if (file.isDirectory()) {
      for (File f : file.listFiles()) {
        result += getSize(f);
      }
    } else {
      result = file.length();
    }
    return result;
  }

  private static String readFromFile(File file) {
    byte[] data = DiskCacheUtils.readFromFile(file);
    return new String(data);
  }
}
