package com.bumptech.glide.load.model;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.bumptech.glide.Priority;
import com.bumptech.glide.Registry.NoModelLoaderAvailableException;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.Key;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.data.DataFetcher;
import com.bumptech.glide.load.engine.GlideException;
import com.bumptech.glide.signature.ObjectKey;
import com.bumptech.glide.tests.Util;
import com.bumptech.glide.util.pool.FactoryPools;
import com.bumptech.glide.util.pool.GlidePool;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Before;
import org.junit.Test;
import org.junit.function.ThrowingRunnable;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

// containsExactly produces a spurious warning.
@SuppressWarnings("ResultOfMethodCallIgnored")
@RunWith(JUnit4.class)
public class MultiModelLoaderFactoryTest {
  @Mock private ModelLoaderFactory<String, String> firstFactory;
  @Mock private ModelLoader<String, String> firstModelLoader;
  @Mock private MultiModelLoaderFactory.Factory multiModelLoaderFactory;
  @Mock private ModelLoaderFactory<String, String> secondFactory;
  @Mock private ModelLoader<String, String> secondModelLoader;

  private GlidePool<List<Throwable>> throwableListPool;
  private MultiModelLoaderFactory multiFactory;

  @Before
  public void setUp() {
    MockitoAnnotations.initMocks(this);
    throwableListPool = FactoryPools.threadSafeGlideList();

    multiFactory = new MultiModelLoaderFactory(throwableListPool, multiModelLoaderFactory);
    when(firstFactory.build(eq(multiFactory))).thenReturn(firstModelLoader);
    when(secondFactory.build(eq(multiFactory))).thenReturn(secondModelLoader);
  }

  @Test
  public void append_addsModelLoaderForModelClass() {
    multiFactory.append(String.class, String.class, firstFactory);

    List<ModelLoader<String, ?>> modelLoaders = multiFactory.build(String.class);
    assertThat(modelLoaders).containsExactly(firstModelLoader);
  }

  @Test
  public void append_addsModelLoaderForModelAndDataClass() {
    multiFactory.append(String.class, String.class, firstFactory);

    ModelLoader<String, String> modelLoader = multiFactory.build(String.class, String.class);
    assertThat(modelLoader).isEqualTo(firstModelLoader);
  }

  @Test
  public void prepend_addsModelLoaderForModelClass() {
    multiFactory.prepend(String.class, String.class, firstFactory);

    List<ModelLoader<String, ?>> modelLoaders = multiFactory.build(String.class);
    assertThat(modelLoaders).containsExactly(firstModelLoader);
  }

  @Test
  public void prepend_addsModelLoaderForModelAndDataClass() {
    multiFactory.prepend(String.class, String.class, firstFactory);

    ModelLoader<String, String> modelLoader = multiFactory.build(String.class, String.class);
    assertThat(modelLoader).isEqualTo(firstModelLoader);
  }

  @Test
  public void replace_addsModelLoaderForModelClass() {
    multiFactory.replace(String.class, String.class, firstFactory);

    List<ModelLoader<String, ?>> modelLoaders = multiFactory.build(String.class);
    assertThat(modelLoaders).containsExactly(firstModelLoader);
  }

  @Test
  public void replace_addsModelLoaderForModelAndDataClasses() {
    multiFactory.replace(String.class, String.class, firstFactory);

    ModelLoader<String, String> modelLoader = multiFactory.build(String.class, String.class);
    assertThat(modelLoader).isEqualTo(firstModelLoader);
  }

  @Test
  public void replace_returnsPreviouslyRegisteredFactories_withModelAndDataClasses() {
    ModelLoaderFactory<String, String> firstOtherFactory = mockFactory();
    ModelLoaderFactory<String, String> secondOtherFactory = mockFactory();
    multiFactory.append(String.class, String.class, firstOtherFactory);
    multiFactory.append(String.class, String.class, secondOtherFactory);

    List<ModelLoaderFactory<? extends String, ? extends String>> removed =
        multiFactory.replace(String.class, String.class, firstFactory);
    assertThat(removed).containsExactly(firstOtherFactory, secondOtherFactory);
  }

