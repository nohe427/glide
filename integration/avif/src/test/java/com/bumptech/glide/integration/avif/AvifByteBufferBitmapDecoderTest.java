package com.bumptech.glide.integration.avif;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import android.graphics.Bitmap;
import android.graphics.Bitmap.Config;
import android.os.Build;
import com.bumptech.glide.load.DecodeFormat;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.engine.Resource;
import com.bumptech.glide.load.engine.bitmap_recycle.ArrayPool;
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool;
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPoolAdapter;
import com.bumptech.glide.load.engine.bitmap_recycle.LruArrayPool;
import com.bumptech.glide.load.engine.bitmap_recycle.LruBitmapPool;
import com.bumptech.glide.load.resource.bitmap.DefaultImageHeaderParser;
import com.bumptech.glide.load.resource.bitmap.Downsampler;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** Unit tests for {@link AvifByteBufferBitmapDecoder} and {@link AvifStreamBitmapDecoder}. */
@RunWith(RobolectricTestRunner.class)
@org.robolectric.annotation.Config(shadows = {ShadowAvifDecoder.class})
public final class AvifByteBufferBitmapDecoderTest {
  private static final int WIDTH = 16;
  private static final int HEIGHT = 8;

  private BitmapPoolAdapter bitmapPool;
  private AvifByteBufferBitmapDecoder decoder;

  @Before
  public void setUp() {
    ShadowAvifDecoder.reset();
    bitmapPool = new BitmapPoolAdapter();
    decoder = new AvifByteBufferBitmapDecoder(bitmapPool);
  }

  @After
  public void tearDown() {
    ShadowAvifDecoder.reset();
  }

  @Test
  public void decode_alpha8BitAvif_withPreferRgb565_selectsArgb8888AndHasAlpha() {
    ShadowAvifDecoder.setInfo(WIDTH, HEIGHT, /* depth= */ 8, /* alphaPresent= */ true);
    Options options = spy(new Options().set(Downsampler.DECODE_FORMAT, DecodeFormat.PREFER_RGB_565));

    Resource<Bitmap> resource = decoder.decode(directAvifBuffer(), WIDTH, HEIGHT, options);

    assertThat(resource).isNotNull();
    Bitmap bitmap = resource.get();
    assertThat(bitmap.getConfig()).isEqualTo(Config.ARGB_8888);
    assertThat(bitmap.hasAlpha()).isTrue();
    assertThat(bitmap.getAllocationByteCount()).isEqualTo(WIDTH * HEIGHT * 4);
    assertThat(ShadowAvifDecoder.getLastDecodeBitmap()).isSameInstanceAs(bitmap);
    verify(options, never()).get(Downsampler.DECODE_FORMAT);
  }

  @Test
  @org.robolectric.annotation.Config(sdk = Build.VERSION_CODES.O)
  public void decode_alpha10BitAvif_withPreferRgb565_onAndroidOPlus_selectsRgbaF16AndHasAlpha() {
    ShadowAvifDecoder.setInfo(WIDTH, HEIGHT, /* depth= */ 10, /* alphaPresent= */ true);
    Options options = new Options().set(Downsampler.DECODE_FORMAT, DecodeFormat.PREFER_RGB_565);

    Resource<Bitmap> resource = decoder.decode(directAvifBuffer(), WIDTH, HEIGHT, options);

    assertThat(resource).isNotNull();
    Bitmap bitmap = resource.get();
    assertThat(bitmap.getConfig()).isEqualTo(Config.RGBA_F16);
    assertThat(bitmap.hasAlpha()).isTrue();
    assertThat(bitmap.getAllocationByteCount()).isEqualTo(WIDTH * HEIGHT * 8);
  }

  @Test
  @org.robolectric.annotation.Config(sdk = Build.VERSION_CODES.O)
  public void decode_alpha12BitAvif_withPreferRgb565_onAndroidOPlus_selectsRgbaF16AndHasAlpha() {
    ShadowAvifDecoder.setInfo(WIDTH, HEIGHT, /* depth= */ 12, /* alphaPresent= */ true);
    Options options = new Options().set(Downsampler.DECODE_FORMAT, DecodeFormat.PREFER_RGB_565);

    Resource<Bitmap> resource = decoder.decode(directAvifBuffer(), WIDTH, HEIGHT, options);

    assertThat(resource).isNotNull();
    Bitmap bitmap = resource.get();
    assertThat(bitmap.getConfig()).isEqualTo(Config.RGBA_F16);
    assertThat(bitmap.hasAlpha()).isTrue();
    assertThat(bitmap.getAllocationByteCount()).isEqualTo(WIDTH * HEIGHT * 8);
  }

