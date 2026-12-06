package com.bumptech.glide.load;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.content.Context;
import androidx.annotation.NonNull;
import com.bumptech.glide.load.engine.Resource;
import com.bumptech.glide.load.engine.bitmap_recycle.ArrayPool;
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool;
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPoolAdapter;
import com.bumptech.glide.load.engine.bitmap_recycle.LruArrayPool;
import com.bumptech.glide.load.resource.SimpleResource;
import com.bumptech.glide.load.resource.UnitTransformation;
import com.bumptech.glide.load.resource.bitmap.CenterCrop;
import com.bumptech.glide.util.GlideSuppliers.GlideSupplier;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/**
 * Pure-JVM (non-Robolectric) tests for {@link TransformServices}, {@link
 * ContextFreeTransformation}, {@link ContextFreeTransformations}, {@link UnitTransformation}, and
 * {@link MultiTransformation}.
 */
@RunWith(JUnit4.class)
public final class TransformationSpiPureJvmTest {

  @Test
  public void transformServices_empty_returnsNullsAndThrowsOnRequire() {
    TransformServices empty = TransformServices.empty();

    assertThat(empty.getBitmapPool()).isNull();
    assertThat(empty.getArrayPool()).isNull();
    assertThat(empty.getPlatformContext()).isNull();
    assertThrows(IllegalStateException.class, empty::requireBitmapPool);
    assertThrows(IllegalStateException.class, empty::requireArrayPool);
    assertThrows(IllegalStateException.class, empty::requirePlatformContext);
  }

  @Test
  public void transformServices_builderDirectValues_exposesPoolsAndPlatformContext() {
    BitmapPool bitmapPool = new BitmapPoolAdapter();
    ArrayPool arrayPool = new LruArrayPool();
    Object platformContext = new Object();

    TransformServices services =
        TransformServices.builder()
            .setBitmapPool(bitmapPool)
            .setArrayPool(arrayPool)
            .setPlatformContext(platformContext)
            .build();

    assertThat(services.getBitmapPool()).isSameInstanceAs(bitmapPool);
    assertThat(services.requireBitmapPool()).isSameInstanceAs(bitmapPool);
    assertThat(services.getArrayPool()).isSameInstanceAs(arrayPool);
    assertThat(services.requireArrayPool()).isSameInstanceAs(arrayPool);
    assertThat(services.getPlatformContext()).isSameInstanceAs(platformContext);
    assertThat(services.requirePlatformContext()).isSameInstanceAs(platformContext);
  }

  @Test
  public void transformServices_lazySuppliers_areDeferredUntilQueried() {
    final AtomicInteger bitmapSupplierCalls = new AtomicInteger();
    final AtomicInteger arraySupplierCalls = new AtomicInteger();
    final AtomicInteger contextSupplierCalls = new AtomicInteger();
    final BitmapPool bitmapPool = new BitmapPoolAdapter();
    final ArrayPool arrayPool = new LruArrayPool();
    final Object platformContext = new Object();

    TransformServices services =
        TransformServices.builder()
            .setBitmapPoolSupplier(
                new GlideSupplier<BitmapPool>() {
                  @Override
                  public BitmapPool get() {
                    bitmapSupplierCalls.incrementAndGet();
                    return bitmapPool;
                  }
                })
            .setArrayPoolSupplier(
                new GlideSupplier<ArrayPool>() {
                  @Override
                  public ArrayPool get() {
                    arraySupplierCalls.incrementAndGet();
                    return arrayPool;
                  }
                })
            .setPlatformContextSupplier(
                new GlideSupplier<Object>() {
                  @Override
                  public Object get() {
                    contextSupplierCalls.incrementAndGet();
                    return platformContext;
                  }
                })
            .build();

    assertThat(bitmapSupplierCalls.get()).isEqualTo(0);
    assertThat(arraySupplierCalls.get()).isEqualTo(0);
    assertThat(contextSupplierCalls.get()).isEqualTo(0);

    assertThat(services.requireBitmapPool()).isSameInstanceAs(bitmapPool);
    assertThat(services.requireArrayPool()).isSameInstanceAs(arrayPool);
    assertThat(services.requirePlatformContext()).isSameInstanceAs(platformContext);
    assertThat(bitmapSupplierCalls.get()).isEqualTo(1);
    assertThat(arraySupplierCalls.get()).isEqualTo(1);
    assertThat(contextSupplierCalls.get()).isEqualTo(1);
  }

