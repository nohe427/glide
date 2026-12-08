package com.bumptech.glide.integration.sqljournaldiskcache;

import static com.google.common.truth.Truth.assertThat;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteCursor;
import android.os.Looper;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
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

  @Test
  public void put_overwritingExistingNonPendingEntry_updatesSizeByNetDelta() {
    journal.put("k1", 100L);
    assertThat(journal.getCurrentSizeBytes()).isEqualTo(100L);
    assertThat(querySizeTableBytes()).isEqualTo(100L);

    journal.put("k1", 250L);
    assertThat(journal.getCurrentSizeBytes()).isEqualTo(250L);
    assertThat(querySizeTableBytes()).isEqualTo(250L);

    journal.put("k1", 40L);
    assertThat(journal.getCurrentSizeBytes()).isEqualTo(40L);
    assertThat(querySizeTableBytes()).isEqualTo(40L);

    journal.put("k1", 40L);
    assertThat(journal.getCurrentSizeBytes()).isEqualTo(40L);
    assertThat(querySizeTableBytes()).isEqualTo(40L);
  }

  @Test
  public void put_overwritingPendingDeleteEntry_addsFullNewSize() {
    journal.put("k1", 100L);
    journal.markPendingDelete(Collections.singletonList("k1"));
    assertThat(journal.getCurrentSizeBytes()).isEqualTo(0L);
    assertThat(querySizeTableBytes()).isEqualTo(0L);

    journal.put("k1", 60L);
    assertThat(journal.getCurrentSizeBytes()).isEqualTo(60L);
    assertThat(querySizeTableBytes()).isEqualTo(60L);
    assertThat(countPendingDeleteRows()).isEqualTo(0);
  }

  @Test
  public void delete_withoutPendingDelete_doesNotDeleteActiveJournalRow() {
    journal.put("k1", 100L);

    journal.delete(Collections.singletonList("k1"));

    assertThat(countAllJournalRows()).isEqualTo(1);
    assertThat(journal.getCurrentSizeBytes()).isEqualTo(100L);
  }

  @Test
  public void getLeastRecentlyUsed_acrossManyEntries_usesSingleQuerySnapshotAndPreservesOrder() {
    AtomicInteger queryCount = new AtomicInteger();
    DiskCacheDbHelper countedDbHelper =
        DiskCacheDbHelper.forTesting(
            context,
            (db, masterQuery, editTable, query) -> {
              queryCount.incrementAndGet();
              return new SQLiteCursor(masterQuery, editTable, query);
            });
    try {
      Journal countedJournal =
          new Journal(
              countedDbHelper,
              Looper.getMainLooper(),
              /* updateModifiedTimeBatchSize= */ 1,
              testClock);
      countedJournal.open();
      for (int i = 0; i < 120; i++) {
        countedJournal.put("k" + i, 10L);
        testClock.advance(Duration.ofMillis(1));
      }

      queryCount.set(0);
      List<String> lruKeys = countedJournal.getLeastRecentlyUsed(950L);

      assertThat(queryCount.get()).isEqualTo(1);
      assertThat(lruKeys).hasSize(95);
      for (int i = 0; i < 95; i++) {
        assertThat(lruKeys.get(i)).isEqualTo("k" + i);
      }
    } finally {
      countedDbHelper.close();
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

  private int countAllJournalRows() {
    try (Cursor cursor =
        dbHelper
            .getReadableDatabase()
            .rawQuery("SELECT COUNT(*) FROM " + JournalTable.TABLE_NAME, null)) {
      assertThat(cursor.moveToFirst()).isTrue();
      return cursor.getInt(0);
    }
  }

  private int countPendingDeleteRows() {
    try (Cursor cursor =
        dbHelper
            .getReadableDatabase()
            .rawQuery(
                "SELECT COUNT(*) FROM "
                    + JournalTable.TABLE_NAME
                    + " WHERE "
                    + JournalTable.Columns.PENDING_DELETE
                    + " != 0",
                null)) {
      assertThat(cursor.moveToFirst()).isTrue();
      return cursor.getInt(0);
    }
  }
}
