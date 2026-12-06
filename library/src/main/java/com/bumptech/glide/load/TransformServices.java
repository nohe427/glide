package com.bumptech.glide.load;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RestrictTo;
import androidx.annotation.RestrictTo.Scope;
import com.bumptech.glide.load.engine.bitmap_recycle.ArrayPool;
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool;
import com.bumptech.glide.util.GlideSuppliers.GlideSupplier;
import com.bumptech.glide.util.Synthetic;

/**
 * Internal service container passed to {@link ContextFreeTransformation} implementations so
 * transformations can obtain pools and optional platform services without requiring an Android
 * {@code Context} or calling {@code Glide.get(context)} on pure-JVM paths.
 */
@RestrictTo(Scope.LIBRARY_GROUP)
public final class TransformServices {
  private static final TransformServices EMPTY = new Builder().build();

  @Nullable private final BitmapPool bitmapPool;
  @Nullable private final GlideSupplier<BitmapPool> bitmapPoolSupplier;
  @Nullable private final ArrayPool arrayPool;
  @Nullable private final GlideSupplier<ArrayPool> arrayPoolSupplier;
  @Nullable private final Object platformContext;
  @Nullable private final GlideSupplier<Object> platformContextSupplier;

  @Synthetic
  TransformServices(Builder builder) {
    this.bitmapPool = builder.bitmapPool;
    this.bitmapPoolSupplier = builder.bitmapPoolSupplier;
    this.arrayPool = builder.arrayPool;
    this.arrayPoolSupplier = builder.arrayPoolSupplier;
    this.platformContext = builder.platformContext;
    this.platformContextSupplier = builder.platformContextSupplier;
  }

  /** Returns an empty {@link TransformServices} with no pools or platform context. */
  @NonNull
  public static TransformServices empty() {
    return EMPTY;
  }

  /** Returns a new {@link Builder} for constructing {@link TransformServices} instances. */
  @NonNull
  public static Builder builder() {
    return new Builder();
  }

  /**
   * Returns the {@link BitmapPool} associated with this transformation invocation, or {@code null}
   * if none is available.
   */
  @Nullable
  public BitmapPool getBitmapPool() {
    if (bitmapPool != null) {
      return bitmapPool;
    }
    return bitmapPoolSupplier != null ? bitmapPoolSupplier.get() : null;
  }

  /**
   * Returns the {@link BitmapPool} associated with this transformation invocation, throwing an
   * {@link IllegalStateException} if none is available.
   */
  @NonNull
  public BitmapPool requireBitmapPool() {
    BitmapPool pool = getBitmapPool();
    if (pool == null) {
      throw new IllegalStateException("BitmapPool is not available in TransformServices.");
    }
    return pool;
  }

  /**
   * Returns the {@link ArrayPool} associated with this transformation invocation, or {@code null}
   * if none is available.
   */
  @Nullable
  public ArrayPool getArrayPool() {
    if (arrayPool != null) {
      return arrayPool;
    }
    return arrayPoolSupplier != null ? arrayPoolSupplier.get() : null;
  }

  /**
   * Returns the {@link ArrayPool} associated with this transformation invocation, throwing an
   * {@link IllegalStateException} if none is available.
   */
  @NonNull
  public ArrayPool requireArrayPool() {
    ArrayPool pool = getArrayPool();
    if (pool == null) {
      throw new IllegalStateException("ArrayPool is not available in TransformServices.");
    }
    return pool;
  }

  /**
   * Returns an optional opaque platform context handle (such as an Android {@code Context} for
   * legacy {@link Transformation} fallbacks), or {@code null} on pure-JVM paths.
   */
  @Nullable
  public Object getPlatformContext() {
    if (platformContext != null) {
      return platformContext;
    }
    return platformContextSupplier != null ? platformContextSupplier.get() : null;
  }

  /**
   * Returns the platform context handle, throwing an {@link IllegalStateException} if none is
   * available.
   */
  @NonNull
  public Object requirePlatformContext() {
    Object context = getPlatformContext();
    if (context == null) {
      throw new IllegalStateException("Platform context is not available in TransformServices.");
    }
    return context;
  }

  /** Builder for {@link TransformServices}. */
  @RestrictTo(Scope.LIBRARY_GROUP)
  public static final class Builder {
    @Synthetic @Nullable BitmapPool bitmapPool;
    @Synthetic @Nullable GlideSupplier<BitmapPool> bitmapPoolSupplier;
    @Synthetic @Nullable ArrayPool arrayPool;
    @Synthetic @Nullable GlideSupplier<ArrayPool> arrayPoolSupplier;
    @Synthetic @Nullable Object platformContext;
    @Synthetic @Nullable GlideSupplier<Object> platformContextSupplier;

    @Synthetic
    Builder() {}

    @NonNull
    public Builder setBitmapPool(@Nullable BitmapPool bitmapPool) {
      this.bitmapPool = bitmapPool;
      this.bitmapPoolSupplier = null;
      return this;
    }

    @NonNull
    public Builder setBitmapPoolSupplier(@Nullable GlideSupplier<BitmapPool> bitmapPoolSupplier) {
      this.bitmapPool = null;
      this.bitmapPoolSupplier = bitmapPoolSupplier;
      return this;
    }

    @NonNull
    public Builder setArrayPool(@Nullable ArrayPool arrayPool) {
      this.arrayPool = arrayPool;
      this.arrayPoolSupplier = null;
      return this;
    }

    @NonNull
    public Builder setArrayPoolSupplier(@Nullable GlideSupplier<ArrayPool> arrayPoolSupplier) {
      this.arrayPool = null;
      this.arrayPoolSupplier = arrayPoolSupplier;
      return this;
    }

    @NonNull
    public Builder setPlatformContext(@Nullable Object platformContext) {
      this.platformContext = platformContext;
      this.platformContextSupplier = null;
      return this;
    }

    @NonNull
    public Builder setPlatformContextSupplier(
        @Nullable GlideSupplier<Object> platformContextSupplier) {
      this.platformContext = null;
      this.platformContextSupplier = platformContextSupplier;
      return this;
    }

    @NonNull
    public TransformServices build() {
      return new TransformServices(this);
    }
  }
}
