package com.bumptech.glide;

/** Benchmark-only helper providing access to package-private {@link GlideExperiments} builder. */
public final class GlideBenchmarkContextHelper {
  private GlideBenchmarkContextHelper() {}

  public static GlideExperiments emptyExperiments() {
    return new GlideExperiments.Builder().build();
  }
}
