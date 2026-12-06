package com.bumptech.glide.load;

import androidx.annotation.NonNull;
import androidx.annotation.RestrictTo;
import androidx.annotation.RestrictTo.Scope;
import com.bumptech.glide.load.engine.Resource;
import com.bumptech.glide.load.resource.UnitTransformation;
import com.bumptech.glide.load.resource.bitmap.BitmapTransformation;

/**
 * Internal dispatcher for executing {@link Transformation} instances through the context-free
 * {@link TransformServices} SPI without altering the public interface hierarchy of existing public
 * transformation classes.
 */
@RestrictTo(Scope.LIBRARY_GROUP)
public final class ContextFreeTransformations {
  private ContextFreeTransformations() {
    // Utility class.
  }

  /**
   * Returns {@code true} if the given {@link Transformation} supports context-free execution via
   * {@link TransformServices}.
   */
  public static boolean isContextFree(@NonNull Transformation<?> transformation) {
    return transformation instanceof ContextFreeTransformation
        || transformation instanceof UnitTransformation
        || transformation instanceof MultiTransformation
        || transformation instanceof BitmapTransformation;
  }

  /**
   * Transforms {@code resource} using {@link TransformServices} if {@code transformation} supports
   * context-free execution.
   *
   * @throws IllegalArgumentException if {@code transformation} does not support context-free
   *     execution.
   */
  @SuppressWarnings({"unchecked", "rawtypes"})
  @NonNull
  public static <T> Resource<T> transform(
      @NonNull Transformation<T> transformation,
      @NonNull TransformServices services,
      @NonNull Resource<T> resource,
      int outWidth,
      int outHeight) {
    if (transformation instanceof ContextFreeTransformation) {
      return ((ContextFreeTransformation<T>) transformation)
          .transform(services, resource, outWidth, outHeight);
    }
    if (transformation instanceof UnitTransformation) {
      return ((UnitTransformation<T>) transformation)
          .transform(services, resource, outWidth, outHeight);
    }
    if (transformation instanceof MultiTransformation) {
      return ((MultiTransformation<T>) transformation)
          .transform(services, resource, outWidth, outHeight);
    }
    if (transformation instanceof BitmapTransformation) {
      return (Resource<T>)
          ((BitmapTransformation) transformation)
              .transform(services, (Resource) resource, outWidth, outHeight);
    }
    throw new IllegalArgumentException(
        "Transformation " + transformation + " does not support context-free execution.");
  }
}
