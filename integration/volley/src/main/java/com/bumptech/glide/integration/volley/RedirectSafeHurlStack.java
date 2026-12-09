package com.bumptech.glide.integration.volley;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import com.android.volley.AuthFailureError;
import com.android.volley.Header;
import com.android.volley.Request;
import com.android.volley.toolbox.HttpResponse;
import com.android.volley.toolbox.HurlStack;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.ProtocolException;
import java.net.URISyntaxException;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocketFactory;

/**
 * A {@link HurlStack} subclass that disables automatic {@link HttpURLConnection} redirects and
 * follows HTTP redirects manually while stripping sensitive headers ({@code Authorization}, {@code
 * Proxy-Authorization}, {@code Cookie}, {@code Cookie2}) across cross-origin hops.
 *
 * <p>Same-origin redirects retain request headers, whereas once a cross-origin redirect strips
 * sensitive headers they are never restored even if a subsequent redirect returns to the original
 * origin. Only {@code http} and {@code https} URLs are followed.
 *
 * @deprecated The Volley integration is deprecated. Use {@code :glide-ktor} ({@code
 *     com.github.bumptech.glide:glide-ktor}) for Kotlin Multiplatform, or {@code
 *     :integration:okhttp3} ({@code com.github.bumptech.glide:okhttp3-integration}) on Android.
 */
@Deprecated
@SuppressWarnings("deprecation")
public class RedirectSafeHurlStack extends HurlStack {
  @VisibleForTesting static final int DEFAULT_MAX_REDIRECTS = 20;

  private static final int DEFAULT_HTTP_PORT = 80;
  private static final int DEFAULT_HTTPS_PORT = 443;
  private static final int MIN_PORT = 1;
  private static final int MAX_PORT = 65535;
  private static final int INVALID_PORT = -2;

  private static final String HEADER_LOCATION = "Location";
  private static final String HEADER_CONTENT_TYPE = "Content-Type";
  private static final String HEADER_CONTENT_LENGTH = "Content-Length";
  private static final String HEADER_TRANSFER_ENCODING = "Transfer-Encoding";

  @Nullable private final UrlRewriter urlRewriter;
  @Nullable private final SSLSocketFactory sslSocketFactory;
  private final int maxRedirects;

  /** Creates a {@link RedirectSafeHurlStack} with default settings. */
  public RedirectSafeHurlStack() {
    this(/* urlRewriter= */ null, /* sslSocketFactory= */ null);
  }

  /**
   * Creates a {@link RedirectSafeHurlStack} with the given {@link UrlRewriter}.
   *
   * @param urlRewriter Rewriter applied to the initial URL and every redirect target, or {@code
   *     null}.
   */
  public RedirectSafeHurlStack(@Nullable UrlRewriter urlRewriter) {
    this(urlRewriter, /* sslSocketFactory= */ null);
  }

  /**
   * Creates a {@link RedirectSafeHurlStack} with the given {@link UrlRewriter} and {@link
   * SSLSocketFactory}.
   *
   * @param urlRewriter Rewriter applied to the initial URL and every redirect target, or {@code
   *     null}.
   * @param sslSocketFactory SSL socket factory for HTTPS connections, or {@code null}.
   */
  public RedirectSafeHurlStack(
      @Nullable UrlRewriter urlRewriter, @Nullable SSLSocketFactory sslSocketFactory) {
    this(urlRewriter, sslSocketFactory, DEFAULT_MAX_REDIRECTS);
  }

  @VisibleForTesting
  RedirectSafeHurlStack(
      @Nullable UrlRewriter urlRewriter,
      @Nullable SSLSocketFactory sslSocketFactory,
      int maxRedirects) {
    super(urlRewriter, sslSocketFactory);
    if (maxRedirects <= 0) {
      throw new IllegalArgumentException("maxRedirects must be positive: " + maxRedirects);
    }
    this.urlRewriter = urlRewriter;
    this.sslSocketFactory = sslSocketFactory;
    this.maxRedirects = maxRedirects;
  }

