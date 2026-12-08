package com.bumptech.glide.util;

import androidx.annotation.NonNull;
import com.bumptech.glide.load.engine.bitmap_recycle.ArrayPool;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/** Utilities for interacting with {@link java.nio.ByteBuffer}s. */
@SuppressWarnings({"unused", "WeakerAccess"}) // Public API
public final class ByteBufferUtil {
  // 16 Kb
  private static final int BUFFER_SIZE = 16384;
  private static final AtomicReference<byte[]> BUFFER_REF = new AtomicReference<>();

  private ByteBufferUtil() {
    // Utility class.
  }

  @NonNull
  public static ByteBuffer fromFile(@NonNull File file) throws IOException {
    RandomAccessFile raf = null;
    FileChannel channel = null;
    try {
      long fileLength = file.length();
      // See #2240.
      if (fileLength > Integer.MAX_VALUE) {
        throw new IOException("File too large to map into memory");
      }
      // See b/67710449.
      if (fileLength == 0) {
        throw new IOException("File unsuitable for memory mapping");
      }

      raf = new RandomAccessFile(file, "r");
      channel = raf.getChannel();
      return channel.map(FileChannel.MapMode.READ_ONLY, 0, fileLength).load();
    } finally {
      if (channel != null) {
        try {
          channel.close();
        } catch (IOException e) {
          // Ignored.
        }
      }
      if (raf != null) {
        try {
          raf.close();
        } catch (IOException e) {
          // Ignored.
        }
      }
    }
  }

  public static void toFile(@NonNull ByteBuffer buffer, @NonNull File file) throws IOException {
    rewind(buffer);
    RandomAccessFile raf = null;
    FileChannel channel = null;
    try {
      raf = new RandomAccessFile(file, "rw");
      channel = raf.getChannel();
      channel.write(buffer);
      channel.force(false /*metadata*/);
      channel.close();
      raf.close();
    } finally {
      if (channel != null) {
        try {
          channel.close();
        } catch (IOException e) {
          // Ignored.
        }
      }
      if (raf != null) {
        try {
          raf.close();
        } catch (IOException e) {
          // Ignored.
        }
      }
    }
  }

  // We check the appropriate offsets, so this is a spurious warning.
  @SuppressWarnings("ByteBufferBackingArray")
  public static void toStream(@NonNull ByteBuffer byteBuffer, @NonNull OutputStream os)
      throws IOException {
    int remaining = byteBuffer.remaining();
    if (remaining == 0) {
      return;
    }
    if (!byteBuffer.isReadOnly() && byteBuffer.hasArray()) {
      int position = byteBuffer.position();
      os.write(byteBuffer.array(), byteBuffer.arrayOffset() + position, remaining);
      byteBuffer.position(position + remaining);
      return;
    }

    byte[] buffer = BUFFER_REF.getAndSet(null);
    if (buffer == null) {
      buffer = new byte[BUFFER_SIZE];
    }
    try {
      while (remaining > 0) {
        int toRead = Math.min(remaining, buffer.length);
        byteBuffer.get(buffer, 0 /*dstOffset*/, toRead /*byteCount*/);
        os.write(buffer, 0, toRead);
        remaining -= toRead;
      }
    } finally {
      BUFFER_REF.set(buffer);
    }
  }

  // We check the appropriate offsets, so this is a spurious warning.
  @SuppressWarnings("ByteBufferBackingArray")
  @NonNull
  public static byte[] toBytes(@NonNull ByteBuffer byteBuffer) {
    final byte[] result;
    if (!byteBuffer.isReadOnly()
        && byteBuffer.hasArray()
        && byteBuffer.arrayOffset() == 0
        && byteBuffer.limit() == byteBuffer.array().length) {
      result = byteBuffer.array();
    } else {
      ByteBuffer toCopy = byteBuffer.asReadOnlyBuffer();
      result = new byte[toCopy.limit()];
      rewind(toCopy);
      toCopy.get(result);
    }
    return result;
  }

  @NonNull
  public static InputStream toStream(@NonNull ByteBuffer buffer) {
    return new ByteBufferStream(buffer);
  }

  @NonNull
  public static ByteBuffer fromStream(@NonNull InputStream stream) throws IOException {
    return fromStream(stream, false /* useHeapBuffer */);
  }

