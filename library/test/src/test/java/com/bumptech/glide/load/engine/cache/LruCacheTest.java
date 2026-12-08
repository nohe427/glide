package com.bumptech.glide.load.engine.cache;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.AdditionalMatchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.bumptech.glide.util.LruCache;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

@RunWith(JUnit4.class)
public class LruCacheTest {
  private static final int SIZE = 10;
  private LruCache<String, Object> cache;
  private CacheListener listener;
  private String currentKey;

  @Before
  public void setUp() {
    currentKey = "";
    listener = mock(CacheListener.class);
    cache = new TestLruCache(SIZE, listener);
    when(listener.getSize(any())).thenReturn(1);
  }

  @Test
  public void canAddAndRetrieveItem() {
    String key = getKey();
    Object object = new Object();

    cache.put(key, object);

    assertEquals(object, cache.get(key));
  }

  @Test
  public void canPutNullItemWithoutChangingSize() {
    String key = getKey();
    cache.put(key, null);

    for (int i = 0; i < SIZE; i++) {
      cache.put(getKey(), new Object());
    }

    verify(listener, never()).onItemRemoved(any());
  }

  @Test
  public void replacingNonNullItemWithNullItemDecreasesSize() {
    String key = getKey();
    Object initialValue = new Object();
    cache.put(key, initialValue);
    cache.put(key, null);

    for (int i = 0; i < SIZE; i++) {
      cache.put(getKey(), new Object());
    }

    verify(listener).onItemRemoved(initialValue);
  }

  @Test
  public void replacingNullItemWIthNullItemIncreasesSize() {
    String key = getKey();
    cache.put(key, null);
    cache.put(key, new Object());

    for (int i = 0; i < SIZE; i++) {
      cache.put(getKey(), new Object());
    }

    verify(listener).onItemRemoved(any());
  }

  @Test
  public void replacingNonNullItemWithNonNullItemUpdatesSize() {
    String key = getKey();
    Object initialValue = new Object();
    cache.put(key, initialValue);
    cache.put(key, new Object());

    for (int i = 0; i < SIZE - 1; i++) {
      cache.put(getKey(), new Object());
    }

    verify(listener).onItemRemoved(initialValue);
    verify(listener, never()).onItemRemoved(not(eq(initialValue)));
  }

  @Test
  public void cacheContainsAddedBitmap() {
    final String key = getKey();
    cache.put(key, new Object());
    assertTrue(cache.contains(key));
  }

  @Test
  public void emptyCacheDoesNotContainKey() {
    assertFalse(cache.contains(getKey()));
  }

  @Test
  public void itIsSizeLimited() {
    for (int i = 0; i < SIZE; i++) {
      cache.put(getKey(), new Object());
    }
    verify(listener, never()).onItemRemoved(any());
    cache.put(getKey(), new Object());
    verify(listener).onItemRemoved(any());
  }

  @Test
  public void leastRecentlyAddKeyEvictedFirstIfGetsAreEqual() {
    Object first = new Object();
    cache.put(getKey(), first);
    for (int i = 0; i < SIZE; i++) {
      cache.put(getKey(), new Object());
    }

    verify(listener).onItemRemoved(eq(first));
    verify(listener, times(1)).onItemRemoved(any(Object.class));
  }

  @Test
  public void leastRecentlyUsedKeyEvictedFirst() {
    String mostRecentlyUsedKey = getKey();
    Object mostRecentlyUsedObject = new Object();
    String leastRecentlyUsedKey = getKey();
    Object leastRecentlyUsedObject = new Object();

    cache.put(mostRecentlyUsedKey, mostRecentlyUsedObject);
    cache.put(leastRecentlyUsedKey, leastRecentlyUsedObject);

    cache.get(mostRecentlyUsedKey);
    for (int i = 0; i < SIZE - 1; i++) {
      cache.put(getKey(), new Object());
    }

    verify(listener).onItemRemoved(eq(leastRecentlyUsedObject));
    verify(listener, times(1)).onItemRemoved(any(Object.class));
  }

  @Test
  public void itemLargerThanCacheIsImmediatelyEvicted() {
    Object tooLarge = new Object();
    when(listener.getSize(eq(tooLarge))).thenReturn(SIZE + 1);
    cache.put(getKey(), tooLarge);

    verify(listener).onItemRemoved(eq(tooLarge));
  }

