package com.bumptech.glide.load.resource.bitmap;

import static com.bumptech.glide.RobolectricConstants.ROBOLECTRIC_SDK;
import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.graphics.Bitmap;
import android.media.MediaDataSource;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.os.Build;
import android.os.Build.VERSION_CODES;
import android.os.ParcelFileDescriptor;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.engine.Resource;
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool;
import com.bumptech.glide.request.target.Target;
import com.bumptech.glide.util.Preconditions;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.function.ThrowingRunnable;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = VERSION_CODES.O_MR1)
public class VideoDecoderTest {
  @Mock private ParcelFileDescriptor resource;
  @Mock private VideoDecoder.MediaMetadataRetrieverFactory factory;
  @Mock private VideoDecoder.MediaInitializer<ParcelFileDescriptor> initializer;
  @Mock private MediaMetadataRetriever retriever;
  @Mock private BitmapPool bitmapPool;
  private VideoDecoder<ParcelFileDescriptor> decoder;
  private Options options;
  private String initialMake;
  private String initialModel;
  private String initialBuildId;
  private String initialDevice;

  @Before
  public void setup() {
    MockitoAnnotations.initMocks(this);
    when(factory.build()).thenReturn(retriever);
    decoder = new VideoDecoder<>(bitmapPool, initializer, factory);
    options = new Options();

    initialMake = Build.MANUFACTURER;
    initialModel = Build.MODEL;
    initialBuildId = Build.ID;
    initialDevice = Build.DEVICE;
  }

  @After
  public void tearDown() {
    resetBuildInfo(initialMake, initialModel, initialBuildId, initialDevice);
  }

  @Test
  @Config(sdk = ROBOLECTRIC_SDK)
  public void returnsRetrievedFrameForResource() throws IOException {
    Bitmap expected = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888);
    when(retriever.getFrameAtTime(VideoDecoder.DEFAULT_FRAME, VideoDecoder.DEFAULT_FRAME_OPTION))
        .thenReturn(expected);

    Resource<Bitmap> result =
        Preconditions.checkNotNull(decoder.decode(resource, 100, 100, options));

