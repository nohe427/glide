package com.bumptech.glide.buildlogic.convention

import com.android.build.api.dsl.CommonExtension
import com.android.build.api.variant.AndroidComponentsExtension
import com.ncorti.ktfmt.gradle.KtfmtExtension
import com.ncorti.ktfmt.gradle.tasks.KtfmtCheckTask
import com.ncorti.ktfmt.gradle.tasks.KtfmtFormatTask
import dev.detekt.gradle.Detekt
import java.util.Locale
import org.gradle.api.Project
import org.gradle.api.file.FileCollection
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.TaskProvider
import org.jetbrains.kotlin.gradle.dsl.KotlinAndroidExtension
import org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask

private val KTFMT_DEFAULT_INCLUDES = listOf("**/*.kt", "**/*.kts")

/**
 * Configures ktfmt and androidTest detekt wiring for AGP 9 Android modules (`com.android.base`).
 *
 * `com.ncorti.ktfmt.gradle` 0.25.0 only attaches to `kotlin`, `kotlin-android`, `org.jetbrains.kotlin.js`,
 * and `org.jetbrains.kotlin.multiplatform`, leaving AGP 9 built-in Kotlin modules with empty
 * `ktfmtCheck` / `ktfmtFormat` tasks. Likewise, Detekt's plain `detekt` task ignores `src/androidTest`
 * while sourceSet tasks ignore Kotlin files stored under `src/androidTest/java`.
 */
internal fun Project.configureAndroidKotlinQuality() {
  // Wire `detekt` to type-resolved Android test compilation tasks (e.g. `detektDebugAndroidTest`)
  // without pulling in unit-test tasks (`detektDebugUnitTest`) that have separate baselines.
  tasks.named("detekt").configure {
    dependsOn(
      tasks.withType(Detekt::class.java).matching { detektTask ->
        detektTask.name != "detekt" && detektTask.name.endsWith("AndroidTest")
      }
    )
  }

  val androidComponents = extensions.findByType(AndroidComponentsExtension::class.java) ?: return
  val commonExtension = extensions.findByType(CommonExtension::class.java) ?: return
  val ktfmtExtension = extensions.getByType(KtfmtExtension::class.java)
  val allowKotlinSourceSets =
    providers.gradleProperty("android.disallowKotlinSourceSets").orNull == "false"

  androidComponents.finalizeDsl {
    if (!shouldRegisterBuiltInAndroidKtfmt(commonExtension)) {
      return@finalizeDsl
    }
    registerBuiltInAndroidKtfmtTasks(commonExtension, ktfmtExtension, allowKotlinSourceSets)
  }
}

private fun Project.shouldRegisterBuiltInAndroidKtfmt(commonExtension: CommonExtension): Boolean {
  if (
    pluginManager.hasPlugin("org.jetbrains.kotlin.multiplatform") ||
      pluginManager.hasPlugin("org.jetbrains.kotlin.android") ||
      pluginManager.hasPlugin("kotlin-android")
  ) {
    return false
  }
  return commonExtension.enableKotlin &&
    extensions.findByType(KotlinAndroidExtension::class.java) != null
}

