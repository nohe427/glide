import com.android.build.api.attributes.BuildTypeAttr
import java.io.File
import java.util.zip.ZipFile
import javax.inject.Inject
import kotlinx.benchmark.gradle.JvmBenchmarkTarget
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.artifacts.type.ArtifactTypeDefinition
import org.gradle.api.attributes.Category
import org.gradle.api.attributes.Usage
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.FileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.jvm.tasks.Jar
import org.gradle.process.CommandLineArgumentProvider
import org.gradle.process.ExecOperations
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile

plugins {
    id("glide.base")
    kotlin("multiplatform")
    id("glide.quality.kotlin")
    alias(libs.plugins.kotlinx.benchmark)
}

abstract class ExtractAndroidClassesTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val libraryInputs: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val diskLruCacheInputs: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val gifDecoderInputs: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val androidxCoreInputs: ConfigurableFileCollection

    @get:OutputFile abstract val libraryClassesJar: RegularFileProperty

    @get:OutputFile abstract val diskLruCacheClassesJar: RegularFileProperty

    @get:OutputFile abstract val gifDecoderClassesJar: RegularFileProperty

    @get:OutputFile abstract val androidxCoreClassesJar: RegularFileProperty

    @TaskAction
    fun extractAll() {
        extractArtifact(libraryInputs.files, libraryClassesJar.get().asFile, ":library")
        extractArtifact(
            diskLruCacheInputs.files,
            diskLruCacheClassesJar.get().asFile,
            ":third_party:disklrucache",
        )
        extractArtifact(
            gifDecoderInputs.files,
            gifDecoderClassesJar.get().asFile,
            ":third_party:gif_decoder",
        )
        extractArtifact(
            androidxCoreInputs.files,
            androidxCoreClassesJar.get().asFile,
            "androidx.core:core",
        )
    }

    private fun extractArtifact(files: Set<File>, destJar: File, label: String) {
        if (files.size != 1) {
            throw GradleException(
                "Expected exactly 1 artifact for $label, found ${files.size}: $files"
            )
        }
        val source = files.single()
        destJar.parentFile?.mkdirs()
        when (source.extension.lowercase()) {
            "jar" -> source.copyTo(destJar, overwrite = true)
            "aar" -> {
                ZipFile(source).use { zip ->
                    val classesEntry =
                        zip.getEntry("classes.jar")
                            ?: throw GradleException(
                                "Missing classes.jar inside AAR ${source.absolutePath} for $label"
                            )
                    zip.getInputStream(classesEntry).use { input ->
                        destJar.outputStream().use { output -> input.copyTo(output) }
                    }
                }
            }
            else ->
                throw GradleException(
                    "Unsupported artifact extension '${source.extension}' for $label (${source.absolutePath})"
                )
        }
    }
}

abstract class VerifyBenchmarkRegressionTask : DefaultTask() {
    @get:Classpath abstract val runtimeClasspath: ConfigurableFileCollection

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val baselineFile: RegularFileProperty

    @get:Input abstract val benchmarkMode: Property<String>

    @get:Input @get:Optional abstract val explicitResultPath: Property<String>

    @get:Input @get:Optional abstract val githubStepSummaryPath: Property<String>

    @get:Internal abstract val reportsDir: DirectoryProperty

    @get:Input abstract val rootDirPath: Property<String>

    @get:Input abstract val projectDirPath: Property<String>

    @get:OutputFile abstract val reportMarkdownFile: RegularFileProperty

    @get:Inject abstract val execOperations: ExecOperations

    @TaskAction
    fun verify() {
        val cliArgs =
            mutableListOf(
                "--baseline",
                baselineFile.get().asFile.absolutePath,
                "--mode",
                benchmarkMode.get(),
                "--reports-dir",
                reportsDir.get().asFile.absolutePath,
                "--root-dir",
                rootDirPath.get(),
                "--project-dir",
                projectDirPath.get(),
                "--report-out",
                reportMarkdownFile.get().asFile.absolutePath,
            )
        val explicit = explicitResultPath.orNull?.trim()
        if (!explicit.isNullOrEmpty()) {
            cliArgs.add("--result")
            cliArgs.add(explicit)
        }
        val summaryPath = githubStepSummaryPath.orNull?.trim()
        if (!summaryPath.isNullOrEmpty()) {
            cliArgs.add("--step-summary")
            cliArgs.add(summaryPath)
        }

        val result =
            execOperations.javaexec {
                classpath = runtimeClasspath
                mainClass.set("com.bumptech.glide.benchmark.kmp.verify.BenchmarkRegressionCli")
                args(cliArgs)
                isIgnoreExitValue = true
            }
        if (result.exitValue != 0) {
            throw GradleException(
                "Benchmark regression verification failed (exit=${result.exitValue}). See summary above."
            )
        }
    }
}

