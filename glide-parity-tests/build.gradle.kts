import com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget
import com.ncorti.ktfmt.gradle.tasks.KtfmtBaseTask
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.zip.ZipFile
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.testing.Test
import org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi
import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.TestExecutable
import org.jetbrains.kotlin.gradle.targets.js.ir.DefaultIncrementalSyncTask
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile
import org.jetbrains.kotlin.gradle.tasks.KotlinNativeCompile

plugins {
    id("glide.kmp.library")
    id("org.jetbrains.kotlin.plugin.compose")
}

/**
 * Configuration-cache-safe generator that embeds all 31 binary Glide test fixtures (18 EXIF JPEGs,
 * 2 header-parser JPEGs, and 11 GIF fixtures) into chunked Base64 Kotlin `commonTest` sources so
 * JVM, Android Robolectric, iOS Simulator, and WasmJs headless Chromium decode the exact same bytes
 * with zero filesystem hacks and zero skipped fixtures.
 */
@CacheableTask
abstract class GenerateParityFixturesTask : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val exifSamplesDir: DirectoryProperty

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val extraJpegFiles: ConfigurableFileCollection

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val gifFixturesDir: DirectoryProperty

    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val outRoot = outputDir.get().asFile
        val pkgDir = File(outRoot, "com/bumptech/glide/parity/fixtures")
        if (outRoot.exists()) {
            outRoot.deleteRecursively()
        }
        pkgDir.mkdirs()

        val fixtures = linkedMapOf<String, File>()

        val exifDir = exifSamplesDir.get().asFile
        val exifFiles =
            exifDir
                .listFiles { file -> file.isFile && file.name.endsWith(".jpg") }
                ?.sortedBy { it.name }
                .orEmpty()
        if (exifFiles.size != EXPECTED_EXIF_FIXTURE_COUNT) {
            throw GradleException(
                "Expected $EXPECTED_EXIF_FIXTURE_COUNT EXIF sample JPEGs in $exifDir, " +
                    "found ${exifFiles.size}"
            )
        }
        for (file in exifFiles) {
            fixtures["exifsamples/${file.name}"] = file
        }

        val extraJpegs = extraJpegFiles.files.filter { it.isFile }.sortedBy { it.name }
        if (extraJpegs.size != EXPECTED_EXTRA_JPEG_COUNT) {
            throw GradleException(
                "Expected $EXPECTED_EXTRA_JPEG_COUNT extra JPEG fixtures, found ${extraJpegs.size}"
            )
        }
        for (file in extraJpegs) {
            fixtures["library/${file.name}"] = file
        }

        val gifDir = gifFixturesDir.get().asFile
        val gifFiles =
            gifDir
                .listFiles { file -> file.isFile && file.name.endsWith(".gif") }
                ?.sortedBy { it.name }
                .orEmpty()
        if (gifFiles.size != EXPECTED_GIF_FIXTURE_COUNT) {
            throw GradleException(
                "Expected $EXPECTED_GIF_FIXTURE_COUNT GIF fixtures in $gifDir, " +
                    "found ${gifFiles.size}"
            )
        }
        for (file in gifFiles) {
            fixtures["gif/${file.name}"] = file
        }

        val encoder = Base64.getEncoder()
        val entries = mutableListOf<Triple<String, String, Int>>()

        for ((logicalPath, file) in fixtures) {
            val rawBytes = file.readBytes()
            val encoded = encoder.encodeToString(rawBytes)
            val objectName = toSafeObjectName(logicalPath)
            entries.add(Triple(logicalPath, objectName, rawBytes.size))
            writeFixtureSourceFile(pkgDir, objectName, encoded)
        }

        writeRegistryFile(pkgDir, entries)
    }

    private fun toSafeObjectName(logicalPath: String): String {
        val sanitized = logicalPath.replace(Regex("[^A-Za-z0-9]"), "_")
        return "Fixture_$sanitized"
    }

    private fun writeFixtureSourceFile(pkgDir: File, objectName: String, base64: String) {
        val sb = StringBuilder(base64.length + 1024)
        sb.appendLine("package com.bumptech.glide.parity.fixtures")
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
        File(pkgDir, "$objectName.kt").writeText(sb.toString(), Charsets.UTF_8)
    }

    private fun writeRegistryFile(pkgDir: File, entries: List<Triple<String, String, Int>>) {
        val sb = StringBuilder()
        sb.appendLine("package com.bumptech.glide.parity.fixtures")
        sb.appendLine()
        sb.appendLine("internal object ParityFixtures {")
        sb.appendLine("    const val TOTAL_FIXTURE_COUNT: Int = ${entries.size}")
        sb.appendLine()
        sb.appendLine("    val allNames: List<String> = listOf(")
        for ((logicalPath, _, _) in entries) {
            sb.appendLine("        \"$logicalPath\",")
        }
        sb.appendLine("    )")
        sb.appendLine()
        sb.appendLine("    fun load(path: String): ByteArray =")
        sb.appendLine("        when (path) {")
        for ((logicalPath, objectName, _) in entries) {
            sb.appendLine("            \"$logicalPath\" -> $objectName.bytes()")
        }
        sb.appendLine(
            "            else -> throw IllegalArgumentException(\"Unknown parity fixture: \$path\")"
        )
        sb.appendLine("        }")
        sb.appendLine()
        sb.appendLine("    fun loadExifSample(fileName: String): ByteArray =")
        sb.appendLine("        load(\"exifsamples/\$fileName\")")
        sb.appendLine()
        sb.appendLine("    fun loadLibraryJpeg(fileName: String): ByteArray =")
        sb.appendLine("        load(\"library/\$fileName\")")
        sb.appendLine()
        sb.appendLine("    fun loadGif(fileName: String): ByteArray =")
        sb.appendLine("        load(\"gif/\$fileName\")")
        sb.appendLine("}")
        File(pkgDir, "ParityFixtures.kt").writeText(sb.toString(), Charsets.UTF_8)
    }

    companion object {
        private const val EXPECTED_EXIF_FIXTURE_COUNT = 18
        private const val EXPECTED_EXTRA_JPEG_COUNT = 2
        private const val EXPECTED_GIF_FIXTURE_COUNT = 11
        // Multiple of 4 so every chunk is an independently valid Base64 block (< 65535 UTF-8
        // limit).
        private const val BASE64_CHUNK_CHARS = 16_384
    }
}

