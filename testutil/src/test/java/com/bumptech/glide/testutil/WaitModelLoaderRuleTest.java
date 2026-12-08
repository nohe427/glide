package com.bumptech.glide.testutil;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;

import androidx.annotation.NonNull;
import androidx.test.core.app.ApplicationProvider;
import com.bumptech.glide.Glide;
import com.bumptech.glide.GlideBuilder;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.Priority;
import com.bumptech.glide.Registry;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.data.DataFetcher;
import com.bumptech.glide.load.engine.executor.GlideExecutor;
import com.bumptech.glide.load.model.ModelLoader;
import com.bumptech.glide.load.model.ModelLoader.LoadData;
import com.bumptech.glide.load.model.ModelLoaderFactory;
import com.bumptech.glide.load.model.MultiModelLoaderFactory;
import com.bumptech.glide.signature.ObjectKey;
import com.bumptech.glide.testutil.WaitModelLoader.WaitModel;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.Description;
import org.junit.runner.RunWith;
import org.junit.runners.model.Statement;
import org.robolectric.RobolectricTestRunner;

@RunWith(RobolectricTestRunner.class)
public final class WaitModelLoaderRuleTest {
  @Before
  public void setUp() {
    Glide.init(
        ApplicationProvider.getApplicationContext(),
        new GlideBuilder().setSourceExecutor(GlideExecutor.newUnlimitedSourceExecutor()));
  }

  @After
  public void tearDown() {
    Glide.tearDown();
  }

  @Test
  public void after_whenWaitModelAlreadyCountedDown_doesNotThrowAndUnblocksRemaining() {
    WaitModelLoaderRule rule = new WaitModelLoaderRule();
    WaitModel<String> first = rule.waitOn("first");
    WaitModel<String> second = rule.waitOn("second");
    WaitModel<Integer> third = rule.waitOn(android.R.drawable.star_big_on);

    first.countDown();

    rule.after();

    assertThrows(IllegalStateException.class, second::countDown);
    assertThrows(IllegalStateException.class, third::countDown);
  }

  @Test
  public void after_calledMultipleTimes_isIdempotent() {
    WaitModelLoaderRule rule = new WaitModelLoaderRule();
    WaitModel<String> model = rule.waitOn("model");

    rule.after();
    rule.after();

    assertThrows(IllegalStateException.class, model::countDown);
  }

  @Test
  public void after_withNoWaitModels_succeeds() {
    WaitModelLoaderRule rule = new WaitModelLoaderRule();
    rule.after();
  }

  @Test
  public void apply_whenTestThrowsAfterManualCountDown_propagatesOriginalFailureAndUnblocksRest() {
    WaitModelLoaderRule rule = new WaitModelLoaderRule();
    AssertionError expectedFailure = new AssertionError("test failure");
    WaitModel<?>[] holder = new WaitModel<?>[2];

    Statement statement =
        rule.apply(
            new Statement() {
              @Override
              public void evaluate() {
                holder[0] = rule.waitOn("already-unblocked");
                holder[1] = rule.waitOn(123);
                holder[0].countDown();
                throw expectedFailure;
              }
            },
            Description.EMPTY);

    AssertionError thrown = assertThrows(AssertionError.class, statement::evaluate);
    assertThat(thrown).isSameInstanceAs(expectedFailure);
    assertThrows(IllegalStateException.class, holder[1]::countDown);
  }

  @Test
  public void waitOn_heterogeneousModels_worksThroughRule() {
    Registry registry = Glide.get(ApplicationProvider.getApplicationContext()).getRegistry();
    registry.append(
        CustomKey.class,
        InputStream.class,
        new ModelLoaderFactory<CustomKey, InputStream>() {
          @NonNull
          @Override
          public ModelLoader<CustomKey, InputStream> build(
              @NonNull MultiModelLoaderFactory multiFactory) {
            return new ModelLoader<CustomKey, InputStream>() {
              @Override
              public LoadData<InputStream> buildLoadData(
                  @NonNull CustomKey model,
                  int width,
                  int height,
                  @NonNull Options options) {
                return new LoadData<>(
                    new ObjectKey(model.id),
                    new DataFetcher<InputStream>() {
                      @Override
                      public void loadData(
                          @NonNull Priority priority,
                          @NonNull DataCallback<? super InputStream> callback) {
                        callback.onDataReady(
                            new ByteArrayInputStream(model.id.getBytes(StandardCharsets.UTF_8)));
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
              public boolean handles(@NonNull CustomKey model) {
                return true;
              }
            };
          }

          @Override
          public void teardown() {}
        });

    WaitModelLoaderRule rule = new WaitModelLoaderRule();
    WaitModel<Integer> intModel = rule.waitOn(android.R.drawable.star_big_on);
    WaitModel<CustomKey> customModel = rule.waitOn(new CustomKey("custom"));

    assertThat(registry.getModelLoaders(intModel)).hasSize(1);
    assertThat(registry.getModelLoaders(customModel)).hasSize(1);
    rule.after();
  }

  private static final class CustomKey {
    final String id;

    CustomKey(String id) {
      this.id = id;
    }
  }
}
