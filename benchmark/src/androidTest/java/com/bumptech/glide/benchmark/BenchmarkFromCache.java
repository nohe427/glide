package com.bumptech.glide.benchmark;

import android.app.Application;
import androidx.annotation.RawRes;
import androidx.benchmark.BenchmarkState;
import androidx.benchmark.junit4.BenchmarkRule;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.bumptech.glide.benchmark.BenchmarkTimingController.BenchmarkStateAdapter;
import com.bumptech.glide.request.target.Target;
import com.bumptech.glide.testutil.ConcurrencyHelper;
import com.bumptech.glide.testutil.TearDownGlide;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Simulate loading a file from Glide's cache as a thumbnail in various sizes. */
@RunWith(AndroidJUnit4.class)
public class BenchmarkFromCache {
  private final ConcurrencyHelper concurrencyHelper = new ConcurrencyHelper();
  @Rule public final TearDownGlide tearDownGlide = new TearDownGlide();
  @Rule public final BenchmarkRule benchmarkRule = new BenchmarkRule();

  private final Application app = ApplicationProvider.getApplicationContext();

  @Test
  public void pixel3a_portrait_original() throws Exception {
    runBenchmark(R.raw.pixel3a_portrait, Target.SIZE_ORIGINAL);
  }

  @Test
  public void pixel3a_portrait_large() throws Exception {
    runBenchmark(R.raw.pixel3a_portrait, 2048);
  }

  @Test
  public void pixel3a_portrait_medium() throws Exception {
    runBenchmark(R.raw.pixel3a_portrait, 1024);
  }

  @Test
  public void pixel3a_portrait_small() throws Exception {
    runBenchmark(R.raw.pixel3a_portrait, 256);
  }

  @Test
  public void pixel3a_portrait_tiny() throws Exception {
    runBenchmark(R.raw.pixel3a_portrait, 50);
  }

  private void runBenchmark(@RawRes final int resourceId, final int targetSize) throws Exception {
    final BenchmarkState state = benchmarkRule.getState();
    FromCacheBenchmarkSupport.runBenchmark(
        app,
        concurrencyHelper,
        new BenchmarkLoopCondition() {
          @Override
          public boolean keepRunning() {
            return state.keepRunning();
          }
        },
        new BenchmarkStateAdapter(state),
        resourceId,
        targetSize);
  }
}
