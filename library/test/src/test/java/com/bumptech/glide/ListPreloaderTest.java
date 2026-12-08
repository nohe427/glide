package com.bumptech.glide;

import static com.bumptech.glide.tests.Util.cast;
import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.bumptech.glide.request.target.SizeReadyCallback;
import com.bumptech.glide.request.target.Target;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.mockito.verification.VerificationMode;

@RunWith(JUnit4.class)
public class ListPreloaderTest {

  @Mock private RequestBuilder<Object> request;
  @Mock private RequestManager requestManager;

  @Before
  public void setUp() {
    MockitoAnnotations.initMocks(this);
  }

  @Test
  public void getItemsIsCalledIncreasing() {
    final AtomicBoolean called = new AtomicBoolean(false);
    final AtomicInteger calledCount = new AtomicInteger();

    ListPreloaderAdapter preloaderAdapter =
        new ListPreloaderAdapter() {
          @NonNull
          @Override
          public List<Object> getPreloadItems(int position) {
            called.set(true);
            final int count = calledCount.getAndIncrement();
            assertEquals(11 + count, position);
            return super.getPreloadItems(position);
          }
        };
    ListPreloader<Object> preloader =
        new ListPreloader<>(requestManager, preloaderAdapter, preloaderAdapter, 10);
    preloader.onScroll(null, 1, 10, 30);
    assertEquals(10, calledCount.get());
  }

  @Test
  public void getItemsIsCalledInOrderIncreasing() {
    final int toPreload = 10;
    final List<Object> objects = new ArrayList<>();
    for (int i = 0; i < toPreload; i++) {
      objects.add(i);
    }

    ListPreloaderAdapter preloaderAdapter =
        new ListPreloaderAdapter() {
          private int expectedPosition;

          @Override
          public int[] getPreloadSize(@NonNull Object item, int adapterPosition, int itemPosition) {
            return new int[] {10, 10};
          }

          @NonNull
          @Override
          public List<Object> getPreloadItems(int position) {
            return objects.subList(position - 11, position + 1 - 11);
          }

          @Nullable
          @Override
          @SuppressWarnings("unchecked")
          public RequestBuilder<Object> getPreloadRequestBuilder(@NonNull Object item) {
            assertEquals(objects.get(expectedPosition), item);
            expectedPosition++;
            return mock(RequestBuilder.class);
          }
        };
    ListPreloader<Object> preloader =
        new ListPreloader<>(requestManager, preloaderAdapter, preloaderAdapter, toPreload);
    preloader.onScroll(null, 1, 10, 20);
  }

  @Test
  public void getItemsIsCalledDecreasing() {
    final AtomicBoolean called = new AtomicBoolean(false);
    final AtomicInteger calledCount = new AtomicInteger();
    ListPreloaderAdapter preloaderAdapter =
        new ListPreloaderAdapter() {
          @NonNull
          @Override
          public List<Object> getPreloadItems(int position) {
            // Ignore the preload caused from us starting at the end
            if (position >= 40) {
              return Collections.emptyList();
            }
            final int count = calledCount.getAndIncrement();
            called.set(true);
            assertEquals(28 - count, position);
            return super.getPreloadItems(position);
          }
        };
    ListPreloader<Object> preloader =
        new ListPreloader<>(requestManager, preloaderAdapter, preloaderAdapter, 10);
    preloader.onScroll(null, 30, 10, 40);
    preloader.onScroll(null, 29, 10, 40);
    assertTrue(called.get());
  }