    verify(initializer).initializeRetriever(retriever, resource);
    assertEquals(expected, result.get());
  }

  @Test
  @Config(sdk = ROBOLECTRIC_SDK)
  public void releasesMediaMetadataRetriever() {
    assertThrows(
        RuntimeException.class,
        new ThrowingRunnable() {
          @Override
          public void run() throws IOException {
            decoder.decode(resource, 1, 2, options);
          }
        });
    try {
      verify(retriever).release();
    } catch (Exception e) {
      // Ignore failures while cleaning up.
    }
  }

  @Test
  @Config(sdk = ROBOLECTRIC_SDK)
  public void throwsExceptionIfCalledWithInvalidFrame() {
    options.set(VideoDecoder.TARGET_FRAME, -5L);
    VideoDecoder<ParcelFileDescriptor> videoDecoder =
        new VideoDecoder<>(bitmapPool, initializer, factory);
    assertThrows(
        IllegalArgumentException.class, () -> videoDecoder.decode(resource, 100, 100, options));
  }

  @Test
  @Config(sdk = ROBOLECTRIC_SDK)
  public void specifiesThumbnailFrameIfICalledWithFrameNumber() {
    long frame = 5;
    options.set(VideoDecoder.TARGET_FRAME, frame);
    decoder = new VideoDecoder<>(bitmapPool, initializer, factory);

    assertThrows(
        RuntimeException.class,
        new ThrowingRunnable() {
          @Override
          public void run() throws IOException {
            decoder.decode(resource, 1, 2, options);
          }
        });

    verify(retriever).getFrameAtTime(frame, VideoDecoder.DEFAULT_FRAME_OPTION);
  }

  @Test
  @Config(sdk = ROBOLECTRIC_SDK)
  public void doesNotSpecifyThumbnailFrameIfCalledWithoutFrameNumber() {
    decoder = new VideoDecoder<>(bitmapPool, initializer, factory);
    assertThrows(
        RuntimeException.class,
        new ThrowingRunnable() {
          @Override
          public void run() throws IOException {
            decoder.decode(resource, 100, 100, options);
          }
        });

    verify(retriever).getFrameAtTime(VideoDecoder.DEFAULT_FRAME, VideoDecoder.DEFAULT_FRAME_OPTION);
  }

  @Test
  public void getScaledFrameAtTime() throws IOException {
    // Anything other than NONE.
    options.set(DownsampleStrategy.OPTION, DownsampleStrategy.AT_LEAST);

    Bitmap expected = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888);
    when(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH))
        .thenReturn("100");
    when(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT))
        .thenReturn("100");
    when(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION))
        .thenReturn("0");
    when(retriever.getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 100, 100))
        .thenReturn(expected);

    assertThat(decoder.decode(resource, 100, 100, options).get()).isSameInstanceAs(expected);
  }

  @Test
  public void decodeFrame_withTargetSizeOriginal_onApi27_doesNotThrow() throws IOException {
    Bitmap expected = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888);
    when(retriever.getFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC))
        .thenReturn(expected);

    verify(retriever, never()).getScaledFrameAtTime(anyLong(), anyInt(), anyInt(), anyInt());
    assertThat(decoder.decode(resource, Target.SIZE_ORIGINAL, Target.SIZE_ORIGINAL, options).get())
        .isSameInstanceAs(expected);
  }

  @Test
  public void decodeFrame_withTargetSizeOriginalWidthOnly_onApi27_doesNotThrow()
      throws IOException {
    Bitmap expected = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888);
    when(retriever.getFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC))
        .thenReturn(expected);

    verify(retriever, never()).getScaledFrameAtTime(anyLong(), anyInt(), anyInt(), anyInt());
    assertThat(decoder.decode(resource, Target.SIZE_ORIGINAL, 100, options).get())
        .isSameInstanceAs(expected);
  }

  @Test
  public void decodeFrame_withTargetSizeOriginalHeightOnly_onApi27_doesNotThrow()
      throws IOException {
    Bitmap expected = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888);
    when(retriever.getFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC))
        .thenReturn(expected);

    verify(retriever, never()).getScaledFrameAtTime(anyLong(), anyInt(), anyInt(), anyInt());
    assertThat(decoder.decode(resource, 100, Target.SIZE_ORIGINAL, options).get())
        .isSameInstanceAs(expected);
  }

  @Test
  public void decodeFrame_notArcDeviceButWebm_doesNotInitializeMediaExtractor() throws IOException {
    setDevice("notArc");
    when(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE))
        .thenReturn("video/webm");
    when(retriever.getFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC))
        .thenReturn(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888));

    decoder.decode(resource, Target.SIZE_ORIGINAL, Target.SIZE_ORIGINAL, options).get();

    verify(initializer, never()).initializeExtractor(any(), any());
  }

  @Test
  public void decodeFrame_arcDeviceButNotWebm_doesNotInitializeMediaExtractor() throws IOException {
    setDevice("arc_cheets");
    when(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE))
        .thenReturn("video/mp4");
    when(retriever.getFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC))
        .thenReturn(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888));

    decoder.decode(resource, Target.SIZE_ORIGINAL, Target.SIZE_ORIGINAL, options).get();

    verify(initializer, never()).initializeExtractor(any(), any());
  }

  @Test
  public void decodeFrame_arcDeviceAndWebm_initializesMediaExtractor() throws IOException {
    setDevice("arc_cheets");
    when(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE))
        .thenReturn("video/webm");
    when(retriever.getFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC))
        .thenReturn(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888));

    decoder.decode(resource, Target.SIZE_ORIGINAL, Target.SIZE_ORIGINAL, options).get();

    verify(initializer).initializeExtractor(any(), any());
  }

  @Test
  @Config(sdk = ROBOLECTRIC_SDK)
  public void isHdr180RotationFixRequired_robolectricSdk_returnsFalse() {
    assertThat(VideoDecoder.isHdr180RotationFixRequired()).isFalse();
  }

  @Test
  @Config(sdk = VERSION_CODES.Q)
  public void isHdr180RotationFixRequired_androidQ_returnsFalse() {
    assertThat(VideoDecoder.isHdr180RotationFixRequired()).isFalse();
  }

  @Test
  @Config(sdk = VERSION_CODES.R)
  public void isHdr180RotationFixRequired_androidR_returnsTrue() {
    assertThat(VideoDecoder.isHdr180RotationFixRequired()).isTrue();
  }

  @Test
  @Config(sdk = VERSION_CODES.S)
  public void isHdr180RotationFixRequired_androidS_returnsTrue() {
    assertThat(VideoDecoder.isHdr180RotationFixRequired()).isTrue();
  }

  @Test
  @Config(sdk = VERSION_CODES.R)
  public void decode_nullFrameWithHdr180MetadataOnApiR_throwsVideoDecoderExceptionNotNpe() {
    when(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_COLOR_TRANSFER))
        .thenReturn(String.valueOf(MediaFormat.COLOR_TRANSFER_HLG));
    when(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_COLOR_STANDARD))
        .thenReturn(String.valueOf(MediaFormat.COLOR_STANDARD_BT2020));
    when(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION))
        .thenReturn("-180");

    RuntimeException thrown =
        assertThrows(
            RuntimeException.class,
            () -> decoder.decode(resource, Target.SIZE_ORIGINAL, Target.SIZE_ORIGINAL, options));

    assertThat(thrown).isNotInstanceOf(NullPointerException.class);
    assertThat(thrown)
        .hasMessageThat()
        .contains("MediaMetadataRetriever failed to retrieve a frame");
    verify(retriever, never())
        .extractMetadata(MediaMetadataRetriever.METADATA_KEY_COLOR_TRANSFER);
  }

  @Test
  @Config(sdk = VERSION_CODES.R)
  public void decode_hdr180RotationOnApiR_returnsRotatedBitmapAndPoolsOriginal()
      throws IOException {
    Bitmap unrotated = Bitmap.createBitmap(100, 200, Bitmap.Config.ARGB_8888);
    when(retriever.getFrameAtTime(VideoDecoder.DEFAULT_FRAME, VideoDecoder.DEFAULT_FRAME_OPTION))
        .thenReturn(unrotated);
    when(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_COLOR_TRANSFER))
        .thenReturn(String.valueOf(MediaFormat.COLOR_TRANSFER_HLG));
    when(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_COLOR_STANDARD))
        .thenReturn(String.valueOf(MediaFormat.COLOR_STANDARD_BT2020));
    when(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION))
        .thenReturn("-180");

    Resource<Bitmap> decoded =
        Preconditions.checkNotNull(
            decoder.decode(resource, Target.SIZE_ORIGINAL, Target.SIZE_ORIGINAL, options));

    assertThat(decoded.get()).isNotSameInstanceAs(unrotated);
    verify(bitmapPool).put(unrotated);
  }

  @Test
  @Config(sdk = VERSION_CODES.S)
  public void decode_pqHdrPositive180RotationOnApiS_returnsRotatedBitmapAndPoolsOriginal()
      throws IOException {
    Bitmap unrotated = Bitmap.createBitmap(120, 80, Bitmap.Config.ARGB_8888);
    when(retriever.getFrameAtTime(VideoDecoder.DEFAULT_FRAME, VideoDecoder.DEFAULT_FRAME_OPTION))
        .thenReturn(unrotated);
    when(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_COLOR_TRANSFER))
        .thenReturn(String.valueOf(MediaFormat.COLOR_TRANSFER_ST2084));
    when(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_COLOR_STANDARD))
        .thenReturn(String.valueOf(MediaFormat.COLOR_STANDARD_BT2020));
    when(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION))
        .thenReturn("180");

    Resource<Bitmap> decoded =
        Preconditions.checkNotNull(
            decoder.decode(resource, Target.SIZE_ORIGINAL, Target.SIZE_ORIGINAL, options));

    assertThat(decoded.get()).isNotSameInstanceAs(unrotated);
    verify(bitmapPool).put(unrotated);
  }

  @Test
  @Config(sdk = VERSION_CODES.R)
  public void decode_sdr180RotationOnApiR_doesNotRotateOrPoolOriginal() throws IOException {
    Bitmap unrotated = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888);
    when(retriever.getFrameAtTime(VideoDecoder.DEFAULT_FRAME, VideoDecoder.DEFAULT_FRAME_OPTION))
        .thenReturn(unrotated);
    when(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_COLOR_TRANSFER))
        .thenReturn(String.valueOf(MediaFormat.COLOR_TRANSFER_SDR_VIDEO));
    when(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION))
        .thenReturn("180");

    Resource<Bitmap> decoded =
        Preconditions.checkNotNull(
            decoder.decode(resource, Target.SIZE_ORIGINAL, Target.SIZE_ORIGINAL, options));

    assertThat(decoded.get()).isSameInstanceAs(unrotated);
    verify(bitmapPool, never()).put(any());
  }

  @Test
  public void byteBufferInitializer_concurrentReads_heapBuffer_preservesDataAndPosition()
      throws Exception {
    byte[] payload = createPatternBytes(16 * 1024);
    ByteBuffer buffer = ByteBuffer.wrap(payload);
    buffer.position(123);
    MediaDataSource dataSource = new VideoDecoder.ByteBufferInitializer().getMediaDataSource(buffer);
    try {
      assertConcurrentReadsMatchPayload(dataSource, payload, /* threads= */ 8, /* reads= */ 2000);
      assertThat(buffer.position()).isEqualTo(123);
    } finally {
      dataSource.close();
    }
  }

  @Test
  public void byteBufferInitializer_concurrentReads_directBuffer_preservesDataAndPosition()
      throws Exception {
    byte[] payload = createPatternBytes(16 * 1024);
    ByteBuffer direct = ByteBuffer.allocateDirect(payload.length);
    direct.put(payload);
    direct.position(77);
    MediaDataSource dataSource = new VideoDecoder.ByteBufferInitializer().getMediaDataSource(direct);
    try {
      assertConcurrentReadsMatchPayload(dataSource, payload, /* threads= */ 8, /* reads= */ 2000);
      assertThat(direct.position()).isEqualTo(77);
    } finally {
      dataSource.close();
    }
    // Verify close() is idempotent and stray post-close reads remain safe without corrupting data.
    dataSource.close();
    byte[] out = new byte[16];
    assertThat(dataSource.readAt(10, out, 0, 16)).isEqualTo(16);
    assertThat(out).isEqualTo(Arrays.copyOfRange(payload, 10, 26));
  }

  @Test
  public void byteBufferInitializer_concurrentReads_slicedAndReadOnlyBuffers_readsExactSlice()
      throws Exception {
    byte[] backing = createPatternBytes(2048);
    ByteBuffer wrapped = ByteBuffer.wrap(backing);
    wrapped.position(256);
    wrapped.limit(1280);
    ByteBuffer slice = wrapped.slice();
    byte[] expectedSlice = Arrays.copyOfRange(backing, 256, 1280);

    MediaDataSource sliceSource =
        new VideoDecoder.ByteBufferInitializer().getMediaDataSource(slice);
    try {
      assertThat(sliceSource.getSize()).isEqualTo(expectedSlice.length);
      assertConcurrentReadsMatchPayload(sliceSource, expectedSlice, 4, 1000);
    } finally {
      sliceSource.close();
    }

    MediaDataSource readOnlySource =
        new VideoDecoder.ByteBufferInitializer().getMediaDataSource(slice.asReadOnlyBuffer());
    try {
      assertThat(readOnlySource.getSize()).isEqualTo(expectedSlice.length);
      assertConcurrentReadsMatchPayload(readOnlySource, expectedSlice, 4, 1000);
    } finally {
      readOnlySource.close();
    }
  }

  @Test
  public void byteBufferInitializer_boundaryPositionsAndZeroSize_handledCleanly()
      throws IOException {
    byte[] payload = createPatternBytes(64);
    for (ByteBuffer buf :
        Arrays.asList(
            ByteBuffer.wrap(payload),
            ByteBuffer.allocateDirect(payload.length).put(payload).asReadOnlyBuffer())) {
      buf.position(0);
      MediaDataSource dataSource = new VideoDecoder.ByteBufferInitializer().getMediaDataSource(buf);
      try {
        byte[] out = new byte[10];
        assertThat(dataSource.getSize()).isEqualTo(64L);
        assertThat(dataSource.readAt(-1L, out, 0, out.length)).isEqualTo(-1);
        assertThat(dataSource.readAt(64L, out, 0, out.length)).isEqualTo(-1);
        assertThat(dataSource.readAt(1000L, out, 0, out.length)).isEqualTo(-1);
        assertThat(dataSource.readAt((1L << 32) + 4L, out, 0, out.length)).isEqualTo(-1);
        assertThat(dataSource.readAt(0L, out, 0, 0)).isEqualTo(0);

        Arrays.fill(out, (byte) 0x7F);
        int read = dataSource.readAt(61L, out, 2, 8);
        assertThat(read).isEqualTo(3);
        assertThat(out[0]).isEqualTo((byte) 0x7F);
        assertThat(out[1]).isEqualTo((byte) 0x7F);
        assertThat(out[2]).isEqualTo(payload[61]);
        assertThat(out[3]).isEqualTo(payload[62]);
        assertThat(out[4]).isEqualTo(payload[63]);
        assertThat(out[5]).isEqualTo((byte) 0x7F);
      } finally {
        dataSource.close();
      }
    }
  }

  private static void assertConcurrentReadsMatchPayload(
      final MediaDataSource dataSource,
      final byte[] expected,
      int threadCount,
      final int readsPerThread)
      throws Exception {
    ExecutorService pool = Executors.newFixedThreadPool(threadCount);
    final CyclicBarrier barrier = new CyclicBarrier(threadCount);
    List<Future<Void>> futures = new ArrayList<>();
    try {
      for (int t = 0; t < threadCount; t++) {
        final int seed = t + 1;
        futures.add(
            pool.submit(
                new Callable<Void>() {
                  @Override
                  public Void call() throws Exception {
                    Random random = new Random(seed * 997L);
                    byte[] actual = new byte[512];
                    barrier.await(5, TimeUnit.SECONDS);
                    for (int i = 0; i < readsPerThread; i++) {
                      int pos = random.nextInt(expected.length);
                      int offset = random.nextInt(16);
                      int reqSize = 1 + random.nextInt(256);
                      int expectedRead = Math.min(reqSize, expected.length - pos);
                      int read = dataSource.readAt(pos, actual, offset, reqSize);
                      assertThat(read).isEqualTo(expectedRead);
                      for (int k = 0; k < expectedRead; k++) {
                        assertThat(actual[offset + k]).isEqualTo(expected[pos + k]);
                      }
                    }
                    return null;
                  }
                }));
      }
      for (Future<Void> f : futures) {
        f.get(15, TimeUnit.SECONDS);
      }
    } finally {
      pool.shutdownNow();
      pool.awaitTermination(5, TimeUnit.SECONDS);
    }
  }

  private static byte[] createPatternBytes(int length) {
    byte[] bytes = new byte[length];
    for (int i = 0; i < length; i++) {
      bytes[i] = (byte) ((i * 31 + 7) & 0xFF);
    }
    return bytes;
  }

  private void resetBuildInfo(String make, String model, String buildId, String device) {
    ReflectionHelpers.setStaticField(Build.class, "MANUFACTURER", make);
    ReflectionHelpers.setStaticField(Build.class, "MODEL", model);
    ReflectionHelpers.setStaticField(Build.class, "ID", buildId);
    setDevice(device);
  }

  private void setDevice(String device) {
    ReflectionHelpers.setStaticField(Build.class, "DEVICE", device);
  }
}
