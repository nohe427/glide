package com.bumptech.glide.load.model;

import static com.bumptech.glide.RobolectricConstants.ROBOLECTRIC_SDK;
import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import android.content.Context;
import android.content.res.AssetManager;
import android.net.Uri;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.core.app.ApplicationProvider;
import com.bumptech.glide.Priority;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.data.DataFetcher;
import com.bumptech.glide.load.data.StreamAssetPathFetcher;
import com.bumptech.glide.load.data.StreamLocalUriFetcher;
import com.bumptech.glide.util.Preconditions;
import com.bumptech.glide.util.pool.FactoryPools;
import java.io.File;
import java.io.InputStream;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = ROBOLECTRIC_SDK)
public class AssetUriLoaderTest {
  private static final int IMAGE_SIDE = 10;

  @Mock private AssetUriLoader.AssetFetcherFactory<Object> factory;
  @Mock private DataFetcher<Object> fetcher;
  private AssetUriLoader<Object> loader;

  @Before
  public void setUp() {
    MockitoAnnotations.initMocks(this);
    loader = new AssetUriLoader<>(ApplicationProvider.getApplicationContext().getAssets(), factory);
  }

  @Test
  public void handlesAssetUris() {
    Uri assetUri = Uri.parse("file:///android_asset/assetName");
    when(factory.buildFetcher(any(AssetManager.class), eq("assetName"))).thenReturn(fetcher);
    assertTrue(loader.handles(assetUri));
    assertEquals(
        fetcher,
        Preconditions.checkNotNull(
                loader.buildLoadData(assetUri, IMAGE_SIDE, IMAGE_SIDE, new Options()))
            .fetcher);
  }

  @Test
  public void handlesAssetUris_withValidPaths_extractsRelativeAssetPath() {
    Uri topLevelUri = Uri.parse("file:///android_asset/img.png");
    Uri nestedUri = Uri.parse("file:///android_asset/subdir/img.png");
    when(factory.buildFetcher(any(AssetManager.class), eq("img.png"))).thenReturn(fetcher);
    @SuppressWarnings("unchecked")
    DataFetcher<Object> nestedFetcher = mock(DataFetcher.class);
    when(factory.buildFetcher(any(AssetManager.class), eq("subdir/img.png")))
        .thenReturn(nestedFetcher);

    assertThat(loader.handles(topLevelUri)).isTrue();
    ModelLoader.LoadData<Object> topLevelLoadData =
        loader.buildLoadData(topLevelUri, IMAGE_SIDE, IMAGE_SIDE, new Options());
    assertThat(topLevelLoadData).isNotNull();
    assertThat(topLevelLoadData.fetcher).isSameInstanceAs(fetcher);

    assertThat(loader.handles(nestedUri)).isTrue();
    ModelLoader.LoadData<Object> nestedLoadData =
        loader.buildLoadData(nestedUri, IMAGE_SIDE, IMAGE_SIDE, new Options());
    assertThat(nestedLoadData).isNotNull();
    assertThat(nestedLoadData.fetcher).isSameInstanceAs(nestedFetcher);
  }

  @Test
  public void handles_andBuildLoadData_withNonMatchingOrMalformedUris_returnsFalseAndNull() {
    List<Uri> invalidUris =
        Arrays.asList(
            Uri.parse("file:///android_asset"),
            Uri.parse("file:///android_asset/"),
            Uri.parse("file:///android_asset//"),
            Uri.parse("file:///android_asset/?query=1"),
            Uri.parse("file:///android_asset/#fragment"),
            Uri.parse("file:///android_asset//img.png"),
            Uri.parse("file:/android_asset/a"),
            Uri.parse("file:/android_asset/img.png"),
            Uri.parse("file://localhost/android_asset/img.png"),
            Uri.parse("file:////android_asset/img.png"),
            Uri.parse("file:///%61ndroid_asset/img.png"),
            Uri.parse("file:///android_asset_other/img.png"),
            Uri.parse("http:///android_asset/img.png"));

    Options options = new Options();
    for (Uri uri : invalidUris) {
      assertThat(loader.handles(uri)).isFalse();
      assertThat(loader.buildLoadData(uri, IMAGE_SIDE, IMAGE_SIDE, options)).isNull();
    }
    verifyNoInteractions(factory);
  }

