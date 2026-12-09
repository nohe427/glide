package com.bumptech.glide.integration.sqljournaldiskcache;

import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteDoneException;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteOpenHelper;
import android.database.sqlite.SQLiteStatement;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.text.TextUtils;
import android.util.Log;
import com.bumptech.glide.integration.sqljournaldiskcache.SizeJournal.SizeSQLiteTransactionListener;
import com.bumptech.glide.util.Preconditions;
import java.util.ArrayList;
import java.util.List;

final class Journal {
  private static final String TAG = "Journal";

  // You must restart the app after enabling these logs for the change to take affect.
  // We cache isLoggable to avoid the performance hit of checking repeatedly.
  private static final boolean LOG_VERBOSE = Log.isLoggable(TAG, Log.VERBOSE);
  private static final boolean LOG_DEBUG = Log.isLoggable(TAG, Log.DEBUG);
  private static final boolean LOG_WARN = Log.isLoggable(TAG, Log.WARN);

  private static final String WHERE_KEY = JournalTable.Columns.KEY + " = ?";
  private static final String WHERE_PENDING_DELETE = JournalTable.Columns.PENDING_DELETE + " != 0";
  private static final String WHERE_NOT_PENDING_DELETE =
      JournalTable.Columns.PENDING_DELETE + " = 0";

  private static final String INSERT_OR_IGNORE_KEY_SQL =
      "INSERT OR IGNORE INTO "
          + JournalTable.TABLE_NAME
          + "("
          + JournalTable.Columns.KEY
          + ", "
          + JournalTable.Columns.LAST_MODIFIED_TIME
          + ", "
          + JournalTable.Columns.SIZE
          + ") VALUES (?, ?, ?)";
  // If a commit fails (renameTo returns false) and then the app dies before the commit is aborted,
  // we will end up with a temp file and an entry in the journal for a key. New puts for that key
  // should be able to complete successfully, so we use insert or replace when an entry already
  // exists. We don't normally expect to be replacing entries.
  private static final String INSERT_NEW_KEY_SQL =
      "INSERT OR REPLACE INTO "
          + JournalTable.TABLE_NAME
          + "("
          + JournalTable.Columns.KEY
          + ", "
          + JournalTable.Columns.LAST_MODIFIED_TIME
          + ", "
          + JournalTable.Columns.SIZE
          + ") VALUES (?, ?, ?)";
  private static final int INSERT_NEW_KEY_KEY_IDX = 1;
  private static final int INSERT_NEW_KEY_MODIFIED_TIME_IDX = 2;
  private static final int INSERT_NEW_KEY_SIZE_IDX = 3;

  private static final String SELECT_ABORT_SIZE_SQL =
      "SELECT CASE WHEN "
          + JournalTable.Columns.PENDING_DELETE
          + " = 0 THEN "
          + JournalTable.Columns.SIZE
          + " ELSE 0 END FROM "
          + JournalTable.TABLE_NAME
          + " WHERE "
          + WHERE_KEY;
  private static final int SELECT_ABORT_SIZE_KEY_IDX = 1;

  private static final String SELECT_ENTRY_SIZE_NOT_PENDING_SQL =
      "SELECT "
          + JournalTable.Columns.SIZE
          + " FROM "
          + JournalTable.TABLE_NAME
          + " WHERE "
          + WHERE_KEY
          + " AND "
          + WHERE_NOT_PENDING_DELETE;
  private static final int SELECT_ENTRY_SIZE_NOT_PENDING_KEY_IDX = 1;

  private static final String DELETE_ENTRY_SQL =
      "DELETE FROM " + JournalTable.TABLE_NAME + " WHERE " + WHERE_KEY;
  private static final int DELETE_ENTRY_KEY_IDX = 1;

  private static final String DELETE_PENDING_KEY_SQL =
      "DELETE FROM "
          + JournalTable.TABLE_NAME
          + " WHERE "
          + WHERE_PENDING_DELETE
          + " AND "
          + WHERE_KEY;
  private static final int DELETE_PENDING_KEY_IDX = 1;

