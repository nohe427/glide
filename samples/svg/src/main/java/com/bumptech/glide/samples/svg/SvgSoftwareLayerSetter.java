package com.bumptech.glide.samples.svg;

import android.graphics.drawable.PictureDrawable;
import android.widget.ImageView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.engine.GlideException;
import com.bumptech.glide.request.RequestListener;
import com.bumptech.glide.request.target.ImageViewTarget;
import com.bumptech.glide.request.target.Target;

/**
 * Listener which updates the {@link ImageView} to be software rendered, because {@link
 * com.caverock.androidsvg.SVG SVG}/{@link android.graphics.Picture Picture} can't render on a
 * hardware backed {@link android.graphics.Canvas Canvas}.
 */
public class SvgSoftwareLayerSetter implements RequestListener<PictureDrawable> {

  @Override
  public boolean onLoadFailed(
      @Nullable GlideException e,
      @Nullable Object model,
      @NonNull Target<PictureDrawable> target,
      boolean isFirstResource) {
    setLayerType(target, ImageView.LAYER_TYPE_NONE);
    return false;
  }

  @Override
  public boolean onResourceReady(
      @NonNull PictureDrawable resource,
      @NonNull Object model,
      @NonNull Target<PictureDrawable> target,
      @NonNull DataSource dataSource,
      boolean isFirstResource) {
    setLayerType(target, ImageView.LAYER_TYPE_SOFTWARE);
    return false;
  }

  private static void setLayerType(@NonNull Target<PictureDrawable> target, int layerType) {
    if (target instanceof ImageViewTarget<?>) {
      ImageView view = ((ImageViewTarget<?>) target).getView();
      view.setLayerType(layerType, null);
    }
  }
}
