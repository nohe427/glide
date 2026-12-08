package com.bumptech.glide.gifdecoder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.bumptech.glide.gifdecoder.test.GifBytesTestUtil;
import com.bumptech.glide.testutil.TestUtil;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/**
 * Tests for {@link com.bumptech.glide.gifdecoder.GifHeaderParser}.
 */
@RunWith(JUnit4.class)
public class GifHeaderParserTest {
  private GifHeaderParser parser;

  @Before
  public void setUp() {
    parser = new GifHeaderParser();
  }

  @Test
  public void returnsHeaderWithFormatErrorIfDoesNotStartWithGifHeader() {
    parser.setData("wrong_header".getBytes());
    GifHeader result = parser.parseHeader();
    assertEquals(GifDecoder.STATUS_FORMAT_ERROR, result.status);
  }

  @Test
  public void canReadValidHeaderAndLSD() {
    final int width = 10;
    final int height = 20;
    ByteBuffer buffer =
        ByteBuffer.allocate(GifBytesTestUtil.HEADER_LENGTH).order(ByteOrder.LITTLE_ENDIAN);
    GifBytesTestUtil.writeHeaderAndLsd(buffer, width, height, false, 0);

    parser.setData(buffer.array());
    GifHeader header = parser.parseHeader();
    assertEquals(width, header.width);
    assertEquals(height, header.height);
    assertFalse(header.gctFlag);
    // 2^(1+0) == 2^1 == 2.
    assertEquals(2, header.gctSize);
    assertEquals(0, header.bgIndex);
    assertEquals(0, header.pixelAspect);
  }

  @Test
  public void canParseHeaderOfTestImageWithoutGraphicalExtension() throws IOException {
    byte[] data =
        TestUtil.resourceToBytes(getClass(), "gif_without_graphical_control_extension.gif");
    parser.setData(data);
    GifHeader header = parser.parseHeader();
    assertEquals(1, header.frameCount);
    assertNotNull(header.frames.get(0));
    assertEquals(GifDecoder.STATUS_OK, header.status);
  }

  @Test
  public void canReadNetscapeIterationCountIfNetscapeIterationCountIsZero() throws IOException {
    byte[] data = TestUtil.resourceToBytes(getClass(), "gif_netscape_iteration_0.gif");
    parser.setData(data);
    GifHeader header = parser.parseHeader();
    assertEquals(GifHeader.NETSCAPE_LOOP_COUNT_FOREVER, header.loopCount);
  }

  @Test
  public void canReadNetscapeIterationCountIfNetscapeIterationCountIs_1() throws IOException {
    byte[] data = TestUtil.resourceToBytes(getClass(), "gif_netscape_iteration_1.gif");
    parser.setData(data);
    GifHeader header = parser.parseHeader();
    assertEquals(1, header.loopCount);
  }

  @Test
  public void canReadNetscapeIterationCountIfNetscapeIterationCountIs_0x0F() throws IOException {
    byte[] data = TestUtil.resourceToBytes(getClass(), "gif_netscape_iteration_255.gif");
    parser.setData(data);
    GifHeader header = parser.parseHeader();
    assertEquals(255, header.loopCount);
  }

  @Test
  public void canReadNetscapeIterationCountIfNetscapeIterationCountIs_0x10() throws IOException {
    byte[] data = TestUtil.resourceToBytes(getClass(), "gif_netscape_iteration_256.gif");
    parser.setData(data);
    GifHeader header = parser.parseHeader();
    assertEquals(256, header.loopCount);
  }

  @Test
  public void canReadNetscapeIterationCountIfNetscapeIterationCountIs_0xFF() throws IOException {
    byte[] data = TestUtil.resourceToBytes(getClass(), "gif_netscape_iteration_65535.gif");
    parser.setData(data);
    GifHeader header = parser.parseHeader();
    assertEquals(65535, header.loopCount);
  }

