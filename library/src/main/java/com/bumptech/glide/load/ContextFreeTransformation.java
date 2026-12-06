package com.bumptech.glide.load;

import androidx.annotation.NonNull;
import androidx.annotation.RestrictTo;
import androidx.annotation.RestrictTo.Scope;
import com.bumptech.glide.load.engine.Resource;

/**
 * Internal SPI for {@link Transformation} implementations that can execute without an Android
 * {@code Context} by obtaining pools and optional platform services from {@link TransformServices}.
 *
 * @param <T> The type of the resource being transformed.
 */
@RestrictTo(Scope.LIBRARY_GROUP)
public interface ContextFreeTransformation<T> {

  /**
   * Transforms the given resource using the provided {@link TransformServices} and returns the
   * transformed resource.
   *
   * @param services Service container providing pools and optional platform services.
   * @param resource The resource to transform.
   * @param outWidth The target width in pixels, or {@link
   *     com.bumptech.glide.request.target.Target#SIZE_ORIGINAL}.
   * @param outHeight The target height in pixels, or {@link
   *     com.bumptech.glide.request.target.Target#SIZE_ORIGINAL}.
   * @return The transformed resource.
   */
  @NonNull
  Resource<T> transform(
      @NonNull TransformServices services,
      @NonNull Resource<T> resource,
      int outWidth,
      int outHeight);
}