  @Override
  protected HttpURLConnection createConnection(URL url) throws IOException {
    HttpURLConnection connection = super.createConnection(url);
    connection.setInstanceFollowRedirects(false);
    return connection;
  }

  @Override
  public HttpResponse executeRequest(
      Request<?> request, Map<String, String> additionalHeaders)
      throws IOException, AuthFailureError {
    String rawInitialUrl = request.getUrl();
    String effectiveInitialUrl = rewriteUrlOrThrow(rawInitialUrl);
    URL currentUrl = new URL(effectiveInitialUrl);
    validateHttpProtocol(currentUrl);
    URL currentLogicalUrl = tryParseUrl(rawInitialUrl);

    Map<String, String> headers = mergeHeaders(additionalHeaders, request.getHeaders());
    int currentMethod = request.getMethod();
    int redirectCount = 0;
    boolean sensitiveHeadersStripped = false;

    while (true) {
      if (request.isCanceled()) {
        throw new IOException("Request canceled");
      }

      HttpURLConnection connection = openConnection(currentUrl, request);
      boolean keepConnectionOpen = false;
      try {
        for (Map.Entry<String, String> entry : headers.entrySet()) {
          connection.setRequestProperty(entry.getKey(), entry.getValue());
        }
        setConnectionParametersForRequest(connection, request, currentMethod);

        int responseCode = connection.getResponseCode();
        if (responseCode == -1) {
          throw new IOException("Could not retrieve response code from HttpUrlConnection.");
        }

        if (isRedirectStatusCode(responseCode)) {
          String location = connection.getHeaderField(HEADER_LOCATION);
          String trimmedLocation = location != null ? location.trim() : null;
          if (trimmedLocation != null && !trimmedLocation.isEmpty()) {
            if (request.isCanceled()) {
              throw new IOException("Request canceled");
            }
            URL nextLogicalUrl = resolveRedirectUrl(currentUrl, trimmedLocation);
            validateHttpProtocol(nextLogicalUrl);
            if (isRedirectLoop(currentUrl, currentLogicalUrl, nextLogicalUrl)) {
              throw new ProtocolException("Redirect loop detected");
            }
            redirectCount++;
            if (redirectCount >= maxRedirects) {
              throw new ProtocolException("Too many redirects (" + redirectCount + ")");
            }

            String rewrittenNext = rewriteUrlOrThrow(nextLogicalUrl.toString());
            URL nextEffectiveUrl = parseRedirectUrl(rewrittenNext);
            validateHttpProtocol(nextEffectiveUrl);

            if (!sensitiveHeadersStripped
                && !isSameRedirectOrigin(
                    currentUrl, currentLogicalUrl, nextEffectiveUrl, nextLogicalUrl)) {
              stripSensitiveHeaders(headers);
              sensitiveHeadersStripped = true;
            }
            if (shouldSwitchMethodToGet(responseCode, currentMethod)) {
              currentMethod = Request.Method.GET;
              stripRequestBodyHeaders(headers);
            }

            closeResponseStreamsQuietly(connection);
            currentUrl = nextEffectiveUrl;
            currentLogicalUrl = nextLogicalUrl;
            continue;
          }
        }

        if (!hasResponseBody(currentMethod, responseCode)) {
          return new HttpResponse(responseCode, convertHeaders(connection.getHeaderFields()));
        }

        keepConnectionOpen = true;
        return new HttpResponse(
            responseCode,
            convertHeaders(connection.getHeaderFields()),
            connection.getContentLength(),
            createInputStream(request, connection));
      } finally {
        if (!keepConnectionOpen) {
          connection.disconnect();
        }
      }
    }
  }