  @Test
  public void itemLargerThanCacheDoesNotCauseAdditionalEvictions() {
    cache.put(getKey(), new Object());

    Object tooLarge = new Object();
    when(listener.getSize(eq(tooLarge))).thenReturn(SIZE + 1);

    cache.put(getKey(), tooLarge);

    verify(listener, times(1)).onItemRemoved(any());
  }

  @Test
  public void clearMemoryRemovesAllItems() {
    String first = getKey();
    String second = getKey();
    cache.put(first, new Object());
    cache.put(second, new Object());

    cache.clearMemory();

    assertFalse(cache.contains(first));
    assertFalse(cache.contains(second));
  }

  @Test
  public void canPutSameItemMultipleTimes() {
    String key = getKey();
    Object value = new Object();
    for (int i = 0; i < SIZE * 2; i++) {
      cache.put(key, value);
    }

    verify(listener, never()).onItemRemoved(any());
  }

  @Test
  public void put_withSameKeyAndValueTwice_doesNotEvictItems() {
    String key = getKey();
    Object value = new Object();
    cache.put(key, value);
    cache.put(key, value);

    verify(listener, never()).onItemRemoved(any());
  }

  @Test
  public void put_withExistingNullValue_doesNotNotifyListener() {
    String key = getKey();
    cache.put(key, /* item= */ null);
    cache.put(key, new Object());

    verify(listener, never()).onItemRemoved(any());
  }

  @Test
  public void put_withNullValue_withSizeGreaterThanMaximum_notifiesListener() {
    String key = getKey();
    when(listener.getSize(null)).thenReturn((int) (cache.getMaxSize() * 2));
    cache.put(key, null);

    verify(listener).onItemRemoved(any());
  }

  @Test
  public void canIncreaseSizeDynamically() {
    int sizeMultiplier = 2;
    cache.setSizeMultiplier(sizeMultiplier);
    for (int i = 0; i < SIZE * sizeMultiplier; i++) {
      cache.put(getKey(), new Object());
    }

    verify(listener, never()).onItemRemoved(any());
  }

  @Test
  public void canDecreaseSizeDynamically() {
    for (int i = 0; i < SIZE; i++) {
      cache.put(getKey(), new Object());
    }
    verify(listener, never()).onItemRemoved(any());

    float smallerMultiplier = 0.4f;

    cache.setSizeMultiplier(smallerMultiplier);

    verify(listener, times((int) (SIZE * (1 - smallerMultiplier)))).onItemRemoved(any());
  }

  @Test
  public void canResetSizeDynamically() {
    int sizeMultiplier = 2;
    cache.setSizeMultiplier(sizeMultiplier);
    for (int i = 0; i < SIZE * sizeMultiplier; i++) {
      cache.put(getKey(), new Object());
    }

    cache.setSizeMultiplier(1);

    verify(listener, times((sizeMultiplier * SIZE) - SIZE)).onItemRemoved(any());
  }

  @Test
  public void throwsIfMultiplierLessThanZero() {
    assertThrows(IllegalArgumentException.class, () -> cache.setSizeMultiplier(-1));
  }

  @Test
  public void canHandleZeroAsMultiplier() {
    for (int i = 0; i < SIZE; i++) {
      cache.put(getKey(), new Object());
    }
    cache.setSizeMultiplier(0);

    verify(listener, times(SIZE)).onItemRemoved(any());
  }

  @Test
  public void canRemoveKeys() {
    String key = getKey();
    Object value = new Object();
    cache.put(key, value);
    cache.remove(key);

    assertNull(cache.get(key));
    assertFalse(cache.contains(key));
  }

  @Test
  public void decreasesSizeWhenRemovesKey() {
    String key = getKey();
    Object value = new Object();
    cache.put(key, value);
    for (int i = 0; i < SIZE - 1; i++) {
      cache.put(getKey(), value);
    }
    cache.remove(key);
    cache.put(key, value);

    verify(listener, never()).onItemRemoved(any());
  }

  @Test
  public void doesNotCallListenerWhenRemovesKey() {
    String key = getKey();
    cache.put(key, new Object());
    cache.remove(key);

    verify(listener, never()).onItemRemoved(any());
  }

