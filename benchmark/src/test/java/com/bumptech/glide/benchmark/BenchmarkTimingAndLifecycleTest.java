package com.bumptech.glide.benchmark;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;
import static org.mockito.Mockito.mock;

import android.app.Application;
import android.graphics.Bitmap;
import android.graphics.Paint;
import android.os.Looper;
import androidx.benchmark.BenchmarkState;
import androidx.benchmark.MetricCapture;
import androidx.benchmark.MetricsContainer;
import androidx.benchmark.MicrobenchmarkConfig;
import androidx.benchmark.MicrobenchmarkRunningState;
import androidx.benchmark.MicrobenchmarkScope;
import androidx.benchmark.TestDefinition;
import androidx.benchmark.TimeCapture;
import androidx.test.core.app.ApplicationProvider;
import com.bumptech.glide.benchmark.BenchmarkTimingController.BenchmarkStateAdapter;
import com.bumptech.glide.benchmark.GlideBenchmarkRule.AfterStep;
import com.bumptech.glide.benchmark.GlideBenchmarkRule.BeforeStep;
import com.bumptech.glide.benchmark.GlideBenchmarkRule.LoadStep;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.testutil.ConcurrencyHelper;
import com.bumptech.glide.testutil.TearDownGlide;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;

@RunWith(RobolectricTestRunner.class)
public class BenchmarkTimingAndLifecycleTest {
  @Rule public final TearDownGlide tearDownGlide = new TearDownGlide();

  private final Application app = ApplicationProvider.getApplicationContext();

