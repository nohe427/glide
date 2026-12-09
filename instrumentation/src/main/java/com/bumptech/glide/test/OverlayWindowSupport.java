package com.bumptech.glide.test;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.PixelFormat;
import android.graphics.drawable.Animatable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.view.View;
import android.view.WindowManager;
import android.view.WindowManager.LayoutParams;
import android.widget.ImageView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.bumptech.glide.util.Preconditions;
import com.bumptech.glide.util.Util;

/**
 * Shared overlay window lifecycle and {@link Animatable} cleanup helper for instrumentation tests
 * and Robolectric regression tests.
 */
public final class OverlayWindowSupport {

  private OverlayWindowSupport() {
    // Utility class.
  }

  /**
   * Builds non-focusable, non-touchable {@link WindowManager.LayoutParams} suitable for adding an
   * overlay test view for the current device SDK level.
   */
  @NonNull
  public static LayoutParams createOverlayLayoutParams() {
    return createOverlayLayoutParams(Build.VERSION.SDK_INT);
  }

  /**
   * Builds non-focusable, non-touchable {@link WindowManager.LayoutParams} suitable for adding an
   * overlay test view on {@code sdkInt}.
   */
  @NonNull
  public static LayoutParams createOverlayLayoutParams(int sdkInt) {
    LayoutParams layoutParams = new LayoutParams();
    layoutParams.height = LayoutParams.MATCH_PARENT;
    layoutParams.width = LayoutParams.MATCH_PARENT;
    layoutParams.format = PixelFormat.TRANSLUCENT;
    layoutParams.flags = LayoutParams.FLAG_NOT_FOCUSABLE | LayoutParams.FLAG_NOT_TOUCHABLE;
    layoutParams.type = resolveOverlayWindowType(sdkInt);
    return layoutParams;
  }

  @SuppressLint("InlinedApi")
  @SuppressWarnings("deprecation")
  static int resolveOverlayWindowType(int sdkInt) {
    if (sdkInt >= Build.VERSION_CODES.O) {
      return LayoutParams.TYPE_APPLICATION_OVERLAY;
    }
    if (sdkInt == Build.VERSION_CODES.M) {
      return LayoutParams.TYPE_TOAST;
    }
    return LayoutParams.TYPE_SYSTEM_ALERT;
  }

  /**
   * Adds {@code view} to {@link WindowManager} using non-focusable, non-touchable overlay layout
   * parameters. Must be called on the main thread.
   */
  public static void addOverlayView(@NonNull Context context, @NonNull View view) {
    Preconditions.checkNotNull(context);
    Preconditions.checkNotNull(view);
    Util.assertMainThread();
    WindowManager windowManager = Preconditions.checkNotNull(getWindowManager(context));
    windowManager.addView(view, createOverlayLayoutParams());
  }

  /**
   * Synchronously removes {@code view} from {@link WindowManager} via {@link
   * WindowManager#removeViewImmediate(View)} if it is currently attached or parented to a window,
   * safely returning {@code false} if {@code view} is {@code null}, unattached, or already removed.
   * Must be called on the main thread.
   */
  public static boolean removeOverlayView(@NonNull Context context, @Nullable View view) {
    Preconditions.checkNotNull(context);
    Util.assertMainThread();
    if (view == null || !isOverlayViewAttached(view)) {
      return false;
    }
    WindowManager windowManager = getWindowManager(context);
    if (windowManager == null) {
      return false;
    }
    try {
      windowManager.removeViewImmediate(view);
      return true;
    } catch (IllegalArgumentException e) {
      // Already removed or not registered with WindowManager.
      return false;
    }
  }

  /**
   * Stops {@code drawable} if it implements {@link Animatable}. Must be called on the main thread.
   */
  public static void stopDrawable(@Nullable Drawable drawable) {
    Util.assertMainThread();
    if (drawable instanceof Animatable) {
      ((Animatable) drawable).stop();
    }
  }

  /**
   * Stops any {@link Animatable} drawable held by {@code view} and any supplied {@code drawables},
   * then deterministically detaches {@code view} from {@link WindowManager} even if stopping throws.
   * Must be called on the main thread.
   */
  public static void cleanUpOverlay(
      @NonNull Context context, @Nullable View view, @Nullable Drawable... drawables) {
    Preconditions.checkNotNull(context);
    Util.assertMainThread();
    Drawable viewDrawable = null;
    try {
      if (view instanceof ImageView) {
        viewDrawable = ((ImageView) view).getDrawable();
        stopDrawable(viewDrawable);
      }
      if (drawables != null) {
        for (Drawable drawable : drawables) {
          if (drawable != viewDrawable) {
            stopDrawable(drawable);
          }
        }
      }
    } finally {
      removeOverlayView(context, view);
    }
  }

  private static boolean isOverlayViewAttached(@NonNull View view) {
    return view.isAttachedToWindow() || view.getParent() != null;
  }

  @Nullable
  private static WindowManager getWindowManager(@NonNull Context context) {
    return (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
  }
}
