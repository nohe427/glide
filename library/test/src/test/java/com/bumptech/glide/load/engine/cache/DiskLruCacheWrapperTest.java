package com.bumptech.glide.load.engine.cache;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.junit.Assume.assumeTrue;
import static org.mockito.Mockito.mock;

import androidx.annotation.NonNull;
import com.bumptech.glide.disklrucache.DiskLruCache;
import com.bumptech.glide.load.Key;
import com.bumptech.glide.signature.ObjectKey;
import com.bumptech.glide.tests.Util;
import java.io.File;
import java.io.FilterWriter;
import java.io.IOException;
import java.io.Writer;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

@RunWith(JUnit4.class)
public class DiskLruCacheWrapperTest {
  @Rule public final TemporaryFolder temporaryFolder = new TemporaryFolder();
  private DiskCache cache;
  private byte[] data;
  private ObjectKey key;
  private File dir;

  @Before
  public void setUp() throws IOException {
    dir = temporaryFolder.newFolder("cache");
    cache = DiskLruCacheWrapper.create(dir, 10 * 1024 * 1024);
    key = new ObjectKey("test" + Math.random());
    data = new byte[] {1, 2, 3, 4, 5, 6};
  }

  @After
  public void tearDown() {
    try {
      cache.clear();
    } finally {
      deleteRecursive(dir);
    }
  }

  private static void deleteRecursive(File file) {
    if (file.isDirectory()) {
      File[] files = file.listFiles();
      if (files != null) {
        for (File f : files) {
          deleteRecursive(f);
        }
      }
    }
    // GC before delete() to release files on Windows (https://stackoverflow.com/a/4213208/253468)
    System.gc();
    if (!file.delete() && file.exists()) {
      throw new RuntimeException("Failed to delete: " + file);
    }
  }

  @Test
  public void canInsertAndGet() throws IOException {
    cache.put(
        key,
        new DiskCache.Writer() {
          @Override
          public boolean write(@NonNull File file) {
            try {
              Util.writeFile(file, data);
            } catch (IOException e) {
              fail(e.toString());
            }
            return true;
          }
        });

    byte[] received = Util.readFile(cache.get(key), data.length);

    assertArrayEquals(data, received);
  }

  @Test
  public void doesNotCommitIfWriterReturnsFalse() {
    cache.put(
        key,
        new DiskCache.Writer() {
          @Override
          public boolean write(@NonNull File file) {
            return false;
          }
        });

    assertNull(cache.get(key));
  }

  @Test
  public void doesNotCommitIfWriterWritesButReturnsFalse() {
    cache.put(
        key,
        new DiskCache.Writer() {
          @Override
          public boolean write(@NonNull File file) {
            try {
              Util.writeFile(file, data);
            } catch (IOException e) {
              fail(e.toString());
            }
            return false;
          }
        });

    assertNull(cache.get(key));
  }

  @Test
  public void editIsAbortedIfWriterThrows() throws IOException {
    try {
      cache.put(
          key,
          new DiskCache.Writer() {
            @Override
            public boolean write(@NonNull File file) {
              throw new RuntimeException("test");
            }
          });
    } catch (RuntimeException e) {
      // Expected.
    }

    cache.put(
        key,
        new DiskCache.Writer() {
          @Override
          public boolean write(@NonNull File file) {
            try {
              Util.writeFile(file, data);
            } catch (IOException e) {
              fail(e.toString());
            }
            return true;
          }
        });

    byte[] received = Util.readFile(cache.get(key), data.length);

    assertArrayEquals(data, received);
  }

  // Tests #2465.
  @Test
  public void clearDiskCache_afterOpeningDiskCache_andDeleteDirectoryOutsideGlide_doesNotThrow() {
    assumeTrue("A file handle is likely open, so cannot delete dir", !Util.isWindows());
    DiskCache cache = DiskLruCacheWrapper.create(dir, 1024 * 1024);
    cache.get(mock(Key.class));
    deleteRecursive(dir);
    cache.clear();
  }