  @Test
  @org.robolectric.annotation.Config(sdk = Build.VERSION_CODES.N)
  public void decode_alpha10BitAvif_withPreferRgb565_belowAndroidO_selectsArgb8888AndHasAlpha() {
    ShadowAvifDecoder.setInfo(WIDTH, HEIGHT, /* depth= */ 10, /* alphaPresent= */ true);
    Options options = new Options().set(Downsampler.DECODE_FORMAT, DecodeFormat.PREFER_RGB_565);

    Resource<Bitmap> resource = decoder.decode(directAvifBuffer(), WIDTH, HEIGHT, options);

    assertThat(resource).isNotNull();
    Bitmap bitmap = resource.get();
    assertThat(bitmap.getConfig()).isEqualTo(Config.ARGB_8888);
    assertThat(bitmap.hasAlpha()).isTrue();
    assertThat(bitmap.getAllocationByteCount()).isEqualTo(WIDTH * HEIGHT * 4);
  }

  @Test
  public void decode_opaque8BitAvif_withPreferRgb565_keepsRgb565AndClearsHasAlpha() {
    ShadowAvifDecoder.setInfo(WIDTH, HEIGHT, /* depth= */ 8, /* alphaPresent= */ false);
    Options options = spy(new Options().set(Downsampler.DECODE_FORMAT, DecodeFormat.PREFER_RGB_565));

    Resource<Bitmap> resource = decoder.decode(directAvifBuffer(), WIDTH, HEIGHT, options);

    assertThat(resource).isNotNull();
    Bitmap bitmap = resource.get();
    assertThat(bitmap.getConfig()).isEqualTo(Config.RGB_565);
    assertThat(bitmap.hasAlpha()).isFalse();
    assertThat(bitmap.getAllocationByteCount()).isEqualTo(WIDTH * HEIGHT * 2);
    verify(options, times(1)).get(Downsampler.DECODE_FORMAT);
  }

  @Test
  @org.robolectric.annotation.Config(sdk = Build.VERSION_CODES.O)
  public void decode_opaque10BitAvif_withPreferRgb565_keepsRgb565AndClearsHasAlpha() {
    ShadowAvifDecoder.setInfo(WIDTH, HEIGHT, /* depth= */ 10, /* alphaPresent= */ false);
    Options options = new Options().set(Downsampler.DECODE_FORMAT, DecodeFormat.PREFER_RGB_565);

    Resource<Bitmap> resource = decoder.decode(directAvifBuffer(), WIDTH, HEIGHT, options);

    assertThat(resource).isNotNull();
    Bitmap bitmap = resource.get();
    assertThat(bitmap.getConfig()).isEqualTo(Config.RGB_565);
    assertThat(bitmap.hasAlpha()).isFalse();
    assertThat(bitmap.getAllocationByteCount()).isEqualTo(WIDTH * HEIGHT * 2);
  }

  @Test
  public void decode_opaque8BitAvif_withPreferArgb8888AndLruBitmapPoolHit_clearsNormalizedAlpha() {
    LruBitmapPool lruPool = new LruBitmapPool(1024 * 1024);
    Bitmap reused = Bitmap.createBitmap(WIDTH, HEIGHT, Config.ARGB_8888);
    reused.setHasAlpha(true);
    lruPool.put(reused);

    AvifByteBufferBitmapDecoder lruDecoder = new AvifByteBufferBitmapDecoder(lruPool);
    ShadowAvifDecoder.setInfo(WIDTH, HEIGHT, /* depth= */ 8, /* alphaPresent= */ false);
    Options options = new Options().set(Downsampler.DECODE_FORMAT, DecodeFormat.PREFER_ARGB_8888);

    Resource<Bitmap> resource = lruDecoder.decode(directAvifBuffer(), WIDTH, HEIGHT, options);

    assertThat(resource).isNotNull();
    assertThat(lruPool.hitCount()).isEqualTo(1);
    Bitmap bitmap = resource.get();
    assertThat(bitmap).isSameInstanceAs(reused);
    assertThat(bitmap.getConfig()).isEqualTo(Config.ARGB_8888);
    assertThat(bitmap.hasAlpha()).isFalse();
  }

