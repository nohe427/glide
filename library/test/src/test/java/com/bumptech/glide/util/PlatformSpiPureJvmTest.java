package com.bumptech.glide.util;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import android.graphics.Bitmap;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.bumptech.glide.load.engine.GlideException;
import com.bumptech.glide.load.model.LazyHeaderFactory;
import com.bumptech.glide.load.model.LazyHeaders;
import com.bumptech.glide.platform.android.AndroidBitmapMemoryLogger;
import com.bumptech.glide.util.pool.GlideTrace;
import com.bumptech.glide.util.pool.GlideTracer;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/**
 * Pure-JVM (non-Robolectric) unit tests for Glide's internal platform SPIs and decoupled pure-core
 * utilities.
 */
@RunWith(JUnit4.class)
public final class PlatformSpiPureJvmTest {

  @After
  public void tearDown() {
    GlideLogger.resetBackend();
    MonotonicClock.resetBackend();
    GlideTracer.resetBackend();
    MainThreadDispatcher.resetBackend();
  }

  @Test
  public void glideLogger_defaultPureJvmFallback_doesNotThrowAndReturnsFalseForIsLoggable() {
    assertThat(GlideLogger.isLoggable("GlideTest", GlideLogger.VERBOSE)).isFalse();
    assertThat(GlideLogger.isLoggable("GlideTest", GlideLogger.ERROR)).isFalse();

    RuntimeException cause = new RuntimeException("boom");
    GlideLogger.v("GlideTest", "v");
    GlideLogger.v("GlideTest", "v", cause);
    GlideLogger.d("GlideTest", "d");
    GlideLogger.d("GlideTest", "d", cause);
    GlideLogger.i("GlideTest", "i");
    GlideLogger.i("GlideTest", "i", cause);
    GlideLogger.w("GlideTest", "w");
    GlideLogger.w("GlideTest", "w", cause);
    GlideLogger.e("GlideTest", "e");
    GlideLogger.e("GlideTest", "e", cause);
  }

  @Test
  public void glideLogger_customBackend_capturesAllLevelsAndResetsCleanly() {
    RecordingLogger recording = new RecordingLogger();
    GlideLogger.setBackend(recording);

    assertThat(GlideLogger.isLoggable("Tag", GlideLogger.VERBOSE)).isTrue();

    Throwable tr = new IllegalStateException("failure");
    GlideLogger.v("T", "v1");
    GlideLogger.v("T", "v2", tr);
    GlideLogger.d("T", "d1");
    GlideLogger.d("T", "d2", tr);
    GlideLogger.i("T", "i1");
    GlideLogger.i("T", "i2", tr);
    GlideLogger.w("T", "w1");
    GlideLogger.w("T", "w2", tr);
    GlideLogger.e("T", "e1");
    GlideLogger.e("T", "e2", tr);

    assertThat(recording.entries)
        .containsExactly(
            "V/T:v1:null",
            "V/T:v2:failure",
            "D/T:d1:null",
            "D/T:d2:failure",
            "I/T:i1:null",
            "I/T:i2:failure",
            "W/T:w1:null",
            "W/T:w2:failure",
            "E/T:e1:null",
            "E/T:e2:failure")
        .inOrder();

    GlideLogger.setBackend(null);
    assertThat(GlideLogger.isLoggable("Tag", GlideLogger.VERBOSE)).isFalse();
  }

  @Test
  public void glideException_logRootCauses_routesToGlideLoggerOnPureJvm() {
    RecordingLogger recording = new RecordingLogger();
    GlideLogger.setBackend(recording);

    GlideException exception =
        new GlideException("Failed load", new IOException("disk read error"));
    exception.logRootCauses("GlideExTag");

    assertThat(recording.entries).containsExactly("I/GlideExTag:Root cause (1 of 1):disk read error");
  }

  @Test
  public void monotonicClockAndLogTime_defaultPureJvmFallback_isMonotonic() {
    long first = LogTime.getLogTime();
    long second = LogTime.getLogTime();
    assertThat(second).isAtLeast(first);
    assertThat(LogTime.getElapsedMillis(first)).isAtLeast(0.0d);
  }

  @Test
  public void monotonicClockAndLogTime_customBackend_computesExactElapsedMillis() {
    final AtomicLong nowNanos = new AtomicLong(1_000_000_000L);
    MonotonicClock.setBackend(
        new MonotonicClock.Backend() {
          @Override
          public long elapsedRealtimeNanos() {
            return nowNanos.get();
          }
        });

    long start = LogTime.getLogTime();
    assertThat(start).isEqualTo(1_000_000_000L);

    nowNanos.set(1_002_500_000L);
    assertThat(LogTime.getElapsedMillis(start)).isWithin(1e-9).of(2.5d);

    MonotonicClock.resetBackend();
    assertThat(LogTime.getLogTime()).isNotEqualTo(1_002_500_000L);
  }

