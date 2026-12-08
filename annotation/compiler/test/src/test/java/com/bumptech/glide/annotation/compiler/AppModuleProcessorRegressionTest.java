package com.bumptech.glide.annotation.compiler;

import static com.bumptech.glide.annotation.compiler.test.Util.emptyAppModule;
import static com.bumptech.glide.annotation.compiler.test.Util.glide;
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
 * Regression tests for {@link AppModuleProcessor}, {@link AppModuleGenerator}, and {@link
 * GlideGenerator} (#173, #174, #176, #198, #204).
 */
@RunWith(JUnit4.class)
public final class AppModuleProcessorRegressionTest {
  @Rule public final TemporaryFolder temporaryFolder = new TemporaryFolder();

  @Test
  public void compilation_withCompiledKspIndexOnly_discoversLibraryGlideModule()
      throws IOException {
    File classesDir =
        compileDependencyClasses(
            "ksp-only-deps",
            JavaFileObjects.forSourceLines(
                "com.example.ksp.KspOnlyLibraryModule",
                "package com.example.ksp;",
                "import android.content.Context;",
                "import androidx.annotation.NonNull;",
                "import com.bumptech.glide.Glide;",
                "import com.bumptech.glide.Registry;",
                "import com.bumptech.glide.module.LibraryGlideModule;",
                "public final class KspOnlyLibraryModule extends LibraryGlideModule {",
                "  @Override",
                "  public void registerComponents(",
                "      @NonNull Context context, @NonNull Glide glide, @NonNull Registry registry) {}",
                "}"),
            JavaFileObjects.forSourceLines(
                "com.bumptech.glide.annotation.ksp.GlideIndexer_GlideModule_com_example_ksp_KspOnlyLibraryModule",
                "package com.bumptech.glide.annotation.ksp;",
                "@Index(modules = {\"com.example.ksp.KspOnlyLibraryModule\"})",
                "public final class GlideIndexer_GlideModule_com_example_ksp_KspOnlyLibraryModule {}"));

    Compilation compilation =
        javac()
            .withOptions("-classpath", buildClasspathWith(classesDir))
            .withProcessors(new GlideAnnotationProcessor())
            .compile(emptyAppModule());

    assertThat(compilation).succeededWithoutWarnings();
    String generatedImpl = readGeneratedSource(compilation, glide("GeneratedAppGlideModuleImpl"));
    Truth.assertThat(generatedImpl)
        .contains("new KspOnlyLibraryModule().registerComponents(context, glide, registry);");
    Truth.assertThat(generatedImpl)
        .contains(
            "\"Discovered LibraryGlideModule from annotation:"
                + " com.example.ksp.KspOnlyLibraryModule\"");
  }

  @Test
  public void compilation_withMixedCompilerAndKspIndexes_discoversAndOrdersAllModules()
      throws IOException {
    File classesDir =
        compileDependencyClasses(
            "ksp-mixed-deps",
            JavaFileObjects.forSourceLines(
                "com.example.ksp.ZetaKspModule",
                "package com.example.ksp;",
                "import com.bumptech.glide.module.LibraryGlideModule;",
                "public final class ZetaKspModule extends LibraryGlideModule {}"),
            JavaFileObjects.forSourceLines(
                "com.example.ksp.ExcludedKspModule",
                "package com.example.ksp;",
                "import com.bumptech.glide.module.LibraryGlideModule;",
                "public final class ExcludedKspModule extends LibraryGlideModule {}"),
            JavaFileObjects.forSourceLines(
                "com.bumptech.glide.annotation.ksp.GlideIndexer_GlideModule_com_example_ksp_ZetaKspModule",
                "package com.bumptech.glide.annotation.ksp;",
                "@Index(modules = {\"com.example.ksp.ZetaKspModule\", \"com.example.ksp.ExcludedKspModule\"})",
                "public final class GlideIndexer_GlideModule_com_example_ksp_ZetaKspModule {}"));

    Compilation compilation =
        javac()
            .withOptions("-classpath", buildClasspathWith(classesDir))
            .withProcessors(new GlideAnnotationProcessor())
            .compile(
                JavaFileObjects.forSourceLines(
                    "com.bumptech.glide.test.AppModuleExcludingKsp",
                    "package com.bumptech.glide.test;",
                    "import com.bumptech.glide.annotation.Excludes;",
                    "import com.bumptech.glide.annotation.GlideModule;",
                    "import com.bumptech.glide.module.AppGlideModule;",
                    "import com.example.ksp.ExcludedKspModule;",
                    "@GlideModule",
                    "@Excludes(ExcludedKspModule.class)",
                    "public final class AppModuleExcludingKsp extends AppGlideModule {}"),
                JavaFileObjects.forSourceLines(
                    "com.example.apt.AlphaAptModule",
                    "package com.example.apt;",
                    "import com.bumptech.glide.annotation.GlideModule;",
                    "import com.bumptech.glide.module.LibraryGlideModule;",
                    "@GlideModule",
                    "public final class AlphaAptModule extends LibraryGlideModule {}"));

    assertThat(compilation).succeededWithoutWarnings();
    String generatedImpl = readGeneratedSource(compilation, glide("GeneratedAppGlideModuleImpl"));
    Truth.assertThat(generatedImpl)
        .contains("new AlphaAptModule().registerComponents(context, glide, registry);");
    Truth.assertThat(generatedImpl)
        .contains("new ZetaKspModule().registerComponents(context, glide, registry);");
    Truth.assertThat(generatedImpl)
        .doesNotContain("new ExcludedKspModule().registerComponents(context, glide, registry);");
    Truth.assertThat(generatedImpl)
        .contains(
            "\"AppGlideModule excludes LibraryGlideModule from annotation:"
                + " com.example.ksp.ExcludedKspModule\"");
    Truth.assertThat(generatedImpl.indexOf("AlphaAptModule"))
        .isLessThan(generatedImpl.indexOf("ZetaKspModule"));
  }

  @Test
  public void compilation_generatesGlideAppIsInitializedReturningBoolean() throws IOException {
    Compilation compilation =
        javac()
            .withProcessors(new GlideAnnotationProcessor())
            .compile(
                emptyAppModule(),
                JavaFileObjects.forSourceLines(
                    "com.bumptech.glide.test.GlideAppConsumer",
                    "package com.bumptech.glide.test;",
                    "public final class GlideAppConsumer {",
                    "  public boolean check() {",
                    "    return GlideApp.isInitialized();",
                    "  }",
                    "}"));

    assertThat(compilation).succeededWithoutWarnings();
    String glideApp = readGeneratedSource(compilation, subpackage("GlideApp"));
    Truth.assertThat(glideApp).contains("public static boolean isInitialized()");
    Truth.assertThat(glideApp).contains("return Glide.isInitialized();");
  }

  @Test
  public void compilation_withNestedStaticAppGlideModule_usesEnclosingPackage()
      throws IOException {
    Compilation compilation =
        javac()
            .withProcessors(new GlideAnnotationProcessor())
            .compile(
                JavaFileObjects.forSourceLines(
                    "com.bumptech.glide.test.OuterHolder",
                    "package com.bumptech.glide.test;",
                    "import android.content.Context;",
                    "import com.bumptech.glide.annotation.GlideModule;",
                    "import com.bumptech.glide.module.AppGlideModule;",
                    "public final class OuterHolder {",
                    "  @GlideModule",
                    "  public static final class NestedAppModule extends AppGlideModule {",
                    "    public NestedAppModule(Context context) {}",
                    "  }",
                    "}"));

    assertThat(compilation).succeededWithoutWarnings();
    assertThat(compilation).generatedSourceFile(subpackage("GlideApp"));
    assertThat(compilation).generatedSourceFile(subpackage("GlideOptions"));
    assertThat(compilation).generatedSourceFile(subpackage("GlideRequest"));
    assertThat(compilation).generatedSourceFile(subpackage("GlideRequests"));

    String generatedImpl = readGeneratedSource(compilation, glide("GeneratedAppGlideModuleImpl"));
    Truth.assertThat(generatedImpl)
        .contains("appGlideModule = new OuterHolder.NestedAppModule(context);");
  }

  @Test
  public void compilation_withUnnamedPackageAppGlideModule_failsWithClearDiagnostic() {
    Compilation compilation =
        javac()
            .withProcessors(new GlideAnnotationProcessor())
            .compile(
                JavaFileObjects.forSourceLines(
                    "DefaultPackageAppModule",
                    "import com.bumptech.glide.annotation.GlideModule;",
                    "import com.bumptech.glide.module.AppGlideModule;",
                    "@GlideModule",
                    "public final class DefaultPackageAppModule extends AppGlideModule {}"));

    assertThat(compilation).failed();
    assertThat(compilation).hadErrorCount(1);
    assertThat(compilation)
        .hadErrorContaining("DefaultPackageAppModule must be declared in a named package.");
  }

  @Test
  public void compilation_withMultipleExtensions_emitsDeterministicOrderRegardlessOfInputOrder()
      throws IOException {
    JavaFileObject alphaExtension =
        JavaFileObjects.forSourceLines(
            "com.bumptech.glide.test.AlphaExtension",
            "package com.bumptech.glide.test;",
            "import androidx.annotation.NonNull;",
            "import com.bumptech.glide.annotation.GlideExtension;",
            "import com.bumptech.glide.annotation.GlideOption;",
            "import com.bumptech.glide.request.BaseRequestOptions;",
            "@GlideExtension",
            "public final class AlphaExtension {",
            "  private AlphaExtension() {}",
            "  @NonNull",
            "  @GlideOption(memoizeStaticMethod = true)",
            "  public static BaseRequestOptions<?> alphaOpt(BaseRequestOptions<?> options) {",
            "    return options.centerCrop();",
            "  }",
            "}");
    JavaFileObject zebraExtension =
        JavaFileObjects.forSourceLines(
            "com.bumptech.glide.test.ZebraExtension",
            "package com.bumptech.glide.test;",
            "import androidx.annotation.NonNull;",
            "import com.bumptech.glide.annotation.GlideExtension;",
            "import com.bumptech.glide.annotation.GlideOption;",
            "import com.bumptech.glide.request.BaseRequestOptions;",
            "@GlideExtension",
            "public final class ZebraExtension {",
            "  private ZebraExtension() {}",
            "  @NonNull",
            "  @GlideOption(memoizeStaticMethod = true)",
            "  public static BaseRequestOptions<?> zebraOpt(BaseRequestOptions<?> options) {",
            "    return options.fitCenter();",
            "  }",
            "}");

    Compilation forward =
        javac()
            .withProcessors(new GlideAnnotationProcessor())
            .compile(emptyAppModule(), alphaExtension, zebraExtension);
    Compilation reversed =
        javac()
            .withProcessors(new GlideAnnotationProcessor())
            .compile(emptyAppModule(), zebraExtension, alphaExtension);

    assertThat(forward).succeededWithoutWarnings();
    assertThat(reversed).succeededWithoutWarnings();

    String forwardOptions = readGeneratedSource(forward, subpackage("GlideOptions"));
    String reversedOptions = readGeneratedSource(reversed, subpackage("GlideOptions"));
    Truth.assertThat(reversedOptions).isEqualTo(forwardOptions);
    Truth.assertThat(readGeneratedSource(reversed, subpackage("GlideRequest")))
        .isEqualTo(readGeneratedSource(forward, subpackage("GlideRequest")));
    Truth.assertThat(readGeneratedSource(reversed, subpackage("GlideRequests")))
        .isEqualTo(readGeneratedSource(forward, subpackage("GlideRequests")));

    Truth.assertThat(forwardOptions.indexOf("@see AlphaExtension"))
        .isLessThan(forwardOptions.indexOf("@see ZebraExtension"));
    Truth.assertThat(forwardOptions).contains("private static GlideOptions alphaOptOf0;");
    Truth.assertThat(forwardOptions).contains("private static GlideOptions zebraOptOf1;");
  }

  @Test
  public void compilation_withNoArgBeforeContextConstructor_prefersContextConstructor()
      throws IOException {
    Compilation compilation =
        javac()
            .withProcessors(new GlideAnnotationProcessor())
            .compile(
                JavaFileObjects.forSourceLines(
                    "com.bumptech.glide.test.DualCtorModule",
                    "package com.bumptech.glide.test;",
                    "import android.content.Context;",
                    "import com.bumptech.glide.annotation.GlideModule;",
                    "import com.bumptech.glide.module.AppGlideModule;",
                    "@GlideModule",
                    "public final class DualCtorModule extends AppGlideModule {",
                    "  public DualCtorModule() {}",
                    "  public DualCtorModule(Context context) {}",
                    "}"));

    assertThat(compilation).succeededWithoutWarnings();
    String generatedImpl = readGeneratedSource(compilation, glide("GeneratedAppGlideModuleImpl"));
    Truth.assertThat(generatedImpl)
        .contains("appGlideModule = new DualCtorModule(context);");
  }

  @Test
  public void compilation_withAuxiliaryPrivateAndPackageConstructorsBeforeNoArg_selectsPublicNoArg()
      throws IOException {
    Compilation compilation =
        javac()
            .withProcessors(new GlideAnnotationProcessor())
            .compile(
                JavaFileObjects.forSourceLines(
                    "com.bumptech.glide.test.AuxiliaryCtorModule",
                    "package com.bumptech.glide.test;",
                    "import android.content.Context;",
                    "import com.bumptech.glide.annotation.GlideModule;",
                    "import com.bumptech.glide.module.AppGlideModule;",
                    "@GlideModule",
                    "public final class AuxiliaryCtorModule extends AppGlideModule {",
                    "  private AuxiliaryCtorModule(String config, int flags) {}",
                    "  private AuxiliaryCtorModule(String onlyConfig) {}",
                    "  AuxiliaryCtorModule(Context packageOnlyContext) {}",
                    "  public AuxiliaryCtorModule() {}",
                    "}"));

    assertThat(compilation).succeededWithoutWarnings();
    String generatedImpl = readGeneratedSource(compilation, glide("GeneratedAppGlideModuleImpl"));
    Truth.assertThat(generatedImpl)
        .contains("appGlideModule = new AuxiliaryCtorModule();");
  }

  @Test
  public void compilation_withPrivateMultiArgBeforePublicContext_selectsPublicContext()
      throws IOException {
    Compilation compilation =
        javac()
            .withProcessors(new GlideAnnotationProcessor())
            .compile(
                JavaFileObjects.forSourceLines(
                    "com.bumptech.glide.test.PrivateAuxBeforeContextModule",
                    "package com.bumptech.glide.test;",
                    "import android.content.Context;",
                    "import com.bumptech.glide.annotation.GlideModule;",
                    "import com.bumptech.glide.module.AppGlideModule;",
                    "@GlideModule",
                    "public final class PrivateAuxBeforeContextModule extends AppGlideModule {",
                    "  private PrivateAuxBeforeContextModule(Context context, boolean flag) {}",
                    "  public PrivateAuxBeforeContextModule(Context context) {}",
                    "}"));

    assertThat(compilation).succeededWithoutWarnings();
    String generatedImpl = readGeneratedSource(compilation, glide("GeneratedAppGlideModuleImpl"));
    Truth.assertThat(generatedImpl)
        .contains("appGlideModule = new PrivateAuxBeforeContextModule(context);");
  }

  @Test
  public void compilation_withOnlyPrivateConstructor_failsWithClearMessage() {
    RuntimeException exception =
        assertThrows(
            RuntimeException.class,
            new ThrowingRunnable() {
              @Override
              public void run() {
                javac()
                    .withProcessors(new GlideAnnotationProcessor())
                    .compile(
                        JavaFileObjects.forSourceLines(
                            "com.bumptech.glide.test.PrivateOnlyModule",
                            "package com.bumptech.glide.test;",
                            "import com.bumptech.glide.annotation.GlideModule;",
                            "import com.bumptech.glide.module.AppGlideModule;",
                            "@GlideModule",
                            "public final class PrivateOnlyModule extends AppGlideModule {",
                            "  private PrivateOnlyModule() {}",
                            "}"));
              }
            });
    Truth.assertThat(exception.getCause()).isNotNull();
    Truth.assertThat(exception.getCause().getMessage())
        .contains("must be accessible and accept no parameters, or a single Context");
  }

  @Test
  public void compilation_withOnlyInvalidPublicConstructors_failsWithExpectedMessage() {
    RuntimeException tooManyParams =
        assertThrows(
            RuntimeException.class,
            new ThrowingRunnable() {
              @Override
              public void run() {
                javac()
                    .withProcessors(new GlideAnnotationProcessor())
                    .compile(
                        JavaFileObjects.forSourceLines(
                            "com.bumptech.glide.test.TwoArgOnlyModule",
                            "package com.bumptech.glide.test;",
                            "import android.content.Context;",
                            "import com.bumptech.glide.annotation.GlideModule;",
                            "import com.bumptech.glide.module.AppGlideModule;",
                            "@GlideModule",
                            "public final class TwoArgOnlyModule extends AppGlideModule {",
                            "  public TwoArgOnlyModule(Context context, boolean flag) {}",
                            "}"));
              }
            });
    Truth.assertThat(tooManyParams.getCause()).isNotNull();
    Truth.assertThat(tooManyParams.getCause().getMessage())
        .contains("accepts too many parameters, it should accept no parameters, or a single Context");

    RuntimeException wrongArgType =
        assertThrows(
            RuntimeException.class,
            new ThrowingRunnable() {
              @Override
              public void run() {
                javac()
                    .withProcessors(new GlideAnnotationProcessor())
                    .compile(
                        JavaFileObjects.forSourceLines(
                            "com.bumptech.glide.test.StringArgOnlyModule",
                            "package com.bumptech.glide.test;",
                            "import com.bumptech.glide.annotation.GlideModule;",
                            "import com.bumptech.glide.module.AppGlideModule;",
                            "@GlideModule",
                            "public final class StringArgOnlyModule extends AppGlideModule {",
                            "  public StringArgOnlyModule(String value) {}",
                            "}"));
              }
            });
    Truth.assertThat(wrongArgType.getCause()).isNotNull();
    Truth.assertThat(wrongArgType.getCause().getMessage())
        .contains("Unrecognized type: java.lang.String");
  }

  private File compileDependencyClasses(String folderName, JavaFileObject... sources)
      throws IOException {
    Compilation depCompilation = javac().compile(sources);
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