  @Test
  public void loopCountReturnsMinusOneWithoutNetscapeIterationCount() throws IOException {
    byte[] data = TestUtil.resourceToBytes(getClass(), "gif_without_netscape_iteration.gif");
    parser.setData(data);
    GifHeader header = parser.parseHeader();
    assertEquals(GifHeader.NETSCAPE_LOOP_COUNT_DOES_NOT_EXIST, header.loopCount);
  }

  @Test
  public void canReadImageDescriptorWithoutGraphicalExtension() {
    final int lzwMinCodeSize = 2;
    ByteBuffer buffer = ByteBuffer.allocate(
        GifBytesTestUtil.HEADER_LENGTH + GifBytesTestUtil.IMAGE_DESCRIPTOR_LENGTH + GifBytesTestUtil
            .getImageDataSize()).order(ByteOrder.LITTLE_ENDIAN);
    GifBytesTestUtil.writeHeaderAndLsd(buffer, 1, 1, false, 0);
    GifBytesTestUtil.writeImageDescriptor(buffer, 0, 0, 1, 1, false /*hasLct*/, 0);
    GifBytesTestUtil.writeFakeImageData(buffer, lzwMinCodeSize);

    parser.setData(buffer.array());
    GifHeader header = parser.parseHeader();
    assertEquals(1, header.width);
    assertEquals(1, header.height);
    assertEquals(1, header.frameCount);
    assertNotNull(header.frames.get(0));
  }

  private static ByteBuffer writeHeaderWithGceAndFrameDelay(short frameDelay) {
    final int lzwMinCodeSize = 2;
    ByteBuffer buffer = ByteBuffer.allocate(
        GifBytesTestUtil.HEADER_LENGTH + GifBytesTestUtil.GRAPHICS_CONTROL_EXTENSION_LENGTH
            + GifBytesTestUtil.IMAGE_DESCRIPTOR_LENGTH + GifBytesTestUtil
            .getImageDataSize()).order(ByteOrder.LITTLE_ENDIAN);
    GifBytesTestUtil.writeHeaderAndLsd(buffer, 1, 1, false, 0);
    GifBytesTestUtil.writeGraphicsControlExtension(buffer, frameDelay);
    GifBytesTestUtil.writeImageDescriptor(buffer, 0, 0, 1, 1, false /*hasLct*/, 0);
    GifBytesTestUtil.writeFakeImageData(buffer, lzwMinCodeSize);
    return buffer;
  }

  @Test
  public void canParseFrameDelay() {
    final short frameDelay = 50;
    ByteBuffer buffer = writeHeaderWithGceAndFrameDelay(frameDelay);

    parser.setData(buffer.array());
    GifHeader header = parser.parseHeader();
    GifFrame frame = header.frames.get(0);

    // Convert delay in 100ths of a second to ms.
    assertEquals(frameDelay * 10, frame.delay);
  }

  @Test
  public void setsDefaultFrameDelayIfFrameDelayIsZero() {
    ByteBuffer buffer = writeHeaderWithGceAndFrameDelay((short) 0);

    parser.setData(buffer.array());
    GifHeader header = parser.parseHeader();
    GifFrame frame = header.frames.get(0);

    // Convert delay in 100ths of a second to ms.
    assertEquals(GifHeaderParser.DEFAULT_FRAME_DELAY * 10, frame.delay);
  }

  @Test
  public void setsDefaultFrameDelayIfFrameDelayIsLessThanMinimum() {
    final short frameDelay = GifHeaderParser.MIN_FRAME_DELAY - 1;
    ByteBuffer buffer = writeHeaderWithGceAndFrameDelay(frameDelay);

    parser.setData(buffer.array());
    GifHeader header = parser.parseHeader();
    GifFrame frame = header.frames.get(0);

    // Convert delay in 100ths of a second to ms.
    assertEquals(GifHeaderParser.DEFAULT_FRAME_DELAY * 10, frame.delay);
  }