  private String rewriteUrlOrThrow(String url) throws IOException {
    if (urlRewriter == null) {
      return url;
    }
    String rewritten = urlRewriter.rewriteUrl(url);
    if (rewritten == null) {
      throw new IOException("URL blocked by rewriter: " + url);
    }
    return rewritten;
  }

  private HttpURLConnection openConnection(URL url, Request<?> request) throws IOException {
    HttpURLConnection connection = createConnection(url);
    connection.setInstanceFollowRedirects(false);
    int timeoutMs = request.getTimeoutMs();
    connection.setConnectTimeout(timeoutMs);
    connection.setReadTimeout(timeoutMs);
    connection.setUseCaches(false);
    connection.setDoInput(true);
    if ("https".equalsIgnoreCase(url.getProtocol()) && sslSocketFactory != null) {
      ((HttpsURLConnection) connection).setSSLSocketFactory(sslSocketFactory);
    }
    return connection;
  }

  private void setConnectionParametersForRequest(
      HttpURLConnection connection, Request<?> request, int method)
      throws IOException, AuthFailureError {
    switch (method) {
      case Request.Method.DEPRECATED_GET_OR_POST:
        byte[] postBody = request.getPostBody();
        if (postBody != null) {
          connection.setRequestMethod("POST");
          addBody(connection, request, postBody);
        }
        break;
      case Request.Method.GET:
        connection.setRequestMethod("GET");
        break;
      case Request.Method.DELETE:
        connection.setRequestMethod("DELETE");
        break;
      case Request.Method.POST:
        connection.setRequestMethod("POST");
        addBodyIfExists(connection, request);
        break;
      case Request.Method.PUT:
        connection.setRequestMethod("PUT");
        addBodyIfExists(connection, request);
        break;
      case Request.Method.HEAD:
        connection.setRequestMethod("HEAD");
        break;
      case Request.Method.OPTIONS:
        connection.setRequestMethod("OPTIONS");
        break;
      case Request.Method.TRACE:
        connection.setRequestMethod("TRACE");
        break;
      case Request.Method.PATCH:
        connection.setRequestMethod("PATCH");
        addBodyIfExists(connection, request);
        break;
      default:
        throw new IllegalStateException("Unknown method type.");
    }
  }

  private void addBodyIfExists(HttpURLConnection connection, Request<?> request)
      throws IOException, AuthFailureError {
    byte[] body = request.getBody();
    if (body != null) {
      addBody(connection, request, body);
    }
  }

  private void addBody(HttpURLConnection connection, Request<?> request, byte[] body)
      throws IOException {
    connection.setDoOutput(true);
    if (!containsHeaderCaseInsensitive(connection.getRequestProperties(), HEADER_CONTENT_TYPE)) {
      connection.setRequestProperty(HEADER_CONTENT_TYPE, request.getBodyContentType());
    }
    try (DataOutputStream out =
        new DataOutputStream(createOutputStream(request, connection, body.length))) {
      out.write(body);
    }
  }

  private static boolean containsHeaderCaseInsensitive(
      @Nullable Map<String, List<String>> requestProperties, String targetName) {
    if (requestProperties == null || requestProperties.isEmpty()) {
      return false;
    }
    for (String key : requestProperties.keySet()) {
      if (targetName.equalsIgnoreCase(key)) {
        return true;
      }
    }
    return false;
  }

  private static Map<String, String> mergeHeaders(
      @Nullable Map<String, String> additionalHeaders,
      @Nullable Map<String, String> requestHeaders) {
    int additionalSize = additionalHeaders != null ? additionalHeaders.size() : 0;
    int requestSize = requestHeaders != null ? requestHeaders.size() : 0;
    if (additionalSize == 0 && requestSize == 0) {
      return Collections.emptyMap();
    }
    Map<String, String> merged = new HashMap<>(additionalSize + requestSize);
    if (additionalSize > 0) {
      merged.putAll(additionalHeaders);
    }
    if (requestSize > 0) {
      merged.putAll(requestHeaders);
    }
    return merged;
  }

