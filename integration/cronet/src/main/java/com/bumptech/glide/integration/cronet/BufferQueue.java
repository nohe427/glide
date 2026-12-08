package com.bumptech.glide.integration.cronet;

import androidx.annotation.GuardedBy;
import androidx.annotation.Nullable;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.atomic.AtomicBoolean;
import org.chromium.net.UrlResponseInfo;

/**
 * A utility for processing response bodies, as one contiguous buffer rather than an asynchronous
 * stream.
 */
final class BufferQueue {
  public static final String CONTENT_LENGTH = "content-length";
  public static final String CONTENT_ENCODING = "content-encoding";
  private static final String CONTENT_LENGTH_TITLE_CASE = "Content-Length";
  private static final String CONTENT_ENCODING_TITLE_CASE = "Content-Encoding";
  private static final String IDENTITY_ENCODING = "identity";
  private static final int DEFAULT_BUFFER_SIZE = 16384;
  private static final int MAX_BUFFER_SIZE = 524288;

  interface BufferAllocator {
    ByteBuffer allocate(int capacity);
  }

  private final Queue<ByteBuffer> buffers;
  private final AtomicBoolean isCoalesced = new AtomicBoolean(false);

  public static Builder builder() {
    return new Builder();
  }

  static DiscardableBuilder discardableBuilder() {
    return new DiscardableBuilder(ByteBuffer::allocateDirect);
  }

  static DiscardableBuilder discardableBuilder(BufferAllocator allocator) {
    return new DiscardableBuilder(allocator);
  }

  /**
   * Use this class during a request, to combine streamed buffers of a response into a single final
   * buffer.
   *
   * <p>For example: {@code @Override public void onResponseStarted(UrlRequest request,
   * UrlResponseInfo info) { request.read(builder.getFirstBuffer(info)); } @Override public void
   * onReadCompleted(UrlRequest request, UrlResponseInfo info, ByteBuffer buffer) {
   * request.read(builder.getNextBuffer(buffer)); } }
   */
  public static final class Builder {
    private ArrayDeque<ByteBuffer> buffers = new ArrayDeque<>();
    private RuntimeException whenClosed;

    private Builder() {}

    /** Returns the next buffer to write data into. */
    public ByteBuffer getNextBuffer(ByteBuffer lastBuffer) {
      if (buffers == null) {
        throw new RuntimeException(whenClosed);
      }
      if (lastBuffer != buffers.peekLast()) {
        buffers.addLast(lastBuffer);
      }
      if (lastBuffer.hasRemaining()) {
        return lastBuffer;
      } else {
        return ByteBuffer.allocateDirect(DEFAULT_BUFFER_SIZE);
      }
    }

    /** Returns a ByteBuffer heuristically sized to hold the whole response body. */
    public ByteBuffer getFirstBuffer(UrlResponseInfo info) {
      // Security note - a malicious server could attempt to exhaust client memory by sending
      // down a Content-Length of a very large size, which we would eagerly allocate without
      // the server having to actually send those bytes. This isn't considered to be an
      // issue, because that same malicious server could use our transparent gzip to force us
      // to allocate 1032 bytes per byte sent by the server.
      return ByteBuffer.allocateDirect(firstBufferSize(info));
    }

    static int firstBufferSize(UrlResponseInfo info) {
      long size = bufferSizeHeuristic(info);
      if (size < 1L) {
        return 1;
      }
      if (size > MAX_BUFFER_SIZE) {
        return MAX_BUFFER_SIZE;
      }
      return (int) size;
    }

    private static long bufferSizeHeuristic(UrlResponseInfo info) {
      final Map<String, List<String>> headers = info.getAllHeaders();
      if (headers == null || headers.isEmpty()) {
        return DEFAULT_BUFFER_SIZE;
      }
      boolean usedTitleCase = false;
      List<String> contentLengthValues = headers.get(CONTENT_LENGTH);
      if (contentLengthValues == null) {
        contentLengthValues = headers.get(CONTENT_LENGTH_TITLE_CASE);
        usedTitleCase = contentLengthValues != null;
      }
      long contentLength = parseContentLength(contentLengthValues);
      if (contentLength < 0L) {
        // No valid content-length. This means we're either being sent a chunked response, the
        // java stack stripped content length because of transparent gzip, or the header is
        // malformed/negative. Fall back to a reasonable guess.
        return DEFAULT_BUFFER_SIZE;
      }
      if (contentLength >= MAX_BUFFER_SIZE) {
        return MAX_BUFFER_SIZE;
      }
      List<String> contentEncodingValues = headers.get(CONTENT_ENCODING);
      if (contentEncodingValues == null && usedTitleCase) {
        contentEncodingValues = headers.get(CONTENT_ENCODING_TITLE_CASE);
      }
      if (isCompressedEncoding(contentEncodingValues)) {
        // We have to guess at the uncompressed size. In the future, consider guessing a
        // compression ratio based on the content-type and content-encoding. For now,
        // assume 2.
        return 2L * contentLength;
      } else {
        // In this case, we know exactly how many bytes we're going to get, so we can
        // size our buffer perfectly. However, we still have to call read() for the last time,
        // even when we know there shouldn't be any more bytes coming. To avoid allocating another
        // buffer for that case, add one more byte than we really need.
        return contentLength + 1L;
      }
    }

    private static long parseContentLength(@Nullable List<String> values) {
      if (values == null || values.isEmpty()) {
        return -1L;
      }
      long first = parseNonNegativeLong(values.get(0));
      if (first < 0L) {
        return -1L;
      }
      for (int i = 1, size = values.size(); i < size; i++) {
        if (parseNonNegativeLong(values.get(i)) != first) {
          return -1L;
        }
      }
      return first;
    }

