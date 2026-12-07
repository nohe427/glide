package com.bumptech.glide.gifdecoder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.graphics.Bitmap;
import androidx.annotation.NonNull;
import com.bumptech.glide.gifdecoder.test.GifBytesTestUtil;
import com.bumptech.glide.testutil.TestUtil;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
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

  private static final class TrackingProvider extends MockProvider {
    int obtainByteArrayCount;
    int obtainIntArrayCount;

    @NonNull
    @Override
    public byte[] obtainByteArray(int size) {
      obtainByteArrayCount++;
      return super.obtainByteArray(size);
    }

    @NonNull
    @Override
    public int[] obtainIntArray(int size) {
      obtainIntArrayCount++;
      return super.obtainIntArray(size);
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
