package com.bumptech.glide.load.engine.prefill;

import static com.bumptech.glide.RobolectricConstants.ROBOLECTRIC_SDK;
import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.graphics.Bitmap;
import com.bumptech.glide.load.DecodeFormat;
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool;
import com.bumptech.glide.load.engine.cache.MemoryCache;
import com.bumptech.glide.tests.Util.CreateBitmap;
import com.bumptech.glide.util.Util;
import com.google.common.collect.Range;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = ROBOLECTRIC_SDK)
public class BitmapPreFillerTest {
  private static final int DEFAULT_BITMAP_WIDTH = 100;
  private static final int DEFAULT_BITMAP_HEIGHT = 50;

  private static final int BITMAPS_IN_POOL = 10;
  private static final int BITMAPS_IN_CACHE = 10;

  private final Bitmap.Config defaultBitmapConfig = PreFillType.DEFAULT_CONFIG;
  private final Bitmap defaultBitmap =
      Bitmap.createBitmap(DEFAULT_BITMAP_WIDTH, DEFAULT_BITMAP_HEIGHT, defaultBitmapConfig);
  private final long defaultBitmapSize = Util.getBitmapByteSize(defaultBitmap);
  private final long poolSize = BITMAPS_IN_CACHE * defaultBitmapSize;
  private final long cacheSize = BITMAPS_IN_POOL * defaultBitmapSize;

  @Mock private BitmapPool pool;
  @Mock private MemoryCache cache;
  private BitmapPreFiller bitmapPreFiller;

  @Before
  public void setUp() {
    MockitoAnnotations.initMocks(this);
    when(pool.getMaxSize()).thenReturn(poolSize);
    when(pool.getDirty(anyInt(), anyInt(), any(Bitmap.Config.class)))
        .thenAnswer(new CreateBitmap());
    when(cache.getMaxSize()).thenReturn(cacheSize);

    bitmapPreFiller = new BitmapPreFiller(cache, pool, DecodeFormat.DEFAULT);
  }

  @Test
  public void allocationOrderContainsEnoughSizesToFillPoolAndMemoryCache() {
    PreFillQueue allocationOrder =
        bitmapPreFiller.generateAllocationOrder(
            new PreFillType.Builder(DEFAULT_BITMAP_WIDTH, DEFAULT_BITMAP_HEIGHT)
                .setConfig(defaultBitmapConfig)
                .build());

    assertEquals(BITMAPS_IN_POOL + BITMAPS_IN_CACHE, allocationOrder.getSize());
  }

  @Test
  public void allocationOrderThatDoesNotFitExactlyIntoGivenSizeRoundsDown() {
    PreFillType[] sizes =
        new PreFillType[] {
          new PreFillType.Builder(DEFAULT_BITMAP_WIDTH, DEFAULT_BITMAP_HEIGHT)
              .setConfig(defaultBitmapConfig)
              .build(),
          new PreFillType.Builder(DEFAULT_BITMAP_WIDTH / 2, DEFAULT_BITMAP_HEIGHT)
              .setConfig(defaultBitmapConfig)
              .build(),
          new PreFillType.Builder(DEFAULT_BITMAP_WIDTH, DEFAULT_BITMAP_HEIGHT / 2)
              .setConfig(defaultBitmapConfig)
              .build(),
        };
    PreFillQueue allocationOrder = bitmapPreFiller.generateAllocationOrder(sizes);

    int byteSize = 0;
    while (!allocationOrder.isEmpty()) {
      PreFillType current = allocationOrder.remove();
      byteSize +=
          Util.getBitmapByteSize(current.getWidth(), current.getHeight(), current.getConfig());
    }

    int expectedSize = 0;
    long maxSize = poolSize + cacheSize;
    for (PreFillType current : sizes) {
      int currentSize =
          Util.getBitmapByteSize(current.getWidth(), current.getHeight(), current.getConfig());
      // See https://errorprone.info/bugpattern/NarrowingCompoundAssignment.
      expectedSize = (int) (expectedSize + (currentSize * (maxSize / (3 * currentSize))));
    }

    assertEquals(expectedSize, byteSize);
  }