  private static final String MARK_PENDING_DELETE_KEY_SQL =
      "UPDATE "
          + JournalTable.TABLE_NAME
          + " SET "
          + JournalTable.Columns.PENDING_DELETE
          + " = 1 WHERE "
          + WHERE_NOT_PENDING_DELETE
          + " AND "
          + WHERE_KEY;
  private static final int MARK_PENDING_DELETE_KEY_IDX = 1;

  private static final String[] LRU_PROJECTION =
      new String[] {JournalTable.Columns.KEY, JournalTable.Columns.SIZE};
  private static final String[] STALE_PROJECTION = new String[] {JournalTable.Columns.KEY};
  private static final String LRU_WHERE = WHERE_NOT_PENDING_DELETE;
  private static final String STALE_WHERE =
      WHERE_NOT_PENDING_DELETE + " AND " + JournalTable.Columns.LAST_MODIFIED_TIME + " < ?";
  // rowid comes from https://www.sqlite.org/rowidtable.html. See b/206890186.
  private static final String LRU_ORDER_BY =
      JournalTable.Columns.LAST_MODIFIED_TIME + " ASC, rowid ASC";

  private static final String SUM_SIZE_WHERE_NOT_PENDING_DELETE =
      "SELECT SUM("
          + JournalTable.Columns.SIZE
          + ") FROM "
          + JournalTable.TABLE_NAME
          + " WHERE "
          + JournalTable.Columns.PENDING_DELETE
          + " = 0";

  private static final String[] PENDING_DELETE_PROJECTION = new String[] {JournalTable.Columns.KEY};

  static final int DELETE_BATCH_SIZE = 200;

  private final DiskCacheDbHelper dbHelper;
  private final SqliteStatementPool statementPool;
  private final Clock clock;
  private final Handler updateTimesHandler;
  private final SizeJournal sizeJournal;

  Journal(
      DiskCacheDbHelper dbHelper,
      Looper workThreadLooper,
      int updateModifiedTimeBatchSize,
      Clock clock) {
    this.dbHelper = dbHelper;
    this.sizeJournal = new SizeJournal(dbHelper);
    statementPool = new SqliteStatementPool(dbHelper);
    this.clock = clock;

    updateTimesHandler =
        new Handler(
            workThreadLooper,
            new UpdateTimesCallback(dbHelper, updateModifiedTimeBatchSize, clock));
  }

  long getCurrentSizeBytes() {
    return sizeJournal.getCacheSizeBytes();
  }

  void open() {
    sizeJournal.open();
  }

  void clear() {
    SQLiteDatabase db = dbHelper.getWritableDatabase();
    SizeSQLiteTransactionListener sizeListener = sizeJournal.prepareSizeTransaction();
    db.beginTransactionWithListenerNonExclusive(sizeListener);
    try {
      db.delete(JournalTable.TABLE_NAME, null /*whereClause*/, null /*whereArgs*/);
      sizeJournal.clearInTransaction(sizeListener);
      db.setTransactionSuccessful();
    } finally {
      db.endTransaction();
      sizeJournal.endSizeTransaction(sizeListener);
    }
  }

  void get(String key) {
    updateTimesHandler.obtainMessage(MessageIds.ADD_LAST_MODIFIED_KEY, key).sendToTarget();
  }

