import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.provider.MapProperty
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.TaskAction
import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.targets.wasm.binaryen.BinaryenEnvSpec
import org.jetbrains.kotlin.gradle.targets.wasm.binaryen.BinaryenPlugin
import org.jetbrains.kotlin.gradle.targets.wasm.nodejs.WasmNodeJsEnvSpec
import org.jetbrains.kotlin.gradle.targets.wasm.nodejs.WasmNodeJsPlugin

plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("org.jetbrains.kotlin.plugin.compose")
    alias(libs.plugins.compose.multiplatform)
    id("glide.base")
    id("glide.quality.kotlin")
}

plugins.withType<WasmNodeJsPlugin> {
    extensions.configure<WasmNodeJsEnvSpec> { downloadBaseUrl.set(null as String?) }
}

@OptIn(ExperimentalWasmDsl::class)
run {
    plugins.withType<BinaryenPlugin> {
        extensions.configure<BinaryenEnvSpec> { downloadBaseUrl.set(null as String?) }
    }
}

kotlin {
    @OptIn(ExperimentalWasmDsl::class)
    wasmJs {
        browser {
            commonWebpackConfig { outputFileName = "kmpGallery.js" }
            testTask { useKarma { useChromeHeadlessNoSandbox() } }
        }
        binaries.executable()
    }

    sourceSets {
        wasmJsMain.dependencies {
            implementation(project(":samples:kmp-gallery:shared"))
            implementation(libs.compose.mp.runtime)
            implementation(libs.compose.mp.foundation)
            implementation(libs.compose.mp.ui)
            implementation(libs.compose.mp.animation.core)
            implementation(libs.compose.mp.components.resources)
            implementation(libs.coroutines.core)
            implementation(libs.ktor.client.core)
        }
        wasmJsTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.coroutines.test)
            implementation(libs.compose.mp.ui.test)
            implementation(libs.ktor.client.mock)
        }
    }
}

// Sample modules are not published libraries and do not maintain checked-in ABI dump files.
tasks
    .matching { it.name == "checkKotlinAbi" || it.name == "checkAbi" }
    .configureEach { enabled = false }

abstract class VerifyKmpClasspathTask : DefaultTask() {
    @get:Input abstract val resolvedComponentsByConfiguration: MapProperty<String, List<String>>

    @TaskAction
    fun verify() {
        val map = resolvedComponentsByConfiguration.get()
        if (map.isEmpty()) {
            throw GradleException(
                "verifyKmpClasspath did not resolve any WasmJs classpath configurations."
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
        val forbiddenGroups = setOf("com.google.accompanist", "org.robolectric")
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
                "Forbidden dependencies detected on :samples:kmp-gallery:wasmJsApp classpath:\n" +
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
    visited.remove("project::samples:kmp-gallery:wasmJsApp")
    return visited.sorted()
}

val verifyKmpClasspath =
    tasks.register<VerifyKmpClasspathTask>("verifyKmpClasspath") {
        group = "verification"
        description =
            "Verifies that :samples:kmp-gallery:wasmJsApp compile/runtime classpaths contain " +
                "zero :library, :integration:compose, :integration:ktx, or accompanist artifacts."
        val targetConfigNames = listOf("wasmJsCompileClasspath", "wasmJsRuntimeClasspath")
        val missingConfigs = targetConfigNames.filter { configurations.findByName(it) == null }
        if (missingConfigs.isNotEmpty()) {
            throw GradleException(
                "Expected classpath configurations missing on :samples:kmp-gallery:wasmJsApp: " +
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
