package com.bumptech.glide.corebridge;

import static com.google.common.truth.Truth.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.bumptech.glide.MemoryCategory;
import com.bumptech.glide.Priority;
import com.bumptech.glide.core.CoreMemoryCategory;
import com.bumptech.glide.core.CorePriority;
import com.bumptech.glide.core.MemoryPressure;
import com.bumptech.glide.core.load.CoreDataSource;
import com.bumptech.glide.core.load.CoreDecodeFormat;
import com.bumptech.glide.core.load.CoreEncodeStrategy;
import com.bumptech.glide.core.load.CoreImageType;
import com.bumptech.glide.core.load.CoreKey;
import com.bumptech.glide.core.load.CorePreferredColorSpace;
import com.bumptech.glide.core.load.engine.CoreResource;
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool;
import com.bumptech.glide.core.load.engine.cache.CoreSafeKeyGenerator;
import com.bumptech.glide.core.load.engine.cache.Sha256Digest;
import com.bumptech.glide.core.load.model.CoreDataUrlLoader;
import com.bumptech.glide.core.load.model.CoreGlideUrl;
import com.bumptech.glide.core.load.model.CoreHeaders;
import com.bumptech.glide.core.load.resource.bitmap.CoreDownsampleStrategy;
import com.bumptech.glide.core.load.resource.bitmap.CoreSampleSizeRounding;
import com.bumptech.glide.core.signature.CoreObjectKey;
import com.bumptech.glide.core.util.CoreLruCache;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.DecodeFormat;
import com.bumptech.glide.load.EncodeStrategy;
import com.bumptech.glide.load.ImageHeaderParser.ImageType;
import com.bumptech.glide.load.Key;
import com.bumptech.glide.load.PreferredColorSpace;
import com.bumptech.glide.load.engine.Engine;
import com.bumptech.glide.load.engine.Resource;
import com.bumptech.glide.load.engine.bitmap_recycle.LruArrayPool;
import com.bumptech.glide.load.engine.cache.LruResourceCache;
import com.bumptech.glide.load.engine.cache.SafeKeyGenerator;
import com.bumptech.glide.load.model.DataUrlLoader;
import com.bumptech.glide.load.model.GlideUrl;
import com.bumptech.glide.load.model.ModelLoader;
import com.bumptech.glide.load.resource.bitmap.DefaultImageHeaderParser;
import com.bumptech.glide.load.resource.bitmap.DownsampleStrategy;
import com.bumptech.glide.load.resource.bitmap.DownsampleStrategy.SampleSizeRounding;
import com.bumptech.glide.signature.ObjectKey;
import com.bumptech.glide.testutil.TestResourceUtil;
import com.bumptech.glide.util.LruCache;
import com.google.common.io.ByteStreams;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/** Pure-JVM verification suite for {@code :library} -> {@code :glide-core} facade wiring. */
@RunWith(JUnit4.class)
public final class CoreFacadeBridgeTest {
  @Rule public final TemporaryFolder temporaryFolder = new TemporaryFolder();

