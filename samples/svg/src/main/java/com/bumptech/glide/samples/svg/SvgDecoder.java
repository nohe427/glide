package com.bumptech.glide.samples.svg;

import static com.bumptech.glide.request.target.Target.SIZE_ORIGINAL;

import android.graphics.RectF;
import androidx.annotation.NonNull;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.ResourceDecoder;
import com.bumptech.glide.load.engine.Resource;
import com.bumptech.glide.load.resource.SimpleResource;
import com.caverock.androidsvg.SVG;
import com.caverock.androidsvg.SVGParseException;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.zip.GZIPInputStream;

/** Decodes an SVG internal representation from an {@link InputStream}. */
public class SvgDecoder implements ResourceDecoder<InputStream, SVG> {
  static final int MAX_DIMENSION = 4096;
  static final long MAX_PIXELS = 4096L * 2048L;
  static final int DEFAULT_FALLBACK_DIMENSION = 512;

  private static final int MAX_PROLOG_BYTES = 16 * 1024;
  private static final int SNIFF_CHUNK_SIZE = 256;
  private static final int SNIFF_MARK_LIMIT = MAX_PROLOG_BYTES + 2048;
  private static final int FALLBACK_BUFFER_SIZE = 8192;
  private static final int LIMIT_EXCEEDED = -2;
  private static final int GZIP_MAGIC_0 = 0x1F;
  private static final int GZIP_MAGIC_1 = 0x8B;
  private static final int UTF8_BOM_0 = 0xEF;
  private static final int UTF8_BOM_1 = 0xBB;
  private static final int UTF8_BOM_2 = 0xBF;

  private enum SniffResult {
    VALID_SVG,
    NOT_SVG,
    DISALLOWED_DECLARATION
  }

  @Override
  public boolean handles(@NonNull InputStream source, @NonNull Options options) {
    if (!source.markSupported()) {
      return true;
    }
    try {
      return sniffAndRewind(source) == SniffResult.VALID_SVG;
    } catch (IOException ex) {
      return false;
    }
  }

  @Override
  public Resource<SVG> decode(
      @NonNull InputStream source, int width, int height, @NonNull Options options)
      throws IOException {
    final InputStream parseSource;
    if (source.markSupported()) {
      SniffResult sniffResult = sniffAndRewind(source);
      ensureValidSvgProlog(sniffResult);
      parseSource = new NonClosingInputStream(source);
    } else {
      InputStream buffered =
          new BufferedInputStream(new NonClosingInputStream(source), FALLBACK_BUFFER_SIZE);
      SniffResult sniffResult = sniffAndRewind(buffered);
      ensureValidSvgProlog(sniffResult);
      parseSource = buffered;
    }

    try {
      SVG svg = SVG.getFromInputStream(parseSource);
      if (svg == null) {
        throw new IOException("Cannot load SVG from stream");
      }
      float docWidth = svg.getDocumentWidth();
      float docHeight = svg.getDocumentHeight();
      RectF viewBox = svg.getDocumentViewBox();
      if (viewBox == null && isPositiveFinite(docWidth) && isPositiveFinite(docHeight)) {
        svg.setDocumentViewBox(0f, 0f, docWidth, docHeight);
        viewBox = svg.getDocumentViewBox();
      }

      double intrinsicWidth =
          resolveIntrinsicDimension(docWidth, viewBox != null ? viewBox.width() : -1f);
      double intrinsicHeight =
          resolveIntrinsicDimension(docHeight, viewBox != null ? viewBox.height() : -1f);

      long resolved;
      if (isPositiveFinite(intrinsicWidth) && isPositiveFinite(intrinsicHeight)) {
        resolved = resolveDimensions(intrinsicWidth, intrinsicHeight, width, height);
      } else {
        resolved = resolvePartialOrPercentageDimensions(svg, width, height);
      }
      svg.setDocumentWidth(unpackWidth(resolved));
      svg.setDocumentHeight(unpackHeight(resolved));
      return new SimpleResource<>(svg);
    } catch (SVGParseException | IllegalArgumentException ex) {
      throw new IOException("Cannot load SVG from stream", ex);
    }
  }

