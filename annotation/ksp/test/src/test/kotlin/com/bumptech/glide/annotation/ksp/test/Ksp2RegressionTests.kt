package com.bumptech.glide.annotation.ksp.test

import com.bumptech.glide.annotation.ksp.GlideSymbolProcessorConstants
import com.google.common.truth.Truth.assertThat
import com.google.devtools.ksp.processing.Dependencies
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.processing.SymbolProcessor
import com.google.devtools.ksp.processing.SymbolProcessorEnvironment
import com.google.devtools.ksp.processing.SymbolProcessorProvider
import com.google.devtools.ksp.symbol.KSAnnotated
import com.tschuchort.compiletesting.KotlinCompilation.ExitCode
import com.tschuchort.compiletesting.SourceFile
import java.io.File
import org.jetbrains.kotlin.compiler.plugin.ExperimentalCompilerApi
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
@OptIn(ExperimentalCompilerApi::class)
class Ksp2RegressionTests {

  @Test
  fun compile_withJavaCompilerIndexExtensionsOnlyInSource_generatesAppGlideModuleCleanly() {
    val extensionIndexSource =
      SourceFile.java(
        "GlideIndexer_GlideExtension_com_example_SomeExtension.java",
        """
        package com.bumptech.glide.annotation.compiler;

        @Index(extensions = {"com.example.SomeExtension"})
        public class GlideIndexer_GlideExtension_com_example_SomeExtension {}
        """,
      )
    val appModuleSource =
      SourceFile.kotlin(
        "AppModule.kt",
        """
        import com.bumptech.glide.annotation.GlideModule
        import com.bumptech.glide.module.AppGlideModule

        @GlideModule class AppModule : AppGlideModule()
        """,
      )

    val result = compileWithKsp(listOf(extensionIndexSource, appModuleSource))

    assertThat(result.exitCode).isEqualTo(ExitCode.OK)
    assertThat(result.messages).doesNotContainMatch("[we]: \\[ksp] .*")
    assertThat(result.generatedAppGlideModuleContents())
      .hasSourceEqualTo(CommonSources.simpleAppGlideModule)
  }

  @Test
  fun compile_withCompiledJavaCompilerIndexExtensionsOnlyOnClasspath_generatesAppGlideModuleCleanly() {
    val extensionIndexArray =
      SourceFile.java(
        "GlideIndexer_GlideExtension_com_example_SomeExtension.java",
        """
        package com.bumptech.glide.annotation.compiler;

        @Index(extensions = {"com.example.SomeExtension"})
        public class GlideIndexer_GlideExtension_com_example_SomeExtension {}
        """,
      )
    val extensionIndexSingle =
      SourceFile.java(
        "GlideIndexer_GlideExtension_com_example_SingleExtension.java",
        """
        package com.bumptech.glide.annotation.compiler;

        @Index(extensions = "com.example.SingleExtension")
        public class GlideIndexer_GlideExtension_com_example_SingleExtension {}
        """,
      )

    val compiledIndexResult =
      compileSourcesOnly(listOf(extensionIndexArray, extensionIndexSingle))
    assertThat(compiledIndexResult.exitCode).isEqualTo(ExitCode.OK)
    assertThat(
        File(
            compiledIndexResult.outputDirectory,
            "com/bumptech/glide/annotation/compiler/" +
              "GlideIndexer_GlideExtension_com_example_SomeExtension.class",
          )
          .isFile
      )
      .isTrue()

    val appModuleSource =
      SourceFile.kotlin(
        "AppModule.kt",
        """
        import com.bumptech.glide.annotation.GlideModule
        import com.bumptech.glide.module.AppGlideModule

        @GlideModule class AppModule : AppGlideModule()
        """,
      )

    val result =
      compileWithKsp(
        sourceFiles = listOf(appModuleSource),
        additionalClasspaths = listOf(compiledIndexResult.outputDirectory),
      )

    assertThat(result.exitCode).isEqualTo(ExitCode.OK)
    assertThat(result.messages).doesNotContainMatch("[we]: \\[ksp] .*")
    assertThat(result.generatedAppGlideModuleContents())
      .hasSourceEqualTo(CommonSources.simpleAppGlideModule)
  }

