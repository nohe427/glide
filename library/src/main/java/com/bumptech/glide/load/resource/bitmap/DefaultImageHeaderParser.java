package com.bumptech.glide.load.resource.bitmap;

import static com.bumptech.glide.load.ImageHeaderParser.ImageType.ANIMATED_AVIF;
import static com.bumptech.glide.load.ImageHeaderParser.ImageType.ANIMATED_WEBP;
import static com.bumptech.glide.load.ImageHeaderParser.ImageType.AVIF;
import static com.bumptech.glide.load.ImageHeaderParser.ImageType.GIF;
import static com.bumptech.glide.load.ImageHeaderParser.ImageType.HEIF;
import static com.bumptech.glide.load.ImageHeaderParser.ImageType.JPEG;
import static com.bumptech.glide.load.ImageHeaderParser.ImageType.PNG;
import static com.bumptech.glide.load.ImageHeaderParser.ImageType.PNG_A;
import static com.bumptech.glide.load.ImageHeaderParser.ImageType.UNKNOWN;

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

  private static final int GIF_HEADER = 0x474946;
  private static final int PNG_HEADER = 0x89504E47;
  static final int EXIF_MAGIC_NUMBER = 0xFFD8;
  // "MM".
  private static final int MOTOROLA_TIFF_MAGIC_NUMBER = 0x4D4D;
  // "II".
  private static final int INTEL_TIFF_MAGIC_NUMBER = 0x4949;
  private static final String JPEG_EXIF_SEGMENT_PREAMBLE = "Exif\0\0";
  static final byte[] JPEG_EXIF_SEGMENT_PREAMBLE_BYTES =
      JPEG_EXIF_SEGMENT_PREAMBLE.getBytes(Charset.forName("UTF-8"));
  private static final String JPEG_MPF_SEGMENT_PREAMBLE = "MPF";
  static final byte[] JPEG_MPF_SEGMENT_PREAMBLE_BYTES =
      JPEG_MPF_SEGMENT_PREAMBLE.getBytes(Charset.forName("UTF-8"));
  private static final int SEGMENT_SOS = 0xDA;
  private static final int MARKER_EOI = 0xD9;
  static final int SEGMENT_START_ID = 0xFF;
  static final int EXIF_SEGMENT_TYPE = 0xE1;
  static final int APP2_SEGMENT_TYPE = 0xE2;

  // WebP-related.
  private static final int RIFF_HEADER = 0x52494646;
  private static final int WEBP_HEADER = 0x57454250;
  private static final int VP8_HEADER = 0x56503800;
  private static final int VP8_HEADER_MASK = 0xFFFFFF00;
  private static final int VP8_HEADER_TYPE_MASK = 0x000000FF;
  private static final int VP8_HEADER_TYPE_EXTENDED = 0x00000058;
  private static final int VP8_HEADER_TYPE_LOSSLESS = 0x0000004C;
  private static final int WEBP_EXTENDED_ANIMATION_FLAG = 1 << 1;
  private static final int WEBP_EXTENDED_ALPHA_FLAG = 1 << 4;
  private static final int WEBP_LOSSLESS_ALPHA_FLAG = 1 << 3;

  // AVIF / HEIF-related.
  private static final int FTYP_HEADER = 0x66747970;
  private static final int AVIF_BRAND = 0x61766966;
  private static final int AVIS_BRAND = 0x61766973;
  private static final int HEIC_BRAND = 0x68656963;
  private static final int HEIX_BRAND = 0x68656978;
  private static final int HEVC_BRAND = 0x68657663;
  private static final int HEVX_BRAND = 0x68657678;
  private static final int MIF1_BRAND = 0x6d696631;
  private static final int MSF1_BRAND = 0x6d736631;

  private final CoreDefaultImageHeaderParser delegate = new CoreDefaultImageHeaderParser();

  @NonNull
  @Override
  public ImageType getType(@NonNull InputStream is) throws IOException {
    InputStream checked = Preconditions.checkNotNull(is);
    int firstTwo = readUInt16(checked);
    if (firstTwo < 0) {
      return UNKNOWN;
    }
    if (firstTwo == EXIF_MAGIC_NUMBER) {
      return JPEG;
    }
    int third = checked.read();
    if (third < 0) {
      return UNKNOWN;
    }
    int firstThree = (firstTwo << 8) | third;
    if (firstThree == GIF_HEADER) {
      return GIF;
    }
    int fourth = checked.read();
    if (fourth < 0) {
      return UNKNOWN;
    }
    int firstFour = (firstThree << 8) | fourth;
    if (firstFour == PNG_HEADER) {
      skip(checked, 25 - 4);
      int alpha = checked.read();
      return alpha >= 3 ? PNG_A : PNG;
    }
    return firstFour == RIFF_HEADER ? sniffWebp(checked) : sniffFtyp(checked, firstFour);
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
    InputStream checked = Preconditions.checkNotNull(is);
    Preconditions.checkNotNull(byteArrayPool);
    int magicNumber = readUInt16(checked);
    if (magicNumber < 0 || !handles(magicNumber)) {
      return UNKNOWN_ORIENTATION;
    }
    int exifSegmentLength = moveToSegmentAndGetLength(checked, EXIF_SEGMENT_TYPE);
    if (exifSegmentLength <= 0) {
      return UNKNOWN_ORIENTATION;
    }

    // Wrap the single EXIF segment in a synthetic 6-byte JPEG SOI + APP1 header and delegate EXIF/
    // TIFF tag parsing to CoreDefaultImageHeaderParser without duplicating RandomAccessReader.
    byte[] packet = byteArrayPool.get(6 + exifSegmentLength, byte[].class);
    try {
      if (readFully(checked, packet, 6, exifSegmentLength) != exifSegmentLength) {
        return UNKNOWN_ORIENTATION;
      }
      packet[0] = (byte) (EXIF_MAGIC_NUMBER >> 8);
      packet[1] = (byte) EXIF_MAGIC_NUMBER;
      packet[2] = (byte) SEGMENT_START_ID;
      packet[3] = (byte) EXIF_SEGMENT_TYPE;
      int segmentLength = exifSegmentLength + 2;
      packet[4] = (byte) (segmentLength >> 8);
      packet[5] = (byte) segmentLength;
      return delegate.getOrientation(packet, resolveCoreArrayPool(byteArrayPool));
    } finally {
      byteArrayPool.put(packet);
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
    InputStream checked = Preconditions.checkNotNull(is);
    Preconditions.checkNotNull(byteArrayPool);
    if (getType(checked) != JPEG) {
      return false;
    }
    int app2Len = moveToSegmentAndGetLength(checked, APP2_SEGMENT_TYPE);
    while (app2Len > 0) {
      byte[] app2Data = byteArrayPool.get(app2Len, byte[].class);
      boolean matched;
      try {
        if (readFully(checked, app2Data, 0, app2Len) != app2Len) {
          return false;
        }
        matched =
            app2Len > JPEG_MPF_SEGMENT_PREAMBLE_BYTES.length
                && app2Data[0] == 'M'
                && app2Data[1] == 'P'
                && app2Data[2] == 'F';
      } finally {
        byteArrayPool.put(app2Data);
      }
      if (matched) {
        return true;
      }
      app2Len = moveToSegmentAndGetLength(checked, APP2_SEGMENT_TYPE);
    }
    return false;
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

  @NonNull
  private static ImageType sniffWebp(InputStream is) throws IOException {
    skip(is, 4);
    if (readUInt32(is) != WEBP_HEADER) {
      return UNKNOWN;
    }
    long fourthFour = readUInt32(is);
    if (fourthFour < 0 || ((int) fourthFour & VP8_HEADER_MASK) != VP8_HEADER) {
      return UNKNOWN;
    }
    int type = (int) fourthFour & VP8_HEADER_TYPE_MASK;
    if (type == VP8_HEADER_TYPE_EXTENDED) {
      skip(is, 4);
      int flags = is.read();
      if (flags < 0) {
        return UNKNOWN;
      }
      if ((flags & WEBP_EXTENDED_ANIMATION_FLAG) != 0) {
        return ANIMATED_WEBP;
      }
      return (flags & WEBP_EXTENDED_ALPHA_FLAG) != 0 ? ImageType.WEBP_A : ImageType.WEBP;
    }
    if (type == VP8_HEADER_TYPE_LOSSLESS) {
      skip(is, 4);
      int flags = is.read();
      if (flags < 0) {
        return UNKNOWN;
      }
      return (flags & WEBP_LOSSLESS_ALPHA_FLAG) != 0 ? ImageType.WEBP_A : ImageType.WEBP;
    }
    return ImageType.WEBP;
  }

  @NonNull
  private static ImageType sniffFtyp(InputStream is, int boxSize) throws IOException {
    if (readUInt32(is) != FTYP_HEADER) {
      return UNKNOWN;
    }
    long major = readUInt32(is);
    if (major < 0) {
      return UNKNOWN;
    }
    int brand = (int) major;
    if (brand == AVIS_BRAND) {
      return ANIMATED_AVIF;
    }
    boolean avifBrandSeen = brand == AVIF_BRAND;
    boolean heifBrandSeen = isHeifBrand(brand);
    skip(is, 4);
    int sizeRemaining = boxSize - 16;
    if (sizeRemaining % 4 == 0) {
      for (int i = 0; i < 5 && sizeRemaining > 0; ++i, sizeRemaining -= 4) {
        long minor = readUInt32(is);
        if (minor < 0) {
          return UNKNOWN;
        }
        brand = (int) minor;
        if (brand == AVIS_BRAND) {
          return ANIMATED_AVIF;
        }
        if (brand == AVIF_BRAND) {
          avifBrandSeen = true;
        } else if (isHeifBrand(brand)) {
          heifBrandSeen = true;
        }
      }
    }
    if (avifBrandSeen) {
      return AVIF;
    }
    return heifBrandSeen ? HEIF : UNKNOWN;
  }

  private static boolean isHeifBrand(int brand) {
    return brand == HEIC_BRAND
        || brand == HEIX_BRAND
        || brand == HEVC_BRAND
        || brand == HEVX_BRAND
        || brand == MIF1_BRAND
        || brand == MSF1_BRAND;
  }

  private static boolean handles(int imageMagicNumber) {
    return (imageMagicNumber & EXIF_MAGIC_NUMBER) == EXIF_MAGIC_NUMBER
        || imageMagicNumber == MOTOROLA_TIFF_MAGIC_NUMBER
        || imageMagicNumber == INTEL_TIFF_MAGIC_NUMBER;
  }

  private static int moveToSegmentAndGetLength(InputStream is, int requestedSegmentType)
      throws IOException {
    while (true) {
      if (is.read() != SEGMENT_START_ID) {
        return -1;
      }
      int segmentType = is.read();
      if (segmentType < 0 || segmentType == SEGMENT_SOS || segmentType == MARKER_EOI) {
        return -1;
      }
      int segmentLength = readUInt16(is);
      if (segmentLength < 0) {
        return -1;
      }
      int segmentContentsLength = segmentLength - 2;
      if (segmentType != requestedSegmentType) {
        if (skip(is, segmentContentsLength) != segmentContentsLength) {
          return -1;
        }
      } else {
        return segmentContentsLength;
      }
    }
  }

  private static int readUInt16(InputStream is) throws IOException {
    int high = is.read();
    if (high < 0) {
      return -1;
    }
    int low = is.read();
    return low < 0 ? -1 : ((high << 8) | low);
  }

  private static long readUInt32(InputStream is) throws IOException {
    int high = readUInt16(is);
    if (high < 0) {
      return -1L;
    }
    int low = readUInt16(is);
    return low < 0 ? -1L : (((long) high << 16) | low);
  }

  private static int readFully(InputStream is, byte[] buffer, int offset, int byteCount)
      throws IOException {
    int numBytesRead = 0;
    while (numBytesRead < byteCount) {
      int read = is.read(buffer, offset + numBytesRead, byteCount - numBytesRead);
      if (read == -1) {
        break;
      }
      if (read == 0) {
        int nextByte = is.read();
        if (nextByte == -1) {
          break;
        }
        buffer[offset + numBytesRead++] = (byte) nextByte;
      } else {
        numBytesRead += read;
      }
    }
    return numBytesRead;
  }

  private static long skip(InputStream is, long total) throws IOException {
    if (total <= 0) {
      return 0;
    }
    long toSkip = total;
    boolean sawZeroSkip = false;
    byte[] skipScratch = null;
    while (toSkip > 0) {
      long skipped = is.skip(toSkip);
      if (skipped > 0) {
        toSkip -= skipped;
      } else if (!sawZeroSkip || toSkip == 1) {
        // Probe 1 byte first so EOF and transient zero-skip streams avoid allocating a scratch
        // buffer.
        sawZeroSkip = true;
        if (is.read() == -1) {
          break;
        }
        toSkip--;
      } else {
        if (skipScratch == null) {
          skipScratch = allocateSkipScratch(toSkip);
        }
        int toRead = (int) Math.min(toSkip, skipScratch.length);
        int read = is.read(skipScratch, 0, toRead);
        if (read == -1) {
          break;
        }
        if (read == 0) {
          if (is.read() == -1) {
            break;
          }
          toSkip--;
        } else {
          toSkip -= read;
        }
      }
    }
    return total - toSkip;
  }

  private static byte[] allocateSkipScratch(long remaining) {
    return new byte[(int) Math.min(remaining, BUFFER_COPY_CHUNK_SIZE)];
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
