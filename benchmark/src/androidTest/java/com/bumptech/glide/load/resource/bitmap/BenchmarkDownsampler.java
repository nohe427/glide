package com.bumptech.glide.load.resource.bitmap;

import android.app.Application;
import androidx.benchmark.BenchmarkState;
import androidx.benchmark.junit4.BenchmarkRule;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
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
import com.bumptech.glide.load.resource.bitmap.DownsamplerBenchmarkSupport.ByteArrayDecoder;
import com.bumptech.glide.load.resource.bitmap.DownsamplerBenchmarkSupport.ByteBufferDecoder;
import com.bumptech.glide.load.resource.bitmap.DownsamplerBenchmarkSupport.Decoder;
import com.bumptech.glide.load.resource.bitmap.DownsamplerBenchmarkSupport.FileDecoder;
import com.bumptech.glide.load.resource.bitmap.DownsamplerBenchmarkSupport.InputStreamDecoder;
import com.bumptech.glide.load.resource.bitmap.DownsamplerBenchmarkSupport.ParcelFileDescriptorDecoder;
import com.bumptech.glide.load.resource.bitmap.DownsamplerBenchmarkSupport.Session;
import com.bumptech.glide.request.target.Target;
import java.io.IOException;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Benchmarks to compare the performance of the various data types supported by Downsampler. */
@RunWith(AndroidJUnit4.class)
public class BenchmarkDownsampler {
  private static final int SIZE = Target.SIZE_ORIGINAL;
  private static final int RESOURCE_ID = R.raw.pixel3a_portrait;
  private final Application app = ApplicationProvider.getApplicationContext();

  @Rule public BenchmarkRule mBenchmarkRule = new BenchmarkRule();

  private Session session;

  @Before
  public void setUp() {
    session = DownsamplerBenchmarkSupport.createSession(app);
  }

  @After
  public void tearDown() {
    if (session != null) {
      session.clearMemory();
      session = null;
    }
  }

  @Test
  public void inputStream() throws IOException {
    runBenchmark(new StreamOpener(), new InputStreamDecoder());
  }

  @Test
  public void byteBufferOverByteArray() throws IOException {
    runBenchmark(new ByteArrayBufferOpener(), new ByteBufferDecoder());
  }

  @Test
  public void byteBufferOverFile() throws IOException {
    runBenchmark(new MemoryMappedByteBufferOpener(), new ByteBufferDecoder());
  }

  @Test
  public void parcelFileDescriptorOverFile() throws IOException {
    runBenchmark(new ParcelFileDescriptorOpener(), new ParcelFileDescriptorDecoder());
  }

  @Test
  public void file() throws IOException {
    runBenchmark(new FileOpener(), new FileDecoder());
  }

  @Test
  public void byteArray() throws IOException {
    runBenchmark(new ByteArrayOpener(), new ByteArrayDecoder());
  }

  // A legacy case that's since been removed.
  @Test
  public void inputStreamOverByteBufferOverByteArray() throws IOException {
    runBenchmark(new InputStreamOverByteArrayBufferOpener(), new InputStreamDecoder());
  }

  private <T> void runBenchmark(DataOpener<T> opener, Decoder<T> decoder) throws IOException {
    final BenchmarkState state = mBenchmarkRule.getState();
    final BenchmarkTimingController timing = new BenchmarkStateAdapter(state);
    while (state.keepRunning()) {
      session.runSingleIteration(timing, opener, decoder, RESOURCE_ID, SIZE, SIZE);
    }
  }
}