  @Test
  fun compile_withMultiIndexClasspathAndSourceLibraryModules_ordersDeterministicallyInAsciiOrder() {
    val compiledLibraryModule =
      SourceFile.kotlin(
        "ClasspathMidModule.kt",
        """
        package com.example

        import com.bumptech.glide.module.LibraryGlideModule

        class ClasspathMidModule : LibraryGlideModule()
        """,
      )
    val compiledJavaIndex =
      SourceFile.java(
        "GlideIndexer_GlideModule_com_example_ClasspathMidModule.java",
        """
        package com.bumptech.glide.annotation.compiler;

        @Index(modules = {"com.example.ClasspathMidModule"})
        public class GlideIndexer_GlideModule_com_example_ClasspathMidModule {}
        """,
      )
    val compiledDepResult = compileSourcesOnly(listOf(compiledLibraryModule, compiledJavaIndex))
    assertThat(compiledDepResult.exitCode).isEqualTo(ExitCode.OK)

    val zetaDefaultModule =
      SourceFile.kotlin(
        "ZetaDefaultModule.kt",
        """
        import com.bumptech.glide.annotation.GlideModule
        import com.bumptech.glide.module.LibraryGlideModule

        @GlideModule class ZetaDefaultModule : LibraryGlideModule()
        """,
      )
    val alphaPackageModule =
      SourceFile.kotlin(
        "AlphaPackageModule.kt",
        """
        package a.pkg

        import com.bumptech.glide.annotation.GlideModule
        import com.bumptech.glide.module.LibraryGlideModule

        @GlideModule class AlphaPackageModule : LibraryGlideModule()
        """,
      )
    val omegaPackageModule =
      SourceFile.kotlin(
        "OmegaPackageModule.kt",
        """
        package z.pkg

        import com.bumptech.glide.annotation.GlideModule
        import com.bumptech.glide.module.LibraryGlideModule

        @GlideModule class OmegaPackageModule : LibraryGlideModule()
        """,
      )
    val appModule =
      SourceFile.kotlin(
        "AppModule.kt",
        """
        import com.bumptech.glide.annotation.GlideModule
        import com.bumptech.glide.module.AppGlideModule

        @GlideModule class AppModule : AppGlideModule()
        """,
      )

    val forwardSources =
      listOf(zetaDefaultModule, alphaPackageModule, omegaPackageModule, appModule)
    val reversedSources = forwardSources.reversed()

    val forwardResult =
      compileWithKsp(
        sourceFiles = forwardSources,
        additionalClasspaths = listOf(compiledDepResult.outputDirectory),
      )
    val reversedResult =
      compileWithKsp(
        sourceFiles = reversedSources,
        additionalClasspaths = listOf(compiledDepResult.outputDirectory),
      )

    assertThat(forwardResult.exitCode).isEqualTo(ExitCode.OK)
    assertThat(reversedResult.exitCode).isEqualTo(ExitCode.OK)
    assertThat(forwardResult.messages).doesNotContainMatch("[we]: \\[ksp] .*")
    assertThat(reversedResult.messages).doesNotContainMatch("[we]: \\[ksp] .*")

    val forwardGenerated = forwardResult.generatedAppGlideModuleContents()
    val reversedGenerated = reversedResult.generatedAppGlideModuleContents()
    assertThat(forwardGenerated).isEqualTo(reversedGenerated)

    val zetaIdx = forwardGenerated.indexOf("ZetaDefaultModule().registerComponents")
    val alphaIdx = forwardGenerated.indexOf("AlphaPackageModule().registerComponents")
    val classpathIdx = forwardGenerated.indexOf("ClasspathMidModule().registerComponents")
    val omegaIdx = forwardGenerated.indexOf("OmegaPackageModule().registerComponents")
    val appIdx = forwardGenerated.indexOf("appGlideModule.registerComponents")

    assertThat(zetaIdx).isGreaterThan(-1)
    assertThat(alphaIdx).isGreaterThan(zetaIdx)
    assertThat(classpathIdx).isGreaterThan(alphaIdx)
    assertThat(omegaIdx).isGreaterThan(classpathIdx)
    assertThat(appIdx).isGreaterThan(omegaIdx)
  }

