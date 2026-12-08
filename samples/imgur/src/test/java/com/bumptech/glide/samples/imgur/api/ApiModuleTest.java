package com.bumptech.glide.samples.imgur.api;

import static com.google.common.truth.Truth.assertThat;

import com.bumptech.glide.samples.imgur.BuildConfig;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/** Unit tests for {@link ApiModule} and {@link ImgurService} credential hygiene. */
@RunWith(JUnit4.class)
public final class ApiModuleTest {

  private static final String LEGACY_HARDCODED_CLIENT_ID = "36d1f6bef16370c";

  @Test
  public void imgurService_doesNotHardcodeClientIdField() {
    assertThat(ImgurService.class.getDeclaredFields()).isEmpty();
  }

  @Test
  public void buildConfig_doesNotContainLegacyHardcodedClientId() {
    assertThat(BuildConfig.IMGUR_CLIENT_ID).isNotEqualTo(LEGACY_HARDCODED_CLIENT_ID);
  }

  @Test
  public void createOkHttpClient_whenClientIdIsNullOrBlank_omitsAuthorizationHeader()
      throws IOException {
    assertThat(captureAuthorizationHeader(null)).isNull();
    assertThat(captureAuthorizationHeader("")).isNull();
    assertThat(captureAuthorizationHeader("   ")).isNull();
    assertThat(ApiModule.createOkHttpClient("").interceptors()).isEmpty();
  }

  @Test
  public void createOkHttpClient_whenClientIdConfigured_addsTrimmedAuthorizationHeader()
      throws IOException {
    assertThat(captureAuthorizationHeader("  sample-client-id  "))
        .isEqualTo("Client-ID sample-client-id");
  }

  private static String captureAuthorizationHeader(String clientId) throws IOException {
    AtomicReference<Request> observedRequest = new AtomicReference<>();
    OkHttpClient baseClient = ApiModule.createOkHttpClient(clientId);
    OkHttpClient testClient =
        baseClient
            .newBuilder()
            .addInterceptor(
                chain -> {
                  observedRequest.set(chain.request());
                  return new Response.Builder()
                      .request(chain.request())
                      .protocol(Protocol.HTTP_1_1)
                      .code(200)
                      .message("OK")
                      .body(ResponseBody.create("{}", MediaType.parse("application/json")))
                      .build();
                })
            .build();

    Request request = new Request.Builder().url("https://api.imgur.com/3/gallery/hot/viral/0").build();
    try (Response response = testClient.newCall(request).execute()) {
      assertThat(response.code()).isEqualTo(200);
    }
    return observedRequest.get().header("Authorization");
  }
}
