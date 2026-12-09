package com.bumptech.glide.test;

import android.graphics.Bitmap;
import android.graphics.Bitmap.CompressFormat;
import android.graphics.Bitmap.Config;
import android.os.Build.VERSION;
import android.os.Build.VERSION_CODES;
import android.util.DisplayMetrics;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.exifinterface.media.ExifInterface;
import com.bumptech.glide.load.ImageHeaderParser;
import com.bumptech.glide.load.engine.bitmap_recycle.ArrayPool;
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool;
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPoolAdapter;
import com.bumptech.glide.load.engine.bitmap_recycle.LruArrayPool;
import com.bumptech.glide.load.resource.bitmap.DefaultImageHeaderParser;
import com.bumptech.glide.load.resource.bitmap.Downsampler;
import com.bumptech.glide.load.resource.bitmap.TransformationUtils;
import com.bumptech.glide.util.Preconditions;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Collections;
import java.util.List;

/**
 * Shared stream, temporary JPEG file, and {@link Downsampler} construction helpers for {@code
 * DownsamplerEmulatorTest} and Robolectric stream-lifecycle regression tests.
 */
public final class DownsamplerEmulatorSupport {
  private static final int DEFAULT_ARRAY_POOL_SIZE_BYTES = 4 * 1024 * 1024;

  private DownsamplerEmulatorSupport() {
    // Utility class.
  }

  /** Opens a writable {@link OutputStream} backed by {@code file}. */
  @VisibleForTesting
  public interface TempFileOutputStreamOpener {
    @NonNull
    OutputStream open(@NonNull File file) throws IOException;
  }

  /** Compresses a {@link Bitmap} as JPEG into {@code outputStream}. */
  @VisibleForTesting
  public interface BitmapJpegWriter {
    boolean compress(@NonNull Bitmap bitmap, @NonNull OutputStream outputStream) throws IOException;
  }

  /** Writes the EXIF orientation tag onto {@code file}. */
  @VisibleForTesting
  public interface ExifOrientationTagWriter {
    void writeOrientation(@NonNull File file, int exifOrientation) throws IOException;
  }

  /** Opens a readable {@link InputStream} backed by {@code file}. */
  @VisibleForTesting
  public interface TempFileStreamOpener {
    @NonNull
    InputStream open(@NonNull File file) throws IOException;
  }

  /** Unlinks {@code file} after opening an {@link InputStream} to it. */
  @VisibleForTesting
  public interface TempFileDeleter {
    boolean delete(@NonNull File file);
  }

  /** Builds a {@link Downsampler} configured for scaling emulator and Robolectric tests. */
  @NonNull
  public static Downsampler buildDownsampler() {
    List<ImageHeaderParser> parsers =
        Collections.<ImageHeaderParser>singletonList(new DefaultImageHeaderParser());
    DisplayMetrics displayMetrics = new DisplayMetrics();
    displayMetrics.densityDpi = DisplayMetrics.DENSITY_XHIGH;
    BitmapPool bitmapPool = new BitmapPoolAdapter();
    ArrayPool arrayPool = new LruArrayPool(DEFAULT_ARRAY_POOL_SIZE_BYTES);
    return new Downsampler(parsers, displayMetrics, bitmapPool, arrayPool);
  }

  /** Creates a test {@link Bitmap} with an optional Android U+ gainmap. */
  @NonNull
  public static Bitmap createTestBitmap(int width, int height, boolean hasGainmap) {
    Bitmap bitmap = Bitmap.createBitmap(width, height, Config.ARGB_8888);
    if (hasGainmap && VERSION.SDK_INT >= VERSION_CODES.UPSIDE_DOWN_CAKE) {
      bitmap.setGainmap(
          // Intentionally not directly imported due to test failures with class resolution when
          // running on SDK levels < 34. Also, do not extract methods with Gainmap in the method
          // signature for the same reason.
          new android.graphics.Gainmap(
              Bitmap.createBitmap(width / 2, height / 2, Config.ALPHA_8)));
    }
    return bitmap;
  }

