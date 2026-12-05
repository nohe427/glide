package com.bumptech.glide.compatjavatest;

import android.graphics.Bitmap;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.engine.GlideException;
import com.bumptech.glide.request.RequestListener;
import com.bumptech.glide.request.target.Target;

/**
 * {@link RequestListener} implementation matching Glide #35 nullability annotations for {@link
 * Bitmap} loads.
 */
public final class CompatBitmapRequestListener implements RequestListener<Bitmap> {
  private boolean resourceReadyCalled;
  private boolean loadFailedCalled;
  @Nullable private Bitmap readyBitmap;
  @Nullable private Object readyModel;
  @Nullable private DataSource readyDataSource;
  @Nullable private GlideException failedException;
  @Nullable private Object failedModel;

  @Override
  public boolean onLoadFailed(
      @Nullable GlideException e,
      @Nullable Object model,
      @NonNull Target<Bitmap> target,
      boolean isFirstResource) {
    loadFailedCalled = true;
    failedException = e;
    failedModel = model;
    return false;
  }

  @Override
  public boolean onResourceReady(
      @NonNull Bitmap resource,
      @NonNull Object model,
      @NonNull Target<Bitmap> target,
      @NonNull DataSource dataSource,
      boolean isFirstResource) {
    resourceReadyCalled = true;
    readyBitmap = resource;
    readyModel = model;
    readyDataSource = dataSource;
    return false;
  }

  /** Returns whether {@link #onResourceReady} has been invoked. */
  public boolean isResourceReadyCalled() {
    return resourceReadyCalled;
  }

  /** Returns whether {@link #onLoadFailed} has been invoked. */
  public boolean isLoadFailedCalled() {
    return loadFailedCalled;
  }

  /** Returns the decoded {@link Bitmap} delivered to {@link #onResourceReady}. */
  @Nullable
  public Bitmap getReadyBitmap() {
    return readyBitmap;
  }

  /** Returns the model passed to {@link #onResourceReady}. */
  @Nullable
  public Object getReadyModel() {
    return readyModel;
  }

  /** Returns the {@link DataSource} passed to {@link #onResourceReady}. */
  @Nullable
  public DataSource getReadyDataSource() {
    return readyDataSource;
  }

  /** Returns the {@link GlideException} passed to {@link #onLoadFailed}. */
  @Nullable
  public GlideException getFailedException() {
    return failedException;
  }

  /** Returns the model passed to {@link #onLoadFailed}. */
  @Nullable
  public Object getFailedModel() {
    return failedModel;
  }
}