  @Test
  public void getItemsIsCalledInOrderDecreasing() {
    final int toPreload = 10;
    final List<Object> objects = new ArrayList<>();
    for (int i = 0; i < toPreload; i++) {
      objects.add(new Object());
    }

    ListPreloaderAdapter preloaderAdapter =
        new ListPreloaderAdapter() {
          private int expectedPosition = toPreload - 1;

          @Override
          public int[] getPreloadSize(@NonNull Object item, int adapterPosition, int itemPosition) {
            return new int[] {10, 10};
          }

          @NonNull
          @Override
          public List<Object> getPreloadItems(int position) {
            if (position == 40) {
              return Collections.emptyList();
            }
            return objects.subList(position, position + 1);
          }

          @Nullable
          @Override
          @SuppressWarnings("unchecked")
          public RequestBuilder<Object> getPreloadRequestBuilder(@NonNull Object item) {
            assertEquals(objects.get(expectedPosition), item);
            expectedPosition--;
            return mock(RequestBuilder.class);
          }
        };
    ListPreloader<Object> preloader =
        new ListPreloader<>(requestManager, preloaderAdapter, preloaderAdapter, toPreload);
    preloader.onScroll(null, 30, 10, 10);
    preloader.onScroll(null, 29, 10, 10);
  }

  @Test
  public void getItemsIsNeverCalledWithEndGreaterThanTotalItems() {
    final AtomicBoolean called = new AtomicBoolean(false);
    final AtomicInteger calledCount = new AtomicInteger();
    ListPreloaderAdapter preloaderAdapter =
        new ListPreloaderAdapter() {
          @NonNull
          @Override
          public List<Object> getPreloadItems(int position) {
            called.set(true);
            final int count = calledCount.getAndIncrement();
            assertEquals(26 + count, position);
            return super.getPreloadItems(position);
          }
        };
    ListPreloader<Object> preloader =
        new ListPreloader<>(requestManager, preloaderAdapter, preloaderAdapter, 10);
    preloader.onScroll(null, 16, 10, 30);
    assertTrue(called.get());
  }

  @Test
  public void getItemsIsNeverCalledWithStartLessThanZero() {
    final AtomicBoolean called = new AtomicBoolean(false);
    final AtomicInteger calledCount = new AtomicInteger();
    ListPreloaderAdapter preloaderAdapter =
        new ListPreloaderAdapter() {
          @NonNull
          @Override
          public List<Object> getPreloadItems(int position) {
            if (position >= 17) {
              return Collections.emptyList();
            }
            called.set(true);
            final int count = calledCount.getAndIncrement();
            assertEquals(5 - count, position);
            return super.getPreloadItems(position);
          }
        };

    ListPreloader<Object> preloader =
        new ListPreloader<>(requestManager, preloaderAdapter, preloaderAdapter, 10);
    preloader.onScroll(null, 7, 10, 30);
    preloader.onScroll(null, 6, 10, 30);
    assertTrue(called.get());
  }

  @Test
  public void dontPreloadItemsRepeatedlyWhileIncreasing() {
    final AtomicInteger called = new AtomicInteger();
    ListPreloaderAdapter preloaderAdapter =
        new ListPreloaderAdapter() {
          @NonNull
          @Override
          public List<Object> getPreloadItems(int position) {
            final int current = called.getAndIncrement();
            assertEquals(11 + current, position);
            return super.getPreloadItems(position);
          }
        };

    ListPreloader<Object> preloader =
        new ListPreloader<>(requestManager, preloaderAdapter, preloaderAdapter, 10);
    preloader.onScroll(null, 1, 10, 30);
    preloader.onScroll(null, 4, 10, 30);

    assertEquals(13, called.get());
  }

  @Test
  public void dontPreloadItemsRepeatedlyWhileDecreasing() {
    final AtomicInteger called = new AtomicInteger();
    ListPreloaderAdapter preloaderAdapter =
        new ListPreloaderAdapter() {
          @NonNull
          @Override
          public List<Object> getPreloadItems(int position) {
            if (position >= 20) {
              return Collections.emptyList();
            }
            final int current = called.getAndIncrement();
            assertEquals(19 - current, position);
            return super.getPreloadItems(position);
          }
        };

    ListPreloader<Object> preloader =
        new ListPreloader<>(requestManager, preloaderAdapter, preloaderAdapter, 10);
    preloader.onScroll(null, 21, 10, 30);
    preloader.onScroll(null, 20, 10, 30);
    preloader.onScroll(null, 17, 10, 30);
    assertEquals(13, called.get());
  }

