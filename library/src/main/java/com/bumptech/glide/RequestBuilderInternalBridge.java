package com.bumptech.glide;

import androidx.annotation.NonNull;
import androidx.annotation.RestrictTo;
import androidx.annotation.RestrictTo.Scope;
import com.bumptech.glide.request.RequestListener;
import com.bumptech.glide.request.target.Target;
import com.bumptech.glide.util.Executors;

/**
 * Internal bridge exposing package-private {@link RequestBuilder} internals to Glide's own
 * integration modules (such as {@code :integration:ktx}) without split packages.
 */
@RestrictTo(Scope.LIBRARY_GROUP)
public final class RequestBuilderInternalBridge {

  private RequestBuilderInternalBridge() {
    // Utility class.
  }

  /** Returns the {@link RequestManager} that owns {@code requestBuilder}. */
  @NonNull
  public static RequestManager getRequestManager(@NonNull RequestBuilder<?> requestBuilder) {
    return requestBuilder.getRequestManager();
  }

  /**
   * Starts {@code requestBuilder} into a combined {@link Target} and {@link RequestListener} using
   * {@link Executors#directExecutor()} for synchronous callback dispatch.
   */
  @NonNull
  public static <
          ResourceT,
          TargetAndRequestListenerT extends Target<ResourceT> & RequestListener<ResourceT>>
      TargetAndRequestListenerT intoDirect(
          @NonNull RequestBuilder<ResourceT> requestBuilder,
          @NonNull TargetAndRequestListenerT targetAndRequestListener) {
    return requestBuilder.into(
        targetAndRequestListener, targetAndRequestListener, Executors.directExecutor());
  }
}
