package android.graphics.drawable;

import android.graphics.Bitmap;

/** Minimal pure-JVM stub for android.graphics.drawable.BitmapDrawable. */
public class BitmapDrawable extends Drawable {
  private final Bitmap bitmap;

  public BitmapDrawable(Bitmap bitmap) {
    this.bitmap = bitmap;
  }

  public Bitmap getBitmap() {
    return bitmap;
  }

  @Override
  public int getIntrinsicWidth() {
    return bitmap != null ? bitmap.getWidth() : -1;
  }

  @Override
  public int getIntrinsicHeight() {
    return bitmap != null ? bitmap.getHeight() : -1;
  }
}