  @Test
  public void replace_removesPreviouslyRegisteredFactories_withModelAndDataClasses() {
    appendFactoryFor(String.class, String.class);
    appendFactoryFor(String.class, String.class);

    multiFactory.replace(String.class, String.class, firstFactory);

    List<ModelLoader<String, ?>> modelLoaders = multiFactory.build(String.class);
    assertThat(modelLoaders).containsExactly(firstModelLoader);
  }

  @Test
  public void remove_returnsPreviouslyRegisteredFactories_withModelAndDataClasses() {
    ModelLoaderFactory<String, String> other = mockFactory();
    multiFactory.append(String.class, String.class, other);
    multiFactory.append(String.class, String.class, firstFactory);

    List<ModelLoaderFactory<? extends String, ? extends String>> removed =
        multiFactory.remove(String.class, String.class);
    assertThat(removed).containsExactly(firstFactory, other);
  }

  @Test
  public void remove_removesPreviouslyRegisteredFactories_withModelAndDataClasses() {
    appendFactoryFor(String.class, String.class);
    appendFactoryFor(String.class, String.class);

    multiFactory.remove(String.class, String.class);

    List<ModelLoader<String, ?>> modelLoaders = multiFactory.build(String.class);
    assertThat(modelLoaders).isEmpty();
  }

  @Test
  public void build_withModelClass_returnsMultipleModelLoaders_ofGivenModelAndDataClasses() {
    ModelLoader<String, String> otherLoader = appendFactoryFor(String.class, String.class);
    multiFactory.append(String.class, String.class, firstFactory);

    List<ModelLoader<String, ?>> modelLoaders = multiFactory.build(String.class);
    assertThat(modelLoaders).containsExactly(otherLoader, firstModelLoader);
  }

  @Test
  public void
      build_withModelClass_returnsMultipleModelLoaders_ofGivenModelClassWithDifferentDataClasses() {
    ModelLoader<String, Integer> otherLoader = appendFactoryFor(String.class, Integer.class);
    multiFactory.append(String.class, String.class, firstFactory);

    List<ModelLoader<String, ?>> modelLoaders = multiFactory.build(String.class);
    assertThat(modelLoaders).containsExactly(otherLoader, firstModelLoader);
  }

  @SuppressWarnings("TruthIncompatibleType")
  @Test
  public void build_withModelClass_excludesModelLoadersForOtherModelClasses() {
    multiFactory.append(String.class, String.class, firstFactory);
    List<ModelLoader<Integer, ?>> modelLoaders = multiFactory.build(Integer.class);
    assertThat(modelLoaders)
        .doesNotContain(
            /* expected: ModelLoader<Integer, ?>, actual: ModelLoader<String, String> */ firstModelLoader);
  }

  @Test
  public void
      build_withModelAndDataClasses_returnsMultipleModelLoaders_ofGivenModelAndDataClasses() {
    ModelLoader<String, String> otherLoader = appendFactoryFor(String.class, String.class);
    multiFactory.append(String.class, String.class, firstFactory);

    List<ModelLoader<String, String>> modelLoaders = buildModelLoaders(String.class, String.class);
    assertThat(modelLoaders).containsExactly(otherLoader, firstModelLoader);
  }

  @Test
  public void build_withModelAndDataClasses_excludesModelLoadersForOtherDataClasses() {
    multiFactory.append(String.class, String.class, firstFactory);

    assertThrows(
        NoModelLoaderAvailableException.class,
        new ThrowingRunnable() {
          @Override
          public void run() throws Throwable {
            multiFactory.build(String.class, Integer.class);
          }
        });
  }

  @Test
  public void build_withModelAndDataClasses_excludesModelLoadersForOtherModelClasses() {
    multiFactory.append(String.class, String.class, firstFactory);

    assertThrows(
        NoModelLoaderAvailableException.class,
        new ThrowingRunnable() {
          @Override
          public void run() throws Throwable {
            multiFactory.build(Integer.class, String.class);
          }
        });
  }

  @Test
  public void build_withModelClass_doesNotMatchSubclassesOfModelClass() {
    ModelLoader<String, Object> subclass = appendFactoryFor(String.class, Object.class);
    List<ModelLoader<Object, ?>> modelLoaders = multiFactory.build(Object.class);
    assertThat(modelLoaders).doesNotContain(subclass);
  }

