package com.bumptech.glide.util;

import android.graphics.drawable.Drawable;
import android.view.View;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.bumptech.glide.ListPreloader;
import com.bumptech.glide.request.target.CustomViewTarget;
import com.bumptech.glide.request.target.SizeReadyCallback;
import com.bumptech.glide.request.transition.Transition;
import java.util.Arrays;

/**
 * A {@link com.bumptech.glide.ListPreloader.PreloadSizeProvider} that will extract the preload size
 * from a given {@link android.view.View}.
 *
 * @param <T> The type of the model the size should be provided for.
 */
public final class ViewPreloadSizeProvider<T>
    implements ListPreloader.PreloadSizeProvider<T>, SizeReadyCallback {
  private int[] size;

  // We need to keep a strong reference to the Target so that it isn't garbage collected due to a
  // weak reference
  // while we're waiting to get its size.
  @Nullable private SizeViewTarget viewTarget;

  /**
   * Constructor that does nothing by default and requires users to call {@link
   * #setView(android.view.View)} when a View is available to registerComponents the dimensions
   * returned by this class.
   */
  public ViewPreloadSizeProvider() {
    // This constructor is intentionally empty. Nothing special is needed here.
  }

  /**
   * Constructor that will extract the preload size from a given {@link android.view.View}.
   *
   * @param view A not null View the size will be extracted from async using an {@link
   *     android.view.ViewTreeObserver .OnPreDrawListener}
   */
  // Public API.
  @SuppressWarnings("WeakerAccess")
  public ViewPreloadSizeProvider(@NonNull View view) {
    setView(view);
  }

  @Nullable
  @Override
  public int[] getPreloadSize(@NonNull T item, int adapterPosition, int itemPosition) {
    if (size == null) {
      return null;
    } else {
      return Arrays.copyOf(size, size.length);
    }
  }

  @Override
  public void onSizeReady(int width, int height) {
    size = new int[] {width, height};
    clearViewTarget();
  }

  /**
   * Sets the {@link android.view.View} the size will be extracted.
   *
   * <p>Note - only the first call to this method will be obeyed, subsequent requests will be
   * ignored.
   *
   * @param view A not null View the size will be extracted async with an {@link
   *     android.view.ViewTreeObserver .OnPreDrawListener}
   */
  public void setView(@NonNull View view) {
    if (size != null) {
      return;
    }
    if (viewTarget != null) {
      if (viewTarget.getView() == view) {
        viewTarget.getSize(this);
        return;
      }
      if (!isPendingTargetStalled(viewTarget, view)) {
        return;
      }
      clearViewTarget();
    }
    SizeViewTarget target = new SizeViewTarget(view, this);
    viewTarget = target;
    target.getSize(this);
    if (size == null && target.equals(viewTarget)) {
      target.startTrackingPendingView();
    }
  }

  private static boolean isPendingTargetStalled(
      @NonNull SizeViewTarget target, @NonNull View newView) {
    View currentView = target.getView();
    if (target.laidOutWithEmptySize || currentView.getVisibility() == View.GONE) {
      return true;
    }
    if (currentView.isLaidOut()
        && !currentView.isLayoutRequested()
        && isEmptyAdjustedSize(currentView, currentView.getWidth(), currentView.getHeight())) {
      return true;
    }
    return !currentView.isAttachedToWindow() && newView.isAttachedToWindow();
  }

  @Synthetic
  static boolean isEmptyAdjustedSize(@NonNull View view, int width, int height) {
    int adjustedWidth = width - view.getPaddingLeft() - view.getPaddingRight();
    int adjustedHeight = height - view.getPaddingTop() - view.getPaddingBottom();
    return adjustedWidth <= 0 || adjustedHeight <= 0;
  }

  @Synthetic
  void onPendingViewDetached(@NonNull SizeViewTarget detachedTarget) {
    if (detachedTarget.equals(viewTarget)) {
      clearViewTarget();
    }
  }

  private void clearViewTarget() {
    SizeViewTarget target = viewTarget;
    if (target == null) {
      return;
    }
    viewTarget = null;
    target.clear();
  }

  static final class SizeViewTarget extends CustomViewTarget<View, Object>
      implements View.OnAttachStateChangeListener, View.OnLayoutChangeListener {
    @Nullable private ViewPreloadSizeProvider<?> provider;
    private boolean listenersAttached;
    @Synthetic boolean laidOutWithEmptySize;

    SizeViewTarget(@NonNull View view) {
      this(view, /* provider= */ null);
    }

    SizeViewTarget(@NonNull View view, @Nullable ViewPreloadSizeProvider<?> provider) {
      super(view);
      this.provider = provider;
    }

    @Synthetic
    void startTrackingPendingView() {
      if (listenersAttached) {
        return;
      }
      listenersAttached = true;
      view.addOnAttachStateChangeListener(this);
      view.addOnLayoutChangeListener(this);
    }

    @Synthetic
    void clear() {
      provider = null;
      if (listenersAttached) {
        listenersAttached = false;
        view.removeOnAttachStateChangeListener(this);
        view.removeOnLayoutChangeListener(this);
        onLoadCleared(/* placeholder= */ null);
      }
    }

    @Override
    public void onViewAttachedToWindow(@NonNull View v) {
      // Do nothing.
    }

    @Override
    public void onViewDetachedFromWindow(@NonNull View v) {
      ViewPreloadSizeProvider<?> owner = provider;
      if (owner != null) {
        owner.onPendingViewDetached(this);
      } else {
        clear();
      }
    }

    @Override
    public void onLayoutChange(
        View v,
        int left,
        int top,
        int right,
        int bottom,
        int oldLeft,
        int oldTop,
        int oldRight,
        int oldBottom) {
      laidOutWithEmptySize = isEmptyAdjustedSize(v, right - left, bottom - top);
    }

    @Override
    protected void onResourceCleared(@Nullable Drawable placeholder) {}

    @Override
    public void onLoadFailed(@Nullable Drawable errorDrawable) {}

    @Override
    public void onResourceReady(
        @NonNull Object resource, @Nullable Transition<? super Object> transition) {}
  }
}