  @Test
  public void allocationOrderDoesNotOverFillWithMultipleSizes() {
    PreFillQueue allocationOrder =
        bitmapPreFiller.generateAllocationOrder(
            new PreFillType.Builder(DEFAULT_BITMAP_WIDTH, DEFAULT_BITMAP_HEIGHT)
                .setConfig(defaultBitmapConfig)
                .build(),
            new PreFillType.Builder(DEFAULT_BITMAP_WIDTH / 2, DEFAULT_BITMAP_HEIGHT)
                .setConfig(defaultBitmapConfig)
                .build(),
            new PreFillType.Builder(DEFAULT_BITMAP_WIDTH, DEFAULT_BITMAP_HEIGHT / 2)
                .setConfig(defaultBitmapConfig)
                .build());

    long byteSize = 0;
    while (!allocationOrder.isEmpty()) {
      PreFillType current = allocationOrder.remove();
      byteSize +=
          Util.getBitmapByteSize(current.getWidth(), current.getHeight(), current.getConfig());
    }

    assertThat(byteSize).isIn(Range.atMost(poolSize + cacheSize));
  }

  @Test
  public void allocationOrderDoesNotOverFillWithMultipleSizesAndWeights() {
    PreFillQueue allocationOrder =
        bitmapPreFiller.generateAllocationOrder(
            new PreFillType.Builder(DEFAULT_BITMAP_WIDTH, DEFAULT_BITMAP_HEIGHT)
                .setConfig(defaultBitmapConfig)
                .setWeight(4)
                .build(),
            new PreFillType.Builder(DEFAULT_BITMAP_WIDTH / 2, DEFAULT_BITMAP_HEIGHT)
                .setConfig(defaultBitmapConfig)
                .build(),
            new PreFillType.Builder(DEFAULT_BITMAP_WIDTH, DEFAULT_BITMAP_HEIGHT / 3)
                .setConfig(defaultBitmapConfig)
                .setWeight(3)
                .build());

    long byteSize = 0;
    while (!allocationOrder.isEmpty()) {
      PreFillType current = allocationOrder.remove();
      byteSize +=
          Util.getBitmapByteSize(current.getWidth(), current.getHeight(), current.getConfig());
    }

    assertThat(byteSize).isIn(Range.atMost(poolSize + cacheSize));
  }

  @Test
  public void allocationOrderContainsSingleSizeIfSingleSizeIsProvided() {
    PreFillQueue allocationOrder =
        bitmapPreFiller.generateAllocationOrder(
            new PreFillType.Builder(DEFAULT_BITMAP_WIDTH, DEFAULT_BITMAP_HEIGHT)
                .setConfig(defaultBitmapConfig)
                .build());

    while (!allocationOrder.isEmpty()) {
      PreFillType size = allocationOrder.remove();
      assertEquals(DEFAULT_BITMAP_WIDTH, size.getWidth());
      assertEquals(DEFAULT_BITMAP_HEIGHT, size.getHeight());
      assertEquals(defaultBitmapConfig, size.getConfig());
    }
  }

  @Test
  public void allocationOrderSplitsEvenlyBetweenEqualSizesWithEqualWeights() {
    PreFillType smallWidth =
        new PreFillType.Builder(DEFAULT_BITMAP_WIDTH / 2, DEFAULT_BITMAP_HEIGHT)
            .setConfig(defaultBitmapConfig)
            .build();
    PreFillType smallHeight =
        new PreFillType.Builder(DEFAULT_BITMAP_WIDTH, DEFAULT_BITMAP_HEIGHT / 2)
            .setConfig(defaultBitmapConfig)
            .build();
    PreFillQueue allocationOrder = bitmapPreFiller.generateAllocationOrder(smallWidth, smallHeight);

    int numSmallWidth = 0;
    int numSmallHeight = 0;
    while (!allocationOrder.isEmpty()) {
      PreFillType current = allocationOrder.remove();
      if (smallWidth.equals(current)) {
        numSmallWidth++;
      } else if (smallHeight.equals(current)) {
        numSmallHeight++;
      } else {
        fail("Unexpected size, size: " + current);
      }
    }

    assertEquals(numSmallWidth, numSmallHeight);
  }

