import java.io.File
import java.nio.charset.StandardCharsets
import java.util.zip.ZipFile
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.testing.Test
import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation
import org.jetbrains.kotlin.gradle.targets.js.ir.DefaultIncrementalSyncTask
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile
import org.jetbrains.kotlin.gradle.tasks.KotlinNativeCompile

plugins {
    id("glide.kmp.library")
    id("org.jetbrains.kotlin.plugin.compose")
    id("glide.maven.publish")
    id("glide.dokka")
}

kotlin {
    explicitApi()

    @OptIn(ExperimentalAbiValidation::class) abiValidation()

    // AGP 9.2.0 com.android.kotlin.multiplatform.library target DSL (nested inside kotlin {},
    // never top-level legacy android {}).
    android {
        namespace = "com.bumptech.glide.compose"
        compileSdk = libs.versions.compile.sdk.version.get().toInt()
        minSdk = libs.versions.min.sdk.version.get().toInt()
        withHostTest { isIncludeAndroidResources = true }
    }

    jvm { compilerOptions { jvmTarget.set(JvmTarget.JVM_11) } }

    listOf(iosArm64(), iosSimulatorArm64(), macosArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "GlideCompose"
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
            api(libs.compose.mp.runtime)
            api(libs.compose.mp.foundation)
            api(libs.compose.mp.ui)
            api(libs.compose.mp.animation.core)
        }
        androidMain.dependencies { implementation(libs.androidx.lifecycle.runtime.compose) }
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
        getByName("androidHostTest").dependencies {
            implementation(libs.robolectric)
            implementation(libs.androidx.test.core)
            implementation(libs.androidx.lifecycle.runtime.testing)
            implementation(libs.junit)
            implementation(libs.kotlin.junit)
            implementation(libs.compose.ui.testmanifest)
        }
    }
}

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

tasks.named<Test>("jvmTest").configure {
    systemProperty("java.awt.headless", "true")
    systemProperty("skiko.renderApi", "SOFTWARE")
}

abstract class UnpackSkikoWasmTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val runtimeArchives: ConfigurableFileCollection

    @get:OutputDirectory abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun unpack() {
        val outDir = outputDirectory.get().asFile
        outDir.mkdirs()
        for (archive in runtimeArchives.files) {
            if (!archive.isFile) continue
            ZipFile(archive).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (entry.isDirectory) continue
                    val name = entry.name
                    if (!name.endsWith(".mjs") && !name.endsWith(".wasm")) continue
                    val dest = File(outDir, File(name).name)
                    if (dest.name == "skiko.mjs") {
                        val original =
                            zip.getInputStream(entry).bufferedReader(StandardCharsets.UTF_8).use {
                                it.readText()
                            }
                        val target = "export const awaitSkiko = loadSkikoWASM().then("
                        val patched =
                            if (original.contains(target)) {
                                val nodePreamble =
                                    "const _nodeSkikoWasm = (typeof process === 'object' && " +
                                        "process.versions && process.versions.node) ? " +
                                        "(await import('node:fs')).readFileSync(" +
                                        "new URL('skiko.wasm', import.meta.url)) : undefined;\n" +
                                        "export const awaitSkiko = loadSkikoWASM(" +
                                        "_nodeSkikoWasm ? { wasmBinary: _nodeSkikoWasm } : {}).then("
                                val nodeShim =
                                    """
                                    |
                                    |if (_nodeSkikoWasm) {
                                    |  await awaitSkiko;
                                    |  if (typeof globalThis.window === 'undefined') {
                                    |    const _listeners = new Map();
                                    |    const _addL = (t, fn) => {
                                    |      if (!_listeners.has(t)) _listeners.set(t, new Set());
                                    |      _listeners.get(t).add(fn);
                                    |    };
                                    |    const _remL = (t, fn) => _listeners.get(t)?.delete(fn);
                                    |    const _w = {
                                    |      isSecureContext: true,
                                    |      location: { origin: 'http://localhost', pathname: '/' },
                                    |      navigator: { language: 'en-US', languages: ['en-US', 'en'] },
                                    |      devicePixelRatio: 1.0,
                                    |      matchMedia: (q) => ({
                                    |        matches: false, media: q,
                                    |        addListener: () => {}, removeListener: () => {},
                                    |        addEventListener: () => {}, removeEventListener: () => {},
                                    |      }),
                                    |      addEventListener: _addL,
                                    |      removeEventListener: _remL,
                                    |      setTimeout: (h, ms) => globalThis.setTimeout(h, ms),
                                    |      postMessage: (data) => globalThis.queueMicrotask(() => {
                                    |        const ev = { source: _w, data, stopPropagation: () => {} };
                                    |        _listeners.get('message')?.forEach((fn) => fn(ev));
                                    |      }),
                                    |      requestAnimationFrame: (cb) => setTimeout(() => cb(Date.now()), 16),
                                    |      cancelAnimationFrame: (id) => clearTimeout(id),
                                    |      performance: globalThis.performance || { now: () => Date.now() },
                                    |    };
                                    |    globalThis.window = _w;
                                    |  }
                                    |  if (typeof globalThis.document === 'undefined') {
                                    |    globalThis.document = {
                                    |      visibilityState: 'visible',
                                    |      activeElement: null,
                                    |      documentURI: 'http://localhost/',
                                    |      documentElement: {},
                                    |      addEventListener: () => {},
                                    |      removeEventListener: () => {},
                                    |    };
                                    |  }
                                    |}
                                    """
                                        .trimMargin()
                                original.replace(target, nodePreamble) + nodeShim + "\n"
                            } else {
                                original
                            }
                        dest.writeText(patched, StandardCharsets.UTF_8)
                    } else {
                        zip.getInputStream(entry).use { input ->
                            dest.outputStream().use { output -> input.copyTo(output) }
                        }
                    }
                }
            }
        }
    }
}