  @Test
  public void decode_opaqueAvif_withPreferRgb565AndLruBitmapPoolHit_clearsNormalizedAlpha() {
    LruBitmapPool lruPool = new LruBitmapPool(1024 * 1024);
    Bitmap reused = Bitmap.createBitmap(WIDTH, HEIGHT, Config.RGB_565);
    lruPool.put(reused);

    AvifByteBufferBitmapDecoder lruDecoder = new AvifByteBufferBitmapDecoder(lruPool);
    ShadowAvifDecoder.setInfo(WIDTH, HEIGHT, /* depth= */ 8, /* alphaPresent= */ false);
    Options options = new Options().set(Downsampler.DECODE_FORMAT, DecodeFormat.PREFER_RGB_565);

    Resource<Bitmap> resource = lruDecoder.decode(directAvifBuffer(), WIDTH, HEIGHT, options);

    assertThat(resource).isNotNull();
    assertThat(lruPool.hitCount()).isEqualTo(1);
    Bitmap bitmap = resource.get();
    assertThat(bitmap).isSameInstanceAs(reused);
    assertThat(bitmap.getConfig()).isEqualTo(Config.RGB_565);
    assertThat(bitmap.hasAlpha()).isFalse();
  }

  @Test
  public void decode_opaque8BitAvif_withDefaultOptions_selectsArgb8888AndClearsHasAlpha() {
    ShadowAvifDecoder.setInfo(WIDTH, HEIGHT, /* depth= */ 8, /* alphaPresent= */ false);

    Resource<Bitmap> resource = decoder.decode(directAvifBuffer(), WIDTH, HEIGHT, new Options());

    assertThat(resource).isNotNull();
    Bitmap bitmap = resource.get();
    assertThat(bitmap.getConfig()).isEqualTo(Config.ARGB_8888);
    assertThat(bitmap.hasAlpha()).isFalse();
  }

  @Test
  public void decode_alphaAvif_withPoolReturningOpaqueFlaggedBitmap_setsHasAlphaTrue() {
    BitmapPool customPool = mock(BitmapPool.class);
    Bitmap pooledBitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Config.ARGB_8888);
    pooledBitmap.setHasAlpha(false);
    when(customPool.get(WIDTH, HEIGHT, Config.ARGB_8888)).thenReturn(pooledBitmap);

    AvifByteBufferBitmapDecoder customDecoder = new AvifByteBufferBitmapDecoder(customPool);
    ShadowAvifDecoder.setInfo(WIDTH, HEIGHT, /* depth= */ 8, /* alphaPresent= */ true);

    Resource<Bitmap> resource = customDecoder.decode(directAvifBuffer(), WIDTH, HEIGHT, new Options());