  @Test
  public void allocationOrderSplitsByteSizeEvenlyBetweenUnEqualSizesWithEqualWeights() {
    PreFillType smallWidth =
        new PreFillType.Builder(DEFAULT_BITMAP_WIDTH / 2, DEFAULT_BITMAP_HEIGHT)
            .setConfig(defaultBitmapConfig)
            .build();
    PreFillType normal =
        new PreFillType.Builder(DEFAULT_BITMAP_WIDTH, DEFAULT_BITMAP_HEIGHT)
            .setConfig(defaultBitmapConfig)
            .build();
    PreFillQueue allocationOrder = bitmapPreFiller.generateAllocationOrder(smallWidth, normal);

    int numSmallWidth = 0;
    int numNormal = 0;
    while (!allocationOrder.isEmpty()) {
      PreFillType current = allocationOrder.remove();
      if (smallWidth.equals(current)) {
        numSmallWidth++;
      } else if (normal.equals(current)) {
        numNormal++;
      } else {
        fail("Unexpected size, size: " + current);
      }
    }

    assertEquals(2 * numNormal, numSmallWidth);
  }

  @Test
  public void allocationOrderSplitsByteSizeUnevenlyBetweenEqualSizesWithUnequalWeights() {
    PreFillType doubleWeight =
        new PreFillType.Builder(DEFAULT_BITMAP_WIDTH / 2, DEFAULT_BITMAP_HEIGHT)
            .setConfig(defaultBitmapConfig)
            .setWeight(2)
            .build();
    PreFillType normal =
        new PreFillType.Builder(DEFAULT_BITMAP_WIDTH, DEFAULT_BITMAP_HEIGHT / 2)
            .setConfig(defaultBitmapConfig)
            .build();
    PreFillQueue allocationOrder = bitmapPreFiller.generateAllocationOrder(doubleWeight, normal);

    int numDoubleWeight = 0;
    int numNormal = 0;
    while (!allocationOrder.isEmpty()) {
      PreFillType current = allocationOrder.remove();
      if (doubleWeight.equals(current)) {
        numDoubleWeight++;
      } else if (normal.equals(current)) {
        numNormal++;
      } else {
        fail("Unexpected size, size: " + current);
      }
    }

    assertEquals(2 * numNormal, numDoubleWeight);
  }

  @Test
  public void allocationOrderRoundRobinsDifferentSizes() {
    when(pool.getMaxSize()).thenReturn(defaultBitmapSize);
    when(cache.getMaxSize()).thenReturn(defaultBitmapSize);
    PreFillType smallWidth =
        new PreFillType.Builder(DEFAULT_BITMAP_WIDTH / 2, DEFAULT_BITMAP_HEIGHT)
            .setConfig(defaultBitmapConfig)
            .build();
    PreFillType smallHeight =
        new PreFillType.Builder(DEFAULT_BITMAP_WIDTH, DEFAULT_BITMAP_HEIGHT / 2)
            .setConfig(defaultBitmapConfig)
            .build();

    PreFillQueue allocationOrder = bitmapPreFiller.generateAllocationOrder(smallWidth, smallHeight);

    List<PreFillType> attributes = new ArrayList<>();
    while (!allocationOrder.isEmpty()) {
      attributes.add(allocationOrder.remove());
    }

    // Either width, height, width, height or height, width, height, width.
    try {
      assertThat(attributes)
          .containsExactly(smallWidth, smallHeight, smallWidth, smallHeight)
          .inOrder();
    } catch (AssertionError e) {
      assertThat(attributes)
          .containsExactly(smallHeight, smallWidth, smallHeight, smallWidth)
          .inOrder();
    }
  }