  @Test
  public void enumMappers_allSevenEnumsAndRounding_haveExactOrdinalAndNameParity() {
    assertThat(ImageType.values().length).isEqualTo(CoreImageType.values().length);
    for (ImageType value : ImageType.values()) {
      CoreImageType core = CoreEnumMappers.toCore(value);
      assertThat(core.name()).isEqualTo(value.name());
      assertThat(core.ordinal()).isEqualTo(value.ordinal());
      assertThat(core.getHasAlpha()).isEqualTo(value.hasAlpha());
      assertThat(core.isWebp()).isEqualTo(value.isWebp());
      assertThat(CoreEnumMappers.fromCore(core)).isSameInstanceAs(value);
    }

    assertThat(Priority.values().length).isEqualTo(CorePriority.values().length);
    for (Priority value : Priority.values()) {
      CorePriority core = CoreEnumMappers.toCore(value);
      assertThat(core.name()).isEqualTo(value.name());
      assertThat(core.ordinal()).isEqualTo(value.ordinal());
      assertThat(CoreEnumMappers.fromCore(core)).isSameInstanceAs(value);
    }

    assertThat(MemoryCategory.values().length).isEqualTo(CoreMemoryCategory.values().length);
    for (MemoryCategory value : MemoryCategory.values()) {
      CoreMemoryCategory core = CoreEnumMappers.toCore(value);
      assertThat(core.name()).isEqualTo(value.name());
      assertThat(core.ordinal()).isEqualTo(value.ordinal());
      assertThat(core.getMultiplier()).isEqualTo(value.getMultiplier());
      assertThat(CoreEnumMappers.fromCore(core)).isSameInstanceAs(value);
    }

    assertThat(DataSource.values().length).isEqualTo(CoreDataSource.values().length);
    for (DataSource value : DataSource.values()) {
      CoreDataSource core = CoreEnumMappers.toCore(value);
      assertThat(core.name()).isEqualTo(value.name());
      assertThat(core.ordinal()).isEqualTo(value.ordinal());
      assertThat(CoreEnumMappers.fromCore(core)).isSameInstanceAs(value);
    }

    assertThat(DecodeFormat.values().length).isEqualTo(CoreDecodeFormat.values().length);
    for (DecodeFormat value : DecodeFormat.values()) {
      CoreDecodeFormat core = CoreEnumMappers.toCore(value);
      assertThat(core.name()).isEqualTo(value.name());
      assertThat(core.ordinal()).isEqualTo(value.ordinal());
      assertThat(CoreEnumMappers.fromCore(core)).isSameInstanceAs(value);
    }

    assertThat(EncodeStrategy.values().length).isEqualTo(CoreEncodeStrategy.values().length);
    for (EncodeStrategy value : EncodeStrategy.values()) {
      CoreEncodeStrategy core = CoreEnumMappers.toCore(value);
      assertThat(core.name()).isEqualTo(value.name());
      assertThat(core.ordinal()).isEqualTo(value.ordinal());
      assertThat(CoreEnumMappers.fromCore(core)).isSameInstanceAs(value);
    }

    assertThat(PreferredColorSpace.values().length)
        .isEqualTo(CorePreferredColorSpace.values().length);
    for (PreferredColorSpace value : PreferredColorSpace.values()) {
      CorePreferredColorSpace core = CoreEnumMappers.toCore(value);
      assertThat(core.name()).isEqualTo(value.name());
      assertThat(core.ordinal()).isEqualTo(value.ordinal());
      assertThat(CoreEnumMappers.fromCore(core)).isSameInstanceAs(value);
    }

    assertThat(SampleSizeRounding.values().length)
        .isEqualTo(CoreSampleSizeRounding.values().length);
    for (SampleSizeRounding value : SampleSizeRounding.values()) {
      CoreSampleSizeRounding core = CoreEnumMappers.toCore(value);
      assertThat(core.name()).isEqualTo(value.name());
      assertThat(core.ordinal()).isEqualTo(value.ordinal());
      assertThat(CoreEnumMappers.fromCore(core)).isSameInstanceAs(value);
    }
  }

  @Test
  public void trimLevelToMemoryPressure_matchesComponentCallbacksThresholds() {
    assertThat(CoreEnumMappers.trimLevelToMemoryPressure(80)).isEqualTo(MemoryPressure.BACKGROUND);
    assertThat(CoreEnumMappers.trimLevelToMemoryPressure(60)).isEqualTo(MemoryPressure.BACKGROUND);
    assertThat(CoreEnumMappers.trimLevelToMemoryPressure(40)).isEqualTo(MemoryPressure.BACKGROUND);
    assertThat(CoreEnumMappers.trimLevelToMemoryPressure(20)).isEqualTo(MemoryPressure.UI_HIDDEN);
    assertThat(CoreEnumMappers.trimLevelToMemoryPressure(15))
        .isEqualTo(MemoryPressure.RUNNING_CRITICAL);
    assertThat(CoreEnumMappers.trimLevelToMemoryPressure(10)).isNull();
    assertThat(CoreEnumMappers.trimLevelToMemoryPressure(5)).isNull();
  }

