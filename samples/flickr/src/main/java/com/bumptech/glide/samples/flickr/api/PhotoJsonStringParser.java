package com.bumptech.glide.samples.flickr.api;

import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Parses a list of {@link Photo} objects from a Flickr API response string containing JSON data.
 */
final class PhotoJsonStringParser {
  private static final String JSONP_PREFIX = "jsonFlickrApi(";
  private static final String JSONP_SUFFIX = ")";
  private static final String JSONP_SUFFIX_SEMICOLON = ";";

  List<Photo> parse(String response) throws JSONException {
    String jsonPayload = unwrapJsonFlickrApi(response);
    if (!jsonPayload.startsWith("{") || !jsonPayload.endsWith("}")) {
      throw new JSONException("Expected Flickr JSON root object");
    }
    JSONObject searchResults = new JSONObject(jsonPayload);
    if ("fail".equals(searchResults.optString("stat"))) {
      String message =
          searchResults.isNull("message")
              ? "Flickr API returned stat=fail"
              : searchResults.optString("message", "Flickr API returned stat=fail");
      throw new JSONException(message);
    }
    JSONArray photos = searchResults.getJSONObject("photos").getJSONArray("photo");
    List<Photo> results = new ArrayList<>(photos.length());
    for (int i = 0, size = photos.length(); i < size; i++) {
      results.add(new Photo(photos.getJSONObject(i)));
    }

    return results;
  }

  private static String unwrapJsonFlickrApi(String rawResponse) throws JSONException {
    if (rawResponse == null) {
      throw new JSONException("Empty Flickr API response");
    }
    String trimmed = rawResponse.trim();
    if (trimmed.isEmpty()) {
      throw new JSONException("Empty Flickr API response");
    }
    if (!trimmed.startsWith(JSONP_PREFIX)) {
      return trimmed;
    }
    String withoutSemicolon =
        trimmed.endsWith(JSONP_SUFFIX_SEMICOLON)
            ? trimmed.substring(0, trimmed.length() - 1).trim()
            : trimmed;
    if (!withoutSemicolon.endsWith(JSONP_SUFFIX)) {
      throw new JSONException("Malformed jsonFlickrApi(...) wrapper");
    }
    String unwrapped =
        withoutSemicolon.substring(JSONP_PREFIX.length(), withoutSemicolon.length() - 1).trim();
    if (unwrapped.isEmpty()) {
      throw new JSONException("Empty jsonFlickrApi(...) payload");
    }
    return unwrapped;
  }
}