  @Test
  public void setsConfigOnBuildersToDefaultIfNotSet() {
    PreFillType.Builder builder = mock(PreFillType.Builder.class);
    when(builder.build())
        .thenReturn(new PreFillType.Builder(100).setConfig(Bitmap.Config.RGB_565).build());

    bitmapPreFiller.preFill(builder);

    InOrder order = inOrder(builder);
    order
        .verify(builder)
        .setConfig(
            DecodeFormat.DEFAULT == DecodeFormat.PREFER_ARGB_8888
                ? Bitmap.Config.ARGB_8888
                : Bitmap.Config.RGB_565);
    order.verify(builder).build();
  }

  @Test
  public void doesNotSetConfigOnBuildersIfConfigIsAlreadySet() {
    PreFillType.Builder builder = mock(PreFillType.Builder.class);

    when(builder.getConfig()).thenReturn(Bitmap.Config.ARGB_4444);
    when(builder.build())
        .thenReturn(new PreFillType.Builder(100).setConfig(Bitmap.Config.ARGB_4444).build());
    bitmapPreFiller.preFill(builder);

    verify(builder, never()).setConfig(any(Bitmap.Config.class));
  }

  @Test
  public void allocationOrder_omitsTypesTooLargeForWeightedBudget() {
    long twentyMiB = 20L * 1024 * 1024;
    when(pool.getMaxSize()).thenReturn(twentyMiB / 2);
    when(cache.getMaxSize()).thenReturn(twentyMiB / 2);

    PreFillType small =
        new PreFillType.Builder(100, 100).setConfig(Bitmap.Config.RGB_565).build();
    PreFillType large =
        new PreFillType.Builder(2000, 2000).setConfig(Bitmap.Config.ARGB_8888).build();

    PreFillQueue allocationOrder = bitmapPreFiller.generateAllocationOrder(small, large);

    int smallCount = 0;
    long totalBytes = 0;
    while (!allocationOrder.isEmpty()) {
      PreFillType next = allocationOrder.remove();
      assertThat(next).isEqualTo(small);
      smallCount++;
      totalBytes += Util.getBitmapByteSize(next.getWidth(), next.getHeight(), next.getConfig());
    }

    int expectedSmallCount = (int) ((twentyMiB / 2) / Util.getBitmapByteSize(100, 100, Bitmap.Config.RGB_565));
    assertEquals(expectedSmallCount, smallCount);
    assertThat(totalBytes).isAtMost(twentyMiB);
  }

  @Test
  public void allocationOrder_withOverflowingBitmapDimensions_doesNotOverflowOrEmitOversizedType() {
    long maxSize = 20L * 1024 * 1024;
    when(pool.getMaxSize()).thenReturn(maxSize / 2);
    when(cache.getMaxSize()).thenReturn(maxSize / 2);

    PreFillType small =
        new PreFillType.Builder(100, 100).setConfig(Bitmap.Config.RGB_565).build();
    // 32768 * 32768 * 4 overflows 32-bit int to 0; 30000 * 30000 * 4 overflows to negative.
    PreFillType zeroIntOverflow =
        new PreFillType.Builder(32768, 32768).setConfig(Bitmap.Config.ARGB_8888).build();
    PreFillType negativeIntOverflow =
        new PreFillType.Builder(30000, 30000).setConfig(Bitmap.Config.ARGB_8888).build();

    PreFillQueue allocationOrder =
        bitmapPreFiller.generateAllocationOrder(small, zeroIntOverflow, negativeIntOverflow);

    long totalBytes = 0;
    while (!allocationOrder.isEmpty()) {
      PreFillType next = allocationOrder.remove();
      assertThat(next).isEqualTo(small);
      totalBytes += Util.getBitmapByteSize(next.getWidth(), next.getHeight(), next.getConfig());
    }
    assertThat(totalBytes).isGreaterThan(0L);
    assertThat(totalBytes).isAtMost(maxSize);
  }

