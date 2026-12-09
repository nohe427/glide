package com.bumptech.glide.annotation.compiler;

import static com.bumptech.glide.annotation.compiler.test.Util.emptyLibraryModule;
import static com.bumptech.glide.annotation.compiler.test.Util.glide;
import static com.bumptech.glide.annotation.compiler.test.Util.readGeneratedSource;
import static com.google.testing.compile.CompilationSubject.assertThat;
import static com.google.testing.compile.Compiler.javac;
import static org.junit.Assert.assertThrows;

import com.google.common.truth.Truth;
import com.google.testing.compile.Compilation;
import com.google.testing.compile.JavaFileObjects;
import java.io.IOException;
import javax.tools.JavaFileObject;
import org.junit.Test;
import org.junit.function.ThrowingRunnable;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/** Tests AppGlideModules with invalid usages of the @Excludes annotation. */
// Ignore warnings since some methods use assertThrows.
@SuppressWarnings("ResultOfMethodCallIgnored")
@RunWith(JUnit4.class)
public class InvalidAppGlideModuleWithExcludesTest {
  @Test
  public void compilation_withMissingExcludedModuleClass_throws() {
    RuntimeException exception =
        assertThrows(
            RuntimeException.class,
            new ThrowingRunnable() {
              @Override
              public void run() throws Throwable {
                javac()
                    .withProcessors(new GlideAnnotationProcessor())
                    .compile(
                        JavaFileObjects.forSourceLines(
                            "AppModuleWithExcludes",
                            "package com.bumptech.glide.test;",
                            "import com.bumptech.glide.annotation.Excludes;",
                            "import com.bumptech.glide.annotation.GlideModule;",
                            "import com.bumptech.glide.module.AppGlideModule;",
                            "import com.bumptech.glide.test.EmptyLibraryModule;",
                            "@GlideModule",
                            "@Excludes(EmptyLibraryModule.class)",
                            "public final class AppModuleWithExcludes extends AppGlideModule {}"));
              }
            });
    Truth.assertThat(exception.getCause()).isInstanceOf(IllegalArgumentException.class);
    Truth.assertThat(exception.getCause().getMessage())
        .contains("Unresolved class type in annotation");
  }

  @Test
  public void compilation_withEmptyExcludes_fails() {
    Compilation compilation =
        javac()
            .withProcessors(new GlideAnnotationProcessor())
            .compile(
                JavaFileObjects.forSourceLines(
                    "AppModuleWithExcludes",
                    "package com.bumptech.glide.test;",
                    "import com.bumptech.glide.annotation.Excludes;",
                    "import com.bumptech.glide.annotation.GlideModule;",
                    "import com.bumptech.glide.module.AppGlideModule;",
                    "@GlideModule",
                    "@Excludes",
                    "public final class AppModuleWithExcludes extends AppGlideModule {}"));
    assertThat(compilation).failed();
    assertThat(compilation).hadErrorCount(1);
  }

  @Test
  public void compilation_withEmptyExcludesArray_failsWithDiagnostic() {
    final Compilation compilation =
        javac()
            .withProcessors(new GlideAnnotationProcessor())
            .compile(
                JavaFileObjects.forSourceLines(
                    "AppModuleWithExcludes",
                    "package com.bumptech.glide.test;",
                    "import com.bumptech.glide.annotation.Excludes;",
                    "import com.bumptech.glide.annotation.GlideModule;",
                    "import com.bumptech.glide.module.AppGlideModule;",
                    "@GlideModule",
                    "@Excludes({})",
                    "public final class AppModuleWithExcludes extends AppGlideModule {}"));
    assertThat(compilation).failed();
    assertThat(compilation).hadErrorCount(1);
    assertThat(compilation)
        .hadErrorContaining(
            "@Excludes on com.bumptech.glide.test.AppModuleWithExcludes must not be empty");
    assertNoGeneratedAppGlideModule(compilation);
  }

  @Test
  public void compilation_withNonGlideModule_throws() {
    final Compilation compilation =
        javac()
            .withProcessors(new GlideAnnotationProcessor())
            .compile(
                JavaFileObjects.forSourceLines(
                    "AppModuleWithExcludes",
                    "package com.bumptech.glide.test;",
                    "import com.bumptech.glide.annotation.Excludes;",
                    "import com.bumptech.glide.annotation.GlideModule;",
                    "import com.bumptech.glide.module.AppGlideModule;",
                    "@GlideModule",
                    "@Excludes(Object.class)",
                    "public final class AppModuleWithExcludes extends AppGlideModule {}"));
    assertThat(compilation).failed();
    assertThat(compilation).hadErrorCount(1);
    assertThat(compilation)
        .hadErrorContaining(
            "@Excludes on com.bumptech.glide.test.AppModuleWithExcludes contains invalid"
                + " target(s): java.lang.Object");
    assertThat(compilation).hadErrorContaining("LibraryGlideModule");
    assertThat(compilation).hadErrorContaining("com.bumptech.glide.module.GlideModule");
    assertNoGeneratedAppGlideModule(compilation);
  }

