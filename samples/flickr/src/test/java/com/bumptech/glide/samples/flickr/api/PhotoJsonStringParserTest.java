package com.bumptech.glide.samples.flickr.api;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONException;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** Unit tests for {@link PhotoJsonStringParser}, {@link Photo}, and response error handling. */
@RunWith(RobolectricTestRunner.class)
public final class PhotoJsonStringParserTest {

  private final PhotoJsonStringParser parser = new PhotoJsonStringParser();

  @Test
  public void parse_jsonpWithAndWithoutTrailingSemicolon_parsesPhotos() throws JSONException {
    String jsonp =
        "jsonFlickrApi({\"photos\":{\"photo\":[{\"id\":\"1\",\"owner\":\"o\","
            + "\"secret\":\"s\",\"server\":\"2\",\"farm\":5,\"title\":\"Plane\"}]},"
            + "\"stat\":\"ok\"})";
    List<Photo> photos = parser.parse(jsonp);
    assertThat(photos).hasSize(1);
    assertThat(photos.get(0).getId()).isEqualTo("1");
    assertThat(photos.get(0).getFarm()).isEqualTo("5");
    assertThat(photos.get(0).getTitle()).isEqualTo("Plane");

    String withSemicolon = "  " + jsonp + ";  ";
    List<Photo> semicolonPhotos = parser.parse(withSemicolon);
    assertThat(semicolonPhotos).isEqualTo(photos);
  }

  @Test
  public void parse_rawJsonWithoutWrapper_parsesPhotos() throws JSONException {
    String rawJson =
        "{\"photos\":{\"photo\":[{\"id\":9001,\"owner\":\"u1\",\"secret\":\"sec\","
            + "\"server\":42,\"farm\":\"0\",\"title\":\"Raw\"}]},\"stat\":\"ok\"}";

    List<Photo> photos = parser.parse(rawJson);
    assertThat(photos).hasSize(1);
    Photo photo = photos.get(0);
    assertThat(photo.getId()).isEqualTo("9001");
    assertThat(photo.getServer()).isEqualTo("42");
    assertThat(photo.getFarm()).isEqualTo("0");
    assertThat(photo.getTitle()).isEqualTo("Raw");
  }

  @Test
  public void parse_nullOrMissingTitle_normalizesToEmptyString() throws JSONException {
    String payload =
        "{\"photos\":{\"photo\":["
            + "{\"id\":\"101\",\"owner\":\"u1\",\"secret\":\"s1\",\"server\":\"10\",\"farm\":1,"
            + "\"title\":null},"
            + "{\"id\":\"102\",\"owner\":\"u2\",\"secret\":\"s2\",\"server\":\"11\",\"farm\":2}"
            + "]},\"stat\":\"ok\"}";

    List<Photo> photos = parser.parse(payload);
    assertThat(photos).hasSize(2);
    assertThat(photos.get(0).getTitle()).isEmpty();
    assertThat(photos.get(1).getTitle()).isEmpty();
  }

  @Test
  public void parse_shortEmptyMalformedOrFailPayloads_throwsJsonException() {
    assertThrows(JSONException.class, () -> parser.parse(null));
    assertThrows(JSONException.class, () -> parser.parse(""));
    assertThrows(JSONException.class, () -> parser.parse("   "));
    assertThrows(JSONException.class, () -> parser.parse("short"));
    assertThrows(JSONException.class, () -> parser.parse("jsonFlickrApi("));
    assertThrows(JSONException.class, () -> parser.parse("jsonFlickrApi()"));
    assertThrows(JSONException.class, () -> parser.parse("jsonFlickrApi({}"));
    assertThrows(JSONException.class, () -> parser.parse("{\"photos\":{\"photo\":[]}} trailing"));
    assertThrows(
        JSONException.class,
        () -> parser.parse("{\"photos\":{\"photo\":[{\"id\":null,\"owner\":\"o\","
            + "\"secret\":\"s\",\"server\":\"2\",\"farm\":5}]}}"));

    JSONException statFail =
        assertThrows(
            JSONException.class,
            () ->
                parser.parse(
                    "jsonFlickrApi({\"stat\":\"fail\",\"code\":100,"
                        + "\"message\":\"Invalid API Key\"})"));
    assertThat(statFail).hasMessageThat().contains("Invalid API Key");
  }

  @Test
  public void responseListener_shortOrEmptyPayload_notifiesSearchFailed() {
    AtomicReference<Exception> failure = new AtomicReference<>();
    Query query = new SearchQuery("test");
    FlickrQueryResponseListener listener =
        new FlickrQueryResponseListener(
            parser,
            query,
            Collections.singletonList(
                new Api.QueryListener() {
                  @Override
                  public void onSearchCompleted(Query q, List<Photo> photos) {
                    throw new AssertionError("Expected failure");
                  }

                  @Override
                  public void onSearchFailed(Query q, Exception e) {
                    failure.set(e);
                  }
                }));

    listener.onResponse("");
    assertThat(failure.get()).isInstanceOf(JSONException.class);

    failure.set(null);
    listener.onResponse("502");
    assertThat(failure.get()).isInstanceOf(JSONException.class);
  }
}