  // Tests #2465.
  @Test
  public void get_afterDeleteDirectoryOutsideGlideAndClose_doesNotThrow() {
    assumeTrue("A file handle is likely open, so cannot delete dir", !Util.isWindows());
    DiskCache cache = DiskLruCacheWrapper.create(dir, 1024 * 1024);
    cache.get(mock(Key.class));
    deleteRecursive(dir);
    cache.clear();

    cache.get(mock(Key.class));
  }

  @Test
  public void clear_whilePutSuspendedInWriter_doesNotThrowOrCommitStaleEntry() throws Exception {
    ObjectKey existingKey = new ObjectKey("existing-pre-clear");
    ObjectKey inFlightKey = new ObjectKey("in-flight-pre-clear");
    String inFlightSafeKey = new SafeKeyGenerator().getSafeKey(inFlightKey);
    final byte[] existingData = new byte[] {1, 2, 3};
    final byte[] freshData = new byte[] {9, 8, 7};

    putBytes(existingKey, existingData);
    assertArrayEquals(existingData, Util.readFile(cache.get(existingKey), existingData.length));

    final CountDownLatch writerStarted = new CountDownLatch(1);
    final CountDownLatch allowWriterFinish = new CountDownLatch(1);
    final AtomicReference<Throwable> failure = new AtomicReference<>();

    Thread putThread =
        new Thread(
            new Runnable() {
              @Override
              public void run() {
                try {
                  cache.put(
                      inFlightKey,
                      new DiskCache.Writer() {
                        @Override
                        public boolean write(@NonNull File file) {
                          try {
                            Util.writeFile(file, new byte[] {4, 5});
                            writerStarted.countDown();
                            assertTrue(allowWriterFinish.await(5, TimeUnit.SECONDS));
                            Util.writeFile(file, data);
                            return true;
                          } catch (Exception e) {
                            failure.compareAndSet(null, e);
                            return false;
                          }
                        }
                      });
                } catch (Throwable t) {
                  failure.compareAndSet(null, t);
                }
              }
            });
    putThread.start();

    assertTrue(writerStarted.await(5, TimeUnit.SECONDS));
    assertTrue(new File(dir, inFlightSafeKey + ".0.tmp").exists());

    cache.clear();
    assertNull(cache.get(existingKey));
    assertNull(cache.get(inFlightKey));

    allowWriterFinish.countDown();
    putThread.join(5000);
    assertFalse("putThread did not finish", putThread.isAlive());
    assertNull(failure.get());

    assertNull(cache.get(existingKey));
    assertNull(cache.get(inFlightKey));
    assertFalse(new File(dir, inFlightSafeKey + ".0.tmp").exists());
    assertFalse(new File(dir, inFlightSafeKey + ".0").exists());

    putBytes(inFlightKey, freshData);
    assertArrayEquals(freshData, Util.readFile(cache.get(inFlightKey), freshData.length));
  }

  @Test
  public void clear_andReadsInsideWriterCallback_doNotDeadlockOrThrow() throws IOException {
    final ObjectKey existingKey = new ObjectKey("existing");
    final ObjectKey targetKey = new ObjectKey("reentrant-target");
    final byte[] beforeData = new byte[] {1, 2};
    final byte[] afterData = new byte[] {7, 8, 9};
    putBytes(existingKey, beforeData);

    cache.put(
        targetKey,
        new DiskCache.Writer() {
          @Override
          public boolean write(@NonNull File file) {
            assertNotNull(cache.get(existingKey));
            cache.clear();
            try {
              Util.writeFile(file, data);
            } catch (IOException e) {
              fail(e.toString());
            }
            return true;
          }
        });

    assertNull(cache.get(existingKey));
    assertNull(cache.get(targetKey));

    putBytes(targetKey, afterData);
    assertArrayEquals(afterData, Util.readFile(cache.get(targetKey), afterData.length));
  }