  @Test
  public void compilation_withAppGlideModuleInExcludes_failsWithDiagnostic() {
    final Compilation compilation =
        javac()
            .withProcessors(new GlideAnnotationProcessor())
            .compile(
                JavaFileObjects.forSourceLines(
                    "AppModuleWithExcludes",
                    "package com.bumptech.glide.test;",
                    "import com.bumptech.glide.annotation.Excludes;",
                    "import com.bumptech.glide.annotation.GlideModule;",
                    "import com.bumptech.glide.module.AppGlideModule;",
                    "@GlideModule",
                    "@Excludes(AppGlideModule.class)",
                    "public final class AppModuleWithExcludes extends AppGlideModule {}"));
    assertThat(compilation).failed();
    assertThat(compilation).hadErrorCount(1);
    assertThat(compilation)
        .hadErrorContaining(
            "com.bumptech.glide.module.AppGlideModule (AppGlideModule cannot be excluded)");
    assertNoGeneratedAppGlideModule(compilation);
  }

  @Test
  public void compilation_withConcreteAppGlideModuleInExcludes_failsWithDiagnostic() {
    final Compilation compilation =
        javac()
            .withProcessors(new GlideAnnotationProcessor())
            .compile(
                JavaFileObjects.forSourceLines(
                    "OtherAppModule",
                    "package com.bumptech.glide.test;",
                    "import com.bumptech.glide.module.AppGlideModule;",
                    "public final class OtherAppModule extends AppGlideModule {}"),
                JavaFileObjects.forSourceLines(
                    "AppModuleWithExcludes",
                    "package com.bumptech.glide.test;",
                    "import com.bumptech.glide.annotation.Excludes;",
                    "import com.bumptech.glide.annotation.GlideModule;",
                    "import com.bumptech.glide.module.AppGlideModule;",
                    "@GlideModule",
                    "@Excludes(OtherAppModule.class)",
                    "public final class AppModuleWithExcludes extends AppGlideModule {}"));
    assertThat(compilation).failed();
    assertThat(compilation).hadErrorCount(1);
    assertThat(compilation)
        .hadErrorContaining(
            "com.bumptech.glide.test.OtherAppModule (AppGlideModule cannot be excluded)");
    assertNoGeneratedAppGlideModule(compilation);
  }

  @Test
  public void compilation_withMixedValidAndInvalidExcludes_failsWithDiagnostic() {
    final Compilation compilation =
        javac()
            .withProcessors(new GlideAnnotationProcessor())
            .compile(
                emptyLibraryModule(),
                JavaFileObjects.forSourceLines(
                    "AppModuleWithExcludes",
                    "package com.bumptech.glide.test;",
                    "import com.bumptech.glide.annotation.Excludes;",
                    "import com.bumptech.glide.annotation.GlideModule;",
                    "import com.bumptech.glide.module.AppGlideModule;",
                    "@GlideModule",
                    "@Excludes({EmptyLibraryModule.class, Object.class})",
                    "public final class AppModuleWithExcludes extends AppGlideModule {}"));
    assertThat(compilation).failed();
    assertThat(compilation).hadErrorCount(1);
    assertThat(compilation)
        .hadErrorContaining(
            "@Excludes on com.bumptech.glide.test.AppModuleWithExcludes contains invalid"
                + " target(s): java.lang.Object");
    assertNoGeneratedAppGlideModule(compilation);
  }

  @Test
  public void compilation_withPrimitiveAndArrayExcludes_failsWithDiagnostic() {
    Compilation compilation =
        javac()
            .withProcessors(new GlideAnnotationProcessor())
            .compile(
                emptyLibraryModule(),
                JavaFileObjects.forSourceLines(
                    "AppModuleWithExcludes",
                    "package com.bumptech.glide.test;",
                    "import com.bumptech.glide.annotation.Excludes;",
                    "import com.bumptech.glide.annotation.GlideModule;",
                    "import com.bumptech.glide.module.AppGlideModule;",
                    "@GlideModule",
                    "@Excludes({int.class, EmptyLibraryModule[].class})",
                    "public final class AppModuleWithExcludes extends AppGlideModule {}"));
    assertThat(compilation).failed();
    assertThat(compilation).hadErrorCount(1);
    assertThat(compilation).hadErrorContaining("int");
    assertThat(compilation).hadErrorContaining("com.bumptech.glide.test.EmptyLibraryModule[]");
  }

