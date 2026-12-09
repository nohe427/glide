package com.bumptech.glide.samples.giphy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import com.bumptech.glide.Priority;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.data.DataFetcher;
import com.bumptech.glide.load.model.GlideUrl;
import com.bumptech.glide.load.model.ModelLoader;
import com.bumptech.glide.load.model.MultiModelLoaderFactory;
import com.bumptech.glide.request.target.Target;
import com.bumptech.glide.util.pool.FactoryPools;
import java.io.InputStream;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/** Unit tests for {@link GiphyModelLoader}. */
@RunWith(JUnit4.class)
public final class GiphyModelLoaderTest {
  private static final String ORIGINAL_URL = "https://media.giphy.test/original.gif";
  private static final String FIXED_WIDTH_URL = "https://media.giphy.test/fixed_width.gif";
  private static final String FIXED_HEIGHT_URL = "https://media.giphy.test/fixed_height.gif";

  private GiphyModelLoader loader;
  private Options options;

  @Before
  public void setUp() {
    loader = createLoader();
    options = new Options();
  }

  @Test
  public void handles_returnsTrue() {
    assertTrue(loader.handles(createResult(ORIGINAL_URL, FIXED_WIDTH_URL, FIXED_HEIGHT_URL)));
  }

  @Test
  public void getUrl_withSizeOriginal_selectsOriginal() {
    Api.GifResult model = createResult(ORIGINAL_URL, FIXED_WIDTH_URL, FIXED_HEIGHT_URL);

    assertEquals(
        ORIGINAL_URL,
        loader.getUrl(model, Target.SIZE_ORIGINAL, Target.SIZE_ORIGINAL, options));
    assertEquals(ORIGINAL_URL, loader.getUrl(model, Target.SIZE_ORIGINAL, 100, options));
    assertEquals(ORIGINAL_URL, loader.getUrl(model, 200, Target.SIZE_ORIGINAL, options));

    ModelLoader.LoadData<InputStream> loadData =
        loader.buildLoadData(model, Target.SIZE_ORIGINAL, Target.SIZE_ORIGINAL, options);
    assertNotNull(loadData);
    assertEquals(ORIGINAL_URL, ((GlideUrl) loadData.sourceKey).toStringUrl());
  }

  @Test
  public void getUrl_withNonPositiveDimensions_selectsOriginalOrFallback() {
    Api.GifResult model = createResult(ORIGINAL_URL, FIXED_WIDTH_URL, FIXED_HEIGHT_URL);

    assertEquals(ORIGINAL_URL, loader.getUrl(model, 0, 0, options));
    assertEquals(ORIGINAL_URL, loader.getUrl(model, 0, 100, options));
    assertEquals(ORIGINAL_URL, loader.getUrl(model, 200, 0, options));
    assertEquals(ORIGINAL_URL, loader.getUrl(model, -1, 100, options));
    assertEquals(ORIGINAL_URL, loader.getUrl(model, 200, -50, options));
    assertEquals(ORIGINAL_URL, loader.getUrl(model, -10, -20, options));

    Api.GifResult missingOriginal = createResult("", FIXED_WIDTH_URL, FIXED_HEIGHT_URL);
    assertEquals(
        FIXED_WIDTH_URL,
        loader.getUrl(missingOriginal, Target.SIZE_ORIGINAL, Target.SIZE_ORIGINAL, options));
    assertEquals(FIXED_WIDTH_URL, loader.getUrl(missingOriginal, 0, 0, options));

    Api.GifResult onlyFixedHeight = createResult("", "", FIXED_HEIGHT_URL);
    assertEquals(FIXED_HEIGHT_URL, loader.getUrl(onlyFixedHeight, -1, -1, options));
  }