  @Test
  public void build_withModelClass_matchesSuperclassesOfModelClass() {
    ModelLoader<Object, Object> superclass = appendFactoryFor(Object.class, Object.class);
    List<ModelLoader<String, ?>> modelLoaders = multiFactory.build(String.class);
    assertThat(modelLoaders).contains(superclass);
  }

  @Test
  public void build_withModelAndDataClass_doesNotMatchSubclassesOfModelClass() {
    appendFactoryFor(String.class, Object.class);

    assertThrows(
        NoModelLoaderAvailableException.class,
        new ThrowingRunnable() {
          @Override
          public void run() throws Throwable {
            multiFactory.build(Object.class, Object.class);
          }
        });
  }

  @Test
  public void build_withModelAndDataClass_doesNotMatchSubclassesOfDataClass() {
    appendFactoryFor(Object.class, String.class);
    assertThrows(
        NoModelLoaderAvailableException.class,
        new ThrowingRunnable() {
          @Override
          public void run() throws Throwable {
            multiFactory.build(Object.class, Object.class);
          }
        });
  }

  @Test
  public void build_withModelAndDataClass_doesMatchSuperclassesOfModelClass() {
    ModelLoader<Object, Object> firstSuperClass = appendFactoryFor(Object.class, Object.class);
    ModelLoader<Object, Object> secondSuperClass = appendFactoryFor(Object.class, Object.class);
    List<ModelLoader<String, Object>> modelLoaders = buildModelLoaders(String.class, Object.class);
    assertThat(modelLoaders).containsExactly(firstSuperClass, secondSuperClass);
  }

  @Test
  public void build_withModelAndDataClass_matchesSuperclassesOfDataClass() {
    ModelLoader<Object, Object> firstSuperClass = appendFactoryFor(Object.class, Object.class);
    ModelLoader<Object, Object> secondSuperClass = appendFactoryFor(Object.class, Object.class);
    List<ModelLoader<Object, String>> modelLoaders = buildModelLoaders(Object.class, String.class);
    assertThat(modelLoaders).containsExactly(firstSuperClass, secondSuperClass);
  }

  @Test
  public void build_withModelAndDataClass_matchesSuperclassOfModelAndDataClass() {
    ModelLoader<Object, Object> firstSuperclass = appendFactoryFor(Object.class, Object.class);
    ModelLoader<Object, Object> secondSuperclass = appendFactoryFor(Object.class, Object.class);
    List<ModelLoader<String, String>> modelLoaders = buildModelLoaders(String.class, String.class);
    assertThat(modelLoaders).containsExactly(firstSuperclass, secondSuperclass);
  }

  @Test
  public void build_respectsAppendOrder() {
    ModelLoader<String, String> first = appendFactoryFor(String.class, String.class);
    ModelLoader<String, String> second = appendFactoryFor(String.class, String.class);
    ModelLoader<String, String> third = appendFactoryFor(String.class, String.class);
    List<ModelLoader<String, String>> modelLoaders = buildModelLoaders(String.class, String.class);
    assertThat(modelLoaders).containsExactly(first, second, third).inOrder();
  }

  @Test
  public void build_respectsPrependOrder() {
    ModelLoader<String, String> first = prependFactoryFor(String.class, String.class);
    ModelLoader<String, String> second = prependFactoryFor(String.class, String.class);
    ModelLoader<String, String> third = prependFactoryFor(String.class, String.class);
    List<ModelLoader<String, String>> modelLoaders = buildModelLoaders(String.class, String.class);
    assertThat(modelLoaders).containsExactly(third, second, first).inOrder();
  }

