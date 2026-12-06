package com.bumptech.glide.benchmark;

import android.app.Application;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import androidx.annotation.Nullable;
import androidx.annotation.RawRes;
import androidx.benchmark.BenchmarkState;
import androidx.benchmark.junit4.BenchmarkRule;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.base.Preconditions;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Benchmarks that do not involve Glide just to figure out how media store is behaving on a given
 * device.
 */
@RunWith(AndroidJUnit4.class)
public class BenchmarkMediaStoreData {
  private static final int IO_BUFFER_SIZE_BYTES = 1024 * 1024;

  private final Application app = ApplicationProvider.getApplicationContext();
  @Rule public final BenchmarkRule benchmarkRule = new BenchmarkRule();

  @Nullable private Uri mediaStoreUri;
  @Nullable private File cacheFile;

  @Before
  public void setUp() throws IOException {
    mediaStoreUri = insertMediaStoreImage(app, R.raw.small);
  }

  @After
  public void tearDown() {
    if (cacheFile != null) {
      cacheFile.delete();
      cacheFile = null;
    }
    if (mediaStoreUri != null) {
      try {
        app.getContentResolver()
            .delete(mediaStoreUri, /* where= */ null, /* selectionArgs= */ null);
      } finally {
        mediaStoreUri = null;
      }
    }
  }

  @Test
  public void readCacheFileFully() throws Exception {
    byte[] buffer = new byte[IO_BUFFER_SIZE_BYTES];
    cacheFile = createTempCacheFile(app, mediaStoreUri, R.raw.small, buffer);

    BenchmarkState state = benchmarkRule.getState();
    while (state.keepRunning()) {
      try (InputStream is = new FileInputStream(cacheFile)) {
        readFully(is, buffer);
      }
    }
  }

  @Test
  public void readMediaStoreFileFully() throws Exception {
    Assume.assumeNotNull(
        "MediaStore insertion unavailable in this environment", mediaStoreUri);
    final Uri targetUri = mediaStoreUri;
    byte[] buffer = new byte[IO_BUFFER_SIZE_BYTES];

    BenchmarkState state = benchmarkRule.getState();
    while (state.keepRunning()) {
      try (InputStream is = app.getContentResolver().openInputStream(targetUri)) {
        Preconditions.checkNotNull(is, "Failed to open MediaStore Uri: %s", targetUri);
        readFully(is, buffer);
      }
    }
  }

  @Nullable
  static Uri insertMediaStoreImage(Context context, @RawRes int rawResId) throws IOException {
    ContentResolver resolver = context.getContentResolver();
    ContentValues values = new ContentValues();
    values.put(
        MediaStore.MediaColumns.DISPLAY_NAME,
        "glide_benchmark_small_" + System.nanoTime() + ".jpg");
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
    } catch (SecurityException e) {
      return null;
    } finally {
      if (!success) {
        try {
          resolver.delete(insertedUri, /* where= */ null, /* selectionArgs= */ null);
        } catch (RuntimeException ignored) {
          // Best-effort cleanup of partially written row.
        }
      }
    }
  }

  private static File createTempCacheFile(
      Context context, @Nullable Uri sourceUri, @RawRes int fallbackRawResId, byte[] buffer)
      throws IOException {
    File tempFile = File.createTempFile("tempBenchmarkModel", ".jpg", context.getCacheDir());
    InputStream sourceStream = null;
    if (sourceUri != null) {
      try {
        sourceStream = context.getContentResolver().openInputStream(sourceUri);
      } catch (SecurityException | IOException ignored) {
        sourceStream = null;
      }
    }
    if (sourceStream == null) {
      sourceStream = context.getResources().openRawResource(fallbackRawResId);
    }
    try (InputStream is = sourceStream;
        OutputStream os = new FileOutputStream(tempFile)) {
      copyStream(is, os, buffer);
    }
    return tempFile;
  }

  private static void copyStream(InputStream is, OutputStream os, byte[] buffer)
      throws IOException {
    int read;
    while ((read = is.read(buffer, /* off= */ 0, buffer.length)) != -1) {
      os.write(buffer, /* off= */ 0, read);
    }
    os.flush();
  }

  private static void readFully(InputStream is, byte[] buffer) throws IOException {
    while (is.read(buffer, /* off= */ 0, buffer.length) != -1) {
      // Continue reading until EOF.
    }
  }
}