  /**
   * Writes a temporary JPEG file with {@code exifOrientation} inside {@code cacheDir}, opens an
   * {@link InputStream} to it, unlinks the temp file before returning, and guarantees cleanup of the
   * {@link Bitmap}, intermediate {@link OutputStream}, opened {@link InputStream}, and temp file on
   * any failure.
   */
  @NonNull
  public static InputStream openTempJpegFileStream(
      @NonNull File cacheDir, int width, int height, int exifOrientation, boolean hasGainmap) {
    return openTempJpegFileStream(
        cacheDir,
        width,
        height,
        exifOrientation,
        hasGainmap,
        file -> new BufferedOutputStream(new FileOutputStream(file)),
        (bitmap, os) -> bitmap.compress(CompressFormat.JPEG, /* quality= */ 100, os),
        DownsamplerEmulatorSupport::writeExifOrientation,
        file -> new BufferedInputStream(new FileInputStream(file)),
        File::delete);
  }

  /** Testable overload allowing failure injection for write, EXIF, stream open, and deletion. */
  @VisibleForTesting
  @NonNull
  public static InputStream openTempJpegFileStream(
      @NonNull File cacheDir,
      int width,
      int height,
      int exifOrientation,
      boolean hasGainmap,
      @NonNull TempFileOutputStreamOpener outputStreamOpener,
      @NonNull BitmapJpegWriter jpegWriter,
      @NonNull ExifOrientationTagWriter exifWriter,
      @NonNull TempFileStreamOpener streamOpener,
      @NonNull TempFileDeleter fileDeleter) {
    Preconditions.checkNotNull(cacheDir);
    Preconditions.checkNotNull(outputStreamOpener);
    Preconditions.checkNotNull(jpegWriter);
    Preconditions.checkNotNull(exifWriter);
    Preconditions.checkNotNull(streamOpener);
    Preconditions.checkNotNull(fileDeleter);

    int rotationDegrees = TransformationUtils.getExifOrientationDegrees(exifOrientation);
    if (rotationDegrees == 270 || rotationDegrees == 90) {
      int temp = width;
      width = height;
      height = temp;
    }

    Bitmap bitmap = createTestBitmap(width, height, hasGainmap);
    File tempFile = null;
    InputStream result = null;
    boolean completed = false;
    try {
      tempFile =
          File.createTempFile(
              "ds-" + width + "-" + height + "-" + exifOrientation + "-" + hasGainmap,
              ".jpeg",
              cacheDir);
      try (OutputStream os = Preconditions.checkNotNull(outputStreamOpener.open(tempFile))) {
        if (!jpegWriter.compress(bitmap, os)) {
          throw new IOException("Failed to compress JPEG to: " + tempFile);
        }
      }

      exifWriter.writeOrientation(tempFile, exifOrientation);

      result = Preconditions.checkNotNull(streamOpener.open(tempFile));
      if (!fileDeleter.delete(tempFile)) {
        throw new IllegalStateException("Failed to delete: " + tempFile);
      }
      completed = true;
      return result;
    } catch (IOException e) {
      throw new IllegalStateException(e);
    } finally {
      bitmap.recycle();
      if (!completed) {
        closeQuietly(result);
        if (tempFile != null && tempFile.exists()) {
          if (!tempFile.delete()) {
            // Best-effort cleanup when failing before tempFile was unlinked.
          }
        }
      }
    }
  }

  private static void writeExifOrientation(@NonNull File file, int exifOrientation)
      throws IOException {
    ExifInterface exifInterface = new ExifInterface(file.getAbsolutePath());
    exifInterface.setAttribute(ExifInterface.TAG_ORIENTATION, String.valueOf(exifOrientation));
    exifInterface.saveAttributes();
  }

  private static void closeQuietly(@Nullable Closeable closeable) {
    if (closeable == null) {
      return;
    }
    try {
      closeable.close();
    } catch (IOException ignored) {
      // Best-effort cleanup during failure handling.
    }
  }
}
