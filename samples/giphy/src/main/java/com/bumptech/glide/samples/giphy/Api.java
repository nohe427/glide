package com.bumptech.glide.samples.giphy;

import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.bumptech.glide.util.Util;
import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.UnsupportedEncodingException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.logging.Level;
import java.util.logging.Logger;

/** A java wrapper for Giphy's http api based on https://github.com/Giphy/GiphyAPI. */
public final class Api {
  private static final Logger LOGGER = Logger.getLogger(Api.class.getName());
  private static final String BASE_URL = "https://api.giphy.com/";
  private static final String TRENDING_PATH = "v1/gifs/trending";
  private static final int LIMIT = 100;
  private static final int OFFSET = 0;
  static final int CONNECT_TIMEOUT_MS = 10_000;
  static final int READ_TIMEOUT_MS = 10_000;
  private static final Gson GSON = new Gson();
  private static final GifResult[] EMPTY_RESULTS = new GifResult[0];

  private static volatile Api api = null;

  private final Handler bgHandler;
  private final Handler mainHandler;
  private final String apiKey;
  private final HashSet<Monitor> monitors = new HashSet<>();

  @Nullable
  static String buildTrendingUrl(@NonNull String baseUrl, @Nullable String apiKey) {
    if (apiKey == null) {
      return null;
    }
    String trimmedKey = apiKey.trim();
    if (trimmedKey.isEmpty()) {
      return null;
    }
    return signUrl(baseUrl + TRENDING_PATH + "?limit=" + LIMIT + "&offset=" + OFFSET, trimmedKey);
  }

  private static String signUrl(String url, String apiKey) {
    try {
      return url + "&api_key=" + URLEncoder.encode(apiKey, StandardCharsets.UTF_8.name());
    } catch (UnsupportedEncodingException e) {
      throw new AssertionError("UTF-8 is guaranteed to be supported", e);
    }
  }

  /** An interface for listening for search results. */
  public interface Monitor {
    /**
     * Called when a search completes.
     *
     * @param result The results returned from Giphy's search api.
     */
    void onSearchComplete(@NonNull SearchResult result);
  }

  static Api get() {
    if (api == null) {
      synchronized (Api.class) {
        if (api == null) {
          api = new Api();
        }
      }
    }
    return api;
  }

  private Api() {
    this(createBackgroundHandler(), new Handler(Looper.getMainLooper()), "");
  }

  Api(Handler bgHandler, Handler mainHandler, @Nullable String apiKey) {
    this.bgHandler = bgHandler;
    this.mainHandler = mainHandler;
    this.apiKey = apiKey != null ? apiKey.trim() : "";
  }

  private static Handler createBackgroundHandler() {
    HandlerThread bgThread = new HandlerThread("api_thread");
    bgThread.start();
    return new Handler(bgThread.getLooper());
  }

  void addMonitor(Monitor monitor) {
    if (monitor != null) {
      monitors.add(monitor);
    }
  }

  void removeMonitor(Monitor monitor) {
    monitors.remove(monitor);
  }

  void getTrending() {
    getTrending(apiKey);
  }

  void getTrending(@Nullable String requestApiKey) {
    String trendingUrl = buildTrendingUrl(BASE_URL, requestApiKey);
    if (trendingUrl == null) {
      LOGGER.log(
          Level.WARNING,
          "Skipping Giphy trending request because GIPHY_API_KEY is not configured.");
      postSearchResult(emptySearchResult());
      return;
    }
    query(trendingUrl);
  }

  void query(@Nullable final String apiUrl) {
    bgHandler.post(
        new Runnable() {
          @Override
          public void run() {
            SearchResult result;
            try {
              result = fetchSearchResult(apiUrl);
            } catch (RuntimeException e) {
              LOGGER.log(Level.WARNING, "Unexpected error querying Giphy API", e);
              result = emptySearchResult();
            }
            postSearchResult(result);
          }
        });
  }

  private void postSearchResult(@NonNull final SearchResult result) {
    mainHandler.post(
        new Runnable() {
          @Override
          public void run() {
            for (Monitor monitor : monitors) {
              monitor.onSearchComplete(result);
            }
          }
        });
  }

