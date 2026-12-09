package com.bumptech.glide.util;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.when;

import com.bumptech.glide.load.engine.bitmap_recycle.LruArrayPool;
import com.bumptech.glide.load.resource.bitmap.RecyclableBufferedInputStream;
import com.bumptech.glide.testutil.GlideLoggerRule;
import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

@RunWith(JUnit4.class)
public class ContentLengthInputStreamTest {
  @Rule public final GlideLoggerRule glideLoggerRule = new GlideLoggerRule();
  @Mock private InputStream wrapped;

  @Before
  public void setUp() {
    MockitoAnnotations.initMocks(this);
  }

  @Test
  public void available_withZeroReadsAndValidContentLength_returnsContentLength()
      throws IOException {
    int value = 123356;
    InputStream is = ContentLengthInputStream.obtain(wrapped, String.valueOf(value));

    assertThat(is.available()).isEqualTo(value);
  }

  @Test
  public void available_withNullContentLength_returnsWrappedAvailable() throws IOException {
    InputStream is = ContentLengthInputStream.obtain(wrapped, null /*contentLengthHeader*/);
    int expected = 1234;
    when(wrapped.available()).thenReturn(expected);

    assertThat(is.available()).isEqualTo(expected);
  }

  @Test
  public void available_withInvalidContentLength_returnsWrappedAvailable() throws IOException {
    InputStream is = ContentLengthInputStream.obtain(wrapped, "invalid_length");
    int expected = 567;
    when(wrapped.available()).thenReturn(expected);

    assertThat(is.available()).isEqualTo(expected);
  }

  @Test
  public void available_withRead_returnsContentLengthOffsetByRead() throws IOException {
    int contentLength = 999;
    InputStream is = ContentLengthInputStream.obtain(wrapped, String.valueOf(contentLength));
    when(wrapped.read()).thenReturn(1);

    assertThat(is.read()).isEqualTo(1);
    assertThat(is.available()).isEqualTo(contentLength - 1);
  }

  @Test
  public void available_handlesReadValueOfZero() throws IOException {
    int contentLength = 999;
    InputStream is = ContentLengthInputStream.obtain(wrapped, String.valueOf(contentLength));
    when(wrapped.read()).thenReturn(0);

    assertThat(is.read()).isEqualTo(0);
    assertThat(is.available()).isEqualTo(contentLength - 1);
  }

  @Test
  public void available_withReadBytes_returnsContentLengthOffsetByNumberOfBytes()
      throws IOException {
    int contentLength = 678;
    InputStream is = ContentLengthInputStream.obtain(wrapped, String.valueOf(contentLength));
    int read = 100;
    when(wrapped.read(any(byte[].class), anyInt(), anyInt())).thenReturn(read);

    assertThat(is.read(new byte[500], 0, 0)).isEqualTo(read);
    assertThat(is.available()).isEqualTo(contentLength - read);
  }

  @Test
  public void read_whenReturnsLessThanZeroWithoutReadingAllContent_throwsIOException()
      throws IOException {
    int contentLength = 1;
    InputStream is = ContentLengthInputStream.obtain(wrapped, String.valueOf(contentLength));
    when(wrapped.read()).thenReturn(-1);

    try {
      //noinspection ResultOfMethodCallIgnored
      is.read();
      fail("Failed to throw expected exception");
    } catch (IOException e) {
      // Expected.
    }
  }

  @Test
  public void readBytes_whenReturnsLessThanZeroWithoutReadingAllContent_throwsIOException()
      throws IOException {
    int contentLength = 2;
    InputStream is = ContentLengthInputStream.obtain(wrapped, String.valueOf(contentLength));
    when(wrapped.read(any(byte[].class), anyInt(), anyInt())).thenReturn(-1);

    try {
      //noinspection ResultOfMethodCallIgnored
      is.read(new byte[10], 0, 0);
      fail("Failed to throw expected exception");
    } catch (IOException e) {
      // Expected.
    }
  }

