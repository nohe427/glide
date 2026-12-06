package com.bumptech.glide.corebridge;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RestrictTo;
import androidx.annotation.RestrictTo.Scope;
import com.bumptech.glide.MemoryCategory;
import com.bumptech.glide.Priority;
import com.bumptech.glide.core.CoreMemoryCategory;
import com.bumptech.glide.core.CorePriority;
import com.bumptech.glide.core.MemoryPressure;
import com.bumptech.glide.core.load.CoreDataSource;
import com.bumptech.glide.core.load.CoreDecodeFormat;
import com.bumptech.glide.core.load.CoreEncodeStrategy;
import com.bumptech.glide.core.load.CoreImageType;
import com.bumptech.glide.core.load.CorePreferredColorSpace;
import com.bumptech.glide.core.load.resource.bitmap.CoreSampleSizeRounding;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.DecodeFormat;
import com.bumptech.glide.load.EncodeStrategy;
import com.bumptech.glide.load.ImageHeaderParser.ImageType;
import com.bumptech.glide.load.PreferredColorSpace;
import com.bumptech.glide.load.resource.bitmap.DownsampleStrategy.SampleSizeRounding;

/**
 * {@code O(1)}, zero-allocation ordinal lookup mappers between Glide's binary-compatible Java enums
 * and {@code :glide-core}'s multiplatform Kotlin enums, plus Android trim-level to {@link
 * MemoryPressure} conversion.
 */
@RestrictTo(Scope.LIBRARY_GROUP)
@SuppressWarnings("EnumOrdinal")
public final class CoreEnumMappers {
  // Matches android.content.ComponentCallbacks2 constants without importing Android runtime classes
  // so pure-JVM consumers (e.g., :benchmark-kmp) work identically.
  private static final int TRIM_MEMORY_BACKGROUND = 40;
  private static final int TRIM_MEMORY_UI_HIDDEN = 20;
  private static final int TRIM_MEMORY_RUNNING_CRITICAL = 15;

  private static final CoreImageType[] CORE_IMAGE_TYPES = CoreImageType.values();
  private static final ImageType[] JAVA_IMAGE_TYPES = ImageType.values();

  private static final CorePriority[] CORE_PRIORITIES = CorePriority.values();
  private static final Priority[] JAVA_PRIORITIES = Priority.values();

  private static final CoreMemoryCategory[] CORE_MEMORY_CATEGORIES = CoreMemoryCategory.values();
  private static final MemoryCategory[] JAVA_MEMORY_CATEGORIES = MemoryCategory.values();

  private static final CoreDataSource[] CORE_DATA_SOURCES = CoreDataSource.values();
  private static final DataSource[] JAVA_DATA_SOURCES = DataSource.values();

  private static final CoreDecodeFormat[] CORE_DECODE_FORMATS = CoreDecodeFormat.values();
  private static final DecodeFormat[] JAVA_DECODE_FORMATS = DecodeFormat.values();

  private static final CoreEncodeStrategy[] CORE_ENCODE_STRATEGIES = CoreEncodeStrategy.values();
  private static final EncodeStrategy[] JAVA_ENCODE_STRATEGIES = EncodeStrategy.values();

  private static final CorePreferredColorSpace[] CORE_PREFERRED_COLOR_SPACES =
      CorePreferredColorSpace.values();
  private static final PreferredColorSpace[] JAVA_PREFERRED_COLOR_SPACES =
      PreferredColorSpace.values();

  private static final CoreSampleSizeRounding[] CORE_SAMPLE_SIZE_ROUNDINGS =
      CoreSampleSizeRounding.values();
  private static final SampleSizeRounding[] JAVA_SAMPLE_SIZE_ROUNDINGS =
      SampleSizeRounding.values();

  private CoreEnumMappers() {
    // Utility class.
  }

  @NonNull
  public static CoreImageType toCore(@NonNull ImageType value) {
    return CORE_IMAGE_TYPES[value.ordinal()];
  }

  @NonNull
  public static ImageType fromCore(@NonNull CoreImageType value) {
    return JAVA_IMAGE_TYPES[value.ordinal()];
  }

  @NonNull
  public static CorePriority toCore(@NonNull Priority value) {
    return CORE_PRIORITIES[value.ordinal()];
  }

  @NonNull
  public static Priority fromCore(@NonNull CorePriority value) {
    return JAVA_PRIORITIES[value.ordinal()];
  }

  @NonNull
  public static CoreMemoryCategory toCore(@NonNull MemoryCategory value) {
    return CORE_MEMORY_CATEGORIES[value.ordinal()];
  }

  @NonNull
  public static MemoryCategory fromCore(@NonNull CoreMemoryCategory value) {
    return JAVA_MEMORY_CATEGORIES[value.ordinal()];
  }

  @NonNull
  public static CoreDataSource toCore(@NonNull DataSource value) {
    return CORE_DATA_SOURCES[value.ordinal()];
  }

  @NonNull
  public static DataSource fromCore(@NonNull CoreDataSource value) {
    return JAVA_DATA_SOURCES[value.ordinal()];
  }

  @NonNull
  public static CoreDecodeFormat toCore(@NonNull DecodeFormat value) {
    return CORE_DECODE_FORMATS[value.ordinal()];
  }

  @NonNull
  public static DecodeFormat fromCore(@NonNull CoreDecodeFormat value) {
    return JAVA_DECODE_FORMATS[value.ordinal()];
  }

  @NonNull
  public static CoreEncodeStrategy toCore(@NonNull EncodeStrategy value) {
    return CORE_ENCODE_STRATEGIES[value.ordinal()];
  }

  @NonNull
  public static EncodeStrategy fromCore(@NonNull CoreEncodeStrategy value) {
    return JAVA_ENCODE_STRATEGIES[value.ordinal()];
  }

  @NonNull
  public static CorePreferredColorSpace toCore(@NonNull PreferredColorSpace value) {
    return CORE_PREFERRED_COLOR_SPACES[value.ordinal()];
  }

  @NonNull
  public static PreferredColorSpace fromCore(@NonNull CorePreferredColorSpace value) {
    return JAVA_PREFERRED_COLOR_SPACES[value.ordinal()];
  }

  @NonNull
  public static CoreSampleSizeRounding toCore(@NonNull SampleSizeRounding value) {
    return CORE_SAMPLE_SIZE_ROUNDINGS[value.ordinal()];
  }

  @NonNull
  public static SampleSizeRounding fromCore(@NonNull CoreSampleSizeRounding value) {
    return JAVA_SAMPLE_SIZE_ROUNDINGS[value.ordinal()];
  }

  /**
   * Maps an Android {@code ComponentCallbacks2} trim level to a {@link MemoryPressure}, or {@code
   * null} when no trimming should occur.
   */
  @Nullable
  public static MemoryPressure trimLevelToMemoryPressure(int level) {
    if (level >= TRIM_MEMORY_BACKGROUND) {
      return MemoryPressure.BACKGROUND;
    } else if (level >= TRIM_MEMORY_UI_HIDDEN) {
      return MemoryPressure.UI_HIDDEN;
    } else if (level == TRIM_MEMORY_RUNNING_CRITICAL) {
      return MemoryPressure.RUNNING_CRITICAL;
    }
    return null;
  }
}
