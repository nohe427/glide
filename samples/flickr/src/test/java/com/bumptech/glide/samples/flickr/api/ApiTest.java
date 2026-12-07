package com.bumptech.glide.samples.flickr.api;

import static com.google.common.truth.Truth.assertThat;

import com.bumptech.glide.request.target.Target;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** Unit tests for {@link Api} URL construction, size-bucket selection, and encoding. */
@RunWith(RobolectricTestRunner.class)
public final class ApiTest {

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
    String url = Api.getSearchUrl("a & b", false);
    assertThat(url).contains("method=flickr.photos.search");
    assertThat(url).contains("&text=a%20%26%20b&per_page=300");
    assertThat(url).doesNotContain("&is_commons=1");

    String utf8SafeUrl = Api.getSearchUrl("vintage plane & café-1_2.3~", true);
    assertThat(utf8SafeUrl)
        .contains("&text=vintage%20plane%20%26%20caf%C3%A9-1_2.3~&per_page=300&is_commons=1");

    String emptyUrl = Api.getSearchUrl("", false);
    assertThat(emptyUrl).contains("&text=&per_page=300");

    String nullUrl = Api.getSearchUrl(null, false);
    assertThat(nullUrl).contains("&text=&per_page=300");
  }

  @Test
  public void getRecentUrl_placesPerPageAfterFormatAndApiKey() {
    String recentUrl = Api.getRecentUrl();
    assertThat(recentUrl)
        .isEqualTo(
            "https://api.flickr.com/services/rest/?method=flickr.photos.getRecent"
                + "&format=json&api_key=f0e6fbb5fdf1f3842294a1d21f84e8a6&per_page=300");
  }
}