  @Test
  public void read_whenReturnsLessThanZeroWithInvalidLength_doesNotThrow() throws IOException {
    InputStream is = ContentLengthInputStream.obtain(wrapped, "invalid_length");
    when(wrapped.read()).thenReturn(-1);
    //noinspection ResultOfMethodCallIgnored
    is.read();
  }

  @Test
  public void readBytes_whenReturnsLessThanZeroWithInvalidLength_doesNotThrow() throws IOException {
    InputStream is = ContentLengthInputStream.obtain(wrapped, "invalid_length");
    when(wrapped.read(any(byte[].class), anyInt(), anyInt())).thenReturn(-1);
    //noinspection ResultOfMethodCallIgnored
    is.read(new byte[10], 0, 0);
  }

  @Test
  public void read_readWithZeroes_doesNotThrow() throws IOException {
    ByteArrayInputStream inner = new ByteArrayInputStream(new byte[] {0, 0, 0});
    InputStream is = ContentLengthInputStream.obtain(inner, 3);

    assertThat(is.read()).isEqualTo(0);
    assertThat(is.read()).isEqualTo(0);
    assertThat(is.read()).isEqualTo(0);
    assertThat(is.read()).isEqualTo(-1);
  }

  @Test
  public void read_readWithHighValues_doesNotThrow() throws IOException {
    ByteArrayInputStream inner =
        new ByteArrayInputStream(new byte[] {(byte) 0xF0, (byte) 0xA0, (byte) 0xFF});
    InputStream is = ContentLengthInputStream.obtain(inner, 3);

    assertThat(is.read()).isEqualTo(0xF0);
    assertThat(is.read()).isEqualTo(0xA0);
    assertThat(is.read()).isEqualTo(0xFF);
    assertThat(is.read()).isEqualTo(-1);
  }

  @Test
  public void skip_partialThenReadToEof_doesNotThrowAndUpdatesAvailable() throws IOException {
    byte[] data = new byte[100];
    for (int i = 0; i < data.length; i++) {
      data[i] = (byte) i;
    }
    InputStream is = ContentLengthInputStream.obtain(new ByteArrayInputStream(data), data.length);

    assertThat(is.skip(40)).isEqualTo(40);
    assertThat(is.available()).isEqualTo(60);

    byte[] rest = new byte[60];
    int totalRead = 0;
    while (totalRead < rest.length) {
      int read = is.read(rest, totalRead, rest.length - totalRead);
      assertThat(read).isGreaterThan(0);
      totalRead += read;
    }
    assertThat(is.available()).isEqualTo(0);
    assertThat(is.read()).isEqualTo(-1);
    for (int i = 0; i < rest.length; i++) {
      assertThat(rest[i]).isEqualTo((byte) (40 + i));
    }
  }

  @Test
  public void skip_entireValidStream_doesNotThrowAtEof() throws IOException {
    byte[] data = new byte[64];
    InputStream is = ContentLengthInputStream.obtain(new ByteArrayInputStream(data), data.length);

    assertThat(is.skip(data.length)).isEqualTo(data.length);
    assertThat(is.available()).isEqualTo(0);
    assertThat(is.read()).isEqualTo(-1);
  }

  @Test
  public void skip_onTruncatedStream_stillThrowsIOExceptionAtEof() throws IOException {
    byte[] truncated = new byte[50];
    InputStream is = ContentLengthInputStream.obtain(new ByteArrayInputStream(truncated), 100);

    assertThat(is.skip(20)).isEqualTo(20);
    byte[] buf = new byte[30];
    assertThat(is.read(buf, 0, buf.length)).isEqualTo(30);
    assertThat(is.available()).isEqualTo(50);

    try {
      //noinspection ResultOfMethodCallIgnored
      is.read();
      fail("Failed to throw expected exception");
    } catch (IOException expected) {
      assertThat(expected).hasMessageThat().contains("expected: 100, but read: 50");
    }
  }

