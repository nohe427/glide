import dev.detekt.gradle.extensions.DetektExtension
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.provider.MapProperty
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.testing.Test
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JavaToolchainService
import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile
import org.jetbrains.kotlin.gradle.tasks.KotlinNativeCompile

plugins {
    id("glide.kmp.library")
    id("org.jetbrains.kotlin.plugin.compose")
    alias(libs.plugins.compose.multiplatform)
}

val hostOsName = providers.systemProperty("os.name").orElse("").get().lowercase()
val hostOsArch = providers.systemProperty("os.arch").orElse("").get().lowercase()
val skikoOs =
    when {
        hostOsName.contains("mac") || hostOsName.contains("darwin") -> "macos"
        hostOsName.contains("win") -> "windows"
        else -> "linux"
    }
val skikoArch =
    when {
        hostOsArch == "aarch64" || hostOsArch == "arm64" -> "arm64"
        else -> "x64"
    }
val skikoAwtRuntimeCoordinate =
    "org.jetbrains.skiko:skiko-awt-runtime-$skikoOs-$skikoArch:${libs.versions.skiko.get()}"

kotlin {

    // AGP 9.2.0 com.android.kotlin.multiplatform.library target DSL (nested inside kotlin {},
    // never top-level legacy android {}).
    android {
        namespace = "com.bumptech.glide.samples.kmpgallery.shared"
        compileSdk = libs.versions.compile.sdk.version.get().toInt()
        minSdk = libs.versions.min.sdk.version.get().toInt()
        androidResources { enable = true }
        withHostTest { isIncludeAndroidResources = true }
    }

    jvm("desktop") { compilerOptions { jvmTarget.set(JvmTarget.JVM_11) } }

    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "KmpGalleryShared"
            isStatic = true
        }
    }

    @OptIn(ExperimentalWasmDsl::class)
    wasmJs {
        browser { testTask { useKarma { useChromeHeadlessNoSandbox() } } }
        binaries.executable()
    }

    applyDefaultHierarchyTemplate()

    sourceSets {
        commonMain.dependencies {
            api(project(":glide-core"))
            api(project(":glide-ktor"))
            api(project(":glide-compose"))
            api(project(":glide-compose-resources"))
            api(libs.compose.mp.runtime)
            api(libs.compose.mp.foundation)
            api(libs.compose.mp.ui)
            api(libs.compose.mp.animation.core)
            api(libs.compose.mp.components.resources)
            implementation(libs.coroutines.core)
            implementation(libs.ktor.client.core)
            implementation(libs.ktor.client.mock)
        }
        androidMain.dependencies { implementation(libs.ktor.client.cio) }
        getByName("desktopMain").dependencies {
            implementation(libs.ktor.client.cio)
            runtimeOnly(skikoAwtRuntimeCoordinate)
        }
        iosMain.dependencies { implementation(libs.ktor.client.darwin) }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.coroutines.test)
            implementation(libs.compose.mp.ui.test)
        }
        getByName("desktopTest").dependencies { runtimeOnly(skikoAwtRuntimeCoordinate) }
        getByName("androidHostTest").dependencies {
            implementation(libs.robolectric)
            implementation(libs.androidx.test.core)
            implementation(libs.junit)
            implementation(libs.kotlin.junit)
            implementation(libs.compose.ui.testmanifest)
        }
    }
}

tasks.withType<KotlinJvmCompile>().configureEach {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_11) }
}

compose.resources { packageOfResClass = "com.bumptech.glide.samples.kmpgallery.resources" }

// Compose Multiplatform 1.12.2 upstream metadataApiElements transitively exposes both
// androidx.{lifecycle,savedstate,annotation,collection} and legacy org.jetbrains.* shim KLIBs
// with identical unique_name entries during intermediate native metadata compilation.
tasks.withType<KotlinNativeCompile>().configureEach {
    if (name.endsWith("KotlinMetadata")) {
        compilerOptions { allWarningsAsErrors.set(false) }
    }
}

tasks.named<Test>("desktopTest").configure { systemProperty("java.awt.headless", "true") }

val runDesktop =
    tasks.register<JavaExec>("runDesktop") {
        group = "application"
        description = "Runs the :samples:kmp-gallery:shared Desktop Compose application."
        mainClass.set("com.bumptech.glide.samples.kmpgallery.MainKt")
        val mainCompilation = kotlin.targets.getByName("desktop").compilations.getByName("main")
        classpath(mainCompilation.output.allOutputs, mainCompilation.runtimeDependencyFiles)
    }

pluginManager.withPlugin("jvm-toolchains") {
    val toolchains = extensions.getByType(JavaToolchainService::class.java)
    val java21Launcher = toolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) }
    runDesktop.configure { javaLauncher.set(java21Launcher) }
}