    assertThat(resource).isNotNull();
    assertThat(resource.get()).isSameInstanceAs(pooledBitmap);
    assertThat(resource.get().hasAlpha()).isTrue();
    verify(customPool, never()).put(any(Bitmap.class));
  }

  @Test
  @org.robolectric.annotation.Config(sdk = Build.VERSION_CODES.O)
  public void decode_opaque10BitAvif_withDefaultOptions_onAndroidOPlus_selectsRgbaF16Opaque() {
    ShadowAvifDecoder.setInfo(WIDTH, HEIGHT, /* depth= */ 10, /* alphaPresent= */ false);

    Resource<Bitmap> resource = decoder.decode(directAvifBuffer(), WIDTH, HEIGHT, new Options());

    assertThat(resource).isNotNull();
    Bitmap bitmap = resource.get();
    assertThat(bitmap.getConfig()).isEqualTo(Config.RGBA_F16);
    assertThat(bitmap.hasAlpha()).isFalse();
    assertThat(bitmap.getAllocationByteCount()).isEqualTo(WIDTH * HEIGHT * 8);
  }

  @Test
  @org.robolectric.annotation.Config(sdk = Build.VERSION_CODES.N)
  public void decode_opaque10BitAvif_withDefaultOptions_belowAndroidO_selectsArgb8888Opaque() {
    ShadowAvifDecoder.setInfo(WIDTH, HEIGHT, /* depth= */ 10, /* alphaPresent= */ false);

    Resource<Bitmap> resource = decoder.decode(directAvifBuffer(), WIDTH, HEIGHT, new Options());

    assertThat(resource).isNotNull();
    Bitmap bitmap = resource.get();
    assertThat(bitmap.getConfig()).isEqualTo(Config.ARGB_8888);
    assertThat(bitmap.hasAlpha()).isFalse();
  }

  @Test
  public void decode_whenGetInfoFails_returnsNullWithoutAllocatingBitmap() {
    BitmapPool mockPool = mock(BitmapPool.class);
    AvifByteBufferBitmapDecoder mockPoolDecoder = new AvifByteBufferBitmapDecoder(mockPool);
    ShadowAvifDecoder.setGetInfoResult(false);

    Resource<Bitmap> resource =
        mockPoolDecoder.decode(directAvifBuffer(), WIDTH, HEIGHT, new Options());

    assertThat(resource).isNull();
    assertThat(ShadowAvifDecoder.getGetInfoCalls()).isEqualTo(1);
    assertThat(ShadowAvifDecoder.getDecodeCalls()).isEqualTo(0);
    verifyNoInteractions(mockPool);
  }

  @Test
  public void decode_whenAvifDecodeFails_returnsBitmapToPoolAndReturnsNull() {
    BitmapPool mockPool = mock(BitmapPool.class);
    Bitmap allocated = Bitmap.createBitmap(WIDTH, HEIGHT, Config.ARGB_8888);
    when(mockPool.get(WIDTH, HEIGHT, Config.ARGB_8888)).thenReturn(allocated);
    AvifByteBufferBitmapDecoder mockPoolDecoder = new AvifByteBufferBitmapDecoder(mockPool);
    ShadowAvifDecoder.setInfo(WIDTH, HEIGHT, /* depth= */ 8, /* alphaPresent= */ true);
    ShadowAvifDecoder.setDecodeResult(false);

    Options options = new Options().set(Downsampler.DECODE_FORMAT, DecodeFormat.PREFER_RGB_565);
    Resource<Bitmap> resource =
        mockPoolDecoder.decode(directAvifBuffer(), WIDTH, HEIGHT, options);

    assertThat(resource).isNull();
    verify(mockPool).get(WIDTH, HEIGHT, Config.ARGB_8888);
    verify(mockPool).put(allocated);
  }

  @Test
  public void decode_whenAvifDecodeFails_withLruBitmapPool_returnsBitmapToPoolForReuse() {
    LruBitmapPool lruPool = new LruBitmapPool(1024 * 1024);
    AvifByteBufferBitmapDecoder lruDecoder = new AvifByteBufferBitmapDecoder(lruPool);
    ShadowAvifDecoder.setInfo(WIDTH, HEIGHT, /* depth= */ 8, /* alphaPresent= */ true);
    ShadowAvifDecoder.setDecodeResult(false);

    Options options = new Options().set(Downsampler.DECODE_FORMAT, DecodeFormat.PREFER_RGB_565);
    assertThat(lruDecoder.decode(directAvifBuffer(), WIDTH, HEIGHT, options)).isNull();
    assertThat(lruPool.getCurrentSize()).isEqualTo(WIDTH * HEIGHT * 4L);

    ShadowAvifDecoder.setDecodeResult(true);
    Resource<Bitmap> retry = lruDecoder.decode(directAvifBuffer(), WIDTH, HEIGHT, options);
    assertThat(retry).isNotNull();
    assertThat(lruPool.hitCount()).isEqualTo(1);
    assertThat(retry.get().getConfig()).isEqualTo(Config.ARGB_8888);
    assertThat(retry.get().hasAlpha()).isTrue();
  }

  @Test
  public void decode_heapAndNonZeroPositionBuffers_copyAndSliceWithoutMutatingPosition() {
    byte[] payload = new byte[] {10, 20, 30, 40, 50, 60};
    ByteBuffer heapBuffer = ByteBuffer.wrap(payload);
    heapBuffer.position(2);

    ShadowAvifDecoder.setInfo(WIDTH, HEIGHT, /* depth= */ 8, /* alphaPresent= */ false);
    Resource<Bitmap> heapResult = decoder.decode(heapBuffer, WIDTH, HEIGHT, new Options());

    assertThat(heapResult).isNotNull();
    assertThat(heapBuffer.position()).isEqualTo(2);
    assertThat(ShadowAvifDecoder.getLastInfoBuffer().isDirect()).isTrue();
    assertThat(ShadowAvifDecoder.getLastInfoLength()).isEqualTo(4);
    assertThat(ShadowAvifDecoder.getLastDecodeBuffer().isDirect()).isTrue();
    assertThat(ShadowAvifDecoder.getLastDecodeBuffer().position()).isEqualTo(0);
    assertThat(ShadowAvifDecoder.getLastDecodeLength()).isEqualTo(4);
    assertThat(ShadowAvifDecoder.getLastDecodeBuffer().get(0)).isEqualTo((byte) 30);

    ByteBuffer offsetSlice = ByteBuffer.wrap(payload);
    offsetSlice.position(1);
    ByteBuffer slicedHeap = offsetSlice.slice();
    slicedHeap.position(2);
    Resource<Bitmap> slicedHeapResult = decoder.decode(slicedHeap, WIDTH, HEIGHT, new Options());
    assertThat(slicedHeapResult).isNotNull();
    assertThat(slicedHeap.position()).isEqualTo(2);
    assertThat(ShadowAvifDecoder.getLastDecodeBuffer().isDirect()).isTrue();
    assertThat(ShadowAvifDecoder.getLastDecodeLength()).isEqualTo(3);
    assertThat(ShadowAvifDecoder.getLastDecodeBuffer().get(0)).isEqualTo((byte) 40);

    ByteBuffer readOnlyHeap = ByteBuffer.wrap(payload).asReadOnlyBuffer();
    readOnlyHeap.position(1);
    Resource<Bitmap> readOnlyResult = decoder.decode(readOnlyHeap, WIDTH, HEIGHT, new Options());
    assertThat(readOnlyResult).isNotNull();
    assertThat(readOnlyHeap.position()).isEqualTo(1);
    assertThat(ShadowAvifDecoder.getLastDecodeBuffer().isDirect()).isTrue();
    assertThat(ShadowAvifDecoder.getLastDecodeLength()).isEqualTo(5);
    assertThat(ShadowAvifDecoder.getLastDecodeBuffer().get(0)).isEqualTo((byte) 20);

    ByteBuffer directSliceSource = ByteBuffer.allocateDirect(6);
    directSliceSource.put(payload);
    directSliceSource.position(3);
    Resource<Bitmap> directSliceResult =
        decoder.decode(directSliceSource, WIDTH, HEIGHT, new Options());
    assertThat(directSliceResult).isNotNull();
    assertThat(directSliceSource.position()).isEqualTo(3);
    assertThat(ShadowAvifDecoder.getLastDecodeBuffer().isDirect()).isTrue();
    assertThat(ShadowAvifDecoder.getLastDecodeLength()).isEqualTo(3);
    assertThat(ShadowAvifDecoder.getLastDecodeBuffer().get(0)).isEqualTo((byte) 40);
  }

  @Test
  public void streamDecoder_alphaAvif_withPreferRgb565_selectsArgb8888AndHasAlpha()
      throws IOException {
    ShadowAvifDecoder.setInfo(WIDTH, HEIGHT, /* depth= */ 8, /* alphaPresent= */ true);
    AvifStreamBitmapDecoder streamDecoder =
        new AvifStreamBitmapDecoder(
            Collections.singletonList(new DefaultImageHeaderParser()), decoder, new LruArrayPool());
    Options options = new Options().set(Downsampler.DECODE_FORMAT, DecodeFormat.PREFER_RGB_565);

    Resource<Bitmap> resource =
        streamDecoder.decode(new ByteArrayInputStream(avifHeaderBytes()), WIDTH, HEIGHT, options);

    assertThat(resource).isNotNull();
    assertThat(resource.get().getConfig()).isEqualTo(Config.ARGB_8888);
    assertThat(resource.get().hasAlpha()).isTrue();
  }

  @Test
  public void streamDecoder_opaqueAvif_withPreferRgb565_selectsRgb565AndClearsHasAlpha()
      throws IOException {
    ShadowAvifDecoder.setInfo(WIDTH, HEIGHT, /* depth= */ 8, /* alphaPresent= */ false);
    AvifStreamBitmapDecoder streamDecoder =
        new AvifStreamBitmapDecoder(
            Collections.singletonList(new DefaultImageHeaderParser()), decoder, new LruArrayPool());
    Options options = new Options().set(Downsampler.DECODE_FORMAT, DecodeFormat.PREFER_RGB_565);

    Resource<Bitmap> resource =
        streamDecoder.decode(new ByteArrayInputStream(avifHeaderBytes()), WIDTH, HEIGHT, options);

    assertThat(resource).isNotNull();
    assertThat(resource.get().getConfig()).isEqualTo(Config.RGB_565);
    assertThat(resource.get().hasAlpha()).isFalse();
  }

  @Test
  public void handles_identifiesAvifAndNonAvifHeaders() throws IOException {
    byte[] avif = avifHeaderBytes();
    byte[] nonAvif = new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};

    assertThat(decoder.handles(ByteBuffer.wrap(avif), new Options())).isTrue();
    assertThat(decoder.handles(ByteBuffer.wrap(nonAvif), new Options())).isFalse();

    AvifStreamBitmapDecoder streamDecoder =
        new AvifStreamBitmapDecoder(
            Collections.singletonList(new DefaultImageHeaderParser()), decoder, new LruArrayPool());
    assertThat(streamDecoder.handles(new ByteArrayInputStream(avif), new Options())).isTrue();
    assertThat(streamDecoder.handles(new ByteArrayInputStream(nonAvif), new Options())).isFalse();
  }

  @Test
  public void handles_zeroAndNonZeroPositionBuffers_preservesPosition() throws IOException {
    byte[] avif = avifHeaderBytes();
    byte[] prefixed = new byte[4 + avif.length];
    System.arraycopy(avif, 0, prefixed, 4, avif.length);

    ByteBuffer zeroPosHeap = ByteBuffer.wrap(avif);
    assertThat(decoder.handles(zeroPosHeap, new Options())).isTrue();
    assertThat(zeroPosHeap.position()).isEqualTo(0);

    ByteBuffer zeroPosDirect = directAvifBuffer();
    assertThat(decoder.handles(zeroPosDirect, new Options())).isTrue();
    assertThat(zeroPosDirect.position()).isEqualTo(0);

    ByteBuffer nonZeroPosHeap = ByteBuffer.wrap(prefixed);
    nonZeroPosHeap.position(4);
    assertThat(decoder.handles(nonZeroPosHeap, new Options())).isTrue();
    assertThat(nonZeroPosHeap.position()).isEqualTo(4);

    ByteBuffer nonZeroPosDirect = ByteBuffer.allocateDirect(prefixed.length);
    nonZeroPosDirect.put(prefixed);
    nonZeroPosDirect.position(4);
    assertThat(decoder.handles(nonZeroPosDirect, new Options())).isTrue();
    assertThat(nonZeroPosDirect.position()).isEqualTo(4);
  }

  @Test
  public void streamDecoder_decodesRepeatedMultiChunkStreams_reusesLruArrayPoolBuffers()
      throws IOException {
    ShadowAvifDecoder.setInfo(WIDTH, HEIGHT, /* depth= */ 8, /* alphaPresent= */ false);
    TrackingLruArrayPool trackingPool = new TrackingLruArrayPool(new LruArrayPool());
    AvifStreamBitmapDecoder streamDecoder =
        new AvifStreamBitmapDecoder(
            Collections.singletonList(new DefaultImageHeaderParser()), decoder, trackingPool);

    byte[] header = avifHeaderBytes();
    byte[] payload = new byte[4 * 16384 + 123];
    System.arraycopy(header, 0, payload, 0, header.length);
    payload[16384] = 0x5A;
    payload[payload.length - 1] = 0x3C;

    Resource<Bitmap> first =
        streamDecoder.decode(new ByteArrayInputStream(payload), WIDTH, HEIGHT, new Options());
    assertThat(first).isNotNull();
    assertThat(ShadowAvifDecoder.getLastDecodeBuffer().isDirect()).isTrue();
    assertThat(ShadowAvifDecoder.getLastDecodeBuffer().position()).isEqualTo(0);
    assertThat(ShadowAvifDecoder.getLastDecodeLength()).isEqualTo(payload.length);
    assertThat(ShadowAvifDecoder.getLastDecodeBuffer().get(16384)).isEqualTo((byte) 0x5A);
    assertThat(ShadowAvifDecoder.getLastDecodeBuffer().get(payload.length - 1))
        .isEqualTo((byte) 0x3C);

    assertThat(trackingPool.getCalls).isEqualTo(5);
    assertThat(trackingPool.putCalls).isEqualTo(5);
    Set<byte[]> firstReturned = trackingPool.snapshotReturnedArrays();
    assertThat(firstReturned).hasSize(5);

    trackingPool.resetTracking();
    Resource<Bitmap> second =
        streamDecoder.decode(new ByteArrayInputStream(payload), WIDTH, HEIGHT, new Options());
    assertThat(second).isNotNull();
    assertThat(trackingPool.getCalls).isEqualTo(5);
    assertThat(trackingPool.putCalls).isEqualTo(5);
    Set<byte[]> secondRented = trackingPool.snapshotRentedArrays();
    assertThat(secondRented).hasSize(5);
    for (byte[] reused : secondRented) {
      assertThat(firstReturned).contains(reused);
    }
  }

  @Test
  public void streamDecoder_whenStreamReadThrows_returnsRentedBuffersToLruArrayPool() {
    TrackingLruArrayPool trackingPool = new TrackingLruArrayPool(new LruArrayPool());
    AvifStreamBitmapDecoder streamDecoder =
        new AvifStreamBitmapDecoder(
            Collections.singletonList(new DefaultImageHeaderParser()), decoder, trackingPool);
    InputStream failingStream =
        new InputStream() {
          private int readCalls;

          @Override
          public int read() throws IOException {
            throw new IOException("Read failed");
          }

          @Override
          public int read(byte[] b, int off, int len) throws IOException {
            readCalls++;
            if (readCalls > 1) {
              throw new IOException("Read failed on second chunk");
            }
            return len;
          }
        };

    assertThrows(
        IOException.class,
        () -> streamDecoder.decode(failingStream, WIDTH, HEIGHT, new Options()));
    assertThat(trackingPool.getCalls).isEqualTo(2);
    assertThat(trackingPool.putCalls).isEqualTo(2);
    assertThat(trackingPool.snapshotReturnedArrays())
        .containsExactlyElementsIn(trackingPool.snapshotRentedArrays());
  }

  private static final class TrackingLruArrayPool implements ArrayPool {
    private final LruArrayPool delegate;
    private final Set<byte[]> rentedArrays = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<byte[]> returnedArrays = Collections.newSetFromMap(new IdentityHashMap<>());
    private int getCalls;
    private int putCalls;

    TrackingLruArrayPool(LruArrayPool delegate) {
      this.delegate = delegate;
    }

    void resetTracking() {
      getCalls = 0;
      putCalls = 0;
      rentedArrays.clear();
      returnedArrays.clear();
    }

    Set<byte[]> snapshotRentedArrays() {
      Set<byte[]> copy = Collections.newSetFromMap(new IdentityHashMap<>());
      copy.addAll(rentedArrays);
      return copy;
    }

    Set<byte[]> snapshotReturnedArrays() {
      Set<byte[]> copy = Collections.newSetFromMap(new IdentityHashMap<>());
      copy.addAll(returnedArrays);
      return copy;
    }

    @Deprecated
    @Override
    public <T> void put(T array, Class<T> arrayClass) {
      put(array);
    }

    @Override
    public <T> void put(T array) {
      putCalls++;
      if (array instanceof byte[]) {
        returnedArrays.add((byte[]) array);
      }
      delegate.put(array);
    }

    @Override
    public <T> T get(int size, Class<T> arrayClass) {
      getCalls++;
      T result = delegate.get(size, arrayClass);
      if (result instanceof byte[]) {
        rentedArrays.add((byte[]) result);
      }
      return result;
    }

    @Override
    public <T> T getExact(int size, Class<T> arrayClass) {
      getCalls++;
      T result = delegate.getExact(size, arrayClass);
      if (result instanceof byte[]) {
        rentedArrays.add((byte[]) result);
      }
      return result;
    }

    @Override
    public void clearMemory() {
      delegate.clearMemory();
    }

    @Override
    public void trimMemory(int level) {
      delegate.trimMemory(level);
    }
  }

  private static ByteBuffer directAvifBuffer() {
    byte[] bytes = avifHeaderBytes();
    ByteBuffer buffer = ByteBuffer.allocateDirect(bytes.length);
    buffer.put(bytes);
    buffer.flip();
    return buffer;
  }

  private static byte[] avifHeaderBytes() {
    return new byte[] {
      0x00, 0x00, 0x00, 0x18,
      0x66, 0x74, 0x79, 0x70,
      0x61, 0x76, 0x69, 0x66,
      0x00, 0x00, 0x00, 0x00,
      0x6d, 0x69, 0x66, 0x31,
      0x6d, 0x69, 0x61, 0x66
    };
  }
}
