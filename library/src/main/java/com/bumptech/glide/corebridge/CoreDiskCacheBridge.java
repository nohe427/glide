package com.bumptech.glide.corebridge;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RestrictTo;
import androidx.annotation.RestrictTo.Scope;
import com.bumptech.glide.core.load.engine.cache.CoreDiskCache;
import com.bumptech.glide.core.load.engine.cache.DiskCacheFileFastPath_jvmCommonKt;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import okio.Path;

/**
 * Zero-copy filesystem fast-path bridge between {@code :glide-core}'s {@link
 * CoreDiskCache.Snapshot} and Android/JVM {@link File} / {@link ByteBuffer} mmap APIs.
 */
@RestrictTo(Scope.LIBRARY_GROUP)
public final class CoreDiskCacheBridge {

  private CoreDiskCacheBridge() {
    // Utility class.
  }

  /**
   * Returns the backing local {@link File} for {@code snapshot} via {@code
   * Snapshot.filePath.toFile()}, or {@code null} when the snapshot is not backed by a local file.
   */
  @Nullable
  public static File snapshotToFile(@NonNull CoreDiskCache.Snapshot snapshot) {
    Path filePath = snapshot.getFilePath();
    return filePath != null ? filePath.toFile() : null;
  }

  /**
   * Memory-maps {@code snapshot} read-only via {@link DiskCacheFileFastPath_jvmCommonKt#mmap} with
   * zero heap byte copies, or returns {@code null} if {@code snapshot} has no local file path.
   */
  @Nullable
  public static ByteBuffer mmapSnapshot(@NonNull CoreDiskCache.Snapshot snapshot)
      throws IOException {
    return DiskCacheFileFastPath_jvmCommonKt.mmap(snapshot);
  }

  /**
   * Memory-maps {@code file} read-only via {@link DiskCacheFileFastPath_jvmCommonKt#mmapFile(File)}.
   */
  @NonNull
  public static ByteBuffer mmapFile(@NonNull File file) throws IOException {
    return DiskCacheFileFastPath_jvmCommonKt.mmapFile(file);
  }
}
