package com.bumptech.glide.util;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.fail;

import com.bumptech.glide.load.engine.bitmap_recycle.ArrayPool;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

@RunWith(JUnit4.class)
public class ByteBufferUtilTest {
  private static final int BUFFER_SIZE = 16384;

  @Test
  public void fromStream_small_direct() throws IOException {
    testFromStream(4, false /* useHeapBuffer */);
  }

  @Test
  public void fromStream_small_heap() throws IOException {
    testFromStream(4, true /* useHeapBuffer */);
  }

  @Test
  public void fromStream_empty_direct() throws IOException {
    testFromStream(0, false /* useHeapBuffer */);
  }

  @Test
  public void fromStream_empty_heap() throws IOException {
    testFromStream(0, true /* useHeapBuffer */);
  }

  @Test
  public void fromStream_bufferAndAHalf_direct() throws IOException {
    testFromStream(BUFFER_SIZE + BUFFER_SIZE / 2, false /* useHeapBuffer */);
  }

  @Test
  public void fromStream_bufferAndAHalf_heap() throws IOException {
    testFromStream(BUFFER_SIZE + BUFFER_SIZE / 2, true /* useHeapBuffer */);
  }

  @Test
  public void fromStream_massive_direct() throws IOException {
    testFromStream(12 * BUFFER_SIZE + 12345, false /* useHeapBuffer */);
  }

  @Test
  public void fromStream_massive_heap() throws IOException {
    testFromStream(12 * BUFFER_SIZE + 12345, true /* useHeapBuffer */);
  }

  private void testFromStream(int dataLength, boolean useHeapBuffer) throws IOException {
    byte[] bytes = createByteData(dataLength);
    InputStream byteStream = new ByteArrayInputStream(bytes);
    ByteBuffer byteBuffer = ByteBufferUtil.fromStream(byteStream, useHeapBuffer);
    assertByteBufferContents(byteBuffer, bytes);
    assertEquals(useHeapBuffer, !byteBuffer.isDirect());
    byteStream.close();
  }

  private byte[] createByteData(int size) {
    byte[] bytes = new byte[size];

    // Put some arbitrary bytes in there.
    for (int i = 0; i < size; i++) {
      bytes[i] = (byte) (i % 4);
    }

    return bytes;
  }

  private void assertByteBufferContents(ByteBuffer buffer, byte[] expectedBytes) {
    assertEquals(expectedBytes.length, buffer.limit());
    for (int i = 0; i < expectedBytes.length; i++) {
      assertEquals(expectedBytes[i], buffer.get(i));
    }
  }

  @Test
  public void fromStream_exceptionDuringRead_recyclesBuffers() {
    FakeArrayPool pool = new FakeArrayPool();
    InputStream stream =
        new InputStream() {
          int readCount = 0;

          @Override
          public int read() throws IOException {
            throw new IOException("Failed!");
          }

          @Override
          public int read(byte[] b, int off, int len) throws IOException {
            readCount++;
            if (readCount > 1) {
              throw new IOException("Failed on second read!");
            }
            return len;
          }
        };

    try {
      ByteBufferUtil.fromStream(stream, /* useHeapBuffer= */ true, pool);
      fail("Expected IOException");
    } catch (IOException e) {
      // expected
    }

    assertEquals(pool.getCalls, pool.putCalls);
    assertEquals(2, pool.getCalls);
  }

  @Test
  public void toStream_outputStream_heapBuffer_writesExactBytesAndAdvancesPosition()
      throws IOException {
    byte[] data = createByteData(64);
    ByteBuffer buffer = ByteBuffer.wrap(data);
    ByteArrayOutputStream out = new ByteArrayOutputStream();

    ByteBufferUtil.toStream(buffer, out);

    assertArrayEquals(data, out.toByteArray());
    assertEquals(buffer.limit(), buffer.position());
    assertEquals(0, buffer.remaining());
  }

  @Test
  public void toStream_outputStream_positionedHeapBuffer_writesRemainingOnly()
      throws IOException {
    byte[] data = new byte[] {0, 1, 2, 3, 4, 5, 6, 7, 8, 9};
    ByteBuffer buffer = ByteBuffer.wrap(data, 3, 5);
    ByteArrayOutputStream out = new ByteArrayOutputStream();

    ByteBufferUtil.toStream(buffer, out);

    assertArrayEquals(new byte[] {3, 4, 5, 6, 7}, out.toByteArray());
    assertEquals(8, buffer.position());
  }

