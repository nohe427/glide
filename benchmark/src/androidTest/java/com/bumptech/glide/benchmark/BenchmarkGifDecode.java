package com.bumptech.glide.benchmark;

import android.app.Application;
import android.graphics.Bitmap;
import androidx.benchmark.BenchmarkState;
import androidx.benchmark.junit4.BenchmarkRule;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.bumptech.glide.Glide;
import com.bumptech.glide.benchmark.data.DataOpener.ByteArrayBufferOpener;
import com.bumptech.glide.gifdecoder.GifDecoder;
import com.bumptech.glide.gifdecoder.GifHeader;
import com.bumptech.glide.gifdecoder.GifHeaderParser;
import com.bumptech.glide.gifdecoder.StandardGifDecoder;
import com.bumptech.glide.load.ImageHeaderParser;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.engine.bitmap_recycle.LruArrayPool;
import com.bumptech.glide.load.engine.bitmap_recycle.LruBitmapPool;
import com.bumptech.glide.load.resource.bitmap.DefaultImageHeaderParser;
import com.bumptech.glide.load.resource.gif.ByteBufferGifDecoder;
import com.bumptech.glide.load.resource.gif.GifBitmapProvider;
import com.bumptech.glide.load.resource.gif.GifDrawableResource;
import com.bumptech.glide.testutil.TearDownGlide;
import com.google.common.base.Preconditions;
import com.google.common.collect.ImmutableList;
import java.io.IOException;
import java.nio.ByteBuffer;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Microbenchmarks for {@link StandardGifDecoder} frame decoding and {@link ByteBufferGifDecoder}
 * decode throughput.
 */
@RunWith(AndroidJUnit4.class)
public class BenchmarkGifDecode {
  private static final long BITMAP_POOL_SIZE_BYTES = 20L * 1024L * 1024L;
  private static final int ARRAY_POOL_SIZE_BYTES = 4 * 1024 * 1024;

  private final Application app = ApplicationProvider.getApplicationContext();
  @Rule public final TearDownGlide tearDownGlide = new TearDownGlide();
  @Rule public final BenchmarkRule benchmarkRule = new BenchmarkRule();

  private ByteBuffer gifBuffer;
  private GifHeader gifHeader;
  private LruBitmapPool bitmapPool;
  private LruArrayPool arrayPool;
  private GifBitmapProvider bitmapProvider;

  @Before
  public void setUp() throws IOException {
    gifBuffer = new ByteArrayBufferOpener().acquire(R.raw.dl_world_anim);
    GifHeaderParser parser = new GifHeaderParser();
    parser.setData(gifBuffer.asReadOnlyBuffer());
    gifHeader = parser.parseHeader();
    Preconditions.checkState(
        gifHeader.getStatus() == GifDecoder.STATUS_OK && gifHeader.getNumFrames() > 1,
        "Expected valid multi-frame GIF fixture");

    bitmapPool = new LruBitmapPool(BITMAP_POOL_SIZE_BYTES);
    arrayPool = new LruArrayPool(ARRAY_POOL_SIZE_BYTES);
    bitmapProvider = new GifBitmapProvider(bitmapPool, arrayPool);
  }

  @After
  public void tearDown() {
    if (bitmapPool != null) {
      bitmapPool.clearMemory();
    }
    if (arrayPool != null) {
      arrayPool.clearMemory();
    }
  }

  @Test
  public void standardGifDecoderFrameDecode() {
    StandardGifDecoder decoder =
        new StandardGifDecoder(
            bitmapProvider, gifHeader, gifBuffer.asReadOnlyBuffer(), /* sampleSize= */ 1);
    try {
      BenchmarkState state = benchmarkRule.getState();
      while (state.keepRunning()) {
        decoder.advance();
        Bitmap frame = decoder.getNextFrame();
        if (frame == null) {
          throw new IllegalStateException("StandardGifDecoder returned null frame");
        }
        bitmapProvider.release(frame);
      }
    } finally {
      decoder.clear();
    }
  }

  @Test
  public void byteBufferGifDecoderDecode() {
    Glide glide = Glide.get(app);
    ByteBufferGifDecoder decoder =
        new ByteBufferGifDecoder(
            app,
            ImmutableList.<ImageHeaderParser>of(new DefaultImageHeaderParser()),
            glide.getBitmapPool(),
            glide.getArrayPool());
    Options options = new Options();
    ByteBuffer source = gifBuffer.asReadOnlyBuffer();
    int width = gifHeader.getWidth();
    int height = gifHeader.getHeight();

    BenchmarkState state = benchmarkRule.getState();
    while (state.keepRunning()) {
      source.rewind();
      GifDrawableResource resource = decoder.decode(source, width, height, options);
      if (resource == null) {
        throw new IllegalStateException("ByteBufferGifDecoder returned null resource");
      }
      state.pauseTiming();
      try {
        resource.recycle();
      } finally {
        state.resumeTiming();
      }
    }
  }
}