  private static void stripSensitiveHeaders(Map<String, String> headers) {
    if (headers.isEmpty()) {
      return;
    }
    Iterator<String> iterator = headers.keySet().iterator();
    while (iterator.hasNext()) {
      if (isSensitiveHeader(iterator.next())) {
        iterator.remove();
      }
    }
  }

  private static void stripRequestBodyHeaders(Map<String, String> headers) {
    if (headers.isEmpty()) {
      return;
    }
    Iterator<String> iterator = headers.keySet().iterator();
    while (iterator.hasNext()) {
      String key = iterator.next();
      if (HEADER_CONTENT_TYPE.equalsIgnoreCase(key)
          || HEADER_CONTENT_LENGTH.equalsIgnoreCase(key)
          || HEADER_TRANSFER_ENCODING.equalsIgnoreCase(key)) {
        iterator.remove();
      }
    }
  }

  static boolean isSensitiveHeader(@Nullable String headerName) {
    if (headerName == null) {
      return false;
    }
    switch (headerName.length()) {
      case 6:
        return "Cookie".equalsIgnoreCase(headerName);
      case 7:
        return "Cookie2".equalsIgnoreCase(headerName);
      case 13:
        return "Authorization".equalsIgnoreCase(headerName);
      case 19:
        return "Proxy-Authorization".equalsIgnoreCase(headerName);
      default:
        return false;
    }
  }

  private static boolean isRedirectStatusCode(int statusCode) {
    switch (statusCode) {
      case 300:
      case 301:
      case 302:
      case 303:
      case 307:
      case 308:
        return true;
      default:
        return false;
    }
  }

  private static boolean shouldSwitchMethodToGet(int statusCode, int currentMethod) {
    if (currentMethod == Request.Method.HEAD || currentMethod == Request.Method.GET) {
      return false;
    }
    if (statusCode == HttpURLConnection.HTTP_SEE_OTHER) {
      return true;
    }
    if (statusCode == HttpURLConnection.HTTP_MOVED_PERM
        || statusCode == HttpURLConnection.HTTP_MOVED_TEMP
        || statusCode == HttpURLConnection.HTTP_MULT_CHOICE) {
      return currentMethod == Request.Method.POST
          || currentMethod == Request.Method.DEPRECATED_GET_OR_POST;
    }
    return false;
  }

  private static boolean hasResponseBody(int requestMethod, int responseCode) {
    return requestMethod != Request.Method.HEAD
        && !(responseCode >= 100 && responseCode < HttpURLConnection.HTTP_OK)
        && responseCode != HttpURLConnection.HTTP_NO_CONTENT
        && responseCode != HttpURLConnection.HTTP_NOT_MODIFIED;
  }

  private static List<Header> convertHeaders(
      @Nullable Map<String, List<String>> responseHeaders) {
    if (responseHeaders == null || responseHeaders.isEmpty()) {
      return Collections.emptyList();
    }
    List<Header> headerList = new ArrayList<>(responseHeaders.size());
    for (Map.Entry<String, List<String>> entry : responseHeaders.entrySet()) {
      String key = entry.getKey();
      List<String> values = entry.getValue();
      if (key != null && values != null) {
        for (String value : values) {
          headerList.add(new Header(key, value));
        }
      }
    }
    return headerList;
  }

  private static void closeResponseStreamsQuietly(HttpURLConnection connection) {
    try {
      InputStream inputStream = connection.getInputStream();
      if (inputStream != null) {
        inputStream.close();
      }
    } catch (IOException ignored) {
      try {
        InputStream errorStream = connection.getErrorStream();
        if (errorStream != null) {
          errorStream.close();
        }
      } catch (IOException ignoredError) {
        // Ignored.
      }
    }
  }

  @Nullable
  private static URL tryParseUrl(String url) {
    try {
      return new URL(url);
    } catch (MalformedURLException e) {
      return null;
    }
  }

