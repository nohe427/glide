package com.bumptech.glide.integration.sqljournaldiskcache;

import android.content.ContentValues;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import android.database.sqlite.SQLiteTransactionListener;
import androidx.annotation.NonNull;
import androidx.annotation.VisibleForTesting;
import androidx.core.util.Pools.Pool;
import com.bumptech.glide.util.pool.FactoryPools;
import com.bumptech.glide.util.pool.FactoryPools.Poolable;
import com.bumptech.glide.util.pool.FactoryPools.Resetter;
import com.bumptech.glide.util.pool.StateVerifier;
import java.util.concurrent.atomic.AtomicLong;

final class SizeJournal {
  private static final String UPDATE_CACHE_SIZE_SQL =
      "UPDATE "
          + SizeTable.TABLE_NAME
          + " SET "
          + SizeTable.Columns.SIZE
          + " = "
          + SizeTable.Columns.SIZE
          + " + ?";
  private static final int UPDATE_CACHE_SIZE_SIZE_INCREMENT_IDX = 1;

  private static final String CLEAR_CACHE_SIZE_SQL =
      "UPDATE " + SizeTable.TABLE_NAME + " SET " + SizeTable.Columns.SIZE + " = 0";

  private static final String CONTAINS_SIZE_QUERY = "SELECT COUNT(*) FROM " + SizeTable.TABLE_NAME;
  private static final String CACHE_SIZE_QUERY =
      "SELECT " + SizeTable.Columns.SIZE + " FROM " + SizeTable.TABLE_NAME;
  private final AtomicLong size = new AtomicLong();
  private final SqliteStatementPool updateCacheSizePool;
  private final Pool<SizeSQLiteTransactionListener> sizeListenerPool =
      FactoryPools.threadSafe(
          /* size= */ 20,
          new FactoryPools.Factory<SizeSQLiteTransactionListener>() {
            @Override
            public SizeSQLiteTransactionListener create() {
              return new SizeSQLiteTransactionListener();
            }
          },
          new Resetter<SizeSQLiteTransactionListener>() {
            @Override
            public void reset(@NonNull SizeSQLiteTransactionListener object) {
              object.clear();
            }
          });

  private final DiskCacheDbHelper dbHelper;

  SizeJournal(DiskCacheDbHelper dbHelper) {
    this(dbHelper, new SqliteStatementPool(dbHelper));
  }

  @VisibleForTesting
  SizeJournal(DiskCacheDbHelper dbHelper, SqliteStatementPool updateCacheSizePool) {
    this.dbHelper = dbHelper;
    this.updateCacheSizePool = updateCacheSizePool;
  }

  synchronized void open() {
    SQLiteDatabase db = dbHelper.getWritableDatabase();
    db.beginTransactionNonExclusive();
    try {
      boolean containsSize =
          0 != DatabaseUtils.longForQuery(db, CONTAINS_SIZE_QUERY, null /*selectionArgs*/);
      final long currentSize;
      if (!containsSize) {
        insertZeroSizeRow(db);
        currentSize = 0;
      } else {
        currentSize = DatabaseUtils.longForQuery(db, CACHE_SIZE_QUERY, null /*selectionArgs*/);
      }
      size.set(currentSize);
      db.setTransactionSuccessful();
    } finally {
      db.endTransaction();
    }
  }

  void clearInTransaction(SizeSQLiteTransactionListener sizeListener) {
    sizeListener.getVerifier().throwIfRecycled();
    SQLiteStatement clearStatement = updateCacheSizePool.obtain(CLEAR_CACHE_SIZE_SQL);
    try {
      int updatedRows = clearStatement.executeUpdateDelete();
      if (updatedRows == 0) {
        insertZeroSizeRow(dbHelper.getWritableDatabase());
      }
      long previousSize = size.getAndSet(0);
      if (previousSize != 0) {
        sizeListener.recordSizeUpdate(-previousSize);
      }
    } finally {
      updateCacheSizePool.offer(CLEAR_CACHE_SIZE_SQL, clearStatement);
    }
  }

  private static void insertZeroSizeRow(SQLiteDatabase db) {
    ContentValues values = new ContentValues();
    values.put(SizeTable.Columns.SIZE, 0);
    db.insert(SizeTable.TABLE_NAME, null /*nullColumnHack*/, values);
  }

  long getCacheSizeBytes() {
    return size.get();
  }

  SizeSQLiteTransactionListener prepareSizeTransaction() {
    SizeSQLiteTransactionListener result = sizeListenerPool.acquire();
    if (result == null) {
      result = new SizeSQLiteTransactionListener();
    }
    result.clear();
    return result;
  }

  void endSizeTransaction(SizeSQLiteTransactionListener listener) {
    listener.clear();
    sizeListenerPool.release(listener);
  }

  void decrementSizeInTransaction(SizeSQLiteTransactionListener sizeListener, long decrementBy) {
    incrementSizeInTransaction(sizeListener, -decrementBy);
  }

  void incrementSizeInTransaction(SizeSQLiteTransactionListener sizeListener, long incrementBy) {
    sizeListener.getVerifier().throwIfRecycled();
    SQLiteStatement updateCacheSizeStatement = updateCacheSizePool.obtain(UPDATE_CACHE_SIZE_SQL);
    try {
      updateCacheSizeStatement.bindLong(UPDATE_CACHE_SIZE_SIZE_INCREMENT_IDX, incrementBy);
      updateCacheSizeStatement.executeUpdateDelete();
      size.addAndGet(incrementBy);
      sizeListener.recordSizeUpdate(incrementBy);
    } finally {
      updateCacheSizePool.offer(UPDATE_CACHE_SIZE_SQL, updateCacheSizeStatement);
    }
  }

  /** A listener that reverts size changes upon transaction failure. */
  final class SizeSQLiteTransactionListener implements SQLiteTransactionListener, Poolable {
    private final StateVerifier stateVerifier = StateVerifier.newInstance();
    private long updatedSize;

    void clear() {
      updatedSize = 0;
    }

    void recordSizeUpdate(long incrementBy) {
      updatedSize += incrementBy;
    }

    @Override
    public void onBegin() {}

    @Override
    public void onCommit() {
      clear();
    }

    @Override
    public void onRollback() {
      // Revert the increment of size on transaction failure.
      if (updatedSize != 0) {
        size.addAndGet(-updatedSize);
        clear();
      }
    }

    @NonNull
    @Override
    public StateVerifier getVerifier() {
      return stateVerifier;
    }
  }
}