  @Test
  public void multipleItemsForPositionIncreasing() {
    final List<Object> objects = new ArrayList<>();
    objects.add(new Object());
    objects.add(new Object());
    ListPreloaderAdapter preloaderAdapter =
        new ListPreloaderAdapter() {
          private int expectedPosition = (1 + 10) * 2;

          @NonNull
          @Override
          public List<Object> getPreloadItems(int position) {
            return objects;
          }

          @Override
          public int[] getPreloadSize(@NonNull Object item, int adapterPosition, int itemPosition) {
            assertEquals(expectedPosition / 2, adapterPosition);
            assertEquals(expectedPosition % 2, itemPosition);
            expectedPosition++;
            return itemPosition == 0 ? new int[] {10, 11} : new int[] {20, 21};
          }

          @Nullable
          @Override
          public RequestBuilder<Object> getPreloadRequestBuilder(@NonNull Object item) {
            return request;
          }
        };
    ListPreloader<Object> preloader =
        new ListPreloader<>(requestManager, preloaderAdapter, preloaderAdapter, 10);
    Iterable<Integer> expected = Arrays.asList(10, 11, 20, 21, 10, 11, 20, 21);

    preloader.onScroll(null, 1, 10, 1 + 10 + 2);

    List<Integer> allValues = getTargetsSizes(request, times(4));
    assertEquals(expected, allValues);
  }

  @Test
  public void multipleItemsForPositionDecreasing() {
    final List<Object> objects = new ArrayList<>();
    objects.add(new Object());
    objects.add(new Object());
    ListPreloaderAdapter preloaderAdapter =
        new ListPreloaderAdapter() {
          private int expectedPosition = objects.size() * 2 - 1;

          @NonNull
          @Override
          public List<Object> getPreloadItems(int position) {
            return objects;
          }

          @Override
          public int[] getPreloadSize(@NonNull Object item, int adapterPosition, int itemPosition) {
            assertEquals(expectedPosition / 2, adapterPosition);
            assertEquals(expectedPosition % 2, itemPosition);
            expectedPosition--;
            return itemPosition == 0 ? new int[] {10, 11} : new int[] {20, 21};
          }

          @Nullable
          @Override
          public RequestBuilder<Object> getPreloadRequestBuilder(@NonNull Object item) {
            return request;
          }
        };
    ListPreloader<Object> preloader =
        new ListPreloader<>(requestManager, preloaderAdapter, preloaderAdapter, 10);
    Iterable<Integer> expected = Arrays.asList(20, 21, 10, 11, 20, 21, 10, 11);

    preloader.onScroll(null, 3, 2, 3 + 2);
    preloader.onScroll(null, 2, 2, 3 + 2);

    List<Integer> allValues = getTargetsSizes(request, times(4));
    assertEquals(expected, allValues);
  }

  private <Resource> List<Integer> getTargetsSizes(
      RequestBuilder<Resource> requestBuilder, VerificationMode mode) {
    ArgumentCaptor<Integer> integerArgumentCaptor = ArgumentCaptor.forClass(Integer.class);
    ArgumentCaptor<Target<Resource>> targetArgumentCaptor =
        cast(ArgumentCaptor.forClass(Target.class));
    SizeReadyCallback cb = mock(SizeReadyCallback.class);
    verify(requestBuilder, mode).into(targetArgumentCaptor.capture());
    for (Target<Resource> target : targetArgumentCaptor.getAllValues()) {
      target.getSize(cb);
    }
    verify(cb, mode).onSizeReady(integerArgumentCaptor.capture(), integerArgumentCaptor.capture());
    return integerArgumentCaptor.getAllValues();
  }