  void put(String key, long sizeBytes) {
    Preconditions.checkArgument(!TextUtils.isEmpty(key));
    SQLiteDatabase db = dbHelper.getWritableDatabase();
    long modifiedTime = clock.currentTimeMillis();
    SQLiteStatement insertIgnoreStatement = statementPool.obtain(INSERT_OR_IGNORE_KEY_SQL);
    bindPutStatement(insertIgnoreStatement, key, modifiedTime, sizeBytes);

    SQLiteStatement selectSizeStatement = null;
    SQLiteStatement replaceStatement = null;
    SizeSQLiteTransactionListener sizeListener = sizeJournal.prepareSizeTransaction();
    db.beginTransactionWithListenerNonExclusive(sizeListener);
    try {
      long insertedRowId = insertIgnoreStatement.executeInsert();
      final long sizeDelta;
      if (insertedRowId != -1L) {
        sizeDelta = sizeBytes;
      } else {
        selectSizeStatement = statementPool.obtain(SELECT_ENTRY_SIZE_NOT_PENDING_SQL);
        selectSizeStatement.bindString(SELECT_ENTRY_SIZE_NOT_PENDING_KEY_IDX, key);
        long existingNonPendingSize;
        try {
          existingNonPendingSize = selectSizeStatement.simpleQueryForLong();
        } catch (SQLiteDoneException e) {
          existingNonPendingSize = 0L;
        }

        replaceStatement = statementPool.obtain(INSERT_NEW_KEY_SQL);
        bindPutStatement(replaceStatement, key, modifiedTime, sizeBytes);
        replaceStatement.executeInsert();

        sizeDelta = sizeBytes - existingNonPendingSize;
      }
      if (sizeDelta != 0L) {
        sizeJournal.incrementSizeInTransaction(sizeListener, sizeDelta);
      }
      db.setTransactionSuccessful();
    } finally {
      db.endTransaction();
      statementPool.offer(INSERT_OR_IGNORE_KEY_SQL, insertIgnoreStatement);
      if (selectSizeStatement != null) {
        statementPool.offer(SELECT_ENTRY_SIZE_NOT_PENDING_SQL, selectSizeStatement);
      }
      if (replaceStatement != null) {
        statementPool.offer(INSERT_NEW_KEY_SQL, replaceStatement);
      }
      sizeJournal.endSizeTransaction(sizeListener);
    }
  }

  private static void bindPutStatement(
      SQLiteStatement statement, String key, long modifiedTime, long sizeBytes) {
    statement.bindString(INSERT_NEW_KEY_KEY_IDX, key);
    statement.bindLong(INSERT_NEW_KEY_MODIFIED_TIME_IDX, modifiedTime);
    statement.bindLong(INSERT_NEW_KEY_SIZE_IDX, sizeBytes);
  }

  List<String> getPendingDeleteKeys() {
    List<String> result = new ArrayList<>();
    SQLiteDatabase db = dbHelper.getReadableDatabase();
    try (Cursor cursor =
        db.query(
            JournalTable.TABLE_NAME,
            PENDING_DELETE_PROJECTION,
            WHERE_PENDING_DELETE,
            null /*selectionArgs*/,
            null /*groupBy*/,
            null /*having*/,
            null /*orderBy*/)) {
      int keyIdx = cursor.getColumnIndexOrThrow(JournalTable.Columns.KEY);
      while (cursor.moveToNext()) {
        String key = cursor.getString(keyIdx);
        if (TextUtils.isEmpty(key)) {
          if (LOG_WARN) {
            Log.w(TAG, "Found empty or null key: %s, skipping delete: " + key);
          }
        } else {
          result.add(key);
        }
      }
    }
    return result;
  }

  List<String> getLeastRecentlyUsed(long targetByteCount) {
    if (targetByteCount <= 0) {
      return new ArrayList<>();
    }
    SQLiteDatabase db = dbHelper.getReadableDatabase();
    List<String> keys = new ArrayList<>();
    long currentByteCount = 0;
    try (Cursor cursor =
        db.query(
            JournalTable.TABLE_NAME,
            LRU_PROJECTION,
            LRU_WHERE,
            null /*selectionArgs*/,
            null /*groupBy*/,
            null /*having*/,
            LRU_ORDER_BY)) {
      int keyIdx = cursor.getColumnIndexOrThrow(JournalTable.Columns.KEY);
      int sizeIdx = cursor.getColumnIndexOrThrow(JournalTable.Columns.SIZE);
      while (cursor.moveToNext() && currentByteCount < targetByteCount) {
        keys.add(cursor.getString(keyIdx));
        currentByteCount += cursor.getLong(sizeIdx);
      }
    }

    // A concurrent delete()/clear() or a temporary mismatch between the tracked cache size and the
    // rows remaining in the journal can leave fewer bytes than targetByteCount. Return whatever
    // entries are available rather than crashing the background thread.
    if (currentByteCount < targetByteCount && LOG_WARN) {
      Log.w(
          TAG,
          "Size mismatch"
              + ", expected to be able to evict at least "
              + targetByteCount
              + " bytes"
              + ", but only found "
              + currentByteCount
              + " bytes worth of entries!");
    }

    return keys;
  }