  @Test
  public void obeysFrameDelayIfFrameDelayIsAtMinimum() {
    final short frameDelay = GifHeaderParser.MIN_FRAME_DELAY;
    ByteBuffer buffer = writeHeaderWithGceAndFrameDelay(frameDelay);

    parser.setData(buffer.array());
    GifHeader header = parser.parseHeader();
    GifFrame frame = header.frames.get(0);

    // Convert delay in 100ths of a second to ms.
    assertEquals(frameDelay * 10, frame.delay);
  }

  @Test
  public void setsFrameLocalColorTableToNullIfNoColorTable() {
    final int lzwMinCodeSize = 2;
    ByteBuffer buffer = ByteBuffer.allocate(
        GifBytesTestUtil.HEADER_LENGTH + GifBytesTestUtil.IMAGE_DESCRIPTOR_LENGTH + GifBytesTestUtil
            .getImageDataSize()).order(ByteOrder.LITTLE_ENDIAN);
    GifBytesTestUtil.writeHeaderAndLsd(buffer, 1, 1, false, 0);
    GifBytesTestUtil.writeImageDescriptor(buffer, 0, 0, 1, 1, false /*hasLct*/, 0);
    GifBytesTestUtil.writeFakeImageData(buffer, lzwMinCodeSize);

    parser.setData(buffer.array());
    GifHeader header = parser.parseHeader();
    assertEquals(1, header.width);
    assertEquals(1, header.height);
    assertEquals(1, header.frameCount);
    assertNotNull(header.frames.get(0));
    assertNull(header.frames.get(0).lct);
  }

  @Test
  public void setsFrameLocalColorTableIfHasColorTable() {
    final int lzwMinCodeSize = 2;
    final int numColors = 4;
    ByteBuffer buffer = ByteBuffer.allocate(
        GifBytesTestUtil.HEADER_LENGTH + GifBytesTestUtil.IMAGE_DESCRIPTOR_LENGTH + GifBytesTestUtil
            .getImageDataSize() + GifBytesTestUtil.getColorTableLength(numColors))
        .order(ByteOrder.LITTLE_ENDIAN);
    GifBytesTestUtil.writeHeaderAndLsd(buffer, 1, 1, false, 0);
    GifBytesTestUtil.writeImageDescriptor(buffer, 0, 0, 1, 1, true /*hasLct*/, numColors);
    GifBytesTestUtil.writeColorTable(buffer, numColors);
    GifBytesTestUtil.writeFakeImageData(buffer, 2);

    parser.setData(buffer.array());
    GifHeader header = parser.parseHeader();
    assertEquals(1, header.width);
    assertEquals(1, header.height);
    assertEquals(1, header.frameCount);
    assertNotNull(header.frames.get(0));

    GifFrame frame = header.frames.get(0);
    assertNotNull(frame.lct);
  }

  @Test
  public void canParseMultipleFrames() {
    final int lzwMinCodeSize = 2;
    final int expectedFrames = 3;

    final int frameSize = GifBytesTestUtil.IMAGE_DESCRIPTOR_LENGTH + GifBytesTestUtil
        .getImageDataSize();
    ByteBuffer buffer =
        ByteBuffer.allocate(GifBytesTestUtil.HEADER_LENGTH + expectedFrames * frameSize)
            .order(ByteOrder.LITTLE_ENDIAN);

    GifBytesTestUtil.writeHeaderAndLsd(buffer, 1, 1, false, 0);
    for (int i = 0; i < expectedFrames; i++) {
      GifBytesTestUtil.writeImageDescriptor(buffer, 0, 0, 1, 1, false /*hasLct*/, 0 /*numColors*/);
      GifBytesTestUtil.writeFakeImageData(buffer, 2);
    }

    parser.setData(buffer.array());
    GifHeader header = parser.parseHeader();
    assertEquals(expectedFrames, header.frameCount);
    assertEquals(expectedFrames, header.frames.size());
  }

