package com.bumptech.glide.testutil;

import androidx.annotation.GuardedBy;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.core.app.ApplicationProvider;
import com.bumptech.glide.Glide;
import com.bumptech.glide.Priority;
import com.bumptech.glide.Registry;
import com.bumptech.glide.Registry.NoModelLoaderAvailableException;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.data.DataFetcher;
import com.bumptech.glide.load.model.ModelLoader;
import com.bumptech.glide.load.model.ModelLoaderFactory;
import com.bumptech.glide.load.model.MultiModelLoaderFactory;
import com.bumptech.glide.testutil.WaitModelLoader.WaitModel;
import com.bumptech.glide.util.Preconditions;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;

/**
 * Allows callers to load an object but force the load to pause until {@link WaitModel#countDown()}
 * is called.
 *
 * <p>Android / Robolectric-only: depends on {@code ApplicationProvider}, {@link Glide}, and {@link
 * ConcurrencyHelper}.
 */
public final class WaitModelLoader<ModelT, DataT> implements ModelLoader<WaitModel<ModelT>, DataT> {

  private static final ModelLoader<Object, Object> UNSUPPORTED_MODEL_LOADER =
      new ModelLoader<Object, Object>() {
        @Nullable
        @Override
        public LoadData<Object> buildLoadData(
            @NonNull Object model, int width, int height, @NonNull Options options) {
          return null;
        }

        @Override
        public boolean handles(@NonNull Object model) {
          return false;
        }
      };

  @GuardedBy("WaitModelLoader.class")
  private static WeakReference<Registry> lastRegistryRef = new WeakReference<>(null);

  @GuardedBy("WaitModelLoader.class")
  @Nullable
  private static Factory<InputStream> lastStreamFactory;

  @GuardedBy("WaitModelLoader.class")
  @Nullable
  private static WeakHashMap<Registry, Map<Class<?>, Factory<?>>> extraRegisteredFactories;

  /**
   * A Model that can be loaded with Glide where the load will be blocked from completing until
   * {@link #countDown()} is called.
   *
   * <p>This class allows us to test what Glide does while a load is in progress.
   */
  public static final class WaitModel<ModelT> {
    private final CountDownLatch latch = new CountDownLatch(1);
    private final ModelT wrapped;

    WaitModel(@NonNull ModelT wrapped) {
      this.wrapped = Preconditions.checkNotNull(wrapped);
    }

    public synchronized void countDown() {
      if (latch.getCount() != 1) {
        throw new IllegalStateException();
      }
      latch.countDown();
    }

    synchronized boolean countDownIfWaiting() {
      if (latch.getCount() > 0) {
        latch.countDown();
        return true;
      }
      return false;
    }
  }

  /**
   * @deprecated Use {@link WaitModelLoaderRule#waitOn(Object)} instead
   */
  @Deprecated
  public static synchronized <T> WaitModel<T> waitOn(T model) {
    return waitOnInternal(model, InputStream.class);
  }

  /**
   * @deprecated Use {@link WaitModelLoaderRule#waitOn(Object, Class)} instead
   */
  @Deprecated
  public static synchronized <T, DataT> WaitModel<T> waitOn(T model, Class<DataT> dataClass) {
    return waitOnInternal(model, dataClass);
  }

  static synchronized <T, DataT> WaitModel<T> waitOnInternal(T model, Class<DataT> dataClass) {
    Preconditions.checkNotNull(model);
    Preconditions.checkNotNull(dataClass);
    Registry registry = Glide.get(ApplicationProvider.getApplicationContext()).getRegistry();
    ensureRegistered(registry, dataClass);
    return new WaitModel<>(model);
  }

  @GuardedBy("WaitModelLoader.class")
  private static <DataT> void ensureRegistered(
      @NonNull Registry registry, @NonNull Class<DataT> dataClass) {
    if (dataClass == InputStream.class) {
      if (lastRegistryRef.get() != registry
          || lastStreamFactory == null
          || lastStreamFactory.isTornDown()) {
        Factory<InputStream> factory = new Factory<>(InputStream.class);
        registerFactory(registry, InputStream.class, factory);
        lastRegistryRef = new WeakReference<>(registry);
        lastStreamFactory = factory;
      }
      return;
    }
    if (extraRegisteredFactories == null) {
      extraRegisteredFactories = new WeakHashMap<>();
    }
    Map<Class<?>, Factory<?>> byDataClass = extraRegisteredFactories.get(registry);
    if (byDataClass == null) {
      byDataClass = new HashMap<>();
      extraRegisteredFactories.put(registry, byDataClass);
    }
    Factory<?> existing = byDataClass.get(dataClass);
    if (existing == null || existing.isTornDown()) {
      Factory<DataT> factory = new Factory<>(dataClass);
      registerFactory(registry, dataClass, factory);
      byDataClass.put(dataClass, factory);
    }
  }