  List<String> getStaleEntries(long staleTimeThresholdMs) {
    SQLiteDatabase db = dbHelper.getReadableDatabase();
    List<String> keys = new ArrayList<>();
    try (Cursor cursor =
        db.query(
            JournalTable.TABLE_NAME,
            STALE_PROJECTION,
            STALE_WHERE,
            new String[] {String.valueOf(staleTimeThresholdMs)},
            null /*groupBy*/,
            null /*having*/,
            null /*orderBy*/)) {
      int keyIdx = cursor.getColumnIndexOrThrow(JournalTable.Columns.KEY);
      while (cursor.moveToNext()) {
        keys.add(cursor.getString(keyIdx));
      }
    }
    return keys;
  }

  /**
   * Removes the pending entry from the journal for the given key and returns the size in bytes of
   * the entry, or returns 0 if no such entry exists.
   */
  void abortPut(String key) {
    SQLiteDatabase db = dbHelper.getWritableDatabase();
    SQLiteStatement selectAbortSizeStatement = statementPool.obtain(SELECT_ABORT_SIZE_SQL);
    selectAbortSizeStatement.bindString(SELECT_ABORT_SIZE_KEY_IDX, key);
    SQLiteStatement deleteEntryStatement = null;

    SizeSQLiteTransactionListener sizeListener = sizeJournal.prepareSizeTransaction();
    db.beginTransactionWithListenerNonExclusive(sizeListener);
    try {
      // We may be asked to abort a put that failed before the entry was updated, so we will
      // occasionally fail to find the entry here.
      long entrySize;
      try {
        entrySize = selectAbortSizeStatement.simpleQueryForLong();
      } catch (SQLiteDoneException e) {
        return;
      }
      deleteEntryStatement = statementPool.obtain(DELETE_ENTRY_SQL);
      deleteEntryStatement.bindString(DELETE_ENTRY_KEY_IDX, key);
      int deleted = deleteEntryStatement.executeUpdateDelete();
      if (deleted != 1) {
        throw new IllegalStateException(
            "Failed to delete entry"
                + ", key: "
                + key
                + ", size: "
                + entrySize
                + ", actually deleted: "
                + deleted);
      }
      // If the item is pending delete its size is 0 here - skip decrementing.
      if (entrySize != 0) {
        sizeJournal.decrementSizeInTransaction(sizeListener, entrySize);
      }
      db.setTransactionSuccessful();
    } finally {
      db.endTransaction();
      statementPool.offer(SELECT_ABORT_SIZE_SQL, selectAbortSizeStatement);
      if (deleteEntryStatement != null) {
        statementPool.offer(DELETE_ENTRY_SQL, deleteEntryStatement);
      }
      sizeJournal.endSizeTransaction(sizeListener);
    }
  }

  void delete(List<String> keys) {
    if (keys.isEmpty()) {
      return;
    }
    if (keys.size() == 1) {
      String key = keys.get(0);
      SQLiteStatement deleteStatement = statementPool.obtain(DELETE_PENDING_KEY_SQL);
      deleteStatement.bindString(DELETE_PENDING_KEY_IDX, key);
      try {
        int deleted = deleteStatement.executeUpdateDelete();
        if (deleted != 1 && LOG_WARN) {
          Log.w(TAG, "Failed to delete expected entry, key: " + key + ", deleted: " + deleted);
        }
      } finally {
        statementPool.offer(DELETE_PENDING_KEY_SQL, deleteStatement);
      }
      return;
    }

    SQLiteDatabase db = dbHelper.getWritableDatabase();
    for (int startPosition = 0; startPosition < keys.size(); startPosition += DELETE_BATCH_SIZE) {
      int endPosition = Math.min(keys.size(), startPosition + DELETE_BATCH_SIZE);
      List<String> batch =
          startPosition == 0 && endPosition == keys.size()
              ? keys
              : keys.subList(startPosition, endPosition);
      int batchSize = batch.size();
      if (batchSize == 0) {
        if (LOG_WARN) {
          Log.w(
              TAG,
              "Unexpectedly 0 sized batch between: "
                  + startPosition
                  + " and endPosition: "
                  + endPosition);
        }
        continue;
      }
      String[] keysToDelete = batch.toArray(new String[batchSize]);
      db.beginTransactionNonExclusive();
      try {
        int deleted =
            db.delete(
                JournalTable.TABLE_NAME,
                WHERE_PENDING_DELETE + " AND " + buildKeySelectionSet(batchSize),
                keysToDelete);
        if (deleted != keysToDelete.length && LOG_WARN) {
          Log.w(
              TAG,
              "Failed to delete all expected entries"
                  + ", expected: "
                  + keysToDelete.length
                  + ", deleted: "
                  + deleted);
        }
        db.setTransactionSuccessful();
      } finally {
        db.endTransaction();
      }
    }
  }

