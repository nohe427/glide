package com.bumptech.glide.load.resource.bitmap;

import androidx.annotation.NonNull;
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool;
import com.bumptech.glide.core.load.resource.bitmap.CoreDefaultImageHeaderParser;
import com.bumptech.glide.corebridge.CoreEnumMappers;
import com.bumptech.glide.load.ImageHeaderParser;
import com.bumptech.glide.load.engine.bitmap_recycle.ArrayPool;
import com.bumptech.glide.load.engine.bitmap_recycle.LruArrayPool;
import com.bumptech.glide.util.Preconditions;
import com.bumptech.glide.util.Synthetic;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import okio.Buffer;
import okio.BufferedSource;
import okio.Okio;
import okio.Source;
import okio.Timeout;

/** A class for parsing the exif orientation and other data from an image header. */
public final class DefaultImageHeaderParser implements ImageHeaderParser {
  private static final int FALLBACK_POOL_SIZE_BYTES = 64 * 1024;
  private static final int BUFFER_COPY_CHUNK_SIZE = 4096;

  static final int EXIF_MAGIC_NUMBER = 0xFFD8;
  private static final String JPEG_EXIF_SEGMENT_PREAMBLE = "Exif\0\0";
  static final byte[] JPEG_EXIF_SEGMENT_PREAMBLE_BYTES =
      JPEG_EXIF_SEGMENT_PREAMBLE.getBytes(Charset.forName("UTF-8"));
  private static final String JPEG_MPF_SEGMENT_PREAMBLE = "MPF";
  static final byte[] JPEG_MPF_SEGMENT_PREAMBLE_BYTES =
      JPEG_MPF_SEGMENT_PREAMBLE.getBytes(Charset.forName("UTF-8"));
  static final int SEGMENT_START_ID = 0xFF;
  static final int EXIF_SEGMENT_TYPE = 0xE1;
  static final int APP2_SEGMENT_TYPE = 0xE2;

  private final CoreDefaultImageHeaderParser delegate = new CoreDefaultImageHeaderParser();

  @NonNull
  @Override
  public ImageType getType(@NonNull InputStream is) throws IOException {
    BufferedSource source = unbufferedSource(is);
    try {
      return CoreEnumMappers.fromCore(delegate.getType(source));
    } finally {
      source.getBuffer().clear();
    }
  }

  @NonNull
  @Override
  public ImageType getType(@NonNull ByteBuffer byteBuffer) throws IOException {
    ByteBuffer checked = Preconditions.checkNotNull(byteBuffer);
    if (isWholeBackingArray(checked)) {
      return CoreEnumMappers.fromCore(delegate.getType(backingArray(checked)));
    }
    BufferedSource source = Okio.buffer(new ByteBufferSource(checked));
    try {
      return CoreEnumMappers.fromCore(delegate.getType(source));
    } finally {
      source.getBuffer().clear();
    }
  }

  @Override
  public int getOrientation(@NonNull InputStream is, @NonNull ArrayPool byteArrayPool)
      throws IOException {
    BufferedSource source = unbufferedSource(is);
    try {
      return delegate.getOrientation(source, resolveCoreArrayPool(byteArrayPool));
    } finally {
      source.getBuffer().clear();
    }
  }

  @Override
  public int getOrientation(@NonNull ByteBuffer byteBuffer, @NonNull ArrayPool byteArrayPool)
      throws IOException {
    ByteBuffer checked = Preconditions.checkNotNull(byteBuffer);
    CoreLruArrayPool corePool = resolveCoreArrayPool(byteArrayPool);
    if (isWholeBackingArray(checked)) {
      return delegate.getOrientation(backingArray(checked), corePool);
    }
    BufferedSource source = Okio.buffer(new ByteBufferSource(checked));
    try {
      return delegate.getOrientation(source, corePool);
    } finally {
      source.getBuffer().clear();
    }
  }

  @Override
  public boolean hasJpegMpf(@NonNull InputStream is, @NonNull ArrayPool byteArrayPool)
      throws IOException {
    BufferedSource source = unbufferedSource(is);
    try {
      return delegate.hasJpegMpf(source, resolveCoreArrayPool(byteArrayPool));
    } finally {
      source.getBuffer().clear();
    }
  }