  @Test
  public void isAnimatedMultipleFrames() {
    final int lzwMinCodeSize = 2;
    final int numFrames = 3;

    final int frameSize =
        GifBytesTestUtil.IMAGE_DESCRIPTOR_LENGTH
            + GifBytesTestUtil.getImageDataSize();
    ByteBuffer buffer =
        ByteBuffer.allocate(GifBytesTestUtil.HEADER_LENGTH + numFrames * frameSize)
            .order(ByteOrder.LITTLE_ENDIAN);

    GifBytesTestUtil.writeHeaderAndLsd(buffer, 1, 1, false, 0);
    for (int i = 0; i < numFrames; i++) {
      GifBytesTestUtil.writeImageDescriptor(buffer, 0, 0, 1, 1, false /*hasLct*/, 0 /*numColors*/);
      GifBytesTestUtil.writeFakeImageData(buffer, 2);
    }

    parser.setData(buffer.array());
    assertTrue(parser.isAnimated());
  }

  @Test
  public void isNotAnimatedOneFrame() {
    final int lzwMinCodeSize = 2;

    final int frameSize =
        GifBytesTestUtil.IMAGE_DESCRIPTOR_LENGTH
            + GifBytesTestUtil.getImageDataSize();

    ByteBuffer buffer =
        ByteBuffer.allocate(GifBytesTestUtil.HEADER_LENGTH + frameSize)
            .order(ByteOrder.LITTLE_ENDIAN);

    GifBytesTestUtil.writeHeaderAndLsd(buffer, 1, 1, false, 0);
    GifBytesTestUtil.writeImageDescriptor(buffer, 0, 0, 1, 1, false /*hasLct*/, 0 /*numColors*/);
    GifBytesTestUtil.writeFakeImageData(buffer, 2);

    parser.setData(buffer.array());
    assertFalse(parser.isAnimated());
  }


  @Test
  public void throwsIfParseHeaderCalledBeforeSetData() {
    GifHeaderParser parser = new GifHeaderParser();
    assertThrows(IllegalStateException.class, () -> parser.parseHeader());
  }

  @Test
  public void setDataNullByteArrayIsSafeOnFreshClearedAndReusedParser() {
    GifHeaderParser freshParser = new GifHeaderParser();
    freshParser.setData((byte[]) null);
    assertThrows(IllegalStateException.class, () -> freshParser.parseHeader());

    ByteBuffer buffer =
        ByteBuffer.allocate(
                GifBytesTestUtil.HEADER_LENGTH
                    + GifBytesTestUtil.IMAGE_DESCRIPTOR_LENGTH
                    + GifBytesTestUtil.getImageDataSize()
                    + 1)
            .order(ByteOrder.LITTLE_ENDIAN);
    GifBytesTestUtil.writeHeaderAndLsd(buffer, 1, 1, false, 0);
    GifBytesTestUtil.writeImageDescriptor(buffer, 0, 0, 1, 1, false, 0);
    GifBytesTestUtil.writeFakeImageData(buffer, 2);
    buffer.put((byte) 0x3B);

    GifHeader parsed = freshParser.setData(buffer.array()).parseHeader();
    assertEquals(GifDecoder.STATUS_OK, parsed.status);

    freshParser.setData((byte[]) null);
    assertEquals(GifDecoder.STATUS_OK, parsed.status);
    assertThrows(IllegalStateException.class, () -> freshParser.parseHeader());

    freshParser.clear();
    freshParser.setData((byte[]) null);
    assertThrows(IllegalStateException.class, () -> freshParser.parseHeader());
  }

