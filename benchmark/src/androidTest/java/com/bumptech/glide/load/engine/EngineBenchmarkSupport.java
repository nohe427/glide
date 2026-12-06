package com.bumptech.glide.load.engine;

import com.bumptech.glide.load.Key;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.Transformation;
import com.bumptech.glide.load.engine.cache.LruResourceCache;
import java.util.Map;

/**
 * Benchmark-only helper to pre-warm {@link Engine} and {@link LruResourceCache} with deterministic
 * {@link EngineKey} and {@link EngineResource} entries.
 */
public final class EngineBenchmarkSupport {
  private EngineBenchmarkSupport() {}

  public static void seedMemoryCache(
      Engine engine,
      LruResourceCache memoryCache,
      Object model,
      Key signature,
      int width,
      int height,
      Class<?> resourceClass,
      Class<?> transcodeClass,
      Map<Class<?>, Transformation<?>> transformations,
      Options options,
      Resource<?> resource) {
    EngineKey key =
        new EngineKey(
            model,
            signature,
            width,
            height,
            resourceClass,
            transcodeClass,
            transformations,
            options);
    EngineResource<?> engineResource =
        new EngineResource<>(
            resource,
            /* isMemoryCacheable= */ true,
            /* isRecyclable= */ false,
            key,
            engine);
    memoryCache.put(key, engineResource);
  }
}
