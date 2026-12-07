package com.bumptech.glide.integration.sqljournaldiskcache;

import static com.google.common.truth.Truth.assertThat;

import android.content.Context;
import android.os.Looper;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class JournalTest {
  private final Context context = ApplicationProvider.getApplicationContext();
  private final TestClock testClock = new TestClock();

  private DiskCacheDbHelper dbHelper;
  private Journal journal;

  @Before
  public void setUp() {
    dbHelper = DiskCacheDbHelper.forTesting(context);
    journal =
        new Journal(
            dbHelper,
            Looper.getMainLooper(),
            /* updateModifiedTimeBatchSize= */ 1,
            testClock);
    journal.open();
  }

  @After
  public void tearDown() {
    dbHelper.close();
  }

  @Test
  public void getLeastRecentlyUsed_whenTotalBytesLessThanTarget_returnsAllEntriesWithoutThrowing() {
    journal.put("k1", 100L);
    testClock.advance(Duration.ofMillis(1));
    journal.put("k2", 200L);

    List<String> keys = journal.getLeastRecentlyUsed(1000L);

    assertThat(keys).containsExactly("k1", "k2").inOrder();
  }

  @Test
  public void getLeastRecentlyUsed_whenEmpty_returnsEmptyListWithoutThrowing() {
    List<String> keys = journal.getLeastRecentlyUsed(1000L);

    assertThat(keys).isEmpty();
  }

  @Test
  public void getLeastRecentlyUsed_whenTargetZeroOrNegative_returnsEmptyList() {
    journal.put("k1", 100L);

    assertThat(journal.getLeastRecentlyUsed(0L)).isEmpty();
    assertThat(journal.getLeastRecentlyUsed(-50L)).isEmpty();
  }

  @Test
  public void getLeastRecentlyUsed_acrossMultipleBatchesWhenInsufficient_returnsAllEntriesInOrder() {
    for (int i = 0; i < 30; i++) {
      journal.put("k" + i, 10L);
      testClock.advance(Duration.ofMillis(1));
    }

    List<String> keys = journal.getLeastRecentlyUsed(500L);

    assertThat(keys).hasSize(30);
    assertThat(keys.get(0)).isEqualTo("k0");
    assertThat(keys.get(29)).isEqualTo("k29");
  }

  @Test
  public void getLeastRecentlyUsed_skipsPendingDeleteAndReturnsRemainingWhenInsufficient() {
    journal.put("k1", 300L);
    testClock.advance(Duration.ofMillis(1));
    journal.put("k2", 200L);
    testClock.advance(Duration.ofMillis(1));
    journal.put("k3", 100L);

    journal.markPendingDelete(Arrays.asList("k1", "k2"));

    List<String> keys = journal.getLeastRecentlyUsed(400L);

    assertThat(keys).containsExactly("k3");
  }

  @Test
  public void getLeastRecentlyUsed_whenSufficientEntries_stopsOnceTargetReached() {
    journal.put("k1", 100L);
    testClock.advance(Duration.ofMillis(1));
    journal.put("k2", 200L);
    testClock.advance(Duration.ofMillis(1));
    journal.put("k3", 300L);

    List<String> keys = journal.getLeastRecentlyUsed(250L);

    assertThat(keys).containsExactly("k1", "k2").inOrder();
  }
}