  private static URL resolveRedirectUrl(URL currentUrl, String location) throws ProtocolException {
    try {
      return new URL(currentUrl, location);
    } catch (MalformedURLException e) {
      ProtocolException protocolException =
          new ProtocolException("Invalid redirect location: " + location);
      protocolException.initCause(e);
      throw protocolException;
    }
  }

  private static URL parseRedirectUrl(String url) throws ProtocolException {
    try {
      return new URL(url);
    } catch (MalformedURLException e) {
      ProtocolException protocolException = new ProtocolException("Invalid redirect URL: " + url);
      protocolException.initCause(e);
      throw protocolException;
    }
  }

  private static void validateHttpProtocol(URL url) throws ProtocolException {
    String protocol = url.getProtocol();
    if (!"http".equalsIgnoreCase(protocol) && !"https".equalsIgnoreCase(protocol)) {
      throw new ProtocolException("Unsupported URL protocol: " + protocol);
    }
  }

  private static boolean isRedirectLoop(
      URL currentEffectiveUrl, @Nullable URL currentLogicalUrl, URL nextLogicalUrl) {
    if (isSameUri(currentEffectiveUrl, nextLogicalUrl)) {
      return true;
    }
    return currentLogicalUrl != null && isSameUri(currentLogicalUrl, nextLogicalUrl);
  }

  private static boolean isSameUri(URL a, URL b) {
    try {
      return a.toURI().equals(b.toURI());
    } catch (URISyntaxException e) {
      return false;
    }
  }

  private boolean isSameRedirectOrigin(
      URL currentEffectiveUrl,
      @Nullable URL currentLogicalUrl,
      URL nextEffectiveUrl,
      URL nextLogicalUrl) {
    if (!isSameOrigin(currentEffectiveUrl, nextEffectiveUrl)) {
      return false;
    }
    if (urlRewriter == null) {
      return true;
    }
    if (!nextEffectiveUrl.toString().equals(nextLogicalUrl.toString())
        && !isSameOrigin(currentEffectiveUrl, nextLogicalUrl)
        && (currentLogicalUrl == null || !isSameOrigin(currentLogicalUrl, nextLogicalUrl))) {
      return false;
    }
    return true;
  }

  static boolean isSameOrigin(@Nullable URL a, @Nullable URL b) {
    if (a == null || b == null) {
      return false;
    }
    String protocolA = a.getProtocol();
    String protocolB = b.getProtocol();
    String hostA = a.getHost();
    String hostB = b.getHost();
    if (protocolA == null
        || protocolB == null
        || hostA == null
        || hostB == null
        || hostA.isEmpty()
        || hostB.isEmpty()) {
      return false;
    }
    int portA = a.getPort() == -1 ? a.getDefaultPort() : a.getPort();
    int portB = b.getPort() == -1 ? b.getDefaultPort() : b.getPort();
    if (portA < MIN_PORT
        || portB < MIN_PORT
        || !protocolA.equalsIgnoreCase(protocolB)
        || !hostA.equalsIgnoreCase(hostB)
        || portA != portB) {
      return false;
    }

    ParsedOrigin originA = parseOrigin(a.toExternalForm());
    ParsedOrigin originB = parseOrigin(b.toExternalForm());
    if (originA == null || originB == null) {
      return false;
    }
    return originA.scheme.equals(originB.scheme)
        && originA.host.equals(originB.host)
        && originA.port == originB.port
        && originA.scheme.equalsIgnoreCase(protocolA)
        && originA.host.equalsIgnoreCase(hostA)
        && originA.port == portA;
  }

