package com.bumptech.glide.benchmark;

import android.content.Context;
import androidx.benchmark.BenchmarkState;
import androidx.benchmark.junit4.BenchmarkRule;
import androidx.test.core.app.ApplicationProvider;
import com.bumptech.glide.Glide;
import com.bumptech.glide.benchmark.BenchmarkTimingController.BenchmarkStateAdapter;
import com.bumptech.glide.load.engine.DiskCacheStrategy;
import com.bumptech.glide.request.target.Target;
import com.bumptech.glide.testutil.TearDownGlide;
import java.util.concurrent.TimeUnit;
import org.jetbrains.annotations.NotNull;
import org.junit.rules.RuleChain;
import org.junit.rules.TestRule;
import org.junit.runner.Description;
import org.junit.runners.model.Statement;

/**
 * JUnit {@link TestRule} that wraps {@link BenchmarkRule} and {@link TearDownGlide} and isolates
 * setup/teardown outside measured Glide load iterations.
 */
public final class GlideBenchmarkRule implements TestRule {
  private final TearDownGlide tearDownGlide = new TearDownGlide();
  private final BenchmarkRule benchmarkRule = new BenchmarkRule();

  private final TestRule ruleChain = RuleChain.outerRule(benchmarkRule).around(tearDownGlide);

  @NotNull
  @Override
  public Statement apply(@NotNull Statement base, @NotNull Description description) {
    return ruleChain.apply(base, description);
  }

  public BenchmarkRule getBenchmark() {
    return benchmarkRule;
  }

  public interface LoadStep<BeforeDataT> {
    Object getModel(BeforeDataT beforeData) throws Exception;
  }

  public interface BeforeStep<BeforeDataT> {
    BeforeDataT act() throws Exception;
  }

  public interface AfterStep<BeforeDataT> {
    void act(BeforeDataT beforeData) throws Exception;
  }

  public <T> void runBenchmark(BeforeStep<T> beforeStep, AfterStep<T> afterStep) throws Exception {
    runBenchmark(
        beforeStep,
        new LoadStep<T>() {
          @Override
          public Object getModel(T beforeData) {
            return beforeData;
          }
        },
        afterStep);
  }

  public <T> void runBenchmark(
      BeforeStep<T> beforeStep, LoadStep<T> loadStep, AfterStep<T> afterStep) throws Exception {
    final BenchmarkState state = benchmarkRule.getState();
    Context app = ApplicationProvider.getApplicationContext();
    runBenchmark(
        app,
        new BenchmarkLoopCondition() {
          @Override
          public boolean keepRunning() {
            return state.keepRunning();
          }
        },
        new BenchmarkStateAdapter(state),
        beforeStep,
        loadStep,
        afterStep);
  }

  <T> void runBenchmark(
      Context app,
      BenchmarkLoopCondition loop,
      BenchmarkTimingController timing,
      BeforeStep<T> beforeStep,
      LoadStep<T> loadStep,
      AfterStep<T> afterStep)
      throws Exception {
    while (loop.keepRunning()) {
      runSingleIteration(app, timing, beforeStep, loadStep, afterStep);
    }
  }

  private <T> void runSingleIteration(
      Context app,
      BenchmarkTimingController timing,
      BeforeStep<T> beforeStep,
      LoadStep<T> loadStep,
      AfterStep<T> afterStep)
      throws Exception {
    timing.pauseTiming();
    boolean resumed = false;
    boolean tryCompleted = false;
    Throwable primaryFailure = null;
    boolean haveBeforeData = false;
    T beforeData = null;
    try {
      Glide.get(app);
      beforeData = beforeStep.act();
      haveBeforeData = true;
      timing.resumeTiming();
      resumed = true;

      Glide.with(app)
          .load(loadStep.getModel(beforeData))
          .diskCacheStrategy(DiskCacheStrategy.NONE)
          .override(Target.SIZE_ORIGINAL)
          .submit()
          .get(15, TimeUnit.SECONDS);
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
      try {
        tearDownGlide.tearDownGlide();
      } catch (Throwable t) {
        if (cleanupFailure == null) {
          cleanupFailure = t;
        }
      }
      if (haveBeforeData) {
        try {
          afterStep.act(beforeData);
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
          rethrowAsException(cleanupFailure);
        }
      }
    }
  }

  private static void rethrowAsException(Throwable t) throws Exception {
    if (t instanceof Exception) {
      throw (Exception) t;
    }
    if (t instanceof Error) {
      throw (Error) t;
    }
    throw new RuntimeException(t);
  }
}
