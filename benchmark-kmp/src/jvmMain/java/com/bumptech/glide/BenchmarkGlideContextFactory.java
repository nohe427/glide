package com.bumptech.glide;

import android.content.Context;
import android.util.Log;
import com.bumptech.glide.Glide.RequestOptionsFactory;
import com.bumptech.glide.load.engine.Engine;
import com.bumptech.glide.load.engine.bitmap_recycle.ArrayPool;
import com.bumptech.glide.request.RequestListener;
import com.bumptech.glide.request.RequestOptions;
import com.bumptech.glide.request.target.ImageViewTargetFactory;
import com.bumptech.glide.util.GlideSuppliers.GlideSupplier;
import java.util.Collections;

/** Helper to construct a real {@link GlideContext} for JVM benchmarks. */
public final class BenchmarkGlideContextFactory {
  private BenchmarkGlideContextFactory() {}

  public static GlideContext create(Context context, ArrayPool arrayPool, Engine engine) {
    GlideSupplier<Registry> registrySupplier =
        new GlideSupplier<Registry>() {
          @Override
          public Registry get() {
            throw new UnsupportedOperationException("Registry unused on memory hit path");
          }
        };
    RequestOptionsFactory optionsFactory =
        new RequestOptionsFactory() {
          @Override
          public RequestOptions build() {
            return new RequestOptions();
          }
        };
    GlideExperiments experiments = new GlideExperiments.Builder().build();
    return new GlideContext(
        context,
        arrayPool,
        registrySupplier,
        new ImageViewTargetFactory(),
        optionsFactory,
        Collections.<Class<?>, TransitionOptions<?, ?>>emptyMap(),
        Collections.<RequestListener<Object>>emptyList(),
        engine,
        experiments,
        Log.INFO);
  }
}
