import com.ncorti.ktfmt.gradle.tasks.KtfmtBaseTask
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.zip.ZipFile
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.Directory
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.CacheableTask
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
import org.jetbrains.kotlin.gradle.plugin.FilesSubpluginOption
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType
import org.jetbrains.kotlin.gradle.targets.js.ir.DefaultIncrementalSyncTask
import org.jetbrains.kotlin.gradle.tasks.AbstractKotlinCompile
import org.jetbrains.kotlin.gradle.tasks.CompilerPluginOptions
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile
import org.jetbrains.kotlin.gradle.tasks.KotlinNativeCompile

plugins {
    id("glide.kmp.library")
    id("org.jetbrains.kotlin.plugin.compose")
    id("glide.maven.publish")
    id("glide.dokka")
}

@CacheableTask
abstract class GeneratePixelTestFixturesTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val fixtureFiles: ConfigurableFileCollection

    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val outRoot = outputDir.get().asFile
        val pkgDir = File(outRoot, "com/bumptech/glide/compose/fixtures")
        if (outRoot.exists()) {
            outRoot.deleteRecursively()
        }
        pkgDir.mkdirs()

        val sortedFiles = fixtureFiles.files.filter { it.isFile }.sortedBy { it.name }
        if (sortedFiles.isEmpty()) {
            throw GradleException("No pixel test fixture files configured for :glide-compose")
        }

        val encoder = Base64.getEncoder()
        val entries = mutableListOf<Pair<String, String>>()
        for (file in sortedFiles) {
            val encoded = encoder.encodeToString(file.readBytes())
            val objectName = "PixelFixture_${file.name.replace(Regex("[^A-Za-z0-9]"), "_")}"
            entries.add(file.name to objectName)
            writeFixtureSourceFile(pkgDir, objectName, encoded)
        }
        writeRegistryFile(pkgDir, entries)
    }

    private fun writeFixtureSourceFile(pkgDir: File, objectName: String, base64: String) {
        val sb = StringBuilder(base64.length + 512)
        sb.appendLine("package com.bumptech.glide.compose.fixtures")
        sb.appendLine()
        sb.appendLine("import okio.Buffer")
        sb.appendLine("import okio.ByteString.Companion.decodeBase64")
        sb.appendLine()
        sb.appendLine("internal object $objectName {")
        sb.appendLine("    fun bytes(): ByteArray {")
        sb.appendLine("        val buffer = Buffer()")
        var offset = 0
        while (offset < base64.length) {
            val end = minOf(offset + BASE64_CHUNK_CHARS, base64.length)
            val chunk = base64.substring(offset, end)
            sb.append("        buffer.write(requireNotNull(\"")
            sb.append(chunk)
            sb.appendLine("\".decodeBase64()))")
            offset = end
        }
        sb.appendLine("        return buffer.readByteArray()")
        sb.appendLine("    }")
        sb.appendLine("}")
        File(pkgDir, "$objectName.kt").writeText(sb.toString(), StandardCharsets.UTF_8)
    }

    private fun writeRegistryFile(pkgDir: File, entries: List<Pair<String, String>>) {
        val sb = StringBuilder()
        sb.appendLine("package com.bumptech.glide.compose.fixtures")
        sb.appendLine()
        sb.appendLine("internal object PixelTestFixtures {")
        sb.appendLine("    fun load(fileName: String): ByteArray =")
        sb.appendLine("        when (fileName) {")
        for ((fileName, objectName) in entries) {
            sb.appendLine("            \"$fileName\" -> $objectName.bytes()")
        }
        sb.appendLine(
            "            else -> throw IllegalArgumentException(\"Unknown pixel fixture: \$fileName\")"
        )
        sb.appendLine("        }")
        sb.appendLine("}")
        File(pkgDir, "PixelTestFixtures.kt").writeText(sb.toString(), StandardCharsets.UTF_8)
    }

    companion object {
        private const val BASE64_CHUNK_CHARS = 16_384
    }
}

