package com.bumptech.glide.util.pool;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.util.Pools;
import com.bumptech.glide.load.Key;
import com.bumptech.glide.load.engine.cache.SafeKeyGenerator;
import com.bumptech.glide.platform.android.GlidePoolAdapter;
import com.bumptech.glide.util.GlideLogger;
import java.lang.reflect.Field;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/**
 * Pure-JVM (non-Robolectric) unit tests for {@link GlidePool}, {@link SimpleGlidePool}, {@link
 * SynchronizedGlidePool}, {@link GlidePoolAdapter}, {@link FactoryPools}, and {@link
 * SafeKeyGenerator}.
 */
@RunWith(JUnit4.class)
public final class GlidePoolPureJvmTest {

  @After
  public void tearDown() {
    GlideLogger.resetBackend();
  }

  @Test
  public void simpleGlidePool_invalidCapacity_throwsIllegalArgumentException() {
    for (int invalidSize : new int[] {0, -1, Integer.MIN_VALUE}) {
      IllegalArgumentException e =
          assertThrows(IllegalArgumentException.class, () -> new SimpleGlidePool<>(invalidSize));
      assertThat(e).hasMessageThat().isEqualTo("The max pool size must be > 0");
    }
  }

  @Test
  public void simpleGlidePool_acquireReleaseLifoOverflowAndDuplicateChecks() throws Exception {
    SimpleGlidePool<String> pool = new SimpleGlidePool<>(2);
    assertThat(pool.acquire()).isNull();

    // Distinct String instances with equal contents to verify reference equality (==).
    String first = new String("same");
    String second = new String("same");
    String third = new String("same");

    assertThat(pool.release(first)).isTrue();
    IllegalStateException duplicate =
        assertThrows(IllegalStateException.class, () -> pool.release(first));
    assertThat(duplicate).hasMessageThat().isEqualTo("Already in the pool!");

    assertThat(pool.release(second)).isTrue();
    assertThat(pool.release(third)).isFalse();

    // LIFO order.
    assertThat(pool.acquire()).isSameInstanceAs(second);
    assertThat(pool.acquire()).isSameInstanceAs(first);
    assertThat(pool.acquire()).isNull();

    // Acquire clears internal array slots to avoid retaining references.
    Field backingArrayField = SimpleGlidePool.class.getDeclaredField("pool");
    backingArrayField.setAccessible(true);
    Object[] backingArray = (Object[]) backingArrayField.get(pool);
    assertThat(backingArray).isNotNull();
    for (Object slot : backingArray) {
      assertThat(slot).isNull();
    }

    // Releasing an instance after acquiring it succeeds again.
    assertThat(pool.release(first)).isTrue();
  }

  @Test
  public void simpleGlidePool_releaseNull_throwsNullPointerException() {
    SimpleGlidePool<Object> pool = new SimpleGlidePool<>(1);
    assertThrows(NullPointerException.class, () -> pool.release(null));
  }

  @Test
  public void synchronizedGlidePool_invalidCapacityAndInvariants() {
    IllegalArgumentException e =
        assertThrows(IllegalArgumentException.class, () -> new SynchronizedGlidePool<>(0));
    assertThat(e).hasMessageThat().isEqualTo("The max pool size must be > 0");

    SynchronizedGlidePool<Object> pool = new SynchronizedGlidePool<>(2);
    assertThat(pool.acquire()).isNull();

    Object first = new Object();
    Object second = new Object();
    Object third = new Object();

    assertThat(pool.release(first)).isTrue();
    IllegalStateException duplicate =
        assertThrows(IllegalStateException.class, () -> pool.release(first));
    assertThat(duplicate).hasMessageThat().isEqualTo("Already in the pool!");

    assertThat(pool.release(second)).isTrue();
    assertThat(pool.release(third)).isFalse();
    assertThat(pool.acquire()).isSameInstanceAs(second);
    assertThat(pool.acquire()).isSameInstanceAs(first);
    assertThat(pool.acquire()).isNull();
  }