  @Test
  public void
      build_withModelAndDataClasses_whenInnerNoModelLoaderExceptionCaught_preservesOuterGuard() {
    final AtomicInteger outerBuildCount = new AtomicInteger();
    final AtomicBoolean sawInnerMissingLoader = new AtomicBoolean();
    final AtomicBoolean sawEmptyRecursiveLoader = new AtomicBoolean();
    multiFactory.append(
        String.class,
        String.class,
        new ModelLoaderFactory<String, String>() {
          @NonNull
          @Override
          public ModelLoader<String, String> build(
              @NonNull MultiModelLoaderFactory multiFactory) {
            outerBuildCount.incrementAndGet();
            try {
              multiFactory.build(Integer.class, Integer.class);
            } catch (NoModelLoaderAvailableException expected) {
              sawInnerMissingLoader.set(true);
            }
            ModelLoader<String, String> recursive =
                multiFactory.build(String.class, String.class);
            sawEmptyRecursiveLoader.set(!recursive.handles("model"));
            return firstModelLoader;
          }

          @Override
          public void teardown() {}
        });

    ModelLoader<String, String> result = multiFactory.build(String.class, String.class);

    assertThat(result).isSameInstanceAs(firstModelLoader);
    assertThat(outerBuildCount.get()).isEqualTo(1);
    assertThat(sawInnerMissingLoader.get()).isTrue();
    assertThat(sawEmptyRecursiveLoader.get()).isTrue();
    assertThat(multiFactory.build(String.class, String.class)).isSameInstanceAs(firstModelLoader);
    assertThat(outerBuildCount.get()).isEqualTo(2);
  }

  @Test
  public void
      build_withModelAndDataClasses_whenInnerExceptionCaughtAndDelegateRecurses_avoidsOverflow() {
    final AtomicInteger outerBuildCount = new AtomicInteger();
    final AtomicInteger delegateBuildCount = new AtomicInteger();
    final AtomicBoolean sawInnerMissingLoader = new AtomicBoolean();
    final AtomicBoolean delegateSawEmptyOuter = new AtomicBoolean();

    multiFactory.append(
        String.class,
        String.class,
        new ModelLoaderFactory<String, String>() {
          @NonNull
          @Override
          public ModelLoader<String, String> build(
              @NonNull MultiModelLoaderFactory multiFactory) {
            outerBuildCount.incrementAndGet();
            try {
              multiFactory.build(Long.class, Long.class);
            } catch (NoModelLoaderAvailableException expected) {
              sawInnerMissingLoader.set(true);
            }
            multiFactory.build(Integer.class, String.class);
            return firstModelLoader;
          }

          @Override
          public void teardown() {}
        });
    multiFactory.append(
        Integer.class,
        String.class,
        new ModelLoaderFactory<Integer, String>() {
          @NonNull
          @Override
          public ModelLoader<Integer, String> build(
              @NonNull MultiModelLoaderFactory multiFactory) {
            delegateBuildCount.incrementAndGet();
            ModelLoader<String, String> cyclic = multiFactory.build(String.class, String.class);
            delegateSawEmptyOuter.set(!cyclic.handles("model"));
            @SuppressWarnings("unchecked")
            ModelLoader<Integer, String> loader = mock(ModelLoader.class);
            return loader;
          }

          @Override
          public void teardown() {}
        });

    ModelLoader<String, String> result = multiFactory.build(String.class, String.class);

    assertThat(result).isSameInstanceAs(firstModelLoader);
    assertThat(sawInnerMissingLoader.get()).isTrue();
    assertThat(outerBuildCount.get()).isEqualTo(1);
    assertThat(delegateBuildCount.get()).isEqualTo(1);
    assertThat(delegateSawEmptyOuter.get()).isTrue();
  }

  @Test
  public void build_withModelClass_whenInnerNoModelLoaderExceptionCaught_preservesOuterGuard() {
    final AtomicInteger outerBuildCount = new AtomicInteger();
    final AtomicBoolean sawInnerMissingLoader = new AtomicBoolean();
    final AtomicBoolean sawEmptyRecursiveList = new AtomicBoolean();

    multiFactory.append(
        String.class,
        String.class,
        new ModelLoaderFactory<String, String>() {
          @NonNull
          @Override
          public ModelLoader<String, String> build(
              @NonNull MultiModelLoaderFactory multiFactory) {
            outerBuildCount.incrementAndGet();
            try {
              multiFactory.build(Integer.class, Integer.class);
            } catch (NoModelLoaderAvailableException expected) {
              sawInnerMissingLoader.set(true);
            }
            sawEmptyRecursiveList.set(multiFactory.build(String.class).isEmpty());
            return firstModelLoader;
          }

          @Override
          public void teardown() {}
        });

    List<ModelLoader<String, ?>> result = multiFactory.build(String.class);

    assertThat(result).containsExactly(firstModelLoader);
    assertThat(outerBuildCount.get()).isEqualTo(1);
    assertThat(sawInnerMissingLoader.get()).isTrue();
    assertThat(sawEmptyRecursiveList.get()).isTrue();
  }

