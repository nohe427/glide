package com.bumptech.glide.gifencoder;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.spy;

import android.graphics.Bitmap;
import android.graphics.Color;
import com.bumptech.glide.gifdecoder.GifDecoder;
import com.bumptech.glide.gifdecoder.GifHeader;
import com.bumptech.glide.gifdecoder.GifHeaderParser;
import com.bumptech.glide.gifdecoder.StandardGifDecoder;
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPoolAdapter;
import com.bumptech.glide.load.resource.gif.GifBitmapProvider;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** Tests for {@link AnimatedGifEncoder}. */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = Config.OLDEST_SDK)
public class AnimatedGifEncoderTest {

  @Rule public final TemporaryFolder tempFolder = new TemporaryFolder();

  @Test
  public void setSize_smallerThanBitmap_cropsWithoutThrowingOrBlanking() {
    Bitmap source = createQuadrantBitmap(12, 10, Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW);

    ByteArrayOutputStream out = new ByteArrayOutputStream();
    AnimatedGifEncoder encoder = new AnimatedGifEncoder();
    encoder.setSize(6, 5);
    assertTrue(encoder.start(out));
    assertTrue(encoder.addFrame(source));
    assertTrue(encoder.finish());

    DecodedGif decoded = decodeGif(out.toByteArray());
    assertThat(decoded.width).isEqualTo(6);
    assertThat(decoded.height).isEqualTo(5);
    assertThat(decoded.frames).hasSize(1);
    Bitmap frame = decoded.frames.get(0);
    // Top-left quadrant of source (0..5, 0..4) is Color.RED.
    assertThat(frame.getPixel(0, 0)).isEqualTo(Color.RED);
    assertThat(frame.getPixel(5, 4)).isEqualTo(Color.RED);
  }

  @Test
  public void setSize_largerThanBitmap_padsWithTransparentPixelsWithoutThrowing() {
    Bitmap source = createSolidBitmap(4, 4, Color.BLUE);

    ByteArrayOutputStream out = new ByteArrayOutputStream();
    AnimatedGifEncoder encoder = new AnimatedGifEncoder();
    encoder.setSize(10, 10);
    assertTrue(encoder.start(out));
    assertTrue(encoder.addFrame(source));
    assertTrue(encoder.finish());

    DecodedGif decoded = decodeGif(out.toByteArray());
    assertThat(decoded.width).isEqualTo(10);
    assertThat(decoded.height).isEqualTo(10);
    assertThat(decoded.frames).hasSize(1);
    Bitmap frame = decoded.frames.get(0);
    assertThat(frame.getPixel(0, 0)).isEqualTo(Color.BLUE);
    assertThat(frame.getPixel(3, 3)).isEqualTo(Color.BLUE);
    assertThat(Color.alpha(frame.getPixel(9, 9))).isEqualTo(0);
  }

  @Test
  public void setSize_widerAndShorterOrNarrowerAndTaller_encodesExactRegion() {
    Bitmap wideShort = createSolidBitmap(12, 4, Color.GREEN);
    Bitmap narrowTall = createSolidBitmap(4, 12, Color.MAGENTA);

    ByteArrayOutputStream out = new ByteArrayOutputStream();
    AnimatedGifEncoder encoder = new AnimatedGifEncoder();
    encoder.setSize(8, 8);
    assertTrue(encoder.start(out));
    assertTrue(encoder.addFrame(wideShort));
    encoder.setDelay(60);
    assertTrue(encoder.addFrame(narrowTall));
    encoder.setDelay(90);
    assertTrue(encoder.finish());

    DecodedGif decoded = decodeGif(out.toByteArray());
    assertThat(decoded.width).isEqualTo(8);
    assertThat(decoded.height).isEqualTo(8);
    assertThat(decoded.frames).hasSize(2);
    assertThat(decoded.frames.get(0).getPixel(7, 3)).isEqualTo(Color.GREEN);
    assertThat(Color.alpha(decoded.frames.get(0).getPixel(7, 7))).isEqualTo(0);
    assertThat(decoded.frames.get(1).getPixel(3, 7)).isEqualTo(Color.MAGENTA);
    assertThat(Color.alpha(decoded.frames.get(1).getPixel(7, 7))).isEqualTo(0);
  }