  @Test
  public void getUrl_withLargeDimensionsNearIntMax_usesLongMathWithoutOverflow() {
    // fixed_width difference (4,294,966,994) overflows signed 32-bit int to -302, whereas
    // fixed_height difference (294,967,294) is positive and much smaller.
    Api.GifResult nearMaxHeight =
        createResult(
            image(ORIGINAL_URL, 400, 300),
            image(FIXED_WIDTH_URL, 100, 200),
            image(FIXED_HEIGHT_URL, 2_000_000_000, 2_000_000_000));
    assertEquals(
        FIXED_HEIGHT_URL,
        loader.getUrl(nearMaxHeight, Integer.MAX_VALUE, Integer.MAX_VALUE, options));

    // Symmetric case where fixed_width is near Integer.MAX_VALUE and fixed_height overflows 32-bit
    // int to negative.
    Api.GifResult nearMaxWidth =
        createResult(
            image(ORIGINAL_URL, 400, 300),
            image(FIXED_WIDTH_URL, 2_000_000_000, 2_000_000_000),
            image(FIXED_HEIGHT_URL, 100, 200));
    assertEquals(
        FIXED_WIDTH_URL,
        loader.getUrl(nearMaxWidth, Integer.MAX_VALUE, Integer.MAX_VALUE, options));

    // Negative image dimension subtracted from Integer.MAX_VALUE overflows 32-bit int.
    Api.GifResult negativeMetadata =
        createResult(
            image(ORIGINAL_URL, 400, 300),
            image(FIXED_WIDTH_URL, 100, 100),
            image(FIXED_HEIGHT_URL, -10, -10));
    assertEquals(
        FIXED_WIDTH_URL,
        loader.getUrl(negativeMetadata, Integer.MAX_VALUE, Integer.MAX_VALUE, options));
  }

  @Test
  public void getUrl_withNormalPositiveDimensions_matchesClosestBucketAndFallbacks() {
    Api.GifResult model = createResult(ORIGINAL_URL, FIXED_WIDTH_URL, FIXED_HEIGHT_URL);

    // fixed_width is 200x100, fixed_height is 100x200.
    assertEquals(FIXED_WIDTH_URL, loader.getUrl(model, 240, 100, options));
    assertEquals(FIXED_HEIGHT_URL, loader.getUrl(model, 100, 240, options));
    // Equal difference (100) picks fixed_width.
    assertEquals(FIXED_WIDTH_URL, loader.getUrl(model, 150, 150, options));

    // Empty preferred fixed_height URL falls back to fixed_width, then original.
    Api.GifResult emptyFixedHeight = createResult(ORIGINAL_URL, FIXED_WIDTH_URL, "");
    assertEquals(FIXED_WIDTH_URL, loader.getUrl(emptyFixedHeight, 100, 240, options));

    // Empty closer fixed_width URL falls back to valid fixed_height before original (including on
    // wide targets and equal-delta ties), and returns fixed_height instead of null when original
    // also lacks a URL.
    Api.GifResult emptyFixedWidth = createResult(ORIGINAL_URL, "", FIXED_HEIGHT_URL);
    assertEquals(FIXED_HEIGHT_URL, loader.getUrl(emptyFixedWidth, 240, 100, options));
    assertEquals(FIXED_HEIGHT_URL, loader.getUrl(emptyFixedWidth, 150, 150, options));

    Api.GifResult emptyFixedWidthAndOriginal = createResult("", "", FIXED_HEIGHT_URL);
    assertEquals(
        FIXED_HEIGHT_URL, loader.getUrl(emptyFixedWidthAndOriginal, 240, 100, options));

    Api.GifResult nullFixedWidthUrl =
        createResult(
            image(ORIGINAL_URL, 400, 300),
            image(null, 200, 100),
            image(FIXED_HEIGHT_URL, 100, 200));
    assertEquals(FIXED_HEIGHT_URL, loader.getUrl(nullFixedWidthUrl, 240, 100, options));

    Api.GifResult onlyOriginal = createResult(ORIGINAL_URL, "", "");
    assertEquals(ORIGINAL_URL, loader.getUrl(onlyOriginal, 240, 100, options));

    Api.GifResult emptyAll = createResult("", "", "");
    assertNull(loader.getUrl(emptyAll, 200, 100, options));
    assertNull(loader.buildLoadData(emptyAll, 200, 100, options));
  }