  @Test
  public void
      build_whenInnerFactoryThrowsRuntimeException_cleansUpOnlyInnerEntryAndPreservesOuterGuard() {
    final AtomicInteger outerBuildCount = new AtomicInteger();
    final AtomicInteger innerThrowCount = new AtomicInteger();
    final AtomicBoolean sawInnerFailure = new AtomicBoolean();
    final AtomicBoolean sawEmptyRecursiveLoader = new AtomicBoolean();

    multiFactory.append(
        String.class,
        String.class,
        new ModelLoaderFactory<String, String>() {
          @NonNull
          @Override
          public ModelLoader<String, String> build(
              @NonNull MultiModelLoaderFactory multiFactory) {
            outerBuildCount.incrementAndGet();
            try {
              multiFactory.build(Integer.class, Integer.class);
            } catch (IllegalStateException expected) {
              sawInnerFailure.set(true);
            }
            ModelLoader<String, String> recursive =
                multiFactory.build(String.class, String.class);
            sawEmptyRecursiveLoader.set(!recursive.handles("model"));
            return firstModelLoader;
          }

          @Override
          public void teardown() {}
        });
    multiFactory.append(
        Integer.class,
        Integer.class,
        new ModelLoaderFactory<Integer, Integer>() {
          @NonNull
          @Override
          public ModelLoader<Integer, Integer> build(
              @NonNull MultiModelLoaderFactory multiFactory) {
            innerThrowCount.incrementAndGet();
            throw new IllegalStateException("inner failure");
          }

          @Override
          public void teardown() {}
        });

    ModelLoader<String, String> result = multiFactory.build(String.class, String.class);

    assertThat(result).isSameInstanceAs(firstModelLoader);
    assertThat(outerBuildCount.get()).isEqualTo(1);
    assertThat(innerThrowCount.get()).isEqualTo(1);
    assertThat(sawInnerFailure.get()).isTrue();
    assertThat(sawEmptyRecursiveLoader.get()).isTrue();

    assertThrows(
        IllegalStateException.class,
        new ThrowingRunnable() {
          @Override
          public void run() {
            multiFactory.build(Integer.class, Integer.class);
          }
        });
    assertThat(innerThrowCount.get()).isEqualTo(2);
  }

  @Test
  public void
      build_withModelClass_whenInnerFactoryThrowsRuntimeException_cleansUpOnlyInnerEntry() {
    final AtomicInteger outerBuildCount = new AtomicInteger();
    final AtomicInteger innerThrowCount = new AtomicInteger();
    final AtomicBoolean sawInnerFailure = new AtomicBoolean();
    final AtomicBoolean sawEmptyRecursiveList = new AtomicBoolean();

    multiFactory.append(
        String.class,
        String.class,
        new ModelLoaderFactory<String, String>() {
          @NonNull
          @Override
          public ModelLoader<String, String> build(
              @NonNull MultiModelLoaderFactory multiFactory) {
            outerBuildCount.incrementAndGet();
            try {
              multiFactory.build(Integer.class);
            } catch (IllegalStateException expected) {
              sawInnerFailure.set(true);
            }
            sawEmptyRecursiveList.set(multiFactory.build(String.class).isEmpty());
            return firstModelLoader;
          }

          @Override
          public void teardown() {}
        });
    multiFactory.append(
        Integer.class,
        Integer.class,
        new ModelLoaderFactory<Integer, Integer>() {
          @NonNull
          @Override
          public ModelLoader<Integer, Integer> build(
              @NonNull MultiModelLoaderFactory multiFactory) {
            innerThrowCount.incrementAndGet();
            throw new IllegalStateException("inner failure");
          }

          @Override
          public void teardown() {}
        });

    List<ModelLoader<String, ?>> result = multiFactory.build(String.class);

    assertThat(result).containsExactly(firstModelLoader);
    assertThat(outerBuildCount.get()).isEqualTo(1);
    assertThat(innerThrowCount.get()).isEqualTo(1);
    assertThat(sawInnerFailure.get()).isTrue();
    assertThat(sawEmptyRecursiveList.get()).isTrue();

    assertThrows(
        IllegalStateException.class,
        new ThrowingRunnable() {
          @Override
          public void run() {
            multiFactory.build(Integer.class);
          }
        });
    assertThat(innerThrowCount.get()).isEqualTo(2);
  }