fun createAndroidClassesInput(
    configName: String,
    notation: Any,
    useAndroidClassesJarView: Boolean,
): FileCollection {
    val cfg =
        configurations.create(configName).apply {
            isCanBeConsumed = false
            isCanBeResolved = true
            isTransitive = false
            if (useAndroidClassesJarView) {
                attributes {
                    attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
                    attribute(
                        BuildTypeAttr.ATTRIBUTE,
                        objects.named(BuildTypeAttr::class.java, "release"),
                    )
                }
            }
        }
    dependencies.add(cfg.name, notation)
    return if (useAndroidClassesJarView) {
        cfg.incoming
            .artifactView {
                attributes {
                    attribute(ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, "android-classes-jar")
                }
            }
            .files
    } else {
        cfg
    }
}

val libraryClassesInput =
    createAndroidClassesInput("benchmarkLibraryClasses", project(":library"), true)
val diskLruCacheClassesInput =
    createAndroidClassesInput(
        "benchmarkDiskLruCacheClasses",
        project(":third_party:disklrucache"),
        true,
    )
val gifDecoderClassesInput =
    createAndroidClassesInput(
        "benchmarkGifDecoderClasses",
        project(":third_party:gif_decoder"),
        true,
    )
val androidxCoreAarInput =
    createAndroidClassesInput("benchmarkAndroidxCoreAar", libs.androidx.core, false)

val extractAndroidClasses =
    tasks.register<ExtractAndroidClassesTask>("extractAndroidClasses") {
        group = "build"
        description =
            "Extracts compiled classes.jar artifacts from Android library dependencies for pure-JVM KMP benchmarking."
        libraryInputs.from(libraryClassesInput)
        diskLruCacheInputs.from(diskLruCacheClassesInput)
        gifDecoderInputs.from(gifDecoderClassesInput)
        androidxCoreInputs.from(androidxCoreAarInput)

        libraryClassesJar.set(
            layout.buildDirectory.file("extracted-android-jars/library-classes.jar")
        )
        diskLruCacheClassesJar.set(
            layout.buildDirectory.file("extracted-android-jars/disklrucache-classes.jar")
        )
        gifDecoderClassesJar.set(
            layout.buildDirectory.file("extracted-android-jars/gif_decoder-classes.jar")
        )
        androidxCoreClassesJar.set(
            layout.buildDirectory.file("extracted-android-jars/androidx-core-classes.jar")
        )
    }

val glideComposeFriends =
    configurations.create("benchmarkGlideComposeFriends").apply {
        isCanBeConsumed = false
        isCanBeResolved = true
        isTransitive = false
        attributes {
            attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
            attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_API))
            attribute(KotlinPlatformType.attribute, KotlinPlatformType.jvm)
        }
    }

dependencies { add(glideComposeFriends.name, project(":glide-compose")) }

kotlin {
    jvmToolchain(21)
    jvm()

    sourceSets {
        commonMain.dependencies {
            implementation(libs.kotlinx.benchmark.runtime)
            implementation(project(":glide-compose"))
            implementation(project(":glide-core"))
        }
        val jvmMain by getting {
            val isolatedRootDir = isolated.rootProject.projectDirectory
            resources.srcDir(isolatedRootDir.dir("library/test/src/test/resources").asFile)
            resources.srcDir(
                isolatedRootDir.dir("third_party/gif_decoder/src/test/resources").asFile
            )
            resources.srcDir(isolatedRootDir.dir("exifsamples").asFile)
            resources.include(
                "test.gif",
                "partial_gif_decode.gif",
                "white_black_row.gif",
                "transparent_disposal_background.gif",
                "Landscape_6.jpg",
            )
            dependencies {
                implementation(project(":annotation"))
                implementation(libs.androidx.collection)
                implementation(libs.androidx.annotation)
                implementation(libs.errorprone.annotations)
                implementation(libs.gson)
                implementation(libs.jmh.core)
                implementation(files(extractAndroidClasses.flatMap { it.libraryClassesJar }))
                implementation(files(extractAndroidClasses.flatMap { it.diskLruCacheClassesJar }))
                implementation(files(extractAndroidClasses.flatMap { it.gifDecoderClassesJar }))
                implementation(files(extractAndroidClasses.flatMap { it.androidxCoreClassesJar }))
            }
        }
        jvmTest.dependencies {
            implementation(libs.junit)
            implementation(libs.truth)
        }
    }
}