  @Test
  public void toStream_outputStream_slicedHeapBuffer_writesExactSliceAndHandlesEndOfBackingArray()
      throws IOException {
    byte[] backing = new byte[] {10, 11, 12, 13, 14, 15, 16, 17, 18, 19};

    // Slice ending at backing.length (arrayOffset=6, limit=4) used to fail with IOOBE.
    ByteBuffer tailSlice = ByteBuffer.wrap(backing, 6, 4).slice();
    ByteArrayOutputStream tailOut = new ByteArrayOutputStream();
    ByteBufferUtil.toStream(tailSlice, tailOut);
    assertArrayEquals(new byte[] {16, 17, 18, 19}, tailOut.toByteArray());
    assertEquals(4, tailSlice.position());

    // Slice in the middle of backing array used to write trailing garbage past slice limit.
    ByteBuffer middleSlice = ByteBuffer.wrap(backing, 2, 5).slice();
    ByteArrayOutputStream middleOut = new ByteArrayOutputStream();
    ByteBufferUtil.toStream(middleSlice, middleOut);
    assertArrayEquals(new byte[] {12, 13, 14, 15, 16}, middleOut.toByteArray());
    assertEquals(5, middleSlice.position());

    // Sliced and positioned heap buffer.
    ByteBuffer positionedSlice = ByteBuffer.wrap(backing, 2, 6).slice();
    positionedSlice.position(2);
    positionedSlice.limit(5);
    ByteArrayOutputStream positionedOut = new ByteArrayOutputStream();
    ByteBufferUtil.toStream(positionedSlice, positionedOut);
    assertArrayEquals(new byte[] {14, 15, 16}, positionedOut.toByteArray());
    assertEquals(5, positionedSlice.position());
  }

  @Test
  public void toStream_outputStream_readOnlyAndDirectBuffers_writesRemainingAndAdvancesPosition()
      throws IOException {
    byte[] largeData = createByteData(2 * BUFFER_SIZE + 123);

    ByteBuffer readOnlyHeap = ByteBuffer.wrap(largeData).asReadOnlyBuffer();
    readOnlyHeap.position(100);
    readOnlyHeap.limit(BUFFER_SIZE + 50);
    ByteArrayOutputStream roOut = new ByteArrayOutputStream();
    ByteBufferUtil.toStream(readOnlyHeap, roOut);
    assertArrayEquals(
        Arrays.copyOfRange(largeData, 100, BUFFER_SIZE + 50), roOut.toByteArray());
    assertEquals(BUFFER_SIZE + 50, readOnlyHeap.position());

    ByteBuffer direct = ByteBuffer.allocateDirect(largeData.length);
    direct.put(largeData);
    direct.flip();
    direct.position(17);
    ByteBuffer slicedDirect = direct.slice();
    slicedDirect.position(3);
    ByteArrayOutputStream directOut = new ByteArrayOutputStream();
    ByteBufferUtil.toStream(slicedDirect, directOut);
    assertArrayEquals(Arrays.copyOfRange(largeData, 20, largeData.length), directOut.toByteArray());
    assertEquals(slicedDirect.limit(), slicedDirect.position());
  }

  @Test
  public void toStream_outputStream_emptyAndExhaustedBuffers_writesNothing() throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();

    ByteBufferUtil.toStream(ByteBuffer.allocate(0), out);
    ByteBufferUtil.toStream(ByteBuffer.allocateDirect(0), out);

    ByteBuffer exhaustedHeap = ByteBuffer.wrap(new byte[] {1, 2, 3});
    exhaustedHeap.position(3);
    ByteBufferUtil.toStream(exhaustedHeap, out);

    ByteBuffer exhaustedDirect = ByteBuffer.allocateDirect(4);
    exhaustedDirect.position(4);
    ByteBufferUtil.toStream(exhaustedDirect, out);