  @Test
  public void truncatedGlobalColorTableSetsFormatErrorWithoutNpe() {
    ByteBuffer buffer =
        ByteBuffer.allocate(GifBytesTestUtil.HEADER_LENGTH + 5).order(ByteOrder.LITTLE_ENDIAN);
    // gctSize exponent 1 -> 2^(1+1) = 4 colors = 12 bytes, only 5 provided.
    GifBytesTestUtil.writeHeaderAndLsd(buffer, 2, 2, true, 1);
    buffer.put(new byte[] {1, 2, 3, 4, 5});

    GifHeader result = parser.setData(buffer.array()).parseHeader();
    assertEquals(GifDecoder.STATUS_FORMAT_ERROR, result.status);
    assertNull(result.gct);
  }

  @Test
  public void readShortHandlesTruncatedStreamsAndParsesUnsigned16BitFields() {
    // 1. Truncated mid-LSD (after 6-byte magic + 1 byte of width).
    GifHeader truncLsd =
        parser.setData(new byte[] {'G', 'I', 'F', '8', '9', 'a', 0x01}).parseHeader();
    assertEquals(GifDecoder.STATUS_FORMAT_ERROR, truncLsd.status);

    // 2. Truncated mid-GCE delay.
    ByteBuffer truncGce =
        ByteBuffer.allocate(GifBytesTestUtil.HEADER_LENGTH + 5).order(ByteOrder.LITTLE_ENDIAN);
    GifBytesTestUtil.writeHeaderAndLsd(truncGce, 2, 2, false, 0);
    truncGce.put((byte) 0x21).put((byte) 0xF9).put((byte) 0x04).put((byte) 0x00).put((byte) 0x10);
    assertEquals(
        GifDecoder.STATUS_FORMAT_ERROR, parser.setData(truncGce.array()).parseHeader().status);

    // 3. Truncated mid-ImageDescriptor.
    ByteBuffer truncDesc =
        ByteBuffer.allocate(GifBytesTestUtil.HEADER_LENGTH + 4).order(ByteOrder.LITTLE_ENDIAN);
    GifBytesTestUtil.writeHeaderAndLsd(truncDesc, 2, 2, false, 0);
    truncDesc.put((byte) 0x2C).put((byte) 0x01).put((byte) 0x00).put((byte) 0x02);
    assertEquals(
        GifDecoder.STATUS_FORMAT_ERROR, parser.setData(truncDesc.array()).parseHeader().status);

    // 4. Unsigned 16-bit fields >= 32768 must not sign-extend.
    int width = 0x8001; // 32769
    int offsetX = 0x8000; // 32768
    int offsetY = 0x9000; // 36864
    int delayCs = 0x8000; // 32768 centiseconds
    ByteBuffer unsignedBuf =
        ByteBuffer.allocate(
                GifBytesTestUtil.HEADER_LENGTH
                    + GifBytesTestUtil.GRAPHICS_CONTROL_EXTENSION_LENGTH
                    + GifBytesTestUtil.IMAGE_DESCRIPTOR_LENGTH
                    + GifBytesTestUtil.getImageDataSize()
                    + 1)
            .order(ByteOrder.LITTLE_ENDIAN);
    unsignedBuf.put("GIF89a".getBytes());
    unsignedBuf.putShort((short) width);
    unsignedBuf.putShort((short) 1);
    unsignedBuf.put((byte) 0x00);
    unsignedBuf.put((byte) 0x00);
    unsignedBuf.put((byte) 0x00);

    unsignedBuf
        .put((byte) 0x21)
        .put((byte) 0xF9)
        .put((byte) 0x04)
        .put((byte) 0x00)
        .putShort((short) delayCs)
        .put((byte) 0x00)
        .put((byte) 0x00);

    unsignedBuf
        .put((byte) 0x2C)
        .putShort((short) offsetX)
        .putShort((short) offsetY)
        .putShort((short) width)
        .putShort((short) 1)
        .put((byte) 0x00);
    GifBytesTestUtil.writeFakeImageData(unsignedBuf, 2);
    unsignedBuf.put((byte) 0x3B);

    GifHeader unsignedHeader = parser.setData(unsignedBuf.array()).parseHeader();
    assertEquals(GifDecoder.STATUS_OK, unsignedHeader.status);
    assertEquals(width, unsignedHeader.width);
    assertEquals(1, unsignedHeader.height);
    assertEquals(1, unsignedHeader.frameCount);
    GifFrame frame = unsignedHeader.frames.get(0);
    assertEquals(offsetX, frame.ix);
    assertEquals(offsetY, frame.iy);
    assertEquals(width, frame.iw);
    assertEquals(1, frame.ih);
    assertEquals(delayCs * 10, frame.delay);
  }

