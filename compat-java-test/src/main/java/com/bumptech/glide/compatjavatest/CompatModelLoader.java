package com.bumptech.glide.compatjavatest;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.bumptech.glide.Priority;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.data.DataFetcher;
import com.bumptech.glide.load.model.ModelLoader;
import com.bumptech.glide.load.model.ModelLoaderFactory;
import com.bumptech.glide.load.model.MultiModelLoaderFactory;

/** Custom {@link ModelLoader} translating {@link CompatImageModel} into {@link CompatPayload}. */
public final class CompatModelLoader implements ModelLoader<CompatImageModel, CompatPayload> {

  @Nullable
  @Override
  public LoadData<CompatPayload> buildLoadData(
      @NonNull CompatImageModel model, int width, int height, @NonNull Options options) {
    return new LoadData<>(new CompatImageKey(model), new CompatDataFetcher(model));
  }

  @Override
  public boolean handles(@NonNull CompatImageModel model) {
    return true;
  }

  /** Factory creating {@link CompatModelLoader} instances for Glide's registry. */
  public static final class Factory
      implements ModelLoaderFactory<CompatImageModel, CompatPayload> {

    @NonNull
    @Override
    public ModelLoader<CompatImageModel, CompatPayload> build(
        @NonNull MultiModelLoaderFactory multiFactory) {
      return new CompatModelLoader();
    }

    @Override
    public void teardown() {
      // Nothing to release.
    }
  }

  private static final class CompatDataFetcher implements DataFetcher<CompatPayload> {
    private final CompatImageModel model;
    private volatile boolean isCancelled;

    CompatDataFetcher(@NonNull CompatImageModel model) {
      this.model = model;
    }

    @Override
    public void loadData(
        @NonNull Priority priority, @NonNull DataCallback<? super CompatPayload> callback) {
      if (isCancelled) {
        callback.onLoadFailed(new IllegalStateException("Fetch cancelled for " + model.getId()));
        return;
      }
      if (model.shouldFail()) {
        callback.onLoadFailed(
            new IllegalStateException("Simulated fetch failure for " + model.getId()));
        return;
      }
      callback.onDataReady(
          new CompatPayload(model.getColor(), model.getWidth(), model.getHeight()));
    }

    @Override
    public void cleanup() {
      // Nothing to clean up.
    }

    @Override
    public void cancel() {
      isCancelled = true;
    }

    @NonNull
    @Override
    public Class<CompatPayload> getDataClass() {
      return CompatPayload.class;
    }

    @NonNull
    @Override
    public DataSource getDataSource() {
      return DataSource.LOCAL;
    }
  }
}
