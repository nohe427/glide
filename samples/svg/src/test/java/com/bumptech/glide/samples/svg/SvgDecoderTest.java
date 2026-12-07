package com.bumptech.glide.samples.svg;

import static com.bumptech.glide.request.target.Target.SIZE_ORIGINAL;
import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.RectF;
import android.graphics.drawable.PictureDrawable;
import androidx.test.core.app.ApplicationProvider;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.engine.Resource;
import com.caverock.androidsvg.SVG;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** Unit tests for {@link SvgDecoder} and {@link SvgDrawableTranscoder}. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class SvgDecoderTest {
  private SvgDecoder decoder;
  private SvgDrawableTranscoder transcoder;
  private Options options;
  private Context context;
  private String previousSaxFactoryProperty;

  @Before
  public void setUp() {
    previousSaxFactoryProperty = NamespaceAwareSaxParserFactory.install();
    decoder = new SvgDecoder();
    transcoder = new SvgDrawableTranscoder();
    options = new Options();
    context = ApplicationProvider.getApplicationContext();
  }

  @After
  public void tearDown() {
    NamespaceAwareSaxParserFactory.restore(previousSaxFactoryProperty);
  }

  @Test
  public void decode_androidToyWithoutViewBox_synthesizesViewBoxAndPreservesAspectOnSquareTarget()
      throws IOException {
    try (InputStream stream = context.getResources().openRawResource(R.raw.android_toy_h)) {
      Resource<SVG> svgResource = decoder.decode(stream, 300, 300, options);
      SVG svg = svgResource.get();

      assertThat(svg.getDocumentViewBox()).isEqualTo(new RectF(0f, 0f, 640f, 960f));
      assertThat(svg.getDocumentWidth()).isEqualTo(200f);
      assertThat(svg.getDocumentHeight()).isEqualTo(300f);

      PictureDrawable drawable = transcoder.transcode(svgResource, options).get();
      assertThat(drawable.getIntrinsicWidth()).isEqualTo(200);
      assertThat(drawable.getIntrinsicHeight()).isEqualTo(300);
      assertThat(hasNonEmptyPixels(drawable)).isTrue();
    }
  }

  @Test
  public void decode_androidToyWithoutViewBox_handlesSizeOriginalModes() throws IOException {
    try (InputStream stream = context.getResources().openRawResource(R.raw.android_toy_h)) {
      SVG original = decoder.decode(stream, SIZE_ORIGINAL, SIZE_ORIGINAL, options).get();
      assertThat(original.getDocumentViewBox()).isEqualTo(new RectF(0f, 0f, 640f, 960f));
      assertThat(original.getDocumentWidth()).isEqualTo(640f);
      assertThat(original.getDocumentHeight()).isEqualTo(960f);
    }

    try (InputStream stream = context.getResources().openRawResource(R.raw.android_toy_h)) {
      SVG widthOnly = decoder.decode(stream, 320, SIZE_ORIGINAL, options).get();
      assertThat(widthOnly.getDocumentWidth()).isEqualTo(320f);
      assertThat(widthOnly.getDocumentHeight()).isEqualTo(480f);
    }

    try (InputStream stream = context.getResources().openRawResource(R.raw.android_toy_h)) {
      SVG heightOnly = decoder.decode(stream, SIZE_ORIGINAL, 300, options).get();
      assertThat(heightOnly.getDocumentWidth()).isEqualTo(200f);
      assertThat(heightOnly.getDocumentHeight()).isEqualTo(300f);
    }
  }

  @Test
  public void decode_withExistingViewBox_preservesViewBoxAndScalesAspectRatio() throws IOException {
    String svgXml =
        "<svg xmlns='http://www.w3.org/2000/svg' width='240' height='160' viewBox='10 20 240 160'>"
            + "<rect x='10' y='20' width='240' height='160' fill='#ff0000'/>"
            + "</svg>";

    Resource<SVG> svgResource = decoder.decode(toStream(svgXml), 300, 300, options);
    SVG svg = svgResource.get();

    assertThat(svg.getDocumentViewBox()).isEqualTo(new RectF(10f, 20f, 250f, 180f));
    assertThat(svg.getDocumentWidth()).isEqualTo(300f);
    assertThat(svg.getDocumentHeight()).isEqualTo(200f);

    PictureDrawable drawable = transcoder.transcode(svgResource, options).get();
    assertThat(drawable.getIntrinsicWidth()).isEqualTo(300);
    assertThat(drawable.getIntrinsicHeight()).isEqualTo(200);
    assertThat(hasNonEmptyPixels(drawable)).isTrue();
  }

  @Test
  public void decode_viewBoxOnlyWithoutExplicitSize_resolvesIntrinsicAndScaledDimensions()
      throws IOException {
    String svgXml =
        "<svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 240 160'>"
            + "<rect width='240' height='160' fill='#00ff00'/>"
            + "</svg>";

    Resource<SVG> originalResource =
        decoder.decode(toStream(svgXml), SIZE_ORIGINAL, SIZE_ORIGINAL, options);
    assertThat(originalResource.get().getDocumentWidth()).isEqualTo(240f);
    assertThat(originalResource.get().getDocumentHeight()).isEqualTo(160f);
    PictureDrawable originalDrawable = transcoder.transcode(originalResource, options).get();
    assertThat(originalDrawable.getIntrinsicWidth()).isEqualTo(240);
    assertThat(originalDrawable.getIntrinsicHeight()).isEqualTo(160);

    Resource<SVG> scaledResource = decoder.decode(toStream(svgXml), 300, 300, options);
    PictureDrawable scaledDrawable = transcoder.transcode(scaledResource, options).get();
    assertThat(scaledDrawable.getIntrinsicWidth()).isEqualTo(300);
    assertThat(scaledDrawable.getIntrinsicHeight()).isEqualTo(200);
  }

  @Test
  public void decode_mismatchedViewBoxAndFractionalRounding_honorsResolvedDimensions()
      throws IOException {
    String fractionalSvg =
        "<svg xmlns='http://www.w3.org/2000/svg' width='100' height='33'>"
            + "<rect width='100' height='33' fill='#0000ff'/>"
            + "</svg>";
    Resource<SVG> fractionalResource = decoder.decode(toStream(fractionalSvg), 10, 10, options);
    PictureDrawable fractionalDrawable = transcoder.transcode(fractionalResource, options).get();
    assertThat(fractionalDrawable.getIntrinsicWidth()).isEqualTo(10);
    assertThat(fractionalDrawable.getIntrinsicHeight()).isEqualTo(3);

    String mismatchedViewBoxSvg =
        "<svg xmlns='http://www.w3.org/2000/svg' width='200' height='200' viewBox='0 0 400 100'>"
            + "<rect width='400' height='100' fill='#0000ff'/>"
            + "</svg>";
    Resource<SVG> mismatchedResource =
        decoder.decode(toStream(mismatchedViewBoxSvg), 100, 100, options);
    PictureDrawable mismatchedDrawable = transcoder.transcode(mismatchedResource, options).get();
    assertThat(mismatchedDrawable.getIntrinsicWidth()).isEqualTo(100);
    assertThat(mismatchedDrawable.getIntrinsicHeight()).isEqualTo(100);
  }

  @Test
  public void decode_malformedSvg_throwsIOException() {
    assertThrows(
        IOException.class,
        () -> decoder.decode(toStream("<svg><rect width='10'"), 100, 100, options));
  }

  private static InputStream toStream(String content) {
    return new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8));
  }

  private static boolean hasNonEmptyPixels(PictureDrawable drawable) {
    int width = Math.max(1, drawable.getIntrinsicWidth());
    int height = Math.max(1, drawable.getIntrinsicHeight());
    Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
    try {
      Canvas canvas = new Canvas(bitmap);
      drawable.setBounds(0, 0, width, height);
      drawable.draw(canvas);
      int[] pixels = new int[width * height];
      bitmap.getPixels(pixels, 0, width, 0, 0, width, height);
      for (int pixel : pixels) {
        if ((pixel & 0x00FFFFFF) != 0) {
          return true;
        }
      }
      return false;
    } finally {
      bitmap.recycle();
    }
  }
}