  @Test
  public void getMaxSizeReturnsCurrentMaxSizeOfCache() {
    assertEquals(SIZE, cache.getMaxSize());
  }

  @Test
  public void setSizeMultiplier_withItemWhoseSizeDecreasesAfterAdd_doesNotCrash() {
    Object itemWhoseSizeWillChange = new Object();
    when(listener.getSize(itemWhoseSizeWillChange)).thenReturn(SIZE - 1).thenReturn(SIZE / 2);
    cache.put(getKey(), itemWhoseSizeWillChange);
    cache.setSizeMultiplier(0);
  }

  @Test
  public void getCurrentSize_afterRemovingItemWhoseSizeChanged_returnsZero() {
    Object itemWhoseSizeWillChange = new Object();
    when(listener.getSize(itemWhoseSizeWillChange)).thenReturn(SIZE - 1).thenReturn(SIZE / 2);
    String key = getKey();
    cache.put(key, itemWhoseSizeWillChange);
    cache.remove(key);

    assertThat(cache.getCurrentSize()).isEqualTo(0);
  }

  @Test
  public void clearMemory_afterRemovingItemWhoseSizeChanged_doesNotCrash() {
    Object itemWhoseSizeWillChange = new Object();
    when(listener.getSize(itemWhoseSizeWillChange)).thenReturn(SIZE - 1).thenReturn((SIZE / 2) - 1);
    String key = getKey();
    cache.put(key, itemWhoseSizeWillChange);
    cache.remove(key);

    cache.clearMemory();
  }

  @Test
  public void getCurrentSize_afterUpdatingItemWhoseSizeChanged_returnsTheNewSize() {
    Object itemWhoseSizeWillChange = new Object();
    when(listener.getSize(itemWhoseSizeWillChange)).thenReturn(SIZE - 1).thenReturn((SIZE / 2) - 1);
    String key = getKey();
    cache.put(key, itemWhoseSizeWillChange);
    cache.put(key, new Object());

    assertThat(cache.getCurrentSize()).isEqualTo(1);
  }

  @Test
  public void clearMemory_afterUpdatingItemWhoseSizeChanged_doesNotCrash() {
    Object itemWhoseSizeWillChange = new Object();
    when(listener.getSize(itemWhoseSizeWillChange)).thenReturn(SIZE - 1).thenReturn((SIZE / 2) - 1);
    String key = getKey();
    cache.put(key, itemWhoseSizeWillChange);
    cache.put(key, new Object());

    cache.clearMemory();
  }

  @Test
  public void getMaxSizeChangesIfMaxSizeChanges() {
    int multiplier = 2;
    cache.setSizeMultiplier(multiplier);

    assertEquals(SIZE * multiplier, cache.getMaxSize());
  }

  @Test
  public void getCurrentSizeReturnsZeroForEmptyCache() {
    assertEquals(0, cache.getCurrentSize());
  }

  @Test
  public void getCurrentSizeIncreasesAsSizeIncreases() {
    cache.put(getKey(), new Object());
    assertEquals(1, cache.getCurrentSize());
    cache.put(getKey(), new Object());
    assertEquals(2, cache.getCurrentSize());
  }

  @Test
  public void getCurrentSizeDoesNotChangeWhenSizeMultiplierChangesIfNoItemsAreEvicted() {
    cache.put(getKey(), new Object());
    assertEquals(1, cache.getCurrentSize());
    cache.setSizeMultiplier(2);
    assertEquals(1, cache.getCurrentSize());
  }

  @Test
  public void getCurrentSizeChangesIfItemsAreEvictedWhenSizeMultiplierChanges() {
    for (int i = 0; i < SIZE; i++) {
      cache.put(getKey(), new Object());
    }
    assertEquals(SIZE, cache.getCurrentSize());
    cache.setSizeMultiplier(0.5f);
    assertEquals(SIZE / 2, cache.getCurrentSize());
  }

