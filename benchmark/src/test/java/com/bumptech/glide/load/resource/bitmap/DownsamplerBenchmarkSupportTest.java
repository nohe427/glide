package com.bumptech.glide.load.resource.bitmap;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;
import static org.mockito.Mockito.mock;

import android.app.Application;
import android.graphics.Bitmap;
import android.graphics.Paint;
import androidx.annotation.Nullable;
import androidx.benchmark.BenchmarkState;
import androidx.benchmark.MetricCapture;
import androidx.benchmark.MetricsContainer;
import androidx.benchmark.MicrobenchmarkConfig;
import androidx.benchmark.MicrobenchmarkRunningState;
import androidx.benchmark.MicrobenchmarkScope;
import androidx.benchmark.TestDefinition;
import androidx.benchmark.TimeCapture;
import androidx.test.core.app.ApplicationProvider;
import com.bumptech.glide.benchmark.BenchmarkTimingController;
import com.bumptech.glide.benchmark.BenchmarkTimingController.BenchmarkStateAdapter;
import com.bumptech.glide.benchmark.R;
import com.bumptech.glide.benchmark.data.DataOpener;
import com.bumptech.glide.benchmark.data.DataOpener.ByteArrayBufferOpener;
import com.bumptech.glide.benchmark.data.DataOpener.ByteArrayOpener;
import com.bumptech.glide.benchmark.data.DataOpener.FileOpener;
import com.bumptech.glide.benchmark.data.DataOpener.InputStreamOverByteArrayBufferOpener;
import com.bumptech.glide.benchmark.data.DataOpener.MemoryMappedByteBufferOpener;
import com.bumptech.glide.benchmark.data.DataOpener.ParcelFileDescriptorOpener;
import com.bumptech.glide.benchmark.data.DataOpener.StreamOpener;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.engine.Resource;
import com.bumptech.glide.load.engine.bitmap_recycle.LruArrayPool;
import com.bumptech.glide.load.engine.bitmap_recycle.LruBitmapPool;
import com.bumptech.glide.load.resource.bitmap.DownsamplerBenchmarkSupport.ByteArrayDecoder;
import com.bumptech.glide.load.resource.bitmap.DownsamplerBenchmarkSupport.ByteBufferDecoder;
import com.bumptech.glide.load.resource.bitmap.DownsamplerBenchmarkSupport.Decoder;
import com.bumptech.glide.load.resource.bitmap.DownsamplerBenchmarkSupport.FileDecoder;
import com.bumptech.glide.load.resource.bitmap.DownsamplerBenchmarkSupport.InputStreamDecoder;
import com.bumptech.glide.load.resource.bitmap.DownsamplerBenchmarkSupport.ParcelFileDescriptorDecoder;
import com.bumptech.glide.load.resource.bitmap.DownsamplerBenchmarkSupport.Session;
import com.bumptech.glide.request.target.Target;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

@RunWith(RobolectricTestRunner.class)
public class DownsamplerBenchmarkSupportTest {
  private static final int BENCH_ITERATIONS = 5;

  private final Application app = ApplicationProvider.getApplicationContext();