  private static void ensureValidSvgProlog(SniffResult sniffResult) throws IOException {
    if (sniffResult == SniffResult.DISALLOWED_DECLARATION) {
      throw new IOException("SVG DOCTYPE and ENTITY declarations are not allowed");
    }
    if (sniffResult != SniffResult.VALID_SVG) {
      throw new IOException("Input does not contain a valid SVG root element");
    }
  }

  private static SniffResult sniffAndRewind(InputStream source) throws IOException {
    source.mark(SNIFF_MARK_LIMIT);
    Throwable primaryFailure = null;
    try {
      return sniffSvgProlog(source, /* allowGzip= */ true);
    } catch (IOException | RuntimeException ex) {
      primaryFailure = ex;
      throw ex;
    } finally {
      if (primaryFailure == null) {
        source.reset();
      } else {
        try {
          source.reset();
        } catch (IOException suppressed) {
          primaryFailure.addSuppressed(suppressed);
        }
      }
    }
  }

  private static SniffResult sniffSvgProlog(InputStream stream, boolean allowGzip)
      throws IOException {
    int b0 = stream.read();
    if (b0 == -1) {
      return SniffResult.NOT_SVG;
    }

    if (b0 == GZIP_MAGIC_0) {
      int b1 = stream.read();
      if (b1 == GZIP_MAGIC_1 && allowGzip) {
        stream.reset();
        try (GZIPInputStream gzip = new GZIPInputStream(new NonClosingInputStream(stream))) {
          return sniffSvgProlog(gzip, /* allowGzip= */ false);
        }
      }
      return SniffResult.NOT_SVG;
    }

    if (b0 != '<' && b0 != UTF8_BOM_0 && !isXmlWhitespace(b0)) {
      return SniffResult.NOT_SVG;
    }

    PrologReader reader = new PrologReader(stream, b0);
    int b = reader.nextByte();
    if (b == UTF8_BOM_0) {
      int b1 = reader.nextByte();
      int b2 = reader.nextByte();
      if (b1 != UTF8_BOM_1 || b2 != UTF8_BOM_2) {
        return SniffResult.NOT_SVG;
      }
      b = reader.nextByte();
    }

    while (b >= 0) {
      while (isXmlWhitespace(b)) {
        b = reader.nextByte();
      }
      if (b != '<') {
        return SniffResult.NOT_SVG;
      }
      b = reader.nextByte();
      if (b < 0) {
        return SniffResult.NOT_SVG;
      }

      if (b == '?') {
        boolean prevQuestion = false;
        while (true) {
          b = reader.nextByte();
          if (b < 0) {
            return SniffResult.NOT_SVG;
          }
          if (prevQuestion && b == '>') {
            break;
          }
          prevQuestion = b == '?';
        }
        b = reader.nextByte();
      } else if (b == '!') {
        int b1 = reader.nextByte();
        int b2 = reader.nextByte();
        if (b1 < 0 || b2 < 0) {
          return b1 == LIMIT_EXCEEDED || b2 == LIMIT_EXCEEDED
              ? SniffResult.NOT_SVG
              : SniffResult.DISALLOWED_DECLARATION;
        }
        if (b1 != '-' || b2 != '-') {
          return SniffResult.DISALLOWED_DECLARATION;
        }
        int dashes = 0;
        while (true) {
          b = reader.nextByte();
          if (b < 0) {
            return SniffResult.NOT_SVG;
          }
          if (b == '-') {
            dashes++;
          } else if (b == '>' && dashes >= 2) {
            break;
          } else {
            dashes = 0;
          }
        }
        b = reader.nextByte();
      } else if (b == 's') {
        int b1 = reader.nextByte();
        int b2 = reader.nextByte();
        int b3 = reader.nextByte();
        if (b1 != 'v' || b2 != 'g') {
          return SniffResult.NOT_SVG;
        }
        if (isSvgTagDelimiter(b3)) {
          return SniffResult.VALID_SVG;
        }
        if (b3 == ':') {
          int b4 = reader.nextByte();
          int b5 = reader.nextByte();
          int b6 = reader.nextByte();
          int b7 = reader.nextByte();
          if (b4 == 's' && b5 == 'v' && b6 == 'g' && isSvgTagDelimiter(b7)) {
            return SniffResult.VALID_SVG;
          }
        }
        return SniffResult.NOT_SVG;
      } else {
        return SniffResult.NOT_SVG;
      }
    }
    return SniffResult.NOT_SVG;
  }

