package com.bumptech.glide.corebridge;

import androidx.annotation.NonNull;
import androidx.annotation.RestrictTo;
import androidx.annotation.RestrictTo.Scope;
import com.bumptech.glide.core.load.engine.CoreResource;
import com.bumptech.glide.load.engine.Resource;
import com.bumptech.glide.util.Synthetic;
import kotlin.jvm.JvmClassMappingKt;
import kotlin.reflect.KClass;

/**
 * Bidirectional adapter between Glide's binary-compatible Java {@link Resource} and {@code
 * :glide-core}'s {@link CoreResource}.
 *
 * <p>{@link Resource#getResourceClass()} returns {@link Class} whereas {@link
 * CoreResource#getResourceClass()} returns {@link KClass}, so the two interfaces cannot share an
 * inheritance relationship in Java bytecode. This internal bridge unwraps round-trips cleanly
 * without double-wrapping and keeps {@code kotlin.reflect.KClass} out of {@code :library}'s public
 * Java 8 API.
 */
@RestrictTo(Scope.LIBRARY_GROUP)
public final class CoreResourceBridge {

  private CoreResourceBridge() {
    // Utility class.
  }

  /** Adapts a {@link Resource} to a {@link CoreResource}, unwrapping if already adapted. */
  @NonNull
  public static <Z> CoreResource<Z> toCore(@NonNull Resource<Z> resource) {
    if (resource instanceof CoreToJavaResourceAdapter) {
      return ((CoreToJavaResourceAdapter<Z>) resource).delegate;
    }
    return new JavaToCoreResourceAdapter<>(resource);
  }

  /** Adapts a {@link CoreResource} to a {@link Resource}, unwrapping if already adapted. */
  @NonNull
  public static <Z> Resource<Z> fromCore(@NonNull CoreResource<Z> resource) {
    if (resource instanceof JavaToCoreResourceAdapter) {
      return ((JavaToCoreResourceAdapter<Z>) resource).delegate;
    }
    return new CoreToJavaResourceAdapter<>(resource);
  }

  private static final class JavaToCoreResourceAdapter<Z> implements CoreResource<Z> {
    @Synthetic final Resource<Z> delegate;

    @Synthetic
    JavaToCoreResourceAdapter(Resource<Z> delegate) {
      this.delegate = delegate;
    }

    @NonNull
    @Override
    public KClass<Z> getResourceClass() {
      return JvmClassMappingKt.getKotlinClass(delegate.getResourceClass());
    }

    @NonNull
    @Override
    public Z get() {
      return delegate.get();
    }

    @Override
    public int getSize() {
      return delegate.getSize();
    }

    @Override
    public void recycle() {
      delegate.recycle();
    }
  }

  private static final class CoreToJavaResourceAdapter<Z> implements Resource<Z> {
    @Synthetic final CoreResource<Z> delegate;

    @Synthetic
    CoreToJavaResourceAdapter(CoreResource<Z> delegate) {
      this.delegate = delegate;
    }

    @NonNull
    @Override
    public Class<Z> getResourceClass() {
      return JvmClassMappingKt.getJavaClass(delegate.getResourceClass());
    }

    @NonNull
    @Override
    public Z get() {
      return delegate.get();
    }

    @Override
    public int getSize() {
      return delegate.getSize();
    }

    @Override
    public void recycle() {
      delegate.recycle();
    }
  }
}
