package com.bumptech.glide.load.engine;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.ResourceDecoder;
import com.bumptech.glide.load.data.DataRewinder;
import com.bumptech.glide.load.resource.transcode.ResourceTranscoder;
import com.bumptech.glide.util.pool.FactoryPools;
import com.bumptech.glide.util.pool.GlidePool;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/** Pure-JVM regression tests for {@link DecodePath} resource cleanup. */
@RunWith(JUnit4.class)
public final class DecodePathTest {

  private final GlidePool<List<Throwable>> listPool = FactoryPools.threadSafeGlideList(2);

  @Test
  public void decode_whenTranscoderReturnsNull_recyclesTransformedResourceOnce()
      throws GlideException {
    TrackingResource decoded = new TrackingResource("decoded");
    TrackingResource transformed = new TrackingResource("transformed");
    DecodePath<String, String, byte[]> path =
        newPath(
            decoded,
            new ResourceTranscoder<String, byte[]>() {
              @Nullable
              @Override
              public Resource<byte[]> transcode(
                  @NonNull Resource<String> toTranscode, @NonNull Options options) {
                return null;
              }
            });

    Resource<byte[]> result =
        path.decode(rewinder("input"), 100, 100, new Options(), ignored -> transformed);

    assertThat(result).isNull();
    assertThat(transformed.recycleCount.get()).isEqualTo(1);
    assertThat(decoded.recycleCount.get()).isEqualTo(0);
  }

  @Test
  public void decode_whenTranscoderThrowsRuntimeException_recyclesTransformedOnceAndPropagates() {
    TrackingResource decoded = new TrackingResource("decoded");
    TrackingResource transformed = new TrackingResource("transformed");
    DecodePath<String, String, byte[]> path =
        newPath(
            decoded,
            new ResourceTranscoder<String, byte[]>() {
              @Nullable
              @Override
              public Resource<byte[]> transcode(
                  @NonNull Resource<String> toTranscode, @NonNull Options options) {
                throw new IllegalStateException("transcode boom");
              }
            });

    IllegalStateException thrown =
        assertThrows(
            IllegalStateException.class,
            () -> path.decode(rewinder("input"), 100, 100, new Options(), ignored -> transformed));

    assertThat(thrown).hasMessageThat().isEqualTo("transcode boom");
    assertThat(transformed.recycleCount.get()).isEqualTo(1);
    assertThat(decoded.recycleCount.get()).isEqualTo(0);
  }

  @Test
  public void decode_whenTranscoderSucceeds_doesNotRecycleTransformedResource()
      throws GlideException {
    TrackingResource decoded = new TrackingResource("decoded");
    TrackingResource transformed = new TrackingResource("transformed");
    @SuppressWarnings("unchecked")
    Resource<byte[]> transcoded = mock(Resource.class);
    DecodePath<String, String, byte[]> path =
        newPath(decoded, (toTranscode, options) -> transcoded);

    Resource<byte[]> result =
        path.decode(rewinder("input"), 100, 100, new Options(), ignored -> transformed);

    assertThat(result).isSameInstanceAs(transcoded);
    assertThat(transformed.recycleCount.get()).isEqualTo(0);
  }

  @Test
  public void decode_whenTransformedIsLockedResourceAndTranscoderReturnsNull_defersRecycle()
      throws GlideException {
    TrackingResource raw = new TrackingResource("raw");
    LockedResource<String> locked = LockedResource.obtain(raw);
    DecodePath<String, String, byte[]> path = newPath(raw, (toTranscode, options) -> null);

    Resource<byte[]> result =
        path.decode(rewinder("input"), 100, 100, new Options(), ignored -> locked);

    assertThat(result).isNull();
    assertThat(raw.recycleCount.get()).isEqualTo(0);

    locked.recycle();
    assertThat(raw.recycleCount.get()).isEqualTo(0);
    locked.unlock();
    assertThat(raw.recycleCount.get()).isEqualTo(1);
  }

  @Test
  public void decode_whenTransformedIsLockedResourceAndTranscoderThrows_defersRecycle() {
    TrackingResource raw = new TrackingResource("raw");
    LockedResource<String> locked = LockedResource.obtain(raw);
    DecodePath<String, String, byte[]> path =
        newPath(
            raw,
            (toTranscode, options) -> {
              throw new IllegalStateException("locked transcode boom");
            });

    IllegalStateException thrown =
        assertThrows(
            IllegalStateException.class,
            () -> path.decode(rewinder("input"), 100, 100, new Options(), ignored -> locked));

    assertThat(thrown).hasMessageThat().isEqualTo("locked transcode boom");
    assertThat(raw.recycleCount.get()).isEqualTo(0);

    locked.recycle();
    assertThat(raw.recycleCount.get()).isEqualTo(0);
    locked.unlock();
    assertThat(raw.recycleCount.get()).isEqualTo(1);
  }

  private DecodePath<String, String, byte[]> newPath(
      Resource<String> decoded, ResourceTranscoder<String, byte[]> transcoder) {
    ResourceDecoder<String, String> decoder =
        new ResourceDecoder<String, String>() {
          @Override
          public boolean handles(@NonNull String source, @NonNull Options options) {
            return true;
          }

          @Override
          public Resource<String> decode(
              @NonNull String source, int width, int height, @NonNull Options options) {
            return decoded;
          }
        };
    return new DecodePath<>(
        String.class,
        String.class,
        byte[].class,
        Collections.singletonList(decoder),
        transcoder,
        listPool);
  }

  @SuppressWarnings("unchecked")
  private static DataRewinder<String> rewinder(String data) {
    DataRewinder<String> rewinder = mock(DataRewinder.class);
    try {
      when(rewinder.rewindAndGet()).thenReturn(data);
    } catch (java.io.IOException e) {
      throw new AssertionError(e);
    }
    return rewinder;
  }

  private static final class TrackingResource implements Resource<String> {
    final AtomicInteger recycleCount = new AtomicInteger();
    private final String value;

    TrackingResource(String value) {
      this.value = value;
    }

    @NonNull
    @Override
    public Class<String> getResourceClass() {
      return String.class;
    }

    @NonNull
    @Override
    public String get() {
      return value;
    }

    @Override
    public int getSize() {
      return value.length();
    }

    @Override
    public void recycle() {
      if (recycleCount.incrementAndGet() > 1) {
        throw new IllegalStateException("Double recycle detected");
      }
    }
  }
}
