package com.bumptech.glide.benchmark;

import androidx.benchmark.BenchmarkState;

/**
 * Abstraction over {@link BenchmarkState} timing transitions so benchmark loops can be tested
 * against strict state-transition invariants.
 */
public interface BenchmarkTimingController {
  void pauseTiming();

  void resumeTiming();

  /** Adapts a {@link BenchmarkState} to {@link BenchmarkTimingController}. */
  final class BenchmarkStateAdapter implements BenchmarkTimingController {
    private final BenchmarkState state;

    public BenchmarkStateAdapter(BenchmarkState state) {
      this.state = state;
    }

    @Override
    public void pauseTiming() {
      state.pauseTiming();
    }

    @Override
    public void resumeTiming() {
      state.resumeTiming();
    }
  }
}
