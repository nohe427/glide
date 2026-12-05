package com.bumptech.glide.compatjavatest;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.Objects;

/** Synthetic image model consumed by {@link CompatModelLoader} in Java 8 compatibility tests. */
public final class CompatImageModel {
  private final String id;
  private final int color;
  private final int width;
  private final int height;
  private final boolean shouldFail;

  /**
   * Creates a model representing a synthetic solid-color image or simulated failure.
   *
   * @param id Unique identifier used for disk/memory cache keys.
   * @param color ARGB fill color for the decoded {@link android.graphics.Bitmap}.
   * @param width Target width in pixels.
   * @param height Target height in pixels.
   * @param shouldFail Whether fetching data for this model should fail.
   */
  public CompatImageModel(
      @NonNull String id, int color, int width, int height, boolean shouldFail) {
    this.id = Objects.requireNonNull(id, "id");
    this.color = color;
    this.width = width;
    this.height = height;
    this.shouldFail = shouldFail;
  }

  /** Returns a model that successfully resolves to a solid-color image. */
  @NonNull
  public static CompatImageModel valid(@NonNull String id, int color, int width, int height) {
    return new CompatImageModel(id, color, width, height, false);
  }

  /** Returns a model whose fetch fails with an exception. */
  @NonNull
  public static CompatImageModel failing(@NonNull String id) {
    return new CompatImageModel(id, 0, 16, 16, true);
  }

  /** Returns the unique model identifier. */
  @NonNull
  public String getId() {
    return id;
  }

  /** Returns the ARGB fill color. */
  public int getColor() {
    return color;
  }

  /** Returns the image width in pixels. */
  public int getWidth() {
    return width;
  }

  /** Returns the image height in pixels. */
  public int getHeight() {
    return height;
  }

  /** Returns whether data loading should fail for this model. */
  public boolean shouldFail() {
    return shouldFail;
  }

  @Override
  public boolean equals(@Nullable Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof CompatImageModel)) {
      return false;
    }
    CompatImageModel that = (CompatImageModel) other;
    return color == that.color
        && width == that.width
        && height == that.height
        && shouldFail == that.shouldFail
        && id.equals(that.id);
  }

  @Override
  public int hashCode() {
    return Objects.hash(id, color, width, height, shouldFail);
  }

  @NonNull
  @Override
  public String toString() {
    return "CompatImageModel{"
        + "id='"
        + id
        + '\''
        + ", color="
        + color
        + ", width="
        + width
        + ", height="
        + height
        + ", shouldFail="
        + shouldFail
        + '}';
  }
}