  private static boolean isXmlWhitespace(int b) {
    return b == ' ' || b == '\t' || b == '\n' || b == '\r';
  }

  private static boolean isSvgTagDelimiter(int b) {
    return isXmlWhitespace(b) || b == '>' || b == '/';
  }

  private static double resolveIntrinsicDimension(float docDimension, float viewBoxDimension) {
    if (isPositiveFinite(docDimension)) {
      return docDimension;
    }
    if (isPositiveFinite(viewBoxDimension)) {
      return viewBoxDimension;
    }
    return -1d;
  }

  private static long resolveDimensions(
      double srcWidth, double srcHeight, int requestedWidth, int requestedHeight) {
    boolean hasWidth = hasConcreteTargetDimension(requestedWidth);
    boolean hasHeight = hasConcreteTargetDimension(requestedHeight);
    if (!hasWidth && !hasHeight) {
      return capDimensions(srcWidth, srcHeight);
    }
    if (hasWidth && !hasHeight) {
      double scale = requestedWidth / srcWidth;
      return capDimensions(requestedWidth, srcHeight * scale);
    }
    if (!hasWidth) {
      double scale = requestedHeight / srcHeight;
      return capDimensions(srcWidth * scale, requestedHeight);
    }
    double widthScale = requestedWidth / srcWidth;
    double heightScale = requestedHeight / srcHeight;
    if (widthScale <= heightScale) {
      double fittedHeight = Math.min(requestedHeight, srcHeight * widthScale);
      return capDimensions(requestedWidth, fittedHeight);
    }
    double fittedWidth = Math.min(requestedWidth, srcWidth * heightScale);
    return capDimensions(fittedWidth, requestedHeight);
  }

  private static long resolvePartialOrPercentageDimensions(
      SVG svg, int requestedWidth, int requestedHeight) {
    boolean hasWidth = hasConcreteTargetDimension(requestedWidth);
    boolean hasHeight = hasConcreteTargetDimension(requestedHeight);
    if (hasWidth && hasHeight) {
      return capDimensions(requestedWidth, requestedHeight);
    }
    if (hasWidth) {
      svg.setDocumentWidth(requestedWidth);
      float updatedWidth = svg.getDocumentWidth();
      float updatedHeight = svg.getDocumentHeight();
      if (isPositiveFinite(updatedWidth) && isPositiveFinite(updatedHeight)) {
        return capDimensions(updatedWidth, updatedHeight);
      }
      return capDimensions(requestedWidth, requestedWidth);
    }
    if (hasHeight) {
      svg.setDocumentHeight(requestedHeight);
      float updatedWidth = svg.getDocumentWidth();
      float updatedHeight = svg.getDocumentHeight();
      if (isPositiveFinite(updatedWidth) && isPositiveFinite(updatedHeight)) {
        return capDimensions(updatedWidth, updatedHeight);
      }
      return capDimensions(requestedHeight, requestedHeight);
    }
    return packDimensions(DEFAULT_FALLBACK_DIMENSION, DEFAULT_FALLBACK_DIMENSION);
  }