  @Test
  public void allocationOrder_whenBudgetIsZeroOrNegative_returnsEmptyQueue() {
    when(pool.getMaxSize()).thenReturn(1000L);
    when(cache.getMaxSize()).thenReturn(1000L);
    when(cache.getCurrentSize()).thenReturn(2000L);

    PreFillType small =
        new PreFillType.Builder(10, 10).setConfig(Bitmap.Config.RGB_565).build();
    PreFillQueue zeroBudgetQueue = bitmapPreFiller.generateAllocationOrder(small);
    assertTrue(zeroBudgetQueue.isEmpty());
    assertEquals(0, zeroBudgetQueue.getSize());

    when(cache.getCurrentSize()).thenReturn(5000L);
    PreFillQueue negativeBudgetQueue = bitmapPreFiller.generateAllocationOrder(small);
    assertTrue(negativeBudgetQueue.isEmpty());
    assertEquals(0, negativeBudgetQueue.getSize());
  }

  @Test
  public void allocationOrder_withRoundingEdge_doesNotOverfillBudget() {
    when(pool.getMaxSize()).thenReturn(10_000L);
    when(cache.getMaxSize()).thenReturn(10_000L);

    PreFillType t1 =
        new PreFillType.Builder(6667, 1).setConfig(Bitmap.Config.ALPHA_8).setWeight(1).build();
    PreFillType t2 =
        new PreFillType.Builder(6667, 1).setConfig(Bitmap.Config.ALPHA_8).setWeight(1).build();
    PreFillType t3 =
        new PreFillType.Builder(6667, 1).setConfig(Bitmap.Config.ALPHA_8).setWeight(1).build();

    PreFillQueue allocationOrder = bitmapPreFiller.generateAllocationOrder(t1, t2, t3);

    long totalBytes = 0;
    while (!allocationOrder.isEmpty()) {
      PreFillType next = allocationOrder.remove();
      totalBytes += Util.getBitmapByteSize(next.getWidth(), next.getHeight(), next.getConfig());
    }
    assertThat(totalBytes).isAtMost(20_000L);
  }

  @Test
  public void preFillQueue_ignoresZeroAndNegativeCounts_andNeverGoesNegative() {
    PreFillType small =
        new PreFillType.Builder(10, 10).setConfig(Bitmap.Config.RGB_565).build();
    PreFillType zeroType =
        new PreFillType.Builder(200, 200).setConfig(Bitmap.Config.ARGB_8888).build();
    PreFillType negativeType =
        new PreFillType.Builder(300, 300).setConfig(Bitmap.Config.ARGB_8888).build();

    Map<PreFillType, Integer> counts = new HashMap<>();
    counts.put(small, 2);
    counts.put(zeroType, 0);
    counts.put(negativeType, -3);

    PreFillQueue queue = new PreFillQueue(counts);
    assertFalse(queue.isEmpty());
    assertEquals(2, queue.getSize());

    assertThat(queue.remove()).isEqualTo(small);
    assertEquals(1, queue.getSize());
    assertThat(queue.remove()).isEqualTo(small);
    assertEquals(0, queue.getSize());
    assertTrue(queue.isEmpty());
    assertThrows(NoSuchElementException.class, queue::remove);

    Map<PreFillType, Integer> onlyNonPositive = new HashMap<>();
    onlyNonPositive.put(zeroType, 0);
    onlyNonPositive.put(negativeType, -1);
    PreFillQueue emptyQueue = new PreFillQueue(onlyNonPositive);
    assertTrue(emptyQueue.isEmpty());
    assertEquals(0, emptyQueue.getSize());
  }
}