  @Test
  public void available_whenContentLengthExceedsIntMax_saturatesWithoutOverflow()
      throws IOException {
    long largeLength = (long) Integer.MAX_VALUE + 4096L;
    InputStream is = ContentLengthInputStream.obtain(new ByteArrayInputStream(new byte[8]), largeLength);

    assertThat(is.available()).isEqualTo(Integer.MAX_VALUE);
  }

  @Test
  public void skip_whenReadSoFarExceedsIntMax_tracksLongWithoutOverflow() throws IOException {
    long largeSkip = 2_500_000_000L;
    long totalLength = largeSkip + 100L;
    AtomicLong remaining = new AtomicLong(totalLength);
    InputStream syntheticLargeStream =
        new InputStream() {
          @Override
          public int read() {
            if (remaining.get() <= 0) {
              return -1;
            }
            remaining.decrementAndGet();
            return 1;
          }

          @Override
          public int read(byte[] b, int off, int len) {
            if (remaining.get() <= 0) {
              return -1;
            }
            int toRead = (int) Math.min(len, remaining.get());
            remaining.addAndGet(-toRead);
            return toRead;
          }

          @Override
          public long skip(long n) {
            if (n <= 0 || remaining.get() <= 0) {
              return 0;
            }
            long toSkip = Math.min(n, remaining.get());
            remaining.addAndGet(-toSkip);
            return toSkip;
          }

          @Override
          public int available() {
            return (int) Math.min(Integer.MAX_VALUE, remaining.get());
          }
        };

    InputStream is = ContentLengthInputStream.obtain(syntheticLargeStream, totalLength);
    assertThat(is.skip(largeSkip)).isEqualTo(largeSkip);
    assertThat(is.available()).isEqualTo(100);
    assertThat(is.read(new byte[100])).isEqualTo(100);
    assertThat(is.available()).isEqualTo(0);
    assertThat(is.read()).isEqualTo(-1);
  }

  @Test
  public void recyclableBufferedInputStream_postFixMarkLimit_skipAndReadToEof_succeeds()
      throws IOException {
    byte[] data = new byte[128 * 1024];
    for (int i = 0; i < data.length; i++) {
      data[i] = (byte) (i & 0xFF);
    }
    InputStream nonMarkableSource =
        new FilterInputStream(new ByteArrayInputStream(data)) {
          @Override
          public boolean markSupported() {
            return false;
          }
        };
    InputStream contentLengthStream =
        ContentLengthInputStream.obtain(nonMarkableSource, data.length);
    RecyclableBufferedInputStream buffered =
        new RecyclableBufferedInputStream(contentLengthStream, new LruArrayPool());
    try {
      buffered.mark(5 * 1024 * 1024);
      byte[] header = new byte[128];
      assertThat(buffered.read(header, 0, header.length)).isEqualTo(128);
      buffered.fixMarkLimit();

      // Read past the 64 KiB marklimit so fillbuf() invalidates markpos.
      byte[] chunk = new byte[8 * 1024];
      int readBeforeSkip = 0;
      while (readBeforeSkip < 70 * 1024) {
        int n = buffered.read(chunk, 0, chunk.length);
        assertThat(n).isGreaterThan(0);
        readBeforeSkip += n;
      }

      long toSkip = 30 * 1024;
      long skipped = 0;
      while (skipped < toSkip) {
        long s = buffered.skip(toSkip - skipped);
        assertThat(s).isGreaterThan(0L);
        skipped += s;
      }

      int remainingRead = 0;
      while (true) {
        int n = buffered.read(chunk, 0, chunk.length);
        if (n == -1) {
          break;
        }
        remainingRead += n;
      }
      assertThat(128L + readBeforeSkip + skipped + remainingRead).isEqualTo(data.length);
    } finally {
      buffered.close();
    }
  }
}