  private static String buildKeySelectionSet(int count) {
    Preconditions.checkArgument(count > 0);
    String prefix = " IN(";
    String postfix = "?)";
    // (?,?,?), so 2 characters per item, except for the last one which is one character.
    int commaSeparatedCount = count - 1;
    StringBuilder sb =
        new StringBuilder(
                JournalTable.Columns.KEY.length()
                    + prefix.length()
                    + (2 * commaSeparatedCount)
                    + postfix.length())
            .append(JournalTable.Columns.KEY)
            .append(prefix);
    for (int i = 0; i < commaSeparatedCount; i++) {
      sb.append("?,");
    }
    return sb.append(postfix).toString();
  }

  void markPendingDelete(List<String> keys) {
    if (keys.isEmpty()) {
      return;
    }
    SQLiteDatabase db = dbHelper.getWritableDatabase();
    if (keys.size() == 1) {
      String key = keys.get(0);
      SQLiteStatement selectSizeStatement =
          statementPool.obtain(SELECT_ENTRY_SIZE_NOT_PENDING_SQL);
      selectSizeStatement.bindString(SELECT_ENTRY_SIZE_NOT_PENDING_KEY_IDX, key);
      SQLiteStatement markPendingStatement = null;
      SizeSQLiteTransactionListener sizeListener = sizeJournal.prepareSizeTransaction();
      db.beginTransactionWithListenerNonExclusive(sizeListener);
      try {
        long entrySize;
        try {
          entrySize = selectSizeStatement.simpleQueryForLong();
        } catch (SQLiteDoneException e) {
          return;
        }
        if (entrySize != 0L) {
          sizeJournal.decrementSizeInTransaction(sizeListener, entrySize);
        }
        markPendingStatement = statementPool.obtain(MARK_PENDING_DELETE_KEY_SQL);
        markPendingStatement.bindString(MARK_PENDING_DELETE_KEY_IDX, key);
        markPendingStatement.executeUpdateDelete();
        db.setTransactionSuccessful();
      } finally {
        db.endTransaction();
        statementPool.offer(SELECT_ENTRY_SIZE_NOT_PENDING_SQL, selectSizeStatement);
        if (markPendingStatement != null) {
          statementPool.offer(MARK_PENDING_DELETE_KEY_SQL, markPendingStatement);
        }
        sizeJournal.endSizeTransaction(sizeListener);
      }
      return;
    }

    for (int startPosition = 0; startPosition < keys.size(); startPosition += DELETE_BATCH_SIZE) {
      int endPosition = Math.min(keys.size(), startPosition + DELETE_BATCH_SIZE);
      List<String> batch =
          startPosition == 0 && endPosition == keys.size()
              ? keys
              : keys.subList(startPosition, endPosition);
      int batchSize = batch.size();

      String[] keysToDelete = batch.toArray(new String[batchSize]);
      String keySelectionSet = buildKeySelectionSet(batchSize);
      SizeSQLiteTransactionListener sizeListener = sizeJournal.prepareSizeTransaction();
      db.beginTransactionWithListenerNonExclusive(sizeListener);
      try {
        long sumOfSizesOfNewlyPendingEntries =
            DatabaseUtils.longForQuery(
                db, SUM_SIZE_WHERE_NOT_PENDING_DELETE + " AND " + keySelectionSet, keysToDelete);
        if (sumOfSizesOfNewlyPendingEntries != 0L) {
          sizeJournal.decrementSizeInTransaction(sizeListener, sumOfSizesOfNewlyPendingEntries);
        }
        db.execSQL(
            "UPDATE "
                + JournalTable.TABLE_NAME
                + " SET "
                + JournalTable.Columns.PENDING_DELETE
                + " = 1 WHERE "
                + WHERE_NOT_PENDING_DELETE
                + " AND "
                + keySelectionSet,
            keysToDelete);
        db.setTransactionSuccessful();
      } finally {
        db.endTransaction();
        sizeJournal.endSizeTransaction(sizeListener);
      }
    }
  }

