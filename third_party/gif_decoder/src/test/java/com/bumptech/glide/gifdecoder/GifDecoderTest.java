package com.bumptech.glide.gifdecoder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.graphics.Bitmap;
import android.graphics.Color;
import androidx.annotation.NonNull;
import com.bumptech.glide.gifdecoder.test.GifBytesTestUtil;
import com.bumptech.glide.testutil.TestUtil;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** Tests for {@link com.bumptech.glide.gifdecoder.GifDecoder}. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = Config.OLDEST_SDK)
public class GifDecoderTest {

  private MockProvider provider;

  @Before
  public void setUp() {
    provider = new MockProvider();
  }

  @Test
  public void correctPixelsDecoded() throws IOException {
    byte[] data = TestUtil.resourceToBytes(getClass(), "white_black_row.gif");
    GifHeaderParser headerParser = new GifHeaderParser();
    headerParser.setData(data);
    GifHeader header = headerParser.parseHeader();
    GifDecoder decoder = new StandardGifDecoder(provider);
    decoder.setData(header, data);
    decoder.advance();
    Bitmap bitmap = decoder.getNextFrame();
    assertNotNull(bitmap);
    assertEquals(bitmap.getPixel(2, 0), bitmap.getPixel(0, 0));
    assertEquals(bitmap.getPixel(3, 0), bitmap.getPixel(1, 0));
  }

  @Test
  public void canDecodeFramesFromTestGif() throws IOException {
    byte[] data = TestUtil.resourceToBytes(getClass(), "partial_gif_decode.gif");
    GifHeaderParser headerParser = new GifHeaderParser();
    headerParser.setData(data);
    GifHeader header = headerParser.parseHeader();
    GifDecoder decoder = new StandardGifDecoder(provider);
    decoder.setData(header, data);
    decoder.advance();
    Bitmap bitmap = decoder.getNextFrame();
    assertNotNull(bitmap);
    assertEquals(GifDecoder.STATUS_OK, decoder.getStatus());
  }

  @Test
  public void frameIndexStartsAtNegativeOne() {
    GifHeader gifheader = new GifHeader();
    gifheader.frameCount = 4;
    byte[] data = new byte[0];
    GifDecoder decoder = new StandardGifDecoder(provider);
    decoder.setData(gifheader, data);
    assertEquals(-1, decoder.getCurrentFrameIndex());
  }

  @Test
  public void totalIterationCountIsOneIfNetscapeLoopCountDoesntExist() {
    GifHeader gifheader = new GifHeader();
    gifheader.loopCount = GifHeader.NETSCAPE_LOOP_COUNT_DOES_NOT_EXIST;
    byte[] data = new byte[0];
    GifDecoder decoder = new StandardGifDecoder(provider);
    decoder.setData(gifheader, data);
    assertEquals(1, decoder.getTotalIterationCount());
  }

  @Test
  public void totalIterationCountIsForeverIfNetscapeLoopCountIsForever() {
    GifHeader gifheader = new GifHeader();
    gifheader.loopCount = GifHeader.NETSCAPE_LOOP_COUNT_FOREVER;
    byte[] data = new byte[0];
    GifDecoder decoder = new StandardGifDecoder(provider);
    decoder.setData(gifheader, data);
    assertEquals(GifDecoder.TOTAL_ITERATION_COUNT_FOREVER, decoder.getTotalIterationCount());
  }

  @Test
  public void totalIterationCountIsTwoIfNetscapeLoopCountIsOne() {
    GifHeader gifheader = new GifHeader();
    gifheader.loopCount = 1;
    byte[] data = new byte[0];
    GifDecoder decoder = new StandardGifDecoder(provider);
    decoder.setData(gifheader, data);
    assertEquals(2, decoder.getTotalIterationCount());
  }

  @Test
  public void advanceIncrementsFrameIndex() {
    GifHeader gifheader = new GifHeader();
    gifheader.frameCount = 4;
    byte[] data = new byte[0];
    GifDecoder decoder = new StandardGifDecoder(provider);
    decoder.setData(gifheader, data);
    decoder.advance();
    assertEquals(0, decoder.getCurrentFrameIndex());
  }

  @Test
  public void advanceWrapsIndexBackToZero() {
    GifHeader gifheader = new GifHeader();
    gifheader.frameCount = 2;
    byte[] data = new byte[0];
    GifDecoder decoder = new StandardGifDecoder(provider);
    decoder.setData(gifheader, data);
    decoder.advance();
    decoder.advance();
    decoder.advance();
    assertEquals(0, decoder.getCurrentFrameIndex());
  }

  @Test
  public void settingDataResetsFramePointer() {
    GifHeader gifheader = new GifHeader();
    gifheader.frameCount = 4;
    byte[] data = new byte[0];
    GifDecoder decoder = new StandardGifDecoder(provider);
    decoder.setData(gifheader, data);
    decoder.advance();
    decoder.advance();
    assertEquals(1, decoder.getCurrentFrameIndex());

    decoder.setData(gifheader, data);
    assertEquals(-1, decoder.getCurrentFrameIndex());
  }

  @Test
  public void firstFrameMustClearBeforeDrawingWhenLastFrameIsDisposalBackground()
      throws IOException {
    byte[] data = TestUtil.resourceToBytes(getClass(), "transparent_disposal_background.gif");
    GifHeaderParser headerParser = new GifHeaderParser();
    headerParser.setData(data);
    GifHeader header = headerParser.parseHeader();
    GifDecoder decoder = new StandardGifDecoder(provider);
    decoder.setData(header, data);
    decoder.advance();
    Bitmap firstFrame = decoder.getNextFrame();
    decoder.advance();
    decoder.getNextFrame();
    decoder.advance();
    Bitmap firstFrameTwice = decoder.getNextFrame();
    assertTrue(firstFrame.sameAs(firstFrameTwice));
  }

  @Test
  public void firstFrameMustClearBeforeDrawingWhenLastFrameIsDisposalNone() throws IOException {
    byte[] data = TestUtil.resourceToBytes(getClass(), "transparent_disposal_none.gif");
    GifHeaderParser headerParser = new GifHeaderParser();
    headerParser.setData(data);
    GifHeader header = headerParser.parseHeader();
    GifDecoder decoder = new StandardGifDecoder(provider);
    decoder.setData(header, data);
    decoder.advance();
    Bitmap firstFrame = decoder.getNextFrame();
    decoder.advance();
    decoder.getNextFrame();
    decoder.advance();
    Bitmap firstFrameTwice = decoder.getNextFrame();
    assertTrue(firstFrame.sameAs(firstFrameTwice));
  }

  private static final byte[] CORRUPT_GIF_BYTES =
      new byte[] {'G', 'I', 'F', '8', '9', 'a', 0x10, 0x00, 0x10, 0x00};