  @SuppressWarnings({"rawtypes", "unchecked"})
  private static <DataT> void registerFactory(
      @NonNull Registry registry,
      @NonNull Class<DataT> dataClass,
      @NonNull Factory<DataT> factory) {
    registry.replace((Class) WaitModel.class, dataClass, factory);
  }

  private final MultiModelLoaderFactory multiFactory;
  private final Class<DataT> dataClass;
  private final ConcurrentHashMap<Class<?>, ModelLoader<?, DataT>> loadersByModelClass =
      new ConcurrentHashMap<>();

  private WaitModelLoader(
      @NonNull MultiModelLoaderFactory multiFactory, @NonNull Class<DataT> dataClass) {
    this.multiFactory = multiFactory;
    this.dataClass = dataClass;
  }

  @Nullable
  @Override
  public LoadData<DataT> buildLoadData(
      @NonNull WaitModel<ModelT> waitModel, int width, int height, @NonNull Options options) {
    ModelLoader<ModelT, DataT> wrapped = getOrBuildWrappedLoader(waitModel.wrapped);
    if (wrapped == null) {
      return null;
    }
    LoadData<DataT> wrappedLoadData =
        wrapped.buildLoadData(waitModel.wrapped, width, height, options);
    if (wrappedLoadData == null) {
      return null;
    }
    return new LoadData<>(
        wrappedLoadData.sourceKey,
        wrappedLoadData.alternateKeys,
        new WaitFetcher<>(wrappedLoadData.fetcher, waitModel.latch));
  }

  @Override
  public boolean handles(@NonNull WaitModel<ModelT> waitModel) {
    ModelLoader<ModelT, DataT> wrapped = getOrBuildWrappedLoader(waitModel.wrapped);
    return wrapped != null && wrapped.handles(waitModel.wrapped);
  }

  @Nullable
  @SuppressWarnings("unchecked")
  private ModelLoader<ModelT, DataT> getOrBuildWrappedLoader(@NonNull ModelT model) {
    Class<?> modelClass = model.getClass();
    ModelLoader<?, DataT> loader = loadersByModelClass.get(modelClass);
    if (loader == null) {
      try {
        loader = multiFactory.build(modelClass, dataClass);
      } catch (NoModelLoaderAvailableException e) {
        loader = (ModelLoader<?, DataT>) UNSUPPORTED_MODEL_LOADER;
      }
      ModelLoader<?, DataT> existing = loadersByModelClass.putIfAbsent(modelClass, loader);
      if (existing != null) {
        loader = existing;
      }
    }
    return loader == UNSUPPORTED_MODEL_LOADER ? null : (ModelLoader<ModelT, DataT>) loader;
  }

  private static final class Factory<DataT> implements ModelLoaderFactory<WaitModel<?>, DataT> {

    private final Class<DataT> dataClass;
    private volatile boolean tornDown;

    Factory(@NonNull Class<DataT> dataClass) {
      this.dataClass = dataClass;
    }

    boolean isTornDown() {
      return tornDown;
    }

    @NonNull
    @Override
    @SuppressWarnings("unchecked")
    public ModelLoader<WaitModel<?>, DataT> build(@NonNull MultiModelLoaderFactory multiFactory) {
      tornDown = false;
      return (ModelLoader<WaitModel<?>, DataT>)
          (ModelLoader<?, DataT>) new WaitModelLoader<>(multiFactory, dataClass);
    }

    @Override
    public void teardown() {
      tornDown = true;
    }
  }

  private static final class WaitFetcher<DataT> implements DataFetcher<DataT> {

    private final DataFetcher<DataT> wrapped;
    private final CountDownLatch toWaitOn;

    WaitFetcher(DataFetcher<DataT> wrapped, CountDownLatch toWaitOn) {
      this.wrapped = wrapped;
      this.toWaitOn = toWaitOn;
    }

    @Override
    public void loadData(
        @NonNull Priority priority, @NonNull DataCallback<? super DataT> callback) {
      ConcurrencyHelper.waitOnLatch(toWaitOn);
      wrapped.loadData(priority, callback);
    }

    @Override
    public void cleanup() {
      wrapped.cleanup();
    }

    @Override
    public void cancel() {
      wrapped.cancel();
    }

    @NonNull
    @Override
    public Class<DataT> getDataClass() {
      return wrapped.getDataClass();
    }

    @NonNull
    @Override
    public DataSource getDataSource() {
      return wrapped.getDataSource();
    }
  }
}
