import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation

plugins {
    id("glide.kmp.library")
    id("glide.maven.publish")
    id("glide.dokka")
}

kotlin {
    explicitApi()

    @OptIn(ExperimentalAbiValidation::class) abiValidation()

    // AGP 9.2.0 com.android.kotlin.multiplatform.library target DSL (nested inside kotlin {},
    // never top-level legacy android {}).
    android {
        namespace = "com.bumptech.glide.ktor"
        compileSdk = libs.versions.compile.sdk.version.get().toInt()
        minSdk = libs.versions.min.sdk.version.get().toInt()
        withHostTest {}
    }

    jvm()
    listOf(iosArm64(), iosSimulatorArm64(), macosArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "GlideKtor"
            isStatic = true
        }
    }

    @OptIn(ExperimentalWasmDsl::class)
    wasmJs {
        val enableWasmBrowserTest =
            providers.gradleProperty("enableWasmBrowserTest").map { it.toBoolean() }.orElse(false)
        browser { testTask { onlyIf { enableWasmBrowserTest.get() } } }
        nodejs()
    }

    applyDefaultHierarchyTemplate()

    sourceSets {
        commonMain.dependencies {
            api(project(":glide-core"))
            api(libs.ktor.client.core)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.coroutines.test)
            implementation(libs.ktor.client.mock)
        }
        getByName("androidHostTest").dependencies {
            implementation(libs.junit)
            implementation(libs.kotlin.junit)
        }
    }
}
