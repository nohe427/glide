package com.bumptech.glide.samples.flickr.api;

import android.content.Context;
import androidx.annotation.VisibleForTesting;
import com.android.volley.DefaultRetryPolicy;
import com.android.volley.Request;
import com.android.volley.RequestQueue;
import com.android.volley.toolbox.StringRequest;
import com.android.volley.toolbox.Volley;
import com.bumptech.glide.request.target.Target;
import com.bumptech.glide.util.LruCache;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** A class for interfacing with Flickr's https API. */
public final class Api {
  private static final String BUILD_CONFIG_CLASS =
      "com.bumptech.glide.samples.flickr.BuildConfig";
  private static final String API_KEY_PROPERTY = "flickr.api.key";
  private static final String API_KEY_ENV = "FLICKR_API_KEY";
  private static final String API_KEY_FIELD = "FLICKR_API_KEY";

  private static final String BASE_API_URL = "https://api.flickr.com/services/rest/?method=";
  private static final String FORMAT_AND_API_KEY_PARAM = "&format=json&api_key=";
  private static final String METHOD_SEARCH = "flickr.photos.search";
  private static final String METHOD_RECENT = "flickr.photos.getRecent";
  private static final String TEXT_PARAM = "&text=";
  private static final String HTTPS_LIVE_PREFIX = "https://live.staticflickr.com/";
  private static final String HTTPS_FARM_PREFIX = "https://farm";
  private static final String STATICFLICKR_HOST_SUFFIX = ".staticflickr.com/";
  private static final char[] HEX_DIGITS = "0123456789ABCDEF".toCharArray();
  private static final int MAX_URLS_TO_CACHE = 2000;
  private static final LruCache<UrlCacheKey, String> CACHED_URLS =
      new LruCache<>(MAX_URLS_TO_CACHE);
  private static final PhotoJsonStringParser PARSER = new PhotoJsonStringParser();
  private static final int MAX_ITEMS_PER_PAGE = 300;

  /**
   * Safe search is on by default in Flickr's API and/or enabling it isn't very effective. Instead
   * we'll force all images to be from Flickr's commons project, which tends to be historic images.
   * Those appear much safer than a standard search.
   */
  private static final String SAFE_SEARCH = "&is_commons=1";

  private static final String PER_PAGE = "&per_page=" + MAX_ITEMS_PER_PAGE;

  private static final int[] SORTED_SIZE_EDGES = {75, 100, 150, 240, 320, 640, 1024};
  private static final String[] SIZE_KEYS = {"s", "t", "q", "m", "n", "z", "b"};

  public static final int SQUARE_THUMB_SIZE = SORTED_SIZE_EDGES[0];

  private static volatile Api api;
  private static volatile ApiKeyConfig apiKeyConfig = new ApiKeyConfig(resolveInitialApiKey());
  private static volatile boolean hasExplicitApiKeyOverride;

  /** Returns the currently configured Flickr API key, or an empty string if unconfigured. */
  public static String getApiKey() {
    return apiKeyConfig.raw;
  }

  /**
   * Applies a build-time API key (such as {@code BuildConfig.FLICKR_API_KEY}) unless an explicit
   * runtime override has already been set or the supplied key is empty.
   */
  public static void configureApiKey(String apiKey) {
    String normalized = normalizeApiKey(apiKey);
    if (!normalized.isEmpty() && !hasExplicitApiKeyOverride) {
      updateApiKeyConfig(normalized);
    }
  }

  /** Explicitly sets the Flickr API key used for REST requests. */
  public static void setApiKey(String apiKey) {
    hasExplicitApiKeyOverride = true;
    updateApiKeyConfig(normalizeApiKey(apiKey));
  }

  /** Resets any explicit runtime API key override back to environment/BuildConfig defaults. */
  @VisibleForTesting
  public static void resetApiKeyForTest() {
    hasExplicitApiKeyOverride = false;
    updateApiKeyConfig(resolveInitialApiKey());
  }

  private static void updateApiKeyConfig(String normalized) {
    ApiKeyConfig current = apiKeyConfig;
    if (!current.raw.equals(normalized)) {
      apiKeyConfig = new ApiKeyConfig(normalized);
      Api instance = api;
      if (instance != null) {
        instance.lastQueryResult = null;
      }
    }
  }

  private static String resolveInitialApiKey() {
    String fromSysProp = normalizeApiKey(System.getProperty(API_KEY_PROPERTY));
    if (!fromSysProp.isEmpty()) {
      return fromSysProp;
    }
    String fromEnv = normalizeApiKey(System.getenv(API_KEY_ENV));
    if (!fromEnv.isEmpty()) {
      return fromEnv;
    }
    return readBuildConfigApiKey();
  }

  private static String readBuildConfigApiKey() {
    try {
      Class<?> buildConfigClass = Class.forName(BUILD_CONFIG_CLASS);
      Object value = buildConfigClass.getField(API_KEY_FIELD).get(null);
      return value instanceof String ? normalizeApiKey((String) value) : "";
    } catch (ClassNotFoundException
        | NoSuchFieldException
        | IllegalAccessException
        | SecurityException
        | LinkageError ignored) {
      return "";
    }
  }