  @Test
  public void setSize_matchingDimensionsAndRgb565_encodesAccurately() {
    Bitmap rgb565 = Bitmap.createBitmap(8, 8, Bitmap.Config.RGB_565);
    rgb565.eraseColor(Color.RED);

    ByteArrayOutputStream out = new ByteArrayOutputStream();
    AnimatedGifEncoder encoder = new AnimatedGifEncoder();
    encoder.setSize(8, 8);
    assertTrue(encoder.start(out));
    assertTrue(encoder.addFrame(rgb565));
    assertTrue(encoder.finish());

    DecodedGif decoded = decodeGif(out.toByteArray());
    assertThat(decoded.width).isEqualTo(8);
    assertThat(decoded.height).isEqualTo(8);
    assertThat(decoded.frames.get(0).getPixel(4, 4)).isEqualTo(Color.RED);
  }

  @Test
  public void addFrame_postAddFrameSetDelay_appliesToLastAddedFrame() {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    AnimatedGifEncoder encoder = new AnimatedGifEncoder();
    assertTrue(encoder.start(out));
    assertTrue(encoder.addFrame(createSolidBitmap(6, 6, Color.RED)));
    encoder.setDelay(40);
    assertTrue(encoder.addFrame(createSolidBitmap(6, 6, Color.GREEN)));
    encoder.setDelay(120);
    assertTrue(encoder.addFrame(createSolidBitmap(6, 6, Color.BLUE)));
    encoder.setDelay(310);
    assertTrue(encoder.finish());

    DecodedGif decoded = decodeGif(out.toByteArray());
    assertThat(decoded.delays).containsExactly(40, 120, 310).inOrder();
    assertThat(decoded.frames.get(0).getPixel(0, 0)).isEqualTo(Color.RED);
    assertThat(decoded.frames.get(1).getPixel(0, 0)).isEqualTo(Color.GREEN);
    assertThat(decoded.frames.get(2).getPixel(0, 0)).isEqualTo(Color.BLUE);
  }

  @Test
  public void addFrame_preAddFrameSetDelay_remainsSupported() {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    AnimatedGifEncoder encoder = new AnimatedGifEncoder();
    assertTrue(encoder.start(out));
    encoder.setDelay(200);
    assertTrue(encoder.addFrame(createSolidBitmap(6, 6, Color.RED)));
    assertTrue(encoder.addFrame(createSolidBitmap(6, 6, Color.BLUE)));
    assertTrue(encoder.finish());

    DecodedGif decoded = decodeGif(out.toByteArray());
    assertThat(decoded.delays).containsExactly(200, 200).inOrder();
  }

  @Test
  public void addFrame_postAddFrameSetDisposeAndSetTransparent_applyToLastAddedFrame() {
    Bitmap frame0 = createSolidBitmap(8, 8, Color.RED);
    for (int y = 0; y < 4; y++) {
      for (int x = 0; x < 8; x++) {
        frame0.setPixel(x, y, Color.BLUE);
      }
    }
    Bitmap frame1 = createSolidBitmap(8, 8, Color.GREEN);

    ByteArrayOutputStream out = new ByteArrayOutputStream();
    AnimatedGifEncoder encoder = new AnimatedGifEncoder();
    assertTrue(encoder.start(out));
    assertTrue(encoder.addFrame(frame0));
    encoder.setDelay(100);
    encoder.setDispose(2);
    encoder.setTransparent(Color.RED);
    assertTrue(encoder.addFrame(frame1));
    encoder.setDelay(150);
    encoder.setDispose(1);
    encoder.setTransparent(Color.GREEN);
    assertTrue(encoder.finish());

    byte[] gifBytes = out.toByteArray();
    List<GceFields> gces = parseGceBlocks(gifBytes);
    assertThat(gces).hasSize(2);
    assertThat(gces.get(0).dispose).isEqualTo(2);
    assertThat(gces.get(0).transparentFlag).isTrue();
    assertThat(gces.get(0).delayCs).isEqualTo(10);
    assertThat(gces.get(1).dispose).isEqualTo(1);
    assertThat(gces.get(1).transparentFlag).isTrue();
    assertThat(gces.get(1).delayCs).isEqualTo(15);

    DecodedGif decoded = decodeGif(gifBytes);
    // Frame 0 had RED marked transparent after addFrame(frame0), BLUE remains opaque.
    assertThat(decoded.frames.get(0).getPixel(0, 0)).isEqualTo(Color.BLUE);
    assertThat(Color.alpha(decoded.frames.get(0).getPixel(0, 7))).isEqualTo(0);
    // Frame 1 was all GREEN, and GREEN was marked transparent after addFrame(frame1).
    assertThat(Color.alpha(decoded.frames.get(1).getPixel(0, 0))).isEqualTo(0);
  }