  @Test
  public void isAnimatedRewindsAndResetsStateAcrossCallsAndGuardsNullData() {
    GifHeaderParser freshParser = new GifHeaderParser();
    assertThrows(IllegalStateException.class, () -> freshParser.isAnimated());

    final int numFrames = 3;
    final int frameSize =
        GifBytesTestUtil.IMAGE_DESCRIPTOR_LENGTH + GifBytesTestUtil.getImageDataSize();
    ByteBuffer multiFrame =
        ByteBuffer.allocate(GifBytesTestUtil.HEADER_LENGTH + numFrames * frameSize + 1)
            .order(ByteOrder.LITTLE_ENDIAN);
    GifBytesTestUtil.writeHeaderAndLsd(multiFrame, 1, 1, false, 0);
    for (int i = 0; i < numFrames; i++) {
      GifBytesTestUtil.writeImageDescriptor(multiFrame, 0, 0, 1, 1, false, 0);
      GifBytesTestUtil.writeFakeImageData(multiFrame, 2);
    }
    multiFrame.put((byte) 0x3B);

    parser.setData(multiFrame.array());
    GifHeader header = parser.parseHeader();
    assertEquals(numFrames, header.frameCount);
    assertTrue(parser.isAnimated());
    assertTrue(parser.isAnimated());

    ByteBuffer singleFrame =
        ByteBuffer.allocate(GifBytesTestUtil.HEADER_LENGTH + frameSize + 1)
            .order(ByteOrder.LITTLE_ENDIAN);
    GifBytesTestUtil.writeHeaderAndLsd(singleFrame, 1, 1, false, 0);
    GifBytesTestUtil.writeImageDescriptor(singleFrame, 0, 0, 1, 1, false, 0);
    GifBytesTestUtil.writeFakeImageData(singleFrame, 2);
    singleFrame.put((byte) 0x3B);

    parser.setData(singleFrame.array());
    assertFalse(parser.isAnimated());

    parser.clear();
    assertThrows(IllegalStateException.class, () -> parser.isAnimated());
  }

  @Test
  public void shortAndTruncatedExtensionSubBlocksDoNotReadStaleBytes() {
    // First write NETSCAPE2.0 with short 1-byte sub-block {0x01}; must not read stale bytes
    // into loopCount.
    ByteBuffer shortNetscape = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN);
    GifBytesTestUtil.writeHeaderAndLsd(shortNetscape, 1, 1, false, 0);
    shortNetscape.put((byte) 0x21).put((byte) 0xFF);
    shortNetscape.put((byte) 11).put("NETSCAPE2.0".getBytes());
    shortNetscape.put((byte) 1).put((byte) 0x01); // Short sub-block (< 3 bytes)
    shortNetscape.put((byte) 0x00);
    shortNetscape.put((byte) 0x3B);
    byte[] shortNetscapeBytes = new byte[shortNetscape.position()];
    shortNetscape.flip();
    shortNetscape.get(shortNetscapeBytes);

    GifHeader shortHeader = parser.setData(shortNetscapeBytes).parseHeader();
    assertEquals(GifDecoder.STATUS_OK, shortHeader.status);
    assertEquals(GifHeader.NETSCAPE_LOOP_COUNT_DOES_NOT_EXIST, shortHeader.loopCount);