private fun Project.registerBuiltInAndroidKtfmtTasks(
  commonExtension: CommonExtension,
  ktfmtExtension: KtfmtExtension,
  allowKotlinSourceSets: Boolean,
) {
  val checkTasks = mutableListOf<TaskProvider<KtfmtCheckTask>>()
  val formatTasks = mutableListOf<TaskProvider<KtfmtFormatTask>>()

  // Limit script matching to top-level *.kts files so subproject or build/ directories are skipped.
  val projectDirFile = layout.projectDirectory.asFile
  val scriptFiles =
    layout.projectDirectory.asFileTree
      .matching { include("*.kts") }
      .filter { it.isFile && it.parentFile == projectDirFile }
  registerKtfmtTaskPair(
      checkTaskName = "ktfmtCheckScripts",
      formatTaskName = "ktfmtFormatScripts",
      descriptionTarget = "script files",
      sourceInput = scriptFiles,
    )
    ?.let { (checkTask, formatTask) ->
      checkTasks.add(checkTask)
      formatTasks.add(formatTask)
    }

  val exclusionPatternProp = ktfmtExtension.srcSetPathExclusionPattern
  // AGP 9 deprecates KotlinAndroidExtension.sourceSets, so only inspect it when explicitly
  // re-enabled via android.disallowKotlinSourceSets=false.
  @Suppress("DEPRECATION")
  val kotlinSourceSets =
    if (allowKotlinSourceSets) extensions.findByType(KotlinAndroidExtension::class.java)?.sourceSets
    else null
  val handledSourceSets = linkedSetOf<String>()

  commonExtension.sourceSets.forEach { sourceSet ->
    val srcSetName = sourceSet.name
    if (!shouldCreateKtfmtTasks(srcSetName)) {
      return@forEach
    }
    handledSourceSets.add(srcSetName)
    val kotlinSrcDirs =
      kotlinSourceSets?.findByName(srcSetName)?.kotlin?.srcDirs?.toList().orEmpty()
    val rawDirs =
      objects
        .fileCollection()
        .from(
          sourceSet.java.directories.toList(),
          sourceSet.kotlin.directories.toList(),
          kotlinSrcDirs,
        )
    registerKtfmtSourceSetPair(
      srcSetName = srcSetName,
      rawDirs = rawDirs,
      exclusionPatternProp = exclusionPatternProp,
      checkTasks = checkTasks,
      formatTasks = formatTasks,
    )
  }

  kotlinSourceSets?.forEach { kotlinSourceSet ->
    val srcSetName = kotlinSourceSet.name
    if (srcSetName in handledSourceSets || !shouldCreateKtfmtTasks(srcSetName)) {
      return@forEach
    }
    val rawDirs = objects.fileCollection().from(kotlinSourceSet.kotlin.srcDirs.toList())
    registerKtfmtSourceSetPair(
      srcSetName = srcSetName,
      rawDirs = rawDirs,
      exclusionPatternProp = exclusionPatternProp,
      checkTasks = checkTasks,
      formatTasks = formatTasks,
    )
  }

  if (checkTasks.isEmpty() && formatTasks.isEmpty()) {
    return
  }
  tasks.named("ktfmtCheck").configure { dependsOn(checkTasks) }
  tasks.named("ktfmtFormat").configure { dependsOn(formatTasks) }
  tasks.matching { it.name == "check" }.configureEach { dependsOn(checkTasks) }
  tasks.withType(KotlinCompilationTask::class.java).configureEach {
    mustRunAfter(checkTasks, formatTasks)
  }
}

private fun Project.registerKtfmtSourceSetPair(
  srcSetName: String,
  rawDirs: FileCollection,
  exclusionPatternProp: Provider<Regex>,
  checkTasks: MutableList<TaskProvider<KtfmtCheckTask>>,
  formatTasks: MutableList<TaskProvider<KtfmtFormatTask>>,
) {
  val selectedDirs =
    providers.provider {
      val exclusion = exclusionPatternProp.get()
      rawDirs.files.filter { dir -> !exclusion.matches(dir.absolutePath) }
    }
  val suffix = toKtfmtTaskSuffix(srcSetName)
  registerKtfmtTaskPair(
      checkTaskName = "ktfmtCheck$suffix",
      formatTaskName = "ktfmtFormat$suffix",
      descriptionTarget = "sourceSet '$srcSetName'",
      sourceInput = selectedDirs,
    )
    ?.let { (checkTask, formatTask) ->
      checkTasks.add(checkTask)
      formatTasks.add(formatTask)
    }
}

private fun Project.registerKtfmtTaskPair(
  checkTaskName: String,
  formatTaskName: String,
  descriptionTarget: String,
  sourceInput: Any,
): Pair<TaskProvider<KtfmtCheckTask>, TaskProvider<KtfmtFormatTask>>? {
  if (checkTaskName in tasks.names || formatTaskName in tasks.names) {
    return null
  }
  val moduleName = name
  val checkTask =
    tasks.register(checkTaskName, KtfmtCheckTask::class.java) {
      description = "Run Ktfmt formatter validation for $descriptionTarget on project '$moduleName'"
      setSource(sourceInput)
      setIncludes(KTFMT_DEFAULT_INCLUDES)
    }
  val formatTask =
    tasks.register(formatTaskName, KtfmtFormatTask::class.java) {
      description = "Run Ktfmt formatter for $descriptionTarget on project '$moduleName'"
      setSource(sourceInput)
      setIncludes(KTFMT_DEFAULT_INCLUDES)
    }
  return checkTask to formatTask
}

private fun shouldCreateKtfmtTasks(srcSetName: String): Boolean =
  !srcSetName.startsWith("generatedByKsp") && srcSetName != "aot" && srcSetName != "aotTest"

private fun toKtfmtTaskSuffix(srcSetName: String): String =
  srcSetName
    .split(' ')
    .filter { it.isNotEmpty() }
    .joinToString("") { part -> part.replaceFirstChar { ch -> ch.titlecase(Locale.ROOT) } }
