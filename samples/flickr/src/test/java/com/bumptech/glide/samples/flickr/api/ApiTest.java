package com.bumptech.glide.samples.flickr.api;

import static com.google.common.truth.Truth.assertThat;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import androidx.test.core.app.ApplicationProvider;
import com.android.volley.ExecutorDelivery;
import com.android.volley.Request;
import com.android.volley.RequestQueue;
import com.android.volley.Response;
import com.android.volley.ResponseDelivery;
import com.android.volley.toolbox.NoCache;
import com.bumptech.glide.request.target.Target;
import com.bumptech.glide.samples.flickr.BuildConfig;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** Unit tests for {@link Api} URL construction, size-bucket selection, encoding, and caching. */
@RunWith(RobolectricTestRunner.class)
public final class ApiTest {

  @Before
  public void setUp() {
    System.clearProperty("flickr.api.key");
    Api.resetApiKeyForTest();
  }

  @After
  public void tearDown() {
    System.clearProperty("flickr.api.key");
    Api.resetApiKeyForTest();
  }

  private static Photo newPhoto(String farm) throws JSONException {
    return new Photo(
        new JSONObject()
            .put("id", "5001001")
            .put("owner", "glide-aviation")
            .put("title", "Airplane Over Pacific Coast")
            .put("server", "65535")
            .put("farm", farm)
            .put("secret", "a1b2c3"));
  }

  @Test
  public void getPhotoUrl_sizeOriginalAndNonPositiveDimensions_resolvesLargestBucketWithoutAlternates()
      throws JSONException {
    Photo photo = newPhoto("66");
    String expectedFullUrl = "https://farm66.staticflickr.com/65535/5001001_a1b2c3_b.jpg";

    assertThat(Api.getPhotoURL(photo, Target.SIZE_ORIGINAL, Target.SIZE_ORIGINAL))
        .isEqualTo(expectedFullUrl);
    assertThat(Api.getPhotoURL(photo, Target.SIZE_ORIGINAL, 75)).isEqualTo(expectedFullUrl);
    assertThat(Api.getPhotoURL(photo, 75, Target.SIZE_ORIGINAL)).isEqualTo(expectedFullUrl);
    assertThat(Api.getPhotoURL(photo, 0, 0)).isEqualTo(expectedFullUrl);
    assertThat(Api.getPhotoURL(photo, -1, -1)).isEqualTo(expectedFullUrl);

    assertThat(Api.getAlternateUrls(photo, Target.SIZE_ORIGINAL, Target.SIZE_ORIGINAL)).isEmpty();
    assertThat(Api.getAlternateUrls(photo, Target.SIZE_ORIGINAL, 75)).isEmpty();
    assertThat(Api.getAlternateUrls(photo, 75, Target.SIZE_ORIGINAL)).isEmpty();
    assertThat(Api.getAlternateUrls(photo, 0, 0)).isEmpty();
    assertThat(Api.getAlternateUrls(photo, -1, -1)).isEmpty();
  }

  @Test
  public void getPhotoUrl_positiveThresholds_selectsExpectedSizeKeysAndAlternates()
      throws JSONException {
    Photo photo = newPhoto("66");
    String prefix = "https://farm66.staticflickr.com/65535/5001001_a1b2c3_";

    assertThat(Api.getPhotoURL(photo, 75, 75)).isEqualTo(prefix + "s.jpg");
    assertThat(Api.getPhotoURL(photo, 0, 75)).isEqualTo(prefix + "s.jpg");
    assertThat(Api.getPhotoURL(photo, 76, 75)).isEqualTo(prefix + "t.jpg");
    assertThat(Api.getPhotoURL(photo, 101, 100)).isEqualTo(prefix + "q.jpg");
    assertThat(Api.getPhotoURL(photo, 240, 240)).isEqualTo(prefix + "m.jpg");
    assertThat(Api.getPhotoURL(photo, 320, 320)).isEqualTo(prefix + "n.jpg");
    assertThat(Api.getPhotoURL(photo, 640, 640)).isEqualTo(prefix + "z.jpg");
    assertThat(Api.getPhotoURL(photo, 1024, 1024)).isEqualTo(prefix + "b.jpg");
    assertThat(Api.getPhotoURL(photo, 2048, 2048)).isEqualTo(prefix + "b.jpg");

    assertThat(Api.getAlternateUrls(photo, 240, 240))
        .containsExactly(prefix + "n.jpg", prefix + "z.jpg", prefix + "b.jpg")
        .inOrder();
    assertThat(Api.getAlternateUrls(photo, 1024, 1024)).isEmpty();
  }