  @Test
  public void addFrame_callerRecyclesBitmapImmediately_stillFlushesValidFrame() {
    Bitmap frame0 = createSolidBitmap(8, 8, Color.CYAN);
    Bitmap frame1 = createSolidBitmap(8, 8, Color.YELLOW);

    ByteArrayOutputStream out = new ByteArrayOutputStream();
    AnimatedGifEncoder encoder = new AnimatedGifEncoder();
    assertTrue(encoder.start(out));
    assertTrue(encoder.addFrame(frame0));
    frame0.recycle();
    encoder.setDelay(70);
    assertTrue(encoder.addFrame(frame1));
    frame1.recycle();
    encoder.setDelay(130);
    assertTrue(encoder.finish());

    DecodedGif decoded = decodeGif(out.toByteArray());
    assertThat(decoded.delays).containsExactly(70, 130).inOrder();
    assertThat(decoded.frames.get(0).getPixel(0, 0)).isEqualTo(Color.CYAN);
    assertThat(decoded.frames.get(1).getPixel(0, 0)).isEqualTo(Color.YELLOW);
  }

  @Test
  public void addFrame_varyingDimensionsWithoutSetSize_preservesEachFrameDimensions() {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    AnimatedGifEncoder encoder = new AnimatedGifEncoder();
    assertTrue(encoder.start(out));
    assertTrue(encoder.addFrame(createSolidBitmap(12, 10, Color.RED)));
    encoder.setDelay(50);
    assertTrue(encoder.addFrame(createSolidBitmap(6, 4, Color.BLUE)));
    encoder.setDelay(80);
    assertTrue(encoder.finish());

    DecodedGif decoded = decodeGif(out.toByteArray());
    assertThat(decoded.width).isEqualTo(12);
    assertThat(decoded.height).isEqualTo(10);
    assertThat(decoded.delays).containsExactly(50, 80).inOrder();
    assertThat(decoded.frames.get(0).getPixel(11, 9)).isEqualTo(Color.RED);
    assertThat(decoded.frames.get(1).getPixel(5, 3)).isEqualTo(Color.BLUE);
  }