val repoRootDir = isolated.rootProject.projectDirectory

val generatePixelTestFixtures =
    tasks.register<GeneratePixelTestFixturesTask>("generatePixelTestFixtures") {
        group = "build"
        description =
            "Generates Base64 commonTest fixture loaders for cross-platform pixel rendering tests."
        fixtureFiles.from(
            repoRootDir.file("exifsamples/Landscape_1.jpg"),
            repoRootDir.file("exifsamples/Landscape_6.jpg"),
            repoRootDir.file("exifsamples/Portrait_1.jpg"),
            repoRootDir.file("exifsamples/Portrait_6.jpg"),
            repoRootDir.file("exifsamples/Portrait_8.jpg"),
            repoRootDir.file(
                "third_party/gif_decoder/src/test/resources/transparent_disposal_background.gif"
            ),
            repoRootDir.file("third_party/gif_decoder/src/test/resources/white_black_row.gif"),
        )
        outputDir.set(layout.buildDirectory.dir("generated/pixelFixtures/commonTest/kotlin"))
    }

kotlin.sourceSets.configureEach {
    if (name == "commonTest") {
        kotlin.srcDir(generatePixelTestFixtures.flatMap { it.outputDir })
    }
}

tasks.withType<KtfmtBaseTask>().configureEach { exclude("**/generated/**") }

tasks
    .matching { it.name.contains("Lint", ignoreCase = true) }
    .configureEach { dependsOn(generatePixelTestFixtures) }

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
        withDeviceTestBuilder { sourceSetTreeName = "test" }
            .configure {
                instrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
                managedDevices {
                    localDevices {
                        create("pixel2Api26") {
                            device = "Pixel 2"
                            apiLevel = 26
                            systemImageSource = "aosp"
                        }
                        create("pixel6Api34") {
                            device = "Pixel 6"
                            apiLevel = 34
                            systemImageSource = "aosp-atd"
                        }
                    }
                    groups {
                        create("ciNightly") {
                            targetDevices.add(localDevices.getByName("pixel2Api26"))
                            targetDevices.add(localDevices.getByName("pixel6Api34"))
                        }
                    }
                }
            }
        optimization {
            consumerKeepRules.publish = true
            consumerKeepRules.files.add(file("consumer-rules.pro"))
        }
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
        browser {
            testTask {
                onlyIf { enableWasmBrowserTest.get() }
                useKarma { useChromeHeadlessNoSandbox() }
            }
        }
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
        val androidCommonTest by creating {
            dependsOn(commonTest.get())
            dependencies {
                implementation(libs.androidx.test.core)
                implementation(libs.androidx.lifecycle.runtime.testing)
                implementation(libs.junit)
                implementation(libs.kotlin.junit)
                implementation(libs.compose.ui.testmanifest)
            }
        }
        getByName("androidHostTest") {
            dependsOn(androidCommonTest)
            dependencies { implementation(libs.robolectric) }
        }
        getByName("androidDeviceTest") {
            dependsOn(androidCommonTest)
            dependencies {
                implementation(libs.androidx.junit)
                implementation(libs.androidx.test.runner)
                implementation(libs.androidx.espresso)
            }
        }
    }
}

val composeCompilerBaseDir = layout.buildDirectory.dir("compose_compiler")

composeCompiler {
    metricsDestination.set(composeCompilerBaseDir)
    stabilityConfigurationFiles.add(layout.projectDirectory.file("compose-stability.conf"))
}

// Compose Compiler Gradle plugin 2.4.20 isolates metricsDestination per target/compilation,
// but forwards reportsDestination verbatim; pass per-compilation report directories explicitly
// so parallel KMP compilations never overwrite *-classes.txt / *-composables.txt.
val mainComposeReportDirs = mutableListOf<Provider<Directory>>()
val mainComposeCompileTasks = mutableListOf<TaskProvider<*>>()
val expectedStabilityTargets = mutableListOf<String>()

