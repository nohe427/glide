import java.io.StringReader
import java.util.Properties
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.JavaVersion
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.provider.MapProperty
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.TaskAction
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("glide.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("glide.quality.kotlin")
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

kotlin {
    jvmToolchain(21)
    compilerOptions { jvmTarget.set(JvmTarget.JVM_11) }
}

android {
    namespace = "com.bumptech.glide.samples.kmpflickr.android"

    defaultConfig {
        applicationId = "com.bumptech.glide.samples.kmpflickr"
        targetSdk = libs.versions.target.sdk.version.get().toInt()
        versionCode = 1
        versionName = "1.0"
        buildConfigField("String", "FLICKR_API_KEY", "\"$escapedFlickrApiKey\"")
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions { unitTests { isIncludeAndroidResources = true } }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(project(":samples:kmp-flickr:shared"))
    implementation(libs.androidx.activity.compose)
    testImplementation(libs.junit)
    testImplementation(libs.kotlin.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.junit)
}

abstract class VerifyKmpClasspathTask : DefaultTask() {
    @get:Input abstract val resolvedComponentsByConfiguration: MapProperty<String, List<String>>

    @TaskAction
    fun verify() {
        val map = resolvedComponentsByConfiguration.get()
        if (map.isEmpty()) {
            throw GradleException(
                "verifyKmpClasspath did not resolve any Android app classpath configurations."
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
                "Forbidden dependencies detected on :samples:kmp-flickr:androidApp classpath:\n" +
                    " - " +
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
    visited.remove("project::samples:kmp-flickr:androidApp")
    return visited.sorted()
}

val verifyKmpClasspath =
    tasks.register<VerifyKmpClasspathTask>("verifyKmpClasspath") {
        group = "verification"
        description =
            "Verifies that :samples:kmp-flickr:androidApp compile/runtime classpaths contain " +
                "zero :library, :integration:compose, :integration:ktx, or accompanist artifacts."
        val targetConfigNames =
            listOf(
                "debugCompileClasspath",
                "debugRuntimeClasspath",
                "releaseCompileClasspath",
                "releaseRuntimeClasspath",
            )
        val missingConfigs = targetConfigNames.filter { configurations.findByName(it) == null }
        if (missingConfigs.isNotEmpty()) {
            throw GradleException(
                "Expected classpath configurations missing on :samples:kmp-flickr:androidApp: " +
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
