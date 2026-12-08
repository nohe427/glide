package com.bumptech.glide.load.data;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;

import com.bumptech.glide.load.engine.bitmap_recycle.ArrayPool;
import com.bumptech.glide.load.engine.bitmap_recycle.LruArrayPool;
import com.bumptech.glide.load.resource.bitmap.DefaultImageHeaderParser;
import com.bumptech.glide.testutil.TestResourceUtil;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

@RunWith(JUnit4.class)
public class ExifOrientationStreamTest {
  private ArrayPool byteArrayPool;

  private InputStream openOrientationExample(boolean isLandscape, int item) {
    String filePrefix = isLandscape ? "Landscape" : "Portrait";
    return TestResourceUtil.openResource(getClass(), filePrefix + "_" + item + ".jpg");
  }

  @Before
  public void setUp() {
    byteArrayPool = new LruArrayPool();
  }

  @Test
  public void includesGivenExifOrientation() throws IOException {
    for (int i = 0; i < 8; i++) {
      for (int j = 0; j < 8; j++) {
        InputStream toWrap = openOrientationExample(true /*isLandscape*/, j + 1);
        InputStream wrapped = new ExifOrientationStream(toWrap, i);
        DefaultImageHeaderParser parser = new DefaultImageHeaderParser();
        assertThat(parser.getOrientation(wrapped, byteArrayPool)).isEqualTo(i);

        toWrap = openOrientationExample(false /*isLandscape*/, j + 1);
        wrapped = new ExifOrientationStream(toWrap, i);
        assertThat(parser.getOrientation(wrapped, byteArrayPool)).isEqualTo(i);
      }
    }
  }

  @Test
  public void read_oneByteArrayBuffer_matchesSingleByteRead() throws IOException {
    byte[] payload = createSampleImageBytes(80);
    for (int orientation = 0; orientation <= 8; orientation++) {
      byte[] expected = readAllSingleByte(new ExifOrientationStream(new ByteArrayInputStream(payload), orientation));
      byte[] actual =
          readAllInChunks(
              new ExifOrientationStream(new ByteArrayInputStream(payload), orientation), 1);
      assertThat(actual).isEqualTo(expected);
    }
  }

  @Test
  public void read_variousChunkSizesAndOffsets_matchesSingleByteRead() throws IOException {
    byte[] payload = createSampleImageBytes(120);
    int orientation = 6;
    byte[] expected =
        readAllSingleByte(new ExifOrientationStream(new ByteArrayInputStream(payload), orientation));

    int[] chunkSizes = {1, 2, 3, 5, 17, 29, 30, 31, 32, 64, 256};
    for (int chunkSize : chunkSizes) {
      ExifOrientationStream stream =
          new ExifOrientationStream(new ByteArrayInputStream(payload), orientation);
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      byte[] buffer = new byte[chunkSize + 4];
      int read;
      while (true) {
        Arrays.fill(buffer, (byte) 0x5A);
        read = stream.read(buffer, 2, chunkSize);
        if (read == -1) {
          break;
        }
        assertThat(read).isAtMost(chunkSize);
        assertThat(buffer[0]).isEqualTo((byte) 0x5A);
        assertThat(buffer[1]).isEqualTo((byte) 0x5A);
        for (int i = 2 + read; i < buffer.length; i++) {
          assertThat(buffer[i]).isEqualTo((byte) 0x5A);
        }
        out.write(buffer, 2, read);
      }
      assertThat(out.toByteArray()).isEqualTo(expected);
    }
  }

  @Test
  public void read_zeroByteCountAtAllPositions_returnsZeroWithoutModifyingBuffer()
      throws IOException {
    byte[] payload = createSampleImageBytes(64);
    int orientation = 5;
    byte[] expected =
        readAllSingleByte(new ExifOrientationStream(new ByteArrayInputStream(payload), orientation));

    for (int targetPos = 0; targetPos < expected.length; targetPos++) {
      ExifOrientationStream stream =
          new ExifOrientationStream(new ByteArrayInputStream(payload), orientation);
      byte[] prefix = new byte[targetPos];
      int prefixRead = 0;
      while (prefixRead < targetPos) {
        int n = stream.read(prefix, prefixRead, targetPos - prefixRead);
        assertThat(n).isGreaterThan(0);
        prefixRead += n;
      }

      // Zero-length read with 0-byte buffer.
      assertThat(stream.read(new byte[0], 0, 0)).isEqualTo(0);

      // Zero-length read at byteOffset == buffer.length (critical at ORIENTATION_POSITION=31).
      byte[] tight = new byte[1];
      tight[0] = (byte) 0x7E;
      assertThat(stream.read(tight, 1, 0)).isEqualTo(0);
      assertThat(tight[0]).isEqualTo((byte) 0x7E);

      // Zero-length read into non-empty buffer must not overwrite buffer[0] with orientation.
      assertThat(stream.read(tight, 0, 0)).isEqualTo(0);
      assertThat(tight[0]).isEqualTo((byte) 0x7E);

      // Next byte must still match expected[targetPos].
      assertThat(stream.read()).isEqualTo(expected[targetPos] & 0xFF);
    }
  }

