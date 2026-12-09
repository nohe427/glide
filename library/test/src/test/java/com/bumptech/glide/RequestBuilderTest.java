package com.bumptech.glide;

import static com.bumptech.glide.tests.BackgroundUtil.testInBackground;
import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isA;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.robolectric.Shadows.shadowOf;

import android.app.Application;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Looper;
import android.widget.ImageView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.core.app.ApplicationProvider;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.Key;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.ResourceDecoder;
import com.bumptech.glide.load.data.DataFetcher;
import com.bumptech.glide.load.engine.GlideException;
import com.bumptech.glide.load.engine.Resource;
import com.bumptech.glide.load.engine.executor.MockGlideExecutor;
import com.bumptech.glide.load.model.ModelLoader;
import com.bumptech.glide.load.model.ModelLoaderFactory;
import com.bumptech.glide.load.model.MultiModelLoaderFactory;
import com.bumptech.glide.load.resource.SimpleResource;
import com.bumptech.glide.request.Request;
import com.bumptech.glide.request.RequestListener;
import com.bumptech.glide.request.RequestOptions;
import com.bumptech.glide.request.SingleRequest;
import com.bumptech.glide.request.target.SizeReadyCallback;
import com.bumptech.glide.request.target.Target;
import com.bumptech.glide.request.target.ViewTarget;
import com.bumptech.glide.signature.ObjectKey;
import com.bumptech.glide.tests.BackgroundUtil.BackgroundTester;
import com.bumptech.glide.tests.TearDownGlide;
import com.google.common.testing.EqualsTester;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@SuppressWarnings("unchecked")
@RunWith(RobolectricTestRunner.class)
@Config(sdk = com.bumptech.glide.RobolectricConstants.ROBOLECTRIC_SDK)
public class RequestBuilderTest {
  @Rule public TearDownGlide tearDownGlide = new TearDownGlide();

  @Mock private RequestListener<Object> listener1;
  @Mock private RequestListener<Object> listener2;
  @Mock private Target<Object> target;
  @Mock private GlideContext glideContext;
  @Mock private RequestManager requestManager;
  @Captor private ArgumentCaptor<SingleRequest<Object>> requestCaptor;
  private Glide glide;
  private Application context;

  @Before
  public void setUp() {
    MockitoAnnotations.initMocks(this);
    glide = Glide.get(ApplicationProvider.getApplicationContext());
    context = ApplicationProvider.getApplicationContext();
  }

  @Test
  public void throwsIfContextIsNull() {
    assertThrows(
        NullPointerException.class,
        () -> new RequestBuilder<>(null /*context*/, requestManager, Object.class, context));
  }

  @Test
  public void throwsWhenTransitionsOptionsIsNull() {
    RequestBuilder<Object> requestBuilder = getNullModelRequest();
    //noinspection ConstantConditions testing if @NonNull is enforced
    assertThrows(NullPointerException.class, () -> requestBuilder.transition(null));
  }

  @Test
  public void doesNotThrowWithNullModelWhenRequestIsBuilt() {
    getNullModelRequest().into(target);
  }

  @Test
  public void doesNotThrowWithNullModelWhenRequestIsBuiltFront() {
    getNullModelRequest().experimentalIntoFront(target);
  }

  @Test
  public void addsNewRequestToRequestTracker() {
    getNullModelRequest().into(target);

    verify(requestManager).track(eq(target), isA(Request.class));
  }

  @Test
  public void addsNewRequestToRequestTrackerWithCustomExecutor() {
    getNullModelRequest()
        .into(target, /* targetListener= */ null, Executors.newSingleThreadExecutor());

    verify(requestManager).track(eq(target), isA(Request.class));
  }

  @Test
  public void addsNewRequestToRequestTrackerFront() {
    getNullModelRequest().experimentalIntoFront(target);

    verify(requestManager).track(eq(target), isA(Request.class));
  }

  @Test
  public void removesPreviousRequestFromRequestTracker() {
    Request previous = mock(Request.class);
    when(target.getRequest()).thenReturn(previous);

    getNullModelRequest().into(target);

    verify(requestManager).clear(eq(target));
  }

  @Test
  public void removesPreviousRequestFromRequestTrackerFront() {
    Request previous = mock(Request.class);
    when(target.getRequest()).thenReturn(previous);

    getNullModelRequest().experimentalIntoFront(target);

    verify(requestManager).clear(eq(target));
  }

  @Test
  public void throwsIfGivenNullTarget() {
    RequestBuilder<Object> requestBuilder = getNullModelRequest();
    //noinspection ConstantConditions testing if @NonNull is enforced
    assertThrows(NullPointerException.class, () -> requestBuilder.into((Target<Object>) null));
  }

