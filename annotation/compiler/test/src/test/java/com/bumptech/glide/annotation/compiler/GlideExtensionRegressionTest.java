package com.bumptech.glide.annotation.compiler;

import static com.bumptech.glide.annotation.compiler.test.Util.emptyAppModule;
import static com.bumptech.glide.annotation.compiler.test.Util.readGeneratedSource;
import static com.bumptech.glide.annotation.compiler.test.Util.subpackage;
import static com.google.testing.compile.CompilationSubject.assertThat;
import static com.google.testing.compile.Compiler.javac;
import static org.junit.Assert.assertThrows;

import com.google.common.truth.Truth;
import com.google.testing.compile.Compilation;
import com.google.testing.compile.JavaFileObjects;
import java.io.IOException;
import org.junit.Test;
import org.junit.function.ThrowingRunnable;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/**
 * Regression tests for generic/varargs {@link com.bumptech.glide.annotation.GlideOption} extensions,
 * override validation, and {@code @SuppressWarnings} merging (#177, #202).
 */
@RunWith(JUnit4.class)
public final class GlideExtensionRegressionTest {
  @Test
  public void compilation_withBoundedGenericGlideOption_preservesBoundsAndAddsNonNull()
      throws IOException {
    Compilation compilation =
        javac()
            .withProcessors(new GlideAnnotationProcessor())
            .compile(
                emptyAppModule(),
                JavaFileObjects.forSourceLines(
                    "com.bumptech.glide.test.GenericExtension",
                    "package com.bumptech.glide.test;",
                    "import androidx.annotation.NonNull;",
                    "import com.bumptech.glide.annotation.GlideExtension;",
                    "import com.bumptech.glide.annotation.GlideOption;",
                    "import com.bumptech.glide.load.Option;",
                    "import com.bumptech.glide.request.BaseRequestOptions;",
                    "@GlideExtension",
                    "public final class GenericExtension {",
                    "  private GenericExtension() {}",
                    "  @NonNull",
                    "  @GlideOption",
                    "  public static <T extends Number> BaseRequestOptions<?> boundedOpt(",
                    "      BaseRequestOptions<?> options, Option<T> key, T value) {",
                    "    return options.set(key, value);",
                    "  }",
                    "}"),
                JavaFileObjects.forSourceLines(
                    "com.bumptech.glide.test.GenericConsumer",
                    "package com.bumptech.glide.test;",
                    "import com.bumptech.glide.load.Option;",
                    "public final class GenericConsumer {",
                    "  public GlideOptions create(Option<Integer> key, Integer value) {",
                    "    return GlideOptions.boundedOptOf(key, value);",
                    "  }",
                    "}"));

    assertThat(compilation).succeededWithoutWarnings();
    String glideOptions = readGeneratedSource(compilation, subpackage("GlideOptions"));
    String glideRequest = readGeneratedSource(compilation, subpackage("GlideRequest"));

    Truth.assertThat(glideOptions)
        .contains("public <T extends Number> GlideOptions boundedOpt(");
    Truth.assertThat(glideOptions)
        .contains("public static <T extends Number> GlideOptions boundedOptOf(");
    Truth.assertThat(glideOptions)
        .contains(
            "@CheckResult\n"
                + "  @NonNull\n"
                + "  public static <T extends Number> GlideOptions boundedOptOf(");
    Truth.assertThat(glideRequest)
        .contains("public <T extends Number> GlideRequest<TranscodeType> boundedOpt(");
  }