  @Test
  public void getUrl_withNullFields_returnsNullOrFallbackSafely() {
    assertNull(loader.getUrl(null, 100, 100, options));

    Api.GifResult noImages = new Api.GifResult();
    assertNull(loader.getUrl(noImages, 100, 100, options));

    Api.GifResult partialImages = new Api.GifResult();
    partialImages.images = new Api.GifUrlSet();
    partialImages.images.original = image(ORIGINAL_URL, 400, 300);
    assertEquals(
        ORIGINAL_URL,
        loader.getUrl(partialImages, Target.SIZE_ORIGINAL, Target.SIZE_ORIGINAL, options));
    assertEquals(ORIGINAL_URL, loader.getUrl(partialImages, 100, 200, options));

    Api.GifResult nullFixedWidthWithFixedHeight =
        createResult(
            image(ORIGINAL_URL, 400, 300), null, image(FIXED_HEIGHT_URL, 100, 200));
    assertEquals(FIXED_HEIGHT_URL, loader.getUrl(nullFixedWidthWithFixedHeight, 240, 100, options));
  }

  private static Api.GifResult createResult(
      String originalUrl, String fixedWidthUrl, String fixedHeightUrl) {
    return createResult(
        image(originalUrl, 400, 300),
        image(fixedWidthUrl, 200, 100),
        image(fixedHeightUrl, 100, 200));
  }

  private static Api.GifResult createResult(
      Api.GifImage original, Api.GifImage fixedWidth, Api.GifImage fixedHeight) {
    Api.GifResult result = new Api.GifResult();
    result.id = "test-gif";
    result.images = new Api.GifUrlSet();
    result.images.original = original;
    result.images.fixed_width = fixedWidth;
    result.images.fixed_height = fixedHeight;
    return result;
  }

  private static Api.GifImage image(String url, int width, int height) {
    Api.GifImage gifImage = new Api.GifImage();
    gifImage.url = url;
    gifImage.width = width;
    gifImage.height = height;
    return gifImage;
  }

  private static GiphyModelLoader createLoader() {
    final DataFetcher<InputStream> stubFetcher =
        new DataFetcher<InputStream>() {
          @Override
          public void loadData(
              @NonNull Priority priority,
              @NonNull DataCallback<? super InputStream> callback) {
            // Do nothing.
          }

          @Override
          public void cleanup() {
            // Do nothing.
          }

          @Override
          public void cancel() {
            // Do nothing.
          }

          @NonNull
          @Override
          public Class<InputStream> getDataClass() {
            return InputStream.class;
          }

          @NonNull
          @Override
          public DataSource getDataSource() {
            return DataSource.REMOTE;
          }
        };
    final ModelLoader<GlideUrl, InputStream> stubUrlLoader =
        new ModelLoader<GlideUrl, InputStream>() {
          @Override
          public LoadData<InputStream> buildLoadData(
              @NonNull GlideUrl model, int width, int height, @NonNull Options options) {
            return new LoadData<>(model, stubFetcher);
          }

          @Override
          public boolean handles(@NonNull GlideUrl model) {
            return true;
          }
        };
    MultiModelLoaderFactory multiFactory =
        new MultiModelLoaderFactory(FactoryPools.<Throwable>threadSafeList()) {
          @NonNull
          @Override
          @SuppressWarnings("unchecked")
          public <Model, Data> ModelLoader<Model, Data> build(
              @NonNull Class<Model> modelClass, @NonNull Class<Data> dataClass) {
            return (ModelLoader<Model, Data>) stubUrlLoader;
          }
        };
    return (GiphyModelLoader) new GiphyModelLoader.Factory().build(multiFactory);
  }
}