  @NonNull
  public static ByteBuffer fromStream(@NonNull InputStream stream, boolean useHeapBuffer)
      throws IOException {
    ByteArrayOutputStream outStream = new ByteArrayOutputStream(BUFFER_SIZE);

    byte[] buffer = BUFFER_REF.getAndSet(null);
    if (buffer == null) {
      buffer = new byte[BUFFER_SIZE];
    }

    try {
      int n;
      while ((n = stream.read(buffer)) >= 0) {
        outStream.write(buffer, 0, n);
      }
    } finally {
      BUFFER_REF.set(buffer);
    }

    byte[] bytes = outStream.toByteArray();

    if (useHeapBuffer) {
      return ByteBuffer.wrap(bytes);
    } else {
      // Some resource decoders require a direct byte buffer. Prefer allocateDirect() over wrap()
      return rewind(ByteBuffer.allocateDirect(bytes.length).put(bytes));
    }
  }

  /**
   * Creates a {@link ByteBuffer} from an {@link InputStream}, using the provided {@link ArrayPool}
   * to recycle intermediate reading buffers.
   *
   * @param stream The {@link InputStream} to read from.
   * @param useHeapBuffer True to allocate a heap {@link ByteBuffer}, false for a direct {@link
   *     ByteBuffer}.
   * @param arrayPool The {@link ArrayPool} used to pool and recycle temporary byte arrays.
   * @return A {@link ByteBuffer} containing the full contents of the stream.
   * @throws IOException If reading from the stream fails.
   */
  @NonNull
  public static ByteBuffer fromStream(
      @NonNull InputStream stream, boolean useHeapBuffer, @NonNull ArrayPool arrayPool)
      throws IOException {
    List<byte[]> buffers = new ArrayList<>();
    int totalSize = 0;
    byte[] currentBuffer = null;
    boolean success = false;
    try {
      while (true) {
        currentBuffer = arrayPool.get(BUFFER_SIZE, byte[].class);
        int read = 0;
        while (read < BUFFER_SIZE) {
          int count = stream.read(currentBuffer, read, BUFFER_SIZE - read);
          if (count == -1) {
            break;
          }
          read += count;
        }
        if (read == 0) {
          arrayPool.put(currentBuffer);
          currentBuffer = null;
          break;
        }
        buffers.add(currentBuffer);
        currentBuffer = null;
        totalSize += read;
        if (read < BUFFER_SIZE) {
          break;
        }
      }

      ByteBuffer result =
          useHeapBuffer ? ByteBuffer.allocate(totalSize) : ByteBuffer.allocateDirect(totalSize);

      int remaining = totalSize;
      for (byte[] b : buffers) {
        int toPut = Math.min(remaining, BUFFER_SIZE);
        result.put(b, 0, toPut);
        remaining -= toPut;
        arrayPool.put(b);
      }
      buffers.clear();
      success = true;
      return rewind(result);
    } finally {
      if (!success) {
        if (currentBuffer != null) {
          arrayPool.put(currentBuffer);
        }
        for (byte[] b : buffers) {
          arrayPool.put(b);
        }
      }
    }
  }

  public static ByteBuffer rewind(ByteBuffer buffer) {
    return (ByteBuffer) buffer.position(0);
  }

  private static class ByteBufferStream extends InputStream {
    private static final int UNSET = -1;
    @NonNull private final ByteBuffer byteBuffer;
    private int markPos = UNSET;

    ByteBufferStream(@NonNull ByteBuffer byteBuffer) {
      this.byteBuffer = byteBuffer;
    }

    @Override
    public int available() {
      return byteBuffer.remaining();
    }

    @Override
    public int read() {
      if (!byteBuffer.hasRemaining()) {
        return -1;
      }
      return byteBuffer.get() & 0xFF;
    }

    @Override
    public synchronized void mark(int readLimit) {
      markPos = byteBuffer.position();
    }

    @Override
    public boolean markSupported() {
      return true;
    }

    @Override
    public int read(@NonNull byte[] buffer, int byteOffset, int byteCount) {
      if (byteOffset < 0 || byteCount < 0 || byteCount > buffer.length - byteOffset) {
        throw new IndexOutOfBoundsException();
      }
      if (byteCount == 0) {
        return 0;
      }
      int remaining = byteBuffer.remaining();
      if (remaining == 0) {
        return -1;
      }
      int toRead = Math.min(byteCount, remaining);
      byteBuffer.get(buffer, byteOffset, toRead);
      return toRead;
    }

    @Override
    public synchronized void reset() throws IOException {
      if (markPos == UNSET) {
        throw new IOException("Cannot reset to unset mark position");
      }
      // reset() was not implemented correctly in 4.0.4, so we track the mark position ourselves.
      byteBuffer.position(markPos);
    }

    @Override
    public long skip(long byteCount) {
      if (byteCount <= 0) {
        return 0L;
      }
      int remaining = byteBuffer.remaining();
      if (remaining == 0) {
        return 0L;
      }
      int toSkip = (int) Math.min(byteCount, (long) remaining);
      byteBuffer.position(byteBuffer.position() + toSkip);
      return toSkip;
    }
  }
}