  @Test
  public void glideTracerAndGlideTrace_defaultDisabled_shortCircuitsWithoutThrowing() {
    assertThat(GlideTracer.hasCustomBackend()).isFalse();
    GlideTrace.beginSection("section");
    GlideTrace.beginSectionFormat("fmt %s", "a");
    GlideTrace.beginSectionFormat("fmt %s %d", "a", 1);
    GlideTrace.beginSectionFormat("fmt %s %d %b", "a", 1, true);
    int cookie = GlideTrace.beginSectionAsync("async");
    assertThat(cookie).isEqualTo(-1);
    GlideTrace.endSectionAsync("async", cookie);
    GlideTrace.endSection();
  }

  @Test
  public void glideTracerAndGlideTrace_customBackend_tracesFormatsTruncationAndAsyncCookies() {
    RecordingTracer tracer = new RecordingTracer();
    GlideTracer.setBackend(tracer);
    assertThat(GlideTracer.hasCustomBackend()).isTrue();

    GlideTrace.beginSection("simple");
    GlideTrace.beginSectionFormat("one=%s", "x");
    GlideTrace.beginSectionFormat("two=%s,%d", "x", 2);
    GlideTrace.beginSectionFormat("three=%s,%d,%s", "x", 2, "z");

    StringBuilder longTag = new StringBuilder();
    for (int i = 0; i < 150; i++) {
      longTag.append('a');
    }
    GlideTrace.beginSection(longTag.toString());

    int cookie1 = GlideTrace.beginSectionAsync("async-job");
    int cookie2 = GlideTrace.beginSectionAsync("async-job");
    assertThat(cookie2).isEqualTo(cookie1 + 1);
    GlideTrace.endSectionAsync("async-job", cookie1);
    GlideTrace.endSection();

    assertThat(tracer.events)
        .containsExactly(
            "begin:simple",
            "begin:one=x",
            "begin:two=x,2",
            "begin:three=x,2,z",
            "begin:" + longTag.substring(0, 126),
            "beginAsync:async-job:" + cookie1,
            "beginAsync:async-job:" + cookie2,
            "endAsync:async-job:" + cookie1,
            "end")
        .inOrder();

    GlideTracer.resetBackend();
    assertThat(GlideTracer.hasCustomBackend()).isFalse();
    tracer.events.clear();
    GlideTrace.beginSection("ignored-after-reset");
    assertThat(tracer.events).isEmpty();
  }

  @Test
  public void mainThreadDispatcher_defaultPureJvmFallback_dispatchesOnWorkerThread()
      throws InterruptedException {
    assertThat(Util.isOnMainThread()).isFalse();
    assertThat(Util.isOnBackgroundThread()).isTrue();

    final CountDownLatch ran = new CountDownLatch(1);
    final AtomicBoolean wasOnMainThread = new AtomicBoolean(false);
    Util.postOnUiThread(
        new Runnable() {
          @Override
          public void run() {
            wasOnMainThread.set(Util.isOnMainThread());
            ran.countDown();
          }
        });

    assertThat(ran.await(5, TimeUnit.SECONDS)).isTrue();
    assertThat(wasOnMainThread.get()).isTrue();
  }

  @Test
  public void mainThreadDispatcher_customBackend_routesAllUtilMethods() {
    FakeMainThreadBackend fake = new FakeMainThreadBackend();
    MainThreadDispatcher.setBackend(fake);

    final List<String> order = new ArrayList<>();
    Runnable first =
        new Runnable() {
          @Override
          public void run() {
            order.add("first");
          }
        };
    Runnable removed =
        new Runnable() {
          @Override
          public void run() {
            order.add("removed");
          }
        };
    Runnable front =
        new Runnable() {
          @Override
          public void run() {
            order.add("front");
          }
        };

    Util.postOnUiThread(first);
    Util.postOnUiThread(removed);
    Util.removeCallbacksOnUiThread(removed);
    Util.postAtFrontOfQueueOnUiThread(front);
    fake.drainAll();

    assertThat(order).containsExactly("front", "first").inOrder();

    fake.onMainThread = true;
    assertThat(Util.isOnMainThread()).isTrue();
    assertThat(Util.isOnBackgroundThread()).isFalse();
    Util.assertMainThread();
    assertThrows(IllegalArgumentException.class, Util::assertBackgroundThread);

    fake.onMainThread = false;
    assertThat(Util.isOnMainThread()).isFalse();
    assertThat(Util.isOnBackgroundThread()).isTrue();
    Util.assertBackgroundThread();
    assertThrows(IllegalArgumentException.class, Util::assertMainThread);
  }