  private static String normalizeApiKey(String value) {
    return value == null ? "" : value.trim();
  }

  private static boolean isOriginalOrUnbounded(int width, int height) {
    return width == Target.SIZE_ORIGINAL
        || height == Target.SIZE_ORIGINAL
        || width <= 0 && height <= 0;
  }

  private static int getSizeIndex(int width, int height) {
    if (isOriginalOrUnbounded(width, height)) {
      return SORTED_SIZE_EDGES.length - 1;
    }
    final int largestEdge = Math.max(width, height);
    for (int i = 0; i < SORTED_SIZE_EDGES.length; i++) {
      if (largestEdge <= SORTED_SIZE_EDGES[i]) {
        return i;
      }
    }
    return SORTED_SIZE_EDGES.length - 1;
  }

  private static String getSizeKey(int width, int height) {
    return SIZE_KEYS[getSizeIndex(width, height)];
  }

  static String getCacheableUrl(Photo photo) {
    String farm = photo.getFarm();
    String server = photo.getServer();
    String id = photo.getId();
    String secret = photo.getSecret();
    boolean useLive = isNullOrBlank(farm) || "0".equals(farm);
    int capacity =
        (useLive
                ? HTTPS_LIVE_PREFIX.length()
                : HTTPS_FARM_PREFIX.length() + farm.length() + STATICFLICKR_HOST_SUFFIX.length())
            + server.length()
            + id.length()
            + secret.length()
            + 3;
    StringBuilder sb = new StringBuilder(capacity);
    if (useLive) {
      sb.append(HTTPS_LIVE_PREFIX);
    } else {
      sb.append(HTTPS_FARM_PREFIX).append(farm).append(STATICFLICKR_HOST_SUFFIX);
    }
    return sb.append(server).append('/').append(id).append('_').append(secret).append('_').toString();
  }

  private static boolean isNullOrBlank(String value) {
    if (value == null || value.isEmpty()) {
      return true;
    }
    for (int i = 0, len = value.length(); i < len; i++) {
      if (value.charAt(i) > ' ') {
        return false;
      }
    }
    return true;
  }

  public static String getPhotoURL(Photo photo, int width, int height) {
    return getPhotoUrl(photo, getSizeKey(width, height));
  }

  public static List<String> getAlternateUrls(Photo photo, int width, int height) {
    int startIndex = getSizeIndex(width, height) + 1;
    int remaining = SIZE_KEYS.length - startIndex;
    if (remaining <= 0) {
      return Collections.emptyList();
    }
    List<String> result = new ArrayList<>(remaining);
    for (int i = startIndex; i < SIZE_KEYS.length; i++) {
      result.add(getPhotoUrl(photo, SIZE_KEYS[i]));
    }
    return result;
  }

  private static String getPhotoUrl(Photo photo, String sizeKey) {
    UrlCacheKey entry = new UrlCacheKey(photo, sizeKey);
    String result = CACHED_URLS.get(entry);
    if (result == null) {
      result = photo.getPartialUrl() + sizeKey + ".jpg";
      CACHED_URLS.put(entry, result);
    }
    return result;
  }

  static String getSearchUrl(String text, boolean requireSafeOverQuality) {
    String encodedKey = apiKeyConfig.encoded;
    int extraLen = text != null ? text.length() : 0;
    int capacity =
        BASE_API_URL.length()
            + METHOD_SEARCH.length()
            + FORMAT_AND_API_KEY_PARAM.length()
            + encodedKey.length()
            + TEXT_PARAM.length()
            + extraLen
            + PER_PAGE.length()
            + (requireSafeOverQuality ? SAFE_SEARCH.length() : 0);
    StringBuilder sb = new StringBuilder(capacity);
    sb.append(BASE_API_URL)
        .append(METHOD_SEARCH)
        .append(FORMAT_AND_API_KEY_PARAM)
        .append(encodedKey)
        .append(TEXT_PARAM);
    appendEncodedQueryComponent(sb, text);
    sb.append(PER_PAGE);
    if (requireSafeOverQuality) {
      sb.append(SAFE_SEARCH);
    }
    return sb.toString();
  }

  static String getRecentUrl() {
    String encodedKey = apiKeyConfig.encoded;
    int capacity =
        BASE_API_URL.length()
            + METHOD_RECENT.length()
            + FORMAT_AND_API_KEY_PARAM.length()
            + encodedKey.length()
            + PER_PAGE.length();
    return new StringBuilder(capacity)
        .append(BASE_API_URL)
        .append(METHOD_RECENT)
        .append(FORMAT_AND_API_KEY_PARAM)
        .append(encodedKey)
        .append(PER_PAGE)
        .toString();
  }

  private static String encodeQueryComponent(String value) {
    if (value == null || value.isEmpty()) {
      return "";
    }
    StringBuilder sb = new StringBuilder(value.length());
    appendEncodedQueryComponent(sb, value);
    return sb.toString();
  }