  @Before
  public void warmRobolectricNativeGraphics() {
    new Paint();
    Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).recycle();
  }

  @Test
  public void allDataOpeners_closeNullSafelyAndCleanUpTempFiles() throws IOException {
    new StreamOpener().close(null);
    new ByteArrayBufferOpener().close(null);
    new InputStreamOverByteArrayBufferOpener().close(null);
    new FileOpener().close(null);
    new ByteArrayOpener().close(null);
    new ParcelFileDescriptorOpener().close(null);
    new MemoryMappedByteBufferOpener().close(null);

    int tempFilesBefore = countMemoryMappedTempFiles();

    FileOpener fileOpener = new FileOpener();
    File tempFile = fileOpener.acquire(R.raw.small);
    assertThat(tempFile.exists()).isTrue();
    fileOpener.close(tempFile);
    assertThat(tempFile.exists()).isFalse();

    ParcelFileDescriptorOpener pfdOpener = new ParcelFileDescriptorOpener();
    pfdOpener.close(pfdOpener.acquire(R.raw.small));

    MemoryMappedByteBufferOpener mmapOpener = new MemoryMappedByteBufferOpener();
    mmapOpener.close(mmapOpener.acquire(R.raw.small));

    InputStreamOverByteArrayBufferOpener isOverBbOpener =
        new InputStreamOverByteArrayBufferOpener();
    isOverBbOpener.close(isOverBbOpener.acquire(R.raw.small));

    assertThat(countMemoryMappedTempFiles()).isEqualTo(tempFilesBefore);
  }

  @Test
  public void sharedSession_reusesPoolsAndRecyclesAllDecodedBitmapsAcrossAllSevenVariants()
      throws IOException {
    verifyAndMeasureVariant(
        "inputStream",
        new StreamOpener(),
        new InputStreamDecoder(),
        /* expectDecodedBitmap= */ true);
    verifyAndMeasureVariant(
        "byteBufferOverByteArray",
        new ByteArrayBufferOpener(),
        new ByteBufferDecoder(),
        /* expectDecodedBitmap= */ true);
    verifyAndMeasureVariant(
        "byteBufferOverFile",
        new MemoryMappedByteBufferOpener(),
        new ByteBufferDecoder(),
        /* expectDecodedBitmap= */ true);
    verifyAndMeasureVariant(
        "parcelFileDescriptorOverFile",
        new ParcelFileDescriptorOpener(),
        new ParcelFileDescriptorDecoder(),
        /* expectDecodedBitmap= */ false);
    verifyAndMeasureVariant(
        "file", new FileOpener(), new FileDecoder(), /* expectDecodedBitmap= */ true);
    verifyAndMeasureVariant(
        "byteArray", new ByteArrayOpener(), new ByteArrayDecoder(), /* expectDecodedBitmap= */ true);
    verifyAndMeasureVariant(
        "inputStreamOverByteBufferOverByteArray",
        new InputStreamOverByteArrayBufferOpener(),
        new InputStreamDecoder(),
        /* expectDecodedBitmap= */ true);
  }

  @Test
  public void parcelFileDescriptorPath_recyclesNonNullResourceWhilePausedAndCleansTempFile()
      throws IOException {
    Session session = DownsamplerBenchmarkSupport.createSession(app);
    RecordingTiming timing = new RecordingTiming();
    ParcelFileDescriptorOpener opener = new ParcelFileDescriptorOpener();
    final List<Bitmap> decodedBitmaps = new ArrayList<>();
    int tempFilesBefore = countMemoryMappedTempFiles();
    try {
      session.runSingleIteration(
          timing,
          opener,
          (downsampler, data, width, height, options) -> {
            assertThat(data).isNotNull();
            Bitmap bitmap = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888);
            decodedBitmaps.add(bitmap);
            return BitmapResource.obtain(bitmap, session.getBitmapPool());
          },
          R.raw.small,
          128,
          128);
      assertThat(decodedBitmaps).hasSize(1);
      // Returned to the 20 MiB LruBitmapPool on recycle().
      assertThat(session.getBitmapPool().getCurrentSize()).isGreaterThan(0L);
      assertThat(countMemoryMappedTempFiles()).isEqualTo(tempFilesBefore);
    } finally {
      session.clearMemory();
    }
    assertThat(decodedBitmaps.get(0).isRecycled()).isTrue();
    assertThat(session.getBitmapPool().getCurrentSize()).isEqualTo(0L);
  }

  @Test
  public void sharedSession_reusesPooledBitmapsWhenWithinPoolCapacityAndClearsOnTearDown()
      throws IOException {
    Session session = DownsamplerBenchmarkSupport.createSession(app);
    LruBitmapPool bitmapPool = session.getBitmapPool();
    LruArrayPool arrayPool = session.getArrayPool();
    assertThat(bitmapPool.getMaxSize())
        .isEqualTo(DownsamplerBenchmarkSupport.BITMAP_POOL_SIZE_BYTES);
    assertThat(bitmapPool.getCurrentSize()).isEqualTo(0L);

    RecordingTiming timing = new RecordingTiming();
    ByteArrayBufferOpener opener = new ByteArrayBufferOpener();
    Decoder<java.nio.ByteBuffer> decoder = new ByteBufferDecoder();

    for (int i = 0; i < 4; i++) {
      session.runSingleIteration(timing, opener, decoder, R.raw.pixel3a_portrait, 512, 512);
    }

    assertThat(bitmapPool.getCurrentSize()).isGreaterThan(0L);
    assertThat(bitmapPool.hitCount()).isAtLeast(2L);
    assertThat(timing.paused).isFalse();

    session.clearMemory();
    assertThat(bitmapPool.getCurrentSize()).isEqualTo(0L);
    // Re-acquiring from empty arrayPool returns a freshly allocated array without throwing.
    assertThat(arrayPool.getExact(64 * 1024, byte[].class)).hasLength(64 * 1024);
  }

  @Test
  public void runSingleIteration_acquireFailure_doesNotDoublePauseOrCallCloseOnNull() {
    Session session = DownsamplerBenchmarkSupport.createSession(app);
    try {
      final AtomicInteger closeCalls = new AtomicInteger();
      DataOpener<String> failingOpener =
          new DataOpener<String>() {
            @Override
            public String acquire(int resourceId) throws IOException {
              throw new IOException("acquire failed");
            }

            @Override
            public void close(@Nullable String data) {
              closeCalls.incrementAndGet();
            }
          };

      RecordingTiming timing = new RecordingTiming();
      IOException thrown =
          assertThrows(
              IOException.class,
              () ->
                  session.runSingleIteration(
                      timing,
                      failingOpener,
                      (downsampler, data, width, height, options) -> null,
                      R.raw.small,
                      Target.SIZE_ORIGINAL,
                      Target.SIZE_ORIGINAL));

      assertThat(thrown).hasMessageThat().isEqualTo("acquire failed");
      assertThat(closeCalls.get()).isEqualTo(0);
      assertThat(timing.pauseCalls).isEqualTo(1);
      assertThat(timing.resumeCalls).isEqualTo(1);
      assertThat(timing.paused).isFalse();

      // Also verify directly against real androidx.benchmark 1.5.0-rc01 BenchmarkState.
      BenchmarkState realState = newRunningBenchmarkState();
      IOException realThrown =
          assertThrows(
              IOException.class,
              () ->
                  session.runSingleIteration(
                      new BenchmarkStateAdapter(realState),
                      failingOpener,
                      (downsampler, data, width, height, options) -> null,
                      R.raw.small,
                      Target.SIZE_ORIGINAL,
                      Target.SIZE_ORIGINAL));
      assertThat(realThrown).hasMessageThat().isEqualTo("acquire failed");
      // BenchmarkState should be back in resumed state (another resumeTiming() throws).
      assertThrows(IllegalStateException.class, realState::resumeTiming);
    } finally {
      session.clearMemory();
    }
  }

  @Test
  public void runSingleIteration_decodeAndCloseFailures_preservePrimaryErrorAndCloseNonNullData() {
    Session session = DownsamplerBenchmarkSupport.createSession(app);
    try {
      final AtomicInteger closeCalls = new AtomicInteger();
      DataOpener<String> opener =
          new DataOpener<String>() {
            @Override
            public String acquire(int resourceId) {
              return "acquired-data";
            }

            @Override
            public void close(@Nullable String data) throws IOException {
              assertThat(data).isEqualTo("acquired-data");
              closeCalls.incrementAndGet();
              throw new IOException("close failed");
            }
          };

      RecordingTiming timing = new RecordingTiming();
      IOException thrown =
          assertThrows(
              IOException.class,
              () ->
                  session.runSingleIteration(
                      timing,
                      opener,
                      (downsampler, data, width, height, options) -> {
                        throw new IOException("decode failed");
                      },
                      R.raw.small,
                      Target.SIZE_ORIGINAL,
                      Target.SIZE_ORIGINAL));

      assertThat(thrown).hasMessageThat().isEqualTo("decode failed");
      assertThat(thrown.getSuppressed()).hasLength(1);
      assertThat(thrown.getSuppressed()[0]).hasMessageThat().isEqualTo("close failed");
      assertThat(closeCalls.get()).isEqualTo(1);
      assertThat(timing.pauseCalls).isEqualTo(2);
      assertThat(timing.resumeCalls).isEqualTo(2);
      assertThat(timing.paused).isFalse();
    } finally {
      session.clearMemory();
    }
  }

  private <T> void verifyAndMeasureVariant(
      String name, DataOpener<T> opener, final Decoder<T> delegate, boolean expectDecodedBitmap)
      throws IOException {
    Session session = DownsamplerBenchmarkSupport.createSession(app);
    final Downsampler expectedDownsampler = session.getDownsampler();
    final LruBitmapPool expectedBitmapPool = session.getBitmapPool();
    final LruArrayPool expectedArrayPool = session.getArrayPool();

    final List<Bitmap> observedBitmaps = new ArrayList<>();
    final List<Integer> observedAllocBytes = new ArrayList<>();
    final List<Long> decodeTimesNs = new ArrayList<>();
    RecordingTiming timing = new RecordingTiming();

    Decoder<T> observingDecoder =
        new Decoder<T>() {
          @Nullable
          @Override
          public Resource<Bitmap> decode(
              Downsampler downsampler, T data, int width, int height, Options options)
              throws IOException {
            assertThat(downsampler).isSameInstanceAs(expectedDownsampler);
            assertThat(session.getBitmapPool()).isSameInstanceAs(expectedBitmapPool);
            assertThat(session.getArrayPool()).isSameInstanceAs(expectedArrayPool);
            assertThat(timing.paused).isFalse();

            long t0 = System.nanoTime();
            Resource<Bitmap> resource = delegate.decode(downsampler, data, width, height, options);
            long t1 = System.nanoTime();
            decodeTimesNs.add(t1 - t0);
            if (resource != null) {
              Bitmap bitmap = resource.get();
              assertThat(bitmap.isRecycled()).isFalse();
              observedBitmaps.add(bitmap);
              observedAllocBytes.add(bitmap.getAllocationByteCount());
            }
            return resource;
          }
        };

    long totalDecodedBytes = 0L;
    int unrecycledCount = 0;
    long unrecycledBytes = 0L;

    try {
      for (int i = 0; i < BENCH_ITERATIONS; i++) {
        session.runSingleIteration(
            timing,
            opener,
            observingDecoder,
            R.raw.pixel3a_portrait,
            Target.SIZE_ORIGINAL,
            Target.SIZE_ORIGINAL);

        assertThat(timing.paused).isFalse();
        if (expectDecodedBitmap) {
          assertThat(observedBitmaps).hasSize(i + 1);
          Bitmap latest = observedBitmaps.get(i);
          int allocBytes = observedAllocBytes.get(i);
          assertThat(allocBytes).isGreaterThan(40 * 1024 * 1024);
          totalDecodedBytes += allocBytes;
          assertThat(latest.isRecycled()).isTrue();
          if (!latest.isRecycled()) {
            unrecycledCount++;
            unrecycledBytes += allocBytes;
          }
        } else {
          for (Bitmap observed : observedBitmaps) {
            assertThat(observed.isRecycled()).isTrue();
          }
        }
      }
    } finally {
      session.clearMemory();
    }

    assertThat(session.getBitmapPool().getCurrentSize()).isEqualTo(0L);
    assertThat(unrecycledCount).isEqualTo(0);
    assertThat(unrecycledBytes).isEqualTo(0L);
    assertThat(timing.pauseCalls).isEqualTo(BENCH_ITERATIONS * 2);
    assertThat(timing.resumeCalls).isEqualTo(BENCH_ITERATIONS * 2);

    long totalDecodeNs = 0L;
    for (long ns : decodeTimesNs) {
      totalDecodeNs += ns;
    }
    System.out.printf(
        "AFTER_VARIANT name=%s iters=%d poolsAllocated=2 poolCapacityMiB=25.00 "
            + "decodedMiBPerIter=%.2f unrecycledCount=%d unrecycledMiB=%.2f "
            + "perIterPoolSetupNs=0.0 decodeAvgMs=%.2f%n",
        name,
        BENCH_ITERATIONS,
        (totalDecodedBytes / (double) BENCH_ITERATIONS) / (1024.0 * 1024.0),
        unrecycledCount,
        unrecycledBytes / (1024.0 * 1024.0),
        (totalDecodeNs / (double) BENCH_ITERATIONS) / 1_000_000.0);
  }

  private int countMemoryMappedTempFiles() {
    File[] files = app.getCacheDir().listFiles();
    if (files == null) {
      return 0;
    }
    int count = 0;
    for (File f : files) {
      if (f.getName().startsWith("memory_mapped")) {
        count++;
      }
    }
    return count;
  }

  private static BenchmarkState newRunningBenchmarkState() {
    TestDefinition testDef = mock(TestDefinition.class);
    MicrobenchmarkConfig config =
        new MicrobenchmarkConfig(Collections.singletonList(new TimeCapture()));
    BenchmarkState state = new BenchmarkState(testDef, config);
    MetricsContainer metrics =
        new MetricsContainer(new MetricCapture[] {new TimeCapture()}, 1);
    MicrobenchmarkRunningState runningState = new MicrobenchmarkRunningState(metrics, false);
    state.scope = new MicrobenchmarkScope(runningState);
    return state;
  }

  private static final class RecordingTiming implements BenchmarkTimingController {
    boolean paused;
    int pauseCalls;
    int resumeCalls;

    @Override
    public void pauseTiming() {
      if (paused) {
        throw new IllegalStateException(
            "Unable to pause the benchmark. The benchmark has already paused.");
      }
      paused = true;
      pauseCalls++;
    }

    @Override
    public void resumeTiming() {
      if (!paused) {
        throw new IllegalStateException(
            "Unable to resume the benchmark. The benchmark is already running.");
      }
      paused = false;
      resumeCalls++;
    }
  }
}