  @Test
  public void getCacheableUrl_usesHttpsAndLiveStaticFlickrForZeroOrBlankFarm()
      throws JSONException {
    assertThat(Api.getCacheableUrl(newPhoto("66")))
        .isEqualTo("https://farm66.staticflickr.com/65535/5001001_a1b2c3_");
    assertThat(Api.getCacheableUrl(newPhoto("0")))
        .isEqualTo("https://live.staticflickr.com/65535/5001001_a1b2c3_");
    assertThat(Api.getCacheableUrl(newPhoto(" ")))
        .isEqualTo("https://live.staticflickr.com/65535/5001001_a1b2c3_");
    assertThat(Api.getPhotoURL(newPhoto("0"), 240, 240))
        .isEqualTo("https://live.staticflickr.com/65535/5001001_a1b2c3_m.jpg");
  }

  @Test
  public void getSearchUrl_percentEncodesSpecialAndUtf8Characters() {
    Api.setApiKey("test-key");
    String url = Api.getSearchUrl("a & b", false);
    assertThat(url).contains("method=flickr.photos.search");
    assertThat(url).contains("&api_key=test-key&text=a%20%26%20b&per_page=300");
    assertThat(url).doesNotContain("&is_commons=1");

    String utf8SafeUrl = Api.getSearchUrl("vintage plane & café-1_2.3~", true);
    assertThat(utf8SafeUrl)
        .contains(
            "&api_key=test-key&text=vintage%20plane%20%26%20caf%C3%A9-1_2.3~&per_page=300&is_commons=1");

    String emptyUrl = Api.getSearchUrl("", false);
    assertThat(emptyUrl).contains("&text=&per_page=300");

    String nullUrl = Api.getSearchUrl(null, false);
    assertThat(nullUrl).contains("&text=&per_page=300");
  }

  @Test
  public void getRecentUrl_placesPerPageAfterFormatAndConfiguredApiKey() {
    Api.setApiKey("sample key&1");
    assertThat(Api.getRecentUrl())
        .isEqualTo(
            "https://api.flickr.com/services/rest/?method=flickr.photos.getRecent"
                + "&format=json&api_key=sample%20key%261&per_page=300");

    Api.setApiKey("");
    assertThat(Api.getRecentUrl())
        .isEqualTo(
            "https://api.flickr.com/services/rest/?method=flickr.photos.getRecent"
                + "&format=json&api_key=&per_page=300");
  }

  @Test
  public void apiKey_externalizedViaBuildConfigAndSystemProperty_withoutHardcodedKey() {
    assertThat(BuildConfig.FLICKR_API_KEY).isNotNull();

    System.setProperty("flickr.api.key", "  prop-api-key  ");
    Api.resetApiKeyForTest();
    assertThat(Api.getApiKey()).isEqualTo("prop-api-key");
    assertThat(Api.getRecentUrl()).contains("&api_key=prop-api-key&per_page=300");

    System.clearProperty("flickr.api.key");
    Api.resetApiKeyForTest();
    Api.configureApiKey("configured-build-key");
    assertThat(Api.getApiKey()).isEqualTo("configured-build-key");

    Api.setApiKey("explicit-key");
    Api.configureApiKey("ignored-after-override");
    assertThat(Api.getApiKey()).isEqualTo("explicit-key");
  }