  @NonNull
  static SearchResult fetchSearchResult(@Nullable String apiUrl) {
    return fetchSearchResult(apiUrl, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
  }

  @NonNull
  static SearchResult fetchSearchResult(
      @Nullable String apiUrl, int connectTimeoutMs, int readTimeoutMs) {
    if (apiUrl == null || apiUrl.isEmpty()) {
      return emptySearchResult();
    }
    HttpURLConnection urlConnection = null;
    try {
      URL url = new URL(apiUrl);
      URLConnection connection = url.openConnection();
      connection.setConnectTimeout(connectTimeoutMs);
      connection.setReadTimeout(readTimeoutMs);
      if (connection instanceof HttpURLConnection) {
        urlConnection = (HttpURLConnection) connection;
        int statusCode = urlConnection.getResponseCode();
        if (statusCode < HttpURLConnection.HTTP_OK
            || statusCode >= HttpURLConnection.HTTP_MULT_CHOICE) {
          return emptySearchResult();
        }
      }
      try (InputStream is = connection.getInputStream()) {
        return parseSearchResult(is);
      }
    } catch (IOException | RuntimeException e) {
      // Includes MalformedURLException, SocketTimeoutException, and Gson JsonParseException.
      LOGGER.log(Level.WARNING, "Failed to query Giphy API", e);
      return emptySearchResult();
    } finally {
      if (urlConnection != null) {
        urlConnection.disconnect();
      }
    }
  }

  @NonNull
  static SearchResult parseSearchResult(@Nullable InputStream inputStream) throws IOException {
    if (inputStream == null) {
      return emptySearchResult();
    }
    try (InputStreamReader reader = new InputStreamReader(inputStream, StandardCharsets.UTF_8)) {
      return parseSearchResult(reader);
    }
  }

  @NonNull
  static SearchResult parseSearchResult(@Nullable Reader reader) {
    if (reader == null) {
      return emptySearchResult();
    }
    try {
      return normalizeSearchResult(GSON.fromJson(reader, SearchResult.class));
    } catch (JsonParseException e) {
      LOGGER.log(Level.WARNING, "Failed to parse Giphy search JSON", e);
      return emptySearchResult();
    } catch (RuntimeException e) {
      LOGGER.log(Level.WARNING, "Unexpected error parsing Giphy search JSON", e);
      return emptySearchResult();
    }
  }

  @NonNull
  static SearchResult emptySearchResult() {
    SearchResult result = new SearchResult();
    result.data = EMPTY_RESULTS;
    return result;
  }

  @NonNull
  static SearchResult normalizeSearchResult(@Nullable SearchResult result) {
    if (result == null) {
      return emptySearchResult();
    }
    if (result.data == null) {
      result.data = EMPTY_RESULTS;
    }
    return result;
  }

  @Nullable
  static String toJson(@Nullable GifResult result) {
    if (result == null) {
      return null;
    }
    return GSON.toJson(result);
  }

  @Nullable
  static GifResult parseGifResult(@Nullable String json) {
    if (json == null || json.isEmpty()) {
      return null;
    }
    try {
      return GSON.fromJson(json, GifResult.class);
    } catch (JsonParseException e) {
      LOGGER.log(Level.WARNING, "Failed to parse Giphy result JSON", e);
      return null;
    }
  }

  @Nullable
  static String getOriginalOrFallbackUrl(@Nullable GifResult result) {
    if (result == null || result.images == null) {
      return null;
    }
    return firstNonEmptyUrl(
        result.images.original, result.images.fixed_width, result.images.fixed_height);
  }

  @Nullable
  static String getFixedHeightOrFallbackUrl(@Nullable GifResult result) {
    if (result == null || result.images == null) {
      return null;
    }
    return firstNonEmptyUrl(
        result.images.fixed_height, result.images.fixed_width, result.images.original);
  }

  @Nullable
  static String firstNonEmptyUrl(
      @Nullable GifImage first, @Nullable GifImage second, @Nullable GifImage third) {
    if (hasUrl(first)) {
      return first.url;
    }
    if (hasUrl(second)) {
      return second.url;
    }
    if (hasUrl(third)) {
      return third.url;
    }
    return null;
  }

  static boolean hasUrl(@Nullable GifImage image) {
    return image != null && image.url != null && !image.url.isEmpty();
  }

  /** A POJO mirroring the top level result JSON object returned from Giphy's api. */
  public static final class SearchResult {
    public GifResult[] data;

    @Override
    public String toString() {
      return "SearchResult{" + "data=" + Arrays.toString(data) + '}';
    }
  }

  /**
   * A POJO mirroring an individual GIF image returned from Giphy's api.
   *
   * <p>Implements equals and hashcode so that in memory caching will work when this object is used
   * as a model for loading Glide's images.
   */
  public static final class GifResult {
    public String id;
    GifUrlSet images;

    @Override
    public int hashCode() {
      int result = id != null ? id.hashCode() : 17;
      result = 31 * result + (images != null ? images.hashCode() : 17);
      return result;
    }

    @Override
    public boolean equals(Object obj) {
      if (obj instanceof GifResult) {
        GifResult other = (GifResult) obj;
        return Util.bothNullOrEqual(id, other.id) && Util.bothNullOrEqual(images, other.images);
      }
      return false;
    }

    @Override
    public String toString() {
      return "GifResult{" + "id='" + id + '\'' + ", images=" + images + '}';
    }
  }

  /**
   * A POJO mirroring a JSON object with a put of urls of different sizes and dimensions returned
   * for a single image from Giphy's api.
   */
  public static final class GifUrlSet {
    GifImage original;
    GifImage fixed_width;
    GifImage fixed_height;

    @Override
    public int hashCode() {
      int result = original != null ? original.hashCode() : 17;
      result = 31 * result + (fixed_width != null ? fixed_width.hashCode() : 17);
      result = 31 * result + (fixed_height != null ? fixed_height.hashCode() : 17);
      return result;
    }

    @Override
    public boolean equals(Object obj) {
      if (obj instanceof GifUrlSet) {
        GifUrlSet other = (GifUrlSet) obj;
        return Util.bothNullOrEqual(original, other.original)
            && Util.bothNullOrEqual(fixed_width, other.fixed_width)
            && Util.bothNullOrEqual(fixed_height, other.fixed_height);
      }
      return false;
    }

    @Override
    public String toString() {
      return "GifUrlSet{"
          + "original="
          + original
          + ", fixed_width="
          + fixed_width
          + ", fixed_height="
          + fixed_height
          + '}';
    }
  }

  /**
   * A POJO mirroring a JSON object for an image with one particular url, size and dimension
   * returned from Giphy's api.
   */
  public static final class GifImage {
    String url;
    int width;
    int height;

    @Override
    public int hashCode() {
      int result = url != null ? url.hashCode() : 17;
      result = 31 * result + width;
      result = 31 * result + height;
      return result;
    }

    @Override
    public boolean equals(Object obj) {
      if (obj instanceof GifImage) {
        GifImage other = (GifImage) obj;
        return other.width == width
            && other.height == height
            && Util.bothNullOrEqual(url, other.url);
      }
      return false;
    }

    public String toString() {
      return "GifImage{" + "url='" + url + '\'' + ", width=" + width + ", height=" + height + '}';
    }
  }
}