  @Test
  public void clear_whenWriterThrowsAfterClear_doesNotThrowIllegalStateExceptionOrLeakTmpFile()
      throws Exception {
    ObjectKey keyAfterClear = new ObjectKey("throwing-writer-key");
    String safeKey = new SafeKeyGenerator().getSafeKey(keyAfterClear);
    final CountDownLatch writerStarted = new CountDownLatch(1);
    final CountDownLatch allowThrow = new CountDownLatch(1);
    final AtomicReference<Throwable> caught = new AtomicReference<>();

    Thread putThread =
        new Thread(
            new Runnable() {
              @Override
              public void run() {
                try {
                  cache.put(
                      keyAfterClear,
                      new DiskCache.Writer() {
                        @Override
                        public boolean write(@NonNull File file) {
                          try {
                            Util.writeFile(file, data);
                            writerStarted.countDown();
                            assertTrue(allowThrow.await(5, TimeUnit.SECONDS));
                          } catch (Exception e) {
                            fail(e.toString());
                          }
                          throw new IllegalArgumentException("simulated writer failure");
                        }
                      });
                } catch (Throwable t) {
                  caught.set(t);
                }
              }
            });
    putThread.start();

    assertTrue(writerStarted.await(5, TimeUnit.SECONDS));
    cache.clear();
    allowThrow.countDown();
    putThread.join(5000);
    assertFalse("putThread did not finish", putThread.isAlive());

    assertNotNull(caught.get());
    assertEquals(IllegalArgumentException.class, caught.get().getClass());
    assertFalse(new File(dir, safeKey + ".0.tmp").exists());

    putBytes(keyAfterClear, data);
    assertArrayEquals(data, Util.readFile(cache.get(keyAfterClear), data.length));
  }

  @Test
  public void concurrentGetPutDeleteClear_neverThrowsIllegalStateException() throws Exception {
    final int threadCount = 8;
    final int iterations = 40;
    final ObjectKey[] keys =
        new ObjectKey[] {
          new ObjectKey("k0"), new ObjectKey("k1"), new ObjectKey("k2"), new ObjectKey("k3")
        };
    final CountDownLatch startGate = new CountDownLatch(1);
    final AtomicReference<Throwable> failure = new AtomicReference<>();
    List<Thread> threads = new ArrayList<>(threadCount);

    for (int t = 0; t < threadCount; t++) {
      final int threadIdx = t;
      Thread worker =
          new Thread(
              new Runnable() {
                @Override
                public void run() {
                  try {
                    assertTrue(startGate.await(5, TimeUnit.SECONDS));
                    for (int i = 0; i < iterations; i++) {
                      final int iter = i;
                      ObjectKey k = keys[(threadIdx + iter) % keys.length];
                      int op = (threadIdx + iter) % 4;
                      if (op == 0) {
                        cache.put(
                            k,
                            new DiskCache.Writer() {
                              @Override
                              public boolean write(@NonNull File file) {
                                try {
                                  Util.writeFile(file, data);
                                } catch (IOException ignored) {
                                  return false;
                                }
                                return iter % 5 != 0;
                              }
                            });
                      } else if (op == 1) {
                        cache.get(k);
                      } else if (op == 2) {
                        cache.delete(k);
                      } else {
                        cache.clear();
                      }
                    }
                  } catch (Throwable thrown) {
                    failure.compareAndSet(null, thrown);
                  }
                }
              });
      threads.add(worker);
      worker.start();
    }

    startGate.countDown();
    for (Thread worker : threads) {
      worker.join(15000);
      assertFalse("Worker thread did not finish", worker.isAlive());
    }
    assertNull(failure.get());

    cache.clear();
    for (ObjectKey k : keys) {
      assertNull(cache.get(k));
    }

    ObjectKey finalKey = new ObjectKey("final-healthy");
    putBytes(finalKey, data);
    assertArrayEquals(data, Util.readFile(cache.get(finalKey), data.length));
  }

  @Test
  public void put_whenCommitRenameFailsWithIoException_abortsEditAndAllowsSubsequentPut()
      throws IOException {
    // Ensure DiskLruCache is initialized before creating a conflicting directory at the clean path.
    assertNull(cache.get(key));

    String safeKey = new SafeKeyGenerator().getSafeKey(key);
    File cleanFile = new File(dir, safeKey + ".0");
    assertTrue(cleanFile.mkdirs());
    File blocker = new File(cleanFile, "non-empty");
    assertTrue(blocker.createNewFile());

    // Write succeeds, but DiskLruCache.Editor.commit() fails in dirty.renameTo(clean).
    putBytes(key, data);

    assertNull(cache.get(key));
    assertFalse(new File(dir, safeKey + ".0.tmp").exists());

    deleteRecursive(cleanFile);

    // Subsequent put for the same key must succeed instead of throwing IllegalStateException.
    putBytes(key, data);
    byte[] received = Util.readFile(cache.get(key), data.length);
    assertArrayEquals(data, received);
  }