  @Test
  fun compile_withUnresolvedSupertypeOnGlideModule_failsCleanlyWithoutNpeOrStackOverflow() {
    val kotlinBrokenModule =
      SourceFile.kotlin(
        "BrokenModule.kt",
        """
        import com.bumptech.glide.annotation.GlideModule

        @GlideModule class BrokenModule : MissingBaseGlideModule()
        """,
      )

    val kotlinResult = compileWithKsp(listOf(kotlinBrokenModule))
    assertThat(kotlinResult.exitCode).isEqualTo(ExitCode.COMPILATION_ERROR)
    assertThat(kotlinResult.messages).contains("MissingBaseGlideModule")
    assertThat(kotlinResult.messages).doesNotContain("NullPointerException")
    assertThat(kotlinResult.messages).doesNotContain("StackOverflowError")

    val javaBrokenModule =
      SourceFile.java(
        "BrokenModule.java",
        """
        import com.bumptech.glide.annotation.GlideModule;

        @GlideModule
        public class BrokenModule extends MissingBaseGlideModule {}
        """,
      )

    val javaResult = compileWithKsp(listOf(javaBrokenModule))
    assertThat(javaResult.exitCode).isEqualTo(ExitCode.COMPILATION_ERROR)
    assertThat(javaResult.messages).contains("MissingBaseGlideModule")
    assertThat(javaResult.messages).doesNotContain("NullPointerException")
    assertThat(javaResult.messages).doesNotContain("StackOverflowError")
  }

  @Test
  fun compile_withNonGlideSupertypeOnGlideModule_failsWithExpectedErrorMessage() {
    val kotlinModule =
      SourceFile.kotlin(
        "NonGlideModule.kt",
        """
        import com.bumptech.glide.annotation.GlideModule

        open class UnrelatedBase

        @GlideModule class NonGlideModule : UnrelatedBase()
        """,
      )

    val result = compileWithKsp(listOf(kotlinModule))
    assertThat(result.exitCode).isEqualTo(ExitCode.COMPILATION_ERROR)
    assertThat(result.messages)
      .containsMatch(GlideSymbolProcessorConstants.INVALID_ANNOTATED_CLASS.format(".*/NonGlideModule.*"))
    assertThat(result.messages).doesNotContain("NullPointerException")
    assertThat(result.messages).doesNotContain("StackOverflowError")
  }

  @Test
  fun compile_withCyclicSupertypeOnGlideModule_failsCleanlyWithoutStackOverflow() {
    val cyclicModules =
      SourceFile.kotlin(
        "CyclicModules.kt",
        """
        import com.bumptech.glide.annotation.GlideModule

        @GlideModule open class CycleA : CycleB()
        open class CycleB : CycleA()
        """,
      )

    val result = compileWithKsp(listOf(cyclicModules))
    assertThat(result.exitCode).isEqualTo(ExitCode.COMPILATION_ERROR)
    assertThat(result.messages).doesNotContain("NullPointerException")
    assertThat(result.messages).doesNotContain("StackOverflowError")
  }