    private static long parseNonNegativeLong(@Nullable String raw) {
      if (raw == null) {
        return -1L;
      }
      int start = 0;
      int end = raw.length();
      while (start < end && raw.charAt(start) <= ' ') {
        start++;
      }
      while (end > start && raw.charAt(end - 1) <= ' ') {
        end--;
      }
      int len = end - start;
      if (len == 0) {
        return -1L;
      }
      long value = 0L;
      if (len <= 18) {
        for (int i = start; i < end; i++) {
          int digit = raw.charAt(i) - '0';
          if (digit < 0 || digit > 9) {
            return -1L;
          }
          value = value * 10L + digit;
        }
        return value;
      }
      for (int i = start; i < end; i++) {
        int digit = raw.charAt(i) - '0';
        if (digit < 0 || digit > 9 || value > (Long.MAX_VALUE - digit) / 10L) {
          return -1L;
        }
        value = value * 10L + digit;
      }
      return value;
    }

    private static boolean isCompressedEncoding(@Nullable List<String> values) {
      if (values == null || values.isEmpty()) {
        return false;
      }
      if (values.size() == 1) {
        return !isIdentityOrBlank(values.get(0));
      }
      for (int i = 0, size = values.size(); i < size; i++) {
        if (!isIdentityOrBlank(values.get(i))) {
          return true;
        }
      }
      return false;
    }

    private static boolean isIdentityOrBlank(@Nullable String raw) {
      if (raw == null) {
        return true;
      }
      int start = 0;
      int end = raw.length();
      while (start < end && raw.charAt(start) <= ' ') {
        start++;
      }
      while (end > start && raw.charAt(end - 1) <= ' ') {
        end--;
      }
      int len = end - start;
      if (len == 0) {
        return true;
      }
      return len == IDENTITY_ENCODING.length()
          && raw.regionMatches(
              /* ignoreCase= */ true, start, IDENTITY_ENCODING, 0, IDENTITY_ENCODING.length());
    }

    public BufferQueue build() {
      whenClosed = new RuntimeException();
      final ArrayDeque<ByteBuffer> buffers = this.buffers;
      this.buffers = null;
      return new BufferQueue(buffers);
    }
  }

  /** Thread-safe {@link Builder} variant supporting {@link #discard()} and lock-free allocation. */
  static final class DiscardableBuilder {
    private final BufferAllocator allocator;

    @GuardedBy("this")
    @Nullable
    private ArrayDeque<ByteBuffer> buffers = new ArrayDeque<>();

    /** Call site of {@link #build()} on reuse ({@code null} after {@link #discard()}). */
    @GuardedBy("this")
    @Nullable
    private RuntimeException whenClosed;

    private DiscardableBuilder(BufferAllocator allocator) {
      this.allocator = allocator;
    }

    ByteBuffer getFirstBuffer(UrlResponseInfo info) {
      return allocator.allocate(Builder.firstBufferSize(info));
    }

    /**
     * Returns the next buffer to write data into.
     *
     * @throws IllegalStateException if {@link #build()} or {@link #discard()} has already run
     */
    @SuppressWarnings("ReferenceEquality") // Comparing ByteBuffer identity, not contents.
    ByteBuffer getNextBuffer(ByteBuffer lastBuffer) {
      synchronized (this) {
        checkNotClosedLocked();
        if (lastBuffer != buffers.peekLast()) {
          buffers.addLast(lastBuffer);
        }
        if (lastBuffer.hasRemaining()) {
          return lastBuffer;
        }
      }
      ByteBuffer nextBuffer = allocator.allocate(DEFAULT_BUFFER_SIZE);
      synchronized (this) {
        checkNotClosedLocked();
      }
      return nextBuffer;
    }

    /**
     * Verifies that this builder is still open.
     *
     * @throws IllegalStateException if {@link #build()} or {@link #discard()} has already run
     */
    @GuardedBy("this")
    private void checkNotClosedLocked() {
      if (buffers == null) {
        throw new IllegalStateException("Builder already closed", whenClosed);
      }
    }

    /**
     * Builds a {@link BufferQueue} from the queued buffers.
     *
     * @throws IllegalStateException if {@link #build()} or {@link #discard()} has already run
     */
    synchronized BufferQueue build() {
      checkNotClosedLocked();
      ArrayDeque<ByteBuffer> localBuffers = this.buffers;
      // Only capture call site on one-time build(); discard() leaves whenClosed null.
      whenClosed = new RuntimeException();
      this.buffers = null;
      return new BufferQueue(localBuffers);
    }

    /** Discards any queued buffers without coalescing them. */
    synchronized void discard() {
      if (buffers != null) {
        buffers.clear();
        buffers = null;
      }
    }
  }

  private BufferQueue(Queue<ByteBuffer> buffers) {
    this.buffers = buffers;
    for (ByteBuffer buffer : this.buffers) {
      buffer.flip();
    }
  }

  /** Returns the response body as a single contiguous buffer. */
  public ByteBuffer coalesceToBuffer() {
    markCoalesced();
    if (buffers.size() == 0) {
      return ByteBuffer.allocateDirect(0);
    } else if (buffers.size() == 1) {
      return buffers.remove();
    } else {
      int size = 0;
      for (ByteBuffer buffer : buffers) {
        size += buffer.remaining();
      }
      ByteBuffer result = ByteBuffer.allocateDirect(size);
      while (!buffers.isEmpty()) {
        result.put(buffers.remove());
      }
      result.flip();
      return result;
    }
  }

  private void markCoalesced() {
    if (!isCoalesced.compareAndSet(false, true)) {
      throw new IllegalStateException("This BufferQueue has already been consumed");
    }
  }
}