  @Test
  public void finish_resetsConfigurationStateForSubsequentReuse() {
    AnimatedGifEncoder encoder = new AnimatedGifEncoder();

    ByteArrayOutputStream firstOut = new ByteArrayOutputStream();
    encoder.setSize(16, 16);
    encoder.setRepeat(5);
    encoder.setDelay(500);
    encoder.setDispose(2);
    encoder.setTransparent(Color.RED);
    encoder.setQuality(1);
    assertTrue(encoder.start(firstOut));
    assertTrue(encoder.addFrame(createSolidBitmap(4, 4, Color.RED)));
    assertTrue(encoder.finish());

    DecodedGif firstGif = decodeGif(firstOut.toByteArray());
    assertThat(firstGif.width).isEqualTo(16);
    assertThat(firstGif.height).isEqualTo(16);
    assertThat(firstGif.loopCount).isEqualTo(5);
    assertThat(firstGif.delays).containsExactly(500);

    // Reuse the same encoder instance without calling any setters.
    ByteArrayOutputStream secondOut = new ByteArrayOutputStream();
    assertTrue(encoder.start(secondOut));
    assertTrue(encoder.addFrame(createSolidBitmap(8, 12, Color.GREEN)));
    assertTrue(encoder.finish());

    byte[] secondBytes = secondOut.toByteArray();
    DecodedGif secondGif = decodeGif(secondBytes);
    assertThat(secondGif.width).isEqualTo(8);
    assertThat(secondGif.height).isEqualTo(12);
    assertThat(secondGif.loopCount).isEqualTo(GifHeader.NETSCAPE_LOOP_COUNT_DOES_NOT_EXIST);
    // GifHeaderParser replaces raw delay < 2 cs (0 cs) with DEFAULT_FRAME_DELAY (100 ms); verify
    // the raw GCE delay field was reset to 0 instead of retaining 500 ms (50 cs).
    assertThat(secondGif.delays).containsExactly(100);

    List<GceFields> secondGces = parseGceBlocks(secondBytes);
    assertThat(secondGces).hasSize(1);
    assertThat(secondGces.get(0).delayCs).isEqualTo(0);
    assertThat(secondGces.get(0).dispose).isEqualTo(0);
    assertThat(secondGces.get(0).transparentFlag).isFalse();
    assertThat(secondGif.frames.get(0).getPixel(0, 0)).isEqualTo(Color.GREEN);
  }

  @Test
  public void startString_whenHeaderWriteFails_closesFileOutputStream() throws IOException {
    File target = tempFolder.newFile("start_fail.gif");
    AnimatedGifEncoder encoder = spy(new AnimatedGifEncoder());
    doReturn(false).when(encoder).start(any(OutputStream.class));

    assertFalse(encoder.start(target.getAbsolutePath()));
    assertFalse(encoder.finish());
    assertNoOpenFileDescriptorsFor(target);
  }

  @Test
  public void finish_afterStartStringWhenTrailerWriteThrows_closesFileOutputStreamAndResetsState()
      throws IOException {
    File target = tempFolder.newFile("finish_trailer_fail.gif");
    final boolean[] failFirstStream = {true};
    AnimatedGifEncoder encoder =
        new AnimatedGifEncoder() {
          @Override
          public boolean start(OutputStream os) {
            if (!failFirstStream[0]) {
              return super.start(os);
            }
            failFirstStream[0] = false;
            return super.start(
                new FilterOutputStream(os) {
                  @Override
                  public void write(byte[] b, int off, int len) throws IOException {
                    out.write(b, off, len);
                  }

                  @Override
                  public void write(int b) throws IOException {
                    if (b == 0x3b) {
                      throw new IOException("trailer write failed");
                    }
                    out.write(b);
                  }
                });
          }
        };

    encoder.setSize(10, 10);
    encoder.setRepeat(2);
    assertTrue(encoder.start(target.getAbsolutePath()));
    assertTrue(encoder.addFrame(createSolidBitmap(10, 10, Color.RED)));
    assertFalse(encoder.finish());
    assertNoOpenFileDescriptorsFor(target);

    // State must be reset for subsequent reuse even after finish() I/O failure.
    ByteArrayOutputStream subsequent = new ByteArrayOutputStream();
    assertTrue(encoder.start(subsequent));
    assertTrue(encoder.addFrame(createSolidBitmap(6, 8, Color.GREEN)));
    assertTrue(encoder.finish());
    DecodedGif decoded = decodeGif(subsequent.toByteArray());
    assertThat(decoded.loopCount).isEqualTo(GifHeader.NETSCAPE_LOOP_COUNT_DOES_NOT_EXIST);
    assertThat(decoded.width).isEqualTo(6);
    assertThat(decoded.height).isEqualTo(8);
  }

