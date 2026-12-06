import com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget
import org.gradle.api.tasks.testing.Test
import org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi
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

    // AGP 9.2.0 com.android.kotlin.multiplatform.library target DSL (formerly androidLibrary;
    // nested inside kotlin {}, never top-level legacy android {}).
    android {
        namespace = "com.bumptech.glide.core"
        compileSdk = libs.versions.compile.sdk.version.get().toInt()
        minSdk = libs.versions.min.sdk.version.get().toInt()
        withHostTest { isIncludeAndroidResources = true }
        optimization {
            consumerKeepRules.publish = true
            consumerKeepRules.files.add(file("consumer-proguard-rules.pro"))
        }
    }

    jvm()
    listOf(iosArm64(), iosSimulatorArm64(), macosArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "GlideCore"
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

    @OptIn(ExperimentalKotlinGradlePluginApi::class)
    applyDefaultHierarchyTemplate {
        common {
            group("jvmCommon") {
                withJvm()
                withCompilations { it.target is KotlinMultiplatformAndroidLibraryTarget }
            }
        }
    }

    sourceSets {
        commonMain.dependencies {
            api(libs.coroutines.core)
            api(libs.okio)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.coroutines.test)
            implementation(libs.okio.fakefilesystem)
        }
        getByName("jvmCommonTest").dependencies { implementation(libs.mockwebserver) }
        getByName("androidHostTest").dependencies {
            implementation(libs.robolectric)
            implementation(libs.androidx.test.core)
            implementation(libs.junit)
            implementation(libs.kotlin.junit)
            implementation(libs.mockwebserver)
        }
    }
}

tasks.named<Test>("jvmTest").configure { systemProperty("java.awt.headless", "true") }
