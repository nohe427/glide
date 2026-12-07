package com.bumptech.glide.architecture

import com.google.common.truth.Truth.assertWithMessage
import com.lemonappdev.konsist.api.Konsist
import com.lemonappdev.konsist.api.verify.assertFalse
import java.io.File
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

/**
 * Pure-JVM Konsist architectural boundary guardrails across Glide's Kotlin source sets.
 *
 * Enforces that pure JVM/KMP Kotlin modules remain free of Android framework imports and that
 * architecture boundary tests themselves stay pure JVM (no Robolectric or Android runtime imports).
 */
@RunWith(JUnit4::class)
class PureCoreKonsistTest {

    @Test
    fun kspProcessorKotlinSources_mustNotImportAndroidFramework() {
        val kspMainDir = "annotation/ksp/src/main"
        val scope = Konsist.scopeFromDirectory(kspMainDir)
        assertWithMessage("Expected Kotlin sources in $kspMainDir").that(scope.files).isNotEmpty()

        scope.files.assertFalse(
            additionalMessage =
                "Pure JVM KSP processor sources must not import android.* or androidx.*"
        ) { file ->
            file.hasImport { importDecl ->
                importDecl.name.startsWith("android.") || importDecl.name.startsWith("androidx.")
            }
        }
    }

    @Test
    fun kmpBenchmarkJvmSources_mustNotImportAndroidFramework() {
        val jvmMainDir = "benchmark-kmp/src/jvmMain"
        val scope = Konsist.scopeFromDirectory(jvmMainDir)
        assertWithMessage("Expected Kotlin sources in $jvmMainDir").that(scope.files).isNotEmpty()

        // Existing Phase 0 benchmark adapters that reference android.graphics.Bitmap stubs until
        // Phase 1/2 decouples Engine and GifDecoder; ratchet toward empty as extraction progresses.
        val allowlistedAndroidStubFiles =
            setOf("EngineMemoryHitBenchmark.kt", "GifDecoderBenchmark.kt")

        fun hasDisallowedImport(
            file: com.lemonappdev.konsist.api.declaration.KoFileDeclaration
        ): Boolean =
            file.hasImport { importDecl ->
                importDecl.name.startsWith("android.") ||
                    (importDecl.name.startsWith("androidx.") &&
                        !importDecl.name.startsWith("androidx.annotation."))
            }

        scope.files
            .filter { "${it.name}.${it.extension}" !in allowlistedAndroidStubFiles }
            .assertFalse(
                additionalMessage =
                    "KMP benchmark jvmMain sources must not introduce new android.* or" +
                        " non-annotation androidx.* imports"
            ) { file ->
                hasDisallowedImport(file)
            }

        val observedAllowlisted =
            scope.files
                .filter { "${it.name}.${it.extension}" in allowlistedAndroidStubFiles }
                .filter { hasDisallowedImport(it) }
                .map { "${it.name}.${it.extension}" }
                .toSet()
        assertWithMessage(
                "allowlistedAndroidStubFiles contains stale entries; remove them to ratchet down!"
            )
            .that(allowlistedAndroidStubFiles - observedAllowlisted)
            .isEmpty()
    }

    @Test
    fun architectureTests_mustRemainPureJvmWithoutRobolectricOrAndroidImports() {
        val archTestDir = "library/test/src/test/java/com/bumptech/glide/architecture"
        val scope = Konsist.scopeFromDirectory(archTestDir)
        assertWithMessage("Expected Kotlin architecture tests in $archTestDir")
            .that(scope.files)
            .isNotEmpty()

        scope.files.assertFalse(
            additionalMessage =
                "Architecture boundary tests must run on pure JVM without Robolectric or android.*"
        ) { file ->
            file.hasImport { importDecl ->
                importDecl.name.startsWith("org.robolectric.") ||
                    importDecl.name.startsWith("android.")
            }
        }
    }

    @Test
    fun integrationKotlinPublicModules_mustNotImportInternalComAndroidApis() {
        val scope =
            Konsist.scopeFromDirectories(
                listOf("integration/ktx/src/main", "integration/compose/src/main")
            )
        assertWithMessage("Expected Kotlin sources in integration:ktx and integration:compose")
            .that(scope.files)
            .isNotEmpty()

        scope.files.assertFalse(
            additionalMessage = "Public Kotlin integration modules must not import com.android.*"
        ) { file ->
            file.hasImport { importDecl -> importDecl.name.startsWith("com.android.") }
        }
    }

