package android.graphics;

import java.util.Arrays;

/** Minimal pure-JVM stub for android.graphics.Bitmap backed by an int pixel array. */
public final class Bitmap {
  /** Supported Bitmap pixel configurations. */
  public enum Config {
    ALPHA_8,
    RGB_565,
    ARGB_4444,
    ARGB_8888,
    RGBA_F16,
    HARDWARE
  }

  private int width;
  private int height;
  private Config config;
  private int[] pixels;
  private boolean hasAlpha;
  private boolean recycled;

  private Bitmap(int width, int height, Config config) {
    if (width <= 0 || height <= 0) {
      throw new IllegalArgumentException("width and height must be > 0");
    }
    this.width = width;
    this.height = height;
    this.config = config != null ? config : Config.ARGB_8888;
    this.pixels = new int[width * height];
    this.hasAlpha = this.config != Config.RGB_565;
  }

  public static Bitmap createBitmap(int width, int height, Config config) {
    return new Bitmap(width, height, config);
  }

  public int getWidth() {
    return width;
  }

  public int getHeight() {
    return height;
  }

  public Config getConfig() {
    return config;
  }

  public int getRowBytes() {
    return width * bytesPerPixel(config);
  }

  public int getAllocationByteCount() {
    return height * getRowBytes();
  }

  public int getByteCount() {
    return getAllocationByteCount();
  }

  public boolean isRecycled() {
    return recycled;
  }

  public void recycle() {
    recycled = true;
  }

  public void prepareToDraw() {}

  public void setHasAlpha(boolean hasAlpha) {
    this.hasAlpha = hasAlpha;
  }

  public boolean hasAlpha() {
    return hasAlpha;
  }

  public boolean isMutable() {
    return !recycled;
  }

  public void reconfigure(int width, int height, Config config) {
    if (width <= 0 || height <= 0) {
      throw new IllegalArgumentException("width and height must be > 0");
    }
    int needed = width * height;
    if (pixels.length < needed) {
      pixels = new int[needed];
    }
    this.width = width;
    this.height = height;
    this.config = config != null ? config : Config.ARGB_8888;
    this.recycled = false;
  }

  public void eraseColor(int color) {
    Arrays.fill(pixels, 0, width * height, color);
  }

  public void setPixels(
      int[] pixels, int offset, int stride, int x, int y, int width, int height) {
    for (int row = 0; row < height; row++) {
      System.arraycopy(
          pixels, offset + row * stride, this.pixels, (y + row) * this.width + x, width);
    }
  }

  public void getPixels(
      int[] pixels, int offset, int stride, int x, int y, int width, int height) {
    for (int row = 0; row < height; row++) {
      System.arraycopy(
          this.pixels, (y + row) * this.width + x, pixels, offset + row * stride, width);
    }
  }

  public int getPixel(int x, int y) {
    return pixels[y * width + x];
  }

  public void setPixel(int x, int y, int color) {
    pixels[y * width + x] = color;
  }

  public boolean sameAs(Bitmap other) {
    if (this == other) {
      return true;
    }
    if (other == null
        || width != other.width
        || height != other.height
        || config != other.config) {
      return false;
    }
    int len = width * height;
    for (int i = 0; i < len; i++) {
      if (pixels[i] != other.pixels[i]) {
        return false;
      }
    }
    return true;
  }

  private static int bytesPerPixel(Config config) {
    if (config == null) {
      return 4;
    }
    switch (config) {
      case ALPHA_8:
        return 1;
      case RGB_565:
      case ARGB_4444:
        return 2;
      case RGBA_F16:
        return 8;
      case ARGB_8888:
      case HARDWARE:
      default:
        return 4;
    }
  }
}