  // It's safe to ignore the return value of containsAllIn.
  @SuppressWarnings("ResultOfMethodCallIgnored")
  @Test
  public void itemsArePreloadedWithGlide() {
    final List<Object> objects = new ArrayList<>();
    objects.add(new Object());
    objects.add(new Object());
    final HashSet<Object> loadedObjects = new HashSet<>();
    ListPreloaderAdapter preloaderAdapter =
        new ListPreloaderAdapter() {
          @NonNull
          @Override
          public List<Object> getPreloadItems(int position) {
            return objects.subList(position - 11, position - 10);
          }

          @Nullable
          @Override
          public RequestBuilder<Object> getPreloadRequestBuilder(@NonNull Object item) {
            loadedObjects.add(item);
            return super.getPreloadRequestBuilder(item);
          }
        };
    ListPreloader<Object> preloader =
        new ListPreloader<>(requestManager, preloaderAdapter, preloaderAdapter, 10);

    preloader.onScroll(null, 1, 10, 13);
    assertThat(loadedObjects).containsAtLeastElementsIn(objects);
  }

  @Test
  public void constructor_negativeMaxPreload_throwsIllegalArgumentException() {
    ListPreloaderAdapter adapter = new ListPreloaderAdapter();
    assertThrows(
        IllegalArgumentException.class,
        () -> new ListPreloader<>(requestManager, adapter, adapter, -1));
    assertThrows(
        IllegalArgumentException.class,
        () -> new ListPreloader<>(requestManager, adapter, adapter, -5));
  }

  @Test
  public void constructor_zeroMaxPreload_doesNotCrashOrPreload() {
    final List<Integer> requestedPositions = new ArrayList<>();
    ListPreloaderAdapter adapter =
        new ListPreloaderAdapter() {
          @NonNull
          @Override
          public List<Object> getPreloadItems(int position) {
            requestedPositions.add(position);
            return Collections.singletonList(new Object());
          }
        };
    ListPreloader<Object> preloader = new ListPreloader<>(requestManager, adapter, adapter, 0);

    preloader.onScroll(null, 0, 5, 20);
    preloader.onScroll(null, 3, 5, 20);
    preloader.onScroll(null, 1, 5, 20);

    assertThat(requestedPositions).isEmpty();
    verify(requestManager, never()).clear(any(Target.class));
  }

  @Test
  public void onScroll_negativeTotalCount_clampsToZeroAndRecoversOnPositiveCount() {
    final List<Integer> requestedPositions = new ArrayList<>();
    ListPreloaderAdapter adapter =
        new ListPreloaderAdapter() {
          @NonNull
          @Override
          public List<Object> getPreloadItems(int position) {
            requestedPositions.add(position);
            return Collections.singletonList(new Object());
          }

          @Nullable
          @Override
          public RequestBuilder<Object> getPreloadRequestBuilder(@NonNull Object item) {
            return request;
          }
        };
    ListPreloader<Object> preloader = new ListPreloader<>(requestManager, adapter, adapter, 4);

    preloader.onScroll(null, 0, 3, -5);
    assertThat(requestedPositions).isEmpty();

    preloader.onScroll(null, 0, 3, 10);
    assertThat(requestedPositions).containsExactly(3, 4, 5, 6).inOrder();
    requestedPositions.clear();

    preloader.onScroll(null, 0, 3, -1);
    verify(requestManager, times(4)).clear(any(Target.class));

    preloader.onScroll(null, 0, 3, 10);
    assertThat(requestedPositions).containsExactly(3, 4, 5, 6).inOrder();
  }

  @Test
  public void onScroll_paginationGrowthAtFixedFirstVisible_preloadsNewItems() {
    final List<Integer> requestedPositions = new ArrayList<>();
    ListPreloaderAdapter adapter =
        new ListPreloaderAdapter() {
          @NonNull
          @Override
          public List<Object> getPreloadItems(int position) {
            requestedPositions.add(position);
            return Collections.singletonList(new Object());
          }
        };
    ListPreloader<Object> preloader = new ListPreloader<>(requestManager, adapter, adapter, 5);

    preloader.onScroll(null, 0, 3, 5);
    assertThat(requestedPositions).containsExactly(3, 4).inOrder();
    requestedPositions.clear();

    preloader.onScroll(null, 0, 3, 15);
    assertThat(requestedPositions).containsExactly(5, 6, 7).inOrder();
    requestedPositions.clear();

    preloader.onScroll(null, 0, 3, 25);
    assertThat(requestedPositions).isEmpty();
  }