  @Test
  public void
      build_withSecondMatchingFactory_whenInnerThrows_skipsOuterButBuildsNonCyclicSibling() {
    final AtomicInteger outerBuildCount = new AtomicInteger();
    final AtomicInteger siblingBuildCount = new AtomicInteger();
    final AtomicBoolean sawInnerMissingLoader = new AtomicBoolean();
    final AtomicReference<ModelLoader<String, String>> recursiveResult = new AtomicReference<>();

    multiFactory.append(
        String.class,
        String.class,
        new ModelLoaderFactory<String, String>() {
          @NonNull
          @Override
          public ModelLoader<String, String> build(
              @NonNull MultiModelLoaderFactory multiFactory) {
            outerBuildCount.incrementAndGet();
            try {
              multiFactory.build(Long.class, Long.class);
            } catch (NoModelLoaderAvailableException expected) {
              sawInnerMissingLoader.set(true);
            }
            recursiveResult.set(multiFactory.build(String.class, String.class));
            return firstModelLoader;
          }

          @Override
          public void teardown() {}
        });
    multiFactory.append(
        String.class,
        String.class,
        new ModelLoaderFactory<String, String>() {
          @NonNull
          @Override
          public ModelLoader<String, String> build(
              @NonNull MultiModelLoaderFactory multiFactory) {
            siblingBuildCount.incrementAndGet();
            return secondModelLoader;
          }

          @Override
          public void teardown() {}
        });

    multiFactory.build(String.class, String.class);

    assertThat(sawInnerMissingLoader.get()).isTrue();
    assertThat(outerBuildCount.get()).isEqualTo(1);
    // Built once from outer's recursive build(String, String) and once from top-level loop.
    assertThat(siblingBuildCount.get()).isEqualTo(2);
    assertThat(recursiveResult.get()).isSameInstanceAs(secondModelLoader);
  }

  @Test
  public void multiFetcher_onFallbackRetries_reusesSinglePooledListAndPreservesAllExceptions() {
    TrackingThrowableListPool trackingPool = new TrackingThrowableListPool();
    IOException firstError = new IOException("first failed");
    IllegalStateException secondError = new IllegalStateException("second failed");
    RuntimeException thirdError = new RuntimeException("third failed");

    MultiModelLoader<String, String> multiLoader =
        new MultiModelLoader<>(
            Arrays.asList(
                failingModelLoader(firstError),
                failingModelLoader(secondError),
                failingModelLoader(thirdError)),
            trackingPool);

    ModelLoader.LoadData<String> loadData =
        multiLoader.buildLoadData("model", 10, 10, new Options());
    assertThat(loadData).isNotNull();

    final AtomicReference<Exception> failedException = new AtomicReference<>();
    loadData.fetcher.loadData(
        Priority.NORMAL,
        new DataFetcher.DataCallback<String>() {
          @Override
          public void onDataReady(@Nullable String data) {
            throw new AssertionError("Expected failure");
          }

          @Override
          public void onLoadFailed(@NonNull Exception e) {
            failedException.set(e);
          }
        });

    assertThat(failedException.get()).isInstanceOf(GlideException.class);
    GlideException glideException = (GlideException) failedException.get();
    assertThat(glideException.getCauses())
        .<Throwable>containsExactly(firstError, secondError, thirdError)
        .inOrder();
    assertThat(trackingPool.acquireCount.get()).isEqualTo(1);
    assertThat(trackingPool.releaseCount.get()).isEqualTo(0);

    loadData.fetcher.cleanup();
    assertThat(trackingPool.acquireCount.get()).isEqualTo(1);
    assertThat(trackingPool.releaseCount.get()).isEqualTo(1);
    assertThat(trackingPool.outstandingLists).isEmpty();
  }