  @Test
  public void manifestAndUrls_disallowCleartextAndRequireHttps() throws JSONException {
    Context context = ApplicationProvider.getApplicationContext();
    int flags = context.getApplicationInfo().flags;
    assertThat(flags & ApplicationInfo.FLAG_USES_CLEARTEXT_TRAFFIC).isEqualTo(0);
    assertThat(
            context
                .getResources()
                .getIdentifier("network_security_config", "xml", context.getPackageName()))
        .isEqualTo(0);

    Api.setApiKey("https-check-key");
    assertThat(Api.getRecentUrl()).startsWith("https://");
    assertThat(Api.getSearchUrl("airplane", true)).startsWith("https://");
    assertThat(Api.getCacheableUrl(newPhoto("66"))).startsWith("https://");
    assertThat(Api.getCacheableUrl(newPhoto("0"))).startsWith("https://");
    assertThat(Api.getPhotoURL(newPhoto("66"), 240, 240)).startsWith("https://");
    for (String altUrl : Api.getAlternateUrls(newPhoto("66"), 240, 240)) {
      assertThat(altUrl).startsWith("https://");
    }
  }

  @Test
  public void query_cacheDifferentiatesRequireSafeOverQualityAndHandlesNullQuery() {
    Api.setApiKey("cache-test-key");
    List<String> requestedUrls = new ArrayList<>();
    ResponseDelivery delivery = new ExecutorDelivery(Runnable::run);
    RequestQueue fakeQueue =
        new RequestQueue(new NoCache(), request -> null, 0, delivery) {
          @Override
          public <T> Request<T> add(Request<T> request) {
            String url = request.getUrl();
            requestedUrls.add(url);
            String payload =
                url.contains("&is_commons=1")
                    ? "{\"photos\":{\"photo\":[{\"id\":\"1\",\"owner\":\"o\","
                        + "\"secret\":\"s\",\"server\":\"2\",\"farm\":5,\"title\":\"Safe\"}]},"
                        + "\"stat\":\"ok\"}"
                    : "{\"photos\":{\"photo\":[{\"id\":\"2\",\"owner\":\"o\","
                        + "\"secret\":\"s\",\"server\":\"2\",\"farm\":5,\"title\":\"Standard\"}]},"
                        + "\"stat\":\"ok\"}";
            @SuppressWarnings("unchecked")
            Response<T> response = (Response<T>) Response.success(payload, null);
            delivery.postResponse(request, response);
            return request;
          }
        };

    Api testApi = Api.createForTest(fakeQueue);
    List<List<Photo>> received = new ArrayList<>();
    testApi.registerSearchListener(
        new Api.QueryListener() {
          @Override
          public void onSearchCompleted(Query query, List<Photo> photos) {
            received.add(photos);
          }

          @Override
          public void onSearchFailed(Query query, Exception e) {
            throw new AssertionError("Unexpected failure", e);
          }
        });

    testApi.query(null);
    assertThat(requestedUrls).isEmpty();
    assertThat(received).isEmpty();

    SearchQuery safeQuery = new SearchQuery("airplane").requireSafeOverQuality();
    SearchQuery unsafeQuery = new SearchQuery("airplane");

    testApi.query(safeQuery);
    assertThat(requestedUrls).hasSize(1);
    assertThat(received).hasSize(1);
    assertThat(received.get(0).get(0).getId()).isEqualTo("1");

    // Equal safe query hits cache without queuing another request.
    testApi.query(new SearchQuery("airplane").requireSafeOverQuality());
    assertThat(requestedUrls).hasSize(1);
    assertThat(received).hasSize(2);
    assertThat(received.get(1).get(0).getId()).isEqualTo("1");

    // Non-safe query with same text must NOT hit safe cache.
    testApi.query(unsafeQuery);
    assertThat(requestedUrls).hasSize(2);
    assertThat(received).hasSize(3);
    assertThat(received.get(2).get(0).getId()).isEqualTo("2");
  }
}
