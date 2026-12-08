package com.bumptech.glide.integration.sqljournaldiskcache;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteFullException;
import android.database.sqlite.SQLiteStatement;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.bumptech.glide.integration.sqljournaldiskcache.SizeJournal.SizeSQLiteTransactionListener;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class SizeJournalTest {
  private DiskCacheDbHelper dbHelper;
  private SizeJournal sizeJournal;

  @Before
  public void setUp() {
    Context context = ApplicationProvider.getApplicationContext();
    dbHelper = DiskCacheDbHelper.forTesting(context);
    sizeJournal = new SizeJournal(dbHelper);
  }

  @After
  public void tearDown() {
    dbHelper.close();
  }

  @Test
  public void open_whenTableEmpty_initializesSizeToZero() {
    sizeJournal.open();

    assertThat(sizeJournal.getCacheSizeBytes()).isEqualTo(0L);
    assertThat(queryDatabaseSizeBytes()).isEqualTo(0L);
  }

  @Test
  public void clearInTransaction_updatesSizeTableInPlaceAndRevertsOnRollback() {
    sizeJournal.open();
    commitSizeDelta(sizeJournal, 500L);

    SQLiteDatabase db = dbHelper.getWritableDatabase();
    SizeSQLiteTransactionListener rollbackListener = sizeJournal.prepareSizeTransaction();
    db.beginTransactionWithListenerNonExclusive(rollbackListener);
    try {
      sizeJournal.clearInTransaction(rollbackListener);
      assertThat(sizeJournal.getCacheSizeBytes()).isEqualTo(0L);
      assertThat(queryDatabaseSizeBytes()).isEqualTo(0L);
      assertThat(querySizeTableRowCount()).isEqualTo(1L);
      // Do not mark successful so rollback runs.
    } finally {
      db.endTransaction();
      sizeJournal.endSizeTransaction(rollbackListener);
    }

    assertThat(sizeJournal.getCacheSizeBytes()).isEqualTo(500L);
    assertThat(queryDatabaseSizeBytes()).isEqualTo(500L);
    assertThat(querySizeTableRowCount()).isEqualTo(1L);

    SizeSQLiteTransactionListener commitListener = sizeJournal.prepareSizeTransaction();
    db.beginTransactionWithListenerNonExclusive(commitListener);
    try {
      sizeJournal.clearInTransaction(commitListener);
      db.setTransactionSuccessful();
    } finally {
      db.endTransaction();
      sizeJournal.endSizeTransaction(commitListener);
    }

    assertThat(sizeJournal.getCacheSizeBytes()).isEqualTo(0L);
    assertThat(queryDatabaseSizeBytes()).isEqualTo(0L);
    assertThat(querySizeTableRowCount()).isEqualTo(1L);
  }

  private long querySizeTableRowCount() {
    SQLiteDatabase db = dbHelper.getReadableDatabase();
    try (Cursor cursor =
        db.rawQuery("SELECT COUNT(*) FROM " + SizeTable.TABLE_NAME, null)) {
      assertThat(cursor.moveToFirst()).isTrue();
      return cursor.getLong(0);
    }
  }

  @Test
  public void incrementSizeInTransaction_onCommit_updatesInMemoryAndDatabaseSize() {
    sizeJournal.open();

    commitSizeDelta(sizeJournal, 256L);

    assertThat(sizeJournal.getCacheSizeBytes()).isEqualTo(256L);
    assertThat(queryDatabaseSizeBytes()).isEqualTo(256L);

    SizeJournal reopened = new SizeJournal(dbHelper);
    reopened.open();
    assertThat(reopened.getCacheSizeBytes()).isEqualTo(256L);
  }

  @Test
  public void incrementSizeInTransaction_onRollbackAfterSuccess_revertsInMemoryAndDatabaseSize() {
    sizeJournal.open();
    commitSizeDelta(sizeJournal, 500L);

    SQLiteDatabase db = dbHelper.getWritableDatabase();
    SizeSQLiteTransactionListener listener = sizeJournal.prepareSizeTransaction();
    db.beginTransactionWithListenerNonExclusive(listener);
    try {
      sizeJournal.incrementSizeInTransaction(listener, 300L);
      assertThat(sizeJournal.getCacheSizeBytes()).isEqualTo(800L);
      // Intentionally do not mark transaction successful to force rollback.
    } finally {
      db.endTransaction();
      sizeJournal.endSizeTransaction(listener);
    }

    assertThat(sizeJournal.getCacheSizeBytes()).isEqualTo(500L);
    assertThat(queryDatabaseSizeBytes()).isEqualTo(500L);
  }

  @Test
  public void decrementSizeInTransaction_onCommitAndRollback_updatesAndRevertsSize() {
    sizeJournal.open();
    commitSizeDelta(sizeJournal, 1000L);

    SQLiteDatabase db = dbHelper.getWritableDatabase();
    SizeSQLiteTransactionListener rollbackListener = sizeJournal.prepareSizeTransaction();
    db.beginTransactionWithListenerNonExclusive(rollbackListener);
    try {
      sizeJournal.decrementSizeInTransaction(rollbackListener, 400L);
      assertThat(sizeJournal.getCacheSizeBytes()).isEqualTo(600L);
    } finally {
      db.endTransaction();
      sizeJournal.endSizeTransaction(rollbackListener);
    }

    assertThat(sizeJournal.getCacheSizeBytes()).isEqualTo(1000L);
    assertThat(queryDatabaseSizeBytes()).isEqualTo(1000L);

    commitSizeDelta(sizeJournal, -400L);

    assertThat(sizeJournal.getCacheSizeBytes()).isEqualTo(600L);
    assertThat(queryDatabaseSizeBytes()).isEqualTo(600L);
  }

  @Test
  public void
      incrementSizeInTransaction_multipleUpdatesInSingleTransaction_revertsAndCommitsNetDelta() {
    sizeJournal.open();
    commitSizeDelta(sizeJournal, 500L);

    SQLiteDatabase db = dbHelper.getWritableDatabase();
    SizeSQLiteTransactionListener rollbackListener = sizeJournal.prepareSizeTransaction();
    db.beginTransactionWithListenerNonExclusive(rollbackListener);
    try {
      sizeJournal.incrementSizeInTransaction(rollbackListener, 200L);
      sizeJournal.incrementSizeInTransaction(rollbackListener, 300L);
      sizeJournal.decrementSizeInTransaction(rollbackListener, 50L);
      assertThat(sizeJournal.getCacheSizeBytes()).isEqualTo(950L);
    } finally {
      db.endTransaction();
      sizeJournal.endSizeTransaction(rollbackListener);
    }

    assertThat(sizeJournal.getCacheSizeBytes()).isEqualTo(500L);
    assertThat(queryDatabaseSizeBytes()).isEqualTo(500L);

    SizeSQLiteTransactionListener commitListener = sizeJournal.prepareSizeTransaction();
    db.beginTransactionWithListenerNonExclusive(commitListener);
    try {
      sizeJournal.incrementSizeInTransaction(commitListener, 200L);
      sizeJournal.incrementSizeInTransaction(commitListener, 300L);
      sizeJournal.decrementSizeInTransaction(commitListener, 50L);
      db.setTransactionSuccessful();
    } finally {
      db.endTransaction();
      sizeJournal.endSizeTransaction(commitListener);
    }

    assertThat(sizeJournal.getCacheSizeBytes()).isEqualTo(950L);
    assertThat(queryDatabaseSizeBytes()).isEqualTo(950L);
  }

  @Test
  public void incrementSizeInTransaction_whenPoolObtainThrows_doesNotCorruptSizeOnRollback() {
    SqliteStatementPool spyPool = spy(new SqliteStatementPool(dbHelper));
    SizeJournal journal = new SizeJournal(dbHelper, spyPool);
    journal.open();
    commitSizeDelta(journal, 500L);
    clearInvocations(spyPool);

    doThrow(new SQLiteFullException("disk full")).when(spyPool).obtain(anyString());

    SQLiteDatabase db = dbHelper.getWritableDatabase();
    SizeSQLiteTransactionListener listener = journal.prepareSizeTransaction();
    db.beginTransactionWithListenerNonExclusive(listener);
    try {
      assertThrows(
          SQLiteFullException.class, () -> journal.incrementSizeInTransaction(listener, 300L));
    } finally {
      db.endTransaction();
      journal.endSizeTransaction(listener);
    }

    assertThat(journal.getCacheSizeBytes()).isEqualTo(500L);
    assertThat(queryDatabaseSizeBytes()).isEqualTo(500L);
    verify(spyPool, never()).offer(anyString(), any());
  }

  @Test
  public void incrementSizeInTransaction_whenObtainFailsInSqlite_doesNotCorruptSizeOnRollback() {
    sizeJournal.open();
    commitSizeDelta(sizeJournal, 500L);

    // Use a fresh SizeJournal so its statement pool has not compiled UPDATE_CACHE_SIZE_SQL yet.
    SizeJournal uncachedJournal = new SizeJournal(dbHelper);
    uncachedJournal.open();

    SQLiteDatabase db = dbHelper.getWritableDatabase();
    SizeSQLiteTransactionListener listener = uncachedJournal.prepareSizeTransaction();
    db.beginTransactionWithListenerNonExclusive(listener);
    try {
      db.execSQL("DROP TABLE " + SizeTable.TABLE_NAME);
      assertThrows(
          SQLiteException.class, () -> uncachedJournal.incrementSizeInTransaction(listener, 300L));
    } finally {
      db.endTransaction();
      uncachedJournal.endSizeTransaction(listener);
    }

    assertThat(uncachedJournal.getCacheSizeBytes()).isEqualTo(500L);
    assertThat(queryDatabaseSizeBytes()).isEqualTo(500L);
  }

  @Test
  public void
      incrementSizeInTransaction_whenStatementExecuteThrows_doesNotCorruptSizeOnRollback() {
    SqliteStatementPool mockPool = mock(SqliteStatementPool.class);
    SQLiteStatement failingStatement = mock(SQLiteStatement.class);
    when(mockPool.obtain(anyString())).thenReturn(failingStatement);
    when(failingStatement.executeUpdateDelete()).thenThrow(new SQLiteFullException("disk full"));

    SizeJournal journal = new SizeJournal(dbHelper, mockPool);
    journal.open();
    // Seed size using SQLite directly since mockPool fails updates.
    dbHelper
        .getWritableDatabase()
        .execSQL("UPDATE " + SizeTable.TABLE_NAME + " SET " + SizeTable.Columns.SIZE + " = 500");
    journal.open();

    SQLiteDatabase db = dbHelper.getWritableDatabase();
    SizeSQLiteTransactionListener listener = journal.prepareSizeTransaction();
    db.beginTransactionWithListenerNonExclusive(listener);
    try {
      assertThrows(
          SQLiteFullException.class, () -> journal.incrementSizeInTransaction(listener, 300L));
    } finally {
      db.endTransaction();
      journal.endSizeTransaction(listener);
    }

    assertThat(journal.getCacheSizeBytes()).isEqualTo(500L);
    assertThat(queryDatabaseSizeBytes()).isEqualTo(500L);
    verify(mockPool).offer(anyString(), eq(failingStatement));
  }

  @Test
  public void
      incrementSizeInTransaction_whenSqliteTriggerFailsUpdate_doesNotCorruptSizeOnRollback() {
    sizeJournal.open();
    commitSizeDelta(sizeJournal, 500L);

    SQLiteDatabase db = dbHelper.getWritableDatabase();
    db.execSQL(
        "CREATE TRIGGER fail_size_update BEFORE UPDATE ON "
            + SizeTable.TABLE_NAME
            + " BEGIN SELECT RAISE(ABORT, 'simulated SQL failure'); END");

    SizeSQLiteTransactionListener listener = sizeJournal.prepareSizeTransaction();
    db.beginTransactionWithListenerNonExclusive(listener);
    try {
      assertThrows(
          SQLiteException.class, () -> sizeJournal.incrementSizeInTransaction(listener, 300L));
    } finally {
      db.endTransaction();
      sizeJournal.endSizeTransaction(listener);
    }

    assertThat(sizeJournal.getCacheSizeBytes()).isEqualTo(500L);
    assertThat(queryDatabaseSizeBytes()).isEqualTo(500L);
  }

  @Test
  public void
      decrementSizeInTransaction_whenSqliteTriggerFailsUpdate_doesNotCorruptSizeOnRollback() {
    sizeJournal.open();
    commitSizeDelta(sizeJournal, 500L);

    SQLiteDatabase db = dbHelper.getWritableDatabase();
    db.execSQL(
        "CREATE TRIGGER fail_size_decrement BEFORE UPDATE ON "
            + SizeTable.TABLE_NAME
            + " BEGIN SELECT RAISE(ABORT, 'simulated SQL failure'); END");

    SizeSQLiteTransactionListener listener = sizeJournal.prepareSizeTransaction();
    db.beginTransactionWithListenerNonExclusive(listener);
    try {
      assertThrows(
          SQLiteException.class, () -> sizeJournal.decrementSizeInTransaction(listener, 200L));
    } finally {
      db.endTransaction();
      sizeJournal.endSizeTransaction(listener);
    }

    assertThat(sizeJournal.getCacheSizeBytes()).isEqualTo(500L);
    assertThat(queryDatabaseSizeBytes()).isEqualTo(500L);
  }

  @Test
  public void
      incrementSizeInTransaction_afterEarlierSuccessThenFailureInSameTx_revertsOnlyAppliedSize() {
    sizeJournal.open();
    commitSizeDelta(sizeJournal, 500L);

    SQLiteDatabase db = dbHelper.getWritableDatabase();
    db.execSQL(
        "CREATE TRIGGER fail_over_1000 BEFORE UPDATE ON "
            + SizeTable.TABLE_NAME
            + " WHEN NEW."
            + SizeTable.Columns.SIZE
            + " > 1000 BEGIN SELECT RAISE(ABORT, 'simulated disk full'); END");

    SizeSQLiteTransactionListener listener = sizeJournal.prepareSizeTransaction();
    db.beginTransactionWithListenerNonExclusive(listener);
    try {
      sizeJournal.incrementSizeInTransaction(listener, 300L);
      assertThat(sizeJournal.getCacheSizeBytes()).isEqualTo(800L);

      assertThrows(
          SQLiteException.class, () -> sizeJournal.incrementSizeInTransaction(listener, 400L));
    } finally {
      db.endTransaction();
      sizeJournal.endSizeTransaction(listener);
    }

    assertThat(sizeJournal.getCacheSizeBytes()).isEqualTo(500L);
    assertThat(queryDatabaseSizeBytes()).isEqualTo(500L);
  }

  @Test
  public void prepareSizeTransaction_reusesPooledListenerWithoutLeakingPreviousUpdateState() {
    sizeJournal.open();
    commitSizeDelta(sizeJournal, 500L);

    SQLiteDatabase db = dbHelper.getWritableDatabase();
    SizeSQLiteTransactionListener firstListener = sizeJournal.prepareSizeTransaction();
    db.beginTransactionWithListenerNonExclusive(firstListener);
    try {
      sizeJournal.incrementSizeInTransaction(firstListener, 200L);
      db.setTransactionSuccessful();
    } finally {
      db.endTransaction();
      sizeJournal.endSizeTransaction(firstListener);
    }
    assertThat(sizeJournal.getCacheSizeBytes()).isEqualTo(700L);

    db.execSQL(
        "CREATE TRIGGER fail_reused_listener BEFORE UPDATE ON "
            + SizeTable.TABLE_NAME
            + " BEGIN SELECT RAISE(ABORT, 'simulated SQL failure'); END");

    SizeSQLiteTransactionListener secondListener = sizeJournal.prepareSizeTransaction();
    assertThat(secondListener).isSameInstanceAs(firstListener);

    db.beginTransactionWithListenerNonExclusive(secondListener);
    try {
      assertThrows(
          SQLiteException.class, () -> sizeJournal.incrementSizeInTransaction(secondListener, 150L));
    } finally {
      db.endTransaction();
      sizeJournal.endSizeTransaction(secondListener);
    }

    assertThat(sizeJournal.getCacheSizeBytes()).isEqualTo(700L);
    assertThat(queryDatabaseSizeBytes()).isEqualTo(700L);
  }

  @Test
  public void sizeListener_onRollbackTwiceAndAfterCommit_doesNotDoubleRevertOrRevertCommitted() {
    sizeJournal.open();
    commitSizeDelta(sizeJournal, 500L);

    SQLiteDatabase db = dbHelper.getWritableDatabase();
    SizeSQLiteTransactionListener rollbackListener = sizeJournal.prepareSizeTransaction();
    db.beginTransactionWithListenerNonExclusive(rollbackListener);
    try {
      sizeJournal.incrementSizeInTransaction(rollbackListener, 200L);
    } finally {
      db.endTransaction();
    }
    // Calling onRollback again before endSizeTransaction must be a no-op.
    rollbackListener.onRollback();
    sizeJournal.endSizeTransaction(rollbackListener);
    assertThat(sizeJournal.getCacheSizeBytes()).isEqualTo(500L);

    SizeSQLiteTransactionListener commitListener = sizeJournal.prepareSizeTransaction();
    db.beginTransactionWithListenerNonExclusive(commitListener);
    try {
      sizeJournal.incrementSizeInTransaction(commitListener, 200L);
      db.setTransactionSuccessful();
    } finally {
      db.endTransaction();
    }
    // Even if onRollback were invoked erroneously after onCommit, committed state stays intact.
    commitListener.onRollback();
    sizeJournal.endSizeTransaction(commitListener);
    assertThat(sizeJournal.getCacheSizeBytes()).isEqualTo(700L);
  }

  @Test
  public void incrementSizeInTransaction_afterEndSizeTransaction_throwsIllegalStateException() {
    sizeJournal.open();
    SizeSQLiteTransactionListener listener = sizeJournal.prepareSizeTransaction();
    sizeJournal.endSizeTransaction(listener);

    SQLiteDatabase db = dbHelper.getWritableDatabase();
    db.beginTransactionNonExclusive();
    try {
      assertThrows(
          IllegalStateException.class, () -> sizeJournal.incrementSizeInTransaction(listener, 100L));
    } finally {
      db.endTransaction();
    }

    assertThat(sizeJournal.getCacheSizeBytes()).isEqualTo(0L);
    assertThat(queryDatabaseSizeBytes()).isEqualTo(0L);
  }

  private void commitSizeDelta(SizeJournal journal, long deltaBytes) {
    SQLiteDatabase db = dbHelper.getWritableDatabase();
    SizeSQLiteTransactionListener listener = journal.prepareSizeTransaction();
    db.beginTransactionWithListenerNonExclusive(listener);
    try {
      if (deltaBytes < 0) {
        journal.decrementSizeInTransaction(listener, -deltaBytes);
      } else {
        journal.incrementSizeInTransaction(listener, deltaBytes);
      }
      db.setTransactionSuccessful();
    } finally {
      db.endTransaction();
      journal.endSizeTransaction(listener);
    }
  }

  private long queryDatabaseSizeBytes() {
    SQLiteDatabase db = dbHelper.getReadableDatabase();
    try (Cursor cursor =
        db.rawQuery("SELECT " + SizeTable.Columns.SIZE + " FROM " + SizeTable.TABLE_NAME, null)) {
      assertThat(cursor.moveToFirst()).isTrue();
      return cursor.getLong(0);
    }
  }
}