  @Test
  public void keyExtendsCoreKey_andSafeKeyGeneratorMatchesCoreSafeKeyGenerator() throws Exception {
    Key javaKey = new ObjectKey("https://example.com/glide-kmp-parity.jpg");
    assertThat(javaKey).isInstanceOf(CoreKey.class);

    SafeKeyGenerator javaGen = new SafeKeyGenerator();
    CoreSafeKeyGenerator coreGen = new CoreSafeKeyGenerator();

    String javaHash = javaGen.getSafeKey(javaKey);
    String coreHash = coreGen.getSafeKey(javaKey);
    assertThat(javaHash).isEqualTo(coreHash);
    assertThat(javaHash).hasLength(64);
    assertThat(javaGen.getSafeKey(javaKey)).isSameInstanceAs(javaHash);

    // Verify bidirectional & re-entrant JvmMessageDigestKeyDigest bridging (both Key fast path and
    // pure CoreKey bridge path).
    MessageDigest mdJavaKey = MessageDigest.getInstance("SHA-256");
    JvmMessageDigestKeyDigest.updateDiskCacheKey(javaKey, mdJavaKey);
    MessageDigest mdPureCoreKey = MessageDigest.getInstance("SHA-256");
    JvmMessageDigestKeyDigest.updateDiskCacheKey(
        new CoreObjectKey("https://example.com/glide-kmp-parity.jpg"), mdPureCoreKey);
    Sha256Digest sha256 = new Sha256Digest();
    javaKey.updateDiskCacheKey(sha256);
    byte[] expected = sha256.digest();
    assertThat(mdJavaKey.digest()).isEqualTo(expected);
    assertThat(mdPureCoreKey.digest()).isEqualTo(expected);
  }

  @Test
  public void coreResourceBridge_roundTripsWithoutDoubleWrapping() {
    final boolean[] recycled = {false};
    Resource<String> javaResource =
        new Resource<String>() {
          @NonNull
          @Override
          public Class<String> getResourceClass() {
            return String.class;
          }

          @NonNull
          @Override
          public String get() {
            return "payload";
          }

          @Override
          public int getSize() {
            return 42;
          }

          @Override
          public void recycle() {
            recycled[0] = true;
          }
        };

    CoreResource<String> core = CoreResourceBridge.toCore(javaResource);
    assertThat(core.get()).isEqualTo("payload");
    assertThat(core.getSize()).isEqualTo(42);
    assertThat(CoreResourceBridge.fromCore(core)).isSameInstanceAs(javaResource);

    core.recycle();
    assertThat(recycled[0]).isTrue();
  }

  @Test
  public void lruCache_delegatesToCoreLruCacheWithReentrantEvictionSafety() {
    List<String> evicted = new ArrayList<>();
    LruCache<String, String> cache =
        new LruCache<String, String>(2) {
          @Override
          protected void onItemEvicted(@NonNull String key, @Nullable String item) {
            evicted.add(key);
            // Re-entrant read inside onItemEvicted must not deadlock.
            assertThat(getMaxSize()).isAtLeast(0L);
          }
        };

    cache.put("a", "1");
    cache.put("b", "2");
    assertThat(cache.get("a")).isEqualTo("1");
    cache.put("c", "3");

    assertThat(evicted).containsExactly("b");
    assertThat(cache.get("b")).isNull();
    assertThat(cache.get("a")).isEqualTo("1");
    assertThat(cache.get("c")).isEqualTo("3");

    // Verify LruCache subclass trimToSize override is still invoked by put()/evict() and
    // setSizeMultiplier().
    final int[] javaTrimCalls = {0};
    LruCache<String, String> javaSubclassCache =
        new LruCache<String, String>(2L) {
          @Override
          protected void trimToSize(long size) {
            javaTrimCalls[0]++;
            super.trimToSize(size);
          }
        };
    javaSubclassCache.put("p", "1");
    javaSubclassCache.put("q", "2");
    javaSubclassCache.put("r", "3");
    assertThat(javaTrimCalls[0]).isEqualTo(1);
    assertThat(javaSubclassCache.get("p")).isNull();
    javaSubclassCache.setSizeMultiplier(0.5f);
    assertThat(javaTrimCalls[0]).isEqualTo(2);
    assertThat(javaSubclassCache.getCurrentSize()).isEqualTo(1L);

    // Verify CoreLruCache subclass trimToSize override is still invoked by put()/evict().
    final int[] trimCalls = {0};
    CoreLruCache<String, String> subclassCache =
        new CoreLruCache<String, String>(2L) {
          @Override
          protected void trimToSize(long size) {
            trimCalls[0]++;
            super.trimToSize(size);
          }
        };
    subclassCache.put("x", "1");
    subclassCache.put("y", "2");
    subclassCache.put("z", "3");
    assertThat(trimCalls[0]).isEqualTo(1);
    assertThat(subclassCache.get("x")).isNull();
    assertThat(subclassCache.get("y")).isEqualTo("2");
    assertThat(subclassCache.get("z")).isEqualTo("3");
  }

