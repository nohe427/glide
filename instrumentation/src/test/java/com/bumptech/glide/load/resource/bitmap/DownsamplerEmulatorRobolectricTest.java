package com.bumptech.glide.load.resource.bitmap;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;

import android.graphics.Bitmap;
import android.graphics.Bitmap.CompressFormat;
import androidx.annotation.NonNull;
import androidx.exifinterface.media.ExifInterface;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.engine.Resource;
import com.bumptech.glide.test.DownsamplerEmulatorSupport;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FilterInputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.GraphicsMode.Mode;

/**
 * Robolectric regression tests for Issue #421 verifying temp-file / intermediate-stream cleanup on
 * {@link DownsamplerEmulatorSupport#openTempJpegFileStream} failures and {@link InputStream}
 * closure around {@link Downsampler#decode}.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
@GraphicsMode(Mode.NATIVE)
public final class DownsamplerEmulatorRobolectricTest {

  @Rule public final TemporaryFolder tempFolder = new TemporaryFolder();

  @Test
  public void openTempJpegFileStream_happyPath_unlinksTempFileAndDecodesWithExif()
      throws Exception {
    File cacheDir = tempFolder.newFolder("cache_happy");
    Downsampler downsampler = DownsamplerEmulatorSupport.buildDownsampler();
    Options options = new Options().set(DownsampleStrategy.OPTION, DownsampleStrategy.FIT_CENTER);

    try (InputStream is =
        DownsamplerEmulatorSupport.openTempJpegFileStream(
            cacheDir, 100, 60, ExifInterface.ORIENTATION_ROTATE_90, /* hasGainmap= */ false)) {
      assertThat(cacheDir.listFiles()).isEmpty();
      Resource<Bitmap> decoded = downsampler.decode(is, 100, 60, options);
      Bitmap bitmap = decoded.get();
      try {
        assertThat(bitmap.getWidth()).isEqualTo(100);
        assertThat(bitmap.getHeight()).isEqualTo(60);
      } finally {
        bitmap.recycle();
      }
    }
    assertThat(cacheDir.listFiles()).isEmpty();
  }

  @Test
  public void openTempJpegFileStream_whenWriteFails_closesOutputRecyclesBitmapAndDeletesTempFile()
      throws Exception {
    File cacheDir = tempFolder.newFolder("cache_write_fail");
    AtomicBoolean outputClosed = new AtomicBoolean(false);
    AtomicReference<Bitmap> createdBitmap = new AtomicReference<>();

    assertThrows(
        IllegalStateException.class,
        () ->
            DownsamplerEmulatorSupport.openTempJpegFileStream(
                cacheDir,
                40,
                40,
                ExifInterface.ORIENTATION_NORMAL,
                /* hasGainmap= */ false,
                file ->
                    trackingOutputStream(
                        new BufferedOutputStream(new FileOutputStream(file)), outputClosed),
                (bitmap, os) -> {
                  createdBitmap.set(bitmap);
                  os.write(1);
                  throw new IOException("Simulated write failure");
                },
                (file, orientation) -> {
                  // Unused when write fails.
                },
                file -> new BufferedInputStream(new FileInputStream(file)),
                File::delete));

    assertThat(outputClosed.get()).isTrue();
    assertThat(createdBitmap.get()).isNotNull();
    assertThat(createdBitmap.get().isRecycled()).isTrue();
    assertThat(cacheDir.listFiles()).isEmpty();
  }

  @Test
  public void openTempJpegFileStream_whenCompressReturnsFalse_cleansUpTempFileAndBitmap()
      throws Exception {
    File cacheDir = tempFolder.newFolder("cache_compress_false");
    AtomicBoolean outputClosed = new AtomicBoolean(false);
    AtomicReference<Bitmap> createdBitmap = new AtomicReference<>();

    assertThrows(
        IllegalStateException.class,
        () ->
            DownsamplerEmulatorSupport.openTempJpegFileStream(
                cacheDir,
                40,
                40,
                ExifInterface.ORIENTATION_NORMAL,
                /* hasGainmap= */ false,
                file ->
                    trackingOutputStream(
                        new BufferedOutputStream(new FileOutputStream(file)), outputClosed),
                (bitmap, os) -> {
                  createdBitmap.set(bitmap);
                  return false;
                },
                (file, orientation) -> {
                  // Unused when compress returns false.
                },
                file -> new BufferedInputStream(new FileInputStream(file)),
                File::delete));

    assertThat(outputClosed.get()).isTrue();
    assertThat(createdBitmap.get()).isNotNull();
    assertThat(createdBitmap.get().isRecycled()).isTrue();
    assertThat(cacheDir.listFiles()).isEmpty();
  }

  @Test
  public void openTempJpegFileStream_whenExifWriteThrows_deletesTempFileAndRecyclesBitmap()
      throws Exception {
    File cacheDir = tempFolder.newFolder("cache_exif_fail");
    AtomicBoolean outputClosedBeforeExif = new AtomicBoolean(false);
    AtomicReference<Bitmap> createdBitmap = new AtomicReference<>();

    assertThrows(
        IllegalStateException.class,
        () ->
            DownsamplerEmulatorSupport.openTempJpegFileStream(
                cacheDir,
                40,
                40,
                ExifInterface.ORIENTATION_ROTATE_90,
                /* hasGainmap= */ false,
                file ->
                    trackingOutputStream(
                        new BufferedOutputStream(new FileOutputStream(file)),
                        outputClosedBeforeExif),
                (bitmap, os) -> {
                  createdBitmap.set(bitmap);
                  return bitmap.compress(CompressFormat.JPEG, /* quality= */ 100, os);
                },
                (file, orientation) -> {
                  assertThat(outputClosedBeforeExif.get()).isTrue();
                  throw new IOException("Simulated EXIF failure");
                },
                file -> new BufferedInputStream(new FileInputStream(file)),
                File::delete));

    assertThat(createdBitmap.get()).isNotNull();
    assertThat(createdBitmap.get().isRecycled()).isTrue();
    assertThat(cacheDir.listFiles()).isEmpty();
  }

  @Test
  public void openTempJpegFileStream_whenDeleteFails_closesOpenedInputStreamAndCleansUp()
      throws Exception {
    File cacheDir = tempFolder.newFolder("cache_delete_fail");
    AtomicInteger openStreamCloseCount = new AtomicInteger(0);

    IllegalStateException error =
        assertThrows(
            IllegalStateException.class,
            () ->
                DownsamplerEmulatorSupport.openTempJpegFileStream(
                    cacheDir,
                    40,
                    40,
                    ExifInterface.ORIENTATION_NORMAL,
                    /* hasGainmap= */ false,
                    file -> new BufferedOutputStream(new FileOutputStream(file)),
                    (bitmap, os) -> bitmap.compress(CompressFormat.JPEG, /* quality= */ 100, os),
                    (file, orientation) -> {
                      // No EXIF attributes required for delete failure check.
                    },
                    file ->
                        new TrackingInputStream(
                            new BufferedInputStream(new FileInputStream(file)),
                            openStreamCloseCount),
                    file -> false));

    assertThat(error).hasMessageThat().contains("Failed to delete:");
    assertThat(openStreamCloseCount.get()).isEqualTo(1);
    assertThat(cacheDir.listFiles()).isEmpty();
  }

  @Test
  public void downsamplerDecode_doesNotCloseCallerStream_tryWithResourcesClosesOnSuccessAndError()
      throws Exception {
    File cacheDir = tempFolder.newFolder("cache_decode_lifecycle");
    Downsampler downsampler = DownsamplerEmulatorSupport.buildDownsampler();
    Options options = new Options().set(DownsampleStrategy.OPTION, DownsampleStrategy.FIT_CENTER);

    // 1. Direct Downsampler.decode() leaves caller stream open (root cause of #421 FD leak).
    AtomicInteger directCloseCount = new AtomicInteger(0);
    TrackingInputStream directStream =
        new TrackingInputStream(
            DownsamplerEmulatorSupport.openTempJpegFileStream(
                cacheDir, 100, 100, ExifInterface.ORIENTATION_NORMAL, /* hasGainmap= */ false),
            directCloseCount);
    Bitmap decodedBitmap = downsampler.decode(directStream, 50, 50, options).get();
    try {
      assertThat(decodedBitmap).isNotNull();
    } finally {
      decodedBitmap.recycle();
    }
    assertThat(directCloseCount.get()).isEqualTo(0);
    directStream.close();
    assertThat(directCloseCount.get()).isEqualTo(1);

    // 2. Try-with-resources (matching DownsamplerEmulatorTest.runScaleTest) closes on every decode
    // across multiple orientations, and also closes when Downsampler.decode throws.
    int[] orientations =
        new int[] {
          ExifInterface.ORIENTATION_UNDEFINED,
          ExifInterface.ORIENTATION_NORMAL,
          ExifInterface.ORIENTATION_ROTATE_90,
          ExifInterface.ORIENTATION_ROTATE_270
        };
    for (int orientation : orientations) {
      AtomicInteger closeCount = new AtomicInteger(0);
      try (InputStream is =
          new TrackingInputStream(
              DownsamplerEmulatorSupport.openTempJpegFileStream(
                  cacheDir, 100, 60, orientation, /* hasGainmap= */ false),
              closeCount)) {
        Bitmap bitmap = downsampler.decode(is, 100, 60, options).get();
        try {
          assertThat(bitmap.getWidth()).isEqualTo(100);
          assertThat(bitmap.getHeight()).isEqualTo(60);
        } finally {
          bitmap.recycle();
        }
      }
      assertThat(closeCount.get()).isEqualTo(1);
    }

    AtomicInteger failingCloseCount = new AtomicInteger(0);
    assertThrows(
        IOException.class,
        () -> {
          try (InputStream failingStream =
              new TrackingInputStream(
                  DownsamplerEmulatorSupport.openTempJpegFileStream(
                      cacheDir, 60, 60, ExifInterface.ORIENTATION_NORMAL, /* hasGainmap= */ false),
                  failingCloseCount) {
                @Override
                public int read(@NonNull byte[] b, int off, int len) throws IOException {
                  throw new IOException("Simulated stream read failure");
                }
              }) {
            downsampler.decode(failingStream, 60, 60, options);
          }
        });
    assertThat(failingCloseCount.get()).isEqualTo(1);
    assertThat(cacheDir.listFiles()).isEmpty();
  }

  private static OutputStream trackingOutputStream(
      OutputStream delegate, AtomicBoolean closedFlag) {
    return new FilterOutputStream(delegate) {
      @Override
      public void close() throws IOException {
        closedFlag.set(true);
        super.close();
      }
    };
  }

  private static class TrackingInputStream extends FilterInputStream {
    private final AtomicInteger closeCount;

    TrackingInputStream(InputStream in, AtomicInteger closeCount) {
      super(in);
      this.closeCount = closeCount;
    }

    @Override
    public void close() throws IOException {
      closeCount.incrementAndGet();
      super.close();
    }
  }
}
