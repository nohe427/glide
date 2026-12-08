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
class Ksp2ModuleValidationTests {

  @Test
  fun compile_withObjectModules_failsWithValidationError() {
    val objLib =
      SourceFile.kotlin(
        "ObjLib.kt",
        """
        import com.bumptech.glide.annotation.GlideModule
        import com.bumptech.glide.module.LibraryGlideModule

        @GlideModule object ObjLib : LibraryGlideModule()
        """,
      )
    val objApp =
      SourceFile.kotlin(
        "ObjApp.kt",
        """
        import com.bumptech.glide.annotation.GlideModule
        import com.bumptech.glide.module.AppGlideModule

        @GlideModule object ObjApp : AppGlideModule()
        """,
      )

    for (source in listOf(objLib, objApp)) {
      val result = compileWithKsp(listOf(source))
      assertThat(result.exitCode).isEqualTo(ExitCode.COMPILATION_ERROR)
      assertThat(result.messages).contains("concrete, non-inner class")
    }
  }

  @Test
  fun compile_withAbstractAndSealedLibraryModules_failsWithValidationError() {
    val abstractLib =
      SourceFile.kotlin(
        "AbstractLib.kt",
        """
        import com.bumptech.glide.annotation.GlideModule
        import com.bumptech.glide.module.LibraryGlideModule

        @GlideModule abstract class AbstractLib : LibraryGlideModule()
        """,
      )
    val sealedLib =
      SourceFile.kotlin(
        "SealedLib.kt",
        """
        import com.bumptech.glide.annotation.GlideModule
        import com.bumptech.glide.module.LibraryGlideModule

        @GlideModule sealed class SealedLib : LibraryGlideModule()
        """,
      )

    for (source in listOf(abstractLib, sealedLib)) {
      val result = compileWithKsp(listOf(source))
      assertThat(result.exitCode).isEqualTo(ExitCode.COMPILATION_ERROR)
      assertThat(result.messages).contains("concrete, non-inner class")
    }
  }

  @Test
  fun compile_withInnerLibraryModule_failsWithValidationError() {
    val innerLib =
      SourceFile.kotlin(
        "Outer.kt",
        """
        import com.bumptech.glide.annotation.GlideModule
        import com.bumptech.glide.module.LibraryGlideModule

        class Outer {
          @GlideModule inner class InnerLib : LibraryGlideModule()
        }
        """,
      )

    val result = compileWithKsp(listOf(innerLib))
    assertThat(result.exitCode).isEqualTo(ExitCode.COMPILATION_ERROR)
    assertThat(result.messages).contains("inner class")
  }

  @Test
  fun compile_withPrivateVisibilityModules_failsWithValidationError() {
    val privateLib =
      SourceFile.kotlin(
        "PrivateLib.kt",
        """
        import com.bumptech.glide.annotation.GlideModule
        import com.bumptech.glide.module.LibraryGlideModule

        @GlideModule private class PrivateLib : LibraryGlideModule()
        """,
      )
    val privateApp =
      SourceFile.kotlin(
        "PrivateApp.kt",
        """
        import com.bumptech.glide.annotation.GlideModule
        import com.bumptech.glide.module.AppGlideModule

        @GlideModule private class PrivateApp : AppGlideModule()
        """,
      )
    val privateOuter =
      SourceFile.kotlin(
        "PrivateOuter.kt",
        """
        import com.bumptech.glide.annotation.GlideModule
        import com.bumptech.glide.module.LibraryGlideModule

        private class PrivateOuter {
          @GlideModule class NestedLib : LibraryGlideModule()
        }
        """,
      )

    for (source in listOf(privateLib, privateApp, privateOuter)) {
      val result = compileWithKsp(listOf(source))
      assertThat(result.exitCode).isEqualTo(ExitCode.COMPILATION_ERROR)
      assertThat(result.messages).contains("private")
    }
  }

  @Test
  fun compile_withInaccessibleOrInvalidConstructors_failsWithValidationError() {
    val privateCtorLib =
      SourceFile.kotlin(
        "PrivateCtorLib.kt",
        """
        import com.bumptech.glide.annotation.GlideModule
        import com.bumptech.glide.module.LibraryGlideModule

        @GlideModule class PrivateCtorLib private constructor() : LibraryGlideModule()
        """,
      )
    val argCtorLib =
      SourceFile.kotlin(
        "ArgCtorLib.kt",
        """
        import com.bumptech.glide.annotation.GlideModule
        import com.bumptech.glide.module.LibraryGlideModule

        @GlideModule class ArgCtorLib(val x: Int) : LibraryGlideModule()
        """,
      )
    val privateCtorApp =
      SourceFile.kotlin(
        "PrivateCtorApp.kt",
        """
        import com.bumptech.glide.annotation.GlideModule
        import com.bumptech.glide.module.AppGlideModule

        @GlideModule class PrivateCtorApp private constructor() : AppGlideModule()
        """,
      )

    for (source in listOf(privateCtorLib, argCtorLib, privateCtorApp)) {
      val result = compileWithKsp(listOf(source))
      assertThat(result.exitCode).isEqualTo(ExitCode.COMPILATION_ERROR)
      assertThat(result.messages).contains("constructor")
    }
  }