kotlin.targets.configureEach {
    val targetSubdir = disambiguationClassifier ?: targetName
    compilations.configureEach {
        if (platformType != KotlinPlatformType.common) {
            val compilationOutputDir =
                composeCompilerBaseDir.map { it.dir(targetSubdir).dir(compilationName) }
            val reportOptions =
                compilationOutputDir.map { dir ->
                    CompilerPluginOptions().apply {
                        addPluginArgument(
                            "androidx.compose.compiler.plugins.kotlin",
                            FilesSubpluginOption("reportsDestination", listOf(dir.asFile)),
                        )
                    }
                }
            compileTaskProvider.configure {
                outputs.dir(compilationOutputDir)
                when (this) {
                    is AbstractKotlinCompile<*> -> pluginOptions.add(reportOptions)
                    is KotlinNativeCompile ->
                        compilerPluginOptions.addPluginArgument(reportOptions.get())
                }
            }
            if (compilationName == "main") {
                mainComposeReportDirs.add(compilationOutputDir)
                mainComposeCompileTasks.add(compileTaskProvider)
                expectedStabilityTargets.add(targetSubdir)
            }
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
                                    |// Browser tests using Skia directly (e.g. ColorFilter.tint inside runTest) also
                                    |// require loadedWasm._ to be initialized before startUnitTests() runs.
                                    |await awaitSkiko;
                                    |if (_nodeSkikoWasm) {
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

abstract class VerifyComposeStabilityTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val reportDirectories: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val mainKotlinSources: ConfigurableFileCollection

    @get:Input abstract val expectedTargets: ListProperty<String>

    @TaskAction
    fun verify() {
        val expected = expectedTargets.get().sorted()
        val dirs = reportDirectories.files.sortedBy { it.path }
        if (dirs.isEmpty()) {
            throw GradleException(
                "verifyComposeStability found no Compose compiler report directories."
            )
        }
        val visibility =
            collectKotlinVisibility(
                mainKotlinSources.files.filter { it.isFile && it.extension == "kt" }
            )
        val violations = mutableListOf<String>()
        val targetSummaries = mutableListOf<String>()

        for (dir in dirs) {
            val targetName = dir.parentFile?.name ?: dir.name
            val files = dir.listFiles()?.sortedBy { it.name }.orEmpty()
            val classesFile = files.firstOrNull { it.name.endsWith("-classes.txt") }
            val composablesFile = files.firstOrNull { it.name.endsWith("-composables.txt") }
            if (classesFile == null || composablesFile == null) {
                violations.add(
                    "[$targetName] Missing Compose compiler report files in ${dir.path} " +
                        "(found: ${files.map { it.name }})"
                )
                continue
            }
            val classCount = verifyClassesReport(targetName, classesFile, visibility, violations)
            val composableCount =
                verifyComposablesReport(targetName, composablesFile, visibility, violations)
            if (classCount == 0 || composableCount == 0) {
                violations.add(
                    "[$targetName] Empty stability report (classes=$classCount, " +
                        "composables=$composableCount)"
                )
            }
            targetSummaries.add("$targetName(classes=$classCount, composables=$composableCount)")
        }

        val observedTargets = dirs.map { it.parentFile?.name ?: it.name }.toSet()
        val missingTargets = expected.filter { it !in observedTargets }
        if (missingTargets.isNotEmpty()) {
            violations.add("Missing stability reports for expected targets: $missingTargets")
        }

        if (violations.isNotEmpty()) {
            val formatted = violations.joinToString(separator = "\n  - ", prefix = "  - ")
            throw GradleException(
                "Compose stability verification failed (${violations.size} violation(s)):\n" +
                    formatted
            )
        }
        logger.lifecycle(
            "verifyComposeStability passed across ${targetSummaries.size} targets: " +
                targetSummaries.joinToString(", ")
        )
    }

    private sealed interface ComposeScopeFrame {
        data class TypeFrame(val fqn: String, val isNonPublic: Boolean) : ComposeScopeFrame

        data object OtherFrame : ComposeScopeFrame
    }

    private data class ComposeVisibilityIndex(
        val nonPublicTypes: Set<String>,
        val nonPublicFunctions: Set<String>,
    )

    private fun verifyClassesReport(
        targetName: String,
        classesFile: File,
        visibility: ComposeVisibilityIndex,
        violations: MutableList<String>,
    ): Int {
        val headerRegex =
            Regex(
                """^(unstable|runtime|stable)\s+(?:class|interface|object|enum class)\s+([^\s{]+)\s*\{$"""
            )
        val lines = classesFile.readLines(StandardCharsets.UTF_8)
        var classCount = 0
        for (line in lines) {
            val match = headerRegex.matchEntire(line.trim()) ?: continue
            classCount++
            val stability = match.groupValues[1]
            val fqName = match.groupValues[2]
            if (!fqName.startsWith(GLIDE_COMPOSE_PACKAGE_PREFIX)) {
                continue
            }
            if (fqName in visibility.nonPublicTypes) {
                continue
            }
            if (fqName in INTENTIONAL_MUTABLE_PUBLIC_CLASSES) {
                continue
            }
            if (stability != "stable") {
                violations.add(
                    "[$targetName] Public type '$fqName' has stability '$stability' " +
                        "(expected 'stable'; add @Immutable/@Stable or move immutable value " +
                        "types to compose-stability.conf)"
                )
            }
        }
        return classCount
    }

    private fun verifyComposablesReport(
        targetName: String,
        composablesFile: File,
        visibility: ComposeVisibilityIndex,
        violations: MutableList<String>,
    ): Int {
        val startRegex = Regex("""^(.*?\bfun\s+)([^\s(]+)\((.*)$""")
        val closeRegex = Regex("""^\)(?::\s*(.+))?$""")
        val paramRegex = Regex("""^(?:(stable|unstable)\s+)?([^\s:]+):\s*(.+?)(?:\s*=.*)?$""")
        val lines = composablesFile.readLines(StandardCharsets.UTF_8)
        var composableCount = 0
        var i = 0

        while (i < lines.size) {
            val line = lines[i]
            val startMatch = startRegex.matchEntire(line)
            if (startMatch == null) {
                i++
                continue
            }
            composableCount++
            val modifierPrefix = startMatch.groupValues[1]
            val fqName = startMatch.groupValues[2]
            val remainder = startMatch.groupValues[3]
            val paramLines = mutableListOf<String>()
            var returnTypeSuffix = ""
            if (remainder.trim() == ")") {
                i++
            } else {
                var j = i + 1
                while (j < lines.size) {
                    val closeMatch = closeRegex.matchEntire(lines[j].trim())
                    if (closeMatch != null) {
                        returnTypeSuffix = closeMatch.groupValues[1].trim()
                        j++
                        break
                    }
                    paramLines.add(lines[j])
                    j++
                }
                i = j
            }

            if (!fqName.startsWith(GLIDE_COMPOSE_PACKAGE_PREFIX)) {
                continue
            }
            val enclosingType = fqName.substringBeforeLast('.')
            if (
                fqName in visibility.nonPublicFunctions ||
                    enclosingType in visibility.nonPublicTypes
            ) {
                continue
            }

            val modifiers = modifierPrefix.trim().split(Regex("""\s+""")).toSet()
            val isInline = "inline" in modifiers
            val isRestartable = "restartable" in modifiers
            val isSkippable = "skippable" in modifiers
            val isValueReturning =
                returnTypeSuffix.isNotEmpty() || fqName in KNOWN_VALUE_RETURNING_COMPOSABLES

            if (!isInline && !isValueReturning && (!isRestartable || !isSkippable)) {
                violations.add(
                    "[$targetName] Public @Composable '$fqName' must be restartable " +
                        "skippable (header: '${line.trim()}')"
                )
            }

            for (rawParam in paramLines) {
                val trimmedParam = rawParam.trim()
                if (trimmedParam.isEmpty()) continue
                val paramMatch = paramRegex.matchEntire(trimmedParam)
                if (paramMatch == null) {
                    violations.add(
                        "[$targetName] Could not parse parameter '$trimmedParam' in '$fqName'"
                    )
                    continue
                }
                val stabilityTag = paramMatch.groupValues[1]
                val paramName = paramMatch.groupValues[2]
                val paramType = paramMatch.groupValues[3].trim()
                val paramKey = fqName to paramName

                when (stabilityTag) {
                    "stable" -> Unit
                    "unstable" -> {
                        if (paramKey !in ALLOWED_UNSTABLE_COMPOSABLE_PARAMS) {
                            violations.add(
                                "[$targetName] Public @Composable '$fqName' has unstable " +
                                    "parameter '$paramName: $paramType'"
                            )
                        }
                    }
                    else -> {
                        if (paramType !in ALLOWED_RUNTIME_PARAM_TYPES) {
                            violations.add(
                                "[$targetName] Public @Composable '$fqName' parameter " +
                                    "'$paramName: $paramType' is missing 'stable' stability " +
                                    "classification"
                            )
                        }
                    }
                }
            }
        }
        return composableCount
    }

    private fun stripKotlinCommentsAndStrings(source: String): String {
        val out = StringBuilder(source.length)
        var i = 0
        val n = source.length
        while (i < n) {
            val c = source[i]
            val next = if (i + 1 < n) source[i + 1] else '\u0000'
            when {
                c == '/' && next == '/' -> {
                    i += 2
                    while (i < n && source[i] != '\n') {
                        out.append(' ')
                        i++
                    }
                }
                c == '/' && next == '*' -> {
                    var depth = 1
                    out.append("  ")
                    i += 2
                    while (i < n && depth > 0) {
                        val cur = source[i]
                        val nxt = if (i + 1 < n) source[i + 1] else '\u0000'
                        if (cur == '/' && nxt == '*') {
                            depth++
                            out.append("  ")
                            i += 2
                        } else if (cur == '*' && nxt == '/') {
                            depth--
                            out.append("  ")
                            i += 2
                        } else {
                            out.append(if (cur == '\n') '\n' else ' ')
                            i++
                        }
                    }
                }
                c == '"' && source.startsWith("\"\"\"", i) -> {
                    out.append("   ")
                    i += 3
                    while (i < n && !source.startsWith("\"\"\"", i)) {
                        out.append(if (source[i] == '\n') '\n' else ' ')
                        i++
                    }
                    if (i < n) {
                        out.append("   ")
                        i += 3
                    }
                }
                c == '"' -> {
                    out.append(' ')
                    i++
                    while (i < n && source[i] != '"') {
                        if (source[i] == '\\' && i + 1 < n) {
                            out.append("  ")
                            i += 2
                        } else {
                            out.append(if (source[i] == '\n') '\n' else ' ')
                            i++
                        }
                    }
                    if (i < n) {
                        out.append(' ')
                        i++
                    }
                }
                c == '\'' -> {
                    out.append(' ')
                    i++
                    while (i < n && source[i] != '\'') {
                        if (source[i] == '\\' && i + 1 < n) {
                            out.append("  ")
                            i += 2
                        } else {
                            out.append(' ')
                            i++
                        }
                    }
                    if (i < n) {
                        out.append(' ')
                        i++
                    }
                }
                else -> {
                    out.append(c)
                    i++
                }
            }
        }
        return out.toString()
    }

    private fun tokenizeKotlin(cleanSource: String): List<String> {
        val tokens = ArrayList<String>(cleanSource.length / 4)
        var i = 0
        val n = cleanSource.length
        val singleCharTokens =
            setOf('@', '(', ')', '{', '}', '[', ']', '<', '>', ':', ';', '.', '=')
        while (i < n) {
            val c = cleanSource[i]
            when {
                c.isWhitespace() -> i++
                c == '_' || c.isLetter() -> {
                    val start = i
                    i++
                    while (i < n && (cleanSource[i] == '_' || cleanSource[i].isLetterOrDigit())) {
                        i++
                    }
                    tokens.add(cleanSource.substring(start, i))
                }
                c in singleCharTokens -> {
                    tokens.add(c.toString())
                    i++
                }
                else -> i++
            }
        }
        return tokens
    }

    private fun skipAngleBrackets(tokens: List<String>, startIndex: Int): Int {
        if (startIndex >= tokens.size || tokens[startIndex] != "<") {
            return startIndex
        }
        var depth = 0
        var i = startIndex
        while (i < tokens.size) {
            when (tokens[i]) {
                "<" -> depth++
                ">" -> {
                    depth--
                    if (depth == 0) {
                        return i + 1
                    }
                }
            }
            i++
        }
        return i
    }

    private fun isIdentifierToken(token: String): Boolean =
        token.isNotEmpty() && (token[0] == '_' || token[0].isLetter())

    private fun collectKotlinVisibility(sourceFiles: Collection<File>): ComposeVisibilityIndex {
        val nonPublicTypes = linkedSetOf<String>()
        val nonPublicFunctions = linkedSetOf<String>()

        for (file in sourceFiles) {
            val tokens =
                tokenizeKotlin(stripKotlinCommentsAndStrings(file.readText(StandardCharsets.UTF_8)))
            var packageName = ""
            val braceStack = ArrayDeque<ComposeScopeFrame>()
            var parenDepth = 0
            var bracketDepth = 0
            val modifiers = mutableSetOf<String>()
            var pendingTypeFrame: ComposeScopeFrame.TypeFrame? = null
            var i = 0

            while (i < tokens.size) {
                val token = tokens[i]
                val atMemberOrTopLevel =
                    parenDepth == 0 &&
                        bracketDepth == 0 &&
                        braceStack.all { it is ComposeScopeFrame.TypeFrame }
                val currentTypeFrame = braceStack.lastOrNull() as? ComposeScopeFrame.TypeFrame
                val enclosingNonPublic = currentTypeFrame?.isNonPublic == true

                if (token == "package" && braceStack.isEmpty() && parenDepth == 0) {
                    val parts = mutableListOf<String>()
                    var j = i + 1
                    while (j < tokens.size && isIdentifierToken(tokens[j])) {
                        parts.add(tokens[j])
                        j++
                        if (j < tokens.size && tokens[j] == ".") {
                            j++
                        } else {
                            break
                        }
                    }
                    packageName = parts.joinToString(".")
                    i = j
                    continue
                }

                if (atMemberOrTopLevel) {
                    when {
                        token == "@" -> {
                            pendingTypeFrame = null
                            i++
                            while (i < tokens.size && isIdentifierToken(tokens[i])) {
                                i++
                                if (i < tokens.size && tokens[i] == ".") {
                                    i++
                                } else {
                                    break
                                }
                            }
                            if (i < tokens.size && tokens[i] == "(") {
                                var localDepth = 0
                                while (i < tokens.size) {
                                    if (tokens[i] == "(") localDepth++
                                    else if (tokens[i] == ")") {
                                        localDepth--
                                        if (localDepth == 0) {
                                            i++
                                            break
                                        }
                                    }
                                    i++
                                }
                            }
                            continue
                        }
                        token in STABILITY_MODIFIER_KEYWORDS -> {
                            val nextToken = tokens.getOrNull(i + 1)
                            val isCtorModifier =
                                pendingTypeFrame != null &&
                                    token in VISIBILITY_ONLY_MODIFIERS &&
                                    nextToken == "constructor"
                            if (!isCtorModifier) {
                                pendingTypeFrame = null
                                modifiers.add(token)
                            }
                            i++
                            continue
                        }
                        token in setOf("val", "var", "typealias", "init") -> {
                            pendingTypeFrame = null
                            modifiers.clear()
                            i++
                            continue
                        }
                        token in setOf("class", "interface", "object") -> {
                            val next = tokens.getOrNull(i + 1)
                            val isAnonymousObject =
                                token == "object" && (next == ":" || next == "{")
                            val isCompanion = token == "object" && "companion" in modifiers
                            val name =
                                when {
                                    isCompanion && (next == null || !isIdentifierToken(next)) ->
                                        "Companion"
                                    next != null && isIdentifierToken(next) -> next
                                    else -> null
                                }
                            if (!isAnonymousObject && name != null) {
                                val prefix = currentTypeFrame?.fqn ?: packageName
                                val fqn = if (prefix.isEmpty()) name else "$prefix.$name"
                                val declNonPublic =
                                    enclosingNonPublic ||
                                        "internal" in modifiers ||
                                        "private" in modifiers ||
                                        "protected" in modifiers
                                if (declNonPublic) {
                                    nonPublicTypes.add(fqn)
                                }
                                pendingTypeFrame = ComposeScopeFrame.TypeFrame(fqn, declNonPublic)
                            } else {
                                pendingTypeFrame = null
                            }
                            modifiers.clear()
                            i += if (!isAnonymousObject && name != null && next == name) 2 else 1
                            continue
                        }
                        token == "fun" -> {
                            pendingTypeFrame = null
                            var j = skipAngleBrackets(tokens, i + 1)
                            val segments = mutableListOf<String>()
                            while (j < tokens.size && isIdentifierToken(tokens[j])) {
                                segments.add(tokens[j])
                                j = skipAngleBrackets(tokens, j + 1)
                                if (j < tokens.size && tokens[j] == ".") {
                                    j++
                                } else {
                                    break
                                }
                            }
                            if (segments.isNotEmpty() && j < tokens.size && tokens[j] == "(") {
                                val fnPath = segments.joinToString(".")
                                val prefix = currentTypeFrame?.fqn ?: packageName
                                val fqn = if (prefix.isEmpty()) fnPath else "$prefix.$fnPath"
                                val declNonPublic =
                                    enclosingNonPublic ||
                                        "internal" in modifiers ||
                                        "private" in modifiers ||
                                        "protected" in modifiers
                                if (declNonPublic) {
                                    nonPublicFunctions.add(fqn)
                                }
                            }
                            modifiers.clear()
                            i = j
                            continue
                        }
                    }
                }

                when (token) {
                    "(" -> parenDepth++
                    ")" -> if (parenDepth > 0) parenDepth--
                    "[" -> bracketDepth++
                    "]" -> if (bracketDepth > 0) bracketDepth--
                    ";" -> {
                        if (parenDepth == 0 && bracketDepth == 0) {
                            pendingTypeFrame = null
                            modifiers.clear()
                        }
                    }
                    "{" -> {
                        val pushType =
                            if (atMemberOrTopLevel && pendingTypeFrame != null) {
                                pendingTypeFrame
                            } else {
                                ComposeScopeFrame.OtherFrame
                            }
                        braceStack.addLast(pushType)
                        pendingTypeFrame = null
                        modifiers.clear()
                    }
                    "}" -> {
                        if (braceStack.isNotEmpty()) {
                            braceStack.removeLast()
                        }
                        pendingTypeFrame = null
                        modifiers.clear()
                    }
                }
                i++
            }
        }
        return ComposeVisibilityIndex(nonPublicTypes, nonPublicFunctions)
    }

    private companion object {
        const val GLIDE_COMPOSE_PACKAGE_PREFIX = "com.bumptech.glide.compose."

        val STABILITY_MODIFIER_KEYWORDS =
            setOf(
                "public",
                "internal",
                "private",
                "protected",
                "sealed",
                "open",
                "abstract",
                "data",
                "enum",
                "value",
                "annotation",
                "companion",
                "expect",
                "actual",
                "inline",
                "noinline",
                "crossinline",
                "operator",
                "infix",
                "override",
                "suspend",
                "tailrec",
                "external",
                "inner",
                "final",
                "vararg",
            )

        val VISIBILITY_ONLY_MODIFIERS = setOf("public", "internal", "private", "protected")

        val INTENTIONAL_MUTABLE_PUBLIC_CLASSES =
            setOf(
                // Mutable @GlideRequestDsl-style builder; never passed to @Composables.
                "com.bumptech.glide.compose.GlideRequestOptionsBuilder",
                // Imperative CoreGifDecoder frame cursor wrapped inside @Stable
                // AnimatedImagePainter.
                "com.bumptech.glide.compose.CoreGifFrameSource",
            )

        // Compose Compiler only marks Unit-returning composables restartable/skippable; factory
        // remember* helpers return values directly and cannot skip.
        val KNOWN_VALUE_RETURNING_COMPOSABLES =
            setOf(
                "com.bumptech.glide.compose.rememberGlidePainter",
                "com.bumptech.glide.compose.rememberGlideLifecycleState",
                "com.bumptech.glide.compose.rememberGlideRequestManager",
                "com.bumptech.glide.compose.rememberGlideLazyListPreloader",
                "com.bumptech.glide.compose.rememberGlideLazyGridPreloader",
                "com.bumptech.glide.compose.rememberGlidePreloadingData",
                "com.bumptech.glide.compose.GlidePreloadingData.get",
            )

        val ALLOWED_UNSTABLE_COMPOSABLE_PARAMS =
            setOf(
                // Arbitrary user model type (Strong Skipping checks instance identity).
                "com.bumptech.glide.compose.GlideImage" to "model",
                "com.bumptech.glide.compose.GlideSubcomposition" to "model",
                "com.bumptech.glide.compose.rememberGlidePainter" to "model",
                // Intentionally mutable engine/cache/pool holder; excluded from stability.conf.
                "com.bumptech.glide.compose.rememberGlideRequestManager" to "glideCore",
            )

        val ALLOWED_RUNTIME_PARAM_TYPES =
            setOf(
                // Compose UI Painter lacks @Stable upstream; runtime-checked by Compose.
                "Painter?",
                // Unconstrained Kotlin collection + generic element type in preloader factories.
                "List<DataT>",
            )
    }
}

val verifyComposeStability =
    tasks.register<VerifyComposeStabilityTask>("verifyComposeStability") {
        group = "verification"
        description =
            "Verifies Compose compiler class and composable stability reports across all targets."
        dependsOn(mainComposeCompileTasks)
        reportDirectories.from(mainComposeReportDirs)
        expectedTargets.set(expectedStabilityTargets)
        kotlin.sourceSets
            .matching { it.name.endsWith("Main") }
            .configureEach {
                mainKotlinSources.from(
                    kotlin.sourceDirectories.asFileTree.matching { include("**/*.kt") }
                )
            }
    }

tasks.named("check").configure {
    dependsOn(verifyKmpClasspath)
    dependsOn(verifyGlideComposeClasspathIsolation)
    dependsOn(verifyComposeStability)
}

val glideComposeSamplesDir = layout.projectDirectory.dir("samples/src/commonMain/kotlin")

val jvmMainCompilation = kotlin.jvm().compilations.getByName("main")

val samplesCompilation =
    kotlin.jvm().compilations.create("samples") {
        defaultSourceSet {
            kotlin.setSrcDirs(listOf(glideComposeSamplesDir))
            dependencies {
                implementation(jvmMainCompilation.output.classesDirs)
                implementation(project(":glide-core"))
                implementation(libs.compose.mp.runtime)
                implementation(libs.compose.mp.foundation)
                implementation(libs.compose.mp.ui)
                implementation(libs.compose.mp.animation.core)
            }
        }
        compileTaskProvider.configure {
            compilerOptions { freeCompilerArgs.add("-Xexplicit-api=disable") }
        }
    }

tasks.named("check").configure { dependsOn(samplesCompilation.compileTaskProvider) }

tasks
    .matching { it.name.startsWith("dokkaGenerate") }
    .configureEach { dependsOn(samplesCompilation.compileTaskProvider) }

dokka { dokkaSourceSets.named("commonMain") { samples.from(glideComposeSamplesDir) } }
