import com.ncorti.ktfmt.gradle.tasks.KtfmtBaseTask
import dev.detekt.gradle.Detekt
import java.io.StringReader
import java.util.Properties
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.file.Directory
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.testing.Test
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JavaToolchainService
import org.gradle.process.CommandLineArgumentProvider
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile

plugins {
    id("glide.kmp.library")
    id("org.jetbrains.kotlin.plugin.compose")
    alias(libs.plugins.compose.multiplatform)
}

abstract class GenerateFlickrBuildConfigTask : DefaultTask() {
    @get:Input abstract val escapedApiKey: Property<String>

    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val packageDir = outputDir.get().asFile.resolve("com/bumptech/glide/samples/kmpflickr/api")
        packageDir.mkdirs()
        val key = escapedApiKey.get()
        packageDir
            .resolve("FlickrBuildConfig.kt")
            .writeText(
                """
            |package com.bumptech.glide.samples.kmpflickr.api
            |
            |internal object FlickrBuildConfig {
            |    const val FLICKR_API_KEY: String = "$key"
            |}
            |"""
                    .trimMargin()
            )
    }
}

val localFlickrApiKey =
    providers
        .fileContents(isolated.rootProject.projectDirectory.file("local.properties"))
        .asText
        .map { content ->
            val props = Properties()
            props.load(StringReader(content))
            props.getProperty("flickr.api.key")?.trim().orEmpty()
        }
        .filter { it.isNotEmpty() }

val flickrApiKey =
    providers
        .gradleProperty("flickrApiKey")
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .orElse(
            providers.gradleProperty("FLICKR_API_KEY").map { it.trim() }.filter { it.isNotEmpty() }
        )
        .orElse(
            providers
                .environmentVariable("FLICKR_API_KEY")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
        )
        .orElse(localFlickrApiKey)
        .orElse("")
        .get()

val escapedFlickrApiKey =
    flickrApiKey.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "").replace("\r", "")

val generateFlickrBuildConfig =
    tasks.register<GenerateFlickrBuildConfigTask>("generateFlickrBuildConfig") {
        escapedApiKey.set(escapedFlickrApiKey)
        outputDir.set(layout.buildDirectory.dir("generated/flickrConfig/commonMain/kotlin"))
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
        namespace = "com.bumptech.glide.samples.kmpflickr.shared"
        compileSdk = libs.versions.compile.sdk.version.get().toInt()
        minSdk = libs.versions.min.sdk.version.get().toInt()
        androidResources { enable = true }
        withHostTest { isIncludeAndroidResources = true }
    }

    jvm("desktop") { compilerOptions { jvmTarget.set(JvmTarget.JVM_11) } }

    applyDefaultHierarchyTemplate()

    sourceSets {
        commonMain {
            kotlin.srcDir(generateFlickrBuildConfig.flatMap { it.outputDir })
            dependencies {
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
        }
        androidMain.dependencies { implementation(libs.ktor.client.cio) }
        getByName("desktopMain").dependencies {
            implementation(libs.ktor.client.cio)
            runtimeOnly(skikoAwtRuntimeCoordinate)
        }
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

compose.resources { packageOfResClass = "com.bumptech.glide.samples.kmpflickr.resources" }

class DesktopTestTmpDirArgsProvider(@get:Internal val tmpDir: Provider<Directory>) :
    CommandLineArgumentProvider {
    override fun asArguments(): Iterable<String> {
        val dir = tmpDir.get().asFile
        dir.mkdirs()
        return listOf("-Djava.io.tmpdir=${dir.absolutePath}")
    }
}

val desktopTestTmpDir = layout.buildDirectory.dir("tmp/desktopTest")

tasks.named<Test>("desktopTest").configure {
    systemProperty("java.awt.headless", "true")
    jvmArgumentProviders.add(DesktopTestTmpDirArgsProvider(desktopTestTmpDir))
}

val runDesktop =
    tasks.register<JavaExec>("runDesktop") {
        group = "application"
        description = "Runs the :samples:kmp-flickr:shared Desktop Compose application."
        mainClass.set("com.bumptech.glide.samples.kmpflickr.MainKt")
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

tasks.register("jvmTest") {
    group = "verification"
    description = "Lifecycle alias running desktopTest on the Desktop JVM target."
    dependsOn("desktopTest")
}

ktfmt { srcSetPathExclusionPattern.set(Regex(".*generated.*")) }

tasks.withType<KtfmtBaseTask>().configureEach {
    exclude { it.file.path.replace('\\', '/').contains("/generated/") }
}

tasks.withType<Detekt>().configureEach {
    exclude { it.file.path.replace('\\', '/').contains("/generated/") }
}

abstract class VerifyKmpClasspathTask : DefaultTask() {
    @get:Input abstract val resolvedComponentsByConfiguration: MapProperty<String, List<String>>

    @TaskAction
    fun verify() {
        val map = resolvedComponentsByConfiguration.get()
        if (map.isEmpty()) {
            throw GradleException(
                "verifyKmpClasspath did not resolve any Desktop/Android classpath configurations."
            )
        }
        val forbiddenProjectPaths =
            setOf(
                ":library",
                ":integration:compose",
                ":integration:ktx",
                ":integration:recyclerview",
            )
        val forbiddenGlideModules = setOf("glide", "compose", "ktx", "recyclerview-integration")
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
                "Forbidden dependencies detected on :samples:kmp-flickr:shared classpath:\n - " +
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
    visited.remove("project::samples:kmp-flickr:shared")
    return visited.sorted()
}

val verifyKmpClasspath =
    tasks.register<VerifyKmpClasspathTask>("verifyKmpClasspath") {
        group = "verification"
        description =
            "Verifies that :samples:kmp-flickr:shared Desktop and Android compile/runtime " +
                "classpaths contain zero :library, :integration:compose, :integration:ktx, or " +
                "accompanist artifacts."
        val targetConfigNames =
            listOf(
                "desktopCompileClasspath",
                "desktopRuntimeClasspath",
                "androidCompileClasspath",
                "androidRuntimeClasspath",
            )
        val missingConfigs = targetConfigNames.filter { configurations.findByName(it) == null }
        if (missingConfigs.isNotEmpty()) {
            throw GradleException(
                "Expected classpath configurations missing on :samples:kmp-flickr:shared: " +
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