  @Test
  public void throwsIfGivenNullTargetFront() {
    RequestBuilder<Object> requestBuilder = getNullModelRequest();
    //noinspection ConstantConditions testing if @NonNull is enforced
    assertThrows(
        NullPointerException.class,
        () -> requestBuilder.experimentalIntoFront((Target<Object>) null));
  }

  @Test
  public void throwsIfGivenNullView() {
    RequestBuilder<Object> requestBuilder = getNullModelRequest();
    assertThrows(NullPointerException.class, () -> requestBuilder.into((ImageView) null));
  }

  @Test
  public void throwsIfGivenNullViewFront() {
    RequestBuilder<Object> requestBuilder = getNullModelRequest();
    assertThrows(
        NullPointerException.class, () -> requestBuilder.experimentalIntoFront((ImageView) null));
  }

  @Test
  public void throwsIfIntoViewCalledOnBackgroundThread() {
    final ImageView imageView = new ImageView(ApplicationProvider.getApplicationContext());
    assertThrows(
        RuntimeException.class,
        () ->
            testInBackground(
                new BackgroundTester() {
                  @Override
                  public void runTest() {
                    getNullModelRequest().into(imageView);
                  }
                }));
  }

  @Test
  public void throwsIfIntoViewCalledOnBackgroundThreadFront() {
    final ImageView imageView = new ImageView(ApplicationProvider.getApplicationContext());
    assertThrows(
        RuntimeException.class,
        () ->
            testInBackground(
                new BackgroundTester() {
                  @Override
                  public void runTest() {
                    getNullModelRequest().experimentalIntoFront(imageView);
                  }
                }));
  }

  @Test
  public void doesNotThrowIfIntoTargetCalledOnBackgroundThread() throws InterruptedException {
    final Target<Object> target = mock(Target.class);
    testInBackground(
        new BackgroundTester() {
          @Override
          public void runTest() {
            getNullModelRequest().into(target);
          }
        });
  }

  @Test
  public void doesNotThrowIfIntoTargetCalledOnBackgroundThreadFront() throws InterruptedException {
    final Target<Object> target = mock(Target.class);
    testInBackground(
        new BackgroundTester() {
          @Override
          public void runTest() {
            getNullModelRequest().experimentalIntoFront(target);
          }
        });
  }

  @Test
  public void doesNotThrowIfIntoTargetWithCustomExecutorCalledOnBackgroundThread()
      throws InterruptedException {
    final Target<Object> target = mock(Target.class);
    testInBackground(
        new BackgroundTester() {
          @Override
          public void runTest() {
            getNullModelRequest()
                .into(target, /* targetListener= */ null, Executors.newSingleThreadExecutor());
          }
        });
  }

  @Test
  public void multipleRequestListeners() {
    getNullModelRequest().addListener(listener1).addListener(listener2).into(target);
    verify(requestManager).track(any(Target.class), requestCaptor.capture());
    requestCaptor
        .getValue()
        .onResourceReady(
            new SimpleResource<>(new Object()),
            DataSource.LOCAL,
            /* isLoadedFromAlternateCacheKey= */ false);

    verify(listener1)
        .onResourceReady(any(), any(), isA(Target.class), isA(DataSource.class), anyBoolean());
    verify(listener2)
        .onResourceReady(any(), any(), isA(Target.class), isA(DataSource.class), anyBoolean());
  }

  @Test
  public void multipleRequestListenersFront() {
    getNullModelRequest()
        .addListener(listener1)
        .addListener(listener2)
        .experimentalIntoFront(target);
    verify(requestManager).track(any(Target.class), requestCaptor.capture());
    requestCaptor
        .getValue()
        .onResourceReady(
            new SimpleResource<>(new Object()),
            DataSource.LOCAL,
            /* isLoadedFromAlternateCacheKey= */ false);

    verify(listener1)
        .onResourceReady(any(), any(), isA(Target.class), isA(DataSource.class), anyBoolean());
    verify(listener2)
        .onResourceReady(any(), any(), isA(Target.class), isA(DataSource.class), anyBoolean());
  }

  @Test
  public void listenerApiOverridesListeners() {
    getNullModelRequest().addListener(listener1).listener(listener2).into(target);
    verify(requestManager).track(any(Target.class), requestCaptor.capture());
    requestCaptor
        .getValue()
        .onResourceReady(
            new SimpleResource<>(new Object()),
            DataSource.LOCAL,
            /* isLoadedFromAlternateCacheKey= */ false);

    // The #listener API removes any previous listeners, so the first listener should not be called.
    verify(listener1, never())
        .onResourceReady(any(), any(), isA(Target.class), isA(DataSource.class), anyBoolean());
    verify(listener2)
        .onResourceReady(any(), any(), isA(Target.class), isA(DataSource.class), anyBoolean());
  }