  @Test
  public void compilation_withParameterizedVarargsGlideOption_handlesSafeVarargsAndSuppressions()
      throws IOException {
    Compilation compilation =
        javac()
            .withProcessors(new GlideAnnotationProcessor())
            .compile(
                emptyAppModule(),
                JavaFileObjects.forSourceLines(
                    "com.bumptech.glide.test.VarargsExtension",
                    "package com.bumptech.glide.test;",
                    "import android.graphics.Bitmap;",
                    "import androidx.annotation.NonNull;",
                    "import com.bumptech.glide.annotation.GlideExtension;",
                    "import com.bumptech.glide.annotation.GlideOption;",
                    "import com.bumptech.glide.load.Transformation;",
                    "import com.bumptech.glide.request.BaseRequestOptions;",
                    "@GlideExtension",
                    "public final class VarargsExtension {",
                    "  private VarargsExtension() {}",
                    "  @NonNull",
                    "  @SafeVarargs",
                    "  @GlideOption",
                    "  public static BaseRequestOptions<?> multiTransform(",
                    "      BaseRequestOptions<?> options,",
                    "      Transformation<Bitmap>... transformations) {",
                    "    return options.transforms(transformations);",
                    "  }",
                    "}"));

    assertThat(compilation).succeededWithoutWarnings();
    String glideOptions = readGeneratedSource(compilation, subpackage("GlideOptions"));
    String glideRequest = readGeneratedSource(compilation, subpackage("GlideRequest"));

    Truth.assertThat(glideOptions)
        .contains("public final GlideOptions multiTransform(Transformation<Bitmap>... transformations)");
    Truth.assertThat(glideOptions).contains("@SafeVarargs");
    Truth.assertThat(glideOptions)
        .contains(
            "@SuppressWarnings({\n"
                + "      \"unchecked\",\n"
                + "      \"varargs\"\n"
                + "  })\n"
                + "  @CheckResult\n"
                + "  @NonNull\n"
                + "  public final GlideOptions multiTransform(");
    Truth.assertThat(glideOptions)
        .contains(
            "@SafeVarargs\n"
                + "  @SuppressWarnings(\"varargs\")\n"
                + "  @CheckResult\n"
                + "  @NonNull\n"
                + "  public static GlideOptions multiTransformOf(");

    // GlideRequest stays non-final (mockable) without @SafeVarargs on extension methods.
    Truth.assertThat(glideRequest)
        .contains("public GlideRequest<TranscodeType> multiTransform(");
    Truth.assertThat(glideRequest)
        .doesNotContain("public final GlideRequest<TranscodeType> multiTransform(");
    // RequestBuilderGenerator#buildSuppressWarnings merges @SuppressWarnings without double-quoting.
    Truth.assertThat(glideRequest).doesNotContain("\"\\\"varargs\\\"\"");
    Truth.assertThat(glideRequest)
        .contains(
            "@SuppressWarnings({\n"
                + "      \"unchecked\",\n"
                + "      \"varargs\"\n"
                + "  })\n"
                + "  public GlideRequest<TranscodeType> transform(");
  }

  @Test
  public void compilation_withGenericBaseRequestOptionsOverrideExtend_succeedsWithoutDuplicates()
      throws IOException {
    Compilation compilation =
        javac()
            .withProcessors(new GlideAnnotationProcessor())
            .compile(
                emptyAppModule(),
                JavaFileObjects.forSourceLines(
                    "com.bumptech.glide.test.GenericOverrideExtendExtension",
                    "package com.bumptech.glide.test;",
                    "import androidx.annotation.NonNull;",
                    "import com.bumptech.glide.annotation.GlideExtension;",
                    "import com.bumptech.glide.annotation.GlideOption;",
                    "import com.bumptech.glide.load.Option;",
                    "import com.bumptech.glide.request.BaseRequestOptions;",
                    "@GlideExtension",
                    "public final class GenericOverrideExtendExtension {",
                    "  private GenericOverrideExtendExtension() {}",
                    "  @NonNull",
                    "  @GlideOption(override = GlideOption.OVERRIDE_EXTEND)",
                    "  public static <T> BaseRequestOptions<?> set(",
                    "      BaseRequestOptions<?> options, Option<T> key, T value) {",
                    "    return options;",
                    "  }",
                    "}"));

    assertThat(compilation).succeededWithoutWarnings();
    String glideOptions = readGeneratedSource(compilation, subpackage("GlideOptions"));
    Truth.assertThat(glideOptions)
        .contains("GenericOverrideExtendExtension.set(super.set(option, t), option, t);");
  }

  @Test
  public void compilation_withGenericBaseRequestOptionsOverrideReplace_succeeds() {
    Compilation compilation =
        javac()
            .withProcessors(new GlideAnnotationProcessor())
            .compile(
                emptyAppModule(),
                JavaFileObjects.forSourceLines(
                    "com.bumptech.glide.test.GenericOverrideReplaceExtension",
                    "package com.bumptech.glide.test;",
                    "import androidx.annotation.NonNull;",
                    "import com.bumptech.glide.annotation.GlideExtension;",
                    "import com.bumptech.glide.annotation.GlideOption;",
                    "import com.bumptech.glide.load.Option;",
                    "import com.bumptech.glide.request.BaseRequestOptions;",
                    "@GlideExtension",
                    "public final class GenericOverrideReplaceExtension {",
                    "  private GenericOverrideReplaceExtension() {}",
                    "  @NonNull",
                    "  @GlideOption(override = GlideOption.OVERRIDE_REPLACE)",
                    "  public static <T> BaseRequestOptions<?> set(",
                    "      BaseRequestOptions<?> options, Option<T> key, T value) {",
                    "    return options;",
                    "  }",
                    "}"));

    assertThat(compilation).succeededWithoutWarnings();
  }

