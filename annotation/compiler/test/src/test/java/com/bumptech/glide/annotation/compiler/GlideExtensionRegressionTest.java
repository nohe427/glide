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
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import javax.tools.JavaFileObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.function.ThrowingRunnable;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/**
 * Regression tests for generic/varargs {@link com.bumptech.glide.annotation.GlideOption} extensions,
 * override validation, {@code @SuppressWarnings} merging, and parameter naming (#177, #202, #399).
 */
@RunWith(JUnit4.class)
public final class GlideExtensionRegressionTest {
  @Rule public final TemporaryFolder temporaryFolder = new TemporaryFolder();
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

  @Test
  public void compilation_withKeywordAndLiteralParameterTypes_generatesCompilableOptionsAndRequest()
      throws IOException {
    Compilation compilation =
        javac()
            .withProcessors(new GlideAnnotationProcessor())
            .compile(
                emptyAppModule(),
                JavaFileObjects.forSourceLines(
                    "com.bumptech.glide.test.ScaleEnum",
                    "package com.bumptech.glide.test;",
                    "public enum ScaleEnum {",
                    "  FIT,",
                    "  FILL",
                    "}"),
                JavaFileObjects.forSourceLines(
                    "com.bumptech.glide.test.CallbackInterface",
                    "package com.bumptech.glide.test;",
                    "public interface CallbackInterface {",
                    "  void onDone();",
                    "}"),
                JavaFileObjects.forSourceLines(
                    "com.bumptech.glide.test.Config",
                    "package com.bumptech.glide.test;",
                    "public final class Config {",
                    "  public static final class Default {}",
                    "}"),
                JavaFileObjects.forSourceLines(
                    "com.bumptech.glide.test.GenericConfig",
                    "package com.bumptech.glide.test;",
                    "public final class GenericConfig<T> {",
                    "  public final class Default {}",
                    "}"),
                JavaFileObjects.forSourceLines(
                    "com.bumptech.glide.test.IsTrue",
                    "package com.bumptech.glide.test;",
                    "public final class IsTrue {}"),
                JavaFileObjects.forSourceLines(
                    "com.bumptech.glide.test.IsFalse",
                    "package com.bumptech.glide.test;",
                    "public final class IsFalse {}"),
                JavaFileObjects.forSourceLines(
                    "com.bumptech.glide.test.NonNull",
                    "package com.bumptech.glide.test;",
                    "public final class NonNull {}"),
                JavaFileObjects.forSourceLines(
                    "com.bumptech.glide.test.Dollar$",
                    "package com.bumptech.glide.test;",
                    "public final class Dollar$ {}"),
                JavaFileObjects.forSourceLines(
                    "com.bumptech.glide.test.KeywordParamExtension",
                    "package com.bumptech.glide.test;",
                    "import androidx.annotation.NonNull;",
                    "import com.bumptech.glide.annotation.GlideExtension;",
                    "import com.bumptech.glide.annotation.GlideOption;",
                    "import com.bumptech.glide.request.BaseRequestOptions;",
                    "import java.util.OptionalDouble;",
                    "import java.util.OptionalInt;",
                    "import java.util.OptionalLong;",
                    "import java.util.concurrent.atomic.AtomicBoolean;",
                    "import java.util.concurrent.atomic.AtomicLong;",
                    "@GlideExtension",
                    "public final class KeywordParamExtension {",
                    "  private KeywordParamExtension() {}",
                    "  @NonNull",
                    "  @GlideOption",
                    "  public static BaseRequestOptions<?> optionalIntOpt(",
                    "      BaseRequestOptions<?> options, OptionalInt optInt) {",
                    "    return options;",
                    "  }",
                    "  @NonNull",
                    "  @GlideOption",
                    "  public static BaseRequestOptions<?> optionalLongOpt(",
                    "      BaseRequestOptions<?> options, OptionalLong optLong) {",
                    "    return options;",
                    "  }",
                    "  @NonNull",
                    "  @GlideOption",
                    "  public static BaseRequestOptions<?> atomicLongOpt(",
                    "      BaseRequestOptions<?> options, AtomicLong atomicLong) {",
                    "    return options;",
                    "  }",
                    "  @NonNull",
                    "  @GlideOption",
                    "  public static BaseRequestOptions<?> optionalDoubleOpt(",
                    "      BaseRequestOptions<?> options, OptionalDouble optDouble) {",
                    "    return options;",
                    "  }",
                    "  @NonNull",
                    "  @GlideOption",
                    "  public static BaseRequestOptions<?> atomicBooleanOpt(",
                    "      BaseRequestOptions<?> options, AtomicBoolean atomicBoolean) {",
                    "    return options;",
                    "  }",
                    "  @NonNull",
                    "  @GlideOption",
                    "  public static BaseRequestOptions<?> enumOpt(",
                    "      BaseRequestOptions<?> options, ScaleEnum scale) {",
                    "    return options;",
                    "  }",
                    "  @NonNull",
                    "  @GlideOption",
                    "  public static BaseRequestOptions<?> interfaceOpt(",
                    "      BaseRequestOptions<?> options, CallbackInterface callback) {",
                    "    return options;",
                    "  }",
                    "  @NonNull",
                    "  @GlideOption",
                    "  public static BaseRequestOptions<?> defaultOpt(",
                    "      BaseRequestOptions<?> options, Config.Default fallback) {",
                    "    return options;",
                    "  }",
                    "  @NonNull",
                    "  @GlideOption",
                    "  public static BaseRequestOptions<?> nestedGenericDefaultOpt(",
                    "      BaseRequestOptions<?> options, GenericConfig<String>.Default nested) {",
                    "    return options;",
                    "  }",
                    "  @NonNull",
                    "  @GlideOption",
                    "  public static BaseRequestOptions<?> voidOpt(",
                    "      BaseRequestOptions<?> options, Void unused) {",
                    "    return options;",
                    "  }",
                    "  @NonNull",
                    "  @GlideOption",
                    "  public static BaseRequestOptions<?> literalNamedTypesOpt(",
                    "      BaseRequestOptions<?> options,",
                    "      IsTrue flagTrue,",
                    "      IsFalse flagFalse,",
                    "      com.bumptech.glide.test.NonNull marker) {",
                    "    return options;",
                    "  }",
                    "  @NonNull",
                    "  @GlideOption",
                    "  public static <DO> BaseRequestOptions<?> keywordTypeVarOpt(",
                    "      BaseRequestOptions<?> options, DO action) {",
                    "    return options;",
                    "  }",
                    "  @NonNull",
                    "  @GlideOption",
                    "  public static BaseRequestOptions<?> optionalIntVarargsOpt(",
                    "      BaseRequestOptions<?> options, OptionalInt... values) {",
                    "    return options;",
                    "  }",
                    "  @NonNull",
                    "  @GlideOption(memoizeStaticMethod = true)",
                    "  public static BaseRequestOptions<?> memoizedKeywordAndDollarOpt(",
                    "      BaseRequestOptions<?> options, OptionalInt opt, Dollar$ dollar) {",
                    "    return options;",
                    "  }",
                    "}"),
                JavaFileObjects.forSourceLines(
                    "com.bumptech.glide.test.KeywordParamConsumer",
                    "package com.bumptech.glide.test;",
                    "import java.util.OptionalDouble;",
                    "import java.util.OptionalInt;",
                    "import java.util.OptionalLong;",
                    "import java.util.concurrent.atomic.AtomicBoolean;",
                    "import java.util.concurrent.atomic.AtomicLong;",
                    "public final class KeywordParamConsumer {",
                    "  public GlideOptions useAll(",
                    "      GlideRequest<Object> request,",
                    "      GenericConfig<String>.Default nested) {",
                    "    request",
                    "        .optionalIntOpt(OptionalInt.of(1))",
                    "        .optionalLongOpt(OptionalLong.of(2L))",
                    "        .atomicLongOpt(new AtomicLong(3L))",
                    "        .optionalDoubleOpt(OptionalDouble.of(4.0))",
                    "        .atomicBooleanOpt(new AtomicBoolean(true))",
                    "        .enumOpt(ScaleEnum.FIT)",
                    "        .interfaceOpt(() -> {})",
                    "        .defaultOpt(new Config.Default())",
                    "        .nestedGenericDefaultOpt(nested)",
                    "        .voidOpt(null)",
                    "        .literalNamedTypesOpt(new IsTrue(), new IsFalse(), new NonNull())",
                    "        .keywordTypeVarOpt(\"go\")",
                    "        .optionalIntVarargsOpt(OptionalInt.of(5), OptionalInt.of(6))",
                    "        .memoizedKeywordAndDollarOpt(OptionalInt.of(7), new Dollar$());",
                    "    return GlideOptions.optionalIntOptOf(OptionalInt.of(1))",
                    "        .optionalLongOpt(OptionalLong.of(2L))",
                    "        .atomicLongOpt(new AtomicLong(3L))",
                    "        .optionalDoubleOpt(OptionalDouble.of(4.0))",
                    "        .atomicBooleanOpt(new AtomicBoolean(true))",
                    "        .enumOpt(ScaleEnum.FILL)",
                    "        .interfaceOpt(() -> {})",
                    "        .defaultOpt(new Config.Default())",
                    "        .nestedGenericDefaultOpt(nested)",
                    "        .voidOpt(null)",
                    "        .literalNamedTypesOpt(new IsTrue(), new IsFalse(), new NonNull())",
                    "        .keywordTypeVarOpt(\"done\")",
                    "        .optionalIntVarargsOpt(OptionalInt.empty())",
                    "        .memoizedKeywordAndDollarOpt(OptionalInt.empty(), new Dollar$());",
                    "  }",
                    "}"));

    assertThat(compilation).succeededWithoutWarnings();
    String glideOptions = readGeneratedSource(compilation, subpackage("GlideOptions"));
    String glideRequest = readGeneratedSource(compilation, subpackage("GlideRequest"));

    Truth.assertThat(glideOptions).contains("public GlideOptions optionalIntOpt(OptionalInt optInt)");
    Truth.assertThat(glideOptions)
        .contains("public static GlideOptions optionalIntOptOf(OptionalInt optInt)");
    Truth.assertThat(glideOptions)
        .contains("public GlideOptions optionalLongOpt(OptionalLong optLong)");
    Truth.assertThat(glideOptions)
        .contains("public GlideOptions atomicLongOpt(AtomicLong atomicLong)");
    Truth.assertThat(glideOptions)
        .contains("public GlideOptions optionalDoubleOpt(OptionalDouble optDouble)");
    Truth.assertThat(glideOptions)
        .contains("public GlideOptions atomicBooleanOpt(AtomicBoolean atomicBoolean)");
    Truth.assertThat(glideOptions).contains("public GlideOptions enumOpt(ScaleEnum scale)");
    Truth.assertThat(glideOptions)
        .contains("public GlideOptions interfaceOpt(CallbackInterface callback)");
    Truth.assertThat(glideOptions)
        .contains("public GlideOptions defaultOpt(Config.Default fallback)");
    Truth.assertThat(glideOptions)
        .contains("public GlideOptions nestedGenericDefaultOpt(GenericConfig<String>.Default nested)");
    Truth.assertThat(glideOptions).contains("public GlideOptions voidOpt(Void unused)");
    Truth.assertThat(glideOptions)
        .contains(
            "public GlideOptions literalNamedTypesOpt(IsTrue flagTrue, IsFalse flagFalse,"
                + " NonNull marker)");
    Truth.assertThat(glideOptions)
        .contains("public <DO> GlideOptions keywordTypeVarOpt(DO action)");
    Truth.assertThat(glideOptions)
        .contains("public GlideOptions optionalIntVarargsOpt(OptionalInt... ints)");
    Truth.assertThat(glideOptions)
        .contains(
            "public static GlideOptions memoizedKeywordAndDollarOptOf(OptionalInt opt,"
                + " Dollar$ dollar$)");

    Truth.assertThat(glideRequest)
        .contains("public GlideRequest<TranscodeType> optionalIntOpt(OptionalInt optInt)");
    Truth.assertThat(glideRequest)
        .contains("public GlideRequest<TranscodeType> defaultOpt(Config.Default fallback)");
    Truth.assertThat(glideRequest)
        .contains("public <DO> GlideRequest<TranscodeType> keywordTypeVarOpt(DO action)");
  }