val repoRootDir = isolated.rootProject.projectDirectory

val generateParityFixtures =
    tasks.register<GenerateParityFixturesTask>("generateParityFixtures") {
        group = "build"
        description =
            "Generates configuration-cache-safe Base64 commonTest fixture loaders for all 31 " +
                "Glide parity test images."
        exifSamplesDir.set(repoRootDir.dir("exifsamples"))
        extraJpegFiles.from(
            repoRootDir.file("library/test/src/test/resources/issue387_rotated_jpeg.jpg"),
            repoRootDir.file("library/test/src/test/resources/short_exif_sample.jpg"),
        )
        gifFixturesDir.set(repoRootDir.dir("third_party/gif_decoder/src/test/resources"))
        outputDir.set(layout.buildDirectory.dir("generated/parityFixtures/commonTest/kotlin"))
    }

/**
 * Generates a test-only Info.plist embedded via `-sectcreate __TEXT __info_plist` into Apple native
 * test executables so `NSURLSession` loopback HTTP parity tests can reach `127.0.0.1` / `localhost`
 * under macOS and iOS Simulator App Transport Security without relaxing public HTTPS enforcement.
 */
@CacheableTask
abstract class GenerateAppleTestInfoPlistTask : DefaultTask() {
    @get:Input abstract val bundleIdentifier: Property<String>

    @get:Input abstract val bundleName: Property<String>

    @get:OutputFile abstract val outputFile: RegularFileProperty