  @Test
  public void readCorruptBytesPreservesFormatErrorAndAdvanceIsNoOp() {
    TrackingProvider trackingProvider = new TrackingProvider();
    GifDecoder decoder = new StandardGifDecoder(trackingProvider);

    assertEquals(GifDecoder.STATUS_FORMAT_ERROR, decoder.read(CORRUPT_GIF_BYTES));
    assertEquals(GifDecoder.STATUS_FORMAT_ERROR, decoder.getStatus());
    assertEquals(0, decoder.getFrameCount());
    assertEquals(-1, decoder.getCurrentFrameIndex());
    assertEquals(0, trackingProvider.obtainByteArrayCount);
    assertEquals(0, trackingProvider.obtainIntArrayCount);

    decoder.advance();
    assertEquals(-1, decoder.getCurrentFrameIndex());
    assertNull(decoder.getNextFrame());
    assertEquals(GifDecoder.STATUS_FORMAT_ERROR, decoder.getStatus());
  }

  @Test
  public void readCorruptInputStreamPreservesFormatErrorAndAdvanceIsNoOp() {
    GifDecoder decoder = new StandardGifDecoder(provider);

    assertEquals(
        GifDecoder.STATUS_FORMAT_ERROR,
        decoder.read(new ByteArrayInputStream(CORRUPT_GIF_BYTES), CORRUPT_GIF_BYTES.length));
    assertEquals(GifDecoder.STATUS_FORMAT_ERROR, decoder.getStatus());
    assertEquals(0, decoder.getFrameCount());
    decoder.advance();
    assertEquals(-1, decoder.getCurrentFrameIndex());
    assertNull(decoder.getNextFrame());
    assertEquals(GifDecoder.STATUS_FORMAT_ERROR, decoder.getStatus());
  }

  @Test
  public void readNullOrFailingStreamSetsOpenError() {
    GifDecoder decoder = new StandardGifDecoder(provider);

    assertEquals(GifDecoder.STATUS_OPEN_ERROR, decoder.read((byte[]) null));
    assertEquals(GifDecoder.STATUS_OPEN_ERROR, decoder.getStatus());
    assertEquals(GifDecoder.STATUS_OPEN_ERROR, decoder.read((InputStream) null, 0));
    assertEquals(GifDecoder.STATUS_OPEN_ERROR, decoder.getStatus());

    InputStream failingStream =
        new InputStream() {
          @Override
          public int read() throws IOException {
            throw new IOException("boom");
          }
        };
    assertEquals(GifDecoder.STATUS_OPEN_ERROR, decoder.read(failingStream, 0));
    assertEquals(GifDecoder.STATUS_OPEN_ERROR, decoder.getStatus());
  }

  @Test
  public void readNullAfterValidFramePreservesOpenErrorAndReturnsNullFrame() throws IOException {
    byte[] validGif = TestUtil.resourceToBytes(getClass(), "white_black_row.gif");
    GifDecoder decoder = new StandardGifDecoder(provider);
    assertEquals(GifDecoder.STATUS_OK, decoder.read(validGif));
    decoder.advance();
    assertNotNull(decoder.getNextFrame());

    assertEquals(GifDecoder.STATUS_OPEN_ERROR, decoder.read((byte[]) null));
    assertNull(decoder.getNextFrame());
    assertEquals(GifDecoder.STATUS_OPEN_ERROR, decoder.getStatus());
  }

  @Test
  public void advanceWithZeroOrNegativeFrameCountOrAfterClearIsNoOp() {
    GifDecoder freshDecoder = new StandardGifDecoder(provider);
    assertEquals(-1, freshDecoder.getCurrentFrameIndex());
    freshDecoder.advance();
    assertEquals(-1, freshDecoder.getCurrentFrameIndex());

    GifHeader zeroFrameHeader = new GifHeader();
    zeroFrameHeader.frameCount = 0;
    freshDecoder.setData(zeroFrameHeader, new byte[0]);
    freshDecoder.advance();
    assertEquals(-1, freshDecoder.getCurrentFrameIndex());
    assertNull(freshDecoder.getNextFrame());
    assertEquals(GifDecoder.STATUS_FORMAT_ERROR, freshDecoder.getStatus());

    GifHeader negativeFrameHeader = new GifHeader();
    negativeFrameHeader.frameCount = -1;
    freshDecoder.setData(negativeFrameHeader, new byte[0]);
    assertEquals(GifDecoder.STATUS_OK, freshDecoder.getStatus());
    freshDecoder.advance();
    assertEquals(-1, freshDecoder.getCurrentFrameIndex());
    assertNull(freshDecoder.getNextFrame());
    assertEquals(GifDecoder.STATUS_FORMAT_ERROR, freshDecoder.getStatus());

    freshDecoder.clear();
    freshDecoder.advance();
    assertNull(freshDecoder.getNextFrame());
  }

  @Test
  public void readZeroFrameValidGifHeaderAndReuseBetweenCorruptAndValid() throws IOException {
    ByteBuffer zeroFrameGif =
        ByteBuffer.allocate(GifBytesTestUtil.HEADER_LENGTH + 1).order(ByteOrder.LITTLE_ENDIAN);
    GifBytesTestUtil.writeHeaderAndLsd(zeroFrameGif, 1, 1, false, 0);
    zeroFrameGif.put((byte) 0x3B);

    GifDecoder decoder = new StandardGifDecoder(provider);
    assertEquals(GifDecoder.STATUS_OK, decoder.read(zeroFrameGif.array()));
    assertEquals(0, decoder.getFrameCount());
    decoder.advance();
    assertEquals(-1, decoder.getCurrentFrameIndex());
    assertNull(decoder.getNextFrame());
    assertEquals(GifDecoder.STATUS_FORMAT_ERROR, decoder.getStatus());

    assertEquals(GifDecoder.STATUS_FORMAT_ERROR, decoder.read(CORRUPT_GIF_BYTES));
    assertEquals(GifDecoder.STATUS_FORMAT_ERROR, decoder.getStatus());

    byte[] validGif = TestUtil.resourceToBytes(getClass(), "white_black_row.gif");
    assertEquals(GifDecoder.STATUS_OK, decoder.read(validGif));
    assertEquals(GifDecoder.STATUS_OK, decoder.getStatus());
    decoder.advance();
    assertNotNull(decoder.getNextFrame());

    assertEquals(GifDecoder.STATUS_FORMAT_ERROR, decoder.read("not a gif".getBytes()));
    assertEquals(GifDecoder.STATUS_FORMAT_ERROR, decoder.getStatus());
    assertEquals(0, decoder.getFrameCount());
    decoder.advance();
    assertNull(decoder.getNextFrame());
  }