  @Test
  public void compilation_withDuplicateFallbackParameterNames_deduplicatesCleanly()
      throws IOException {
    Compilation compilation =
        javac()
            .withProcessors(new GlideAnnotationProcessor())
            .compile(
                emptyAppModule(),
                JavaFileObjects.forSourceLines(
                    "com.bumptech.glide.test.MyFoo",
                    "package com.bumptech.glide.test;",
                    "public final class MyFoo {}"),
                JavaFileObjects.forSourceLines(
                    "com.bumptech.glide.test.DuplicateFallbackExtension",
                    "package com.bumptech.glide.test;",
                    "import androidx.annotation.IntRange;",
                    "import androidx.annotation.NonNull;",
                    "import com.bumptech.glide.annotation.GlideExtension;",
                    "import com.bumptech.glide.annotation.GlideOption;",
                    "import com.bumptech.glide.request.BaseRequestOptions;",
                    "import java.util.OptionalInt;",
                    "@GlideExtension",
                    "public final class DuplicateFallbackExtension {",
                    "  private DuplicateFallbackExtension() {}",
                    "  @NonNull",
                    "  @GlideOption",
                    "  public static BaseRequestOptions<?> multiOptionalInt(",
                    "      BaseRequestOptions<?> options, OptionalInt min, OptionalInt max) {",
                    "    return options;",
                    "  }",
                    "  @NonNull",
                    "  @GlideOption",
                    "  public static BaseRequestOptions<?> collidingFallback(",
                    "      BaseRequestOptions<?> options,",
                    "      OptionalInt foo,",
                    "      MyFoo bar,",
                    "      OptionalInt value,",
                    "      @IntRange(from = 0) int count) {",
                    "    return options;",
                    "  }",
                    "}"));

    assertThat(compilation).succeededWithoutWarnings();
    String glideOptions = readGeneratedSource(compilation, subpackage("GlideOptions"));
    String glideRequest = readGeneratedSource(compilation, subpackage("GlideRequest"));

    Truth.assertThat(glideOptions)
        .contains("public GlideOptions multiOptionalInt(OptionalInt min, OptionalInt max)");
    Truth.assertThat(glideOptions)
        .contains(
            "public GlideOptions collidingFallback(OptionalInt foo0, MyFoo foo1,"
                + " OptionalInt value2,\n      @IntRange(from = 0) int value3)");
    Truth.assertThat(glideOptions)
        .contains(
            "DuplicateFallbackExtension.collidingFallback(this, foo0, foo1, value2, value3);");
    Truth.assertThat(glideRequest)
        .contains(
            "public GlideRequest<TranscodeType> collidingFallback(OptionalInt foo0, MyFoo foo1,\n"
                + "      OptionalInt value2, @IntRange(from = 0) int value3)");
  }

