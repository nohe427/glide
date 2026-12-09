/*
 * Copyright (C) 2011 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.bumptech.glide.disklrucache;

import static com.bumptech.glide.disklrucache.DiskLruCache.JOURNAL_FILE;
import static com.bumptech.glide.disklrucache.DiskLruCache.JOURNAL_FILE_BACKUP;
import static com.bumptech.glide.disklrucache.DiskLruCache.MAGIC;
import static com.bumptech.glide.disklrucache.DiskLruCache.VERSION_1;
import static com.google.common.truth.Fact.simpleFact;
import static com.google.common.truth.Truth.assertThat;
import static org.hamcrest.core.IsNot.not;
import static org.junit.Assume.assumeThat;

import com.google.common.truth.ComparableSubject;
import com.google.common.truth.FailureMetadata;
import com.google.common.truth.Subject;
import com.google.common.truth.Truth;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.FilterWriter;
import java.io.IOException;
import java.io.Reader;
import java.io.StringWriter;
import java.io.Writer;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.hamcrest.core.StringStartsWith;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

@RunWith(JUnit4.class)
public final class DiskLruCacheTest {
  private final int appVersion = 100;
  private File cacheDir;
  private File journalFile;
  private File journalBkpFile;
  private DiskLruCache cache;

  @Rule public TemporaryFolder tempDir = new TemporaryFolder();

  @BeforeClass
  public static void setUpClass() {
    assumeThat(System.getProperty("os.name"), not(StringStartsWith.startsWith("Windows")));
  }

  @Before public void setUp() throws Exception {
    cacheDir = tempDir.newFolder("DiskLruCacheTest");
    journalFile = new File(cacheDir, JOURNAL_FILE);
    journalBkpFile = new File(cacheDir, JOURNAL_FILE_BACKUP);
    for (File file : cacheDir.listFiles()) {
      file.delete();
    }
    cache = DiskLruCache.open(cacheDir, appVersion, Integer.MAX_VALUE);
  }

  @After public void tearDown() throws Exception {
    cache.close();
  }

  @Test public void emptyCache() throws Exception {
    cache.close();
    assertJournalEquals();
  }

  @Test public void writeAndReadEntry() throws Exception {
    DiskLruCache.Editor creator = cache.edit("k1");
    creator.set("ABC");
    assertThat(creator.getString()).isNull();
    creator.commit();

    DiskLruCache.Value value = cache.get("k1");
    assertThat(value.getString()).isEqualTo("ABC");
    assertThat(value.getLength()).isEqualTo(3);
  }

  @Test public void readAndWriteEntryAcrossCacheOpenAndClose() throws Exception {
    DiskLruCache.Editor creator = cache.edit("k1");
    creator.set("A");
    creator.commit();
    cache.close();

    cache = DiskLruCache.open(cacheDir, appVersion, Integer.MAX_VALUE);
    DiskLruCache.Value value = cache.get("k1");
    assertThat(value.getString()).isEqualTo("A");
    assertThat(value.getLength()).isEqualTo(1);
  }

  @Test public void readAndWriteEntryWithoutProperClose() throws Exception {
    DiskLruCache.Editor creator = cache.edit("k1");
    creator.set("A");
    creator.commit();

    // Simulate a dirty close of 'cache' by opening the cache directory again.
    DiskLruCache cache2 = DiskLruCache.open(cacheDir, appVersion, Integer.MAX_VALUE);
    DiskLruCache.Value value = cache2.get("k1");
    assertThat(value.getString()).isEqualTo("A");
    assertThat(value.getLength()).isEqualTo(1);
    cache2.close();
  }

  @Test public void journalWithEditAndPublish() throws Exception {
    DiskLruCache.Editor creator = cache.edit("k1");
    assertJournalEquals("DIRTY k1"); // DIRTY must always be flushed.
    creator.set("AB");
    creator.commit();
    cache.close();
    assertJournalEquals("DIRTY k1", "CLEAN k1 2");
  }

  @Test public void revertedNewFileIsRemoveInJournal() throws Exception {
    DiskLruCache.Editor creator = cache.edit("k1");
    assertJournalEquals("DIRTY k1"); // DIRTY must always be flushed.
    creator.set("AB");
    creator.abort();
    cache.close();
    assertJournalEquals("DIRTY k1", "REMOVE k1");
  }

  @Test public void unterminatedEditIsRevertedOnClose() throws Exception {
    cache.edit("k1");
    cache.close();
    assertJournalEquals("DIRTY k1", "REMOVE k1");
  }

  @Test public void journalDoesNotIncludeReadOfYetUnpublishedValue() throws Exception {
    DiskLruCache.Editor creator = cache.edit("k1");
    assertThat(cache.get("k1")).isNull();
    creator.set("ABC");
    creator.commit();
    cache.close();
    assertJournalEquals("DIRTY k1", "CLEAN k1 3");
  }

  @Test public void journalWithEditAndPublishAndRead() throws Exception {
    DiskLruCache.Editor k1Creator = cache.edit("k1");
    k1Creator.set("AB");
    k1Creator.commit();
    DiskLruCache.Editor k2Creator = cache.edit("k2");
    k2Creator.set("DEF");
    k2Creator.commit();
    DiskLruCache.Value k1Value = cache.get("k1");
    assertThat(k1Value).isNotNull();
    cache.close();
    assertJournalEquals("DIRTY k1", "CLEAN k1 2", "DIRTY k2", "CLEAN k2 3", "READ k1");
  }

  @Test public void cannotOperateOnEditAfterPublish() throws Exception {
    DiskLruCache.Editor editor = cache.edit("k1");
    editor.set("A");
    editor.commit();
    assertInoperable(editor);
  }

  @Test public void cannotOperateOnEditAfterRevert() throws Exception {
    DiskLruCache.Editor editor = cache.edit("k1");
    editor.set("A");
    editor.abort();
    assertInoperable(editor);
  }

  @Test public void explicitRemoveAppliedToDiskImmediately() throws Exception {
    DiskLruCache.Editor editor = cache.edit("k1");
    editor.set("ABC");
    editor.commit();
    File k1 = getCleanFile("k1");
    assertThat(readFile(k1)).isEqualTo("ABC");
    cache.remove("k1");
    assertThat(k1.exists()).isFalse();
  }

  @Test public void openWithDirtyKeyDeletesAllFilesForThatKey() throws Exception {
    cache.close();
    File cleanFile0 = getCleanFile("k1");
    File dirtyFile0 = getDirtyFile("k1");
    writeFile(cleanFile0, "A");
    writeFile(dirtyFile0, "C");
    createJournal("CLEAN k1 1", "DIRTY   k1");
    cache = DiskLruCache.open(cacheDir, appVersion, Integer.MAX_VALUE);
    assertThat(cleanFile0.exists()).isFalse();
    assertThat(dirtyFile0.exists()).isFalse();
    assertThat(cache.get("k1")).isNull();
  }

  @Test public void openWithInvalidVersionClearsDirectory() throws Exception {
    cache.close();
    generateSomeGarbageFiles();
    createJournalWithHeader(MAGIC, "0", "100", "1", "");
    cache = DiskLruCache.open(cacheDir, appVersion, Integer.MAX_VALUE);
    assertGarbageFilesAllDeleted();
  }

  @Test public void openWithInvalidAppVersionClearsDirectory() throws Exception {
    cache.close();
    generateSomeGarbageFiles();
    createJournalWithHeader(MAGIC, "1", "101", "1", "");
    cache = DiskLruCache.open(cacheDir, appVersion, Integer.MAX_VALUE);
    assertGarbageFilesAllDeleted();
  }

  @Test public void openWithInvalidValueCountClearsDirectory() throws Exception {
    cache.close();
    generateSomeGarbageFiles();
    createJournalWithHeader(MAGIC, "1", "100", "2", "");
    cache = DiskLruCache.open(cacheDir, appVersion, Integer.MAX_VALUE);
    assertGarbageFilesAllDeleted();
  }

  @Test public void openWithInvalidBlankLineClearsDirectory() throws Exception {
    cache.close();
    generateSomeGarbageFiles();
    createJournalWithHeader(MAGIC, "1", "100", "1", "x");
    cache = DiskLruCache.open(cacheDir, appVersion, Integer.MAX_VALUE);
    assertGarbageFilesAllDeleted();
  }

  @Test public void openWithInvalidJournalLineClearsDirectory() throws Exception {
    cache.close();
    generateSomeGarbageFiles();
    createJournal("CLEAN k1 1", "BOGUS");
    cache = DiskLruCache.open(cacheDir, appVersion, Integer.MAX_VALUE);
    assertGarbageFilesAllDeleted();
    assertThat(cache.get("k1")).isNull();
  }

  @Test public void openWithInvalidFileSizeClearsDirectory() throws Exception {
    cache.close();
    generateSomeGarbageFiles();
    createJournal("CLEAN k1 0000x001");
    cache = DiskLruCache.open(cacheDir, appVersion, Integer.MAX_VALUE);
    assertGarbageFilesAllDeleted();
    assertThat(cache.get("k1")).isNull();
  }

  @Test public void openWithTruncatedLineDiscardsThatLine() throws Exception {
    cache.close();
    writeFile(getCleanFile("k1"), "A");
    Writer writer = new FileWriter(journalFile);
    writer.write(MAGIC + "\n" + VERSION_1 + "\n100\n1\n\nCLEAN k1 1"); // no trailing newline
    writer.close();
    cache = DiskLruCache.open(cacheDir, appVersion, Integer.MAX_VALUE);
    assertThat(cache.get("k1")).isNull();

    // The journal is not corrupt when editing after a truncated line.
    set("k1", "C");
    cache.close();
    cache = DiskLruCache.open(cacheDir, appVersion, Integer.MAX_VALUE);
    assertValue("k1", "C");
  }

  @Test public void openWithTooManyFileSizesClearsDirectory() throws Exception {
    cache.close();
    generateSomeGarbageFiles();
    createJournal("CLEAN k1 1 1");
    cache = DiskLruCache.open(cacheDir, appVersion, Integer.MAX_VALUE);
    assertGarbageFilesAllDeleted();
    assertThat(cache.get("k1")).isNull();
  }

  @Test public void nullKeyThrows() throws Exception {
    try {
      cache.edit(null);
      Assert.fail();
    } catch (NullPointerException expected) {
    }
  }

  @Test public void createNewEntryWithTooFewValuesFails() throws Exception {
    DiskLruCache.Editor creator = cache.edit("k1");
    try {
      creator.commit();
      Assert.fail();
    } catch (IllegalStateException expected) {
    }

    assertThat(getCleanFile("k1").exists()).isFalse();
    assertThat(getDirtyFile("k1").exists()).isFalse();
    assertThat(cache.get("k1")).isNull();

    DiskLruCache.Editor creator2 = cache.edit("k1");
    creator2.set("B");
    creator2.commit();
  }

  @Test public void revertWithTooFewValues() throws Exception {
    DiskLruCache.Editor creator = cache.edit("k1");
    creator.abort();
    assertThat(getCleanFile("k1").exists()).isFalse();
    assertThat(getDirtyFile("k1").exists()).isFalse();
    assertThat(cache.get("k1")).isNull();
  }

  @Test public void updateExistingEntryWithTooFewValuesReusesPreviousValues() throws Exception {
    DiskLruCache.Editor creator = cache.edit("k1");
    creator.set("A");
    creator.commit();

    DiskLruCache.Editor updater = cache.edit("k1");
    updater.commit();

    DiskLruCache.Value value = cache.get("k1");
    assertThat(value.getString()).isEqualTo("A");
    assertThat(value.getLength()).isEqualTo(1);
  }

  @Test public void growMaxSize() throws Exception {
    cache.close();
    cache = DiskLruCache.open(cacheDir, appVersion, 10);
    set("a", "aaaa"); // size 4
    set("b", "bbbbbb"); // size 6
    cache.setMaxSize(20);
    set("c", "cc"); // size 12
    assertThat(cache.size()).isEqualTo(12);
  }

  @Test public void shrinkMaxSizeEvicts() throws Exception {
    cache.close();
    cache = DiskLruCache.open(cacheDir, appVersion, 20);
    set("a", "aaaa"); // size 4
    set("b", "bbbbbb"); // size 6
    set("c", "cc"); // size 12
    cache.setMaxSize(10);
    cache.executorService.shutdown();
    cache.executorService.awaitTermination(500, TimeUnit.MILLISECONDS);
    assertThat(cache.size()).isEqualTo(8 /* 12 - 4 */);
  }

  @Test public void evictOnInsert() throws Exception {
    cache.close();
    cache = DiskLruCache.open(cacheDir, appVersion, 10);

    set("a", "aaaa"); // size 4
    set("b", "bbbbbb"); // size 6
    assertThat(cache.size()).isEqualTo(10);

    // Cause the size to grow to 12 should evict 'A'.
    set("c", "cc");
    cache.flush();
    assertThat(cache.size()).isEqualTo(8);
    assertAbsent("a");
    assertValue("b", "bbbbbb");
    assertValue("c", "cc");

    // Causing the size to grow to 10 should evict nothing.
    set("d", "dd");
    cache.flush();
    assertThat(cache.size()).isEqualTo(10);
    assertAbsent("a");
    assertValue("b", "bbbbbb");
    assertValue("c", "cc");
    assertValue("d", "dd");

    // Causing the size to grow to 18 should evict 'B' and 'C'.
    set("e", "eeeeeeee");
    cache.flush();
    assertThat(cache.size()).isEqualTo(10);
    assertAbsent("a");
    assertAbsent("b");
    assertAbsent("c");
    assertValue("d", "dd");
    assertValue("e", "eeeeeeee");
  }

  @Test public void evictOnUpdate() throws Exception {
    cache.close();
    cache = DiskLruCache.open(cacheDir, appVersion, 10);

    set("a", "aaa"); // size 3
    set("b", "bbb"); // size 3
    set("c", "ccc"); // size 3
    assertThat(cache.size()).isEqualTo(9);

    // Causing the size to grow to 11 should evict 'A'.
    set("b", "bbbbb");
    cache.flush();
    assertThat(cache.size()).isEqualTo(8);
    assertAbsent("a");
    assertValue("b", "bbbbb");
    assertValue("c", "ccc");
  }

  @Test public void evictionHonorsLruFromCurrentSession() throws Exception {
    cache.close();
    cache = DiskLruCache.open(cacheDir, appVersion, 10);
    set("a", "aa");
    set("b", "bb");
    set("c", "cc");
    set("d", "dd");
    set("e", "ee");
    cache.get("b"); // 'B' is now least recently used.

    // Causing the size to grow to 12 should evict 'A'.
    set("f", "ff");
    // Causing the size to grow to 12 should evict 'C'.
    set("g", "gg");
    cache.flush();
    assertThat(cache.size()).isEqualTo(10);
    assertAbsent("a");
    assertValue("b", "bb");
    assertAbsent("c");
    assertValue("d", "dd");
    assertValue("e", "ee");
    assertValue("f", "ff");
  }

  @Test public void evictionHonorsLruFromPreviousSession() throws Exception {
    set("a", "aa");
    set("b", "bb");
    set("c", "cc");
    set("d", "dd");
    set("e", "ee");
    set("f", "ff");
    cache.get("b"); // 'B' is now least recently used.
    assertThat(cache.size()).isEqualTo(12);
    cache.close();
    cache = DiskLruCache.open(cacheDir, appVersion, 10);

    set("g", "gg");
    cache.flush();
    assertThat(cache.size()).isEqualTo(10);
    assertAbsent("a");
    assertValue("b", "bb");
    assertAbsent("c");
    assertValue("d", "dd");
    assertValue("e", "ee");
    assertValue("f", "ff");
    assertValue("g", "gg");
  }

  @Test public void cacheSingleEntryOfSizeGreaterThanMaxSize() throws Exception {
    cache.close();
    cache = DiskLruCache.open(cacheDir, appVersion, 10);
    set("a", "aaaaaaaaaaa"); // size=11
    cache.flush();
    assertAbsent("a");
  }

  @Test public void cacheSingleValueOfSizeGreaterThanMaxSize() throws Exception {
    cache.close();
    cache = DiskLruCache.open(cacheDir, appVersion, 10);
    set("a", "aaaaaaaaaaaa"); // size=12
    cache.flush();
    assertAbsent("a");
  }

  @Test public void constructorDoesNotAllowZeroCacheSize() throws Exception {
    try {
      DiskLruCache.open(cacheDir, appVersion, 0);
      Assert.fail();
    } catch (IllegalArgumentException expected) {
    }
  }

  @Test public void removeAbsentElement() throws Exception {
    cache.remove("a");
  }

  @Test public void readingTheSameFileMultipleTimes() throws Exception {
    set("a", "ab");
    DiskLruCache.Value value = cache.get("a");
    assertThat(value.getFile()).isEqualTo(value.getFile());
  }

  @Test public void rebuildJournalOnRepeatedReads() throws Exception {
    set("a", "a");
    set("b", "b");
    long lastJournalLength = 0;
    while (true) {
      long journalLength = journalFile.length();
      assertValue("a", "a");
      assertValue("b", "b");
      if (journalLength < lastJournalLength) {
        System.out
            .printf("Journal compacted from %s bytes to %s bytes\n", lastJournalLength,
                journalLength);
        break; // Test passed!
      }
      lastJournalLength = journalLength;
    }
  }

  @Test public void rebuildJournalOnRepeatedEdits() throws Exception {
    long lastJournalLength = 0;
    while (true) {
      long journalLength = journalFile.length();
      set("a", "a");
      set("b", "b");
      if (journalLength < lastJournalLength) {
        System.out
            .printf("Journal compacted from %s bytes to %s bytes\n", lastJournalLength,
                journalLength);
        break;
      }
      lastJournalLength = journalLength;
    }

    // Sanity check that a rebuilt journal behaves normally.
    assertValue("a", "a");
    assertValue("b", "b");
  }

  /** @see <a href="https://github.com/JakeWharton/DiskLruCache/issues/28">Issue #28</a> */
  @Test public void rebuildJournalOnRepeatedReadsWithOpenAndClose() throws Exception {
    set("a", "a");
    set("b", "b");
    long lastJournalLength = 0;
    while (true) {
      long journalLength = journalFile.length();
      assertValue("a", "a");
      assertValue("b", "b");
      cache.close();
      cache = DiskLruCache.open(cacheDir, appVersion, Integer.MAX_VALUE);
      if (journalLength < lastJournalLength) {
        System.out
            .printf("Journal compacted from %s bytes to %s bytes\n", lastJournalLength,
                journalLength);
        break; // Test passed!
      }
      lastJournalLength = journalLength;
    }
  }

  /** @see <a href="https://github.com/JakeWharton/DiskLruCache/issues/28">Issue #28</a> */
  @Test public void rebuildJournalOnRepeatedEditsWithOpenAndClose() throws Exception {
    long lastJournalLength = 0;
    while (true) {
      long journalLength = journalFile.length();
      set("a", "a");
      set("b", "b");
      cache.close();
      cache = DiskLruCache.open(cacheDir, appVersion, Integer.MAX_VALUE);
      if (journalLength < lastJournalLength) {
        System.out
            .printf("Journal compacted from %s bytes to %s bytes\n", lastJournalLength,
                journalLength);
        break;
      }
      lastJournalLength = journalLength;
    }
  }

  @Test public void restoreBackupFile() throws Exception {
    DiskLruCache.Editor creator = cache.edit("k1");
    creator.set("ABC");
    creator.commit();
    cache.close();

    assertThat(journalFile.renameTo(journalBkpFile)).isTrue();
    assertThat(journalFile.exists()).isFalse();

    cache = DiskLruCache.open(cacheDir, appVersion, Integer.MAX_VALUE);

    DiskLruCache.Value value = cache.get("k1");
    assertThat(value.getString()).isEqualTo("ABC");
    assertThat(value.getLength()).isEqualTo(3);

    assertThat(journalBkpFile.exists()).isFalse();
    assertThat(journalFile.exists()).isTrue();
  }

  @Test public void journalFileIsPreferredOverBackupFile() throws Exception {
    DiskLruCache.Editor creator = cache.edit("k1");
    creator.set("ABC");
    creator.commit();
    cache.flush();

    Files.copy(journalFile.toPath(), journalBkpFile.toPath());

    creator = cache.edit("k2");
    creator.set("F");
    creator.commit();
    cache.close();

    assertThat(journalFile.exists()).isTrue();
    assertThat(journalBkpFile.exists()).isTrue();

    cache = DiskLruCache.open(cacheDir, appVersion, Integer.MAX_VALUE);

    DiskLruCache.Value valueA = cache.get("k1");
    assertThat(valueA.getString()).isEqualTo("ABC");
    assertThat(valueA.getLength()).isEqualTo(3);

    DiskLruCache.Value valueB = cache.get("k2");
    assertThat(valueB.getString()).isEqualTo("F");
    assertThat(valueB.getLength()).isEqualTo(1);

    assertThat(journalBkpFile.exists()).isFalse();
    assertThat(journalFile.exists()).isTrue();
  }

  @Test public void openCreatesDirectoryIfNecessary() throws Exception {
    cache.close();
    File dir = tempDir.newFolder("testOpenCreatesDirectoryIfNecessary");
    cache = DiskLruCache.open(dir, appVersion, Integer.MAX_VALUE);
    set("a", "a");
    assertThat(new File(dir, "a.0").exists()).isTrue();
    assertThat(new File(dir, "journal").exists()).isTrue();
  }

  @Test public void fileDeletedExternally() throws Exception {
    set("a", "a");
    getCleanFile("a").delete();
    assertThat(cache.get("a")).isNull();
  }

  @Test public void editSameVersion() throws Exception {
    set("a", "a");
    DiskLruCache.Value value = cache.get("a");
    DiskLruCache.Editor editor = value.edit();
    assertThat(editor.getString()).isEqualTo("a");
    editor.set("a2");
    editor.commit();
    assertValue("a", "a2");
  }

  @Test public void editSnapshotAfterChangeAborted() throws Exception {
    set("a", "a");
    DiskLruCache.Value value = cache.get("a");
    DiskLruCache.Editor toAbort = value.edit();
    toAbort.set("b");
    toAbort.abort();
    DiskLruCache.Editor editor = value.edit();
    editor.set("a2");
    editor.commit();
    assertValue("a", "a2");
  }

  @Test public void editSnapshotAfterChangeCommitted() throws Exception {
    set("a", "a");
    DiskLruCache.Value value = cache.get("a");
    DiskLruCache.Editor toAbort = value.edit();
    toAbort.set("b");
    toAbort.commit();
    assertThat(value.edit()).isNull();
  }

  @Test public void editSinceEvicted() throws Exception {
    cache.close();
    cache = DiskLruCache.open(cacheDir, appVersion, 10);
    set("a", "aaaaa"); // size 5
    DiskLruCache.Value value = cache.get("a");
    set("b", "bbbbb"); // size 5
    set("c", "ccccc"); // size 5; will evict 'A'
    cache.flush();
    assertThat(value.edit()).isNull();
  }

  @Test public void editSinceEvictedAndRecreated() throws Exception {
    cache.close();
    cache = DiskLruCache.open(cacheDir, appVersion, 10);
    set("a", "aaaaa"); // size 5
    DiskLruCache.Value value = cache.get("a");
    set("b", "bbbbb"); // size 5
    set("c", "ccccc"); // size 5; will evict 'A'
    set("a", "aaaaa"); // size 5; will evict 'B'
    cache.flush();
    assertThat(value.edit()).isNull();
  }

  /** @see <a href="https://github.com/JakeWharton/DiskLruCache/issues/2">Issue #2</a> */
  @Test public void aggressiveClearingHandlesWrite() throws Exception {
    deleteDirectory(cacheDir);
    set("a", "a");
    assertValue("a", "a");
  }

  /** @see <a href="https://github.com/JakeWharton/DiskLruCache/issues/2">Issue #2</a> */
  @Test public void aggressiveClearingHandlesEdit() throws Exception {
    set("a", "a");
    DiskLruCache.Editor a = cache.get("a").edit();
    deleteDirectory(cacheDir);
    a.set("a2");
    a.commit();
  }

  @Test public void removeHandlesMissingFile() throws Exception {
    set("a", "a");
    getCleanFile("a").delete();
    cache.remove("a");
  }

  /** @see <a href="https://github.com/JakeWharton/DiskLruCache/issues/2">Issue #2</a> */
  @Test public void aggressiveClearingHandlesPartialEdit() throws Exception {
    set("a", "a");
    set("b", "b");
    DiskLruCache.Editor a = cache.get("a").edit();
    a.set("a1");
    deleteDirectory(cacheDir);
    a.commit();
    assertThat(cache.get("a")).isNull();
  }

  /** @see <a href="https://github.com/JakeWharton/DiskLruCache/issues/2">Issue #2</a> */
  @Test public void aggressiveClearingHandlesRead() throws Exception {
    deleteDirectory(cacheDir);
    assertThat(cache.get("a")).isNull();
  }

  @Test(timeout = 5000)
  public void trimToSizeSkipsActivelyEditedOldestEntryAndEvictsNextEntries() throws Exception {
    cache.close();
    cache = DiskLruCache.open(cacheDir, appVersion, 10);

    set("a", "aaaa"); // size 4
    DiskLruCache.Editor aEdit = cache.edit("a");
    assertThat(aEdit).isNotNull();

    set("b", "bbbb"); // size 8
    set("c", "cccc"); // size 12 > maxSize 10; lruEntries order: a (editing), b, c

    cache.flush();
    assertThat(cache.size()).isEqualTo(8);
    assertAbsent("b");
    assertValue("a", "aaaa");
    assertValue("c", "cccc");

    aEdit.set("aaaaaa"); // new size 10
    aEdit.commit();
    cache.flush();
    assertThat(cache.size()).isEqualTo(10);
    assertValue("a", "aaaaaa");
    assertValue("c", "cccc");
  }

  @Test(timeout = 5000)
  public void trimToSizeTerminatesWhenAllEntriesAreActivelyEdited() throws Exception {
    cache.close();
    cache = DiskLruCache.open(cacheDir, appVersion, 10);

    set("a", "aaaaa"); // size 5
    set("b", "bbbbb"); // size 10
    DiskLruCache.Editor aEdit = cache.edit("a");
    DiskLruCache.Editor bEdit = cache.edit("b");
    assertThat(aEdit).isNotNull();
    assertThat(bEdit).isNotNull();

    cache.setMaxSize(4);
    cache.flush();
    assertThat(cache.size()).isEqualTo(10);

    aEdit.commit();
    bEdit.abort();
    cache.executorService.shutdown();
    assertThat(cache.executorService.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
    assertThat(cache.size()).isEqualTo(0);
    assertAbsent("a");
    assertAbsent("b");
  }

  @Test(timeout = 5000)
  public void concurrentEditAndTrimDoesNotDeadlockMonitor() throws Exception {
    cache.close();
    cache = DiskLruCache.open(cacheDir, appVersion, 8);

    set("a", "aaaa"); // size 4
    final CountDownLatch editStarted = new CountDownLatch(1);
    final CountDownLatch allowFinish = new CountDownLatch(1);
    ExecutorService worker = Executors.newSingleThreadExecutor();
    try {
      final DiskLruCache.Editor aEdit = cache.edit("a");
      assertThat(aEdit).isNotNull();
      Future<Void> editFuture = worker.submit(new Callable<Void>() {
        @Override
        public Void call() throws Exception {
          editStarted.countDown();
          assertThat(allowFinish.await(5, TimeUnit.SECONDS)).isTrue();
          aEdit.set("aaaaaa");
          aEdit.commit();
          return null;
        }
      });

      assertThat(editStarted.await(5, TimeUnit.SECONDS)).isTrue();
      set("b", "bbbb"); // size 8
      set("c", "cccc"); // size 12 > maxSize 8 -> background cleanup + flush skip "a" and evict "b"
      cache.flush();

      assertThat(cache.size()).isEqualTo(8);
      assertAbsent("b");
      assertValue("c", "cccc");

      allowFinish.countDown();
      editFuture.get(5, TimeUnit.SECONDS);
      cache.flush();
      assertThat(cache.size()).isLessThan(9L);
    } finally {
      worker.shutdownNow();
    }
  }

  @Test public void setMaxSizeRejectsZeroAndNegative() throws Exception {
    try {
      cache.setMaxSize(0);
      Assert.fail();
    } catch (IllegalArgumentException expected) {
    }
    try {
      cache.setMaxSize(-1);
      Assert.fail();
    } catch (IllegalArgumentException expected) {
    }
    assertThat(cache.getMaxSize()).isEqualTo(Integer.MAX_VALUE);
    cache.flush();
  }

  @Test public void abortUnlessCommittedDoesNotThrowAfterCommitJournalIoFailure() throws Exception {
    DiskLruCache.Editor editor = cache.edit("k1");
    editor.set("ABC");

    final AtomicBoolean failOnFlush = new AtomicBoolean(true);
    Field writerField = DiskLruCache.class.getDeclaredField("journalWriter");
    writerField.setAccessible(true);
    Writer realWriter = (Writer) writerField.get(cache);
    Writer failingWriter = new FilterWriter(realWriter) {
      @Override
      public void flush() throws IOException {
        if (failOnFlush.compareAndSet(true, false)) {
          throw new IOException("simulated disk full on flush");
        }
        super.flush();
      }
    };
    writerField.set(cache, failingWriter);

    try {
      try {
        editor.commit();
        Assert.fail();
      } finally {
        editor.abortUnlessCommitted();
      }
    } catch (IOException expected) {
      assertThat(expected).hasMessageThat().isEqualTo("simulated disk full on flush");
    }

    // Subsequent cleanup call remains a safe no-op.
    editor.abortUnlessCommitted();
  }

  @Test public void abortUnlessCommittedPreservesMissingValueExceptionOnNewEntry()
      throws Exception {
    DiskLruCache.Editor editor = cache.edit("k1");
    try {
      try {
        editor.commit();
        Assert.fail();
      } finally {
        editor.abortUnlessCommitted();
      }
    } catch (IllegalStateException expected) {
      assertThat(expected).hasMessageThat().isEqualTo("Newly created entry didn't create value");
    }
    assertThat(cache.get("k1")).isNull();
  }

  @Test public void abortUnlessCommittedIsNoOpAfterAbortAndAfterClose() throws Exception {
    DiskLruCache.Editor aborted = cache.edit("k1");
    try {
      aborted.set("ABC");
      aborted.abort();
    } finally {
      aborted.abortUnlessCommitted();
    }
    assertThat(cache.get("k1")).isNull();

    DiskLruCache.Editor openEditor = cache.edit("k2");
    openEditor.set("DEF");
    cache.close();
    openEditor.abortUnlessCommitted();
  }

  @Test public void commitThrowsIoExceptionWhenRenameFailsForNewEntry() throws Exception {
    DiskLruCache.Editor editor = cache.edit("k1");
    editor.set("ABC");

    File cleanTarget = getCleanFile("k1");
    assertThat(cleanTarget.mkdir()).isTrue();
    writeFile(new File(cleanTarget, "blocker"), "x");

    try {
      try {
        editor.commit();
        Assert.fail();
      } finally {
        editor.abortUnlessCommitted();
      }
    } catch (IOException expected) {
    } finally {
      deleteDirectory(cleanTarget);
    }

    assertThat(getDirtyFile("k1").exists()).isFalse();
    assertThat(cache.size()).isEqualTo(0);
    assertThat(cache.get("k1")).isNull();
    cache.close();
    assertJournalEquals("DIRTY k1", "REMOVE k1");
  }

  @Test public void commitThrowsIoExceptionWhenRenameFailsForExistingEntry() throws Exception {
    set("k1", "OLD");
    assertThat(cache.size()).isEqualTo(3);

    DiskLruCache.Editor editor = cache.edit("k1");
    editor.set("NEWVALUE");

    File cleanTarget = getCleanFile("k1");
    assertThat(cleanTarget.delete()).isTrue();
    assertThat(cleanTarget.mkdir()).isTrue();
    writeFile(new File(cleanTarget, "blocker"), "x");

    try {
      try {
        editor.commit();
        Assert.fail();
      } finally {
        editor.abortUnlessCommitted();
      }
    } catch (IOException expected) {
    } finally {
      deleteDirectory(cleanTarget);
    }

    assertThat(getDirtyFile("k1").exists()).isFalse();
    assertThat(cache.size()).isEqualTo(3);
    assertThat(cache.get("k1")).isNull();
  }

  @Test public void rebuildJournalFailureMarksCacheClosedAndClosesWriter() throws Exception {
    set("k1", "ABC");

    File journalTmp = new File(cacheDir, DiskLruCache.JOURNAL_FILE_TEMP);
    assertThat(journalTmp.mkdir()).isTrue();
    writeFile(new File(journalTmp, "blocker"), "x");

    Method rebuildMethod = DiskLruCache.class.getDeclaredMethod("rebuildJournal");
    rebuildMethod.setAccessible(true);
    try {
      try {
        rebuildMethod.invoke(cache);
        Assert.fail();
      } catch (InvocationTargetException e) {
        assertThat(e.getCause()).isInstanceOf(IOException.class);
      }

      assertThat(cache.isClosed()).isTrue();
      try {
        cache.get("k1");
        Assert.fail();
      } catch (IllegalStateException expected) {
        assertThat(expected).hasMessageThat().isEqualTo("cache is closed");
      }
      cache.close();
    } finally {
      deleteDirectory(journalTmp);
    }
  }

  @Test public void openRecoversWhenProcessJournalFailsAfterOpeningWriter() throws Exception {
    cache.close();
    writeFile(getCleanFile("big"), "abc");
    createJournal("CLEAN big 3", "DIRTY k1");

    File journalTmp = new File(cacheDir, DiskLruCache.JOURNAL_FILE_TEMP);
    assertThat(journalTmp.mkdir()).isTrue();
    writeFile(new File(journalTmp, "blocker"), "x");

    cache = DiskLruCache.open(cacheDir, appVersion, 2);
    assertThat(cache.isClosed()).isFalse();
    assertThat(cache.size()).isEqualTo(0);
    assertThat(journalTmp.exists()).isFalse();
    assertThat(getCleanFile("big").exists()).isFalse();

    set("fresh", "ok");
    assertValue("fresh", "ok");
  }

  @Test public void closeShutsDownExecutorService() throws Exception {
    cache.setMaxSize(100);
    cache.close();
    assertThat(cache.executorService.isShutdown()).isTrue();
    assertThat(cache.executorService.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
  }

  @Test public void deleteShutsDownExecutorService() throws Exception {
    cache.setMaxSize(100);
    cache.delete();
    assertThat(cache.executorService.isShutdown()).isTrue();
    assertThat(cache.executorService.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
  }

  @Test public void editDirtyFlushFailureDoesNotWedgeNewOrExistingEntry() throws Exception {
    // Case 1: Fresh key failing DIRTY flush must not insert a dangling entry or block retry/remove.
    installFailingJournalWriter(/* failWrite= */ false, /* failFlush= */ true, false);
    try {
      cache.edit("fresh");
      Assert.fail();
    } catch (IOException expected) {
    }
    assertThat(cache.remove("fresh")).isFalse();
    assertThat(cache.get("fresh")).isNull();

    DiskLruCache.Editor freshEditor = cache.edit("fresh");
    assertThat(freshEditor).isNotNull();
    freshEditor.set("fresh-ok");
    freshEditor.commit();
    assertValue("fresh", "fresh-ok");

    // Case 2: Existing committed key failing DIRTY flush stays readable and editable.
    set("existing", "v1");
    DiskLruCache.Value snapshot = cache.get("existing");
    assertThat(snapshot).isNotNull();
    installFailingJournalWriter(/* failWrite= */ false, /* failFlush= */ true, false);
    try {
      cache.edit("existing");
      Assert.fail();
    } catch (IOException expected) {
    }
    assertValue("existing", "v1");
    DiskLruCache.Editor existingEditor = snapshot.edit();
    assertThat(existingEditor).isNotNull();
    existingEditor.set("v2");
    existingEditor.commit();
    assertValue("existing", "v2");

    // Case 3: Existing entry remains removable after failed DIRTY flush.
    set("removable", "bye");
    installFailingJournalWriter(/* failWrite= */ false, /* failFlush= */ true, false);
    try {
      cache.edit("removable");
      Assert.fail();
    } catch (IOException expected) {
    }
    assertThat(cache.remove("removable")).isTrue();
    assertAbsent("removable");
  }

  @Test public void editDirtyWriteFailureDoesNotWedgeNewOrExistingEntry() throws Exception {
    installFailingJournalWriter(/* failWrite= */ true, /* failFlush= */ false, false);
    try {
      cache.edit("fresh");
      Assert.fail();
    } catch (IOException expected) {
    }
    assertThat(cache.remove("fresh")).isFalse();
    DiskLruCache.Editor freshEditor = cache.edit("fresh");
    assertThat(freshEditor).isNotNull();
    freshEditor.set("fresh-ok");
    freshEditor.commit();
    assertValue("fresh", "fresh-ok");

    set("existing", "v1");
    installFailingJournalWriter(/* failWrite= */ true, /* failFlush= */ false, false);
    try {
      cache.edit("existing");
      Assert.fail();
    } catch (IOException expected) {
    }
    assertValue("existing", "v1");
    DiskLruCache.Editor existingEditor = cache.edit("existing");
    assertThat(existingEditor).isNotNull();
    existingEditor.set("v2");
    existingEditor.commit();
    assertValue("existing", "v2");
  }

  @Test public void editDirtyFailureAfterBufferedReadDoesNotLeakDirtyLineOnReopen()
      throws Exception {
    set("preserved", "keep-me");
    assertValue("preserved", "keep-me");

    // Flush failure after a buffered READ must not flush a stray DIRTY line on later write/close.
    installFailingJournalWriter(/* failWrite= */ false, /* failFlush= */ true, false);
    try {
      cache.edit("preserved");
      Assert.fail();
    } catch (IOException expected) {
    }
    set("other", "ok");
    cache.close();

    cache = DiskLruCache.open(cacheDir, appVersion, Integer.MAX_VALUE);
    assertValue("preserved", "keep-me");
    assertValue("other", "ok");

    // Partial DIRTY write after a buffered READ must also roll back cleanly.
    set("preserved2", "keep-me-2");
    assertValue("preserved2", "keep-me-2");
    installFailingJournalWriter(/* failWrite= */ true, /* failFlush= */ false, true);
    try {
      cache.edit("preserved2");
      Assert.fail();
    } catch (IOException expected) {
    }
    cache.close();

    cache = DiskLruCache.open(cacheDir, appVersion, Integer.MAX_VALUE);
    assertValue("preserved2", "keep-me-2");
    assertValue("preserved", "keep-me");
    assertValue("other", "ok");

    // Buffered READs crossing the 8KB auto-flush boundary before DIRTY flush fails still recover.
    for (int i = 0; i < 600; i++) {
      assertValue("preserved", "keep-me");
    }
    installFailingJournalWriter(/* failWrite= */ false, /* failFlush= */ true, false);
    try {
      cache.edit("preserved");
      Assert.fail();
    } catch (IOException expected) {
    }
    cache.close();

    cache = DiskLruCache.open(cacheDir, appVersion, Integer.MAX_VALUE);
    assertValue("preserved", "keep-me");
  }

  private void installFailingJournalWriter(
      boolean failWrite, boolean failFlush, final boolean partialWrite) throws Exception {
    Field writerField = DiskLruCache.class.getDeclaredField("journalWriter");
    writerField.setAccessible(true);
    Writer realWriter = (Writer) writerField.get(cache);
    final AtomicBoolean failNextWrite = new AtomicBoolean(failWrite);
    final AtomicBoolean failNextFlush = new AtomicBoolean(failFlush);
    Writer failingWriter = new FilterWriter(realWriter) {
      @Override
      public void write(int c) throws IOException {
        if (failNextWrite.compareAndSet(true, false)) {
          throw new IOException("simulated disk full on write");
        }
        super.write(c);
      }

      @Override
      public void write(char[] cbuf, int off, int len) throws IOException {
        if (failNextWrite.compareAndSet(true, false)) {
          if (partialWrite && len > 3) {
            super.write(cbuf, off, 3);
          }
          throw new IOException("simulated disk full on write");
        }
        super.write(cbuf, off, len);
      }

      @Override
      public void write(String str, int off, int len) throws IOException {
        if (failNextWrite.compareAndSet(true, false)) {
          if (partialWrite && len > 3) {
            super.write(str, off, 3);
          }
          throw new IOException("simulated disk full on write");
        }
        super.write(str, off, len);
      }

      @Override
      public void flush() throws IOException {
        if (failNextFlush.compareAndSet(true, false)) {
          throw new IOException("simulated disk full on flush");
        }
        super.flush();
      }
    };
    writerField.set(cache, failingWriter);
  }

  private void assertJournalEquals(String... expectedBodyLines) throws Exception {
    List<String> expectedLines = new ArrayList<String>();
    expectedLines.add(MAGIC);
    expectedLines.add(VERSION_1);
    expectedLines.add("100");
    expectedLines.add("1");
    expectedLines.add("");
    expectedLines.addAll(Arrays.asList(expectedBodyLines));
    assertThat(readJournalLines()).isEqualTo(expectedLines);
  }

  private void createJournal(String... bodyLines) throws Exception {
    createJournalWithHeader(MAGIC, VERSION_1, "100", "1", "", bodyLines);
  }

  private void createJournalWithHeader(String magic, String version, String appVersion,
      String valueCount, String blank, String... bodyLines) throws Exception {
    Writer writer = new FileWriter(journalFile);
    writer.write(magic + "\n");
    writer.write(version + "\n");
    writer.write(appVersion + "\n");
    writer.write(valueCount + "\n");
    writer.write(blank + "\n");
    for (String line : bodyLines) {
      writer.write(line);
      writer.write('\n');
    }
    writer.close();
  }

  private List<String> readJournalLines() throws Exception {
    List<String> result = new ArrayList<String>();
    BufferedReader reader = new BufferedReader(new FileReader(journalFile));
    String line;
    while ((line = reader.readLine()) != null) {
      result.add(line);
    }
    reader.close();
    return result;
  }

  private File getCleanFile(String key) {
    return new File(cacheDir, key + ".0");
  }

  private File getDirtyFile(String key) {
    return new File(cacheDir, key + ".0.tmp");
  }

  private static String readFile(File file) throws Exception {
    Reader reader = new FileReader(file);
    StringWriter writer = new StringWriter();
    char[] buffer = new char[1024];
    int count;
    while ((count = reader.read(buffer)) != -1) {
      writer.write(buffer, 0, count);
    }
    reader.close();
    return writer.toString();
  }

  public static void writeFile(File file, String content) throws Exception {
    FileWriter writer = new FileWriter(file);
    writer.write(content);
    writer.close();
  }

  private static void assertInoperable(DiskLruCache.Editor editor) throws Exception {
    try {
      editor.getString();
      Assert.fail();
    } catch (IllegalStateException expected) {
    }
    try {
      editor.set("A");
      Assert.fail();
    } catch (IllegalStateException expected) {
    }
    try {
      editor.getFile();
      Assert.fail();
    } catch (IllegalStateException expected) {
    }
    try {
      editor.commit();
      Assert.fail();
    } catch (IllegalStateException expected) {
    }
    try {
      editor.abort();
      Assert.fail();
    } catch (IllegalStateException expected) {
    }
  }

  private void generateSomeGarbageFiles() throws Exception {
    File dir1 = new File(cacheDir, "dir1");
    File dir2 = new File(dir1, "dir2");
    writeFile(getCleanFile("g1"), "A");
    writeFile(getCleanFile("g2"), "C");
    writeFile(new File(cacheDir, "otherFile0"), "E");
    dir1.mkdir();
    dir2.mkdir();
    writeFile(new File(dir2, "otherFile1"), "F");
  }

  private void assertGarbageFilesAllDeleted() throws Exception {
    FileSubject.assertThat(getCleanFile("g1")).doesNotExist();
    FileSubject.assertThat(getCleanFile("g2")).doesNotExist();
    FileSubject.assertThat(new File(cacheDir, "otherFile0")).doesNotExist();
    FileSubject.assertThat(new File(cacheDir, "dir1")).doesNotExist();
  }

  private void set(String key, String value) throws Exception {
    DiskLruCache.Editor editor = cache.edit(key);
    editor.set(value);
    editor.commit();
  }

  private void assertAbsent(String key) throws Exception {
    DiskLruCache.Value value = cache.get(key);
    if (value != null) {
      Assert.fail();
    }
    FileSubject.assertThat(getCleanFile(key)).doesNotExist();
    FileSubject.assertThat(getDirtyFile(key)).doesNotExist();
  }

  private void assertValue(String key, String expectedValue) throws Exception {
    DiskLruCache.Value value = cache.get(key);
    assertThat(value.getString()).isEqualTo(expectedValue);
    assertThat(value.getLength()).isEqualTo(expectedValue.length());
    FileSubject.assertThat(getCleanFile(key)).exists();
  }

  private static void deleteDirectory(File file) {
    if (file.isDirectory()) {
      File[] children = file.listFiles();
      if (children != null && children.length > 0) {
        for (File child : children) {
          deleteDirectory(child);
        }
      }
    }
    assertThat(!file.exists() || file.delete()).isTrue();
  }

  // TODO(b/134664588): Remove after go/truth-subject-lsc
  @SuppressWarnings({"rawtypes", "unchecked"})
  static final class FileSubject extends ComparableSubject {
    private static final Subject.Factory<FileSubject, File> FACTORY =
        new Subject.Factory<FileSubject, File>() {
          @Override
          public FileSubject createSubject(FailureMetadata metadata, File actual) {
            return new FileSubject(metadata, actual);
          }
        };
    private final File actual;

    static FileSubject assertThat(File file) {
      return Truth.assertAbout(FACTORY).that(file);
    }

    protected FileSubject(FailureMetadata metadata, File actual) {
      super(metadata, actual);
      this.actual = actual;
    }

    public void doesNotExist() {
      if (actual.exists()) {
        failWithActual(simpleFact("expected to not exist"));
      }
    }

    public void exists() {
      if (!actual.exists()) {
        failWithActual(simpleFact("expected to exist"));
      }
    }
  }
}