  @Test
  public void decodeInvalidLzwDataSizeSetsPartialDecodeAndZeroesPixels() {
    int[] invalidDataSizes = {0, 1, 12, 20, 31, 255};
    for (int invalidDataSize : invalidDataSizes) {
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      writeHeaderWithColorTable(out, 2, 2, new int[] {0x00000000, Color.RED});
      writeGce(out, GifFrame.DISPOSAL_NONE, true, 0);
      writeDescriptor(out, 0, 0, 2, 2, false);
      out.write(invalidDataSize);
      out.write(2);
      out.write(0x44);
      out.write(0x01);
      out.write(0x00);
      out.write(0x3B);

      GifDecoder decoder = new StandardGifDecoder(provider);
      assertEquals(GifDecoder.STATUS_OK, decoder.read(out.toByteArray()));
      decoder.advance();
      Bitmap frame = decoder.getNextFrame();
      assertNotNull(frame);
      assertEquals(GifDecoder.STATUS_PARTIAL_DECODE, decoder.getStatus());
      assertAllPixels(frame, Color.TRANSPARENT);
      decoder.clear();
    }
  }

  @Test
  public void decodeCorruptLzwCodesAndOutOfBoundsFrameStartDoNotCrash() {
    // 1. Post-clear code >= clear when oldCode == NULL_CODE: clear(4), code(6), eoi(5).
    byte[] postClearInvalid =
        buildSingleFrameWithRawLzw(2, 2, 2, pack3BitCodes(4, 6, 5));
    GifDecoder decoder1 = new StandardGifDecoder(provider);
    assertEquals(GifDecoder.STATUS_OK, decoder1.read(postClearInvalid));
    decoder1.advance();
    Bitmap frame1 = decoder1.getNextFrame();
    assertNotNull(frame1);
    assertEquals(GifDecoder.STATUS_PARTIAL_DECODE, decoder1.getStatus());
    assertAllPixels(frame1, Color.TRANSPARENT);
    decoder1.clear();

    // 2. Dictionary code > available: clear(4), pixel(1), invalid(7), eoi(5).
    byte[] oobCode = buildSingleFrameWithRawLzw(2, 2, 2, pack3BitCodes(4, 1, 7, 5));
    GifDecoder decoder2 = new StandardGifDecoder(provider);
    assertEquals(GifDecoder.STATUS_OK, decoder2.read(oobCode));
    decoder2.advance();
    Bitmap frame2 = decoder2.getNextFrame();
    assertNotNull(frame2);
    assertEquals(GifDecoder.STATUS_PARTIAL_DECODE, decoder2.getStatus());
    assertEquals(Color.RED, frame2.getPixel(0, 0));
    assertEquals(Color.TRANSPARENT, frame2.getPixel(1, 0));
    decoder2.clear();

    // 3. Out-of-bounds bufferFrameStart must not throw IllegalArgumentException.
    byte[] validGif = buildSolidGif(2, 2, new int[] {Color.RED, Color.BLUE}, (byte) 0, false);
    GifHeader badOffsetHeader = new GifHeaderParser().setData(validGif).parseHeader();
    badOffsetHeader.frames.get(0).bufferFrameStart = -1;
    GifDecoder badStartDecoder = new StandardGifDecoder(provider, badOffsetHeader,
        ByteBuffer.wrap(validGif));
    badStartDecoder.advance();
    assertNull(badStartDecoder.getNextFrame());
    assertEquals(GifDecoder.STATUS_FORMAT_ERROR, badStartDecoder.getStatus());

    badOffsetHeader.frames.get(0).bufferFrameStart = validGif.length + 10;
    badStartDecoder.setData(badOffsetHeader, validGif);
    badStartDecoder.advance();
    assertNull(badStartDecoder.getNextFrame());
    assertEquals(GifDecoder.STATUS_FORMAT_ERROR, badStartDecoder.getStatus());
    badStartDecoder.clear();
  }

  @Test
  public void decodeStopsAtEarlyEoiAndGuardsPixelOverrunWithOversizedBuffer() {
    // 1. Early EOI followed by trailing sub-block with garbage pixels must stop at EOI.
    byte[] firstBlock = pack3BitCodes(4, 1, 5);
    byte[] trailingBlock = pack3BitCodes(4, 2, 2, 2, 2, 5);
    ByteArrayOutputStream eoiOut = new ByteArrayOutputStream();
    writeHeaderWithColorTable(
        eoiOut, 4, 4, new int[] {0x00000000, Color.RED, Color.GREEN, Color.BLUE});
    writeGce(eoiOut, GifFrame.DISPOSAL_NONE, true, 0);
    writeDescriptor(eoiOut, 0, 0, 4, 4, false);
    eoiOut.write(2);
    eoiOut.write(firstBlock.length);
    eoiOut.write(firstBlock, 0, firstBlock.length);
    eoiOut.write(trailingBlock.length);
    eoiOut.write(trailingBlock, 0, trailingBlock.length);
    eoiOut.write(0x00);
    eoiOut.write(0x3B);

    GifDecoder eoiDecoder = new StandardGifDecoder(provider);
    assertEquals(GifDecoder.STATUS_OK, eoiDecoder.read(eoiOut.toByteArray()));
    eoiDecoder.advance();
    Bitmap eoiFrame = eoiDecoder.getNextFrame();
    assertNotNull(eoiFrame);
    assertEquals(GifDecoder.STATUS_PARTIAL_DECODE, eoiDecoder.getStatus());
    assertEquals(Color.RED, eoiFrame.getPixel(0, 0));
    for (int y = 0; y < 4; y++) {
      for (int x = 0; x < 4; x++) {
        if (x != 0 || y != 0) {
          assertEquals(Color.TRANSPARENT, eoiFrame.getPixel(x, y));
        }
      }
    }
    eoiDecoder.clear();

    // 2. Pixel-buffer overrun with oversized pooled mainPixels (4x4 canvas, 3x1 sub-frame):
    // code 6 = [1, 2] expands 2 pixels at pi=2; must not exceed npix=3 or crash Arrays.fill.
    ByteArrayOutputStream overrunOut = new ByteArrayOutputStream();
    writeHeaderWithColorTable(
        overrunOut, 4, 4, new int[] {0x00000000, Color.RED, Color.GREEN, Color.BLUE});
    writeGce(overrunOut, GifFrame.DISPOSAL_NONE, true, 0);
    writeDescriptor(overrunOut, 0, 0, 3, 1, false);
    byte[] overrunLzw = pack3BitCodes(4, 1, 2, 6, 5);
    overrunOut.write(2);
    overrunOut.write(overrunLzw.length);
    overrunOut.write(overrunLzw, 0, overrunLzw.length);
    overrunOut.write(0x00);
    overrunOut.write(0x3B);

    GifDecoder overrunDecoder = new StandardGifDecoder(provider);
    assertEquals(GifDecoder.STATUS_OK, overrunDecoder.read(overrunOut.toByteArray()));
    overrunDecoder.advance();
    Bitmap overrunFrame = overrunDecoder.getNextFrame();
    assertNotNull(overrunFrame);
    assertEquals(GifDecoder.STATUS_OK, overrunDecoder.getStatus());
    assertEquals(Color.RED, overrunFrame.getPixel(0, 0));
    assertEquals(Color.GREEN, overrunFrame.getPixel(1, 0));
    assertEquals(Color.RED, overrunFrame.getPixel(2, 0));
    assertEquals(Color.TRANSPARENT, overrunFrame.getPixel(3, 0));
    overrunDecoder.clear();
  }