  @Test
  public void multiFetcher_whenEarlierFailsAndLastReturnsNull_preservesEarlierExceptions() {
    TrackingThrowableListPool trackingPool = new TrackingThrowableListPool();
    IOException firstError = new IOException("first failed");

    MultiModelLoader<String, String> multiLoader =
        new MultiModelLoader<>(
            Arrays.asList(failingModelLoader(firstError), readyModelLoader(/* result= */ null)),
            trackingPool);

    ModelLoader.LoadData<String> loadData =
        multiLoader.buildLoadData("model", 10, 10, new Options());
    assertThat(loadData).isNotNull();

    final AtomicReference<Exception> failedException = new AtomicReference<>();
    loadData.fetcher.loadData(
        Priority.NORMAL,
        new DataFetcher.DataCallback<String>() {
          @Override
          public void onDataReady(@Nullable String data) {
            throw new AssertionError("Expected failure");
          }

          @Override
          public void onLoadFailed(@NonNull Exception e) {
            failedException.set(e);
          }
        });

    assertThat(failedException.get()).isInstanceOf(GlideException.class);
    GlideException glideException = (GlideException) failedException.get();
    assertThat(glideException.getCauses()).<Throwable>containsExactly(firstError);
    loadData.fetcher.cleanup();
    assertThat(trackingPool.acquireCount.get()).isEqualTo(1);
    assertThat(trackingPool.releaseCount.get()).isEqualTo(1);
    assertThat(trackingPool.outstandingLists).isEmpty();
  }

  @Test
  public void multiFetcher_whenFirstSucceedsOrAllReturnNull_avoidsPoolAcquireAndRelease() {
    TrackingThrowableListPool trackingPool = new TrackingThrowableListPool();

    MultiModelLoader<String, String> successLoader =
        new MultiModelLoader<>(
            Arrays.asList(readyModelLoader("ok"), failingModelLoader(new IOException("unused"))),
            trackingPool);
    ModelLoader.LoadData<String> successLoadData =
        successLoader.buildLoadData("model", 10, 10, new Options());
    assertThat(successLoadData).isNotNull();
    final AtomicReference<String> readyValue = new AtomicReference<>();
    successLoadData.fetcher.loadData(
        Priority.NORMAL,
        new DataFetcher.DataCallback<String>() {
          @Override
          public void onDataReady(@Nullable String data) {
            readyValue.set(data);
          }

          @Override
          public void onLoadFailed(@NonNull Exception e) {
            throw new AssertionError("Unexpected failure", e);
          }
        });
    successLoadData.fetcher.cleanup();
    assertThat(readyValue.get()).isEqualTo("ok");
    assertThat(trackingPool.acquireCount.get()).isEqualTo(0);
    assertThat(trackingPool.releaseCount.get()).isEqualTo(0);

    MultiModelLoader<String, String> nullLoader =
        new MultiModelLoader<>(
            Arrays.asList(
                readyModelLoader(/* result= */ null), readyModelLoader(/* result= */ null)),
            trackingPool);
    ModelLoader.LoadData<String> nullLoadData =
        nullLoader.buildLoadData("model", 10, 10, new Options());
    assertThat(nullLoadData).isNotNull();
    final AtomicReference<Exception> failedException = new AtomicReference<>();
    nullLoadData.fetcher.loadData(
        Priority.NORMAL,
        new DataFetcher.DataCallback<String>() {
          @Override
          public void onDataReady(@Nullable String data) {
            throw new AssertionError("Expected failure");
          }

          @Override
          public void onLoadFailed(@NonNull Exception e) {
            failedException.set(e);
          }
        });
    nullLoadData.fetcher.cleanup();
    assertThat(failedException.get()).isInstanceOf(GlideException.class);
    assertThat(((GlideException) failedException.get()).getCauses()).isEmpty();
    assertThat(trackingPool.acquireCount.get()).isEqualTo(0);
    assertThat(trackingPool.releaseCount.get()).isEqualTo(0);
  }

