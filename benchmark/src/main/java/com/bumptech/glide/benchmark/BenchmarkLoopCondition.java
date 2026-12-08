package com.bumptech.glide.benchmark;

/** Loop condition abstraction for benchmark runners so unit tests can drive exact iterations. */
public interface BenchmarkLoopCondition {
  boolean keepRunning();
}
