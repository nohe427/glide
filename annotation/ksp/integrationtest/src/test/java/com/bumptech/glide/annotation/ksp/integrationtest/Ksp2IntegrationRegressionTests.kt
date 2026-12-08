package com.bumptech.glide.annotation.ksp.integrationtest

import com.bumptech.glide.annotation.ksp.test.compileSourcesOnly
import com.bumptech.glide.annotation.ksp.test.compileWithKsp
import com.google.common.truth.Truth.assertThat
import com.google.devtools.ksp.processing.Dependencies
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.processing.SymbolProcessor
import com.google.devtools.ksp.processing.SymbolProcessorProvider
import com.google.devtools.ksp.symbol.KSAnnotated
import com.tschuchort.compiletesting.KotlinCompilation.ExitCode
import com.tschuchort.compiletesting.SourceFile
import org.jetbrains.kotlin.compiler.plugin.ExperimentalCompilerApi
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
@OptIn(ExperimentalCompilerApi::class)
class Ksp2IntegrationRegressionTests {

  @Test
  fun compile_withOkHttpClasspathIndex_compiledJavaIndex_andMultipleSourceModules_ordersDeterministicallyRegardlessOfInputOrder() {
    val compiledAcmeModule =
      SourceFile.kotlin(
        "CompiledAcmeModule.kt",
        """
        package com.acme

        import com.bumptech.glide.module.LibraryGlideModule

        class CompiledAcmeModule : LibraryGlideModule()
        """,
      )
    val compiledOrgModule =
      SourceFile.kotlin(
        "CompiledOrgModule.kt",
        """
        package org.example

        import com.bumptech.glide.module.LibraryGlideModule

        class CompiledOrgModule : LibraryGlideModule()
        """,
      )
    val compiledJavaModuleIndex =
      SourceFile.java(
        "GlideIndexer_GlideModule_com_acme_CompiledAcmeModule_org_example_CompiledOrgModule.java",
        """
        package com.bumptech.glide.annotation.compiler;

        @Index(modules = {"org.example.CompiledOrgModule", "com.acme.CompiledAcmeModule"})
        public class GlideIndexer_GlideModule_com_acme_CompiledAcmeModule_org_example_CompiledOrgModule {}
        """,
      )
    val compiledJavaExtensionIndex =
      SourceFile.java(
        "GlideIndexer_GlideExtension_com_example_IntegrationExtension.java",
        """
        package com.bumptech.glide.annotation.compiler;

        @Index(extensions = {"com.example.IntegrationExtension"})
        public class GlideIndexer_GlideExtension_com_example_IntegrationExtension {}
        """,
      )

    val compiledDepResult =
      compileSourcesOnly(
        listOf(
          compiledAcmeModule,
          compiledOrgModule,
          compiledJavaModuleIndex,
          compiledJavaExtensionIndex,
        )
      )
    assertThat(compiledDepResult.exitCode).isEqualTo(ExitCode.OK)

    val defaultPkgModule =
      SourceFile.kotlin(
        "ZetaDefaultModule.kt",
        """
        import com.bumptech.glide.annotation.GlideModule
        import com.bumptech.glide.module.LibraryGlideModule

        @GlideModule class ZetaDefaultModule : LibraryGlideModule()
        """,
      )
    val alphaPkgModule =
      SourceFile.kotlin(
        "AlphaPkgModule.kt",
        """
        package a.pkg

        import com.bumptech.glide.annotation.GlideModule
        import com.bumptech.glide.module.LibraryGlideModule

        @GlideModule class AlphaPkgModule : LibraryGlideModule()
        """,
      )
    val glideIntegrationAlphaModule =
      SourceFile.kotlin(
        "AlphaGlideIntegrationModule.kt",
        """
        package com.bumptech.glide.integration.a

        import com.bumptech.glide.annotation.GlideModule
        import com.bumptech.glide.module.LibraryGlideModule

        @GlideModule class AlphaGlideIntegrationModule : LibraryGlideModule()
        """,
      )
    val glideIntegrationZetaModule =
      SourceFile.kotlin(
        "ZetaGlideIntegrationModule.kt",
        """
        package com.bumptech.glide.integration.z

        import com.bumptech.glide.annotation.GlideModule
        import com.bumptech.glide.module.LibraryGlideModule

        @GlideModule class ZetaGlideIntegrationModule : LibraryGlideModule()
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
      listOf(
        defaultPkgModule,
        alphaPkgModule,
        glideIntegrationAlphaModule,
        glideIntegrationZetaModule,
        appModule,
      )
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

    val zetaDefaultIdx = forwardGenerated.indexOf("ZetaDefaultModule().registerComponents")
    val alphaPkgIdx = forwardGenerated.indexOf("AlphaPkgModule().registerComponents")
    val acmeIdx = forwardGenerated.indexOf("CompiledAcmeModule().registerComponents")
    val glideAlphaIdx =
      forwardGenerated.indexOf("AlphaGlideIntegrationModule().registerComponents")
    val okhttpIdx = forwardGenerated.indexOf("OkHttpLibraryGlideModule().registerComponents")
    val glideZetaIdx = forwardGenerated.indexOf("ZetaGlideIntegrationModule().registerComponents")
    val orgIdx = forwardGenerated.indexOf("CompiledOrgModule().registerComponents")
    val appIdx = forwardGenerated.indexOf("appGlideModule.registerComponents")

    assertThat(zetaDefaultIdx).isGreaterThan(-1)
    assertThat(alphaPkgIdx).isGreaterThan(zetaDefaultIdx)
    assertThat(acmeIdx).isGreaterThan(alphaPkgIdx)
    assertThat(glideAlphaIdx).isGreaterThan(acmeIdx)
    assertThat(okhttpIdx).isGreaterThan(glideAlphaIdx)
    assertThat(glideZetaIdx).isGreaterThan(okhttpIdx)
    assertThat(orgIdx).isGreaterThan(glideZetaIdx)
    assertThat(appIdx).isGreaterThan(orgIdx)
  }

  @Test
  fun compile_withOkHttpClasspathIndexDeferredLibraryAndTypeAlias_includesAllInOrder() {
    val baseGeneratorProvider = singleRoundBaseGenerator()
    val deferredLib =
      SourceFile.kotlin(
        "DeferredAliasLib.kt",
        """
        package com.alpha

        import com.bumptech.glide.annotation.GlideModule
        import com.example.gen.GeneratedBaseAlias

        @GlideModule class DeferredAliasLib : GeneratedBaseAlias()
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
        sourceFiles = listOf(appModule, deferredLib),
        additionalSymbolProcessorProviders = listOf(baseGeneratorProvider),
      )

    assertThat(result.exitCode).isEqualTo(ExitCode.OK)
    assertThat(result.messages).doesNotContainMatch("[we]: \\[ksp] .*")
    val generated = result.generatedAppGlideModuleContents()
    val deferredIdx = generated.indexOf("DeferredAliasLib().registerComponents")
    val okhttpIdx = generated.indexOf("OkHttpLibraryGlideModule().registerComponents")
    assertThat(deferredIdx).isGreaterThan(-1)
    assertThat(okhttpIdx).isGreaterThan(deferredIdx)
  }

  private fun singleRoundBaseGenerator(): SymbolProcessorProvider =
    SymbolProcessorProvider { env ->
      object : SymbolProcessor {
        private var generated = false

        override fun process(resolver: Resolver): List<KSAnnotated> {
          if (!generated) {
            generated = true
            env.codeGenerator
              .createNewFile(Dependencies.ALL_FILES, "com.example.gen", "GeneratedBaseLib")
              .writer()
              .use {
                it.write(
                  """
                  package com.example.gen

                  import com.bumptech.glide.module.LibraryGlideModule

                  open class GeneratedBaseLib : LibraryGlideModule()
                  typealias GeneratedBaseAlias = GeneratedBaseLib
                  """
                    .trimIndent()
                )
              }
          }
          return emptyList()
        }
      }
    }
}