  @Test
  public void listenerApiOverridesListenersFront() {
    getNullModelRequest().addListener(listener1).listener(listener2).experimentalIntoFront(target);
    verify(requestManager).track(any(Target.class), requestCaptor.capture());
    requestCaptor
        .getValue()
        .onResourceReady(
            new SimpleResource<>(new Object()),
            DataSource.LOCAL,
            /* isLoadedFromAlternateCacheKey= */ false);

    // The #listener API removes any previous listeners, so the first listener should not be called.
    verify(listener1, never())
        .onResourceReady(any(), any(), isA(Target.class), isA(DataSource.class), anyBoolean());
    verify(listener2)
        .onResourceReady(any(), any(), isA(Target.class), isA(DataSource.class), anyBoolean());
  }

  @Test
  public void equals() {
    Object firstModel = new Object();
    Object secondModel = new Object();

    RequestListener<Object> firstListener =
        new RequestListener<>() {
          @Override
          public boolean onLoadFailed(
              @Nullable GlideException e,
              @Nullable Object model,
              @NonNull Target<Object> target,
              boolean isFirstResource) {
            return false;
          }

          @Override
          public boolean onResourceReady(
              @NonNull Object resource,
              @NonNull Object model,
              @NonNull Target<Object> target,
              @NonNull DataSource dataSource,
              boolean isFirstResource) {
            return false;
          }
        };
    RequestListener<Object> secondListener =
        new RequestListener<>() {
          @Override
          public boolean onLoadFailed(
              @Nullable GlideException e,
              @Nullable Object model,
              @NonNull Target<Object> target,
              boolean isFirstResource) {
            return false;
          }

          @Override
          public boolean onResourceReady(
              @NonNull Object resource,
              @NonNull Object model,
              @NonNull Target<Object> target,
              @NonNull DataSource dataSource,
              boolean isFirstResource) {
            return false;
          }
        };

    new EqualsTester()
        .addEqualityGroup(new Object())
        .addEqualityGroup(newRequestBuilder(Object.class), newRequestBuilder(Object.class))
        .addEqualityGroup(
            newRequestBuilder(Object.class).load((Object) null),
            newRequestBuilder(Object.class).load((Object) null),
            newRequestBuilder(Object.class).load((Uri) null))
        .addEqualityGroup(
            newRequestBuilder(Object.class).load(firstModel),
            newRequestBuilder(Object.class).load(firstModel))
        .addEqualityGroup(
            newRequestBuilder(Object.class).load(secondModel),
            newRequestBuilder(Object.class).load(secondModel))
        .addEqualityGroup(
            newRequestBuilder(Object.class).load(Uri.EMPTY),
            newRequestBuilder(Object.class).load(Uri.EMPTY))
        .addEqualityGroup(
            newRequestBuilder(Uri.class).load(Uri.EMPTY),
            newRequestBuilder(Uri.class).load(Uri.EMPTY))
        .addEqualityGroup(
            newRequestBuilder(Object.class).centerCrop(),
            newRequestBuilder(Object.class).centerCrop())
        .addEqualityGroup(
            newRequestBuilder(Object.class).addListener(firstListener),
            newRequestBuilder(Object.class).addListener(firstListener))
        .addEqualityGroup(
            newRequestBuilder(Object.class).addListener(secondListener),
            newRequestBuilder(Object.class).addListener(secondListener))
        .addEqualityGroup(
            newRequestBuilder(Object.class).error(newRequestBuilder(Object.class)),
            newRequestBuilder(Object.class).error(newRequestBuilder(Object.class)))
        .addEqualityGroup(
            newRequestBuilder(Object.class).error(firstModel),
            newRequestBuilder(Object.class).error(firstModel),
            newRequestBuilder(Object.class).error(newRequestBuilder(Object.class).load(firstModel)))
        .addEqualityGroup(
            newRequestBuilder(Object.class).error(secondModel),
            newRequestBuilder(Object.class).error(secondModel),
            newRequestBuilder(Object.class)
                .error(newRequestBuilder(Object.class).load(secondModel)))
        .addEqualityGroup(
            newRequestBuilder(Object.class)
                .error(newRequestBuilder(Object.class).load(firstModel).centerCrop()),
            newRequestBuilder(Object.class)
                .error(newRequestBuilder(Object.class).load(firstModel).centerCrop()))
        .addEqualityGroup(
            newRequestBuilder(Object.class)
                .thumbnail(newRequestBuilder(Object.class).load(firstModel)),
            newRequestBuilder(Object.class)
                .thumbnail(newRequestBuilder(Object.class).load(firstModel)))
        .addEqualityGroup(
            newRequestBuilder(Object.class)
                .thumbnail(newRequestBuilder(Object.class).load(secondModel)),
            newRequestBuilder(Object.class)
                .thumbnail(newRequestBuilder(Object.class).load(secondModel)))
        .addEqualityGroup(
            newRequestBuilder(Object.class)
                .transition(new GenericTransitionOptions<>().dontTransition()),
            newRequestBuilder(Object.class)
                .transition(new GenericTransitionOptions<>().dontTransition()))
        .testEquals();
  }