  @Test
  public void read_invalidBounds_throwsIndexOutOfBoundsException() {
    byte[] payload = createSampleImageBytes(64);
    ExifOrientationStream stream =
        new ExifOrientationStream(new ByteArrayInputStream(payload), 3);
    byte[] buf = new byte[8];

    assertThrows(IndexOutOfBoundsException.class, () -> stream.read(buf, -1, 1));
    assertThrows(IndexOutOfBoundsException.class, () -> stream.read(buf, 0, -1));
    assertThrows(IndexOutOfBoundsException.class, () -> stream.read(buf, 5, 4));
    assertThrows(IndexOutOfBoundsException.class, () -> stream.read(buf, 9, 0));
  }

  @Test
  public void read_shortUnderlyingStream_handlesEofCleanly() throws IOException {
    ExifOrientationStream empty =
        new ExifOrientationStream(new ByteArrayInputStream(new byte[0]), 4);
    assertThat(empty.read()).isEqualTo(-1);
    assertThat(empty.read(new byte[1], 0, 1)).isEqualTo(-1);
    assertThat(empty.read(new byte[16], 0, 16)).isEqualTo(-1);

    ExifOrientationStream oneByte =
        new ExifOrientationStream(new ByteArrayInputStream(new byte[] {(byte) 0xFF}), 4);
    byte[] single = new byte[1];
    assertThat(oneByte.read(single, 0, 1)).isEqualTo(1);
    assertThat(single[0]).isEqualTo((byte) 0xFF);
    assertThat(oneByte.read(single, 0, 1)).isEqualTo(-1);
  }

  @Test
  public void skip_acrossHeaderExifSegmentAndTail_matchesReadBytes() throws IOException {
    byte[] payload = createSampleImageBytes(90);
    int orientation = 7;
    byte[] expected =
        readAllSingleByte(new ExifOrientationStream(new ByteArrayInputStream(payload), orientation));

    int[] skipAmounts = {0, 1, 2, 3, 15, 30, 31, 32, 33, 50, 200};
    for (int skipAmount : skipAmounts) {
      ExifOrientationStream stream =
          new ExifOrientationStream(new ByteArrayInputStream(payload), orientation);
      assertThat(stream.skip(-5)).isEqualTo(0L);
      assertThat(stream.skip(0)).isEqualTo(0L);

      long skipped = stream.skip(skipAmount);
      assertThat(skipped).isEqualTo(Math.min(skipAmount, expected.length));
      byte[] remaining = readAllSingleByte(stream);
      assertThat(remaining)
          .isEqualTo(Arrays.copyOfRange(expected, (int) skipped, expected.length));
    }

    ExifOrientationStream empty =
        new ExifOrientationStream(new ByteArrayInputStream(new byte[0]), orientation);
    assertThat(empty.skip(10)).isEqualTo(0L);
  }

  @Test
  public void read_oneByteChunksOnRealSample_preservesExifOrientation() throws IOException {
    InputStream toWrap = openOrientationExample(true /*isLandscape*/, 1);
    byte[] wrappedBytes = readAllInChunks(new ExifOrientationStream(toWrap, 8), 1);
    DefaultImageHeaderParser parser = new DefaultImageHeaderParser();
    assertThat(parser.getOrientation(new ByteArrayInputStream(wrappedBytes), byteArrayPool))
        .isEqualTo(8);
  }

  private static byte[] createSampleImageBytes(int length) {
    byte[] data = new byte[length];
    data[0] = (byte) 0xFF;
    data[1] = (byte) 0xD8;
    for (int i = 2; i < length; i++) {
      data[i] = (byte) (0x80 + (i % 127));
    }
    return data;
  }

  private static byte[] readAllSingleByte(InputStream stream) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    int b;
    while ((b = stream.read()) != -1) {
      out.write(b);
    }
    return out.toByteArray();
  }

  private static byte[] readAllInChunks(InputStream stream, int chunkSize) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    byte[] buf = new byte[chunkSize];
    int n;
    while ((n = stream.read(buf, 0, chunkSize)) != -1) {
      out.write(buf, 0, n);
    }
    return out.toByteArray();
  }
}