  @Test
  fun compile_withMultiRoundDeferredSupertypeResolution_generatesAppGlideModuleAcrossRounds() {
    val baseGeneratorProvider = SymbolProcessorProvider { env ->
      object : SymbolProcessor {
        private var generated = false

        override fun process(resolver: Resolver): List<KSAnnotated> {
          if (!generated) {
            generated = true
            env.codeGenerator
              .createNewFile(Dependencies.ALL_FILES, "com.example.generated", "GeneratedBases")
              .writer()
              .use {
                it.write(
                  """
                  package com.example.generated

                  import com.bumptech.glide.module.AppGlideModule
                  import com.bumptech.glide.module.LibraryGlideModule

                  open class GeneratedBaseLib : LibraryGlideModule()
                  open class GeneratedBaseApp : AppGlideModule()
                  """
                    .trimIndent()
                )
              }
          }
          return emptyList()
        }
      }
    }

    val deferredLib =
      SourceFile.kotlin(
        "DeferredLibraryModule.kt",
        """
        import com.bumptech.glide.annotation.GlideModule
        import com.example.generated.GeneratedBaseLib

        @GlideModule class DeferredLibraryModule : GeneratedBaseLib()
        """,
      )
    val deferredApp =
      SourceFile.kotlin(
        "AppModule.kt",
        """
        import com.bumptech.glide.annotation.GlideModule
        import com.example.generated.GeneratedBaseApp

        @GlideModule class AppModule : GeneratedBaseApp()
        """,
      )

    val result =
      compileWithKsp(
        sourceFiles = listOf(deferredLib, deferredApp),
        additionalSymbolProcessorProviders = listOf(baseGeneratorProvider),
      )

    assertThat(result.exitCode).isEqualTo(ExitCode.OK)
    assertThat(result.messages).doesNotContainMatch("[we]: \\[ksp] .*")
    val generated = result.generatedAppGlideModuleContents()
    assertThat(generated).contains("DeferredLibraryModule().registerComponents(context, glide, registry)")
    assertThat(generated).contains("appGlideModule = AppModule()")
  }

  @Test
  fun compile_withLibraryGlideModuleGeneratedAfterAppGlideModule_failsWithGuardError() {
    val lateLibGeneratorProvider = SymbolProcessorProvider { env ->
      object : SymbolProcessor {
        private var generated = false

        override fun process(resolver: Resolver): List<KSAnnotated> {
          if (!generated) {
            generated = true
            env.codeGenerator
              .createNewFile(Dependencies.ALL_FILES, "com.example.late", "LateLibraryModule")
              .writer()
              .use {
                it.write(
                  """
                  package com.example.late

                  import com.bumptech.glide.annotation.GlideModule
                  import com.bumptech.glide.module.LibraryGlideModule

                  @GlideModule class LateLibraryModule : LibraryGlideModule()
                  """
                    .trimIndent()
                )
              }
          }
          return emptyList()
        }
      }
    }

    val appModule =
      SourceFile.kotlin(
        "AppModule.kt",
        """
        import com.bumptech.glide.annotation.GlideModule
        import com.bumptech.glide.module.AppGlideModule

        @GlideModule class AppModule : AppGlideModule()
        """,
      )

    val result =
      compileWithKsp(
        sourceFiles = listOf(appModule),
        additionalSymbolProcessorProviders = listOf(lateLibGeneratorProvider),
      )

    assertThat(result.exitCode).isEqualTo(ExitCode.COMPILATION_ERROR)
    assertThat(result.messages).contains("LibraryGlideModules after processing the AppGlideModule")
    assertThat(result.messages).doesNotContain("NullPointerException")
    assertThat(result.messages).doesNotContain("StackOverflowError")
  }

