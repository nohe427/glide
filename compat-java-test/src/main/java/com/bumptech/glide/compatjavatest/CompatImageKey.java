package com.bumptech.glide.compatjavatest;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.bumptech.glide.load.Key;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.Objects;

/** Custom {@link Key} implementation for {@link CompatImageModel}. */
public final class CompatImageKey implements Key {
  private final String id;
  private final int color;
  private final int width;
  private final int height;

  /** Creates a cache key matching the given {@link CompatImageModel}. */
  public CompatImageKey(@NonNull CompatImageModel model) {
    Objects.requireNonNull(model, "model");
    this.id = model.getId();
    this.color = model.getColor();
    this.width = model.getWidth();
    this.height = model.getHeight();
  }

  @Override
  public void updateDiskCacheKey(@NonNull MessageDigest messageDigest) {
    messageDigest.update(id.getBytes(CHARSET));
    byte[] dimensionsAndColor =
        ByteBuffer.allocate(12).putInt(color).putInt(width).putInt(height).array();
    messageDigest.update(dimensionsAndColor);
  }

  @Override
  public boolean equals(@Nullable Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof CompatImageKey)) {
      return false;
    }
    CompatImageKey that = (CompatImageKey) other;
    return color == that.color
        && width == that.width
        && height == that.height
        && id.equals(that.id);
  }

  @Override
  public int hashCode() {
    return Objects.hash(id, color, width, height);
  }
}