  @Test
  public void onScroll_visibleCountGrowthAtFixedFirstVisible_preloadsExtendedWindow() {
    final List<Integer> requestedPositions = new ArrayList<>();
    ListPreloaderAdapter adapter =
        new ListPreloaderAdapter() {
          @NonNull
          @Override
          public List<Object> getPreloadItems(int position) {
            requestedPositions.add(position);
            return Collections.singletonList(new Object());
          }
        };
    ListPreloader<Object> preloader = new ListPreloader<>(requestManager, adapter, adapter, 4);

    preloader.onScroll(null, 0, 2, 20);
    assertThat(requestedPositions).containsExactly(2, 3, 4, 5).inOrder();
    requestedPositions.clear();

    preloader.onScroll(null, 0, 5, 20);
    assertThat(requestedPositions).containsExactly(6, 7, 8).inOrder();
  }

  @Test
  public void onScroll_visibleCountShrinkThenScrollForward_doesNotCorruptRange() {
    final List<Integer> requestedPositions = new ArrayList<>();
    ListPreloaderAdapter adapter =
        new ListPreloaderAdapter() {
          @NonNull
          @Override
          public List<Object> getPreloadItems(int position) {
            requestedPositions.add(position);
            return Collections.singletonList(new Object());
          }
        };
    ListPreloader<Object> preloader = new ListPreloader<>(requestManager, adapter, adapter, 4);

    preloader.onScroll(null, 0, 5, 20);
    assertThat(requestedPositions).containsExactly(5, 6, 7, 8).inOrder();
    requestedPositions.clear();

    preloader.onScroll(null, 0, 2, 20);
    assertThat(requestedPositions).isEmpty();

    preloader.onScroll(null, 1, 5, 20);
    assertThat(requestedPositions).containsExactly(9).inOrder();
  }

  @Test
  public void onScroll_adapterShrinksMidScroll_cancelsOutOfBoundsAndResyncsWhenRegrown() {
    final List<Integer> requestedPositions = new ArrayList<>();
    ListPreloaderAdapter adapter =
        new ListPreloaderAdapter() {
          @NonNull
          @Override
          public List<Object> getPreloadItems(int position) {
            requestedPositions.add(position);
            return Collections.singletonList(new Object());
          }

          @Nullable
          @Override
          public RequestBuilder<Object> getPreloadRequestBuilder(@NonNull Object item) {
            return request;
          }
        };
    ListPreloader<Object> preloader = new ListPreloader<>(requestManager, adapter, adapter, 4);

    preloader.onScroll(null, 0, 3, 20);
    assertThat(requestedPositions).containsExactly(3, 4, 5, 6).inOrder();
    requestedPositions.clear();

    // Shrink from 20 to 5: positions 5 and 6 are out of bounds and must be cancelled.
    preloader.onScroll(null, 0, 3, 5);
    verify(requestManager, times(2)).clear(any(Target.class));
    assertThat(requestedPositions).isEmpty();

    // Regrow from 5 to 12 at fixed firstVisible=0: positions 5 and 6 must preload again.
    preloader.onScroll(null, 0, 3, 12);
    assertThat(requestedPositions).containsExactly(5, 6).inOrder();
  }

  @Test
  public void onScroll_adapterShrinksToZeroThenReloads_restartsPreloading() {
    final List<Integer> requestedPositions = new ArrayList<>();
    ListPreloaderAdapter adapter =
        new ListPreloaderAdapter() {
          @NonNull
          @Override
          public List<Object> getPreloadItems(int position) {
            requestedPositions.add(position);
            return Collections.singletonList(new Object());
          }

          @Nullable
          @Override
          public RequestBuilder<Object> getPreloadRequestBuilder(@NonNull Object item) {
            return request;
          }
        };
    ListPreloader<Object> preloader = new ListPreloader<>(requestManager, adapter, adapter, 4);

    preloader.onScroll(null, 0, 3, 20);
    assertThat(requestedPositions).containsExactly(3, 4, 5, 6).inOrder();
    requestedPositions.clear();

    preloader.onScroll(null, 0, 0, 0);
    verify(requestManager, times(4)).clear(any(Target.class));

    preloader.onScroll(null, 0, 3, 20);
    assertThat(requestedPositions).containsExactly(3, 4, 5, 6).inOrder();
  }

