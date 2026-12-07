package com.bumptech.glide.samples.giphy;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.model.GlideUrl;
import com.bumptech.glide.load.model.ModelLoader;
import com.bumptech.glide.load.model.ModelLoaderFactory;
import com.bumptech.glide.load.model.MultiModelLoaderFactory;
import com.bumptech.glide.load.model.stream.BaseGlideUrlLoader;
import com.bumptech.glide.request.target.Target;
import com.bumptech.glide.samples.giphy.Api.GifResult;
import java.io.InputStream;

/**
 * A model loader that translates a POJO mirroring a JSON object representing a single image from
 * Giphy's api into an {@link java.io.InputStream} that can be decoded into an {@link
 * android.graphics.drawable.Drawable}.
 */
public final class GiphyModelLoader extends BaseGlideUrlLoader<Api.GifResult> {

  @Override
  public boolean handles(@NonNull Api.GifResult model) {
    return true;
  }

  private GiphyModelLoader(ModelLoader<GlideUrl, InputStream> urlLoader) {
    super(urlLoader);
  }

  @Override
  @Nullable
  protected String getUrl(Api.GifResult model, int width, int height, Options options) {
    if (model == null || model.images == null) {
      return null;
    }
    if (!hasPositiveDimensions(width, height)) {
      return firstNonEmptyUrl(
          model.images.original, model.images.fixed_width, model.images.fixed_height);
    }
    Api.GifImage fixedHeight = model.images.fixed_height;
    long fixedHeightDifference = getDifference(fixedHeight, width, height);
    Api.GifImage fixedWidth = model.images.fixed_width;
    long fixedWidthDifference = getDifference(fixedWidth, width, height);
    if (fixedHeightDifference < fixedWidthDifference && hasUrl(fixedHeight)) {
      return fixedHeight.url;
    } else if (hasUrl(fixedWidth)) {
      return fixedWidth.url;
    } else if (hasUrl(model.images.original)) {
      return model.images.original.url;
    } else {
      return null;
    }
  }

  private static boolean hasPositiveDimensions(int width, int height) {
    return isPositiveDimension(width) && isPositiveDimension(height);
  }

  private static boolean isPositiveDimension(int dimension) {
    return dimension > 0 && dimension != Target.SIZE_ORIGINAL;
  }

  private static long getDifference(@Nullable Api.GifImage gifImage, int width, int height) {
    if (gifImage == null) {
      return Long.MAX_VALUE;
    }
    return Math.abs((long) width - gifImage.width) + Math.abs((long) height - gifImage.height);
  }

  @Nullable
  private static String firstNonEmptyUrl(Api.GifImage... images) {
    for (Api.GifImage image : images) {
      if (hasUrl(image)) {
        return image.url;
      }
    }
    return null;
  }

  private static boolean hasUrl(@Nullable Api.GifImage image) {
    return image != null && image.url != null && !image.url.isEmpty();
  }

  /** The default factory for {@link com.bumptech.glide.samples.giphy.GiphyModelLoader}s. */
  public static final class Factory implements ModelLoaderFactory<GifResult, InputStream> {
    @NonNull
    @Override
    public ModelLoader<Api.GifResult, InputStream> build(MultiModelLoaderFactory multiFactory) {
      return new GiphyModelLoader(multiFactory.build(GlideUrl.class, InputStream.class));
    }

    @Override
    public void teardown() {
      // Do nothing.
    }
  }
}
