package com.bumptech.glide.compatjavatest;

import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.bumptech.glide.request.target.CustomTarget;
import com.bumptech.glide.request.transition.Transition;

/** {@link CustomTarget} capturing decoded {@link Bitmap} results or failures for verification. */
public final class CompatBitmapTarget extends CustomTarget<Bitmap> {
  private boolean resourceReadyCalled;
  private boolean loadFailedCalled;
  private boolean loadClearedCalled;
  @Nullable private Bitmap bitmap;

  /** Creates a target requesting {@link com.bumptech.glide.request.target.Target#SIZE_ORIGINAL}. */
  public CompatBitmapTarget() {
    super();
  }

  /** Creates a target requesting explicit pixel dimensions. */
  public CompatBitmapTarget(int width, int height) {
    super(width, height);
  }

  @Override
  public void onResourceReady(
      @NonNull Bitmap resource, @Nullable Transition<? super Bitmap> transition) {
    resourceReadyCalled = true;
    bitmap = resource;
  }

  @Override
  public void onLoadFailed(@Nullable Drawable errorDrawable) {
    loadFailedCalled = true;
  }

  @Override
  public void onLoadCleared(@Nullable Drawable placeholder) {
    loadClearedCalled = true;
    bitmap = null;
  }

  /** Returns whether the load has completed with either success or failure. */
  public boolean isDone() {
    return resourceReadyCalled || loadFailedCalled;
  }

  /** Returns whether {@link #onResourceReady} was called. */
  public boolean isResourceReadyCalled() {
    return resourceReadyCalled;
  }

  /** Returns whether {@link #onLoadFailed} was called. */
  public boolean isLoadFailedCalled() {
    return loadFailedCalled;
  }

  /** Returns whether {@link #onLoadCleared} was called. */
  public boolean isLoadClearedCalled() {
    return loadClearedCalled;
  }

  /** Returns the decoded {@link Bitmap}, or {@code null} if not ready or cleared. */
  @Nullable
  public Bitmap getBitmap() {
    return bitmap;
  }
}
