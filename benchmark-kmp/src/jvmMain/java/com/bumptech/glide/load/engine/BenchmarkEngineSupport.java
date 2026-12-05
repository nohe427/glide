package com.bumptech.glide.load.engine;

import com.bumptech.glide.load.Key;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.Transformation;
import java.util.Map;

/** Helper to construct package-private EngineKey and EngineResource instances for benchmarks. */
public final class BenchmarkEngineSupport {
  private BenchmarkEngineSupport() {}

  public static Key buildEngineKey(
      Object model,
      Key signature,
      int width,
      int height,
      Class<?> resourceClass,
      Class<?> transcodeClass,
      Map<Class<?>, Transformation<?>> transformations,
      Options options) {
    return new EngineKeyFactory()
        .buildKey(
            model, signature, width, height, resourceClass, transcodeClass, transformations, options);
  }

  public static <Z> Resource<Z> wrapEngineResource(
      Resource<Z> toWrap,
      boolean isMemoryCacheable,
      boolean isRecyclable,
      Key engineKey,
      Engine engine) {
    return new EngineResource<>(
        toWrap, isMemoryCacheable, isRecyclable, (EngineKey) engineKey, engine);
  }
}
