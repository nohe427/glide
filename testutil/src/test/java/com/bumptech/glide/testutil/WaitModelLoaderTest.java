package com.bumptech.glide.testutil;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;

import android.content.Context;
import android.net.Uri;
import androidx.annotation.NonNull;
import androidx.test.core.app.ApplicationProvider;
import com.bumptech.glide.Glide;
import com.bumptech.glide.GlideBuilder;
import com.bumptech.glide.Priority;
import com.bumptech.glide.Registry;
import com.bumptech.glide.Registry.NoModelLoaderAvailableException;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.ResourceDecoder;
import com.bumptech.glide.load.data.DataFetcher;
import com.bumptech.glide.load.engine.Resource;
import com.bumptech.glide.load.engine.executor.GlideExecutor;
import com.bumptech.glide.load.model.ModelLoader;
import com.bumptech.glide.load.model.ModelLoader.LoadData;
import com.bumptech.glide.load.model.ModelLoaderFactory;
import com.bumptech.glide.load.model.MultiModelLoaderFactory;
import com.bumptech.glide.load.resource.SimpleResource;
import com.bumptech.glide.request.FutureTarget;
import com.bumptech.glide.signature.ObjectKey;
import com.bumptech.glide.testutil.WaitModelLoader.WaitModel;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.function.ThrowingRunnable;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

@RunWith(RobolectricTestRunner.class)
public final class WaitModelLoaderTest {
  private Context context;

  @Before
  public void setUp() {
    context = ApplicationProvider.getApplicationContext();
    Glide.init(
        context,
        new GlideBuilder().setSourceExecutor(GlideExecutor.newUnlimitedSourceExecutor()));
  }

  @After
  public void tearDown() {
    Glide.tearDown();
  }

  @Test
  public void waitOn_heterogeneousModelTypes_resolvesAllWithoutClobbering() {
    Registry registry = Glide.get(context).getRegistry();
    registry.append(ModelA.class, InputStream.class, new PayloadLoaderFactory<>(ModelA.class));
    registry.append(ModelB.class, InputStream.class, new PayloadLoaderFactory<>(ModelB.class));

    WaitModel<ModelA> waitA = WaitModelLoader.waitOn(new ModelA("alpha"));
    WaitModel<ModelB> waitB = WaitModelLoader.waitOn(new ModelB(42));
    WaitModel<String> waitString = WaitModelLoader.waitOn("https://example.com/a.png");
    WaitModel<Uri> waitUri = WaitModelLoader.waitOn(Uri.parse("file:///android_asset/a.png"));
    WaitModel<Integer> waitInt = WaitModelLoader.waitOn(android.R.drawable.star_big_on);

    assertThat(registry.getModelLoaders(waitA)).hasSize(1);
    assertThat(registry.getModelLoaders(waitB)).hasSize(1);
    assertThat(registry.getModelLoaders(waitString)).hasSize(1);
    assertThat(registry.getModelLoaders(waitUri)).hasSize(1);
    assertThat(registry.getModelLoaders(waitInt)).hasSize(1);

    LoadData<?> loadA =
        registry.getModelLoaders(waitA).get(0).buildLoadData(waitA, 10, 10, new Options());
    LoadData<?> loadB =
        registry.getModelLoaders(waitB).get(0).buildLoadData(waitB, 10, 10, new Options());
    LoadData<?> loadString =
        registry.getModelLoaders(waitString).get(0).buildLoadData(waitString, 10, 10, new Options());
    LoadData<?> loadUri =
        registry.getModelLoaders(waitUri).get(0).buildLoadData(waitUri, 10, 10, new Options());
    assertThat(loadA).isNotNull();
    assertThat(loadB).isNotNull();
    assertThat(loadString).isNotNull();
    assertThat(loadUri).isNotNull();
    assertThat(loadA.sourceKey).isEqualTo(new ObjectKey("A:alpha"));
    assertThat(loadB.sourceKey).isEqualTo(new ObjectKey("B:42"));
    assertThat(loadA.alternateKeys).containsExactly(new ObjectKey("alt:A:alpha"));
  }

  @Test
  public void waitOn_heterogeneousModelTypes_loadsUnblockIndependentlyOutOfOrder()
      throws Exception {
    Registry registry = Glide.get(context).getRegistry();
    registry.append(ModelA.class, InputStream.class, new PayloadLoaderFactory<>(ModelA.class));
    registry.append(ModelB.class, InputStream.class, new PayloadLoaderFactory<>(ModelB.class));
    registry.prepend(InputStream.class, String.class, new StringStreamDecoder());

    WaitModel<ModelA> waitA = WaitModelLoader.waitOn(new ModelA("first"));
    WaitModel<ModelB> waitB = WaitModelLoader.waitOn(new ModelB(99));

    FutureTarget<String> futureA = Glide.with(context).as(String.class).load(waitA).submit();
    FutureTarget<String> futureB = Glide.with(context).as(String.class).load(waitB).submit();

    ExecutorService bg = Executors.newSingleThreadExecutor();
    try {
      ExecutionException timeoutA =
          assertThrows(
              ExecutionException.class,
              () -> bg.submit(() -> futureA.get(50, TimeUnit.MILLISECONDS)).get());
      assertThat(timeoutA).hasCauseThat().isInstanceOf(TimeoutException.class);

      ExecutionException timeoutB =
          assertThrows(
              ExecutionException.class,
              () -> bg.submit(() -> futureB.get(50, TimeUnit.MILLISECONDS)).get());
      assertThat(timeoutB).hasCauseThat().isInstanceOf(TimeoutException.class);

      waitB.countDown();
      assertThat(bg.submit(() -> futureB.get(5, TimeUnit.SECONDS)).get()).isEqualTo("B:99");
      assertThat(futureA.isDone()).isFalse();

      waitA.countDown();
      assertThat(bg.submit(() -> futureA.get(5, TimeUnit.SECONDS)).get()).isEqualTo("A:first");
    } finally {
      bg.shutdownNow();
    }
  }

