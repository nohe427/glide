package com.bumptech.glide.load;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.RestrictTo;
import androidx.annotation.RestrictTo.Scope;
import com.bumptech.glide.load.engine.Resource;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Collection;

/**
 * A transformation that applies one or more transformations in iteration order to a resource.
 *
 * @param <T> The type of {@link com.bumptech.glide.load.engine.Resource} that will be transformed.
 */
public class MultiTransformation<T> implements Transformation<T> {
  private final Collection<? extends Transformation<T>> transformations;

  @SafeVarargs
  @SuppressWarnings("varargs")
  public MultiTransformation(@NonNull Transformation<T>... transformations) {
    if (transformations.length == 0) {
      throw new IllegalArgumentException(
          "MultiTransformation must contain at least one Transformation");
    }
    this.transformations = Arrays.asList(transformations);
  }

  public MultiTransformation(@NonNull Collection<? extends Transformation<T>> transformationList) {
    if (transformationList.isEmpty()) {
      throw new IllegalArgumentException(
          "MultiTransformation must contain at least one Transformation");
    }
    this.transformations = transformationList;
  }

  @NonNull
  @Override
  public Resource<T> transform(
      @NonNull Context context, @NonNull Resource<T> resource, int outWidth, int outHeight) {
    Resource<T> previous = resource;

    for (Transformation<T> transformation : transformations) {
      Resource<T> transformed = transformation.transform(context, previous, outWidth, outHeight);
      if (previous != null && !previous.equals(resource) && !previous.equals(transformed)) {
        previous.recycle();
      }
      previous = transformed;
    }
    return previous;
  }

  @NonNull
  @RestrictTo(Scope.LIBRARY_GROUP)
  public Resource<T> transform(
      @NonNull TransformServices services,
      @NonNull Resource<T> resource,
      int outWidth,
      int outHeight) {
    Resource<T> previous = resource;

    for (Transformation<T> transformation : transformations) {
      final Resource<T> transformed;
      if (ContextFreeTransformations.isContextFree(transformation)) {
        transformed =
            ContextFreeTransformations.transform(
                transformation, services, previous, outWidth, outHeight);
      } else {
        transformed = transformLegacy(services, transformation, previous, outWidth, outHeight);
      }
      if (previous != null && !previous.equals(resource) && !previous.equals(transformed)) {
        previous.recycle();
      }
      previous = transformed;
    }
    return previous;
  }

  @NonNull
  private static <T> Resource<T> transformLegacy(
      @NonNull TransformServices services,
      @NonNull Transformation<T> transformation,
      @NonNull Resource<T> resource,
      int outWidth,
      int outHeight) {
    Object platformContext = services.getPlatformContext();
    if (!(platformContext instanceof Context)) {
      throw new IllegalStateException(
          "Legacy Transformation "
              + transformation
              + " requires an Android Context, but TransformServices did not provide one.");
    }
    return transformation.transform((Context) platformContext, resource, outWidth, outHeight);
  }

  @Override
  public boolean equals(Object o) {
    if (o instanceof MultiTransformation) {
      MultiTransformation<?> other = (MultiTransformation<?>) o;
      return transformations.equals(other.transformations);
    }
    return false;
  }

  @Override
  public int hashCode() {
    return transformations.hashCode();
  }

  @Override
  public void updateDiskCacheKey(@NonNull MessageDigest messageDigest) {
    for (Transformation<T> transformation : transformations) {
      transformation.updateDiskCacheKey(messageDigest);
    }
  }
}