  @Test
  public void onScroll_adapterShrinksMidScrollThenScrollsBack_preloadsValidBackwardRange() {
    final List<Integer> requestedPositions = new ArrayList<>();
    ListPreloaderAdapter adapter =
        new ListPreloaderAdapter() {
          @NonNull
          @Override
          public List<Object> getPreloadItems(int position) {
            requestedPositions.add(position);
            return Collections.singletonList(new Object());
          }
        };
    ListPreloader<Object> preloader = new ListPreloader<>(requestManager, adapter, adapter, 4);

    preloader.onScroll(null, 10, 3, 20);
    assertThat(requestedPositions).containsExactly(13, 14, 15, 16).inOrder();
    requestedPositions.clear();

    preloader.onScroll(null, 10, 3, 12);
    assertThat(requestedPositions).isEmpty();

    preloader.onScroll(null, 7, 3, 12);
    assertThat(requestedPositions).containsExactly(6, 5, 4, 3).inOrder();
  }

  @Test
  public void onScroll_multipleItemsPerPositionExceedingMaxPreload_usesDistinctTargetsInWindow() {
    final List<Object> threeItems = Arrays.asList(new Object(), new Object(), new Object());
    ListPreloaderAdapter adapter =
        new ListPreloaderAdapter() {
          @NonNull
          @Override
          public List<Object> getPreloadItems(int position) {
            return threeItems;
          }

          @Nullable
          @Override
          public RequestBuilder<Object> getPreloadRequestBuilder(@NonNull Object item) {
            return request;
          }
        };
    // maxPreload=2 with 3 items per position => 6 requests in a single [2, 4) window.
    ListPreloader<Object> preloader = new ListPreloader<>(requestManager, adapter, adapter, 2);

    preloader.onScroll(null, 0, 2, 10);

    ArgumentCaptor<Target<Object>> targetCaptor = cast(ArgumentCaptor.forClass(Target.class));
    verify(request, times(6)).into(targetCaptor.capture());
    verify(requestManager, never()).clear(any(Target.class));
    Set<Target<Object>> uniqueBatchTargets =
        Collections.newSetFromMap(new IdentityHashMap<Target<Object>, Boolean>());
    uniqueBatchTargets.addAll(targetCaptor.getAllValues());
    assertEquals(6, uniqueBatchTargets.size());

    // Scroll forward by 1: position 2 leaves the [3, 5) window; position 4 (3 items) reuses
    // position 2's 3 targets rather than cancelling position 3's targets.
    List<Target<Object>> pos2Targets = new ArrayList<>(targetCaptor.getAllValues().subList(0, 3));
    List<Target<Object>> pos3Targets = new ArrayList<>(targetCaptor.getAllValues().subList(3, 6));
    preloader.onScroll(null, 1, 2, 10);

    verify(request, times(9)).into(targetCaptor.capture());
    List<Target<Object>> pos4Targets =
        targetCaptor.getAllValues().subList(targetCaptor.getAllValues().size() - 3, 15);
    for (Target<Object> target : pos4Targets) {
      assertThat(pos2Targets).contains(target);
      assertThat(pos3Targets).doesNotContain(target);
    }
  }

  @Test
  public void onScroll_multipleItemsPerPositionDecreasing_usesDistinctTargetsInWindow() {
    final List<Object> threeItems = Arrays.asList(new Object(), new Object(), new Object());
    ListPreloaderAdapter adapter =
        new ListPreloaderAdapter() {
          @NonNull
          @Override
          public List<Object> getPreloadItems(int position) {
            return threeItems;
          }

          @Nullable
          @Override
          public RequestBuilder<Object> getPreloadRequestBuilder(@NonNull Object item) {
            return request;
          }
        };
    ListPreloader<Object> preloader = new ListPreloader<>(requestManager, adapter, adapter, 2);

    preloader.onScroll(null, 8, 2, 10);
    preloader.onScroll(null, 6, 2, 10);

    ArgumentCaptor<Target<Object>> targetCaptor = cast(ArgumentCaptor.forClass(Target.class));
    verify(request, times(6)).into(targetCaptor.capture());
    Set<Target<Object>> uniqueTargets =
        Collections.newSetFromMap(new IdentityHashMap<Target<Object>, Boolean>());
    uniqueTargets.addAll(targetCaptor.getAllValues());
    assertEquals(6, uniqueTargets.size());
  }