  @Test
  public void multiModelLoader_andStringLoader_fallBackToUriLoaderForNonAssetFileUris() {
    @SuppressWarnings("unchecked")
    UriLoader.LocalUriFetcherFactory<Object> uriFetcherFactory =
        mock(UriLoader.LocalUriFetcherFactory.class);
    UriLoader<Object> uriLoader = new UriLoader<>(uriFetcherFactory);
    MultiModelLoader<Uri, Object> multiUriLoader =
        new MultiModelLoader<>(
            Arrays.<ModelLoader<Uri, Object>>asList(loader, uriLoader),
            FactoryPools.<Throwable>threadSafeGlideList());
    StringLoader<Object> stringLoader = new StringLoader<>(multiUriLoader);
    Options options = new Options();

    List<String> fallbackUriStrings =
        Arrays.asList(
            "file:///android_asset",
            "file:///android_asset/",
            new File("/android_asset/a").toURI().toString(),
            "file:/android_asset/a",
            "file:/android_asset/img.png",
            "file://localhost/android_asset/img.png");

    for (String uriString : fallbackUriStrings) {
      Uri parsed = Uri.parse(uriString);
      @SuppressWarnings("unchecked")
      DataFetcher<Object> uriFetcher = mock(DataFetcher.class);
      when(uriFetcherFactory.build(eq(parsed))).thenReturn(uriFetcher);

      ModelLoader.LoadData<Object> multiLoadData =
          multiUriLoader.buildLoadData(parsed, IMAGE_SIDE, IMAGE_SIDE, options);
      assertThat(multiLoadData).isNotNull();

      ModelLoader.LoadData<Object> stringLoadData =
          stringLoader.buildLoadData(uriString, IMAGE_SIDE, IMAGE_SIDE, options);
      assertThat(stringLoadData).isNotNull();

      final Object expectedPayload = new Object();
      doAnswer(
              invocation -> {
                DataFetcher.DataCallback<? super Object> callback = invocation.getArgument(1);
                callback.onDataReady(expectedPayload);
                return null;
              })
          .when(uriFetcher)
          .loadData(eq(Priority.NORMAL), any());

      final AtomicReference<Object> loaded = new AtomicReference<>();
      stringLoadData.fetcher.loadData(
          Priority.NORMAL,
          new DataFetcher.DataCallback<Object>() {
            @Override
            public void onDataReady(@Nullable Object data) {
              loaded.set(data);
            }

            @Override
            public void onLoadFailed(@NonNull Exception e) {
              throw new AssertionError("Expected fallback UriLoader to handle " + uriString, e);
            }
          });
      assertThat(loaded.get()).isSameInstanceAs(expectedPayload);
      verify(uriFetcher).loadData(eq(Priority.NORMAL), any());
    }
    verifyNoInteractions(factory);

    String validAssetUriString = "file:///android_asset/img.png";
    Uri validAssetUri = Uri.parse(validAssetUriString);
    when(factory.buildFetcher(any(AssetManager.class), eq("img.png"))).thenReturn(fetcher);
    @SuppressWarnings("unchecked")
    DataFetcher<Object> fallbackUnusedFetcher = mock(DataFetcher.class);
    when(uriFetcherFactory.build(eq(validAssetUri))).thenReturn(fallbackUnusedFetcher);

    ModelLoader.LoadData<Object> validLoadData =
        stringLoader.buildLoadData(validAssetUriString, IMAGE_SIDE, IMAGE_SIDE, options);
    assertThat(validLoadData).isNotNull();
    final Object assetPayload = new Object();
    doAnswer(
            invocation -> {
              DataFetcher.DataCallback<? super Object> callback = invocation.getArgument(1);
              callback.onDataReady(assetPayload);
              return null;
            })
        .when(fetcher)
        .loadData(eq(Priority.NORMAL), any());

    final AtomicReference<Object> assetLoaded = new AtomicReference<>();
    validLoadData.fetcher.loadData(
        Priority.NORMAL,
        new DataFetcher.DataCallback<Object>() {
          @Override
          public void onDataReady(@Nullable Object data) {
            assetLoaded.set(data);
          }

          @Override
          public void onLoadFailed(@NonNull Exception e) {
            throw new AssertionError("Expected AssetUriLoader to load valid asset URI", e);
          }
        });
    assertThat(assetLoaded.get()).isSameInstanceAs(assetPayload);
    verify(factory).buildFetcher(any(AssetManager.class), eq("img.png"));
    verifyNoInteractions(fallbackUnusedFetcher);
  }

  @Test
  public void modelLoaderRegistry_whenAssetUriLoaderBeforeUriLoader_routesMalformedUrisToUriLoader() {
    Context context = ApplicationProvider.getApplicationContext();
    ModelLoaderRegistry registry =
        new ModelLoaderRegistry(FactoryPools.<Throwable>threadSafeGlideList());
    registry.append(
        Uri.class,
        InputStream.class,
        new AssetUriLoader.StreamFactory(context.getAssets()));
    registry.append(
        Uri.class,
        InputStream.class,
        new UriLoader.StreamFactory(context.getContentResolver()));

    Uri validUri =
        new Uri.Builder()
            .scheme("file")
            .authority("")
            .path("/android_asset/img.png")
            .build();
    List<ModelLoader<Uri, ?>> validLoaders = registry.getModelLoaders(validUri);
    assertThat(validLoaders).hasSize(2);
    assertThat(validLoaders.get(0)).isInstanceOf(AssetUriLoader.class);
    assertThat(validLoaders.get(1)).isInstanceOf(UriLoader.class);
    ModelLoader.LoadData<?> validLoadData =
        validLoaders.get(0).buildLoadData(validUri, IMAGE_SIDE, IMAGE_SIDE, new Options());
    assertThat(validLoadData).isNotNull();
    assertThat(validLoadData.fetcher).isInstanceOf(StreamAssetPathFetcher.class);

    List<Uri> fallbackUris =
        Arrays.asList(
            Uri.parse("file:///android_asset"),
            Uri.parse("file:///android_asset/"),
            Uri.parse("file:/android_asset/a"),
            Uri.parse("file://localhost/android_asset/img.png"),
            new Uri.Builder()
                .scheme("file")
                .authority("localhost")
                .path("/android_asset/img.png")
                .build());

    for (Uri fallbackUri : fallbackUris) {
      List<ModelLoader<Uri, ?>> loaders = registry.getModelLoaders(fallbackUri);
      assertThat(loaders).hasSize(1);
      assertThat(loaders.get(0)).isInstanceOf(UriLoader.class);
      ModelLoader.LoadData<?> loadData =
          loaders.get(0).buildLoadData(fallbackUri, IMAGE_SIDE, IMAGE_SIDE, new Options());
      assertThat(loadData).isNotNull();
      assertThat(loadData.fetcher).isInstanceOf(StreamLocalUriFetcher.class);
    }
  }
}