  static long capDimensions(double width, double height) {
    double scaledWidth = width;
    double scaledHeight = height;
    if (scaledWidth > MAX_DIMENSION || scaledHeight > MAX_DIMENSION) {
      double edgeScale = Math.min(MAX_DIMENSION / scaledWidth, MAX_DIMENSION / scaledHeight);
      scaledWidth *= edgeScale;
      scaledHeight *= edgeScale;
    }
    double pixelCount = scaledWidth * scaledHeight;
    if (pixelCount > MAX_PIXELS) {
      double pixelScale = Math.sqrt(MAX_PIXELS / pixelCount);
      scaledWidth *= pixelScale;
      scaledHeight *= pixelScale;
    }
    int cappedWidth = clampRoundedPositive(scaledWidth, MAX_DIMENSION);
    int cappedHeight = clampRoundedPositive(scaledHeight, MAX_DIMENSION);
    if ((long) cappedWidth * cappedHeight > MAX_PIXELS) {
      if (cappedWidth >= cappedHeight) {
        cappedWidth = Math.max(1, (int) (MAX_PIXELS / cappedHeight));
      } else {
        cappedHeight = Math.max(1, (int) (MAX_PIXELS / cappedWidth));
      }
    }
    return packDimensions(cappedWidth, cappedHeight);
  }

  static long packDimensions(int width, int height) {
    return (((long) width) << 32) | (height & 0xFFFFFFFFL);
  }

  static int unpackWidth(long packed) {
    return (int) (packed >>> 32);
  }

  static int unpackHeight(long packed) {
    return (int) packed;
  }

  private static boolean hasConcreteTargetDimension(int dimension) {
    return dimension != SIZE_ORIGINAL && dimension > 0;
  }

  private static int clampRoundedPositive(double value, int maxValue) {
    long rounded = Math.round(value);
    if (rounded < 1L) {
      return 1;
    }
    if (rounded > maxValue) {
      return maxValue;
    }
    return (int) rounded;
  }

  private static boolean isPositiveFinite(double value) {
    return value > 0d && !Double.isNaN(value) && !Double.isInfinite(value);
  }

  private static final class PrologReader {
    private final InputStream stream;
    private final byte[] buf = new byte[SNIFF_CHUNK_SIZE];
    private int pos;
    private int len;
    private int totalRead;

    PrologReader(InputStream stream, int firstByte) throws IOException {
      this.stream = stream;
      this.buf[0] = (byte) firstByte;
      int read = stream.read(buf, 1, buf.length - 1);
      this.len = 1 + Math.max(0, read);
    }

    int nextByte() throws IOException {
      if (totalRead >= MAX_PROLOG_BYTES) {
        return LIMIT_EXCEEDED;
      }
      if (pos >= len) {
        int read = stream.read(buf, 0, buf.length);
        if (read < 0) {
          return -1;
        }
        if (read == 0) {
          int single = stream.read();
          if (single < 0) {
            return -1;
          }
          totalRead++;
          return single;
        }
        pos = 0;
        len = read;
      }
      totalRead++;
      return buf[pos++] & 0xFF;
    }
  }

  private static final class NonClosingInputStream extends InputStream {
    private final InputStream delegate;

    NonClosingInputStream(@NonNull InputStream delegate) {
      this.delegate = delegate;
    }

    @Override
    public int read() throws IOException {
      return delegate.read();
    }

    @Override
    public int read(@NonNull byte[] b) throws IOException {
      return delegate.read(b, 0, b.length);
    }

    @Override
    public int read(@NonNull byte[] b, int off, int len) throws IOException {
      return delegate.read(b, off, len);
    }

    @Override
    public long skip(long n) throws IOException {
      return delegate.skip(n);
    }

    @Override
    public int available() throws IOException {
      return delegate.available();
    }

    @Override
    public void mark(int readlimit) {
      delegate.mark(readlimit);
    }

    @Override
    public void reset() throws IOException {
      delegate.reset();
    }

    @Override
    public boolean markSupported() {
      return delegate.markSupported();
    }

    @Override
    public void close() {
      // Caller owns the underlying stream (e.g., Glide's RecyclableBufferedInputStream).
    }
  }
}