  @Test
  public void synchronizedGlidePool_concurrentAcquireReleaseStressTest() throws Exception {
    final int capacity = 8;
    final int threads = 8;
    final int iterationsPerThread = 3000;
    final SynchronizedGlidePool<Object> pool = new SynchronizedGlidePool<>(capacity);
    for (int i = 0; i < capacity; i++) {
      assertThat(pool.release(new Object())).isTrue();
    }

    final Set<Object> checkedOut = Collections.newSetFromMap(new ConcurrentHashMap<>());
    final CountDownLatch startGate = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(threads);
    List<Future<?>> futures = new ArrayList<>();
    try {
      for (int t = 0; t < threads; t++) {
        futures.add(
            executor.submit(
                () -> {
                  try {
                    startGate.await(5, TimeUnit.SECONDS);
                  } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(e);
                  }
                  for (int i = 0; i < iterationsPerThread; i++) {
                    Object item = pool.acquire();
                    if (item == null) {
                      item = new Object();
                    }
                    assertThat(checkedOut.add(item)).isTrue();
                    assertThat(checkedOut.remove(item)).isTrue();
                    pool.release(item);
                  }
                }));
      }
      startGate.countDown();
      for (Future<?> future : futures) {
        future.get(15, TimeUnit.SECONDS);
      }
    } finally {
      executor.shutdownNow();
    }
    assertThat(checkedOut).isEmpty();
  }

  @Test
  public void glidePoolAdapter_roundTripUnwrappingDelegationAndNullChecks() {
    assertThrows(NullPointerException.class, () -> GlidePoolAdapter.asAndroidxPool(null));
    assertThrows(NullPointerException.class, () -> GlidePoolAdapter.asGlidePool(null));

    SimpleGlidePool<String> glidePool = new SimpleGlidePool<>(2);
    Pools.Pool<String> wrappedAndroidx = GlidePoolAdapter.asAndroidxPool(glidePool);
    GlidePool<String> unwrappedGlide = GlidePoolAdapter.asGlidePool(wrappedAndroidx);
    assertThat(unwrappedGlide).isSameInstanceAs(glidePool);

    assertThat(wrappedAndroidx.release("alpha")).isTrue();
    assertThat(glidePool.acquire()).isEqualTo("alpha");
    assertThat(wrappedAndroidx.acquire()).isNull();

    Pools.SimplePool<String> androidxPool = new Pools.SimplePool<>(2);
    GlidePool<String> wrappedGlide = GlidePoolAdapter.asGlidePool(androidxPool);
    Pools.Pool<String> unwrappedAndroidx = GlidePoolAdapter.asAndroidxPool(wrappedGlide);
    assertThat(unwrappedAndroidx).isSameInstanceAs(androidxPool);

    assertThat(wrappedGlide.release("beta")).isTrue();
    assertThat(androidxPool.acquire()).isEqualTo("beta");
    assertThat(wrappedGlide.acquire()).isNull();
  }

  @Test
  public void factoryPools_simpleAndThreadSafeGlidePools_manageLifecycleAndResetter() {
    final AtomicInteger created = new AtomicInteger();
    GlidePool<TestPoolable> simplePool =
        FactoryPools.simpleGlidePool(
            2,
            new FactoryPools.Factory<TestPoolable>() {
              @Override
              public TestPoolable create() {
                return new TestPoolable(created.incrementAndGet());
              }
            });

    TestPoolable first = simplePool.acquire();
    assertThat(first).isNotNull();
    assertThat(first.id).isEqualTo(1);
    first.getVerifier().throwIfRecycled();

    assertThat(simplePool.release(first)).isTrue();
    assertThrows(IllegalStateException.class, () -> first.getVerifier().throwIfRecycled());

    TestPoolable reacquired = simplePool.acquire();
    assertThat(reacquired).isSameInstanceAs(first);
    reacquired.getVerifier().throwIfRecycled();
    assertThat(created.get()).isEqualTo(1);

    final List<Integer> resetIds = new ArrayList<>();
    GlidePool<TestPoolable> threadSafeWithResetter =
        FactoryPools.threadSafeGlidePool(
            2,
            new FactoryPools.Factory<TestPoolable>() {
              @Override
              public TestPoolable create() {
                return new TestPoolable(created.incrementAndGet());
              }
            },
            new FactoryPools.Resetter<TestPoolable>() {
              @Override
              public void reset(@NonNull TestPoolable object) {
                resetIds.add(object.id);
              }
            });

    TestPoolable second = threadSafeWithResetter.acquire();
    assertThat(second).isNotNull();
    second.getVerifier().throwIfRecycled();
    assertThat(threadSafeWithResetter.release(second)).isTrue();
    assertThat(resetIds).containsExactly(second.id);
    assertThrows(IllegalStateException.class, () -> second.getVerifier().throwIfRecycled());
    assertThat(threadSafeWithResetter.acquire()).isSameInstanceAs(second);
    second.getVerifier().throwIfRecycled();

    GlidePool<TestPoolable> threadSafeDefault =
        FactoryPools.threadSafeGlidePool(
            1,
            new FactoryPools.Factory<TestPoolable>() {
              @Override
              public TestPoolable create() {
                return new TestPoolable(created.incrementAndGet());
              }
            });
    TestPoolable third = threadSafeDefault.acquire();
    assertThat(third).isNotNull();
    assertThat(threadSafeDefault.release(third)).isTrue();
    assertThat(threadSafeDefault.acquire()).isSameInstanceAs(third);
  }

  @Test
  public void factoryPools_threadSafeGlideList_clearsOnReleaseAndRespectsCapacity() {
    GlidePool<List<String>> defaultListPool = FactoryPools.threadSafeGlideList();
    List<String> list = defaultListPool.acquire();
    assertThat(list).isNotNull();
    list.add("item");
    assertThat(defaultListPool.release(list)).isTrue();
    assertThat(list).isEmpty();
    assertThat(defaultListPool.acquire()).isSameInstanceAs(list);

    GlidePool<List<String>> sizedListPool = FactoryPools.threadSafeGlideList(1);
    List<String> first = sizedListPool.acquire();
    List<String> second = sizedListPool.acquire();
    assertThat(first).isNotNull();
    assertThat(second).isNotNull();
    first.add("a");
    second.add("b");
    assertThat(sizedListPool.release(first)).isTrue();
    assertThat(sizedListPool.release(second)).isFalse();
    assertThat(first).isEmpty();
    assertThat(second).isEmpty();
    assertThat(sizedListPool.acquire()).isSameInstanceAs(first);
  }

  @Test
  public void factoryPools_publicAndroidxPoolCompatibilityMethods_workOnPureJvm() {
    Pools.Pool<TestPoolable> simple =
        FactoryPools.simple(
            1,
            new FactoryPools.Factory<TestPoolable>() {
              @Override
              public TestPoolable create() {
                return new TestPoolable(1);
              }
            });
    TestPoolable a = simple.acquire();
    assertThat(a).isNotNull();
    assertThat(simple.release(a)).isTrue();
    assertThat(simple.acquire()).isSameInstanceAs(a);

    Pools.Pool<List<String>> lists = FactoryPools.threadSafeList();
    List<String> list = lists.acquire();
    assertThat(list).isNotNull();
    list.add("compat");
    assertThat(lists.release(list)).isTrue();
    assertThat(list).isEmpty();
    assertThat(lists.acquire()).isSameInstanceAs(list);
  }

  @Test
  public void factoryPools_verboseCreationLogging_routesThroughGlideLogger() {
    RecordingVerboseLogger logger = new RecordingVerboseLogger(/* verboseEnabled= */ true);
    GlideLogger.setBackend(logger);

    GlidePool<TestPoolable> pool =
        FactoryPools.simpleGlidePool(
            1,
            new FactoryPools.Factory<TestPoolable>() {
              @Override
              public TestPoolable create() {
                return new TestPoolable(1);
              }
            });

    TestPoolable created = pool.acquire();
    assertThat(created).isNotNull();
    assertThat(logger.entries)
        .containsExactly("V/FactoryPools:Created new " + TestPoolable.class);

    // Reusing from pool does not emit another creation log.
    assertThat(pool.release(created)).isTrue();
    assertThat(pool.acquire()).isSameInstanceAs(created);
    assertThat(logger.entries).hasSize(1);

    // When verbose logging is disabled, no creation log is emitted.
    RecordingVerboseLogger disabledLogger = new RecordingVerboseLogger(/* verboseEnabled= */ false);
    GlideLogger.setBackend(disabledLogger);
    TestPoolable second = pool.acquire();
    assertThat(second).isNotNull();
    assertThat(disabledLogger.entries).isEmpty();
  }

  @Test
  public void safeKeyGenerator_runsOnPureJvmWithoutRobolectric() {
    SafeKeyGenerator generator = new SafeKeyGenerator();
    Pattern sha256Hex = Pattern.compile("[0-9a-f]{64}");

    Key keyA = new StringKey("alpha");
    Key keyB = new StringKey("beta");

    String hashA1 = generator.getSafeKey(keyA);
    String hashA2 = generator.getSafeKey(keyA);
    String hashB = generator.getSafeKey(keyB);

    assertThat(sha256Hex.matcher(hashA1).matches()).isTrue();
    assertThat(hashA2).isEqualTo(hashA1);
    assertThat(sha256Hex.matcher(hashB).matches()).isTrue();
    assertThat(hashB).isNotEqualTo(hashA1);
  }

  private static final class TestPoolable implements FactoryPools.Poolable {
    final int id;
    private final StateVerifier verifier = StateVerifier.newInstance();

    TestPoolable(int id) {
      this.id = id;
    }

    @NonNull
    @Override
    public StateVerifier getVerifier() {
      return verifier;
    }
  }

  private static final class StringKey implements Key {
    private final String value;

    StringKey(String value) {
      this.value = value;
    }

    @Override
    public void updateDiskCacheKey(@NonNull MessageDigest messageDigest) {
      messageDigest.update(value.getBytes(CHARSET));
    }

    @Override
    public boolean equals(Object o) {
      return o instanceof StringKey && value.equals(((StringKey) o).value);
    }

    @Override
    public int hashCode() {
      return value.hashCode();
    }
  }

  private static final class RecordingVerboseLogger implements GlideLogger.Backend {
    private final boolean verboseEnabled;
    final List<String> entries = new ArrayList<>();

    RecordingVerboseLogger(boolean verboseEnabled) {
      this.verboseEnabled = verboseEnabled;
    }

    @Override
    public boolean isLoggable(@NonNull String tag, int level) {
      return verboseEnabled && level == GlideLogger.VERBOSE;
    }

    @Override
    public void v(@NonNull String tag, @NonNull String message) {
      entries.add("V/" + tag + ":" + message);
    }

    @Override
    public void v(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable) {
      entries.add("V/" + tag + ":" + message);
    }

    @Override
    public void d(@NonNull String tag, @NonNull String message) {}

    @Override
    public void d(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable) {}

    @Override
    public void i(@NonNull String tag, @NonNull String message) {}

    @Override
    public void i(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable) {}

    @Override
    public void w(@NonNull String tag, @NonNull String message) {}

    @Override
    public void w(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable) {}

    @Override
    public void e(@NonNull String tag, @NonNull String message) {}

    @Override
    public void e(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable) {}
  }
}