  @Test
  public void transformServices_supplierReturningNull_handledGracefully() {
    TransformServices services =
        TransformServices.builder()
            .setBitmapPoolSupplier(() -> null)
            .setArrayPoolSupplier(() -> null)
            .setPlatformContextSupplier(() -> null)
            .build();

    assertThat(services.getBitmapPool()).isNull();
    assertThat(services.getArrayPool()).isNull();
    assertThat(services.getPlatformContext()).isNull();
    assertThrows(IllegalStateException.class, services::requireBitmapPool);
    assertThrows(IllegalStateException.class, services::requireArrayPool);
    assertThrows(IllegalStateException.class, services::requirePlatformContext);
  }

  @Test
  public void unitTransformation_contextFreeTransform_returnsSameResourceWithoutContext() {
    Resource<String> input = new SimpleResource<>("original");
    UnitTransformation<String> unit = UnitTransformation.get();

    assertThat(ContextFreeTransformations.isContextFree(unit)).isTrue();
    Resource<String> direct = unit.transform(TransformServices.empty(), input, 100, 200);
    Resource<String> dispatched =
        ContextFreeTransformations.transform(unit, TransformServices.empty(), input, 100, 200);

    assertThat(direct).isSameInstanceAs(input);
    assertThat(dispatched).isSameInstanceAs(input);
  }

  @Test
  public void contextFreeTransformations_recognizesSupportedAndRejectsLegacyOnly() {
    LegacyStringTransformation legacy = new LegacyStringTransformation("legacy");

    assertThat(ContextFreeTransformations.isContextFree(UnitTransformation.get())).isTrue();
    assertThat(ContextFreeTransformations.isContextFree(new MultiTransformation<>(legacy)))
        .isTrue();
    assertThat(ContextFreeTransformations.isContextFree(new CenterCrop())).isTrue();
    assertThat(
            ContextFreeTransformations.isContextFree(
                new ContextFreeStringTransformation("custom")))
        .isTrue();
    assertThat(ContextFreeTransformations.isContextFree(legacy)).isFalse();

    assertThrows(
        IllegalArgumentException.class,
        () ->
            ContextFreeTransformations.transform(
                legacy, TransformServices.empty(), new SimpleResource<>("x"), 10, 10));
  }

  @Test
  public void multiTransformation_emptyConstruction_throwsIllegalArgumentException() {
    assertThrows(
        IllegalArgumentException.class, () -> new MultiTransformation<String>());
    assertThrows(
        IllegalArgumentException.class,
        () -> new MultiTransformation<>(Collections.<Transformation<String>>emptyList()));
  }

  @Test
  public void multiTransformation_chainsContextFreeTransformations_andRecyclesIntermediates() {
    final List<String> order = new ArrayList<>();
    TrackingResource initial = new TrackingResource("start");
    final TrackingResource firstOutput = new TrackingResource("after-first");
    final TrackingResource secondOutput = new TrackingResource("after-second");
    final TrackingResource finalOutput = new TrackingResource("after-third");

    Transformation<String> first =
        new ContextFreeStringTransformation(
            "first",
            (services, resource, w, h) -> {
              order.add("first:" + resource.get() + ":" + w + "x" + h);
              return firstOutput;
            });
    Transformation<String> unit = UnitTransformation.get();
    Transformation<String> second =
        new ContextFreeStringTransformation(
            "second",
            (services, resource, w, h) -> {
              order.add("second:" + resource.get());
              return secondOutput;
            });
    Transformation<String> third =
        new ContextFreeStringTransformation(
            "third",
            (services, resource, w, h) -> {
              order.add("third:" + resource.get());
              return finalOutput;
            });

    MultiTransformation<String> nested = new MultiTransformation<>(Arrays.asList(first, unit));
    MultiTransformation<String> multi = new MultiTransformation<>(nested, second, third);

    Resource<String> result = multi.transform(TransformServices.empty(), initial, 64, 128);

    assertThat(result).isSameInstanceAs(finalOutput);
    assertThat(order)
        .containsExactly("first:start:64x128", "second:after-first", "third:after-second")
        .inOrder();
    assertThat(initial.recycled).isFalse();
    assertThat(firstOutput.recycled).isTrue();
    assertThat(secondOutput.recycled).isTrue();
    assertThat(finalOutput.recycled).isFalse();
  }

  @Test
  public void multiTransformation_doesNotRecycleInitialWhenReturnedByFirstTransform() {
    @SuppressWarnings("unchecked")
    Resource<String> initial = mock(Resource.class);
    when(initial.get()).thenReturn("init");
    @SuppressWarnings("unchecked")
    Resource<String> secondOutput = mock(Resource.class);
    when(secondOutput.get()).thenReturn("second");

    Transformation<String> returnsInitial =
        new ContextFreeStringTransformation("same", (services, res, w, h) -> res);
    Transformation<String> replaces =
        new ContextFreeStringTransformation("replace", (services, res, w, h) -> secondOutput);

    MultiTransformation<String> multi = new MultiTransformation<>(returnsInitial, replaces);
    Resource<String> result = multi.transform(TransformServices.empty(), initial, 10, 20);

    assertThat(result).isSameInstanceAs(secondOutput);
    verify(initial, never()).recycle();
    verify(secondOutput, never()).recycle();
  }