// Sample modules are not published libraries and do not maintain checked-in ABI dump files.
tasks
    .matching { it.name == "checkKotlinAbi" || it.name == "checkAbi" }
    .configureEach { enabled = false }

tasks.register("jvmMainClasses") {
    group = "build"
    description = "Lifecycle alias assembling desktopMainClasses on the Desktop JVM target."
    dependsOn("desktopMainClasses")
}

tasks.register("jvmTest") {
    group = "verification"
    description = "Lifecycle alias running desktopTest on the Desktop JVM target."
    dependsOn("desktopTest")
}

extensions.configure(DetektExtension::class.java) {
    source.from(
        "src/desktopMain/kotlin",
        "src/desktopTest/kotlin",
        "src/wasmJsMain/kotlin",
        "src/wasmJsTest/kotlin",
    )
}

abstract class VerifyKmpClasspathTask : DefaultTask() {
    @get:Input abstract val resolvedComponentsByConfiguration: MapProperty<String, List<String>>

    @TaskAction
    fun verify() {
        val map = resolvedComponentsByConfiguration.get()
        if (map.isEmpty()) {
            throw GradleException(
                "verifyKmpClasspath did not resolve any Desktop/Android/WasmJs classpath configurations."
            )
        }
        val forbiddenProjectPaths = setOf(":library", ":integration:compose", ":integration:ktx")
        val forbiddenGlideModules = setOf("glide", "compose", "ktx")
        val forbiddenGroups = setOf("com.google.accompanist")
        val violations = mutableListOf<String>()
        for ((configName, components) in map.entries.sortedBy { it.key }) {
            if (components.isEmpty()) {
                violations.add("$configName resolved 0 components")
                continue
            }
            for (component in components) {
                val isForbiddenProject =
                    component.startsWith("project:") &&
                        component.removePrefix("project:") in forbiddenProjectPaths
                val parts = component.split(":")
                val isForbiddenModule =
                    !component.startsWith("project:") &&
                        parts.size >= 2 &&
                        (parts[0] in forbiddenGroups ||
                            (parts[0] == "com.github.bumptech.glide" &&
                                parts[1] in forbiddenGlideModules))
                if (isForbiddenProject || isForbiddenModule) {
                    violations.add("$configName contains forbidden artifact: $component")
                }
            }
        }
        if (violations.isNotEmpty()) {
            throw GradleException(
                "Forbidden dependencies detected on :samples:kmp-gallery:shared classpath:\n - " +
                    violations.joinToString("\n - ")
            )
        }
        logger.lifecycle(
            "verifyKmpClasspath passed across ${map.keys.sorted().joinToString(", ")}."
        )
    }
}

fun collectComponentIds(root: ResolvedComponentResult): List<String> {
    val visited = linkedSetOf<String>()
    val stack = ArrayDeque<ResolvedComponentResult>()
    stack.add(root)
    while (stack.isNotEmpty()) {
        val current = stack.removeFirst()
        val idStr =
            when (val id = current.id) {
                is ProjectComponentIdentifier -> "project:${id.projectPath}"
                is ModuleComponentIdentifier -> "${id.group}:${id.module}:${id.version}"
                else -> id.displayName
            }
        if (visited.add(idStr)) {
            for (dep in current.dependencies) {
                if (dep is org.gradle.api.artifacts.result.ResolvedDependencyResult) {
                    stack.add(dep.selected)
                }
            }
        }
    }
    visited.remove("project::samples:kmp-gallery:shared")
    return visited.sorted()
}

val verifyKmpClasspath =
    tasks.register<VerifyKmpClasspathTask>("verifyKmpClasspath") {
        group = "verification"
        description =
            "Verifies that :samples:kmp-gallery:shared Desktop, Android, and WasmJs compile/runtime " +
                "classpaths contain zero :library, :integration:compose, :integration:ktx, or " +
                "accompanist artifacts."
        val targetConfigNames =
            listOf(
                "desktopCompileClasspath",
                "desktopRuntimeClasspath",
                "androidCompileClasspath",
                "androidRuntimeClasspath",
                "wasmJsCompileClasspath",
                "wasmJsRuntimeClasspath",
            )
        val missingConfigs = targetConfigNames.filter { configurations.findByName(it) == null }
        if (missingConfigs.isNotEmpty()) {
            throw GradleException(
                "Expected classpath configurations missing on :samples:kmp-gallery:shared: " +
                    "$missingConfigs"
            )
        }
        for (configName in targetConfigNames) {
            val cfg = configurations.getByName(configName)
            resolvedComponentsByConfiguration.put(
                configName,
                cfg.incoming.resolutionResult.rootComponent.map { root ->
                    collectComponentIds(root)
                },
            )
        }
    }

tasks.named("check").configure { dependsOn(verifyKmpClasspath) }