  private static ModelLoader<String, String> failingModelLoader(final Exception error) {
    return new ModelLoader<String, String>() {
      @Override
      public LoadData<String> buildLoadData(
          @NonNull String model, int width, int height, @NonNull Options options) {
        Key key = new ObjectKey(model);
        return new LoadData<>(
            key,
            new DataFetcher<String>() {
              @Override
              public void loadData(
                  @NonNull Priority priority, @NonNull DataCallback<? super String> callback) {
                callback.onLoadFailed(error);
              }

              @Override
              public void cleanup() {}

              @Override
              public void cancel() {}

              @NonNull
              @Override
              public Class<String> getDataClass() {
                return String.class;
              }

              @NonNull
              @Override
              public DataSource getDataSource() {
                return DataSource.LOCAL;
              }
            });
      }

      @Override
      public boolean handles(@NonNull String model) {
        return true;
      }
    };
  }

  private static ModelLoader<String, String> readyModelLoader(@Nullable final String result) {
    return new ModelLoader<String, String>() {
      @Override
      public LoadData<String> buildLoadData(
          @NonNull String model, int width, int height, @NonNull Options options) {
        Key key = new ObjectKey(model);
        return new LoadData<>(
            key,
            new DataFetcher<String>() {
              @Override
              public void loadData(
                  @NonNull Priority priority, @NonNull DataCallback<? super String> callback) {
                callback.onDataReady(result);
              }

              @Override
              public void cleanup() {}

              @Override
              public void cancel() {}

              @NonNull
              @Override
              public Class<String> getDataClass() {
                return String.class;
              }

              @NonNull
              @Override
              public DataSource getDataSource() {
                return DataSource.LOCAL;
              }
            });
      }

      @Override
      public boolean handles(@NonNull String model) {
        return true;
      }
    };
  }

  private static final class TrackingThrowableListPool implements GlidePool<List<Throwable>> {
    private final GlidePool<List<Throwable>> delegate = FactoryPools.threadSafeGlideList();
    final AtomicInteger acquireCount = new AtomicInteger();
    final AtomicInteger releaseCount = new AtomicInteger();
    final Set<List<Throwable>> outstandingLists =
        Collections.newSetFromMap(new IdentityHashMap<List<Throwable>, Boolean>());

    @Override
    public List<Throwable> acquire() {
      acquireCount.incrementAndGet();
      List<Throwable> list = delegate.acquire();
      outstandingLists.add(list);
      return list;
    }

    @Override
    public boolean release(@NonNull List<Throwable> instance) {
      releaseCount.incrementAndGet();
      outstandingLists.remove(instance);
      return delegate.release(instance);
    }
  }

  private <X, Y> List<ModelLoader<X, Y>> buildModelLoaders(
      Class<X> modelClass, Class<Y> dataClass) {
    ArgumentCaptor<List<ModelLoader<X, Y>>> captor = Util.cast(ArgumentCaptor.forClass(List.class));
    multiFactory.build(modelClass, dataClass);
    verify(multiModelLoaderFactory).build(captor.capture(), eq(throwableListPool));

    List<ModelLoader<X, Y>> captured = captor.getValue();
    List<ModelLoader<X, Y>> result = new ArrayList<>(captured.size());
    result.addAll(captured);
    return result;
  }

  private <X, Y> ModelLoader<X, Y> appendFactoryFor(Class<X> modelClass, Class<Y> dataClass) {
    return registerFactoryFor(modelClass, dataClass, true /*append*/);
  }

  private <X, Y> ModelLoader<X, Y> prependFactoryFor(Class<X> modelClass, Class<Y> dataClass) {
    return registerFactoryFor(modelClass, dataClass, false /*append*/);
  }

  private <X, Y> ModelLoader<X, Y> registerFactoryFor(
      Class<X> modelClass, Class<Y> dataClass, boolean append) {
    ModelLoaderFactory<X, Y> factory = mockFactory();
    @SuppressWarnings("unchecked")
    ModelLoader<X, Y> loader = mock(ModelLoader.class);
    when(factory.build(eq(multiFactory))).thenReturn(loader);
    if (append) {
      multiFactory.append(modelClass, dataClass, factory);
    } else {
      multiFactory.prepend(modelClass, dataClass, factory);
    }
    return loader;
  }

  @SuppressWarnings("unchecked")
  private static <X, Y> ModelLoaderFactory<X, Y> mockFactory() {
    return mock(ModelLoaderFactory.class);
  }
}