  @Test
  public void compilation_withDeprecatedGlideModuleInExcludes_succeeds() throws IOException {
    Compilation compilation =
        javac()
            .withProcessors(new GlideAnnotationProcessor())
            .compile(
                legacyGlideModule(),
                JavaFileObjects.forSourceLines(
                    "AppModuleWithExcludes",
                    "package com.bumptech.glide.test;",
                    "import com.bumptech.glide.annotation.Excludes;",
                    "import com.bumptech.glide.annotation.GlideModule;",
                    "import com.bumptech.glide.module.AppGlideModule;",
                    "@GlideModule",
                    "@Excludes(LegacyGlideModule.class)",
                    "public final class AppModuleWithExcludes extends AppGlideModule {}"));
    assertThat(compilation).succeededWithoutWarnings();
    String generatedImpl = readGeneratedSource(compilation, glide("GeneratedAppGlideModuleImpl"));
    Truth.assertThat(generatedImpl)
        .contains("excludedClasses.add(com.bumptech.glide.test.LegacyGlideModule.class);");
  }

  @Test
  public void compilation_withMultipleAndDuplicateExcludes_producesDeterministicOutput()
      throws IOException {
    JavaFileObject legacyModule = legacyGlideModule();
    JavaFileObject libraryModule = emptyLibraryModule();

    Compilation forward =
        javac()
            .withProcessors(new GlideAnnotationProcessor())
            .compile(
                libraryModule,
                legacyModule,
                appModuleWithExcludes("EmptyLibraryModule.class, LegacyGlideModule.class"));
    Compilation reversed =
        javac()
            .withProcessors(new GlideAnnotationProcessor())
            .compile(
                legacyModule,
                libraryModule,
                appModuleWithExcludes("LegacyGlideModule.class, EmptyLibraryModule.class"));
    Compilation duplicated =
        javac()
            .withProcessors(new GlideAnnotationProcessor())
            .compile(
                libraryModule,
                legacyModule,
                appModuleWithExcludes(
                    "LegacyGlideModule.class, EmptyLibraryModule.class, LegacyGlideModule.class"));

    assertThat(forward).succeededWithoutWarnings();
    assertThat(reversed).succeededWithoutWarnings();
    assertThat(duplicated).succeededWithoutWarnings();

    String forwardImpl = readGeneratedSource(forward, glide("GeneratedAppGlideModuleImpl"));
    String reversedImpl = readGeneratedSource(reversed, glide("GeneratedAppGlideModuleImpl"));
    String duplicatedImpl = readGeneratedSource(duplicated, glide("GeneratedAppGlideModuleImpl"));
    Truth.assertThat(reversedImpl).isEqualTo(forwardImpl);
    Truth.assertThat(duplicatedImpl).isEqualTo(forwardImpl);

    int firstAdd =
        forwardImpl.indexOf(
            "excludedClasses.add(com.bumptech.glide.test.EmptyLibraryModule.class);");
    int secondAdd =
        forwardImpl.indexOf(
            "excludedClasses.add(com.bumptech.glide.test.LegacyGlideModule.class);");
    Truth.assertThat(firstAdd).isGreaterThan(-1);
    Truth.assertThat(secondAdd).isGreaterThan(firstAdd);
    Truth.assertThat(
            forwardImpl.indexOf(
                "excludedClasses.add(com.bumptech.glide.test.LegacyGlideModule.class);",
                secondAdd + 1))
        .isEqualTo(-1);
  }

  private static void assertNoGeneratedAppGlideModule(final Compilation compilation) {
    assertThrows(
        IllegalStateException.class,
        new ThrowingRunnable() {
          @Override
          public void run() {
            compilation.generatedSourceFile(glide("GeneratedAppGlideModuleImpl"));
          }
        });
  }

  private static JavaFileObject legacyGlideModule() {
    return JavaFileObjects.forSourceLines(
        "LegacyGlideModule",
        "package com.bumptech.glide.test;",
        "import android.content.Context;",
        "import androidx.annotation.NonNull;",
        "import com.bumptech.glide.Glide;",
        "import com.bumptech.glide.GlideBuilder;",
        "import com.bumptech.glide.Registry;",
        "import com.bumptech.glide.module.GlideModule;",
        "@SuppressWarnings(\"deprecation\")",
        "public final class LegacyGlideModule implements GlideModule {",
        "  @Override",
        "  public void applyOptions(@NonNull Context context, @NonNull GlideBuilder builder) {}",
        "  @Override",
        "  public void registerComponents(",
        "      @NonNull Context context, @NonNull Glide glide, @NonNull Registry registry) {}",
        "}");
  }

  private static JavaFileObject appModuleWithExcludes(String excludedClassesLiteral) {
    return JavaFileObjects.forSourceLines(
        "AppModuleWithExcludes",
        "package com.bumptech.glide.test;",
        "import com.bumptech.glide.annotation.Excludes;",
        "import com.bumptech.glide.annotation.GlideModule;",
        "import com.bumptech.glide.module.AppGlideModule;",
        "@GlideModule",
        "@Excludes({" + excludedClassesLiteral + "})",
        "public final class AppModuleWithExcludes extends AppGlideModule {}");
  }
}
