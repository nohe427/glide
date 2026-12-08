import groovy.json.JsonSlurper
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedDependencyResult
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

plugins {
    id("com.android.test")
    id("glide.base")
    id("glide.quality.kotlin")
}

kotlin { jvmToolchain { languageVersion.set(JavaLanguageVersion.of(11)) } }

private val targetProjectPathsByFlavor =
    mapOf("gallery" to ":samples:gallery", "kmpGallery" to ":samples:kmp-gallery:androidApp")

android {
    namespace = "com.bumptech.glide.benchmark.macro"
    compileSdk = libs.versions.compile.sdk.version.get().toInt()
    targetProjectPath = ":samples:gallery"
    experimentalProperties["android.experimental.self-instrumenting"] = true

    defaultConfig {
        minSdk = 29
        targetSdk = libs.versions.target.sdk.version.get().toInt()
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    flavorDimensions += "target"
    productFlavors {
        create("gallery") {
            dimension = "target"
            testApplicationId = "com.bumptech.glide.benchmark.macro.gallery"
        }
        create("kmpGallery") {
            dimension = "target"
            testApplicationId = "com.bumptech.glide.benchmark.macro.kmpgallery"
        }
    }

    sourceSets {
        // Keep Gallery* sources under src/main/java for build hygiene path checks while isolating
        // their compilation exclusively to the `gallery` flavor.
        getByName("main") {
            java.directories.clear()
            kotlin.directories.clear()
        }
        getByName("gallery") {
            java.directories.add("src/main/java")
            kotlin.directories.add("src/main/java")
        }
    }

    buildTypes {
        create("benchmark") {
            isDebuggable = true
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    testOptions {
        managedDevices {
            localDevices {
                create("pixel6Api34") {
                    device = "Pixel 6"
                    apiLevel = 34
                    systemImageSource = "aosp-atd"
                }
            }
        }
    }
}

abstract class VerifyMacroBenchmarkConfigTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val thresholdsFile: RegularFileProperty

    @get:Input abstract val expectedTargetProjectByVariant: MapProperty<String, String>

    @get:Input abstract val testedApksProjectsByVariant: MapProperty<String, List<String>>

    @TaskAction
    fun verify() {
        val expectedTargets = expectedTargetProjectByVariant.get()
        val resolvedTargets = testedApksProjectsByVariant.get()
        if (resolvedTargets.keys != expectedTargets.keys) {
            throw GradleException(
                "Expected TestedApks variants ${expectedTargets.keys.sorted()}, " +
                    "found ${resolvedTargets.keys.sorted()}"
            )
        }
        for ((variantName, expectedProject) in expectedTargets.entries.sortedBy { it.key }) {
            val actualProjects = resolvedTargets[variantName].orEmpty()
            if (actualProjects != listOf(expectedProject)) {
                throw GradleException(
                    "Variant '$variantName' TestedApks must resolve exclusively to " +
                        "[$expectedProject], found $actualProjects"
                )
            }
        }

        val parsed =
            JsonSlurper().parse(thresholdsFile.get().asFile) as? Map<*, *>
                ?: throw GradleException("Thresholds file must be a JSON object")
        val macro =
            parsed["macrobenchmark"] as? Map<*, *>
                ?: throw GradleException("Thresholds JSON missing 'macrobenchmark' object")
        val rssKeys =
            (macro["rssMetricKeys"] as? List<*>)?.filterIsInstance<String>()
                ?: throw GradleException("Thresholds JSON missing 'macrobenchmark.rssMetricKeys'")
        val requiredSubMetrics =
            listOf(
                "memoryHeapSizeMaxKb",
                "memoryRssAnonMaxKb",
                "memoryRssFileMaxKb",
                "memoryGpuMaxKb",
            )
        val missingKeys = requiredSubMetrics.filterNot { it in rssKeys }
        if (missingKeys.isNotEmpty()) {
            throw GradleException(
                "macrobenchmark.rssMetricKeys missing MemoryUsageMetric(Mode.Max) submetrics: " +
                    "$missingKeys"
            )
        }
        val targetFlavors =
            macro["targetFlavors"] as? Map<*, *>
                ?: throw GradleException("Thresholds JSON missing 'macrobenchmark.targetFlavors'")
        val expectedFlavorProjects =
            mapOf(
                "gallery" to ":samples:gallery",
                "kmpGallery" to ":samples:kmp-gallery:androidApp",
            )
        for ((flavor, expectedProject) in expectedFlavorProjects) {
            val flavorCfg =
                targetFlavors[flavor] as? Map<*, *>
                    ?: throw GradleException("targetFlavors missing '$flavor'")
            if (flavorCfg["targetProjectPath"] != expectedProject) {
                throw GradleException(
                    "targetFlavors.$flavor.targetProjectPath must be '$expectedProject'"
                )
            }
        }
        logger.lifecycle(
            "verifyMacroBenchmarkConfig passed for variants ${resolvedTargets.keys.sorted()} " +
                "and thresholds ${thresholdsFile.get().asFile.name}."
        )
    }
}

val verifyMacroBenchmarkConfig =
    tasks.register<VerifyMacroBenchmarkConfigTask>("verifyMacroBenchmarkConfig") {
        group = "verification"
        description =
            "Verifies per-flavor TestedApks target project isolation and KPI thresholds config."
        thresholdsFile.set(layout.projectDirectory.file("benchmark-kpi-thresholds.json"))
    }

androidComponents {
    beforeVariants(selector().all()) { it.enable = it.buildType == "benchmark" }
    onVariants { variant ->
        val flavorName = variant.flavorName
        val expectedTargetProject = targetProjectPathsByFlavor[flavorName]
        if (expectedTargetProject != null) {
            val testedApksConfigName = "${variant.name}TestedApks"
            if (expectedTargetProject != android.targetProjectPath) {
                configurations.named(testedApksConfigName).configure { setExtendsFrom(emptyList()) }
                dependencies.add(testedApksConfigName, project(expectedTargetProject))
            }
            val testedApksProjects =
                configurations.named(testedApksConfigName).flatMap { cfg ->
                    cfg.incoming.resolutionResult.rootComponent.map { root ->
                        root.dependencies
                            .filterIsInstance<ResolvedDependencyResult>()
                            .mapNotNull {
                                (it.selected.id as? ProjectComponentIdentifier)?.projectPath
                            }
                            .sorted()
                    }
                }
            verifyMacroBenchmarkConfig.configure {
                expectedTargetProjectByVariant.put(variant.name, expectedTargetProject)
                testedApksProjectsByVariant.put(variant.name, testedApksProjects)
            }
        }
    }
}

tasks.named("detekt").configure { dependsOn("detektGalleryBenchmark", "detektKmpGalleryBenchmark") }

tasks.named("check").configure { dependsOn(verifyMacroBenchmarkConfig) }

dependencies {
    implementation(libs.androidx.junit)
    implementation(libs.androidx.test.runner)
    implementation(libs.androidx.uiautomator)
    implementation(libs.androidx.benchmark.macro.junit4)
}