  @Test
  public void nestedThumbnails_inheritAncestorOverrideDimensions() {
    Map<String, int[]> recordedDimensions = new HashMap<>();
    RequestManager realRequestManager = initGlideWithSizeRecordingLoader(recordedDimensions);
    Target<Drawable> largeTarget = mockTargetWithSize(1000, 1000);

    RequestBuilder<Drawable> thumb1 =
        realRequestManager.asDrawable().load(new RecordingModel("thumb1"));
    RequestBuilder<Drawable> thumb2 =
        realRequestManager.asDrawable().load(new RecordingModel("thumb2"));

    realRequestManager
        .asDrawable()
        .load(new RecordingModel("main"))
        .override(100, 100)
        .thumbnail(thumb1, thumb2)
        .into(largeTarget);

    verify(largeTarget, never()).getSize(any(SizeReadyCallback.class));
    assertThat(recordedDimensions.get("main")).isEqualTo(new int[] {100, 100});
    assertThat(recordedDimensions.get("thumb1")).isEqualTo(new int[] {100, 100});
    assertThat(recordedDimensions.get("thumb2")).isEqualTo(new int[] {100, 100});
  }

  @Test
  public void thumbnailWithNestedError_inheritsAncestorOverrideDimensions() {
    Map<String, int[]> recordedDimensions = new HashMap<>();
    RequestManager realRequestManager = initGlideWithSizeRecordingLoader(recordedDimensions);
    Target<Drawable> largeTarget = mockTargetWithSize(1000, 1000);

    RequestBuilder<Drawable> thumbErr =
        realRequestManager.asDrawable().load(new RecordingModel("thumbErr"));
    RequestBuilder<Drawable> thumb1 =
        realRequestManager.asDrawable().load(new RecordingModel("thumb1")).error(thumbErr);

    realRequestManager
        .asDrawable()
        .load(new RecordingModel("main"))
        .override(100, 100)
        .thumbnail(thumb1)
        .into(largeTarget);
    shadowOf(Looper.getMainLooper()).idle();

    verify(largeTarget, never()).getSize(any(SizeReadyCallback.class));
    assertThat(recordedDimensions.get("main")).isEqualTo(new int[] {100, 100});
    assertThat(recordedDimensions.get("thumb1")).isEqualTo(new int[] {100, 100});
    assertThat(recordedDimensions.get("thumbErr")).isEqualTo(new int[] {100, 100});
  }

  @Test
  public void errorWithNestedThumbnail_inheritsAncestorOverrideDimensions() {
    Map<String, int[]> recordedDimensions = new HashMap<>();
    RequestManager realRequestManager = initGlideWithSizeRecordingLoader(recordedDimensions);
    Target<Drawable> largeTarget = mockTargetWithSize(1000, 1000);

    RequestBuilder<Drawable> errThumb =
        realRequestManager.asDrawable().load(new RecordingModel("errThumb"));
    RequestBuilder<Drawable> err1 =
        realRequestManager.asDrawable().load(new RecordingModel("err1")).thumbnail(errThumb);

    realRequestManager
        .asDrawable()
        .load(new RecordingModel("main"))
        .override(100, 100)
        .error(err1)
        .into(largeTarget);
    shadowOf(Looper.getMainLooper()).idle();

    verify(largeTarget, never()).getSize(any(SizeReadyCallback.class));
    assertThat(recordedDimensions.get("main")).isEqualTo(new int[] {100, 100});
    assertThat(recordedDimensions.get("err1")).isEqualTo(new int[] {100, 100});
    assertThat(recordedDimensions.get("errThumb")).isEqualTo(new int[] {100, 100});
  }