  @Test
  public void lruArrayPool_sharesCoreArrayPoolAndTrimsByMemoryPressure() {
    LruArrayPool pool = new LruArrayPool(1024);
    CoreLruArrayPool corePool = pool.getCoreArrayPool();

    byte[] buf = new byte[128];
    pool.put(buf);
    assertThat(corePool.getCurrentSize()).isEqualTo(128);
    assertThat(pool.get(128, byte[].class)).isSameInstanceAs(buf);

    pool.put(new byte[256]);
    pool.put(new int[64]);
    assertThat(corePool.getCurrentSize()).isEqualTo(512);
    pool.trimMemory(40);
    assertThat(corePool.getCurrentSize()).isEqualTo(0);
  }

  @Test
  public void lruResourceCache_trimsByMemoryPressureWithoutAndroidImports() {
    LruResourceCache cache = new LruResourceCache(100);
    cache.put(new ObjectKey("k1"), fixedSizeResource(40));
    cache.put(new ObjectKey("k2"), fixedSizeResource(40));
    assertThat(cache.getCurrentSize()).isEqualTo(80);

    // Low foreground advisory level -> no trim.
    cache.trimMemory(5);
    assertThat(cache.getCurrentSize()).isEqualTo(80);

    // UI_HIDDEN (20) -> trim to maxSize / 2 = 50.
    cache.trimMemory(20);
    assertThat(cache.getCurrentSize()).isEqualTo(40);

    // BACKGROUND (40) -> clear all.
    cache.trimMemory(40);
    assertThat(cache.getCurrentSize()).isEqualTo(0);
  }

  @Test
  public void defaultImageHeaderParser_delegatesFormatsOrientationAndGainmapMpf()
      throws IOException {
    DefaultImageHeaderParser parser = new DefaultImageHeaderParser();
    LruArrayPool pool = new LruArrayPool();

    byte[] gainmapJpeg =
        ByteStreams.toByteArray(
            TestResourceUtil.openResource(DefaultImageHeaderParser.class, "small_gainmap_image.jpg"));
    assertThat(parser.getType(new ByteArrayInputStream(gainmapJpeg))).isEqualTo(ImageType.JPEG);
    assertThat(parser.hasJpegMpf(new ByteArrayInputStream(gainmapJpeg), pool)).isTrue();
    assertThat(parser.hasJpegMpf(ByteBuffer.wrap(gainmapJpeg), pool)).isTrue();

    // Direct ByteBuffer exercises the ByteBufferSource Okio bridge path.
    ByteBuffer direct = ByteBuffer.allocateDirect(gainmapJpeg.length);
    direct.put(gainmapJpeg);
    direct.flip();
    assertThat(parser.getType(direct)).isEqualTo(ImageType.JPEG);
    assertThat(parser.hasJpegMpf(direct, pool)).isTrue();

    byte[] rotatedJpeg =
        ByteStreams.toByteArray(
            TestResourceUtil.openResource(
                DefaultImageHeaderParser.class, "issue387_rotated_jpeg.jpg"));
    assertThat(parser.getOrientation(new ByteArrayInputStream(rotatedJpeg), pool)).isEqualTo(6);
    assertThat(parser.getOrientation(ByteBuffer.wrap(rotatedJpeg), pool)).isEqualTo(6);
  }