  @Test
  public void decodeTruncatedSubBlocksDoNotUnderflowOrLeakStalePooledBlockBytes() {
    TrackingProvider tracking = new TrackingProvider();
    // Pre-populate a released 255-byte block with non-zero bytes and verify it is reused cleanly.
    byte[] dirtyBlock = new byte[255];
    Arrays.fill(dirtyBlock, (byte) 0x55);
    tracking.queuedByteArrays.add(dirtyBlock);

    ByteArrayOutputStream truncOut = new ByteArrayOutputStream();
    writeHeaderWithColorTable(
        truncOut, 4, 4, new int[] {0x00000000, Color.RED, Color.GREEN, Color.BLUE});
    writeDescriptor(truncOut, 0, 0, 4, 4, false);
    int lzwStart = truncOut.size();
    truncOut.write(2); // minCodeSize
    truncOut.write(20); // claims 20 bytes, but 0 bytes follow!
    byte[] truncZero = truncOut.toByteArray();

    byte[] truncOne = Arrays.copyOf(truncZero, truncZero.length + 1);
    truncOne[truncZero.length] = 0x04;

    GifHeader manualHeader = new GifHeader();
    manualHeader.width = 4;
    manualHeader.height = 4;
    manualHeader.frameCount = 1;
    manualHeader.gct = new int[] {0x00000000, Color.RED, Color.GREEN, Color.BLUE};
    GifFrame frame = new GifFrame();
    frame.iw = 4;
    frame.ih = 4;
    frame.bufferFrameStart = lzwStart;
    manualHeader.frames.add(frame);

    for (byte[] payload : new byte[][] {truncZero, truncOne}) {
      GifDecoder decoder = new StandardGifDecoder(tracking, manualHeader, ByteBuffer.wrap(payload));
      decoder.advance();
      Bitmap decoded = decoder.getNextFrame();
      assertNotNull(decoded);
      assertEquals(GifDecoder.STATUS_PARTIAL_DECODE, decoder.getStatus());
      assertAllPixels(decoded, Color.TRANSPARENT);
      decoder.clear();
      tracking.queuedByteArrays.add(dirtyBlock);
    }
  }

  @Test
  public void readAndSetDataRejectOversizedNegativeAndZeroDownsampledDimensionsWithoutAllocating() {
    TrackingProvider tracking = new TrackingProvider();

    // 1. 32767 x 32767 OOM bomb must be rejected with zero scratch allocations.
    ByteBuffer bomb = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN);
    GifBytesTestUtil.writeHeaderAndLsd(bomb, 32767, 32767, true, 0);
    GifBytesTestUtil.writeColorTable(bomb, 2);
    GifBytesTestUtil.writeImageDescriptor(bomb, 0, 0, 32767, 32767, false, 0);
    GifBytesTestUtil.writeFakeImageData(bomb, 2);
    bomb.put((byte) 0x3B);
    byte[] bombBytes = new byte[bomb.position()];
    bomb.flip();
    bomb.get(bombBytes);

    GifDecoder bombDecoder = new StandardGifDecoder(tracking);
    assertEquals(GifDecoder.STATUS_FORMAT_ERROR, bombDecoder.read(bombBytes));
    assertEquals(0, tracking.obtainByteArrayCount);
    assertEquals(0, tracking.obtainIntArrayCount);
    bombDecoder.advance();
    assertNull(bombDecoder.getNextFrame());

    // 2. Negative and oversized manual GifHeader dimensions must fail without allocations.
    GifHeader negHeader = new GifHeader();
    negHeader.width = 4;
    negHeader.height = 4;
    negHeader.frameCount = 1;
    negHeader.gct = new int[] {0, Color.RED, Color.GREEN, Color.BLUE};
    GifFrame negFrame = new GifFrame();
    negFrame.iw = -5;
    negFrame.ih = 4;
    negHeader.frames.add(negFrame);

    GifDecoder negDecoder = new StandardGifDecoder(tracking, negHeader, ByteBuffer.allocate(4));
    assertEquals(GifDecoder.STATUS_FORMAT_ERROR, negDecoder.getStatus());
    assertEquals(0, tracking.obtainByteArrayCount);
    assertEquals(0, tracking.obtainIntArrayCount);
    negDecoder.advance();
    assertNull(negDecoder.getNextFrame());

    // 3. sampleSize > dimension producing downsampledWidth == 0 must fail cleanly.
    byte[] tinyBytes = buildSolidGif(2, 2, new int[] {Color.RED, Color.BLUE}, (byte) 0, false);
    GifHeader tinyHeader = new GifHeaderParser().setData(tinyBytes).parseHeader();
    GifDecoder tinyDecoder =
        new StandardGifDecoder(tracking, tinyHeader, ByteBuffer.wrap(tinyBytes), 4);
    assertEquals(GifDecoder.STATUS_FORMAT_ERROR, tinyDecoder.getStatus());
    assertEquals(0, tracking.obtainByteArrayCount);
    assertEquals(0, tracking.obtainIntArrayCount);
    tinyDecoder.advance();
    assertNull(tinyDecoder.getNextFrame());