  private static class UpdateTimesCallback implements Handler.Callback {
    private final SQLiteOpenHelper dbHelper;
    private final int updateModifiedTimeBatchSize;
    private final List<String> keysToUpdate;
    private final String batchUpdatedModifiedTimeSql;
    private final Clock clock;

    private SQLiteStatement sqlStatement;

    UpdateTimesCallback(SQLiteOpenHelper dbHelper, int updateModifiedTimeBatchSize, Clock clock) {
      this.clock = clock;
      Preconditions.checkArgument(updateModifiedTimeBatchSize > 0);
      this.dbHelper = dbHelper;
      this.updateModifiedTimeBatchSize = updateModifiedTimeBatchSize;
      keysToUpdate = new ArrayList<>(updateModifiedTimeBatchSize);

      batchUpdatedModifiedTimeSql =
          "UPDATE "
              + JournalTable.TABLE_NAME
              + " SET "
              + JournalTable.Columns.LAST_MODIFIED_TIME
              + " = ?"
              + " WHERE "
              + buildKeySelectionSet(updateModifiedTimeBatchSize);
    }

    private SQLiteStatement getSqlStatement() {
      if (sqlStatement == null) {
        sqlStatement = dbHelper.getWritableDatabase().compileStatement(batchUpdatedModifiedTimeSql);
      }
      return sqlStatement;
    }

    private void updateTimes() {
      long startTime = LOG_VERBOSE ? clock.currentTimeMillis() : 0L;
      SQLiteStatement statement = getSqlStatement();
      long modifiedTime = clock.currentTimeMillis();
      statement.bindLong(1, modifiedTime);
      int size = Math.min(keysToUpdate.size(), updateModifiedTimeBatchSize);
      for (int i = 0; i < size; i++) {
        String key = keysToUpdate.get(i);
        // 1 indexed, with the modified time as the first argument.
        statement.bindString(i + 2, key);
      }
      try {
        int updated = statement.executeUpdateDelete();
        if (updated != updateModifiedTimeBatchSize && LOG_DEBUG) {
          // This can happen in one of two cases:
          // 1. Files are deleted out from under us (by the system), triggering a cache rebuild.
          // 2. The corresponding entries are evicted while they're in the get queue.
          Log.d(
              TAG,
              "Failed to update modified time for all rows"
                  + ", time: "
                  + modifiedTime
                  + ", expected: "
                  + updateModifiedTimeBatchSize
                  + ", actually updated: "
                  + updated
                  + ", unique keys: "
                  + size);
        }
      } finally {
        statement.clearBindings();
      }

      if (LOG_VERBOSE) {
        Log.v(
            TAG,
            "Completed update times with "
                + size
                + " updates in "
                + (clock.currentTimeMillis() - startTime));
      }
    }

    @Override
    public boolean handleMessage(Message msg) {
      if (msg.what != MessageIds.ADD_LAST_MODIFIED_KEY) {
        return false;
      }
      String updatedKey = (String) msg.obj;
      if (updatedKey != null && !keysToUpdate.contains(updatedKey)) {
        keysToUpdate.add(updatedKey);
      }
      if (keysToUpdate.size() >= updateModifiedTimeBatchSize) {
        try {
          updateTimes();
        } catch (SQLiteException e) {
          if (LOG_WARN) {
            Log.w(TAG, "Failed to update last modified times", e);
          }
        } finally {
          keysToUpdate.clear();
        }
      }

      return true;
    }
  }
}