  @Test
  fun compile_withJavaPackagePrivateModuleAndConstructor_failsWithValidationError() {
    val pkgPrivateClass =
      SourceFile.java(
        "PkgPrivateLib.java",
        """
        package com.example;

        import com.bumptech.glide.annotation.GlideModule;
        import com.bumptech.glide.module.LibraryGlideModule;

        @GlideModule class PkgPrivateLib extends LibraryGlideModule {}
        """,
      )
    val pkgPrivateCtor =
      SourceFile.java(
        "PkgPrivateCtorLib.java",
        """
        package com.example;

        import com.bumptech.glide.annotation.GlideModule;
        import com.bumptech.glide.module.LibraryGlideModule;

        @GlideModule public class PkgPrivateCtorLib extends LibraryGlideModule {
          PkgPrivateCtorLib() {}
        }
        """,
      )

    val classResult = compileWithKsp(listOf(pkgPrivateClass))
    assertThat(classResult.exitCode).isEqualTo(ExitCode.COMPILATION_ERROR)
    assertThat(classResult.messages).contains("package-private")

    val ctorResult = compileWithKsp(listOf(pkgPrivateCtor))
    assertThat(ctorResult.exitCode).isEqualTo(ExitCode.COMPILATION_ERROR)
    assertThat(ctorResult.messages).contains("constructor")
  }

  @Test
  fun compile_withInternalLibraryModuleWithoutAppModule_failsWithValidationError() {
    val internalLib =
      SourceFile.kotlin(
        "InternalLib.kt",
        """
        import com.bumptech.glide.annotation.GlideModule
        import com.bumptech.glide.module.LibraryGlideModule

        @GlideModule internal class InternalLib : LibraryGlideModule()
        """,
      )

    val result = compileWithKsp(listOf(internalLib))
    assertThat(result.exitCode).isEqualTo(ExitCode.COMPILATION_ERROR)
    assertThat(result.messages).contains("internal")
  }

  @Test
  fun compile_withCrossModuleInternalLibraryOnClasspath_failsWithValidationError() {
    val compiledInternalLib =
      SourceFile.kotlin(
        "DepInternalLib.kt",
        """
        package com.dep

        import com.bumptech.glide.module.LibraryGlideModule

        internal class DepInternalLib : LibraryGlideModule()
        """,
      )
    val compiledIndex =
      SourceFile.java(
        "GlideIndexer_GlideModule_com_dep_DepInternalLib.java",
        """
        package com.bumptech.glide.annotation.compiler;

        @Index(modules = {"com.dep.DepInternalLib"})
        public class GlideIndexer_GlideModule_com_dep_DepInternalLib {}
        """,
      )
    val compiledDepResult = compileSourcesOnly(listOf(compiledInternalLib, compiledIndex))
    assertThat(compiledDepResult.exitCode).isEqualTo(ExitCode.OK)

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
        additionalClasspaths = listOf(compiledDepResult.outputDirectory),
      )

    assertThat(result.exitCode).isEqualTo(ExitCode.COMPILATION_ERROR)
    assertThat(result.messages).contains("internal")
  }

  @Test
  fun compile_withSameModuleInternalAppAndLibraryModules_succeeds() {
    val internalLib =
      SourceFile.kotlin(
        "LocalInternalLib.kt",
        """
        package com.example

        import com.bumptech.glide.annotation.GlideModule
        import com.bumptech.glide.module.LibraryGlideModule

        @GlideModule internal class LocalInternalLib : LibraryGlideModule()
        """,
      )
    val internalApp =
      SourceFile.kotlin(
        "InternalApp.kt",
        """
        package com.example

        import com.bumptech.glide.annotation.GlideModule
        import com.bumptech.glide.module.AppGlideModule

        @GlideModule internal class InternalApp : AppGlideModule()
        """,
      )

    val result = compileWithKsp(listOf(internalLib, internalApp))

    assertThat(result.exitCode).isEqualTo(ExitCode.OK)
    assertThat(result.messages).doesNotContainMatch("[we]: \\[ksp] .*")
    val generated = result.generatedAppGlideModuleContents()
    assertThat(generated)
      .contains("LocalInternalLib().registerComponents(context, glide, registry)")
    assertThat(generated).contains("appGlideModule = InternalApp()")
  }

  @Test
  fun compile_withNestedNonInnerLibraryModules_succeeds() {
    val ktNested =
      SourceFile.kotlin(
        "KtOuter.kt",
        """
        package com.example

        import com.bumptech.glide.annotation.GlideModule
        import com.bumptech.glide.module.LibraryGlideModule

        class KtOuter {
          @GlideModule class NestedLib : LibraryGlideModule()
        }
        """,
      )
    val javaNested =
      SourceFile.java(
        "JavaOuter.java",
        """
        package com.example;

        import com.bumptech.glide.annotation.GlideModule;
        import com.bumptech.glide.module.LibraryGlideModule;

        public class JavaOuter {
          @GlideModule public static class NestedJavaLib extends LibraryGlideModule {}
        }
        """,
      )
    val appModule =
      SourceFile.kotlin(
        "AppModule.kt",
        """
        package com.example

        import com.bumptech.glide.annotation.GlideModule
        import com.bumptech.glide.module.AppGlideModule

        @GlideModule class AppModule : AppGlideModule()
        """,
      )

    val result = compileWithKsp(listOf(ktNested, javaNested, appModule))

    assertThat(result.exitCode).isEqualTo(ExitCode.OK)
    assertThat(result.messages).doesNotContainMatch("[we]: \\[ksp] .*")
    val generated = result.generatedAppGlideModuleContents()
    assertThat(generated)
      .contains("NestedJavaLib().registerComponents(context, glide, registry)")
    assertThat(generated)
      .contains("NestedLib().registerComponents(context, glide, registry)")
  }
}