  @Test
  public void compilation_withCompiledExtensionWithoutParameterNames_generatesValidParameters()
      throws IOException {
    File classesDir =
        compileDependencyClasses(
            "keyword-ext-deps",
            JavaFileObjects.forSourceLines(
                "com.example.ext.ScaleEnum",
                "package com.example.ext;",
                "public enum ScaleEnum {",
                "  FIT",
                "}"),
            JavaFileObjects.forSourceLines(
                "com.example.ext.CallbackInterface",
                "package com.example.ext;",
                "public interface CallbackInterface {}"),
            JavaFileObjects.forSourceLines(
                "com.example.ext.Config",
                "package com.example.ext;",
                "public final class Config {",
                "  public static final class Default {}",
                "}"),
            JavaFileObjects.forSourceLines(
                "com.example.ext.MyArg1",
                "package com.example.ext;",
                "public final class MyArg1 {}"),
            JavaFileObjects.forSourceLines(
                "com.example.ext.LibKeywordExtension",
                "package com.example.ext;",
                "import androidx.annotation.NonNull;",
                "import com.bumptech.glide.annotation.GlideExtension;",
                "import com.bumptech.glide.annotation.GlideOption;",
                "import com.bumptech.glide.request.BaseRequestOptions;",
                "import java.util.OptionalDouble;",
                "import java.util.OptionalInt;",
                "import java.util.OptionalLong;",
                "import java.util.concurrent.atomic.AtomicBoolean;",
                "import java.util.concurrent.atomic.AtomicLong;",
                "@GlideExtension",
                "public final class LibKeywordExtension {",
                "  private LibKeywordExtension() {}",
                "  @NonNull",
                "  @GlideOption",
                "  public static BaseRequestOptions<?> libKeywordOpt(",
                "      BaseRequestOptions<?> options,",
                "      OptionalInt first,",
                "      OptionalLong second,",
                "      AtomicLong third,",
                "      OptionalDouble fourth,",
                "      AtomicBoolean fifth,",
                "      ScaleEnum sixth,",
                "      CallbackInterface seventh,",
                "      Config.Default eighth) {",
                "    return options;",
                "  }",
                "  @NonNull",
                "  @GlideOption",
                "  public static BaseRequestOptions<?> libCollidingArg(",
                "      BaseRequestOptions<?> options, OptionalInt first, MyArg1 second) {",
                "    return options;",
                "  }",
                "}"));

    Compilation compilation =
        javac()
            .withOptions("-classpath", buildClasspathWith(classesDir))
            .withProcessors(new GlideAnnotationProcessor())
            .compile(
                emptyAppModule(),
                JavaFileObjects.forSourceLines(
                    "com.bumptech.glide.test.LibKeywordConsumer",
                    "package com.bumptech.glide.test;",
                    "import com.example.ext.Config;",
                    "import com.example.ext.MyArg1;",
                    "import com.example.ext.ScaleEnum;",
                    "import java.util.OptionalDouble;",
                    "import java.util.OptionalInt;",
                    "import java.util.OptionalLong;",
                    "import java.util.concurrent.atomic.AtomicBoolean;",
                    "import java.util.concurrent.atomic.AtomicLong;",
                    "public final class LibKeywordConsumer {",
                    "  public GlideOptions use() {",
                    "    return GlideOptions.libKeywordOptOf(",
                    "            OptionalInt.empty(),",
                    "            OptionalLong.empty(),",
                    "            new AtomicLong(),",
                    "            OptionalDouble.empty(),",
                    "            new AtomicBoolean(),",
                    "            ScaleEnum.FIT,",
                    "            null,",
                    "            new Config.Default())",
                    "        .libCollidingArg(OptionalInt.empty(), new MyArg1());",
                    "  }",
                    "}"));

    assertThat(compilation).succeededWithoutWarnings();
    String glideOptions = readGeneratedSource(compilation, subpackage("GlideOptions"));
    Truth.assertThat(glideOptions)
        .contains(
            "public GlideOptions libKeywordOpt(OptionalInt arg1, OptionalLong arg2,"
                + " AtomicLong arg3,\n"
                + "      OptionalDouble arg4, AtomicBoolean arg5, ScaleEnum arg6,"
                + " CallbackInterface arg7,\n"
                + "      Config.Default arg8)");
    Truth.assertThat(glideOptions)
        .contains(
            "LibKeywordExtension.libKeywordOpt(this, arg1, arg2, arg3, arg4, arg5, arg6, arg7,"
                + " arg8);");
    Truth.assertThat(glideOptions)
        .contains("public GlideOptions libCollidingArg(OptionalInt arg10, MyArg1 arg11)");
  }

