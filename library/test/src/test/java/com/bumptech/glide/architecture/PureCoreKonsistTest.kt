package com.bumptech.glide.architecture

import com.google.common.truth.Truth.assertWithMessage
import com.lemonappdev.konsist.api.Konsist
import com.lemonappdev.konsist.api.verify.assertFalse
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
}
