package com.bumptech.glide.load.resource.bitmap;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import androidx.annotation.Nullable;
import androidx.annotation.RawRes;
import com.bumptech.glide.benchmark.BenchmarkTimingController;
import com.bumptech.glide.benchmark.data.DataOpener;
import com.bumptech.glide.load.ImageHeaderParser;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.engine.Resource;
import com.bumptech.glide.load.engine.bitmap_recycle.LruArrayPool;
import com.bumptech.glide.load.engine.bitmap_recycle.LruBitmapPool;
import com.google.common.collect.ImmutableList;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;

/**
 * Reusable {@link Downsampler} session and pool-lifecycle support for {@link
 * com.bumptech.glide.load.resource.bitmap.Downsampler} microbenchmarks.
 */
public final class DownsamplerBenchmarkSupport {
  public static final long BITMAP_POOL_SIZE_BYTES = 20L * 1024L * 1024L;
  public static final int ARRAY_POOL_SIZE_BYTES = 5 * 1024 * 1024;

  private DownsamplerBenchmarkSupport() {}

  public static Session createSession(Context context) {
    ImmutableList.Builder<ImageHeaderParser> parsersBuilder =
        ImmutableList.<ImageHeaderParser>builder().add(new DefaultImageHeaderParser());
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
      parsersBuilder.add(new ExifInterfaceImageHeaderParser());
    }
    ImmutableList<ImageHeaderParser> imageHeaderParsers = parsersBuilder.build();
    LruBitmapPool bitmapPool = new LruBitmapPool(BITMAP_POOL_SIZE_BYTES);
    LruArrayPool arrayPool = new LruArrayPool(ARRAY_POOL_SIZE_BYTES);
    Downsampler downsampler =
        new Downsampler(
            imageHeaderParsers,
            context.getResources().getDisplayMetrics(),
            bitmapPool,
            arrayPool);
    return new Session(bitmapPool, arrayPool, downsampler);
  }

  /** Decodes {@code data} using {@code downsampler} and returns the resulting {@link Resource}. */
  public interface Decoder<T> {
    @Nullable
    Resource<Bitmap> decode(Downsampler downsampler, T data, int width, int height, Options options)
        throws IOException;
  }

  public static final class ByteBufferDecoder implements Decoder<ByteBuffer> {
    @Nullable
    @Override
    public Resource<Bitmap> decode(
        Downsampler downsampler, ByteBuffer data, int width, int height, Options options)
        throws IOException {
      return downsampler.decode(data, width, height, options);
    }
  }

  public static final class InputStreamDecoder implements Decoder<InputStream> {
    @Nullable
    @Override
    public Resource<Bitmap> decode(
        Downsampler downsampler, InputStream data, int width, int height, Options options)
        throws IOException {
      return downsampler.decode(data, width, height, options);
    }
  }

  public static final class ParcelFileDescriptorDecoder implements Decoder<ParcelFileDescriptor> {
    @Nullable
    @Override
    public Resource<Bitmap> decode(
        Downsampler downsampler,
        ParcelFileDescriptor data,
        int width,
        int height,
        Options options)
        throws IOException {
      return downsampler.decode(data, width, height, options);
    }
  }

  public static final class FileDecoder implements Decoder<File> {
    @Nullable
    @Override
    public Resource<Bitmap> decode(
        Downsampler downsampler, File data, int width, int height, Options options)
        throws IOException {
      try (InputStream is = new FileInputStream(data)) {
        return downsampler.decode(is, width, height, options);
      }
    }
  }

  public static final class ByteArrayDecoder implements Decoder<byte[]> {
    @Nullable
    @Override
    public Resource<Bitmap> decode(
        Downsampler downsampler, byte[] data, int width, int height, Options options)
        throws IOException {
      return downsampler.decode(ByteBuffer.wrap(data), width, height, options);
    }
  }

  /**
   * Holds a shared {@link Downsampler} and its {@link LruBitmapPool}/{@link LruArrayPool} across
   * benchmark iterations, recycling decoded resources while paused and clearing pools on teardown.
   */
  public static final class Session {
    private final LruBitmapPool bitmapPool;
    private final LruArrayPool arrayPool;
    private final Downsampler downsampler;
    private final Options options = new Options();

    Session(LruBitmapPool bitmapPool, LruArrayPool arrayPool, Downsampler downsampler) {
      this.bitmapPool = bitmapPool;
      this.arrayPool = arrayPool;
      this.downsampler = downsampler;
    }

    public LruBitmapPool getBitmapPool() {
      return bitmapPool;
    }

    public LruArrayPool getArrayPool() {
      return arrayPool;
    }

    public Downsampler getDownsampler() {
      return downsampler;
    }

    public void clearMemory() {
      bitmapPool.clearMemory();
      arrayPool.clearMemory();
    }

    public <T> void runSingleIteration(
        BenchmarkTimingController timing,
        DataOpener<T> opener,
        Decoder<T> decoder,
        @RawRes int resourceId,
        int targetWidth,
        int targetHeight)
        throws IOException {
      timing.pauseTiming();
      boolean resumed = false;
      boolean tryCompleted = false;
      Throwable primaryFailure = null;
      T data = null;
      Resource<Bitmap> decoded = null;
      try {
        data = opener.acquire(resourceId);
        timing.resumeTiming();
        resumed = true;

        decoded = decoder.decode(downsampler, data, targetWidth, targetHeight, options);
        tryCompleted = true;
      } catch (Throwable t) {
        primaryFailure = t;
        throw t;
      } finally {
        Throwable cleanupFailure = null;
        if (resumed) {
          try {
            timing.pauseTiming();
          } catch (Throwable t) {
            cleanupFailure = t;
          }
        }
        if (decoded != null) {
          try {
            decoded.recycle();
          } catch (Throwable t) {
            if (cleanupFailure == null) {
              cleanupFailure = t;
            }
          }
        }
        if (data != null) {
          try {
            opener.close(data);
          } catch (Throwable t) {
            if (cleanupFailure == null) {
              cleanupFailure = t;
            }
          }
        }
        try {
          timing.resumeTiming();
        } catch (Throwable t) {
          if (cleanupFailure == null) {
            cleanupFailure = t;
          }
        }
        if (cleanupFailure != null) {
          if (!tryCompleted && primaryFailure != null) {
            primaryFailure.addSuppressed(cleanupFailure);
          } else {
            rethrowAsIoException(cleanupFailure);
          }
        }
      }
    }

    private static void rethrowAsIoException(Throwable t) throws IOException {
      if (t instanceof IOException) {
        throw (IOException) t;
      }
      if (t instanceof RuntimeException) {
        throw (RuntimeException) t;
      }
      if (t instanceof Error) {
        throw (Error) t;
      }
      throw new RuntimeException(t);
    }
  }
}
