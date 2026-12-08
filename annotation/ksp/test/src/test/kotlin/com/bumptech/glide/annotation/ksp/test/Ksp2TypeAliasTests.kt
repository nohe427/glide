package com.bumptech.glide.annotation.ksp.test

import com.google.common.truth.Truth.assertThat
import com.tschuchort.compiletesting.KotlinCompilation.ExitCode
import com.tschuchort.compiletesting.SourceFile
import org.jetbrains.kotlin.compiler.plugin.ExperimentalCompilerApi
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
@OptIn(ExperimentalCompilerApi::class)
class Ksp2TypeAliasTests {

  @Test
  fun compile_withTypeAliasSuperTypesContextConstructorAndExcludes_succeeds() {
    val aliases = aliasDeclarationsSource()
    val includedLib =
      kotlinSource(
        "IncludedLib.kt",
        "@GlideModule class IncludedLib : ChainedLibAlias()",
        "com.aliases.ChainedLibAlias",
      )
    val excludedLib =
      kotlinSource(
        "ExcludedLib.kt",
        "@GlideModule class ExcludedLib : BaseLibAlias()",
        "com.aliases.BaseLibAlias",
      )
    val appModule =
      SourceFile.kotlin(
        "AppModule.kt",
        """
        package com.example

        import com.aliases.ChainedAppAlias
        import com.aliases.ChainedContextAlias
        import com.aliases.ExcludedAlias
        import com.bumptech.glide.annotation.Excludes
        import com.bumptech.glide.annotation.GlideModule

        @GlideModule
        @Excludes(ExcludedAlias::class)
        class AppModule(context: ChainedContextAlias) : ChainedAppAlias()
        """,
      )

    val result = compileWithKsp(listOf(aliases, includedLib, excludedLib, appModule))

    assertThat(result.exitCode).isEqualTo(ExitCode.OK)
    assertThat(result.messages).doesNotContainMatch("[we]: \\[ksp] .*")
    val generated = result.generatedAppGlideModuleContents()
    assertThat(generated).contains("appGlideModule = AppModule(context)")
    assertThat(generated).contains("IncludedLib().registerComponents(context, glide, registry)")
    assertThat(generated).doesNotContain("ExcludedLib")
  }

  private fun aliasDeclarationsSource(): SourceFile =
    SourceFile.kotlin(
      "ModuleAliases.kt",
      """
      package com.aliases

      import android.content.Context
      import com.bumptech.glide.module.AppGlideModule
      import com.bumptech.glide.module.LibraryGlideModule
      import com.example.ExcludedLib

      typealias BaseLibAlias = LibraryGlideModule
      typealias ChainedLibAlias = BaseLibAlias
      typealias BaseAppAlias = AppGlideModule
      typealias ChainedAppAlias = BaseAppAlias
      typealias ContextAlias = Context
      typealias ChainedContextAlias = ContextAlias
      typealias ExcludedAlias = ExcludedLib
      """,
    )

  private fun kotlinSource(name: String, body: String, importName: String): SourceFile =
    SourceFile.kotlin(
      name,
      """
      package com.example

      import $importName
      import com.bumptech.glide.annotation.GlideModule

      $body
      """,
    )
}