  @Test
  public void preconditionsCheckNotEmpty_worksOnPureJvm() {
    assertThat(Preconditions.checkNotEmpty("glide")).isEqualTo("glide");
    assertThrows(IllegalArgumentException.class, () -> Preconditions.checkNotEmpty((String) null));
    assertThrows(IllegalArgumentException.class, () -> Preconditions.checkNotEmpty(""));
  }

  @Test
  public void contentLengthInputStream_worksOnPureJvmAndLogsParseErrorsToGlideLogger()
      throws IOException {
    RecordingLogger recording = new RecordingLogger();
    GlideLogger.setBackend(recording);

    byte[] payload = "hello".getBytes(StandardCharsets.UTF_8);
    InputStream valid =
        ContentLengthInputStream.obtain(new ByteArrayInputStream(payload), "5");
    assertThat(valid.available()).isEqualTo(5);

    InputStream invalid =
        ContentLengthInputStream.obtain(new ByteArrayInputStream(payload), "not-a-number");
    assertThat(invalid.available()).isEqualTo(5);
    assertThat(recording.entries).hasSize(1);
    assertThat(recording.entries.get(0)).startsWith("D/ContentLengthStream:failed to parse");

    InputStream emptyHeader =
        ContentLengthInputStream.obtain(new ByteArrayInputStream(payload), "");
    assertThat(emptyHeader.available()).isEqualTo(5);
    InputStream nullHeader =
        ContentLengthInputStream.obtain(new ByteArrayInputStream(payload), null);
    assertThat(nullHeader.available()).isEqualTo(5);
  }

  @Test
  public void lazyHeaders_worksOnPureJvm() {
    LazyHeaders headers =
        new LazyHeaders.Builder()
            .addHeader("X-Key", "val1")
            .addHeader(
                "X-Key",
                new LazyHeaderFactory() {
                  @Nullable
                  @Override
                  public String buildHeader() {
                    return "";
                  }
                })
            .addHeader("X-Key", "val2")
            .addHeader(
                "X-Empty",
                new LazyHeaderFactory() {
                  @Nullable
                  @Override
                  public String buildHeader() {
                    return null;
                  }
                })
            .build();

    Map<String, String> map = headers.getHeaders();
    assertThat(map.get("X-Key")).isEqualTo("val1,val2");
    assertThat(map).doesNotContainKey("X-Empty");
  }

  @Test
  public void androidBitmapMemoryLogger_formatsAllScalingAndPoolingCases() {
    String downscaledPooled =
        AndroidBitmapMemoryLogger.formatMemoryTrackingMessage(
            /* context= */ "Downsampler",
            /* deviceName= */ "pixel",
            /* strategyName= */ "FIT_CENTER",
            /* bitmapIdentity= */ 42,
            /* sourceWidth= */ 200,
            /* sourceHeight= */ 100,
            /* decodedWidth= */ 100,
            /* decodedHeight= */ 50,
            /* originalMemory= */ 80000,
            /* expectedDecodedMemory= */ 20000,
            /* actualAllocatedMemory= */ 24000);
    assertThat(downscaledPooled)
        .isEqualTo(
            "Downsampler [Device: pixel]: Decoded bitmap [ID: 42] downscaled"
                + " (Strategy: FIT_CENTER) from [200x100] (80000 bytes) to [100x50]"
                + " (20000 bytes). True cost: -60000 bytes"
                + " [Pooled: +4000 bytes buffer overhead]");

    String upscaledNoStrategy =
        AndroidBitmapMemoryLogger.formatMemoryTrackingMessage(
            /* context= */ "TransformationUtils",
            /* deviceName= */ "emu",
            /* strategyName= */ null,
            /* bitmapIdentity= */ 7,
            /* sourceWidth= */ 10,
            /* sourceHeight= */ 10,
            /* decodedWidth= */ 20,
            /* decodedHeight= */ 20,
            /* originalMemory= */ 400,
            /* expectedDecodedMemory= */ 1600,
            /* actualAllocatedMemory= */ 1600);
    assertThat(upscaledNoStrategy)
        .isEqualTo(
            "TransformationUtils [Device: emu]: Decoded bitmap [ID: 7] upscaled"
                + " from [10x10] (400 bytes) to [20x20] (1600 bytes). True cost: 1200 bytes");

    String noScaling =
        AndroidBitmapMemoryLogger.formatMemoryTrackingMessage(
            /* context= */ "Downsampler",
            /* deviceName= */ null,
            /* strategyName= */ null,
            /* bitmapIdentity= */ 1,
            /* sourceWidth= */ 10,
            /* sourceHeight= */ 10,
            /* decodedWidth= */ 10,
            /* decodedHeight= */ 10,
            /* originalMemory= */ 400,
            /* expectedDecodedMemory= */ 400,
            /* actualAllocatedMemory= */ 400);
    assertThat(noScaling).contains("no scaling");
    assertThat(noScaling).doesNotContain("[Pooled:");
  }