  @Test
  public void externalSynchronizedBlock_excludesConcurrentOperations_onDirectCache()
      throws Exception {
    final LruCache<String, Object> directCache = new LruCache<>(SIZE);
    directCache.put("seed", new Object());

    assertExternalSynchronizedExcludes("get", directCache, () -> directCache.get("seed"));
    assertExternalSynchronizedExcludes(
        "put", directCache, () -> directCache.put("k-put", new Object()));
    assertExternalSynchronizedExcludes("remove", directCache, () -> directCache.remove("seed"));
    assertExternalSynchronizedExcludes("contains", directCache, () -> directCache.contains("seed"));
    assertExternalSynchronizedExcludes(
        "setSizeMultiplier", directCache, () -> directCache.setSizeMultiplier(1.0f));
    assertExternalSynchronizedExcludes("clearMemory", directCache, directCache::clearMemory);
    assertExternalSynchronizedExcludes("getMaxSize", directCache, directCache::getMaxSize);
    assertExternalSynchronizedExcludes("getCurrentSize", directCache, directCache::getCurrentSize);
  }

  @Test
  public void externalSynchronizedBlock_excludesConcurrentOperations_onSubclassCache()
      throws Exception {
    final ExposedLruCache subclassCache = new ExposedLruCache(SIZE);
    subclassCache.put("seed", "value");

    assertExternalSynchronizedExcludes("get", subclassCache, () -> subclassCache.get("seed"));
    assertExternalSynchronizedExcludes(
        "put", subclassCache, () -> subclassCache.put("k-put", "value"));
    assertExternalSynchronizedExcludes(
        "remove", subclassCache, () -> subclassCache.remove("seed"));
    assertExternalSynchronizedExcludes(
        "contains", subclassCache, () -> subclassCache.contains("seed"));
    assertExternalSynchronizedExcludes(
        "trimToSize", subclassCache, () -> subclassCache.callProtectedTrimToSize(0L));
    assertExternalSynchronizedExcludes(
        "setSizeMultiplier", subclassCache, () -> subclassCache.setSizeMultiplier(1.0f));
    assertExternalSynchronizedExcludes("clearMemory", subclassCache, subclassCache::clearMemory);
    assertExternalSynchronizedExcludes("getMaxSize", subclassCache, subclassCache::getMaxSize);
    assertExternalSynchronizedExcludes(
        "getCurrentSize", subclassCache, subclassCache::getCurrentSize);
    assertExternalSynchronizedExcludes(
        "getCount", subclassCache, subclassCache::callProtectedGetCount);
  }

  @Test
  public void externalSynchronizedBlock_preservesCompoundInvariantUnderContention()
      throws Exception {
    final LruCache<String, String> compoundCache = new LruCache<>(SIZE);
    final int iterations = 400;
    final CyclicBarrier startBarrier = new CyclicBarrier(2);
    final AtomicReference<Throwable> workerFailure = new AtomicReference<>();

    Thread contender =
        new Thread(
            () -> {
              try {
                startBarrier.await(5, TimeUnit.SECONDS);
                for (int i = 0; i < iterations; i++) {
                  compoundCache.put("a", "contender-" + i);
                  compoundCache.get("a");
                  compoundCache.contains("b");
                  compoundCache.remove("a");
                  compoundCache.setSizeMultiplier(0f);
                  compoundCache.clearMemory();
                }
              } catch (Throwable t) {
                workerFailure.compareAndSet(null, t);
              }
            },
            "lru-compound-contender");
    contender.start();

    startBarrier.await(5, TimeUnit.SECONDS);
    for (int i = 0; i < iterations; i++) {
      String expected = "owner-" + i;
      synchronized (compoundCache) {
        compoundCache.clearMemory();
        compoundCache.setSizeMultiplier(1.0f);
        compoundCache.put("a", expected);
        compoundCache.put("b", expected);
        assertThat(compoundCache.contains("a")).isTrue();
        assertThat(compoundCache.contains("b")).isTrue();
        assertThat(compoundCache.get("a")).isEqualTo(expected);
        assertThat(compoundCache.get("b")).isEqualTo(expected);
        assertThat(compoundCache.getCurrentSize()).isEqualTo(2L);
      }
    }

    contender.join(TimeUnit.SECONDS.toMillis(10));
    assertThat(contender.isAlive()).isFalse();
    if (workerFailure.get() != null) {
      throw new AssertionError("Contender thread failed", workerFailure.get());
    }
  }