  private File compileDependencyClasses(String folderName, JavaFileObject... sources)
      throws IOException {
    Compilation depCompilation =
        javac().withProcessors(new GlideAnnotationProcessor()).compile(sources);
    assertThat(depCompilation).succeededWithoutWarnings();
    File classesDir = temporaryFolder.newFolder(folderName);
    for (JavaFileObject file : depCompilation.generatedFiles()) {
      if (file.getKind() != JavaFileObject.Kind.CLASS) {
        continue;
      }
      String name = file.getName();
      String prefix = "/CLASS_OUTPUT/";
      String relativePath = name.startsWith(prefix) ? name.substring(prefix.length()) : name;
      File outFile = new File(classesDir, relativePath);
      File parentDir = outFile.getParentFile();
      if (parentDir != null && !parentDir.exists() && !parentDir.mkdirs()) {
        throw new IOException("Failed to create directory: " + parentDir);
      }
      try (InputStream in = file.openInputStream();
          OutputStream out = new FileOutputStream(outFile)) {
        byte[] buffer = new byte[4096];
        int read;
        while ((read = in.read(buffer)) != -1) {
          out.write(buffer, 0, read);
        }
      }
    }
    return classesDir;
  }

  private static String buildClasspathWith(File classesDir) {
    return classesDir.getAbsolutePath() + File.pathSeparator + System.getProperty("java.class.path");
  }
}
