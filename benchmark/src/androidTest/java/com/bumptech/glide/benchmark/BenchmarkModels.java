package com.bumptech.glide.benchmark;

import android.app.Application;
import android.net.Uri;
import androidx.annotation.RawRes;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.bumptech.glide.benchmark.GlideBenchmarkRule.AfterStep;
import com.bumptech.glide.benchmark.GlideBenchmarkRule.BeforeStep;
import com.bumptech.glide.benchmark.data.DataOpener.FileOpener;
import java.io.File;
import java.io.IOException;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Tests that simulate the complete Glide flow by providing supported Model types directly to Glide.
 *
 * <p>While these benchmarks most directly mimic Glide's current behavior, they have some additional
 * noise due to the large number of steps involved. Other benchmarks in this project may be more
 * targeted and provide more accurate results for smaller tweaks.
 */
@RunWith(AndroidJUnit4.class)
public class BenchmarkModels {
  private final Application app = ApplicationProvider.getApplicationContext();
  private final int smallResourceId = R.raw.small;
  private final int hugeHeaderResourceId = R.raw.huge_header;
  @Rule public final GlideBenchmarkRule glideBenchmarkRule = new GlideBenchmarkRule();

  @Test
  public void smallAsCacheFile() throws Exception {
    benchmarkAsCacheFile(smallResourceId);
  }

  @Test
  public void hugeHeaderAsCacheFile() throws Exception {
    benchmarkAsCacheFile(hugeHeaderResourceId);
  }

  @Test
  public void smallAsResourceId() throws Exception {
    benchmarkModel(smallResourceId);
  }

  @Test
  public void hugeHeaderAsResourceId() throws Exception {
    benchmarkModel(hugeHeaderResourceId);
  }

  @Test
  public void smallAsResourceUri() throws Exception {
    Uri uri = MediaStoreBenchmarkHelper.resourceUriFromId(app, smallResourceId);
    benchmarkModel(uri);
  }

  @Test
  public void hugeHeaderAsResourceUri() throws Exception {
    Uri uri = MediaStoreBenchmarkHelper.resourceUriFromId(app, hugeHeaderResourceId);
    benchmarkModel(uri);
  }

  @Test
  public void smallAsMediaStoreUri() throws Exception {
    benchmarkAsMediaStoreUri(smallResourceId);
  }

  @Test
  public void hugeHeaderAsMediaStoreUri() throws Exception {
    benchmarkAsMediaStoreUri(hugeHeaderResourceId);
  }

  @Test
  public void pixel3aAsMediaStoreUri() throws Exception {
    benchmarkAsMediaStoreUri(R.raw.pixel3a_portrait);
  }

  @Test
  public void pixel3aExifRotatedAsMediaStoreUri() throws Exception {
    benchmarkAsMediaStoreUri(R.raw.pixel3a_exif_rotated);
  }

  @Test
  public void pixel3aMvimgExifRotatedAsMediaStoreUri() throws Exception {
    benchmarkAsMediaStoreUri(R.raw.pixel3a_mvimg_exif_rotated);
  }

  @Test
  public void smallAsMediaStoreFilepath() throws Exception {
    benchmarkAsMediaStoreFilepath(smallResourceId);
  }

  @Test
  public void pixel3aAsMediaStoreFilepath() throws Exception {
    benchmarkAsMediaStoreFilepath(R.raw.pixel3a_portrait);
  }

  @Test
  public void pixel3aExifRotatedAsMediaStoreFilepath() throws Exception {
    benchmarkAsMediaStoreFilepath(R.raw.pixel3a_exif_rotated);
  }

  @Test
  public void pixel3aMvimgExifRotatedAsMediaStoreFilepath() throws Exception {
    benchmarkAsMediaStoreFilepath(R.raw.pixel3a_mvimg_exif_rotated);
  }

  @Test
  public void hugeHeaderAsMediaStoreFilepath() throws Exception {
    benchmarkAsMediaStoreFilepath(hugeHeaderResourceId);
  }

  private void benchmarkAsMediaStoreUri(@RawRes int resourceId) throws Exception {
    Uri mediaStoreUri = MediaStoreBenchmarkHelper.insertMediaStoreImage(app, resourceId);
    Assume.assumeNotNull("MediaStore insertion unavailable in this environment", mediaStoreUri);
    try {
      benchmarkModel(mediaStoreUri);
    } finally {
      MediaStoreBenchmarkHelper.deleteMediaStoreUri(app, mediaStoreUri);
    }
  }

  private void benchmarkAsMediaStoreFilepath(@RawRes int resourceId) throws Exception {
    Uri mediaStoreUri = MediaStoreBenchmarkHelper.insertMediaStoreImage(app, resourceId);
    Assume.assumeNotNull("MediaStore insertion unavailable in this environment", mediaStoreUri);
    try {
      String filepath = MediaStoreBenchmarkHelper.getMediaStoreFilepath(app, mediaStoreUri);
      Assume.assumeNotNull("MediaStore filepath unavailable in this environment", filepath);
      benchmarkModel(filepath);
    } finally {
      MediaStoreBenchmarkHelper.deleteMediaStoreUri(app, mediaStoreUri);
    }
  }

  private void benchmarkAsCacheFile(@RawRes final int resourceId) throws Exception {
    final FileOpener fileOpener = new FileOpener();
    glideBenchmarkRule.runBenchmark(
        new BeforeStep<File>() {
          @Override
          public File act() throws IOException {
            return fileOpener.acquire(resourceId);
          }
        },
        new AfterStep<File>() {
          @Override
          public void act(File beforeData) {
            fileOpener.close(beforeData);
          }
        });
  }

  private void benchmarkModel(final Object model) throws Exception {
    glideBenchmarkRule.runBenchmark(
        new BeforeStep<Object>() {
          @Override
          public Object act() {
            return model;
          }
        },
        new AfterStep<Object>() {
          @Override
          public void act(Object beforeData) {}
        });
  }
}