  @Test
  public void put_whenDirtyJournalFlushFailsWithIoException_recoversOnRetryWithoutIllegalState()
      throws Exception {
    // Warm up DiskLruCache so journalWriter is initialized before triggering DIRTY flush failure.
    assertNull(cache.get(new ObjectKey("warmup")));

    failNextJournalOp(cache, /* failOnWrite= */ false, /* failOnFlush= */ true);
    putBytes(key, data);
    assertNull(cache.get(key));

    // Retry must succeed without IllegalStateException("Had two simultaneous puts for: ...").
    putBytes(key, data);
    byte[] received = Util.readFile(cache.get(key), data.length);
    assertArrayEquals(data, received);
  }

  @Test
  public void put_whenDirtyJournalWriteFailsWithIoException_recoversOnRetryWithoutIllegalState()
      throws Exception {
    assertNull(cache.get(new ObjectKey("warmup")));

    failNextJournalOp(cache, /* failOnWrite= */ true, /* failOnFlush= */ false);
    putBytes(key, data);
    assertNull(cache.get(key));

    putBytes(key, data);
    byte[] received = Util.readFile(cache.get(key), data.length);
    assertArrayEquals(data, received);
  }

  @Test
  public void put_whenExistingEntryCleanFileMissingAndDirtyFlushFails_recoversOnRetry()
      throws Exception {
    putBytes(key, data);
    String safeKey = new SafeKeyGenerator().getSafeKey(key);
    assertTrue(new File(dir, safeKey + ".0").delete());

    failNextJournalOp(cache, /* failOnWrite= */ false, /* failOnFlush= */ true);
    byte[] updated = new byte[] {9, 8, 7, 6};
    putBytes(key, updated);
    assertNull(cache.get(key));

    putBytes(key, updated);
    byte[] received = Util.readFile(cache.get(key), updated.length);
    assertArrayEquals(updated, received);
  }

  private static void failNextJournalOp(
      DiskCache diskCache, boolean failOnWrite, boolean failOnFlush) throws Exception {
    Field cacheField = DiskLruCacheWrapper.class.getDeclaredField("diskLruCache");
    cacheField.setAccessible(true);
    DiskLruCache lruCache = (DiskLruCache) cacheField.get(diskCache);
    assertNotNull(lruCache);

    Field writerField = DiskLruCache.class.getDeclaredField("journalWriter");
    writerField.setAccessible(true);
    Writer realWriter = (Writer) writerField.get(lruCache);
    final AtomicBoolean shouldFailWrite = new AtomicBoolean(failOnWrite);
    final AtomicBoolean shouldFailFlush = new AtomicBoolean(failOnFlush);
    Writer failingWriter =
        new FilterWriter(realWriter) {
          @Override
          public void write(int c) throws IOException {
            if (shouldFailWrite.compareAndSet(true, false)) {
              throw new IOException("simulated disk full on DIRTY write");
            }
            super.write(c);
          }

          @Override
          public void write(char[] cbuf, int off, int len) throws IOException {
            if (shouldFailWrite.compareAndSet(true, false)) {
              throw new IOException("simulated disk full on DIRTY write");
            }
            super.write(cbuf, off, len);
          }

          @Override
          public void write(String str, int off, int len) throws IOException {
            if (shouldFailWrite.compareAndSet(true, false)) {
              throw new IOException("simulated disk full on DIRTY write");
            }
            super.write(str, off, len);
          }

          @Override
          public void flush() throws IOException {
            if (shouldFailFlush.compareAndSet(true, false)) {
              throw new IOException("simulated disk full on DIRTY flush");
            }
            super.flush();
          }
        };
    writerField.set(lruCache, failingWriter);
  }

  private void putBytes(Key targetKey, final byte[] bytes) {
    cache.put(
        targetKey,
        new DiskCache.Writer() {
          @Override
          public boolean write(@NonNull File file) {
            try {
              Util.writeFile(file, bytes);
            } catch (IOException e) {
              fail(e.toString());
            }
            return true;
          }
        });
  }
}