  @Test
  public void callbacksFromCacheOperations_holdCacheMonitor() {
    final List<String> lockChecks = new ArrayList<>();
    LruCache<String, String> subclassCache =
        new LruCache<String, String>(2L) {
          @Override
          protected int getSize(@Nullable String item) {
            assertThat(Thread.holdsLock(this)).isTrue();
            lockChecks.add("getSize");
            return super.getSize(item);
          }

          @Override
          protected void onItemEvicted(@NonNull String key, @Nullable String item) {
            assertThat(Thread.holdsLock(this)).isTrue();
            lockChecks.add("onItemEvicted");
          }

          @Override
          protected void trimToSize(long size) {
            assertThat(Thread.holdsLock(this)).isTrue();
            lockChecks.add("trimToSize");
            super.trimToSize(size);
          }
        };

    subclassCache.put("k1", "v1");
    subclassCache.put("k2", "v2");
    subclassCache.put("k3", "v3");
    subclassCache.setSizeMultiplier(0.5f);
    subclassCache.clearMemory();

    assertThat(lockChecks).containsAtLeast("getSize", "onItemEvicted", "trimToSize");
  }

  @Test
  public void synchronizedSubclassOverrides_doNotDeadlockUnderConcurrentAccess()
      throws Exception {
    final SynchronizedSubclassLruCache subclassCache = new SynchronizedSubclassLruCache(4L);
    final int threadCount = 4;
    final int iterations = 400;
    final CyclicBarrier startBarrier = new CyclicBarrier(threadCount);
    ExecutorService executor = Executors.newFixedThreadPool(threadCount);
    List<Future<?>> futures = new ArrayList<>();

    try {
      futures.add(
          executor.submit(
              () -> {
                startBarrier.await(5, TimeUnit.SECONDS);
                for (int i = 0; i < iterations; i++) {
                  subclassCache.put("k" + (i % 8), "val-" + i);
                  if (i % 5 == 0) {
                    subclassCache.setSizeMultiplier(i % 2 == 0 ? 1.0f : 0.5f);
                  }
                  if (i % 17 == 0) {
                    subclassCache.clearMemory();
                  }
                }
                return null;
              }));

      futures.add(
          executor.submit(
              () -> {
                startBarrier.await(5, TimeUnit.SECONDS);
                for (int i = 0; i < iterations; i++) {
                  synchronized (subclassCache) {
                    String key = "k" + (i % 8);
                    subclassCache.put(key, "sync-" + i);
                    subclassCache.contains(key);
                    subclassCache.get(key);
                    subclassCache.callProtectedTrimToSize(2L);
                    assertThat(subclassCache.getCurrentSize())
                        .isAtMost(Math.max(2L, subclassCache.getMaxSize()));
                    assertThat(subclassCache.callProtectedGetCount()).isAtLeast(0);
                    subclassCache.remove(key);
                  }
                }
                return null;
              }));

      futures.add(
          executor.submit(
              () -> {
                startBarrier.await(5, TimeUnit.SECONDS);
                for (int i = 0; i < iterations; i++) {
                  String key = "k" + (i % 8);
                  subclassCache.callProtectedTrimToSize(1L);
                  subclassCache.get(key);
                  subclassCache.contains(key);
                  subclassCache.remove(key);
                  subclassCache.callGetSize("item-" + i);
                  subclassCache.callOnItemEvicted("manual-" + i, "v");
                }
                return null;
              }));

      futures.add(
          executor.submit(
              () -> {
                startBarrier.await(5, TimeUnit.SECONDS);
                for (int i = 0; i < iterations; i++) {
                  String key = "other-" + (i % 6);
                  subclassCache.put(key, "value-" + i);
                  subclassCache.get(key);
                  if (i % 10 == 0) {
                    subclassCache.setSizeMultiplier(1.0f);
                    subclassCache.clearMemory();
                  }
                }
                return null;
              }));

      for (Future<?> future : futures) {
        future.get(10, TimeUnit.SECONDS);
      }
    } finally {
      executor.shutdownNow();
      assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
    }

    assertThat(subclassCache.getMonitorViolations()).isEqualTo(0);
    assertThat(subclassCache.getEvictionCount()).isGreaterThan(0);
    assertThat(subclassCache.getTrimCount()).isGreaterThan(0);
    assertThat(subclassCache.getCurrentSize()).isAtLeast(0L);
  }