  @Test
  public void nestedThumbnails_childExplicitOverrideWinsAndPropagatesToDescendants() {
    Map<String, int[]> recordedDimensions = new HashMap<>();
    RequestManager realRequestManager = initGlideWithSizeRecordingLoader(recordedDimensions);
    Target<Drawable> largeTarget = mockTargetWithSize(1000, 1000);

    RequestBuilder<Drawable> thumb1 =
        realRequestManager.asDrawable().load(new RecordingModel("thumb1")).override(64, 64);
    RequestBuilder<Drawable> thumb2 =
        realRequestManager.asDrawable().load(new RecordingModel("thumb2"));

    realRequestManager
        .asDrawable()
        .load(new RecordingModel("main"))
        .override(100, 100)
        .thumbnail(thumb1, thumb2)
        .into(largeTarget);

    verify(largeTarget, never()).getSize(any(SizeReadyCallback.class));
    assertThat(recordedDimensions.get("main")).isEqualTo(new int[] {100, 100});
    assertThat(recordedDimensions.get("thumb1")).isEqualTo(new int[] {64, 64});
    assertThat(recordedDimensions.get("thumb2")).isEqualTo(new int[] {64, 64});
  }

  private Target<Drawable> mockTargetWithSize(int width, int height) {
    Target<Drawable> largeTarget = mock(Target.class);
    doAnswer(
            invocation -> {
              ((SizeReadyCallback) invocation.getArgument(0)).onSizeReady(width, height);
              return null;
            })
        .when(largeTarget)
        .getSize(any(SizeReadyCallback.class));
    return largeTarget;
  }

  private RequestManager initGlideWithSizeRecordingLoader(
      Map<String, int[]> recordedDimensions) {
    Glide.tearDown();
    Glide.init(
        context,
        new GlideBuilder()
            .setSourceExecutor(MockGlideExecutor.newMainThreadExecutor())
            .setDiskCacheExecutor(MockGlideExecutor.newMainThreadExecutor()));
    Glide realGlide = Glide.get(context);
    realGlide
        .getRegistry()
        .prepend(
            Drawable.class,
            Drawable.class,
            new ResourceDecoder<Drawable, Drawable>() {
              @Override
              public boolean handles(@NonNull Drawable source, @NonNull Options options) {
                return true;
              }

              @Nullable
              @Override
              public Resource<Drawable> decode(
                  @NonNull Drawable source, int width, int height, @NonNull Options options) {
                return null;
              }
            })
        .prepend(
            RecordingModel.class,
            Drawable.class,
            new ModelLoaderFactory<RecordingModel, Drawable>() {
              @NonNull
              @Override
              public ModelLoader<RecordingModel, Drawable> build(
                  @NonNull MultiModelLoaderFactory multiFactory) {
                return new ModelLoader<RecordingModel, Drawable>() {
                  @Override
                  public LoadData<Drawable> buildLoadData(
                      @NonNull RecordingModel model,
                      int width,
                      int height,
                      @NonNull Options options) {
                    recordedDimensions.put(model.id, new int[] {width, height});
                    Key key = new ObjectKey(model.id);
                    return new LoadData<>(
                        key,
                        new DataFetcher<Drawable>() {
                          @Override
                          public void loadData(
                              @NonNull Priority priority,
                              @NonNull DataCallback<? super Drawable> callback) {
                            callback.onLoadFailed(new IOException("forced failure for test"));
                          }

                          @Override
                          public void cleanup() {}

                          @Override
                          public void cancel() {}

                          @NonNull
                          @Override
                          public Class<Drawable> getDataClass() {
                            return Drawable.class;
                          }

                          @NonNull
                          @Override
                          public DataSource getDataSource() {
                            return DataSource.LOCAL;
                          }
                        });
                  }

                  @Override
                  public boolean handles(@NonNull RecordingModel model) {
                    return true;
                  }
                };
              }

              @Override
              public void teardown() {}
            });
    return Glide.with(context);
  }

  private static final class RecordingModel {
    final String id;

    RecordingModel(String id) {
      this.id = id;
    }
  }

  private RequestBuilder<Object> getNullModelRequest() {
    return newRequestBuilder(Object.class).load((Object) null);
  }

  private <ModelT> RequestBuilder<ModelT> newRequestBuilder(Class<ModelT> modelClass) {
    when(glideContext.buildImageViewTarget(isA(ImageView.class), isA(Class.class)))
        .thenReturn(mock(ViewTarget.class));
    when(glideContext.getDefaultRequestOptions()).thenReturn(new RequestOptions());
    when(requestManager.getDefaultRequestOptions()).thenReturn(new RequestOptions());
    when(requestManager.getDefaultTransitionOptions(any(Class.class)))
        .thenReturn(new GenericTransitionOptions<>());
    return new RequestBuilder<>(glide, requestManager, modelClass, context);
  }
}