    assertEquals(0, out.size());
  }

  @Test
  public void toStream_outputStream_exceptionDuringDirectWrite_keepsPooledBufferUsable()
      throws IOException {
    ByteBuffer failingInput = ByteBuffer.allocateDirect(8);
    failingInput.put(new byte[] {1, 2, 3, 4, 5, 6, 7, 8}).flip();
    OutputStream failingOut =
        new OutputStream() {
          @Override
          public void write(int b) throws IOException {
            throw new IOException("disk full");
          }

          @Override
          public void write(byte[] b, int off, int len) throws IOException {
            throw new IOException("disk full");
          }
        };

    assertThrows(IOException.class, () -> ByteBufferUtil.toStream(failingInput, failingOut));

    ByteBuffer goodInput = ByteBuffer.allocateDirect(4);
    goodInput.put(new byte[] {9, 10, 11, 12}).flip();
    ByteArrayOutputStream goodOut = new ByteArrayOutputStream();
    ByteBufferUtil.toStream(goodInput, goodOut);
    assertArrayEquals(new byte[] {9, 10, 11, 12}, goodOut.toByteArray());
  }

  @Test
  public void toBytes_slicedAndWholeBuffers_returnsExpectedBytesWithoutMutatingPosition() {
    byte[] backing = new byte[] {1, 2, 3, 4, 5, 6};
    ByteBuffer whole = ByteBuffer.wrap(backing);
    whole.position(2);
    assertArrayEquals(backing, ByteBufferUtil.toBytes(whole));
    assertEquals(2, whole.position());

    ByteBuffer sliced = ByteBuffer.wrap(backing, 2, 3).slice();
    sliced.position(1);
    assertArrayEquals(new byte[] {3, 4, 5}, ByteBufferUtil.toBytes(sliced));
    assertEquals(1, sliced.position());
  }

  @Test
  public void toStream_inputStream_skipAtEof_returnsZero() throws IOException {
    byte[] data = new byte[] {1, 2, 3, 4};
    ByteBuffer[] buffers =
        new ByteBuffer[] {
          ByteBuffer.wrap(data),
          (ByteBuffer) ByteBuffer.allocateDirect(data.length).put(data).flip(),
        };
    for (ByteBuffer buffer : buffers) {
      InputStream stream = ByteBufferUtil.toStream(buffer);
      assertEquals(4L, stream.skip(4));
      assertEquals(0, stream.available());
      assertEquals(-1, stream.read());
      assertEquals(0L, stream.skip(1));
      assertEquals(0L, stream.skip(100));
      assertEquals(0L, stream.skip(Long.MAX_VALUE));
    }
  }

  @Test
  public void toStream_inputStream_skipZeroAndNegative_returnsZeroWithoutMovingPosition()
      throws IOException {
    byte[] data = new byte[] {10, 20, 30, 40, 50};
    ByteBuffer buffer = ByteBuffer.wrap(data);
    InputStream stream = ByteBufferUtil.toStream(buffer);

    assertEquals(0L, stream.skip(0));
    assertEquals(0L, stream.skip(-1));
    assertEquals(0L, stream.skip(-100));
    assertEquals(0L, stream.skip(Long.MIN_VALUE));
    assertEquals(0, buffer.position());
    assertEquals(10, stream.read());

    assertEquals(0L, stream.skip(0));
    assertEquals(0L, stream.skip(-1));
    assertEquals(0L, stream.skip(-10));
    assertEquals(0L, stream.skip(Long.MIN_VALUE));
    assertEquals(1, buffer.position());
    assertEquals(20, stream.read());
  }

  @Test
  public void toStream_inputStream_skipPositiveAndMarkReset_behavesConsistently()
      throws IOException {
    byte[] data = new byte[] {0, 1, 2, 3, 4, 5, (byte) 0xFF};
    InputStream stream = ByteBufferUtil.toStream(ByteBuffer.wrap(data));

    assertEquals(2L, stream.skip(2));
    stream.mark(10);
    assertEquals(2, stream.read());
    assertEquals(3L, stream.skip(3));
    assertEquals(0xFF, stream.read());
    assertEquals(0L, stream.skip(10));

    stream.reset();
    assertEquals(5L, stream.skip(Long.MAX_VALUE));
    assertEquals(0, stream.available());
    assertEquals(0L, stream.skip(5));
  }

  @Test
  public void toStream_inputStream_readArrayZeroAndBounds_matchesInputStreamContract()
      throws IOException {
    byte[] data = new byte[] {1, 2, 3};
    InputStream stream = ByteBufferUtil.toStream(ByteBuffer.wrap(data));
    byte[] dest = new byte[4];

    assertEquals(0, stream.read(dest, 0, 0));
    assertEquals(0, stream.read(dest, dest.length, 0));
    assertEquals(3, stream.read(dest, 0, 4));
    assertArrayEquals(new byte[] {1, 2, 3, 0}, dest);

    // At EOF, zero-length read still returns 0 and non-zero returns -1.
    assertEquals(0, stream.read(dest, 0, 0));
    assertEquals(-1, stream.read(dest, 0, 1));

    assertThrows(IndexOutOfBoundsException.class, () -> stream.read(dest, -1, 1));
    assertThrows(IndexOutOfBoundsException.class, () -> stream.read(dest, 0, -1));
    assertThrows(IndexOutOfBoundsException.class, () -> stream.read(dest, 3, 2));
    assertThrows(IndexOutOfBoundsException.class, () -> stream.read(dest, 5, 0));
  }

  private static class FakeArrayPool implements ArrayPool {
    int getCalls = 0;
    int putCalls = 0;

    @Override
    public <T> void put(T array) {
      putCalls++;
    }

    @Deprecated
    @Override
    public <T> void put(T array, Class<T> arrayClass) {
      put(array);
    }

    @SuppressWarnings("unchecked")
    @Override
    public <T> T get(int size, Class<T> arrayClass) {
      getCalls++;
      if (arrayClass.equals(byte[].class)) {
        return (T) new byte[size];
      }
      throw new IllegalArgumentException();
    }

    @Override
    public <T> T getExact(int size, Class<T> arrayClass) {
      return get(size, arrayClass);
    }

    @Override
    public void clearMemory() {}

    @Override
    public void trimMemory(int level) {}
  }
}
