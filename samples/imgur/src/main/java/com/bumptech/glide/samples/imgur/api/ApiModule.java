package com.bumptech.glide.samples.imgur.api;

import androidx.annotation.Nullable;
import com.bumptech.glide.samples.imgur.BuildConfig;
import dagger.Module;
import dagger.Provides;
import java.io.IOException;
import java.util.List;
import javax.inject.Named;
import javax.inject.Singleton;
import okhttp3.Interceptor;
import okhttp3.OkHttpClient;
import okhttp3.Response;
import retrofit2.Retrofit;
import retrofit2.adapter.rxjava.RxJavaCallAdapterFactory;
import retrofit2.converter.gson.GsonConverterFactory;
import rx.Observable;

/** Provides classes related to the Imgur API via Dagger. */
@Module
public final class ApiModule {

  private static final String BASE_URL = "https://api.imgur.com/3/";

  @Singleton
  @Named("hotViralImages")
  @Provides
  Observable<List<Image>> provideHotViralImages(ImgurObservables imgurObservables) {
    return imgurObservables.getHotViralImages(5 /*maxPages*/);
  }

  @Provides
  ImgurObservables imgurObservables(ImgurService imgurService) {
    return new ImgurObservables(imgurService);
  }

  @Provides
  ImgurService getImgurService(Retrofit retrofit) {
    return retrofit.create(ImgurService.class);
  }

  @Provides
  Retrofit retrofit() {
    return createRetrofit(BuildConfig.IMGUR_CLIENT_ID, BASE_URL);
  }

  static Retrofit createRetrofit(@Nullable String clientId, String baseUrl) {
    return new Retrofit.Builder()
        .client(createOkHttpClient(clientId))
        .addConverterFactory(GsonConverterFactory.create())
        .addCallAdapterFactory(RxJavaCallAdapterFactory.create())
        .baseUrl(baseUrl)
        .build();
  }

  static OkHttpClient createOkHttpClient(@Nullable String clientId) {
    OkHttpClient.Builder clientBuilder = new OkHttpClient.Builder();
    if (clientId != null) {
      String trimmedClientId = clientId.trim();
      if (!trimmedClientId.isEmpty()) {
        final String authorizationHeader = "Client-ID " + trimmedClientId;
        clientBuilder.addInterceptor(
            new Interceptor() {
              @Override
              public Response intercept(Chain chain) throws IOException {
                return chain.proceed(
                    chain
                        .request()
                        .newBuilder()
                        .addHeader("Authorization", authorizationHeader)
                        .build());
              }
            });
      }
    }
    return clientBuilder.build();
  }
}