  @Test
  public void finish_afterStartStringWhenOuterCloseThrows_closesUnderlyingFileOutputStream()
      throws IOException {
    File target = tempFolder.newFile("finish_close_fail.gif");
    AnimatedGifEncoder encoder =
        new AnimatedGifEncoder() {
          @Override
          public boolean start(OutputStream os) {
            return super.start(
                new FilterOutputStream(os) {
                  @Override
                  public void write(byte[] b, int off, int len) throws IOException {
                    out.write(b, off, len);
                  }

                  @Override
                  public void close() throws IOException {
                    throw new IOException("close failed before closing underlying stream");
                  }
                });
          }
        };

    assertTrue(encoder.start(target.getAbsolutePath()));
    assertTrue(encoder.addFrame(createSolidBitmap(6, 6, Color.BLUE)));
    assertFalse(encoder.finish());
    assertNoOpenFileDescriptorsFor(target);
  }

  @Test
  public void finish_afterStartOutputStreamWhenFlushThrows_doesNotCloseCallerStreamAndResetsState()
      throws IOException {
    final boolean[] closed = new boolean[1];
    OutputStream failingOnFlush =
        new OutputStream() {
          @Override
          public void write(int b) {
            // No-op.
          }

          @Override
          public void write(byte[] b, int off, int len) {
            // No-op.
          }

          @Override
          public void flush() throws IOException {
            throw new IOException("flush failed");
          }

          @Override
          public void close() {
            closed[0] = true;
          }
        };

    AnimatedGifEncoder encoder = new AnimatedGifEncoder();
    encoder.setRepeat(3);
    encoder.setSize(12, 12);
    assertTrue(encoder.start(failingOnFlush));
    assertTrue(encoder.addFrame(createSolidBitmap(12, 12, Color.BLUE)));
    assertFalse(encoder.finish());
    assertFalse(closed[0]);

    ByteArrayOutputStream subsequent = new ByteArrayOutputStream();
    assertTrue(encoder.start(subsequent));
    assertTrue(encoder.addFrame(createSolidBitmap(6, 6, Color.GREEN)));
    assertTrue(encoder.finish());
    DecodedGif decoded = decodeGif(subsequent.toByteArray());
    assertThat(decoded.loopCount).isEqualTo(GifHeader.NETSCAPE_LOOP_COUNT_DOES_NOT_EXIST);
    assertThat(decoded.width).isEqualTo(6);
    assertThat(decoded.height).isEqualTo(6);
  }

  @Test
  public void addFrame_halfTransparentAndHalfBlack_preservesOpaqueBlackAndTransparency() {
    // Include both contiguous halves and alternating black/transparent pixels to cover the
    // rgb == prevRgb fast path in analyzePixels().
    Bitmap frame0 = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888);
    for (int y = 0; y < 16; y++) {
      for (int x = 0; x < 16; x++) {
        if (y < 8) {
          frame0.setPixel(x, y, Color.TRANSPARENT);
        } else if (y < 12) {
          frame0.setPixel(x, y, Color.BLACK);
        } else {
          frame0.setPixel(x, y, (x % 2 == 0) ? Color.TRANSPARENT : Color.BLACK);
        }
      }
    }

    ByteArrayOutputStream out = new ByteArrayOutputStream();
    AnimatedGifEncoder encoder = new AnimatedGifEncoder();
    assertTrue(encoder.start(out));
    assertTrue(encoder.addFrame(frame0));
    assertTrue(encoder.finish());

    byte[] gifBytes = out.toByteArray();
    List<GceFields> gces = parseGceBlocks(gifBytes);
    assertThat(gces).hasSize(1);
    assertThat(gces.get(0).transparentFlag).isTrue();