  @Test
  fun compile_withValidAppModuleAndDeferredLibraryModule_defersAppModuleAndGeneratesBoth() {
    val baseGeneratorProvider = singleRoundKotlinGenerator(
      packageName = "com.example.generated",
      fileName = "GeneratedBaseLib",
      content = """
        package com.example.generated

        import com.bumptech.glide.module.LibraryGlideModule

        open class GeneratedBaseLib : LibraryGlideModule()
      """,
    )
    val appModule =
      SourceFile.kotlin(
        "AppModule.kt",
        """
        import com.bumptech.glide.annotation.GlideModule
        import com.bumptech.glide.module.AppGlideModule

        @GlideModule class AppModule : AppGlideModule()
        """,
      )
    val deferredLib =
      SourceFile.kotlin(
        "DeferredLibraryModule.kt",
        """
        import com.bumptech.glide.annotation.GlideModule
        import com.example.generated.GeneratedBaseLib

        @GlideModule class DeferredLibraryModule : GeneratedBaseLib()
        """,
      )

    val result =
      compileWithKsp(
        sourceFiles = listOf(appModule, deferredLib),
        additionalSymbolProcessorProviders = listOf(baseGeneratorProvider),
      )

    assertThat(result.exitCode).isEqualTo(ExitCode.OK)
    assertThat(result.messages).doesNotContainMatch("[we]: \\[ksp] .*")
    val generated = result.generatedAppGlideModuleContents()
    assertThat(generated)
      .contains("DeferredLibraryModule().registerComponents(context, glide, registry)")
    assertThat(generated).contains("appGlideModule = AppModule()")
  }

  @Test
  fun compile_withSecondAppModuleGeneratedInLaterRound_failsWithSingleAppModuleError() {
    val secondAppGeneratorProvider = singleRoundKotlinGenerator(
      packageName = "com.example.late",
      fileName = "LateAppModule",
      content = """
        package com.example.late

        import com.bumptech.glide.annotation.GlideModule
        import com.bumptech.glide.module.AppGlideModule

        @GlideModule class LateAppModule : AppGlideModule()
      """,
    )
    val appModule =
      SourceFile.kotlin(
        "AppModule.kt",
        """
        import com.bumptech.glide.annotation.GlideModule
        import com.bumptech.glide.module.AppGlideModule

        @GlideModule class AppModule : AppGlideModule()
        """,
      )

    val result =
      compileWithKsp(
        sourceFiles = listOf(appModule),
        additionalSymbolProcessorProviders = listOf(secondAppGeneratorProvider),
      )

    assertThat(result.exitCode).isEqualTo(ExitCode.COMPILATION_ERROR)
    assertThat(result.messages).contains("You can have at most one AppGlideModule, but found:")
    assertThat(result.messages).doesNotContain("FileAlreadyExistsException")
  }

  @Test
  fun compile_withDeferredAppAndPkgPrivateJavaLibsInGlidePkg_succeeds() {
    val baseGenerator = deferredBaseAppGenerator()
    val appModule = deferredAppSource()
    val pkgPrivateClassLib =
      pkgPrivateJavaLibSource("PkgPrivateLib", "com.bumptech.glide", publicClass = false)
    val pkgPrivateCtorLib =
      pkgPrivateJavaLibSource("PkgPrivateCtorLib", "com.bumptech.glide", publicClass = true)

    val result =
      compileWithKsp(
        sourceFiles = listOf(appModule, pkgPrivateClassLib, pkgPrivateCtorLib),
        additionalSymbolProcessorProviders = listOf(baseGenerator),
      )

    assertThat(result.exitCode).isEqualTo(ExitCode.OK)
    assertThat(result.messages).doesNotContainMatch("[we]: \\[ksp] .*")
    val generated = result.generatedAppGlideModuleContents()
    assertThat(generated)
      .contains("PkgPrivateCtorLib().registerComponents(context, glide, registry)")
    assertThat(generated)
      .contains("PkgPrivateLib().registerComponents(context, glide, registry)")
    assertThat(generated).contains("appGlideModule = AppModule()")
  }

  @Test
  fun compile_withDeferredLibAndPkgPrivateJavaLibInGlidePkgWithoutApp_fails() {
    val baseGenerator = deferredBaseLibGenerator()
    val deferredLib = deferredLibSource()
    val pkgPrivateClassLib =
      pkgPrivateJavaLibSource("PkgPrivateLib", "com.bumptech.glide", publicClass = false)

    val result =
      compileWithKsp(
        sourceFiles = listOf(deferredLib, pkgPrivateClassLib),
        additionalSymbolProcessorProviders = listOf(baseGenerator),
      )

    assertThat(result.exitCode).isEqualTo(ExitCode.COMPILATION_ERROR)
    assertThat(result.messages).contains("package-private")
  }