  private static <T, Y> void assertExternalSynchronizedExcludes(
      final String operationName, final LruCache<T, Y> targetCache, final Runnable operation)
      throws Exception {
    final CountDownLatch started = new CountDownLatch(1);
    final CountDownLatch completed = new CountDownLatch(1);
    final AtomicReference<Throwable> failure = new AtomicReference<>();
    Thread worker =
        new Thread(
            () -> {
              started.countDown();
              try {
                operation.run();
              } catch (Throwable t) {
                failure.set(t);
              } finally {
                completed.countDown();
              }
            },
            "lru-exclusion-" + operationName);

    synchronized (targetCache) {
      worker.start();
      assertTrue(
          "Timed out waiting for worker to start: " + operationName,
          started.await(5, TimeUnit.SECONDS));

      long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      while (worker.getState() != Thread.State.BLOCKED) {
        if (completed.getCount() == 0L) {
          throw new AssertionError(
              "Operation "
                  + operationName
                  + " completed while caller held synchronized(cache) monitor");
        }
        if (System.nanoTime() >= deadlineNanos) {
          throw new AssertionError(
              "Timed out waiting for worker to block on cache monitor for " + operationName);
        }
        Thread.yield();
      }
      assertEquals(
          "Operation " + operationName + " must stay blocked while synchronized(cache) is held",
          1L,
          completed.getCount());
    }

    assertTrue(
        "Worker failed to complete after releasing synchronized(cache): " + operationName,
        completed.await(5, TimeUnit.SECONDS));
    worker.join(TimeUnit.SECONDS.toMillis(5));
    assertFalse(worker.isAlive());
    assertNull("Unexpected failure for " + operationName + ": " + failure.get(), failure.get());
  }

  private static final class ExposedLruCache extends LruCache<String, String> {
    ExposedLruCache(long size) {
      super(size);
    }

    void callProtectedTrimToSize(long size) {
      trimToSize(size);
    }

    int callProtectedGetCount() {
      return getCount();
    }
  }

  private static final class SynchronizedSubclassLruCache extends LruCache<String, String> {
    private final AtomicInteger monitorViolations = new AtomicInteger();
    private final AtomicInteger evictionCount = new AtomicInteger();
    private final AtomicInteger trimCount = new AtomicInteger();

    SynchronizedSubclassLruCache(long size) {
      super(size);
    }

    @Override
    protected synchronized int getSize(@Nullable String item) {
      if (!Thread.holdsLock(this)) {
        monitorViolations.incrementAndGet();
      }
      return item == null ? 1 : (item.length() % 3) + 1;
    }

    @Override
    protected synchronized void onItemEvicted(@NonNull String key, @Nullable String item) {
      if (!Thread.holdsLock(this)) {
        monitorViolations.incrementAndGet();
      }
      evictionCount.incrementAndGet();
      // Exercise re-entrant reads while holding both subclass and delegate monitors.
      contains(key);
      getMaxSize();
      getCurrentSize();
      getCount();
    }

    @Override
    protected synchronized void trimToSize(long size) {
      if (!Thread.holdsLock(this)) {
        monitorViolations.incrementAndGet();
      }
      trimCount.incrementAndGet();
      super.trimToSize(size);
    }

    void callProtectedTrimToSize(long size) {
      trimToSize(size);
    }

    int callProtectedGetCount() {
      return getCount();
    }

    int callGetSize(@Nullable String item) {
      return getSize(item);
    }

    void callOnItemEvicted(@NonNull String key, @Nullable String item) {
      onItemEvicted(key, item);
    }

    int getMonitorViolations() {
      return monitorViolations.get();
    }

    int getEvictionCount() {
      return evictionCount.get();
    }

    int getTrimCount() {
      return trimCount.get();
    }
  }

  private String getKey() {
    currentKey += "1";
    return currentKey;
  }

  private interface CacheListener {
    void onItemRemoved(Object item);

    int getSize(Object item);
  }

  private static class TestLruCache extends LruCache<String, Object> {
    private final CacheListener listener;

    TestLruCache(int size, CacheListener listener) {
      super(size);
      this.listener = listener;
    }

    @Override
    protected void onItemEvicted(@NonNull String key, @Nullable Object item) {
      listener.onItemRemoved(item);
    }

    @Override
    protected int getSize(@Nullable Object item) {
      return listener.getSize(item);
    }
  }
}