  @Before
  public void warmRobolectricNativeGraphics() {
    // Ensure Robolectric native runtime initializes on the sandbox test thread before Glide
    // background executor threads touch Paint/Bitmap.
    new Paint();
    Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).recycle();
  }

  @Test
  public void benchmarkState150Rc01_pauseAndResumeOutsideKeepRunningThrowNpe() {
    BenchmarkState unstartedState = newUnstartedBenchmarkState();
    assertThrows(NullPointerException.class, unstartedState::pauseTiming);
    assertThrows(NullPointerException.class, unstartedState::resumeTiming);
  }

  @Test
  public void benchmarkState150Rc01_doublePauseAndDoubleResumeThrowIllegalState() {
    BenchmarkState runningState = newRunningBenchmarkState();
    assertThrows(IllegalStateException.class, runningState::resumeTiming);

    runningState.pauseTiming();
    IllegalStateException doublePause =
        assertThrows(IllegalStateException.class, runningState::pauseTiming);
    assertThat(doublePause).hasMessageThat().contains("already paused");

    runningState.resumeTiming();
    IllegalStateException doubleResume =
        assertThrows(IllegalStateException.class, runningState::resumeTiming);
    assertThat(doubleResume).hasMessageThat().contains("already running");
  }

  @Test
  public void fromCacheBenchmarkSupport_neverPausesOutsideKeepRunningAndCompletesIterations()
      throws Throwable {
    final StrictTimingVerifier timing = new StrictTimingVerifier(/* maxIterations= */ 3);
    final ConcurrencyHelper concurrencyHelper = new ConcurrencyHelper();

    runOnBackgroundThreadPumpingMainLooper(
        () -> {
          FromCacheBenchmarkSupport.runBenchmark(
              app, concurrencyHelper, timing, timing, R.raw.small, /* targetSize= */ 64);
          return null;
        });

    assertThat(timing.completedIterations).isEqualTo(3);
    assertThat(timing.callsOutsideLoop).isEqualTo(0);
    assertThat(timing.paused).isFalse();
    assertThat(timing.pauseCount).isAtLeast(6);
    assertThat(timing.resumeCount).isEqualTo(timing.pauseCount);
  }

  @Test
  public void fromCacheLoadFailure_pausesOnceAndResumesWithoutMaskingException() {
    final StrictTimingVerifier timing = new StrictTimingVerifier(/* maxIterations= */ 1);
    assertThat(timing.keepRunning()).isTrue();

    assertThrows(
        ExecutionException.class,
        () ->
            runOnBackgroundThreadPumpingMainLooper(
                () -> {
                  FromCacheBenchmarkSupport.loadImageWithExpectedDataSource(
                      app,
                      timing,
                      /* resourceId= */ -1,
                      /* targetSize= */ 64,
                      DataSource.RESOURCE_DISK_CACHE);
                  return null;
                }));

    assertThat(timing.pauseCount).isEqualTo(1);
    assertThat(timing.resumeCount).isEqualTo(1);
    assertThat(timing.paused).isFalse();
    assertThat(timing.keepRunning()).isFalse();
  }

  @Test
  public void glideBenchmarkRule_executesSetupAndTeardownPausedInsideKeepRunning()
      throws Throwable {
    final GlideBenchmarkRule rule = new GlideBenchmarkRule();
    final StrictTimingVerifier timing = new StrictTimingVerifier(/* maxIterations= */ 2);
    final List<String> events = Collections.synchronizedList(new ArrayList<>());

    runOnBackgroundThreadPumpingMainLooper(
        () -> {
          rule.runBenchmark(
              app,
              timing,
              timing,
              new BeforeStep<Integer>() {
                @Override
                public Integer act() {
                  assertThat(timing.paused).isTrue();
                  events.add("before");
                  return R.raw.small;
                }
              },
              new LoadStep<Integer>() {
                @Override
                public Object getModel(Integer beforeData) {
                  assertThat(timing.paused).isFalse();
                  events.add("load");
                  return beforeData;
                }
              },
              new AfterStep<Integer>() {
                @Override
                public void act(Integer beforeData) {
                  assertThat(timing.paused).isTrue();
                  assertThat(beforeData).isEqualTo(R.raw.small);
                  events.add("after");
                }
              });
          return null;
        });

    assertThat(timing.completedIterations).isEqualTo(2);
    assertThat(timing.callsOutsideLoop).isEqualTo(0);
    assertThat(timing.paused).isFalse();
    assertThat(events)
        .containsExactly("before", "load", "after", "before", "load", "after")
        .inOrder();
  }

  @Test
  public void glideBenchmarkRule_beforeStepFailure_doesNotDoublePauseOrCallAfterStep() {
    final GlideBenchmarkRule rule = new GlideBenchmarkRule();
    final StrictTimingVerifier timing = new StrictTimingVerifier(/* maxIterations= */ 1);
    final AtomicInteger afterCalls = new AtomicInteger();

    IOException thrown =
        assertThrows(
            IOException.class,
            () ->
                runOnBackgroundThreadPumpingMainLooper(
                    () -> {
                      rule.runBenchmark(
                          app,
                          timing,
                          timing,
                          new BeforeStep<Integer>() {
                            @Override
                            public Integer act() throws IOException {
                              throw new IOException("before failure");
                            }
                          },
                          new LoadStep<Integer>() {
                            @Override
                            public Object getModel(Integer beforeData) {
                              return beforeData;
                            }
                          },
                          new AfterStep<Integer>() {
                            @Override
                            public void act(Integer beforeData) {
                              afterCalls.incrementAndGet();
                            }
                          });
                      return null;
                    }));

    assertThat(thrown).hasMessageThat().isEqualTo("before failure");
    assertThat(afterCalls.get()).isEqualTo(0);
    assertThat(timing.pauseCount).isEqualTo(1);
    assertThat(timing.resumeCount).isEqualTo(1);
    assertThat(timing.paused).isFalse();
  }

  @Test
  public void glideBenchmarkRule_loadFailure_pausesOnceCleansUpAndPreservesPrimaryError() {
    final GlideBenchmarkRule rule = new GlideBenchmarkRule();
    final StrictTimingVerifier timing = new StrictTimingVerifier(/* maxIterations= */ 1);
    final AtomicInteger afterCalls = new AtomicInteger();

    IllegalStateException thrown =
        assertThrows(
            IllegalStateException.class,
            () ->
                runOnBackgroundThreadPumpingMainLooper(
                    () -> {
                      rule.runBenchmark(
                          app,
                          timing,
                          timing,
                          new BeforeStep<String>() {
                            @Override
                            public String act() {
                              return "payload";
                            }
                          },
                          new LoadStep<String>() {
                            @Override
                            public Object getModel(String beforeData) {
                              throw new IllegalStateException("load failure");
                            }
                          },
                          new AfterStep<String>() {
                            @Override
                            public void act(String beforeData) {
                              assertThat(beforeData).isEqualTo("payload");
                              afterCalls.incrementAndGet();
                              throw new IllegalArgumentException("after failure");
                            }
                          });
                      return null;
                    }));

    assertThat(thrown).hasMessageThat().isEqualTo("load failure");
    assertThat(thrown.getSuppressed()).hasLength(1);
    assertThat(thrown.getSuppressed()[0]).isInstanceOf(IllegalArgumentException.class);
    assertThat(afterCalls.get()).isEqualTo(1);
    assertThat(timing.pauseCount).isEqualTo(2);
    assertThat(timing.resumeCount).isEqualTo(2);
    assertThat(timing.paused).isFalse();
  }

  @Test
  public void benchmarkStateAdapter_delegatesPauseAndResumeToRealBenchmarkState() {
    BenchmarkState state = newRunningBenchmarkState();
    BenchmarkStateAdapter adapter = new BenchmarkStateAdapter(state);

    adapter.pauseTiming();
    assertThrows(IllegalStateException.class, state::pauseTiming);

    adapter.resumeTiming();
    assertThrows(IllegalStateException.class, state::resumeTiming);
  }

  private static <T> T runOnBackgroundThreadPumpingMainLooper(Callable<T> task) throws Throwable {
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try {
      Future<T> future = executor.submit(task);
      while (!future.isDone()) {
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        try {
          return future.get(10, TimeUnit.MILLISECONDS);
        } catch (TimeoutException ignored) {
          // Pump the Robolectric main looper until the background thread finishes.
        }
      }
      return future.get();
    } catch (ExecutionException e) {
      throw e.getCause();
    } finally {
      executor.shutdownNow();
    }
  }

  private static BenchmarkState newUnstartedBenchmarkState() {
    TestDefinition testDef = mock(TestDefinition.class);
    MicrobenchmarkConfig config =
        new MicrobenchmarkConfig(Collections.singletonList(new TimeCapture()));
    return new BenchmarkState(testDef, config);
  }

  private static BenchmarkState newRunningBenchmarkState() {
    BenchmarkState state = newUnstartedBenchmarkState();
    MetricsContainer metrics =
        new MetricsContainer(new MetricCapture[] {new TimeCapture()}, 1);
    MicrobenchmarkRunningState runningState = new MicrobenchmarkRunningState(metrics, false);
    state.scope = new MicrobenchmarkScope(runningState);
    return state;
  }

  /**
   * Simulates {@code androidx.benchmark 1.5.0-rc01} strict {@link BenchmarkState} / {@link
   * MicrobenchmarkRunningState} preconditions.
   */
  private static final class StrictTimingVerifier
      implements BenchmarkLoopCondition, BenchmarkTimingController {
    private final int maxIterations;
    private boolean inLoop;
    private boolean finished;
    boolean paused;
    int completedIterations;
    int pauseCount;
    int resumeCount;
    int callsOutsideLoop;

    StrictTimingVerifier(int maxIterations) {
      this.maxIterations = maxIterations;
    }

    @Override
    public boolean keepRunning() {
      if (paused) {
        throw new IllegalStateException("Timing must be resumed before next keepRunning() check");
      }
      if (!inLoop) {
        inLoop = true;
      } else {
        completedIterations++;
      }
      if (completedIterations < maxIterations) {
        return true;
      }
      inLoop = false;
      finished = true;
      return false;
    }

    @Override
    public void pauseTiming() {
      if (!inLoop || finished) {
        callsOutsideLoop++;
        throw new NullPointerException("BenchmarkState.scope is null outside keepRunning()");
      }
      if (paused) {
        throw new IllegalStateException(
            "Unable to pause the benchmark. The benchmark has already paused.");
      }
      paused = true;
      pauseCount++;
    }

    @Override
    public void resumeTiming() {
      if (!inLoop || finished) {
        callsOutsideLoop++;
        throw new NullPointerException("BenchmarkState.scope is null outside keepRunning()");
      }
      if (!paused) {
        throw new IllegalStateException(
            "Unable to resume the benchmark. The benchmark is already running.");
      }
      paused = false;
      resumeCount++;
    }
  }
}