  @Test
  public void waitOn_explicitDataClass_supportsMultipleDataClassesWithoutClobbering() {
    Registry registry = Glide.get(context).getRegistry();
    registry.append(ModelA.class, InputStream.class, new PayloadLoaderFactory<>(ModelA.class));
    registry.append(ModelB.class, ByteBuffer.class, new ByteBufferLoaderFactory());

    WaitModel<ModelA> waitStream = WaitModelLoader.waitOn(new ModelA("stream"));
    WaitModel<ModelB> waitBuffer = WaitModelLoader.waitOn(new ModelB(7), ByteBuffer.class);

    List<ModelLoader<WaitModel<ModelA>, ?>> streamLoaders = registry.getModelLoaders(waitStream);
    List<ModelLoader<WaitModel<ModelB>, ?>> bufferLoaders = registry.getModelLoaders(waitBuffer);

    assertThat(streamLoaders).hasSize(1);
    assertThat(bufferLoaders).hasSize(1);
    LoadData<?> bufferData =
        bufferLoaders.get(0).buildLoadData(waitBuffer, 10, 10, new Options());
    assertThat(bufferData).isNotNull();
    assertThat(bufferData.fetcher.getDataClass()).isEqualTo(ByteBuffer.class);
  }

  @Test
  public void waitOn_unsupportedModelType_throwsNoModelLoaderAvailableInsteadOfClassCast() {
    WaitModel<UnsupportedModel> waitModel = WaitModelLoader.waitOn(new UnsupportedModel());
    Registry registry = Glide.get(context).getRegistry();

    assertThrows(
        NoModelLoaderAvailableException.class,
        new ThrowingRunnable() {
          @Override
          public void run() {
            registry.getModelLoaders(waitModel);
          }
        });
  }

  @Test
  public void waitOn_afterGlideTearDown_registersOnNewRegistry() {
    Registry firstRegistry = Glide.get(context).getRegistry();
    firstRegistry.append(ModelA.class, InputStream.class, new PayloadLoaderFactory<>(ModelA.class));
    WaitModel<ModelA> first = WaitModelLoader.waitOn(new ModelA("one"));
    assertThat(firstRegistry.getModelLoaders(first)).hasSize(1);

    Glide.tearDown();
    Glide.init(
        context,
        new GlideBuilder().setSourceExecutor(GlideExecutor.newUnlimitedSourceExecutor()));

    Registry secondRegistry = Glide.get(context).getRegistry();
    secondRegistry.append(ModelB.class, InputStream.class, new PayloadLoaderFactory<>(ModelB.class));
    WaitModel<ModelB> second = WaitModelLoader.waitOn(new ModelB(2));
    assertThat(secondRegistry.getModelLoaders(second)).hasSize(1);
  }

  @Test
  @SuppressWarnings({"rawtypes", "unchecked"})
  public void waitOn_afterExternalRegistryReplacement_reRegistersFactory() {
    Registry registry = Glide.get(context).getRegistry();
    registry.append(ModelA.class, InputStream.class, new PayloadLoaderFactory<>(ModelA.class));
    WaitModelLoader.waitOn(new ModelA("before-replace"));

    registry.replace(
        (Class) WaitModel.class,
        InputStream.class,
        new ModelLoaderFactory<WaitModel<?>, InputStream>() {
          @NonNull
          @Override
          public ModelLoader<WaitModel<?>, InputStream> build(
              @NonNull MultiModelLoaderFactory multiFactory) {
            return new ModelLoader<WaitModel<?>, InputStream>() {
              @Override
              public LoadData<InputStream> buildLoadData(
                  @NonNull WaitModel<?> model, int width, int height, @NonNull Options options) {
                return null;
              }

              @Override
              public boolean handles(@NonNull WaitModel<?> model) {
                return false;
              }
            };
          }

          @Override
          public void teardown() {}
        });

    WaitModel<ModelA> afterReplace = WaitModelLoader.waitOn(new ModelA("after-replace"));
    assertThat(registry.getModelLoaders(afterReplace)).hasSize(1);
  }

  @Test
  public void waitModel_countDownTwice_throwsIllegalStateException() {
    WaitModel<String> waitModel = WaitModelLoader.waitOn("model");
    waitModel.countDown();
    assertThrows(IllegalStateException.class, waitModel::countDown);
  }