    @TaskAction
    fun generate() {
        val outFile = outputFile.get().asFile
        outFile.parentFile?.mkdirs()
        val id = escapeXml(bundleIdentifier.get())
        val name = escapeXml(bundleName.get())
        val plist =
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
            <plist version="1.0">
            <dict>
                <key>CFBundleIdentifier</key>
                <string>$id</string>
                <key>CFBundleInfoDictionaryVersion</key>
                <string>6.0</string>
                <key>CFBundleName</key>
                <string>$name</string>
                <key>NSAppTransportSecurity</key>
                <dict>
                    <key>NSAllowsLocalNetworking</key>
                    <true/>
                    <key>NSExceptionDomains</key>
                    <dict>
                        <key>127.0.0.1</key>
                        <dict>
                            <key>NSExceptionAllowsInsecureHTTPLoads</key>
                            <true/>
                        </dict>
                        <key>localhost</key>
                        <dict>
                            <key>NSExceptionAllowsInsecureHTTPLoads</key>
                            <true/>
                        </dict>
                    </dict>
                </dict>
            </dict>
            </plist>
            """
                .trimIndent() + "\n"
        outFile.writeText(plist, StandardCharsets.UTF_8)
    }

    private fun escapeXml(value: String): String =
        value
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")
}

val appleTestInfoPlistFile = layout.buildDirectory.file("generated/appleTestInfo/TestInfo.plist")

val generateAppleTestInfoPlist =
    tasks.register<GenerateAppleTestInfoPlistTask>("generateAppleTestInfoPlist") {
        group = "build"
        description =
            "Generates a test-only Info.plist with ATS local-networking exceptions for Apple " +
                "parity test executables."
        bundleIdentifier.set("com.bumptech.glide.parity.tests")
        bundleName.set("GlideParityTests")
        outputFile.set(appleTestInfoPlistFile)
    }

kotlin {
    compilerOptions { freeCompilerArgs.add("-Xexpect-actual-classes") }

    android {
        namespace = "com.bumptech.glide.parity"
        compileSdk = libs.versions.compile.sdk.version.get().toInt()
        minSdk = libs.versions.min.sdk.version.get().toInt()
        withHostTest { isIncludeAndroidResources = true }
    }

    jvm()
    val iosArm64Target = iosArm64()
    val iosSimulatorArm64Target = iosSimulatorArm64()
    val macosArm64Target = macosArm64()

    listOf(iosArm64Target, iosSimulatorArm64Target, macosArm64Target).forEach { target ->
        target.binaries.withType(TestExecutable::class.java).configureEach {
            linkerOpts(
                "-sectcreate",
                "__TEXT",
                "__info_plist",
                appleTestInfoPlistFile.get().asFile.absolutePath,
            )
            linkTaskProvider.configure {
                dependsOn(generateAppleTestInfoPlist)
                inputs
                    .file(generateAppleTestInfoPlist.flatMap { it.outputFile })
                    .withPathSensitivity(PathSensitivity.RELATIVE)
            }
        }
    }

    @OptIn(ExperimentalWasmDsl::class)
    wasmJs { browser { testTask { useKarma { useChromeHeadlessNoSandbox() } } } }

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
            implementation(project(":glide-core"))
            implementation(project(":glide-compose"))
            implementation(project(":glide-ktor"))
        }
        commonTest {
            kotlin.srcDir(generateParityFixtures.flatMap { it.outputDir })
            dependencies {
                implementation(project(":glide-core"))
                implementation(project(":glide-compose"))
                implementation(project(":glide-ktor"))
                implementation(libs.okio)
                implementation(libs.coroutines.core)
                implementation(libs.coroutines.test)
                implementation(libs.kotlin.test)
                implementation(libs.ktor.client.core)
                implementation(libs.ktor.client.mock)
                implementation(libs.compose.mp.runtime)
                implementation(libs.compose.mp.foundation)
                implementation(libs.compose.mp.ui)
                implementation(libs.compose.mp.animation.core)
                implementation(libs.compose.mp.ui.test)
            }
        }
        getByName("jvmCommonTest").dependencies { implementation(libs.ktor.client.cio) }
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

abstract class UnpackParitySkikoWasmTask : DefaultTask() {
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
                        val text =
                            zip.getInputStream(entry).bufferedReader(StandardCharsets.UTF_8).use {
                                it.readText()
                            }
                        dest.writeText(text, StandardCharsets.UTF_8)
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
    tasks.registering(UnpackParitySkikoWasmTask::class) {
        runtimeArchives.from(skikoWasmRuntime)
        outputDirectory.set(layout.buildDirectory.dir("skiko-wasm-runtime"))
    }

tasks
    .named<DefaultIncrementalSyncTask>("wasmJsTestTestDevelopmentExecutableCompileSync")
    .configure { from.from(unpackSkikoWasmRuntime.flatMap { it.outputDirectory }) }

val legacyJetbrainsLifecycleGroup =
    listOf("org", "jetbrains", "androidx", "lifecycle").joinToString(".")

configurations.configureEach { exclude(group = legacyJetbrainsLifecycleGroup) }

// Exclude generated fixture files from ktfmt checks.
tasks.withType<KtfmtBaseTask>().configureEach { exclude("**/generated/**") }

tasks
    .matching { it.name.contains("Lint", ignoreCase = true) }
    .configureEach { dependsOn(generateParityFixtures) }

// Internal test-only module: excluded from Dokka, Maven publishing, and public ABI dumps.
tasks
    .matching { it.name == "checkKotlinAbi" || it.name == "checkAbi" }
    .configureEach { enabled = false }