    DecodedGif decoded = decodeGif(gifBytes);
    assertThat(decoded.frames).hasSize(1);
    Bitmap decodedFrame = decoded.frames.get(0);
    for (int y = 0; y < 16; y++) {
      for (int x = 0; x < 16; x++) {
        int expected = frame0.getPixel(x, y);
        int actual = decodedFrame.getPixel(x, y);
        if (expected == Color.TRANSPARENT) {
          assertThat(Color.alpha(actual)).isEqualTo(0);
        } else {
          assertThat(actual).isEqualTo(Color.BLACK);
        }
      }
    }
  }

  @Test
  public void addFrame_256PlusDistinctColorsWithBlackAndTransparent_preservesOpaqueBlack() {
    // 96x96 = 9216 pixels with 256+ distinct opaque RGB colors (rows 0..71), Color.BLACK
    // (rows 72..83), and Color.TRANSPARENT (rows 84..95, 12.5% > 4%). At quality 1, NeuQuant
    // populates all 256 opaque palette slots, exercising the closest-pair merge path.
    int size = 96;
    Bitmap frame = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
    Random rng = new Random(18L);
    for (int y = 0; y < size; y++) {
      for (int x = 0; x < size; x++) {
        if (y >= size * 7 / 8) {
          frame.setPixel(x, y, Color.TRANSPARENT);
        } else if (y >= size * 6 / 8) {
          frame.setPixel(x, y, Color.BLACK);
        } else {
          frame.setPixel(x, y, Color.rgb(rng.nextInt(256), rng.nextInt(256), rng.nextInt(256)));
        }
      }
    }

    ByteArrayOutputStream out = new ByteArrayOutputStream();
    AnimatedGifEncoder encoder = new AnimatedGifEncoder();
    encoder.setQuality(1);
    assertTrue(encoder.start(out));
    assertTrue(encoder.addFrame(frame));
    assertTrue(encoder.finish());

    DecodedGif decoded = decodeGif(out.toByteArray());
    assertThat(decoded.frames).hasSize(1);
    Bitmap decodedFrame = decoded.frames.get(0);

    for (int y = 0; y < size * 6 / 8; y++) {
      for (int x = 0; x < size; x++) {
        assertThat(Color.alpha(decodedFrame.getPixel(x, y))).isEqualTo(255);
      }
    }
    for (int y = size * 6 / 8; y < size * 7 / 8; y++) {
      for (int x = 0; x < size; x++) {
        assertThat(decodedFrame.getPixel(x, y)).isEqualTo(Color.BLACK);
      }
    }
    for (int y = size * 7 / 8; y < size; y++) {
      for (int x = 0; x < size; x++) {
        assertThat(Color.alpha(decodedFrame.getPixel(x, y))).isEqualTo(0);
      }
    }
  }

  @Test
  public void setTransparent_explicitColorPreAndPostAddFrame_preservesFindClosestBehavior() {
    Bitmap frame = Bitmap.createBitmap(12, 12, Bitmap.Config.ARGB_8888);
    for (int y = 0; y < 12; y++) {
      for (int x = 0; x < 12; x++) {
        if (y < 4) {
          frame.setPixel(x, y, Color.TRANSPARENT);
        } else if (y < 8) {
          frame.setPixel(x, y, Color.BLACK);
        } else {
          frame.setPixel(x, y, Color.RED);
        }
      }
    }

    // Pre-addFrame setTransparent(Color.BLACK): Color.BLACK becomes transparent, Color.RED stays
    // opaque.
    ByteArrayOutputStream preBlackKeyOut = new ByteArrayOutputStream();
    AnimatedGifEncoder encoder = new AnimatedGifEncoder();
    encoder.setTransparent(Color.BLACK);
    assertTrue(encoder.start(preBlackKeyOut));
    assertTrue(encoder.addFrame(frame));
    assertTrue(encoder.finish());

    DecodedGif preBlackKeyGif = decodeGif(preBlackKeyOut.toByteArray());
    assertThat(Color.alpha(preBlackKeyGif.frames.get(0).getPixel(0, 5))).isEqualTo(0);
    assertThat(Color.alpha(preBlackKeyGif.frames.get(0).getPixel(0, 10))).isEqualTo(255);
    assertThat(Color.red(preBlackKeyGif.frames.get(0).getPixel(0, 10))).isGreaterThan(180);

    // Post-addFrame setTransparent(Color.BLACK): Color.BLACK becomes transparent, Color.RED stays
    // opaque.
    ByteArrayOutputStream blackKeyOut = new ByteArrayOutputStream();
    assertTrue(encoder.start(blackKeyOut));
    assertTrue(encoder.addFrame(frame));
    encoder.setTransparent(Color.BLACK);
    assertTrue(encoder.finish());

    DecodedGif blackKeyGif = decodeGif(blackKeyOut.toByteArray());
    assertThat(Color.alpha(blackKeyGif.frames.get(0).getPixel(0, 5))).isEqualTo(0);
    int redPixelAfterBlackKey = blackKeyGif.frames.get(0).getPixel(0, 10);
    assertThat(Color.alpha(redPixelAfterBlackKey)).isEqualTo(255);
    assertThat(Color.red(redPixelAfterBlackKey)).isGreaterThan(180);
    assertThat(Color.green(redPixelAfterBlackKey)).isEqualTo(0);
    assertThat(Color.blue(redPixelAfterBlackKey)).isEqualTo(0);

    // Post-addFrame setTransparent(Color.RED): Color.RED becomes transparent, Color.BLACK stays
    // opaque Color.BLACK.
    ByteArrayOutputStream redKeyOut = new ByteArrayOutputStream();
    assertTrue(encoder.start(redKeyOut));
    assertTrue(encoder.addFrame(frame));
    encoder.setTransparent(Color.RED);
    assertTrue(encoder.finish());

    DecodedGif redKeyGif = decodeGif(redKeyOut.toByteArray());
    assertThat(redKeyGif.frames.get(0).getPixel(0, 5)).isEqualTo(Color.BLACK);
    assertThat(Color.alpha(redKeyGif.frames.get(0).getPixel(0, 10))).isEqualTo(0);

    // Post-addFrame setTransparent(Color.TRANSPARENT): Color.TRANSPARENT is transparent and
    // Color.BLACK remains opaque.
    ByteArrayOutputStream transKeyOut = new ByteArrayOutputStream();
    assertTrue(encoder.start(transKeyOut));
    assertTrue(encoder.addFrame(frame));
    encoder.setTransparent(Color.TRANSPARENT);
    assertTrue(encoder.finish());

    DecodedGif transKeyGif = decodeGif(transKeyOut.toByteArray());
    assertThat(Color.alpha(transKeyGif.frames.get(0).getPixel(0, 1))).isEqualTo(0);
    assertThat(transKeyGif.frames.get(0).getPixel(0, 5)).isEqualTo(Color.BLACK);
    int redPixelAfterTransKey = transKeyGif.frames.get(0).getPixel(0, 10);
    assertThat(Color.alpha(redPixelAfterTransKey)).isEqualTo(255);
    assertThat(Color.red(redPixelAfterTransKey)).isGreaterThan(180);
  }

  @Test
  public void addFrame_alphaZeroNonZeroRgb_treatedAsTransparentWithoutAliasingOpaqueColor() {
    Bitmap frame = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888);
    int transparentRed = 0x00FF0000;
    for (int y = 0; y < 10; y++) {
      for (int x = 0; x < 10; x++) {
        if (y < 5) {
          frame.setPixel(x, y, transparentRed);
        } else {
          frame.setPixel(x, y, Color.RED);
        }
      }
    }

    ByteArrayOutputStream out = new ByteArrayOutputStream();
    AnimatedGifEncoder encoder = new AnimatedGifEncoder();
    assertTrue(encoder.start(out));
    assertTrue(encoder.addFrame(frame));
    assertTrue(encoder.finish());

    DecodedGif decoded = decodeGif(out.toByteArray());
    assertThat(Color.alpha(decoded.frames.get(0).getPixel(0, 0))).isEqualTo(0);
    int opaquePixel = decoded.frames.get(0).getPixel(0, 9);
    assertThat(Color.alpha(opaquePixel)).isEqualTo(255);
    assertThat(Color.red(opaquePixel)).isGreaterThan(240);
    assertThat(Color.green(opaquePixel)).isEqualTo(0);
    assertThat(Color.blue(opaquePixel)).isEqualTo(0);
  }

  private static void assertNoOpenFileDescriptorsFor(File target) throws IOException {
    Path fdDir = Paths.get("/proc/self/fd");
    if (!Files.isDirectory(fdDir)) {
      return;
    }
    String expectedPath = target.getCanonicalPath();
    try (DirectoryStream<Path> stream = Files.newDirectoryStream(fdDir)) {
      for (Path entry : stream) {
        try {
          Path resolved = Files.readSymbolicLink(entry);
          assertThat(resolved.toString()).isNotEqualTo(expectedPath);
        } catch (IOException e) {
          // Descriptor may belong to the DirectoryStream itself or have closed concurrently.
        }
      }
    }
  }

  private static Bitmap createSolidBitmap(int width, int height, int color) {
    Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
    bitmap.eraseColor(color);
    return bitmap;
  }

  private static Bitmap createQuadrantBitmap(
      int width, int height, int topLeft, int topRight, int bottomLeft, int bottomRight) {
    Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
    int halfW = width / 2;
    int halfH = height / 2;
    for (int y = 0; y < height; y++) {
      for (int x = 0; x < width; x++) {
        int color;
        if (y < halfH) {
          color = x < halfW ? topLeft : topRight;
        } else {
          color = x < halfW ? bottomLeft : bottomRight;
        }
        bitmap.setPixel(x, y, color);
      }
    }
    return bitmap;
  }

  private static DecodedGif decodeGif(byte[] data) {
    GifHeaderParser parser = new GifHeaderParser();
    parser.setData(data);
    GifHeader header = parser.parseHeader();
    assertThat(header.getStatus()).isEqualTo(GifDecoder.STATUS_OK);

    StandardGifDecoder decoder =
        new StandardGifDecoder(new GifBitmapProvider(new BitmapPoolAdapter()));
    try {
      decoder.setData(header, data);
      List<Bitmap> frames = new ArrayList<>();
      List<Integer> delays = new ArrayList<>();
      for (int i = 0; i < decoder.getFrameCount(); i++) {
        decoder.advance();
        Bitmap frame = decoder.getNextFrame();
        assertThat(frame).isNotNull();
        frames.add(frame.copy(Bitmap.Config.ARGB_8888, false));
        delays.add(decoder.getDelay(i));
      }
      return new DecodedGif(
          header.getWidth(), header.getHeight(), decoder.getNetscapeLoopCount(), frames, delays);
    } finally {
      decoder.clear();
    }
  }

  private static List<GceFields> parseGceBlocks(byte[] data) {
    List<GceFields> gces = new ArrayList<>();
    for (int i = 0; i + 7 < data.length; i++) {
      if ((data[i] & 0xff) == 0x21 && (data[i + 1] & 0xff) == 0xf9 && (data[i + 2] & 0xff) == 4) {
        int packed = data[i + 3] & 0xff;
        int dispose = (packed >> 2) & 0x07;
        boolean transparentFlag = (packed & 0x01) != 0;
        int delayCs = (data[i + 4] & 0xff) | ((data[i + 5] & 0xff) << 8);
        int transIndex = data[i + 6] & 0xff;
        if ((data[i + 7] & 0xff) == 0) {
          gces.add(new GceFields(dispose, transparentFlag, delayCs, transIndex));
        }
      }
    }
    return gces;
  }

  private static final class DecodedGif {
    final int width;
    final int height;
    final int loopCount;
    final List<Bitmap> frames;
    final List<Integer> delays;

    DecodedGif(int width, int height, int loopCount, List<Bitmap> frames, List<Integer> delays) {
      this.width = width;
      this.height = height;
      this.loopCount = loopCount;
      this.frames = frames;
      this.delays = delays;
    }
  }

  private static final class GceFields {
    final int dispose;
    final boolean transparentFlag;
    final int delayCs;
    final int transIndex;

    GceFields(int dispose, boolean transparentFlag, int delayCs, int transIndex) {
      this.dispose = dispose;
      this.transparentFlag = transparentFlag;
      this.delayCs = delayCs;
      this.transIndex = transIndex;
    }
  }
}