  @Test
  public void utilLogMemoryTracking_withMockBitmap_routesToGlideLoggerOnPureJvm() {
    RecordingLogger recording = new RecordingLogger();
    GlideLogger.setBackend(recording);

    Bitmap bitmap = mock(Bitmap.class);
    when(bitmap.isRecycled()).thenReturn(false);
    when(bitmap.getWidth()).thenReturn(100);
    when(bitmap.getHeight()).thenReturn(50);
    when(bitmap.getConfig()).thenReturn(Bitmap.Config.ARGB_8888);
    when(bitmap.getAllocationByteCount()).thenReturn(24000);

    Util.logMemoryTracking(
        "MemTag", "Downsampler", "FIT_CENTER", bitmap, /* sourceWidth= */ 200, /* sourceHeight= */ 100);

    assertThat(recording.entries).hasSize(1);
    assertThat(recording.entries.get(0)).startsWith("D/MemTag:Downsampler [Device: ");
    assertThat(recording.entries.get(0))
        .contains(
            "downscaled (Strategy: FIT_CENTER) from [200x100] (80000 bytes) to [100x50]"
                + " (20000 bytes). True cost: -60000 bytes"
                + " [Pooled: +4000 bytes buffer overhead]");
  }

  private static final class RecordingLogger implements GlideLogger.Backend {
    final List<String> entries = new ArrayList<>();

    @Override
    public boolean isLoggable(@NonNull String tag, int level) {
      return true;
    }

    @Override
    public void v(@NonNull String tag, @NonNull String message) {
      record("V", tag, message, null);
    }

    @Override
    public void v(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable) {
      record("V", tag, message, throwable);
    }

    @Override
    public void d(@NonNull String tag, @NonNull String message) {
      record("D", tag, message, null);
    }

    @Override
    public void d(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable) {
      record("D", tag, message, throwable);
    }

    @Override
    public void i(@NonNull String tag, @NonNull String message) {
      record("I", tag, message, null);
    }

    @Override
    public void i(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable) {
      record("I", tag, message, throwable);
    }

    @Override
    public void w(@NonNull String tag, @NonNull String message) {
      record("W", tag, message, null);
    }

    @Override
    public void w(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable) {
      record("W", tag, message, throwable);
    }

    @Override
    public void e(@NonNull String tag, @NonNull String message) {
      record("E", tag, message, null);
    }

    @Override
    public void e(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable) {
      record("E", tag, message, throwable);
    }

    private void record(String level, String tag, String message, @Nullable Throwable tr) {
      entries.add(level + "/" + tag + ":" + message + ":" + (tr == null ? "null" : tr.getMessage()));
    }
  }

  private static final class RecordingTracer implements GlideTracer.Backend {
    final List<String> events = new ArrayList<>();

    @Override
    public void beginSection(@NonNull String tag) {
      events.add("begin:" + tag);
    }

    @Override
    public void beginAsyncSection(@NonNull String tag, int cookie) {
      events.add("beginAsync:" + tag + ":" + cookie);
    }

    @Override
    public void endAsyncSection(@NonNull String tag, int cookie) {
      events.add("endAsync:" + tag + ":" + cookie);
    }

    @Override
    public void endSection() {
      events.add("end");
    }
  }

  private static final class FakeMainThreadBackend implements MainThreadDispatcher.Backend {
    final Deque<Runnable> queue = new ArrayDeque<>();
    boolean onMainThread;

    @Override
    public void post(@NonNull Runnable runnable) {
      queue.addLast(runnable);
    }

    @Override
    public void postAtFrontOfQueue(@NonNull Runnable runnable) {
      queue.addFirst(runnable);
    }

    @Override
    public void removeCallbacks(@NonNull Runnable runnable) {
      boolean removed = true;
      while (removed) {
        removed = queue.remove(runnable);
      }
    }

    @Override
    public boolean isOnMainThread() {
      return onMainThread;
    }

    void drainAll() {
      while (!queue.isEmpty()) {
        queue.removeFirst().run();
      }
    }
  }
}
