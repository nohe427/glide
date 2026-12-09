package com.bumptech.glide.load.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import com.google.common.testing.EqualsTester;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

@RunWith(JUnit4.class)
public class ModelCacheTest {

  private ModelCache<Object, Object> cache;

  @Before
  public void setUp() {
    cache = new ModelCache<>(10);
  }

  @Test
  public void modelKeyEquivalence() {
    new EqualsTester()
        .addEqualityGroup(
            ModelCache.ModelKey.get(14f, 100, 200), ModelCache.ModelKey.get(14f, 100, 200))
        .addEqualityGroup(ModelCache.ModelKey.get(13f, 100, 200))
        .addEqualityGroup(ModelCache.ModelKey.get(14f, 200, 200))
        .addEqualityGroup(ModelCache.ModelKey.get(14f, 100, 300))
        .testEquals();
  }

  @Test
  public void canSetAndGetModel() {
    Object model = new Object();
    int width = 10;
    int height = 20;
    Object result = new Object();
    cache.put(model, width, height, result);
    assertEquals(result, cache.get(model, width, height));
  }

  @Test
  public void canSetAndGetMultipleResultsWithDifferentDimensionsForSameObject() {
    Object model = new Object();
    int firstWidth = 10;
    int firstHeight = 20;
    Object firstResult = new Object();
    int secondWidth = 30;
    int secondHeight = 40;
    Object secondResult = new Object();

    cache.put(model, firstWidth, firstHeight, firstResult);
    cache.put(model, secondWidth, secondHeight, secondResult);

    assertEquals(firstResult, cache.get(model, firstWidth, firstHeight));
    assertEquals(secondResult, cache.get(model, secondWidth, secondHeight));
  }

  @Test
  public void clear_releasesStrongReferencesToCachedModelsInKeyQueue() {
    int count = 32;
    ModelCache<Object, Object> localCache = new ModelCache<>(count);
    List<WeakReference<Object>> refs = new ArrayList<>(count);
    for (int i = 0; i < count; i++) {
      Object model = new Object();
      refs.add(new WeakReference<>(model));
      localCache.put(model, 100 + i, 200 + i, "val-" + i);
    }

    localCache.clear();
    forceGcAndAwaitCleared(refs);

    for (WeakReference<Object> ref : refs) {
      assertNull(ref.get());
    }
  }

  @Test
  public void eviction_releasesStrongReferencesToEvictedModelsInKeyQueue() {
    ModelCache<Object, Object> smallCache = new ModelCache<>(2);
    WeakReference<Object> evictedRef = putAndReturnWeakModel(smallCache, 10, 20, "first");
    Object keptOne = new Object();
    Object keptTwo = new Object();
    smallCache.put(keptOne, 30, 40, "second");
    smallCache.put(keptTwo, 50, 60, "third");

    forceGcAndAwaitCleared(java.util.Collections.singletonList(evictedRef));

    assertNull(evictedRef.get());
    assertEquals("second", smallCache.get(keptOne, 30, 40));
    assertEquals("third", smallCache.get(keptTwo, 50, 60));
  }

  @Test
  public void get_doesNotRetainStrongReferenceToLookupModel() {
    WeakReference<Object> lookupRef = getAndReturnWeakModel(cache, 10, 20);
    forceGcAndAwaitCleared(java.util.Collections.singletonList(lookupRef));
    assertNull(lookupRef.get());
  }

  @Test
  public void modelKeyEquivalence_supportsNullModelSafely() {
    ModelCache.ModelKey<Object> nullOne = ModelCache.ModelKey.get(null, 10, 20);
    ModelCache.ModelKey<Object> nullTwo = ModelCache.ModelKey.get(null, 10, 20);
    ModelCache.ModelKey<Object> nonNull = ModelCache.ModelKey.get("m", 10, 20);
    try {
      new EqualsTester()
          .addEqualityGroup(nullOne, nullTwo)
          .addEqualityGroup(nonNull)
          .testEquals();
    } finally {
      nullOne.release();
      nullTwo.release();
      nonNull.release();
    }
  }

  private static WeakReference<Object> putAndReturnWeakModel(
      ModelCache<Object, Object> targetCache, int width, int height, Object value) {
    Object model = new Object();
    targetCache.put(model, width, height, value);
    return new WeakReference<>(model);
  }

  private static WeakReference<Object> getAndReturnWeakModel(
      ModelCache<Object, Object> targetCache, int width, int height) {
    Object model = new Object();
    targetCache.get(model, width, height);
    return new WeakReference<>(model);
  }

  private static void forceGcAndAwaitCleared(List<WeakReference<Object>> refs) {
    for (int attempt = 0; attempt < 25; attempt++) {
      boolean allCleared = true;
      for (WeakReference<Object> ref : refs) {
        if (ref.get() != null) {
          allCleared = false;
          break;
        }
      }
      if (allCleared) {
        return;
      }
      System.gc();
      System.runFinalization();
      byte[] unused = new byte[64 * 1024];
      if (unused.length == 0) {
        throw new AssertionError();
      }
      try {
        Thread.sleep(10);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return;
      }
    }
  }
}
