import org.gradle.api.tasks.testing.Test
import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile
import org.jetbrains.kotlin.gradle.tasks.KotlinNativeCompile

plugins {
    id("glide.kmp.library")
    id("org.jetbrains.kotlin.plugin.compose")
    alias(libs.plugins.compose.multiplatform)
    id("glide.maven.publish")
    id("glide.dokka")
}

kotlin {
    explicitApi()

    @OptIn(ExperimentalAbiValidation::class) abiValidation()

    // AGP 9.2.0 com.android.kotlin.multiplatform.library target DSL (nested inside kotlin {},
    // never top-level legacy android {}).
    android {
        namespace = "com.bumptech.glide.compose.resources"
        compileSdk = libs.versions.compile.sdk.version.get().toInt()
        minSdk = libs.versions.min.sdk.version.get().toInt()
        withHostTest { isIncludeAndroidResources = true }
    }

    jvm { compilerOptions { jvmTarget.set(JvmTarget.JVM_11) } }

    listOf(iosArm64(), iosSimulatorArm64(), macosArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "GlideComposeResources"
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
            api(project(":glide-compose"))
            api(project(":glide-core"))
            api(libs.compose.mp.runtime)
            api(libs.compose.mp.foundation)
            api(libs.compose.mp.ui)
            api(libs.compose.mp.components.resources)
            implementation(libs.coroutines.core)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.coroutines.test)
            implementation(libs.compose.mp.ui.test)
        }
        jvmTest.dependencies {
            val osName = providers.systemProperty("os.name").orElse("").get().lowercase()
            val osArch = providers.systemProperty("os.arch").orElse("").get().lowercase()
            val skikoOs =
                when {
                    osName.contains("mac") || osName.contains("darwin") -> "macos"
                    osName.contains("win") -> "windows"
                    else -> "linux"
                }
            val skikoArch =
                when {
                    osArch == "aarch64" || osArch == "arm64" -> "arm64"
                    else -> "x64"
                }
            runtimeOnly(
                "org.jetbrains.skiko:skiko-awt-runtime-$skikoOs-$skikoArch:${libs.versions.skiko.get()}"
            )
        }
        getByName("androidHostTest") {
            resources.srcDir("src/commonTest/resources")
            dependencies {
                implementation(libs.robolectric)
                implementation(libs.androidx.test.core)
                implementation(libs.androidx.lifecycle.runtime.testing)
                implementation(libs.junit)
                implementation(libs.kotlin.junit)
                implementation(libs.compose.ui.testmanifest)
            }
        }
    }
}

compose.resources { generateResClass = never }

tasks.withType<KotlinJvmCompile>().configureEach {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_11) }
}

// Compose Multiplatform 1.12.2 upstream metadataApiElements transitively exposes both
// androidx.{lifecycle,savedstate,annotation,collection} and legacy org.jetbrains.* shim KLIBs
// with identical unique_name entries during intermediate native metadata compilation.
tasks.withType<KotlinNativeCompile>().configureEach {
    if (name.endsWith("KotlinMetadata")) {
        compilerOptions { allWarningsAsErrors.set(false) }
    }
}

tasks.named<Test>("jvmTest").configure { systemProperty("java.awt.headless", "true") }

tasks
    .matching { it.name == "processSkikoRuntimeForKWasm" }
    .configureEach {
        val processedDir = layout.buildDirectory.dir("compose/skiko-runtime-processed-wasmjs")
        doLast {
            val skikoMjs = processedDir.get().file("skiko.mjs").asFile
            if (skikoMjs.isFile) {
                val original = skikoMjs.readText()
                val target = "export const awaitSkiko = loadSkikoWASM().then("
                if (original.contains(target) && !original.contains("_nodeSkikoWasm")) {
                    val patched =
                        original.replace(
                            target,
                            "const _nodeSkikoWasm = (typeof process === 'object' && " +
                                "process.versions && process.versions.node) ? " +
                                "(await import('node:fs')).readFileSync(" +
                                "new URL('skiko.wasm', import.meta.url)) : undefined;\n" +
                                "export const awaitSkiko = loadSkikoWASM(" +
                                "_nodeSkikoWasm ? { wasmBinary: _nodeSkikoWasm } : {}).then(",
                        ) + "\nif (_nodeSkikoWasm) { await awaitSkiko; }\n"
                    skikoMjs.writeText(patched)
                }
            }
        }
    }
