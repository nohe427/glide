package com.bumptech.glide.benchmark;

import android.app.Application;
import android.net.Uri;
import androidx.annotation.Nullable;
import androidx.benchmark.BenchmarkState;
import androidx.benchmark.junit4.BenchmarkRule;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.base.Preconditions;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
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
  private final Application app = ApplicationProvider.getApplicationContext();
  @Rule public final BenchmarkRule benchmarkRule = new BenchmarkRule();

  @Nullable private Uri mediaStoreUri;
  @Nullable private File cacheFile;

  @Before
  public void setUp() throws IOException {
    mediaStoreUri = MediaStoreBenchmarkHelper.insertMediaStoreImage(app, R.raw.small);
  }

  @After
  public void tearDown() {
    if (cacheFile != null) {
      cacheFile.delete();
      cacheFile = null;
    }
    if (mediaStoreUri != null) {
      MediaStoreBenchmarkHelper.deleteMediaStoreUri(app, mediaStoreUri);
      mediaStoreUri = null;
    }
  }

  @Test
  public void readCacheFileFully() throws Exception {
    byte[] buffer = new byte[MediaStoreBenchmarkHelper.IO_BUFFER_SIZE_BYTES];
    cacheFile =
        MediaStoreBenchmarkHelper.createTempCacheFile(app, mediaStoreUri, R.raw.small, buffer);

    BenchmarkState state = benchmarkRule.getState();
    while (state.keepRunning()) {
      try (InputStream is = new FileInputStream(cacheFile)) {
        MediaStoreBenchmarkHelper.readFully(is, buffer);
      }
    }
  }

  @Test
  public void readMediaStoreFileFully() throws Exception {
    Assume.assumeNotNull(
        "MediaStore insertion unavailable in this environment", mediaStoreUri);
    final Uri targetUri = mediaStoreUri;
    byte[] buffer = new byte[MediaStoreBenchmarkHelper.IO_BUFFER_SIZE_BYTES];

    BenchmarkState state = benchmarkRule.getState();
    while (state.keepRunning()) {
      try (InputStream is = app.getContentResolver().openInputStream(targetUri)) {
        Preconditions.checkNotNull(is, "Failed to open MediaStore Uri: %s", targetUri);
        MediaStoreBenchmarkHelper.readFully(is, buffer);
      }
    }
  }
}