  @Nullable
  @VisibleForTesting
  static ParsedOrigin parseOrigin(@NonNull String url) {
    if (url.isEmpty()) {
      return null;
    }
    int schemeEnd = url.indexOf("://");
    if (schemeEnd <= 0) {
      return null;
    }
    String scheme = url.substring(0, schemeEnd).toLowerCase(Locale.US);
    int defaultPort = defaultPortForScheme(scheme);
    if (defaultPort < 0) {
      return null;
    }

    int authorityStart = schemeEnd + 3;
    int len = url.length();
    int authEnd = len;
    int hostStart = authorityStart;
    int colonIndex = -1;
    int openBracketIndex = -1;
    int closeBracketIndex = -1;
    boolean sawAt = false;

    for (int i = authorityStart; i < len; i++) {
      char c = url.charAt(i);
      if (c == '/' || c == '?' || c == '#') {
        authEnd = i;
        break;
      }
      if (isInvalidAuthorityChar(c)) {
        return null;
      }
      if (c == '@') {
        if (sawAt) {
          return null;
        }
        sawAt = true;
        hostStart = i + 1;
        colonIndex = -1;
        openBracketIndex = -1;
        closeBracketIndex = -1;
      } else if (c == ':') {
        if (colonIndex < 0 && (openBracketIndex < 0 || closeBracketIndex >= 0)) {
          colonIndex = i;
        } else if (openBracketIndex < 0) {
          return null;
        }
      } else if (c == '[') {
        if (i != hostStart || openBracketIndex >= 0) {
          return null;
        }
        openBracketIndex = i;
      } else if (c == ']') {
        if (openBracketIndex < 0 || closeBracketIndex >= 0) {
          return null;
        }
        closeBracketIndex = i;
      }
    }

    if (authEnd <= hostStart) {
      return null;
    }

    int hostEnd;
    int port;
    if (url.charAt(hostStart) == '[') {
      if (closeBracketIndex <= hostStart + 1) {
        return null;
      }
      hostEnd = closeBracketIndex + 1;
      if (hostEnd == authEnd) {
        port = defaultPort;
      } else if (url.charAt(hostEnd) == ':') {
        port = parsePort(url, hostEnd + 1, authEnd, defaultPort);
      } else {
        return null;
      }
    } else {
      if (openBracketIndex >= 0 || closeBracketIndex >= 0) {
        return null;
      }
      if (colonIndex < 0) {
        hostEnd = authEnd;
        port = defaultPort;
      } else {
        hostEnd = colonIndex;
        port = parsePort(url, colonIndex + 1, authEnd, defaultPort);
      }
      if (hostEnd <= hostStart) {
        return null;
      }
    }

    if (port == INVALID_PORT) {
      return null;
    }
    String host = url.substring(hostStart, hostEnd).toLowerCase(Locale.US);
    return new ParsedOrigin(scheme, host, port);
  }

  private static int defaultPortForScheme(String scheme) {
    if ("http".equals(scheme)) {
      return DEFAULT_HTTP_PORT;
    }
    if ("https".equals(scheme)) {
      return DEFAULT_HTTPS_PORT;
    }
    return -1;
  }

  private static boolean isInvalidAuthorityChar(char c) {
    if (c < '\u007f') {
      return c == '\\' || c <= ' ';
    }
    return c <= '\u009f' || Character.isWhitespace(c);
  }

  private static int parsePort(String url, int start, int end, int defaultPort) {
    if (start == end) {
      return defaultPort;
    }
    int port = 0;
    for (int i = start; i < end; i++) {
      char c = url.charAt(i);
      if (c < '0' || c > '9') {
        return INVALID_PORT;
      }
      port = port * 10 + (c - '0');
      if (port > MAX_PORT) {
        return INVALID_PORT;
      }
    }
    return port >= MIN_PORT ? port : INVALID_PORT;
  }

  @VisibleForTesting
  static final class ParsedOrigin {
    final String scheme;
    final String host;
    final int port;

    ParsedOrigin(String scheme, String host, int port) {
      this.scheme = scheme;
      this.host = host;
      this.port = port;
    }
  }
}