    // Next write short 3-byte application extension after NETSCAPE2.0; must not match stale
    // "NETSCAPE2.0" bytes left in block buffer.
    ByteBuffer shortApp = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN);
    GifBytesTestUtil.writeHeaderAndLsd(shortApp, 1, 1, false, 0);
    shortApp.put((byte) 0x21).put((byte) 0xFF);
    shortApp.put((byte) 3).put(new byte[] {'N', 'E', 'T'});
    shortApp.put((byte) 3).put(new byte[] {1, 7, 0});
    shortApp.put((byte) 0x00);
    shortApp.put((byte) 0x3B);
    byte[] shortAppBytes = new byte[shortApp.position()];
    shortApp.flip();
    shortApp.get(shortAppBytes);

    GifHeader shortAppHeader = parser.setData(shortAppBytes).parseHeader();
    assertEquals(GifDecoder.STATUS_OK, shortAppHeader.status);
    assertEquals(GifHeader.NETSCAPE_LOOP_COUNT_DOES_NOT_EXIST, shortAppHeader.loopCount);

    // Truncated application extension sub-block must set STATUS_FORMAT_ERROR cleanly.
    ByteBuffer truncApp = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN);
    GifBytesTestUtil.writeHeaderAndLsd(truncApp, 1, 1, false, 0);
    truncApp.put((byte) 0x21).put((byte) 0xFF).put((byte) 11).put("NETSC".getBytes());
    byte[] truncAppBytes = new byte[truncApp.position()];
    truncApp.flip();
    truncApp.get(truncAppBytes);

    assertEquals(GifDecoder.STATUS_FORMAT_ERROR, parser.setData(truncAppBytes).parseHeader().status);
  }

  @Test
  public void rejectsNonPositiveAndOversizedDimensionsAndIsolatesFramesWithoutGce() {
    int[][] invalidDims = {
      {0, 10}, {10, 0}, {0, 0}, {32767, 32767}, {0x8000, 0x8000}, {0xFFFF, 0xFFFF}
    };
    for (int[] dims : invalidDims) {
      ByteBuffer buf = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN);
      buf.put("GIF89a".getBytes());
      buf.putShort((short) dims[0]).putShort((short) dims[1]);
      buf.put((byte) 0x00).put((byte) 0x00).put((byte) 0x00);
      GifBytesTestUtil.writeImageDescriptor(buf, 0, 0, 1, 1, false, 0);
      GifBytesTestUtil.writeFakeImageData(buf, 2);
      buf.put((byte) 0x3B);
      byte[] bytes = new byte[buf.position()];
      buf.flip();
      buf.get(bytes);

      GifHeader header = parser.setData(bytes).parseHeader();
      assertEquals(GifDecoder.STATUS_FORMAT_ERROR, header.status);
      assertEquals(0, header.frameCount);
    }

    // Two consecutive image descriptors without GCE must produce distinct GifFrame objects.
    ByteBuffer twoFrames = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN);
    GifBytesTestUtil.writeHeaderAndLsd(twoFrames, 4, 4, false, 0);
    GifBytesTestUtil.writeImageDescriptor(twoFrames, 0, 0, 4, 4, false, 0);
    GifBytesTestUtil.writeFakeImageData(twoFrames, 2);
    GifBytesTestUtil.writeImageDescriptor(twoFrames, 1, 1, 2, 2, false, 0);
    GifBytesTestUtil.writeFakeImageData(twoFrames, 2);
    twoFrames.put((byte) 0x3B);
    byte[] twoFrameBytes = new byte[twoFrames.position()];
    twoFrames.flip();
    twoFrames.get(twoFrameBytes);

    GifHeader multi = parser.setData(twoFrameBytes).parseHeader();
    assertEquals(GifDecoder.STATUS_OK, multi.status);
    assertEquals(2, multi.frameCount);
    assertEquals(4, multi.frames.get(0).iw);
    assertEquals(2, multi.frames.get(1).iw);
    assertEquals(1, multi.frames.get(1).ix);
    assertEquals(1, multi.frames.get(1).iy);
  }
}