  @Test
  public void compilation_withGenericBaseRequestOptionsOverrideNone_fails() {
    RuntimeException genericOverride =
        assertThrows(
            RuntimeException.class,
            new ThrowingRunnable() {
              @Override
              public void run() {
                javac()
                    .withProcessors(new GlideAnnotationProcessor())
                    .compile(
                        emptyAppModule(),
                        JavaFileObjects.forSourceLines(
                            "com.bumptech.glide.test.AccidentalGenericOverride",
                            "package com.bumptech.glide.test;",
                            "import androidx.annotation.NonNull;",
                            "import com.bumptech.glide.annotation.GlideExtension;",
                            "import com.bumptech.glide.annotation.GlideOption;",
                            "import com.bumptech.glide.load.Option;",
                            "import com.bumptech.glide.request.BaseRequestOptions;",
                            "@GlideExtension",
                            "public final class AccidentalGenericOverride {",
                            "  private AccidentalGenericOverride() {}",
                            "  @NonNull",
                            "  @GlideOption",
                            "  public static <T> BaseRequestOptions<?> set(",
                            "      BaseRequestOptions<?> options, Option<T> key, T value) {",
                            "    return options;",
                            "  }",
                            "}"));
              }
            });
    Truth.assertThat(genericOverride.getCause()).isNotNull();
    Truth.assertThat(genericOverride.getCause().getMessage())
        .contains("Accidentally attempting to override a method in BaseRequestOptions");

    RuntimeException erasedCollision =
        assertThrows(
            RuntimeException.class,
            new ThrowingRunnable() {
              @Override
              public void run() {
                javac()
                    .withProcessors(new GlideAnnotationProcessor())
                    .compile(
                        emptyAppModule(),
                        JavaFileObjects.forSourceLines(
                            "com.bumptech.glide.test.ErasedCollisionOverride",
                            "package com.bumptech.glide.test;",
                            "import androidx.annotation.NonNull;",
                            "import com.bumptech.glide.annotation.GlideExtension;",
                            "import com.bumptech.glide.annotation.GlideOption;",
                            "import com.bumptech.glide.load.Option;",
                            "import com.bumptech.glide.request.BaseRequestOptions;",
                            "@GlideExtension",
                            "public final class ErasedCollisionOverride {",
                            "  private ErasedCollisionOverride() {}",
                            "  @NonNull",
                            "  @GlideOption",
                            "  public static BaseRequestOptions<?> set(",
                            "      BaseRequestOptions<?> options, Option<?> key, Object value) {",
                            "    return options;",
                            "  }",
                            "}"));
              }
            });
    Truth.assertThat(erasedCollision.getCause()).isNotNull();
    Truth.assertThat(erasedCollision.getCause().getMessage())
        .contains("Accidentally attempting to override a method in BaseRequestOptions");
  }

  @Test
  public void compilation_withMismatchedBoundedGenericOverride_failsExtendAndAllowsOverload() {
    RuntimeException mismatchedExtend =
        assertThrows(
            RuntimeException.class,
            new ThrowingRunnable() {
              @Override
              public void run() {
                javac()
                    .withProcessors(new GlideAnnotationProcessor())
                    .compile(
                        emptyAppModule(),
                        JavaFileObjects.forSourceLines(
                            "com.bumptech.glide.test.MismatchedBoundOverride",
                            "package com.bumptech.glide.test;",
                            "import androidx.annotation.NonNull;",
                            "import com.bumptech.glide.annotation.GlideExtension;",
                            "import com.bumptech.glide.annotation.GlideOption;",
                            "import com.bumptech.glide.load.Option;",
                            "import com.bumptech.glide.request.BaseRequestOptions;",
                            "@GlideExtension",
                            "public final class MismatchedBoundOverride {",
                            "  private MismatchedBoundOverride() {}",
                            "  @NonNull",
                            "  @GlideOption(override = GlideOption.OVERRIDE_EXTEND)",
                            "  public static <T extends Number> BaseRequestOptions<?> set(",
                            "      BaseRequestOptions<?> options, Option<T> key, T value) {",
                            "    return options;",
                            "  }",
                            "}"));
              }
            });
    Truth.assertThat(mismatchedExtend.getCause()).isNotNull();
    Truth.assertThat(mismatchedExtend.getCause().getMessage())
        .contains("Requested to override an existing method in BaseRequestOptions");

    Compilation distinctOverload =
        javac()
            .withProcessors(new GlideAnnotationProcessor())
            .compile(
                emptyAppModule(),
                JavaFileObjects.forSourceLines(
                    "com.bumptech.glide.test.DistinctBoundedOverload",
                    "package com.bumptech.glide.test;",
                    "import androidx.annotation.NonNull;",
                    "import com.bumptech.glide.annotation.GlideExtension;",
                    "import com.bumptech.glide.annotation.GlideOption;",
                    "import com.bumptech.glide.load.Option;",
                    "import com.bumptech.glide.request.BaseRequestOptions;",
                    "@GlideExtension",
                    "public final class DistinctBoundedOverload {",
                    "  private DistinctBoundedOverload() {}",
                    "  @NonNull",
                    "  @GlideOption",
                    "  public static <T extends Number> BaseRequestOptions<?> set(",
                    "      BaseRequestOptions<?> options, Option<T> key, T value) {",
                    "    return options.set(key, value);",
                    "  }",
                    "}"));
    assertThat(distinctOverload).succeededWithoutWarnings();
  }
}
