package com.bumptech.glide.compatjavatest;

/** Raw intermediate payload produced by {@link CompatModelLoader}. */
public final class CompatPayload {
  private final int color;
  private final int width;
  private final int height;

  /** Creates a payload describing an image fill color and pixel dimensions. */
  public CompatPayload(int color, int width, int height) {
    this.color = color;
    this.width = width;
    this.height = height;
  }

  /** Returns the ARGB fill color. */
  public int getColor() {
    return color;
  }

  /** Returns the requested width in pixels. */
  public int getWidth() {
    return width;
  }

  /** Returns the requested height in pixels. */
  public int getHeight() {
    return height;
  }
}
