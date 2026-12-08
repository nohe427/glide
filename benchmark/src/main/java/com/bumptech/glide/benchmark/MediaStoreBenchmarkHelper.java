package com.bumptech.glide.benchmark;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import androidx.annotation.Nullable;
import androidx.annotation.RawRes;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** Shared MediaStore and resource URI helpers for Android microbenchmarks. */
public final class MediaStoreBenchmarkHelper {
  static final int IO_BUFFER_SIZE_BYTES = 1024 * 1024;

  private MediaStoreBenchmarkHelper() {}

  public static Uri resourceUriFromId(Context context, @RawRes int resourceId) {
    return new Uri.Builder()
        .scheme(ContentResolver.SCHEME_ANDROID_RESOURCE)
        .authority(context.getPackageName())
        .appendPath(context.getResources().getResourceTypeName(resourceId))
        .appendPath(context.getResources().getResourceEntryName(resourceId))
        .build();
  }

  @Nullable
  public static Uri insertMediaStoreImage(Context context, @RawRes int rawResId)
      throws IOException {
    ContentResolver resolver = context.getContentResolver();
    ContentValues values = new ContentValues();
    values.put(
        MediaStore.MediaColumns.DISPLAY_NAME,
        "glide_benchmark_" + rawResId + "_" + System.nanoTime() + ".jpg");
    values.put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg");
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      values.put(MediaStore.MediaColumns.IS_PENDING, 1);
    }

    final Uri insertedUri;
    try {
      insertedUri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
    } catch (SecurityException | IllegalArgumentException | UnsupportedOperationException e) {
      return null;
    }
    if (insertedUri == null) {
      return null;
    }

    boolean success = false;
    try {
      try (InputStream is = context.getResources().openRawResource(rawResId);
          OutputStream os = resolver.openOutputStream(insertedUri)) {
        if (os == null) {
          return null;
        }
        copyStream(is, os, new byte[IO_BUFFER_SIZE_BYTES]);
      }
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        ContentValues publishValues = new ContentValues();
        publishValues.put(MediaStore.MediaColumns.IS_PENDING, 0);
        resolver.update(insertedUri, publishValues, /* where= */ null, /* selectionArgs= */ null);
      }
      success = true;
      return insertedUri;
    } catch (SecurityException | IllegalArgumentException | UnsupportedOperationException e) {
      return null;
    } finally {
      if (!success) {
        deleteMediaStoreUri(context, insertedUri);
      }
    }
  }

  public static boolean deleteMediaStoreUri(Context context, @Nullable Uri mediaStoreUri) {
    if (mediaStoreUri == null) {
      return false;
    }
    try {
      return context
              .getContentResolver()
              .delete(mediaStoreUri, /* where= */ null, /* selectionArgs= */ null)
          > 0;
    } catch (SecurityException | IllegalArgumentException | UnsupportedOperationException e) {
      return false;
    }
  }

  @Nullable
  @SuppressWarnings("deprecation") // Queries MediaStore DATA column for legacy filepath benchmarks.
  public static String getMediaStoreFilepath(Context context, @Nullable Uri mediaStoreUri) {
    if (mediaStoreUri == null) {
      return null;
    }
    String[] projection = new String[] {MediaStore.Images.Media.DATA};
    final Cursor cursor;
    try {
      cursor =
          context
              .getContentResolver()
              .query(
                  mediaStoreUri,
                  projection,
                  /* selection= */ null,
                  /* selectionArgs= */ null,
                  /* sortOrder= */ null);
    } catch (SecurityException | IllegalArgumentException | UnsupportedOperationException e) {
      return null;
    }
    if (cursor == null) {
      return null;
    }
    try {
      if (!cursor.moveToFirst()) {
        return null;
      }
      int columnIndex = cursor.getColumnIndex(MediaStore.Images.Media.DATA);
      if (columnIndex < 0) {
        return null;
      }
      String filepath = cursor.getString(columnIndex);
      if (filepath == null || filepath.isEmpty()) {
        return null;
      }
      return filepath;
    } catch (SecurityException | IllegalArgumentException | UnsupportedOperationException e) {
      return null;
    } finally {
      cursor.close();
    }
  }

  public static File createTempCacheFile(
      Context context, @Nullable Uri sourceUri, @RawRes int fallbackRawResId, byte[] buffer)
      throws IOException {
    File tempFile = File.createTempFile("tempBenchmarkModel", ".jpg", context.getCacheDir());
    InputStream sourceStream = null;
    if (sourceUri != null) {
      try {
        sourceStream = context.getContentResolver().openInputStream(sourceUri);
      } catch (SecurityException | IllegalArgumentException | IOException ignored) {
        sourceStream = null;
      }
    }
    if (sourceStream == null) {
      sourceStream = context.getResources().openRawResource(fallbackRawResId);
    }
    try (InputStream is = sourceStream;
        OutputStream os = new FileOutputStream(tempFile)) {
      copyStream(is, os, buffer);
    } catch (IOException | RuntimeException e) {
      tempFile.delete();
      throw e;
    }
    return tempFile;
  }

  public static void copyStream(InputStream is, OutputStream os, byte[] buffer)
      throws IOException {
    int read;
    while ((read = is.read(buffer, /* off= */ 0, buffer.length)) != -1) {
      os.write(buffer, /* off= */ 0, read);
    }
    os.flush();
  }

  public static void readFully(InputStream is, byte[] buffer) throws IOException {
    while (is.read(buffer, /* off= */ 0, buffer.length) != -1) {
      // Continue reading until EOF.
    }
  }
}