    @Test
    fun glideComposeNonAndroidSources_mustNotImportPlatformOrLegacyDeps() {
        val requiredDirs =
            listOf(
                "glide-compose/src/commonMain",
                "glide-compose/src/jvmMain",
                "glide-compose/src/appleMain",
                "glide-compose/src/wasmJsMain",
            )
        val optionalDirs = listOf("glide-compose/src/iosMain", "glide-compose/src/macosMain")
        val repoRoot = findRepoRoot()

        val existingDirs = mutableListOf<String>()
        for (dir in requiredDirs) {
            val scope = Konsist.scopeFromDirectory(dir)
            assertWithMessage("Expected Kotlin sources in $dir").that(scope.files).isNotEmpty()
            existingDirs.add(dir)
        }
        for (dir in optionalDirs) {
            if (File(repoRoot, dir).isDirectory) {
                val scope = Konsist.scopeFromDirectory(dir)
                if (scope.files.isNotEmpty()) {
                    existingDirs.add(dir)
                }
            }
        }

        val combinedScope = Konsist.scopeFromDirectories(existingDirs)
        combinedScope.files.assertFalse(
            additionalMessage =
                "Non-Android :glide-compose sources (commonMain/jvmMain/appleMain/iosMain/" +
                    "macosMain/wasmJsMain) must not import android.*, androidx.lifecycle.*, " +
                    "androidx.annotation.*, org.jetbrains.androidx.lifecycle.*, :library, " +
                    "com.bumptech.glide.integration.*, or com.google.accompanist.*"
        ) { file ->
            file.hasImport { importDecl ->
                val name = importDecl.name
                isForbiddenPackageOrPrefix(name, "android") ||
                    isForbiddenPackageOrPrefix(name, "androidx.lifecycle") ||
                    isForbiddenPackageOrPrefix(name, "androidx.annotation") ||
                    isForbiddenPackageOrPrefix(name, "org.jetbrains.androidx.lifecycle") ||
                    isForbiddenGlideComposeImport(name)
            }
        }
    }

    @Test
    fun glideComposeAndroidMainSources_mustNotImportLibraryIntegrationOrAccompanist() {
        val androidMainDir = "glide-compose/src/androidMain"
        val scope = Konsist.scopeFromDirectory(androidMainDir)
        assertWithMessage("Expected Kotlin sources in $androidMainDir")
            .that(scope.files)
            .isNotEmpty()

        scope.files.assertFalse(
            additionalMessage =
                ":glide-compose androidMain sources must not import :library types, " +
                    "com.bumptech.glide.integration.*, org.jetbrains.androidx.lifecycle.*, or " +
                    "com.google.accompanist.*"
        ) { file ->
            file.hasImport { importDecl ->
                val name = importDecl.name
                isForbiddenPackageOrPrefix(name, "org.jetbrains.androidx.lifecycle") ||
                    isForbiddenGlideComposeImport(name)
            }
        }
    }

    private fun isForbiddenGlideComposeImport(name: String): Boolean =
        isForbiddenPackageOrPrefix(name, "com.google.accompanist") ||
            isForbiddenPackageOrPrefix(name, "com.bumptech.glide.integration") ||
            isForbiddenLibraryImport(name)

    private fun isForbiddenLibraryImport(name: String): Boolean {
        val libraryRootTypes =
            listOf(
                "com.bumptech.glide.Glide",
                "com.bumptech.glide.GlideBuilder",
                "com.bumptech.glide.GlideContext",
                "com.bumptech.glide.Registry",
                "com.bumptech.glide.RequestBuilder",
                "com.bumptech.glide.RequestManager",
            )
        val librarySubpackages =
            listOf(
                "com.bumptech.glide.load",
                "com.bumptech.glide.manager",
                "com.bumptech.glide.module",
                "com.bumptech.glide.request",
            )
        return name == "com.bumptech.glide" ||
            name == "com.bumptech.glide.*" ||
            libraryRootTypes.any { isForbiddenPackageOrPrefix(name, it) } ||
            librarySubpackages.any { isForbiddenPackageOrPrefix(name, it) }
    }

    private fun isForbiddenPackageOrPrefix(importName: String, pkgOrClass: String): Boolean =
        importName == pkgOrClass || importName.startsWith("$pkgOrClass.")

    private fun findRepoRoot(): File {
        val start = File(System.getProperty("user.dir") ?: ".").absoluteFile
        return generateSequence(start) { it.parentFile }
            .firstOrNull { File(it, "settings.gradle.kts").isFile } ?: start
    }
}