  @Override
  public boolean hasJpegMpf(@NonNull ByteBuffer byteBuffer, @NonNull ArrayPool byteArrayPool)
      throws IOException {
    ByteBuffer checked = Preconditions.checkNotNull(byteBuffer);
    CoreLruArrayPool corePool = resolveCoreArrayPool(byteArrayPool);
    if (isWholeBackingArray(checked)) {
      return delegate.hasJpegMpf(backingArray(checked), corePool);
    }
    BufferedSource source = Okio.buffer(new ByteBufferSource(checked));
    try {
      return delegate.hasJpegMpf(source, corePool);
    } finally {
      source.getBuffer().clear();
    }
  }

  private static boolean isWholeBackingArray(@NonNull ByteBuffer byteBuffer) {
    return byteBuffer.hasArray()
        && byteBuffer.arrayOffset() == 0
        && byteBuffer.position() == 0
        && byteBuffer.limit() == byteBuffer.array().length;
  }

  @SuppressWarnings("ByteBufferBackingArray")
  @NonNull
  private static byte[] backingArray(@NonNull ByteBuffer byteBuffer) {
    return byteBuffer.array();
  }

  @NonNull
  private static BufferedSource unbufferedSource(@NonNull InputStream is) {
    return Okio.buffer(new UnbufferedInputStreamSource(Preconditions.checkNotNull(is)));
  }

  @Synthetic
  static void validateByteCount(long byteCount) {
    if (byteCount < 0L) {
      throw new IllegalArgumentException("byteCount < 0: " + byteCount);
    }
  }

  @NonNull
  private static CoreLruArrayPool resolveCoreArrayPool(@NonNull ArrayPool byteArrayPool) {
    ArrayPool checked = Preconditions.checkNotNull(byteArrayPool);
    if (checked instanceof LruArrayPool) {
      return ((LruArrayPool) checked).getCoreArrayPool();
    }
    return new CoreLruArrayPool(FALLBACK_POOL_SIZE_BYTES);
  }

  private static final class UnbufferedInputStreamSource implements Source {
    private final InputStream inputStream;

    @Synthetic
    UnbufferedInputStreamSource(@NonNull InputStream inputStream) {
      this.inputStream = inputStream;
    }

    @Override
    public long read(@NonNull Buffer sink, long byteCount) throws IOException {
      validateByteCount(byteCount);
      if (byteCount == 0L) {
        return 0L;
      }
      // Okio's RealBufferedSource requests up to Segment.SIZE (8192) bytes per read(); read a
      // single byte per call so we never eagerly buffer unread tail bytes or exceed small
      // InputStream.mark(readLimit) bounds.
      int nextByte = inputStream.read();
      if (nextByte == -1) {
        return -1L;
      }
      sink.writeByte(nextByte);
      return 1L;
    }

    @NonNull
    @Override
    public Timeout timeout() {
      return Timeout.NONE;
    }

    @Override
    public void close() {
      // Caller owns the InputStream lifecycle.
    }
  }

  private static final class ByteBufferSource implements Source {
    private final ByteBuffer buffer;

    @Synthetic
    ByteBufferSource(@NonNull ByteBuffer buffer) {
      this.buffer = buffer.slice();
    }

    @Override
    public long read(@NonNull Buffer sink, long byteCount) {
      validateByteCount(byteCount);
      if (byteCount == 0L) {
        return 0L;
      }
      int remaining = buffer.remaining();
      if (remaining == 0) {
        return -1L;
      }
      int toRead = (int) Math.min(Math.min(byteCount, remaining), BUFFER_COPY_CHUNK_SIZE);
      if (buffer.hasArray()) {
        int offset = buffer.arrayOffset() + buffer.position();
        sink.write(buffer.array(), offset, toRead);
        buffer.position(buffer.position() + toRead);
        return toRead;
      }
      byte[] chunk = new byte[toRead];
      buffer.get(chunk, 0, toRead);
      sink.write(chunk, 0, toRead);
      return toRead;
    }

    @NonNull
    @Override
    public Timeout timeout() {
      return Timeout.NONE;
    }

    @Override
    public void close() {
      // No underlying I/O resource to close.
    }
  }

  // Retained for binary compatibility with Glide 5.0.x (interface member classes are public in
  // bytecode even when the enclosing interface is private).
  @SuppressWarnings({"unused", "PMD.ConstantsInInterface"})
  private interface Reader {
    final class EndOfFileException extends IOException {
      private static final long serialVersionUID = 1L;

      EndOfFileException() {
        super("Unexpectedly reached end of a file");
      }
    }
  }
}