    // 4. Post-setData frame mutation to 32767x32767 must fail safely at decode time.
    GifHeader mutableHeader = new GifHeaderParser().setData(tinyBytes).parseHeader();
    GifDecoder mutableDecoder =
        new StandardGifDecoder(provider, mutableHeader, ByteBuffer.wrap(tinyBytes));
    mutableHeader.frames.get(0).iw = 32767;
    mutableHeader.frames.get(0).ih = 32767;
    mutableDecoder.advance();
    assertNull(mutableDecoder.getNextFrame());
    assertEquals(GifDecoder.STATUS_FORMAT_ERROR, mutableDecoder.getStatus());
    mutableDecoder.clear();
  }

  @Test
  public void clampsOutOfBoundsAndNegativeCoordinatesInFastRobustAndDisposalPaths() {
    int[] palette = new int[] {0x00000000, Color.RED, Color.GREEN, Color.BLUE};
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    writeHeaderWithColorTable(out, 4, 4, palette);
    appendSolidFrame(out, 2, 2, 4, 4, GifFrame.DISPOSAL_BACKGROUND, (byte) 1, false);
    appendSolidFrame(out, 0, 0, 4, 4, GifFrame.DISPOSAL_BACKGROUND, (byte) 2, false);
    appendSolidFrame(out, 10, 10, 4, 4, GifFrame.DISPOSAL_NONE, (byte) 3, false);
    appendSolidFrame(out, 0, 0, 4, 4, GifFrame.DISPOSAL_BACKGROUND, (byte) 3, false);
    out.write(0x3B);
    byte[] bytes = out.toByteArray();

    GifHeader header = new GifHeaderParser().setData(bytes).parseHeader();
    header.frames.get(1).ix = -2;
    header.frames.get(1).iy = -2;
    header.frames.get(3).ix = -10;
    header.frames.get(3).iy = -10;

    GifDecoder fastDecoder = new StandardGifDecoder(provider, header, ByteBuffer.wrap(bytes), 1);
    fastDecoder.advance();
    Bitmap f0 = fastDecoder.getNextFrame();
    assertNotNull(f0);
    assertEquals(Color.TRANSPARENT, f0.getPixel(0, 0));
    assertEquals(Color.RED, f0.getPixel(2, 2));
    assertEquals(Color.RED, f0.getPixel(3, 3));

    fastDecoder.advance();
    Bitmap f1 = fastDecoder.getNextFrame();
    assertNotNull(f1);
    assertEquals(Color.GREEN, f1.getPixel(0, 0));
    assertEquals(Color.GREEN, f1.getPixel(1, 1));
    assertEquals(Color.TRANSPARENT, f1.getPixel(2, 2));

    fastDecoder.advance();
    Bitmap f2 = fastDecoder.getNextFrame();
    assertNotNull(f2);
    assertEquals(Color.TRANSPARENT, f2.getPixel(0, 0));
    assertEquals(Color.TRANSPARENT, f2.getPixel(3, 3));

    fastDecoder.advance();
    Bitmap f3 = fastDecoder.getNextFrame();
    assertNotNull(f3);
    assertEquals(Color.TRANSPARENT, f3.getPixel(0, 0));
    fastDecoder.clear();

    // Interlaced & downsampled clamping for sampleSize=1 and sampleSize=2.
    ByteArrayOutputStream robustOut = new ByteArrayOutputStream();
    writeHeaderWithColorTable(robustOut, 4, 4, palette);
    appendSolidFrame(robustOut, 2, 2, 6, 6, GifFrame.DISPOSAL_NONE, (byte) 1, true);
    appendSolidFrame(robustOut, 0, 0, 8, 8, GifFrame.DISPOSAL_NONE, (byte) 2, true);
    robustOut.write(0x3B);
    byte[] robustBytes = robustOut.toByteArray();

    for (int sample : new int[] {1, 2}) {
      GifHeader robustHeader = new GifHeaderParser().setData(robustBytes).parseHeader();
      robustHeader.frames.get(1).ix = -2;
      robustHeader.frames.get(1).iy = -2;
      GifDecoder robustDecoder =
          new StandardGifDecoder(provider, robustHeader, ByteBuffer.wrap(robustBytes), sample);
      robustDecoder.advance();
      Bitmap rf0 = robustDecoder.getNextFrame();
      assertNotNull(rf0);
      assertEquals(Color.RED, rf0.getPixel(rf0.getWidth() - 1, rf0.getHeight() - 1));
      robustDecoder.advance();
      Bitmap rf1 = robustDecoder.getNextFrame();
      assertNotNull(rf1);
      assertEquals(Color.GREEN, rf1.getPixel(0, 0));
      robustDecoder.clear();
    }
  }

  @Test
  public void copyIntoScratchFastDetectsTransparentPaletteIndex255And128() {
    int[] palette256 = new int[256];
    Arrays.fill(palette256, Color.BLACK);
    palette256[1] = Color.RED;
    palette256[2] = Color.GREEN;

    for (int transIndex : new int[] {128, 255}) {
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      writeHeaderWithColorTable(out, 2, 2, palette256);
      writeGce(out, GifFrame.DISPOSAL_NONE, true, transIndex);
      writeDescriptor(out, 0, 0, 2, 2, false);
      writeLzwImageData(
          out, 8, new byte[] {(byte) transIndex, 1, (byte) transIndex, 2});
      out.write(0x3B);

      GifDecoder decoder = new StandardGifDecoder(provider);
      decoder.setDefaultBitmapConfig(Bitmap.Config.RGB_565);
      assertEquals(GifDecoder.STATUS_OK, decoder.read(out.toByteArray()));
      decoder.advance();
      Bitmap frame = decoder.getNextFrame();
      assertNotNull(frame);
      assertEquals(Bitmap.Config.ARGB_8888, frame.getConfig());
      assertEquals(Color.TRANSPARENT, frame.getPixel(0, 0));
      assertEquals(Color.RED, frame.getPixel(1, 0));
      assertEquals(Color.TRANSPARENT, frame.getPixel(0, 1));
      assertEquals(Color.GREEN, frame.getPixel(1, 1));
      decoder.clear();
    }
  }

  @Test
  public void averageColorsNearSamplesSecondRowAndInterlacedDownsamplingMatchesNonInterlaced() {
    // 1. 2x2 non-interlaced downsampled by 2 -> 1x1: row 0 = RED, row 1 = BLUE.
    // Second row must be included in averageColorsNear -> (255, 127, 0, 127).
    int[] palette = new int[] {0x00000000, Color.RED, Color.GREEN, Color.BLUE, Color.WHITE};
    byte[] twoRows = new byte[] {1, 1, 3, 3};
    byte[] twoRowsGif = buildSingleFrameWithPixels(2, 2, palette, twoRows, false, false, 0);
    GifHeader twoRowsHeader = new GifHeaderParser().setData(twoRowsGif).parseHeader();
    GifDecoder twoRowsDecoder =
        new StandardGifDecoder(provider, twoRowsHeader, ByteBuffer.wrap(twoRowsGif), 2);
    twoRowsDecoder.advance();
    Bitmap averaged = twoRowsDecoder.getNextFrame();
    assertNotNull(averaged);
    assertEquals(1, averaged.getWidth());
    assertEquals(1, averaged.getHeight());
    int px = averaged.getPixel(0, 0);
    assertEquals(255, Color.alpha(px));
    assertEquals(127, Color.red(px));
    assertEquals(0, Color.green(px));
    assertEquals(127, Color.blue(px));
    twoRowsDecoder.clear();

    // Also verify row 0 transparent + row 1 opaque GREEN yields GREEN (not transparent!).
    byte[] transTopPixels = new byte[] {0, 0, 2, 2};
    byte[] transTopGif =
        buildSingleFrameWithPixels(2, 2, palette, transTopPixels, true, false, 0);
    GifHeader transTopHeader = new GifHeaderParser().setData(transTopGif).parseHeader();
    GifDecoder transTopDecoder =
        new StandardGifDecoder(provider, transTopHeader, ByteBuffer.wrap(transTopGif), 2);
    transTopDecoder.advance();
    Bitmap transTopFrame = transTopDecoder.getNextFrame();
    assertNotNull(transTopFrame);
    assertEquals(Color.GREEN, transTopFrame.getPixel(0, 0));
    transTopDecoder.clear();

    // 2. Interlaced vs non-interlaced parity across 8x8 (sampleSize 1, 2, 4), 10x5 (s=1,2),
    // and 4x4 (s=1,2, covering ih <= 4!).
    int[][] dimensionsAndSamples = {
      {8, 8, 1},
      {8, 8, 2},
      {8, 8, 4},
      {10, 5, 1},
      {10, 5, 2},
      {4, 4, 1},
      {4, 4, 2},
    };
    for (int[] spec : dimensionsAndSamples) {
      int w = spec[0];
      int h = spec[1];
      int sample = spec[2];
      byte[] linearPixels = new byte[w * h];
      for (int y = 0; y < h; y++) {
        byte rowColor = (byte) (1 + (y % 4));
        for (int x = 0; x < w; x++) {
          linearPixels[y * w + x] = rowColor;
        }
      }
      byte[] interlacedPixels = interlaceRows(linearPixels, w, h);

      byte[] normalGif =
          buildSingleFrameWithPixels(w, h, palette, linearPixels, false, false, 0);
      byte[] interlacedGif =
          buildSingleFrameWithPixels(w, h, palette, interlacedPixels, false, true, 0);

      GifHeader normalHeader = new GifHeaderParser().setData(normalGif).parseHeader();
      GifHeader interlacedHeader = new GifHeaderParser().setData(interlacedGif).parseHeader();
      GifDecoder normalDecoder =
          new StandardGifDecoder(provider, normalHeader, ByteBuffer.wrap(normalGif), sample);
      GifDecoder interlacedDecoder =
          new StandardGifDecoder(
              provider, interlacedHeader, ByteBuffer.wrap(interlacedGif), sample);

      normalDecoder.advance();
      interlacedDecoder.advance();
      Bitmap expected = normalDecoder.getNextFrame();
      Bitmap actual = interlacedDecoder.getNextFrame();
      assertNotNull(expected);
      assertNotNull(actual);
      assertEquals(expected.getWidth(), actual.getWidth());
      assertEquals(expected.getHeight(), actual.getHeight());
      for (int y = 0; y < expected.getHeight(); y++) {
        for (int x = 0; x < expected.getWidth(); x++) {
          assertEquals(
              "Mismatch at (" + x + "," + y + ") for " + w + "x" + h + " sample=" + sample,
              expected.getPixel(x, y),
              actual.getPixel(x, y));
        }
      }
      normalDecoder.clear();
      interlacedDecoder.clear();
    }
  }

  @Test
  public void clearNullsPooledBuffersPreventsDoubleReleaseAndBlockUseAfterFree()
      throws IOException {
    TrackingProvider tracking = new TrackingProvider();
    byte[] validGif = TestUtil.resourceToBytes(getClass(), "white_black_row.gif");
    GifHeader header = new GifHeaderParser().setData(validGif).parseHeader();
    StandardGifDecoder decoder = new StandardGifDecoder(tracking, header, ByteBuffer.wrap(validGif));
    decoder.advance();
    assertNotNull(decoder.getNextFrame());

    decoder.clear();
    assertEquals(0, tracking.doubleReleaseCount);
    int releasedBytesAfterFirstClear = tracking.releasedByteArrays.size();
    int releasedIntsAfterFirstClear = tracking.releasedIntArrays.size();
    assertTrue(releasedBytesAfterFirstClear >= 2); // mainPixels + block
    assertEquals(1, releasedIntsAfterFirstClear);

    // Calling clear() a second time must not double-release anything.
    decoder.clear();
    assertEquals(0, tracking.doubleReleaseCount);
    assertEquals(releasedBytesAfterFirstClear, tracking.releasedByteArrays.size());
    assertEquals(releasedIntsAfterFirstClear, tracking.releasedIntArrays.size());

    // Reusing decoder after clear() must obtain a fresh block instead of reusing released block.
    byte[] firstBlock = tracking.lastObtainedBlock;
    decoder.setData(header, validGif);
    decoder.advance();
    assertNotNull(decoder.getNextFrame());
    assertNotSame(firstBlock, tracking.lastObtainedBlock);
    assertEquals(0, tracking.doubleReleaseCount);
    decoder.clear();
  }

  @Test
  public void setDataAndCorruptReadReleasePreviousPooledArraysWithoutLeaks() throws IOException {
    TrackingProvider tracking = new TrackingProvider();
    byte[] gifA = TestUtil.resourceToBytes(getClass(), "transparent_disposal_none.gif");
    byte[] gifB = TestUtil.resourceToBytes(getClass(), "white_black_row.gif");
    GifDecoder decoder = new StandardGifDecoder(tracking);

    assertEquals(GifDecoder.STATUS_OK, decoder.read(gifA));
    decoder.advance();
    Bitmap frameA = decoder.getNextFrame();
    assertNotNull(frameA);
    tracking.release(frameA);
    assertTrue(tracking.liveByteArrays.size() >= 2);
    assertEquals(1, tracking.liveIntArrays.size());

    // Reuse via read(gifB): must release previous mainPixels, mainScratch, and previousImage.
    assertEquals(GifDecoder.STATUS_OK, decoder.read(gifB));
    assertEquals(0, tracking.doubleReleaseCount);
    assertEquals(2, tracking.liveByteArrays.size()); // new mainPixels + kept block
    assertEquals(1, tracking.liveIntArrays.size());

    // Sub-frame larger than logical canvas must release old mainPixels before obtaining larger.
    int[] palette = new int[] {0x00000000, Color.RED, Color.GREEN};
    ByteArrayOutputStream largeSubOut = new ByteArrayOutputStream();
    writeHeaderWithColorTable(largeSubOut, 2, 2, palette);
    appendSolidFrame(largeSubOut, 0, 0, 8, 8, GifFrame.DISPOSAL_NONE, (byte) 1, false);
    appendSolidFrame(largeSubOut, 0, 0, 2, 2, GifFrame.DISPOSAL_PREVIOUS, (byte) 2, false);
    largeSubOut.write(0x3B);
    byte[] largeSubBytes = largeSubOut.toByteArray();
    assertEquals(GifDecoder.STATUS_OK, decoder.read(largeSubBytes));
    decoder.advance();
    Bitmap largeFrame = decoder.getNextFrame();
    assertNotNull(largeFrame);
    tracking.release(largeFrame);
    // Internal previousImage bitmap is still retained until next setData/read/clear.
    assertEquals(1, tracking.liveBitmaps.size());
    assertEquals(0, tracking.doubleReleaseCount);
    assertEquals(2, tracking.liveByteArrays.size());
    assertEquals(1, tracking.liveIntArrays.size());

    // Corrupt read after valid decode must release old scratch arrays and previousImage.
    assertEquals(GifDecoder.STATUS_FORMAT_ERROR, decoder.read(CORRUPT_GIF_BYTES));
    assertEquals(1, tracking.liveByteArrays.size()); // only block remains until clear()
    assertEquals(0, tracking.liveIntArrays.size());
    assertEquals(0, tracking.liveBitmaps.size());

    decoder.clear();
    assertEquals(0, tracking.liveByteArrays.size());
    assertEquals(0, tracking.liveIntArrays.size());
    assertEquals(0, tracking.liveBitmaps.size());
    assertEquals(0, tracking.doubleReleaseCount);
  }

  @Test
  public void getNextFramePreservesOpenErrorOnFreshDecoderAfterNullOrFailingStream() {
    GifDecoder nullDecoder = new StandardGifDecoder(provider);
    assertEquals(GifDecoder.STATUS_OPEN_ERROR, nullDecoder.read((byte[]) null));
    assertNull(nullDecoder.getNextFrame());
    assertEquals(GifDecoder.STATUS_OPEN_ERROR, nullDecoder.getStatus());

    GifDecoder streamDecoder = new StandardGifDecoder(provider);
    InputStream failingStream =
        new InputStream() {
          @Override
          public int read() throws IOException {
            throw new IOException("stream failure");
          }
        };
    assertEquals(GifDecoder.STATUS_OPEN_ERROR, streamDecoder.read(failingStream, 0));
    assertNull(streamDecoder.getNextFrame());
    assertEquals(GifDecoder.STATUS_OPEN_ERROR, streamDecoder.getStatus());
  }

  @Test
  public void gettersAndGetByteSizeDoNotThrowOnUninitializedFailedOrClearedDecoder()
      throws IOException {
    GifDecoder decoder = new StandardGifDecoder(provider);
    assertSafeEmptyGetters(decoder);

    assertEquals(GifDecoder.STATUS_FORMAT_ERROR, decoder.read("not a gif".getBytes()));
    assertSafeEmptyGetters(decoder);

    assertEquals(GifDecoder.STATUS_FORMAT_ERROR, decoder.read(CORRUPT_GIF_BYTES));
    assertEquals(0, decoder.getByteSize());
    assertEquals(0, decoder.getFrameCount());
    assertEquals(0, decoder.getNextDelay());
    assertEquals(-1, decoder.getDelay(0));

    byte[] validGif = TestUtil.resourceToBytes(getClass(), "white_black_row.gif");
    assertEquals(GifDecoder.STATUS_OK, decoder.read(validGif));
    decoder.advance();
    assertNotNull(decoder.getNextFrame());
    assertTrue(decoder.getByteSize() > 0);

    decoder.clear();
    assertSafeEmptyGetters(decoder);
  }

  @Test
  public void concurrentClearAndDecodeDoNotThrowOrDoubleRelease() throws Exception {
    TrackingProvider tracking = new TrackingProvider();
    byte[] validGif = TestUtil.resourceToBytes(getClass(), "transparent_disposal_background.gif");
    GifHeader header = new GifHeaderParser().setData(validGif).parseHeader();
    StandardGifDecoder decoder = new StandardGifDecoder(tracking, header, ByteBuffer.wrap(validGif));
    AtomicReference<Throwable> failure = new AtomicReference<>();

    Thread decoderThread =
        new Thread(
            () -> {
              try {
                for (int i = 0; i < 200; i++) {
                  decoder.advance();
                  decoder.getNextFrame();
                }
              } catch (Throwable t) {
                failure.compareAndSet(null, t);
              }
            });
    Thread lifecycleThread =
        new Thread(
            () -> {
              try {
                for (int i = 0; i < 100; i++) {
                  decoder.clear();
                  decoder.setData(header, validGif);
                }
              } catch (Throwable t) {
                failure.compareAndSet(null, t);
              }
            });

    decoderThread.start();
    lifecycleThread.start();
    decoderThread.join();
    lifecycleThread.join();

    assertNull(failure.get());
    decoder.clear();
    assertEquals(0, tracking.doubleReleaseCount);
  }

  private static void assertSafeEmptyGetters(GifDecoder decoder) {
    assertEquals(0, decoder.getWidth());
    assertEquals(0, decoder.getHeight());
    assertEquals(-1, decoder.getDelay(0));
    assertEquals(-1, decoder.getDelay(-1));
    assertEquals(0, decoder.getNextDelay());
    assertEquals(0, decoder.getFrameCount());
    assertEquals(1, decoder.getLoopCount());
    assertEquals(GifHeader.NETSCAPE_LOOP_COUNT_DOES_NOT_EXIST, decoder.getNetscapeLoopCount());
    assertEquals(1, decoder.getTotalIterationCount());
    assertEquals(0, decoder.getByteSize());
  }

  private static void assertAllPixels(Bitmap bitmap, int expectedColor) {
    for (int y = 0; y < bitmap.getHeight(); y++) {
      for (int x = 0; x < bitmap.getWidth(); x++) {
        assertEquals(expectedColor, bitmap.getPixel(x, y));
      }
    }
  }

  private static byte[] buildSolidGif(
      int width, int height, int[] palette, byte colorIndex, boolean interlace) {
    byte[] pixels = new byte[width * height];
    Arrays.fill(pixels, colorIndex);
    return buildSingleFrameWithPixels(width, height, palette, pixels, false, interlace, 0);
  }

  private static byte[] buildSingleFrameWithPixels(
      int width,
      int height,
      int[] palette,
      byte[] pixels,
      boolean hasTransparency,
      boolean interlace,
      int transIndex) {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    writeHeaderWithColorTable(out, width, height, palette);
    if (hasTransparency) {
      writeGce(out, GifFrame.DISPOSAL_NONE, true, transIndex);
    }
    writeDescriptor(out, 0, 0, width, height, interlace);
    int minCodeSize = 2;
    while ((1 << minCodeSize) < palette.length) {
      minCodeSize++;
    }
    writeLzwImageData(out, minCodeSize, pixels);
    out.write(0x3B);
    return out.toByteArray();
  }

  private static byte[] buildSingleFrameWithRawLzw(
      int width, int height, int minCodeSize, byte[] encodedPayload) {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    writeHeaderWithColorTable(
        out, width, height, new int[] {0x00000000, Color.RED, Color.GREEN, Color.BLUE});
    writeGce(out, GifFrame.DISPOSAL_NONE, true, 0);
    writeDescriptor(out, 0, 0, width, height, false);
    out.write(minCodeSize);
    out.write(encodedPayload.length);
    out.write(encodedPayload, 0, encodedPayload.length);
    out.write(0x00);
    out.write(0x3B);
    return out.toByteArray();
  }

  private static void appendSolidFrame(
      ByteArrayOutputStream out,
      int ix,
      int iy,
      int iw,
      int ih,
      int disposal,
      byte colorIndex,
      boolean interlace) {
    writeGce(out, disposal, true, 0);
    writeDescriptor(out, ix, iy, iw, ih, interlace);
    byte[] pixels = new byte[iw * ih];
    Arrays.fill(pixels, colorIndex);
    writeLzwImageData(out, 2, pixels);
  }

  private static void writeHeaderWithColorTable(
      ByteArrayOutputStream out, int width, int height, int[] palette) {
    int tableBits = 0;
    while ((1 << (tableBits + 1)) < palette.length) {
      tableBits++;
    }
    int tableSize = 1 << (tableBits + 1);
    out.write('G');
    out.write('I');
    out.write('F');
    out.write('8');
    out.write('9');
    out.write('a');
    out.write(width & 0xFF);
    out.write((width >> 8) & 0xFF);
    out.write(height & 0xFF);
    out.write((height >> 8) & 0xFF);
    out.write(0x80 | (tableBits & 0x07));
    out.write(0);
    out.write(0);
    for (int i = 0; i < tableSize; i++) {
      int color = i < palette.length ? palette[i] : 0;
      out.write((color >> 16) & 0xFF);
      out.write((color >> 8) & 0xFF);
      out.write(color & 0xFF);
    }
  }

  private static void writeGce(
      ByteArrayOutputStream out, int disposal, boolean hasTransparency, int transIndex) {
    out.write(0x21);
    out.write(0xF9);
    out.write(0x04);
    out.write(((disposal & 0x07) << 2) | (hasTransparency ? 0x01 : 0x00));
    out.write(10);
    out.write(0);
    out.write(transIndex & 0xFF);
    out.write(0);
  }

  private static void writeDescriptor(
      ByteArrayOutputStream out, int ix, int iy, int iw, int ih, boolean interlace) {
    out.write(0x2C);
    out.write(ix & 0xFF);
    out.write((ix >> 8) & 0xFF);
    out.write(iy & 0xFF);
    out.write((iy >> 8) & 0xFF);
    out.write(iw & 0xFF);
    out.write((iw >> 8) & 0xFF);
    out.write(ih & 0xFF);
    out.write((ih >> 8) & 0xFF);
    out.write(interlace ? 0x40 : 0x00);
  }

  private static void writeLzwImageData(
      ByteArrayOutputStream out, int minCodeSize, byte[] pixelIndices) {
    out.write(minCodeSize);
    int clearCode = 1 << minCodeSize;
    int eoiCode = clearCode + 1;
    int codeSize = minCodeSize + 1;
    int maxEntriesBeforeReset = (1 << codeSize) - (clearCode + 2);
    ByteArrayOutputStream encoded = new ByteArrayOutputStream();
    int bitBuffer = 0;
    int bitCount = 0;

    int[] emitState = new int[] {bitBuffer, bitCount};
    emitCode(encoded, emitState, clearCode, codeSize);
    int countSinceClear = 0;
    for (byte pixel : pixelIndices) {
      emitCode(encoded, emitState, pixel & 0xFF, codeSize);
      countSinceClear++;
      if (countSinceClear >= maxEntriesBeforeReset) {
        emitCode(encoded, emitState, clearCode, codeSize);
        countSinceClear = 0;
      }
    }
    emitCode(encoded, emitState, eoiCode, codeSize);
    if (emitState[1] > 0) {
      encoded.write(emitState[0] & 0xFF);
    }

    byte[] payload = encoded.toByteArray();
    int offset = 0;
    while (offset < payload.length) {
      int chunk = Math.min(255, payload.length - offset);
      out.write(chunk);
      out.write(payload, offset, chunk);
      offset += chunk;
    }
    out.write(0x00);
  }

  private static void emitCode(
      ByteArrayOutputStream encoded, int[] emitState, int code, int codeSize) {
    emitState[0] |= code << emitState[1];
    emitState[1] += codeSize;
    while (emitState[1] >= 8) {
      encoded.write(emitState[0] & 0xFF);
      emitState[0] >>>= 8;
      emitState[1] -= 8;
    }
  }

  private static byte[] pack3BitCodes(int... codes) {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    int[] state = new int[2];
    for (int code : codes) {
      emitCode(out, state, code, 3);
    }
    if (state[1] > 0) {
      out.write(state[0] & 0xFF);
    }
    return out.toByteArray();
  }

  private static byte[] interlaceRows(byte[] linearPixels, int width, int height) {
    byte[] interlaced = new byte[linearPixels.length];
    int[] starts = {0, 4, 2, 1};
    int[] steps = {8, 8, 4, 2};
    int dstRow = 0;
    for (int pass = 0; pass < 4; pass++) {
      for (int y = starts[pass]; y < height; y += steps[pass]) {
        System.arraycopy(linearPixels, y * width, interlaced, dstRow * width, width);
        dstRow++;
      }
    }
    return interlaced;
  }

  private static final class TrackingProvider extends MockProvider {
    int obtainByteArrayCount;
    int obtainIntArrayCount;
    int doubleReleaseCount;
    byte[] lastObtainedBlock;
    final List<byte[]> queuedByteArrays = new ArrayList<>();
    final Set<byte[]> liveByteArrays = Collections.newSetFromMap(new IdentityHashMap<>());
    final Set<int[]> liveIntArrays = Collections.newSetFromMap(new IdentityHashMap<>());
    final Set<Bitmap> liveBitmaps = Collections.newSetFromMap(new IdentityHashMap<>());
    final Set<byte[]> releasedByteArrays = Collections.newSetFromMap(new IdentityHashMap<>());
    final Set<int[]> releasedIntArrays = Collections.newSetFromMap(new IdentityHashMap<>());

    @NonNull
    @Override
    public synchronized Bitmap obtain(int width, int height, Bitmap.Config config) {
      Bitmap bitmap = super.obtain(width, height, config);
      liveBitmaps.add(bitmap);
      return bitmap;
    }

    @Override
    public synchronized void release(@NonNull Bitmap bitmap) {
      if (!liveBitmaps.remove(bitmap)) {
        doubleReleaseCount++;
      }
      super.release(bitmap);
    }

    @NonNull
    @Override
    public synchronized byte[] obtainByteArray(int size) {
      obtainByteArrayCount++;
      byte[] arr = !queuedByteArrays.isEmpty() ? queuedByteArrays.remove(0) : super.obtainByteArray(size);
      if (size == 255) {
        lastObtainedBlock = arr;
      }
      liveByteArrays.add(arr);
      releasedByteArrays.remove(arr);
      return arr;
    }

    @Override
    public synchronized void release(@NonNull byte[] bytes) {
      if (!liveByteArrays.remove(bytes) || !releasedByteArrays.add(bytes)) {
        doubleReleaseCount++;
      }
      super.release(bytes);
    }

    @NonNull
    @Override
    public synchronized int[] obtainIntArray(int size) {
      obtainIntArrayCount++;
      int[] arr = super.obtainIntArray(size);
      liveIntArrays.add(arr);
      releasedIntArrays.remove(arr);
      return arr;
    }

    @Override
    public synchronized void release(@NonNull int[] array) {
      if (!liveIntArrays.remove(array) || !releasedIntArrays.add(array)) {
        doubleReleaseCount++;
      }
      super.release(array);
    }
  }

  private static class MockProvider implements GifDecoder.BitmapProvider {

    @NonNull
    @Override
    public Bitmap obtain(int width, int height, Bitmap.Config config) {
      return Bitmap.createBitmap(width, height, config);
    }

    @Override
    public void release(@NonNull Bitmap bitmap) {
      // Do nothing.
    }

    @NonNull
    @Override
    public byte[] obtainByteArray(int size) {
      return new byte[size];
    }

    @Override
    public void release(@NonNull byte[] bytes) {
      // Do nothing.
    }

    @NonNull
    @Override
    public int[] obtainIntArray(int size) {
      return new int[size];
    }

    @Override
    public void release(@NonNull int[] array) {
      // Do Nothing
    }
  }
}