  @Test
  public void downsampleStrategy_matchesCoreDownsampleStrategyAcrossAllStrategies() {
    DownsampleStrategy[] javaStrategies = {
      DownsampleStrategy.AT_LEAST,
      DownsampleStrategy.AT_MOST,
      DownsampleStrategy.FIT_CENTER,
      DownsampleStrategy.CENTER_INSIDE,
      DownsampleStrategy.CENTER_OUTSIDE,
      DownsampleStrategy.NONE,
    };
    CoreDownsampleStrategy[] coreStrategies = {
      CoreDownsampleStrategy.Companion.getAT_LEAST(),
      CoreDownsampleStrategy.Companion.getAT_MOST(),
      CoreDownsampleStrategy.Companion.getFIT_CENTER(),
      CoreDownsampleStrategy.Companion.getCENTER_INSIDE(),
      CoreDownsampleStrategy.Companion.getCENTER_OUTSIDE(),
      CoreDownsampleStrategy.Companion.getNONE(),
    };

    for (int i = 0; i < javaStrategies.length; i++) {
      assertThat(javaStrategies[i].getScaleFactor(1000, 500, 300, 200))
          .isEqualTo(coreStrategies[i].getScaleFactor(1000, 500, 300, 200));
      assertThat(
              CoreEnumMappers.toCore(
                  javaStrategies[i].getSampleSizeRounding(1000, 500, 300, 200)))
          .isEqualTo(coreStrategies[i].getSampleSizeRounding(1000, 500, 300, 200));
    }
  }

  @Test
  public void glideUrl_delegatesEncodingToCoreGlideUrlWithZeroAllocAsciiFastPath() {
    String ascii = "https://example.com/images/photo_1.jpg?w=200&h=100";
    GlideUrl asciiUrl = new GlideUrl(ascii);
    assertThat(asciiUrl.toStringUrl()).isSameInstanceAs(ascii);

    String unicode = "https://example.com/café image/🚀.png";
    assertThat(new GlideUrl(unicode).toStringUrl())
        .isEqualTo(new CoreGlideUrl(unicode, CoreHeaders.Companion.getNONE()).toStringUrl());
  }

  @Test
  public void dataUrlLoader_runsPureJvmViaCoreDataUrlLoaderWithoutAndroidBase64() throws Exception {
    String dataUri = "data:image/png;base64, SGVs bG8g V29y bGQ";
    DataUrlLoader.StreamFactory<String> factory = new DataUrlLoader.StreamFactory<>();
    ModelLoader<String, InputStream> loader = factory.build(null);

    assertThat(loader.handles(dataUri)).isTrue();
    assertThat(loader.handles("https://example.com/a.png")).isFalse();

    ModelLoader.LoadData<InputStream> loadData = loader.buildLoadData(dataUri, 100, 100, null);
    assertThat(loadData).isNotNull();
    byte[][] decoded = new byte[1][];
    loadData.fetcher.loadData(
        Priority.NORMAL,
        new com.bumptech.glide.load.data.DataFetcher.DataCallback<InputStream>() {
          @Override
          public void onDataReady(@Nullable InputStream data) {
            try {
              decoded[0] = ByteStreams.toByteArray(data);
            } catch (IOException e) {
              throw new AssertionError(e);
            }
          }

          @Override
          public void onLoadFailed(@NonNull Exception e) {
            throw new AssertionError(e);
          }
        });
    assertThat(decoded[0]).isEqualTo(CoreDataUrlLoader.INSTANCE.decode(dataUri));
    assertThat(new String(decoded[0], StandardCharsets.UTF_8)).isEqualTo("Hello World");
  }

  @Test
  public void coreDiskCacheBridge_mmapFileReadsExactBytes() throws IOException {
    File file = temporaryFolder.newFile("cached.bin");
    byte[] expected = "glide-zero-copy-mmap".getBytes(StandardCharsets.UTF_8);
    try (FileOutputStream fos = new FileOutputStream(file)) {
      fos.write(expected);
    }

    ByteBuffer mapped = CoreDiskCacheBridge.mmapFile(file);
    byte[] actual = new byte[mapped.remaining()];
    mapped.get(actual);
    assertThat(actual).isEqualTo(expected);
  }

  @Test
  public void engine_remainsNonFinalAndMockitoMockable() {
    assertThat(Modifier.isFinal(Engine.class.getModifiers())).isFalse();
    Engine mockEngine = mock(Engine.class);
    mockEngine.clearDiskCache();
    verify(mockEngine).clearDiskCache();
  }

  private static Resource<Object> fixedSizeResource(final int size) {
    return new Resource<Object>() {
      @NonNull
      @Override
      public Class<Object> getResourceClass() {
        return Object.class;
      }

      @NonNull
      @Override
      public Object get() {
        return new Object();
      }

      @Override
      public int getSize() {
        return size;
      }

      @Override
      public void recycle() {
        // No-op.
      }
    };
  }
}