  @Test
  public void waitFetcher_loadData_blocksUntilLatchCountDown() {
    Registry registry = Glide.get(context).getRegistry();
    registry.append(ModelA.class, InputStream.class, new PayloadLoaderFactory<>(ModelA.class));

    WaitModel<ModelA> waitModel = WaitModelLoader.waitOn(new ModelA("payload"));
    ModelLoader<WaitModel<ModelA>, ?> loader = registry.getModelLoaders(waitModel).get(0);
    LoadData<?> loadData = loader.buildLoadData(waitModel, 10, 10, new Options());
    assertThat(loadData).isNotNull();

    CountDownLatch completed = new CountDownLatch(1);
    Thread loaderThread =
        new Thread(
            () ->
                loadData.fetcher.loadData(
                    Priority.NORMAL,
                    new DataFetcher.DataCallback<Object>() {
                      @Override
                      public void onDataReady(Object data) {
                        completed.countDown();
                      }

                      @Override
                      public void onLoadFailed(@NonNull Exception e) {
                        // Not expected.
                      }
                    }));
    loaderThread.start();

    assertThat(completed.getCount()).isEqualTo(1);
    waitModel.countDown();
    ConcurrencyHelper.waitOnLatch(completed);
  }

  private interface PayloadModel {
    String payload();
  }

  private static final class ModelA implements PayloadModel {
    private final String value;

    ModelA(String value) {
      this.value = value;
    }

    @Override
    public String payload() {
      return "A:" + value;
    }
  }

  private static final class ModelB implements PayloadModel {
    private final int value;

    ModelB(int value) {
      this.value = value;
    }

    @Override
    public String payload() {
      return "B:" + value;
    }
  }

  private static final class UnsupportedModel {}

  private static final class PayloadLoaderFactory<T extends PayloadModel>
      implements ModelLoaderFactory<T, InputStream> {
    private final Class<T> modelClass;

    PayloadLoaderFactory(Class<T> modelClass) {
      this.modelClass = modelClass;
    }

    @NonNull
    @Override
    public ModelLoader<T, InputStream> build(@NonNull MultiModelLoaderFactory multiFactory) {
      return new ModelLoader<T, InputStream>() {
        @Override
        public LoadData<InputStream> buildLoadData(
            @NonNull T model, int width, int height, @NonNull Options options) {
          String payload = model.payload();
          return new LoadData<>(
              new ObjectKey(payload),
              Collections.singletonList(new ObjectKey("alt:" + payload)),
              new DataFetcher<InputStream>() {
                @Override
                public void loadData(
                    @NonNull Priority priority,
                    @NonNull DataCallback<? super InputStream> callback) {
                  callback.onDataReady(
                      new ByteArrayInputStream(payload.getBytes(StandardCharsets.UTF_8)));
                }

                @Override
                public void cleanup() {}

                @Override
                public void cancel() {}

                @NonNull
                @Override
                public Class<InputStream> getDataClass() {
                  return InputStream.class;
                }

                @NonNull
                @Override
                public DataSource getDataSource() {
                  return DataSource.LOCAL;
                }
              });
        }

        @Override
        public boolean handles(@NonNull T model) {
          return modelClass.isInstance(model);
        }
      };
    }

    @Override
    public void teardown() {}
  }

  private static final class ByteBufferLoaderFactory
      implements ModelLoaderFactory<ModelB, ByteBuffer> {
    @NonNull
    @Override
    public ModelLoader<ModelB, ByteBuffer> build(@NonNull MultiModelLoaderFactory multiFactory) {
      return new ModelLoader<ModelB, ByteBuffer>() {
        @Override
        public LoadData<ByteBuffer> buildLoadData(
            @NonNull ModelB model, int width, int height, @NonNull Options options) {
          return new LoadData<>(
              new ObjectKey(model.payload()),
              new DataFetcher<ByteBuffer>() {
                @Override
                public void loadData(
                    @NonNull Priority priority,
                    @NonNull DataCallback<? super ByteBuffer> callback) {
                  callback.onDataReady(
                      ByteBuffer.wrap(model.payload().getBytes(StandardCharsets.UTF_8)));
                }

                @Override
                public void cleanup() {}

                @Override
                public void cancel() {}

                @NonNull
                @Override
                public Class<ByteBuffer> getDataClass() {
                  return ByteBuffer.class;
                }

                @NonNull
                @Override
                public DataSource getDataSource() {
                  return DataSource.LOCAL;
                }
              });
        }

        @Override
        public boolean handles(@NonNull ModelB model) {
          return true;
        }
      };
    }

    @Override
    public void teardown() {}
  }

  private static final class StringStreamDecoder implements ResourceDecoder<InputStream, String> {
    @Override
    public boolean handles(@NonNull InputStream source, @NonNull Options options) {
      return true;
    }

    @Override
    public Resource<String> decode(
        @NonNull InputStream source, int width, int height, @NonNull Options options)
        throws IOException {
      return new SimpleResource<>(TestUtil.isToString(source));
    }
  }
}