  @Test
  public void onScroll_negativeFirstVisible_cancelsActiveAndDoesNotPreloadNegativePositions() {
    final List<Integer> requestedPositions = new ArrayList<>();
    ListPreloaderAdapter adapter =
        new ListPreloaderAdapter() {
          @NonNull
          @Override
          public List<Object> getPreloadItems(int position) {
            requestedPositions.add(position);
            return Collections.singletonList(new Object());
          }

          @Nullable
          @Override
          public RequestBuilder<Object> getPreloadRequestBuilder(@NonNull Object item) {
            return request;
          }
        };
    ListPreloader<Object> preloader = new ListPreloader<>(requestManager, adapter, adapter, 4);

    preloader.onScroll(null, -1, 0, 20);
    assertThat(requestedPositions).isEmpty();

    preloader.onScroll(null, 5, 3, 20);
    assertThat(requestedPositions).containsExactly(8, 9, 10, 11).inOrder();
    requestedPositions.clear();

    preloader.onScroll(null, -1, 0, 20);
    verify(requestManager, times(4)).clear(any(Target.class));

    preloader.onScroll(null, 0, 3, 20);
    assertThat(requestedPositions).containsExactly(3, 4, 5, 6).inOrder();
  }

  @Test
  public void onScroll_burstMultiItemRowFollowedBySingleItemRows_trimsExcessTargets() {
    final List<Object> sixItems =
        Arrays.asList(
            new Object(), new Object(), new Object(), new Object(), new Object(), new Object());
    final List<Object> oneItem = Collections.singletonList(new Object());
    ListPreloaderAdapter adapter =
        new ListPreloaderAdapter() {
          @NonNull
          @Override
          public List<Object> getPreloadItems(int position) {
            return position == 2 ? sixItems : oneItem;
          }

          @Nullable
          @Override
          public RequestBuilder<Object> getPreloadRequestBuilder(@NonNull Object item) {
            return request;
          }
        };
    // maxPreload=2 => baseCapacity=3; pos 2 bursts to 6+1 targets, then pos 3..7 have 1 item each.
    ListPreloader<Object> preloader = new ListPreloader<>(requestManager, adapter, adapter, 2);

    preloader.onScroll(null, 0, 2, 20);
    verify(request, times(7)).into(ArgumentMatchers.<Target<Object>>any());
    verify(requestManager, never()).clear(any(Target.class));

    // Scroll forward so pos 2 leaves the [3, 5) window; excess targets from pos 2 must be cleared.
    preloader.onScroll(null, 1, 2, 20);
    preloader.onScroll(null, 2, 2, 20);
    verify(requestManager, atLeast(4)).clear(any(Target.class));
  }

  private static class ListPreloaderAdapter
      implements ListPreloader.PreloadModelProvider<Object>,
          ListPreloader.PreloadSizeProvider<Object> {

    public ListPreloaderAdapter() {}

    @NonNull
    @Override
    public List<Object> getPreloadItems(int position) {
      ArrayList<Object> result = new ArrayList<>(1);
      Collections.fill(result, new Object());
      return result;
    }

    @Nullable
    @Override
    @SuppressWarnings("unchecked")
    public RequestBuilder<Object> getPreloadRequestBuilder(@NonNull Object item) {
      return mock(RequestBuilder.class);
    }

    @Nullable
    @Override
    public int[] getPreloadSize(@NonNull Object item, int adapterPosition, int itemPosition) {
      return new int[] {100, 100};
    }
  }
}