  @Test
  fun compile_withDeferredLibAndPkgPrivateCtorInGlidePkgWithoutApp_fails() {
    val baseGenerator = deferredBaseLibGenerator()
    val deferredLib = deferredLibSource()
    val pkgPrivateCtorLib =
      pkgPrivateJavaLibSource("PkgPrivateCtorLib", "com.bumptech.glide", publicClass = true)

    val result =
      compileWithKsp(
        sourceFiles = listOf(deferredLib, pkgPrivateCtorLib),
        additionalSymbolProcessorProviders = listOf(baseGenerator),
      )

    assertThat(result.exitCode).isEqualTo(ExitCode.COMPILATION_ERROR)
    assertThat(result.messages).contains("zero-argument constructor")
  }

  @Test
  fun compile_withDeferredAppAndPkgPrivateJavaLibOutsideGlidePkg_fails() {
    val baseGenerator = deferredBaseAppGenerator()
    val appModule = deferredAppSource()
    val outsidePkgLib =
      pkgPrivateJavaLibSource("PkgPrivateLib", "com.example", publicClass = false)

    val result =
      compileWithKsp(
        sourceFiles = listOf(appModule, outsidePkgLib),
        additionalSymbolProcessorProviders = listOf(baseGenerator),
      )

    assertThat(result.exitCode).isEqualTo(ExitCode.COMPILATION_ERROR)
    assertThat(result.messages).contains("package-private")
  }

  private fun deferredBaseAppGenerator(): SymbolProcessorProvider =
    singleRoundKotlinGenerator(
      packageName = "com.example.generated",
      fileName = "GeneratedBaseApp",
      content =
        """
        package com.example.generated

        import com.bumptech.glide.module.AppGlideModule

        open class GeneratedBaseApp : AppGlideModule()
        """,
    )

  private fun deferredAppSource(): SourceFile =
    SourceFile.kotlin(
      "AppModule.kt",
      """
      import com.bumptech.glide.annotation.GlideModule
      import com.example.generated.GeneratedBaseApp

      @GlideModule class AppModule : GeneratedBaseApp()
      """,
    )

  private fun deferredBaseLibGenerator(): SymbolProcessorProvider =
    singleRoundKotlinGenerator(
      packageName = "com.example.generated",
      fileName = "GeneratedBaseLib",
      content =
        """
        package com.example.generated

        import com.bumptech.glide.module.LibraryGlideModule

        open class GeneratedBaseLib : LibraryGlideModule()
        """,
    )

  private fun deferredLibSource(): SourceFile =
    SourceFile.kotlin(
      "DeferredLib.kt",
      """
      import com.bumptech.glide.annotation.GlideModule
      import com.example.generated.GeneratedBaseLib

      @GlideModule class DeferredLib : GeneratedBaseLib()
      """,
    )

  private fun pkgPrivateJavaLibSource(
    name: String,
    pkg: String,
    publicClass: Boolean,
  ): SourceFile {
    val visibility = if (publicClass) "public " else ""
    val body = if (publicClass) "{\n  $name() {}\n}" else "{}"
    return SourceFile.java(
      "$name.java",
      """
      package $pkg;

      import com.bumptech.glide.annotation.GlideModule;
      import com.bumptech.glide.module.LibraryGlideModule;

      @GlideModule
      ${visibility}class $name extends LibraryGlideModule $body
      """,
    )
  }

  private fun singleRoundKotlinGenerator(
    packageName: String,
    fileName: String,
    content: String,
  ): SymbolProcessorProvider = SymbolProcessorProvider { env ->
    object : SymbolProcessor {
      private var generated = false

      override fun process(resolver: Resolver): List<KSAnnotated> {
        if (!generated) {
          generated = true
          env.codeGenerator.createNewFile(Dependencies.ALL_FILES, packageName, fileName).writer()
            .use { it.write(content.trimIndent()) }
        }
        return emptyList()
      }
    }
  }
}