  @Test
  public void multiTransformation_mixedContextFreeAndLegacy_usesSpiAndPlatformContextFallback() {
    Context mockContext = mock(Context.class);
    ArrayPool arrayPool = new LruArrayPool();
    TransformServices services =
        TransformServices.builder()
            .setArrayPool(arrayPool)
            .setPlatformContext(mockContext)
            .build();

    final AtomicBoolean contextFreeInvoked = new AtomicBoolean();
    final AtomicBoolean legacyFallbackInvoked = new AtomicBoolean();
    final TrackingResource firstOutput = new TrackingResource("step1");
    final TrackingResource secondOutput = new TrackingResource("step2");

    ContextFreeStringTransformation contextFree =
        new ContextFreeStringTransformation(
            "cf",
            (svc, res, w, h) -> {
              contextFreeInvoked.set(true);
              assertThat(svc.getArrayPool()).isSameInstanceAs(arrayPool);
              return firstOutput;
            });
    LegacyStringTransformation legacy =
        new LegacyStringTransformation("legacy") {
          @NonNull
          @Override
          public Resource<String> transform(
              @NonNull Context context,
              @NonNull Resource<String> resource,
              int outWidth,
              int outHeight) {
            legacyFallbackInvoked.set(true);
            assertThat(context).isSameInstanceAs(mockContext);
            assertThat(resource).isSameInstanceAs(firstOutput);
            return secondOutput;
          }
        };

    TrackingResource initial = new TrackingResource("input");
    MultiTransformation<String> multi = new MultiTransformation<>(contextFree, legacy);

    Resource<String> result = multi.transform(services, initial, 50, 60);

    assertThat(result).isSameInstanceAs(secondOutput);
    assertThat(contextFreeInvoked.get()).isTrue();
    assertThat(legacyFallbackInvoked.get()).isTrue();
    assertThat(initial.recycled).isFalse();
    assertThat(firstOutput.recycled).isTrue();
    assertThat(secondOutput.recycled).isFalse();
  }

  @Test
  public void multiTransformation_legacyChildWithoutPlatformContext_throwsIllegalStateException() {
    LegacyStringTransformation legacy = new LegacyStringTransformation("legacy");
    MultiTransformation<String> multi =
        new MultiTransformation<>(UnitTransformation.<String>get(), legacy);

    IllegalStateException thrown =
        assertThrows(
            IllegalStateException.class,
            () ->
                multi.transform(
                    TransformServices.empty(), new SimpleResource<>("input"), 10, 10));
    assertThat(thrown).hasMessageThat().contains("requires an Android Context");
  }

  private interface ContextFreeAction {
    Resource<String> apply(
        TransformServices services, Resource<String> resource, int outWidth, int outHeight);
  }

  private static final class ContextFreeStringTransformation
      implements Transformation<String>, ContextFreeTransformation<String> {
    private final String id;
    private final ContextFreeAction action;

    ContextFreeStringTransformation(String id) {
      this(id, (services, resource, w, h) -> new SimpleResource<>(resource.get() + ":" + id));
    }

    ContextFreeStringTransformation(String id, ContextFreeAction action) {
      this.id = id;
      this.action = action;
    }

    @NonNull
    @Override
    public Resource<String> transform(
        @NonNull Context context,
        @NonNull Resource<String> resource,
        int outWidth,
        int outHeight) {
      throw new AssertionError("Context-based transform should not be called when SPI is used");
    }

    @NonNull
    @Override
    public Resource<String> transform(
        @NonNull TransformServices services,
        @NonNull Resource<String> resource,
        int outWidth,
        int outHeight) {
      return action.apply(services, resource, outWidth, outHeight);
    }

    @Override
    public void updateDiskCacheKey(@NonNull MessageDigest messageDigest) {
      messageDigest.update(id.getBytes(CHARSET));
    }
  }

  private static class LegacyStringTransformation implements Transformation<String> {
    private final String id;

    LegacyStringTransformation(String id) {
      this.id = id;
    }

    @NonNull
    @Override
    public Resource<String> transform(
        @NonNull Context context,
        @NonNull Resource<String> resource,
        int outWidth,
        int outHeight) {
      return new SimpleResource<>(resource.get() + ":" + id);
    }

    @Override
    public void updateDiskCacheKey(@NonNull MessageDigest messageDigest) {
      messageDigest.update(id.getBytes(CHARSET));
    }
  }

  private static final class TrackingResource implements Resource<String> {
    private final String value;
    boolean recycled;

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
      recycled = true;
    }
  }
}