tasks.withType<KotlinJvmCompile>().configureEach { friendPaths.from(glideComposeFriends) }

benchmark {
    targets {
        register("jvm") {
            this as JvmBenchmarkTarget
            jmhVersion = libs.versions.jmh.get()
        }
    }
    configurations {
        register("smoke") {
            warmups = 3
            iterations = 5
            iterationTime = 500
            iterationTimeUnit = "ms"
            mode = "avgt"
            outputTimeUnit = "ns"
            reportFormat = "json"
            advanced("jvmForks", 1)
        }
        register("full") {
            warmups = 5
            iterations = 10
            iterationTime = 1000
            iterationTimeUnit = "ms"
            mode = "avgt"
            outputTimeUnit = "ns"
            reportFormat = "json"
            advanced("jvmForks", 2)
        }
    }
}

// Configure JMH -prof gc runner and stable JSON report copy path cleanly for Configuration Cache.
class StableReportArgumentProvider(@get:OutputFile val stableReportFile: RegularFileProperty) :
    CommandLineArgumentProvider {
    override fun asArguments(): Iterable<String> =
        listOf("-Dglide.benchmark.stableReport=${stableReportFile.get().asFile.absolutePath}")
}

// kotlinx.benchmark registers jvmSmokeBenchmark and jvmFullBenchmark inside its own afterEvaluate
// hook with mainClass = kotlinx.benchmark.jvm.JvmBenchmarkRunnerKt. Configuring them in a
// subsequent afterEvaluate via tasks.named<JavaExec> ensures our GcProfilerJmhRunnerKt mainClass
// and stable report path override wins at configuration time (Configuration Cache safe).
afterEvaluate {
    mapOf("jvmSmokeBenchmark" to "smoke", "jvmFullBenchmark" to "full").forEach {
        (taskName, profileDir) ->
        tasks.named<JavaExec>(taskName).configure {
            mainClass.set("com.bumptech.glide.benchmark.kmp.GcProfilerJmhRunnerKt")
            val stableOut =
                objects.fileProperty().apply {
                    set(layout.buildDirectory.file("reports/benchmarks/$profileDir/jvm/jvm.json"))
                }
            jvmArgumentProviders.add(StableReportArgumentProvider(stableOut))
        }
    }
}

tasks.register("smokeJvmBenchmark") {
    group = "benchmark"
    description = "Alias for :benchmark-kmp:jvmSmokeBenchmark."
    dependsOn("jvmSmokeBenchmark")
}

tasks.register("fullJvmBenchmark") {
    group = "benchmark"
    description = "Alias for :benchmark-kmp:jvmFullBenchmark."
    dependsOn("jvmFullBenchmark")
}

tasks.withType<Jar>().configureEach { duplicatesStrategy = DuplicatesStrategy.EXCLUDE }

val verifyBenchmarkRegression =
    tasks.register<VerifyBenchmarkRegressionTask>("verifyBenchmarkRegression") {
        group = "verification"
        description =
            "Verifies JMH -prof gc allocation and latency gates against benchmark-kmp/baseline-jvm-linux.json."
        dependsOn("jvmMainClasses")
        mustRunAfter(
            "jvmSmokeBenchmark",
            "smokeJvmBenchmark",
            "jvmFullBenchmark",
            "fullJvmBenchmark",
        )
        runtimeClasspath.from(configurations.named("jvmRuntimeClasspath"))
        runtimeClasspath.from(kotlin.jvm().compilations.getByName("main").output.allOutputs)
        baselineFile.set(layout.projectDirectory.file("baseline-jvm-linux.json"))
        benchmarkMode.set(providers.gradleProperty("benchmarkMode").orElse("smoke"))
        explicitResultPath.set(providers.gradleProperty("benchmarkResult"))
        githubStepSummaryPath.set(providers.environmentVariable("GITHUB_STEP_SUMMARY"))
        reportsDir.set(layout.buildDirectory.dir("reports/benchmarks"))
        rootDirPath.set(isolated.rootProject.projectDirectory.asFile.absolutePath)
        projectDirPath.set(layout.projectDirectory.asFile.absolutePath)
        reportMarkdownFile.set(
            layout.buildDirectory.file("reports/benchmark-regression-summary.md")
        )
        outputs.upToDateWhen { false }
    }