val skikoWasmRuntime by
    configurations.creating {
        isCanBeConsumed = false
        isCanBeResolved = true
    }

dependencies {
    add(
        skikoWasmRuntime.name,
        "org.jetbrains.skiko:skiko-js-wasm-runtime:${libs.versions.skiko.get()}",
    )
}

val unpackSkikoWasmRuntime by
    tasks.registering(UnpackSkikoWasmTask::class) {
        runtimeArchives.from(skikoWasmRuntime)
        outputDirectory.set(layout.buildDirectory.dir("skiko-wasm-runtime"))
    }

tasks
    .named<DefaultIncrementalSyncTask>("wasmJsTestTestDevelopmentExecutableCompileSync")
    .configure { from.from(unpackSkikoWasmRuntime.flatMap { it.outputDirectory }) }

val legacyJetbrainsLifecycleGroup =
    listOf("org", "jetbrains", "androidx", "lifecycle").joinToString(".")

configurations.configureEach { exclude(group = legacyJetbrainsLifecycleGroup) }

abstract class VerifyKmpClasspathTask : DefaultTask() {
    @get:Input abstract val resolvedComponentsByConfiguration: MapProperty<String, List<String>>
    @get:Input abstract val taskDisplayName: org.gradle.api.provider.Property<String>

    @TaskAction
    fun verify() {
        val map = resolvedComponentsByConfiguration.get()
        val label = taskDisplayName.get()
        if (map.isEmpty()) {
            throw GradleException(
                "$label did not resolve any JVM/Android/KMP classpath configurations."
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
        val forbiddenJetbrainsLifecycleGroup =
            listOf("org", "jetbrains", "androidx", "lifecycle").joinToString(".")
        val forbiddenGroups =
            setOf("com.google.accompanist", forbiddenJetbrainsLifecycleGroup, "org.robolectric")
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
                val group = parts.getOrNull(0).orEmpty()
                val module = parts.getOrNull(1).orEmpty()
                val isForbiddenGroup =
                    group in forbiddenGroups ||
                        group.startsWith("com.google.accompanist.") ||
                        group.startsWith("org.robolectric.")
                val isForbiddenGlideModule =
                    group == "com.github.bumptech.glide" && module in forbiddenGlideModules
                val isForbiddenModule =
                    !component.startsWith("project:") &&
                        parts.size >= 2 &&
                        (isForbiddenGroup || isForbiddenGlideModule)
                if (isForbiddenProject || isForbiddenModule) {
                    violations.add("$configName contains forbidden artifact: $component")
                }
            }
        }
        if (violations.isNotEmpty()) {
            throw GradleException(
                "Forbidden dependencies detected on :glide-compose classpath:\n - " +
                    violations.joinToString("\n - ")
            )
        }
        logger.lifecycle("$label passed across ${map.keys.sorted().joinToString(", ")}.")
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
    visited.remove("project::glide-compose")
    return visited.sorted()
}

val verifyKmpClasspath =
    tasks.register<VerifyKmpClasspathTask>("verifyKmpClasspath") {
        group = "verification"
        description =
            "Verifies that :glide-compose main/production classpaths across targets contain " +
                "zero :library, :integration:compose, :integration:ktx, " +
                ":integration:recyclerview, Robolectric, legacy JetBrains lifecycle, or " +
                "accompanist artifacts."
        taskDisplayName.set("verifyKmpClasspath")
        val requiredConfigNames =
            listOf(
                "jvmCompileClasspath",
                "jvmRuntimeClasspath",
                "androidCompileClasspath",
                "androidRuntimeClasspath",
                "wasmJsCompileClasspath",
                "wasmJsRuntimeClasspath",
                "commonMainResolvableDependenciesMetadata",
            )
        val missingConfigs = requiredConfigNames.filter { configurations.findByName(it) == null }
        if (missingConfigs.isNotEmpty()) {
            throw GradleException(
                "Expected classpath configurations missing on :glide-compose: $missingConfigs"
            )
        }
        val optionalConfigNames =
            listOf(
                "metadataCommonMainCompileClasspath",
                "appleMainResolvableDependenciesMetadata",
                "metadataAppleMainCompileClasspath",
                "iosMainResolvableDependenciesMetadata",
                "macosMainResolvableDependenciesMetadata",
                "iosArm64CompileKlibraries",
                "iosSimulatorArm64CompileKlibraries",
                "macosArm64CompileKlibraries",
            )
        val selectedConfigs = buildList {
            for (name in requiredConfigNames) {
                val cfg = configurations.getByName(name)
                if (!cfg.isCanBeResolved) {
                    throw GradleException(
                        "Expected configuration $name on :glide-compose is not resolvable"
                    )
                }
                add(cfg)
            }
            for (name in optionalConfigNames) {
                val cfg = configurations.findByName(name)
                if (cfg != null && cfg.isCanBeResolved) {
                    add(cfg)
                }
            }
        }
        for (cfg in selectedConfigs) {
            resolvedComponentsByConfiguration.put(
                cfg.name,
                cfg.incoming.resolutionResult.rootComponent.map { root ->
                    collectComponentIds(root)
                },
            )
        }
    }

val verifyGlideComposeClasspathIsolation =
    tasks.register("verifyGlideComposeClasspathIsolation") {
        group = "verification"
        description =
            "Verifies :glide-compose classpath isolation across all resolvable target " +
                "compile, runtime, and metadata configurations."
        dependsOn(verifyKmpClasspath)
    }

tasks.named("check").configure {
    dependsOn(verifyKmpClasspath)
    dependsOn(verifyGlideComposeClasspathIsolation)
}