  private static void appendEncodedQueryComponent(StringBuilder sb, String value) {
    if (value == null || value.isEmpty()) {
      return;
    }
    int len = value.length();
    for (int i = 0; i < len; i++) {
      char c = value.charAt(i);
      if (c < 0x80) {
        if (isUnreservedUrlByte(c)) {
          sb.append(c);
        } else {
          sb.append('%').append(HEX_DIGITS[c >>> 4]).append(HEX_DIGITS[c & 0x0F]);
        }
      } else {
        String remaining = i == 0 ? value : value.substring(i);
        byte[] bytes = remaining.getBytes(StandardCharsets.UTF_8);
        for (byte b : bytes) {
          int code = b & 0xFF;
          if (isUnreservedUrlByte(code)) {
            sb.append((char) code);
          } else {
            sb.append('%').append(HEX_DIGITS[code >>> 4]).append(HEX_DIGITS[code & 0x0F]);
          }
        }
        return;
      }
    }
  }

  private static boolean isUnreservedUrlByte(int code) {
    return code >= 'A' && code <= 'Z'
        || code >= 'a' && code <= 'z'
        || code >= '0' && code <= '9'
        || code == '-'
        || code == '_'
        || code == '.'
        || code == '~';
  }

  /** An interface for listening for search results from the Flickr API. */
  public interface QueryListener {
    /**
     * Called when a search completes successfully.
     *
     * @param query The query used to obtain the results.
     * @param photos A list of images that were found for the given search term.
     */
    void onSearchCompleted(Query query, List<Photo> photos);

    /**
     * Called when a search fails.
     *
     * @param query The query we attempted to obtain results for.
     * @param e The exception that caused the search to fail.
     */
    void onSearchFailed(Query query, Exception e);
  }

  public static Api get(Context context) {
    if (api == null) {
      api = new Api(context);
    }
    return api;
  }

  @VisibleForTesting
  static Api createForTest(RequestQueue requestQueue) {
    return new Api(requestQueue);
  }

  private final RequestQueue requestQueue;
  private final Set<QueryListener> queryListeners = new HashSet<>();
  private volatile QueryResult lastQueryResult;

  private Api(Context context) {
    this(Volley.newRequestQueue(context.getApplicationContext()));
  }

  private Api(RequestQueue requestQueue) {
    this.requestQueue = requestQueue;
    QueryListener queryListener =
        new QueryListener() {
          @Override
          public void onSearchCompleted(Query query, List<Photo> photos) {
            lastQueryResult = new QueryResult(query, photos);
          }

          @Override
          public void onSearchFailed(Query query, Exception e) {
            lastQueryResult = null;
          }
        };
    queryListeners.add(queryListener);
  }

  public void registerSearchListener(QueryListener queryListener) {
    queryListeners.add(queryListener);
  }

  public void unregisterSearchListener(QueryListener queryListener) {
    queryListeners.remove(queryListener);
  }

  public void query(Query query) {
    if (query == null) {
      return;
    }
    QueryResult cachedResult = lastQueryResult;
    if (cachedResult != null && cachedResult.query.equals(query)) {
      for (QueryListener listener : queryListeners) {
        listener.onSearchCompleted(cachedResult.query, cachedResult.results);
      }
      return;
    }

    FlickrQueryResponseListener responseListener =
        new FlickrQueryResponseListener(PARSER, query, queryListeners);
    StringRequest request =
        new StringRequest(Request.Method.GET, query.getUrl(), responseListener, responseListener);
    request.setRetryPolicy(
        new DefaultRetryPolicy(
            DefaultRetryPolicy.DEFAULT_TIMEOUT_MS, 3, DefaultRetryPolicy.DEFAULT_BACKOFF_MULT));
    requestQueue.add(request);
  }

  private static final class ApiKeyConfig {
    private final String raw;
    private final String encoded;

    private ApiKeyConfig(String raw) {
      this.raw = raw;
      this.encoded = encodeQueryComponent(raw);
    }
  }

  private static final class QueryResult {
    private final Query query;
    private final List<Photo> results;

    private QueryResult(Query query, List<Photo> results) {
      this.query = query;
      this.results = results;
    }
  }

  private static final class UrlCacheKey {
    private final Photo photo;
    private final String sizeKey;

    private UrlCacheKey(Photo photo, String sizeKey) {
      this.photo = photo;
      this.sizeKey = sizeKey;
    }

    @Override
    public boolean equals(Object o) {
      if (this == o) {
        return true;
      }
      if (!(o instanceof UrlCacheKey)) {
        return false;
      }
      UrlCacheKey other = (UrlCacheKey) o;
      return Objects.equals(photo, other.photo) && Objects.equals(sizeKey, other.sizeKey);
    }

    @Override
    public int hashCode() {
      int result = Objects.hashCode(photo);
      result = 31 * result + Objects.hashCode(sizeKey);
      return result;
    }
  }
}
