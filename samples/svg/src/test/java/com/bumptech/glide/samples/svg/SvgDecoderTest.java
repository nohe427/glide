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
import com.bumptech.glide.load.data.InputStreamRewinder;
import com.bumptech.glide.load.engine.Resource;
import com.bumptech.glide.load.engine.bitmap_recycle.LruArrayPool;
import com.bumptech.glide.load.resource.SimpleResource;
import com.caverock.androidsvg.SVG;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.zip.GZIPOutputStream;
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

  @Test
  public void handles_validSvgHeadersAndGzip_returnsTrueAndRewindsStream() throws IOException {
    String[] validSamples = {
      "<svg xmlns='http://www.w3.org/2000/svg' width='10' height='10'/>",
      "\uFEFF  \n<?xml version='1.0' encoding='UTF-8'?><!-- c --><svg width='10' height='10'/>",
      "<svg:svg xmlns:svg='http://www.w3.org/2000/svg' width='10' height='10'/>",
    };
    for (String sample : validSamples) {
      byte[] bytes = sample.getBytes(StandardCharsets.UTF_8);
      CloseTrackingStream stream = new CloseTrackingStream(new ByteArrayInputStream(bytes), true);
      assertThat(decoder.handles(stream, options)).isTrue();
      assertThat(stream.closed).isFalse();
      assertThat(readRemaining(stream)).isEqualTo(bytes);
    }

    try (InputStream rawToy = context.getResources().openRawResource(R.raw.android_toy_h)) {
      byte[] toyBytes = readRemaining(rawToy);
      CloseTrackingStream toyStream =
          new CloseTrackingStream(new ByteArrayInputStream(toyBytes), true);
      assertThat(decoder.handles(toyStream, options)).isTrue();
      assertThat(toyStream.closed).isFalse();
      assertThat(readRemaining(toyStream)).isEqualTo(toyBytes);

      byte[] gzippedToy = gzip(toyBytes);
      CloseTrackingStream gzipStream =
          new CloseTrackingStream(new ByteArrayInputStream(gzippedToy), true);
      assertThat(decoder.handles(gzipStream, options)).isTrue();
      assertThat(gzipStream.closed).isFalse();
      assertThat(readRemaining(gzipStream)).isEqualTo(gzippedToy);
    }
  }

  @Test
  public void handles_nonSvgBinaryXmlAndDoctype_returnsFalseAndRewindsStream() throws IOException {
    byte[][] invalidPayloads = {
      new byte[0],
      new byte[] {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'},
      new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0},
      "<html><body>Not an SVG</body></html>".getBytes(StandardCharsets.UTF_8),
      "<?xml version='1.0'?><vector xmlns='http://schemas.android.com'/>"
          .getBytes(StandardCharsets.UTF_8),
      "<svg2 xmlns='http://www.w3.org/2000/svg'/>".getBytes(StandardCharsets.UTF_8),
      "<!DOCTYPE svg [<!ENTITY xxe SYSTEM 'file:///etc/passwd'>]><svg>&xxe;</svg>"
          .getBytes(StandardCharsets.UTF_8),
      "<!ENTITY foo 'bar'><svg/>".getBytes(StandardCharsets.UTF_8),
      gzip("<!DOCTYPE svg [<!ENTITY a 'b'>]><svg/>".getBytes(StandardCharsets.UTF_8)),
    };
    for (byte[] payload : invalidPayloads) {
      CloseTrackingStream stream = new CloseTrackingStream(new ByteArrayInputStream(payload), true);
      assertThat(decoder.handles(stream, options)).isFalse();
      assertThat(stream.closed).isFalse();
      assertThat(readRemaining(stream)).isEqualTo(payload);
    }
  }

  @Test
  public void decode_doctypeEntityXxeAndBillionLaughs_throwsIOException() throws IOException {
    File secretFile = File.createTempFile("svg-xxe-secret", ".txt");
    try {
      Files.write(secretFile.toPath(), "TOP_SECRET_XXE".getBytes(StandardCharsets.UTF_8));
      String xxePayload =
          "<?xml version='1.0' encoding='UTF-8'?>\n"
              + "<!DOCTYPE svg [\n"
              + "  <!ENTITY xxe SYSTEM '"
              + secretFile.toURI()
              + "'>\n"
              + "]>\n"
              + "<svg xmlns='http://www.w3.org/2000/svg' width='100' height='100'>"
              + "<text>&xxe;</text></svg>";
      assertThrows(
          IOException.class, () -> decoder.decode(toStream(xxePayload), 100, 100, options));

      String billionLaughs =
          "<!DOCTYPE lolz [\n"
              + "  <!ENTITY lol 'lol'>\n"
              + "  <!ENTITY lol2 '&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;'>\n"
              + "]>\n"
              + "<svg xmlns='http://www.w3.org/2000/svg' width='10' height='10'>"
              + "<text>&lol2;</text></svg>";
      assertThrows(
          IOException.class, () -> decoder.decode(toStream(billionLaughs), 100, 100, options));

      String gzippedXxe = "<!DOCTYPE svg [<!ENTITY e 'v'>]><svg>&e;</svg>";
      assertThrows(
          IOException.class,
          () ->
              decoder.decode(
                  new ByteArrayInputStream(gzip(gzippedXxe.getBytes(StandardCharsets.UTF_8))),
                  100,
                  100,
                  options));
    } finally {
      secretFile.delete();
    }
  }

  @Test
  public void decode_nonSvgXml_throwsIOExceptionInsteadOfIllegalArgumentException() {
    assertThrows(
        IOException.class,
        () -> decoder.decode(toStream("<html><body>Not SVG</body></html>"), 100, 100, options));
    assertThrows(
        IOException.class,
        () -> decoder.decode(toStream("<?xml version='1.0'?><xml><item/></xml>"), 100, 100, options));
    assertThrows(
        IOException.class,
        () ->
            decoder.decode(
                toStream("<svg xmlns='http://www.w3.org/2000/svg'><text>&xxe;</text></svg>"),
                100,
                100,
                options));
  }

  @Test
  public void decode_doesNotCloseCallerStreamOrBreakInputStreamRewinder() throws IOException {
    byte[] validBytes =
        "<svg xmlns='http://www.w3.org/2000/svg' width='40' height='20'><rect width='40' height='20' fill='#ff0000'/></svg>"
            .getBytes(StandardCharsets.UTF_8);

    CloseTrackingStream markableValid =
        new CloseTrackingStream(new ByteArrayInputStream(validBytes), true);
    assertThat(decoder.decode(markableValid, 40, 20, options)).isNotNull();
    assertThat(markableValid.closed).isFalse();

    CloseTrackingStream nonMarkableValid =
        new CloseTrackingStream(new ByteArrayInputStream(validBytes), false);
    assertThat(decoder.decode(nonMarkableValid, 40, 20, options)).isNotNull();
    assertThat(nonMarkableValid.closed).isFalse();

    byte[] gzipBytes = gzip(validBytes);
    CloseTrackingStream nonMarkableGzip =
        new CloseTrackingStream(new ByteArrayInputStream(gzipBytes), false);
    assertThat(decoder.decode(nonMarkableGzip, 40, 20, options)).isNotNull();
    assertThat(nonMarkableGzip.closed).isFalse();

    LruArrayPool arrayPool = new LruArrayPool(64 * 1024);
    byte[] htmlBytes = "<html><body>fallback</body></html>".getBytes(StandardCharsets.UTF_8);
    InputStreamRewinder rewinder =
        new InputStreamRewinder(new ByteArrayInputStream(htmlBytes), arrayPool);
    try {
      InputStream stream = rewinder.rewindAndGet();
      assertThat(decoder.handles(stream, options)).isFalse();
      assertThat(readRemaining(rewinder.rewindAndGet())).isEqualTo(htmlBytes);
      assertThrows(IOException.class, () -> decoder.decode(rewinder.rewindAndGet(), 10, 10, options));
      assertThat(readRemaining(rewinder.rewindAndGet())).isEqualTo(htmlBytes);
    } finally {
      rewinder.cleanup();
    }
  }

  @Test
  public void decode_hugeDimensionsAndExtremeAspectRatio_cappedSafelyInDecoderAndTranscoder()
      throws Exception {
    String hugeSquareSvg =
        "<svg xmlns='http://www.w3.org/2000/svg' width='100000' height='100000'>"
            + "<rect width='100000' height='100000' fill='#ff0000'/>"
            + "</svg>";
    SVG hugeSquare = decoder.decode(toStream(hugeSquareSvg), SIZE_ORIGINAL, SIZE_ORIGINAL, options).get();
    assertThat(hugeSquare.getDocumentWidth()).isAtMost((float) SvgDecoder.MAX_DIMENSION);
    assertThat(hugeSquare.getDocumentHeight()).isAtMost((float) SvgDecoder.MAX_DIMENSION);
    assertThat((long) hugeSquare.getDocumentWidth() * (long) hugeSquare.getDocumentHeight())
        .isAtMost(SvgDecoder.MAX_PIXELS);

    String hugeRectSvg =
        "<svg xmlns='http://www.w3.org/2000/svg' width='10000' height='5000'>"
            + "<rect width='10000' height='5000' fill='#00ff00'/>"
            + "</svg>";
    SVG hugeRect = decoder.decode(toStream(hugeRectSvg), SIZE_ORIGINAL, SIZE_ORIGINAL, options).get();
    assertThat(hugeRect.getDocumentWidth()).isEqualTo(4096f);
    assertThat(hugeRect.getDocumentHeight()).isEqualTo(2048f);

    String extremeRatioSvg =
        "<svg xmlns='http://www.w3.org/2000/svg' width='1' height='100000'>"
            + "<rect width='1' height='100000' fill='#0000ff'/>"
            + "</svg>";
    SVG extremeRatio = decoder.decode(toStream(extremeRatioSvg), 500, SIZE_ORIGINAL, options).get();
    assertThat(extremeRatio.getDocumentWidth()).isEqualTo(1f);
    assertThat(extremeRatio.getDocumentHeight()).isEqualTo((float) SvgDecoder.MAX_DIMENSION);

    SVG directUncappedSvg =
        SVG.getFromString("<svg xmlns='http://www.w3.org/2000/svg' width='50000' height='50000'/>");
    PictureDrawable transcoded =
        transcoder.transcode(new SimpleResource<>(directUncappedSvg), options).get();
    assertThat(transcoded.getIntrinsicWidth()).isAtMost(SvgDecoder.MAX_DIMENSION);
    assertThat(transcoded.getIntrinsicHeight()).isAtMost(SvgDecoder.MAX_DIMENSION);
    assertThat((long) transcoded.getIntrinsicWidth() * transcoded.getIntrinsicHeight())
        .isAtMost(SvgDecoder.MAX_PIXELS);
  }

  @Test
  public void decode_singleAxisPercentageWithoutViewBox_resolvesConcreteCappedDimensions()
      throws IOException {
    String heightPercentSvg =
        "<svg xmlns='http://www.w3.org/2000/svg' width='200' height='50%'>"
            + "<rect width='200' height='50%' fill='#ff0000'/>"
            + "</svg>";

    Resource<SVG> widthOnlyRes = decoder.decode(toStream(heightPercentSvg), 400, SIZE_ORIGINAL, options);
    assertThat(widthOnlyRes.get().getDocumentWidth()).isEqualTo(400f);
    assertThat(widthOnlyRes.get().getDocumentHeight()).isEqualTo(400f);
    PictureDrawable widthOnlyDrawable = transcoder.transcode(widthOnlyRes, options).get();
    assertThat(widthOnlyDrawable.getIntrinsicWidth()).isEqualTo(400);
    assertThat(widthOnlyDrawable.getIntrinsicHeight()).isEqualTo(400);
    assertThat(hasNonEmptyPixels(widthOnlyDrawable)).isTrue();

    Resource<SVG> heightOnlyRes = decoder.decode(toStream(heightPercentSvg), SIZE_ORIGINAL, 300, options);
    assertThat(heightOnlyRes.get().getDocumentWidth()).isEqualTo(200f);
    assertThat(heightOnlyRes.get().getDocumentHeight()).isEqualTo(300f);

    Resource<SVG> sizeOriginalRes =
        decoder.decode(toStream(heightPercentSvg), SIZE_ORIGINAL, SIZE_ORIGINAL, options);
    assertThat(sizeOriginalRes.get().getDocumentWidth())
        .isEqualTo((float) SvgDecoder.DEFAULT_FALLBACK_DIMENSION);
    assertThat(sizeOriginalRes.get().getDocumentHeight())
        .isEqualTo((float) SvgDecoder.DEFAULT_FALLBACK_DIMENSION);

    String widthPercentSvg =
        "<svg xmlns='http://www.w3.org/2000/svg' width='50%' height='200'>"
            + "<rect width='50%' height='200' fill='#00ff00'/>"
            + "</svg>";
    SVG widthPercent = decoder.decode(toStream(widthPercentSvg), 400, SIZE_ORIGINAL, options).get();
    assertThat(widthPercent.getDocumentWidth()).isEqualTo(400f);
    assertThat(widthPercent.getDocumentHeight()).isEqualTo(200f);

    String withViewBoxSvg =
        "<svg xmlns='http://www.w3.org/2000/svg' width='200' height='50%' viewBox='0 0 200 100'>"
            + "<rect width='200' height='100' fill='#0000ff'/>"
            + "</svg>";
    SVG withViewBox = decoder.decode(toStream(withViewBoxSvg), 400, SIZE_ORIGINAL, options).get();
    assertThat(withViewBox.getDocumentWidth()).isEqualTo(400f);
    assertThat(withViewBox.getDocumentHeight()).isEqualTo(200f);
  }

  private static byte[] gzip(byte[] data) throws IOException {
    ByteArrayOutputStream baos = new ByteArrayOutputStream();
    try (GZIPOutputStream gzip = new GZIPOutputStream(baos)) {
      gzip.write(data);
    }
    return baos.toByteArray();
  }

  private static byte[] readRemaining(InputStream stream) throws IOException {
    ByteArrayOutputStream output = new ByteArrayOutputStream();
    byte[] buffer = new byte[4096];
    int read;
    while ((read = stream.read(buffer)) != -1) {
      output.write(buffer, 0, read);
    }
    return output.toByteArray();
  }

  private static final class CloseTrackingStream extends FilterInputStream {
    private final boolean allowMark;
    boolean closed;

    CloseTrackingStream(InputStream in, boolean allowMark) {
      super(in);
      this.allowMark = allowMark;
    }

    @Override
    public boolean markSupported() {
      return allowMark && super.markSupported();
    }

    @Override
    public void close() throws IOException {
      closed = true;
      super.close();
    }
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
