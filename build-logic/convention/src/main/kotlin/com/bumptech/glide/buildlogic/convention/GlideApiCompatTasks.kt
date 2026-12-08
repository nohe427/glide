package com.bumptech.glide.buildlogic.convention

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.StringReader
import java.util.Properties
import java.util.zip.ZipFile
import javax.inject.Inject
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.IgnoreEmptyDirectories
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations

internal const val INTERNAL_GLIDE_API_ANNOTATION =
  "com.bumptech.glide.integration.ktx.InternalGlideApi"

internal const val RESTRICT_TO_ANNOTATION = "androidx.annotation.RestrictTo"

internal val BASE_JAPICMP_EXCLUDES =
  listOf("*.R", "*.R\$*", "@$INTERNAL_GLIDE_API_ANNOTATION", "@$RESTRICT_TO_ANNOTATION")

internal fun Project.resolveModuleProperty(key: String): Provider<String> {
  val localPropsFile = layout.projectDirectory.file("gradle.properties")
  val localProp =
    providers
      .fileContents(localPropsFile)
      .asText
      .map { text ->
        val props = Properties()
        props.load(StringReader(text))
        props.getProperty(key)?.trim().orEmpty()
      }
      .orElse("")
  val rootProp = providers.gradleProperty(key).map { it.trim() }.orElse("")
  return localProp.zip(rootProp) { local, root -> local.ifEmpty { root } }
}

abstract class JapicmpCheckTask : DefaultTask() {
  @get:Classpath abstract val japicmpClasspath: ConfigurableFileCollection

  @get:InputFiles
  @get:PathSensitive(PathSensitivity.NONE)
  abstract val baselineArtifacts: ConfigurableFileCollection

  @get:InputFile
  @get:Optional
  @get:PathSensitive(PathSensitivity.NONE)
  abstract val currentArtifact: RegularFileProperty

  @get:Classpath abstract val oldClasspath: ConfigurableFileCollection

  @get:Classpath abstract val newClasspath: ConfigurableFileCollection

  @get:Input abstract val accessModifier: Property<String>

  @get:Input abstract val excludes: ListProperty<String>

  @get:Input abstract val ignoreMissingClasses: Property<Boolean>

  @get:Input abstract val modulePath: Property<String>

  @get:Input abstract val baselineCoordinate: Property<String>

  @get:OutputFile abstract val reportFile: RegularFileProperty

  @get:Internal abstract val scratchDir: DirectoryProperty

  @get:Inject abstract val execOperations: ExecOperations

  private fun extractClassesJarIfNeeded(artifact: File, destFile: File): File {
    return when (artifact.extension.lowercase()) {
      "aar" -> {
        destFile.parentFile.mkdirs()
        ZipFile(artifact).use { zip ->
          val entry =
            zip.getEntry("classes.jar")
              ?: throw GradleException(
                "Expected classes.jar inside AAR ${artifact.absolutePath} for ${modulePath.get()}"
              )
          zip.getInputStream(entry).use { input ->
            destFile.outputStream().use { output -> input.copyTo(output) }
          }
        }
        destFile
      }
      "jar" -> artifact
      else ->
        throw GradleException(
          "Unsupported artifact extension '${artifact.extension}' for ${artifact.absolutePath}"
        )
    }
  }

  private fun prepareClasspathJars(
    files: Set<File>,
    destDir: File,
    archiveToSkip: File,
  ): List<File> {
    val result = mutableListOf<File>()
    var idx = 0
    val skipCanonical = archiveToSkip.canonicalFile
    files.forEach { file ->
      if (!file.exists() || file.canonicalFile == skipCanonical) {
        return@forEach
      }
      when (file.extension.lowercase()) {
        "aar" -> {
          ZipFile(file).use { zip ->
            val jarEntries =
              zip
                .entries()
                .asSequence()
                .filter { entry ->
                  !entry.isDirectory &&
                    (entry.name == "classes.jar" ||
                      entry.name == "api.jar" ||
                      (entry.name.startsWith("libs/") && entry.name.endsWith(".jar")))
                }
                .toList()
            jarEntries.forEach { entry ->
              idx++
              val outJar =
                File(destDir, "cp-$idx-${file.nameWithoutExtension}-${File(entry.name).name}")
              outJar.parentFile.mkdirs()
              zip.getInputStream(entry).use { input ->
                outJar.outputStream().use { output -> input.copyTo(output) }
              }
              result.add(outJar)
            }
          }
        }
        "jar" -> result.add(file)
      }
    }
    return result
  }

  @TaskAction
  fun checkCompatibility() {
    val baselineFiles = baselineArtifacts.files
    if (baselineFiles.size != 1) {
      throw GradleException(
        "Expected exactly 1 baseline artifact for ${modulePath.get()} (${baselineCoordinate.get()}), found: $baselineFiles"
      )
    }
    val baselineArtifactFile = baselineFiles.single()
    val currentArtifactFile =
      currentArtifact.orNull?.asFile
        ?: throw GradleException("Missing current artifact for ${modulePath.get()}")
    val workDir = scratchDir.get().asFile
    workDir.deleteRecursively()
    workDir.mkdirs()

    val oldJar = extractClassesJarIfNeeded(baselineArtifactFile, File(workDir, "old-classes.jar"))
    val newJar = extractClassesJarIfNeeded(currentArtifactFile, File(workDir, "new-classes.jar"))

    val oldCpJars =
      prepareClasspathJars(oldClasspath.files, File(workDir, "old-cp"), baselineArtifactFile)
    val newCpJars =
      prepareClasspathJars(newClasspath.files, File(workDir, "new-cp"), currentArtifactFile)

    val cliArgs =
      mutableListOf(
        "-o",
        oldJar.absolutePath,
        "-n",
        newJar.absolutePath,
        "-a",
        accessModifier.get(),
        "-b",
        "--error-on-binary-incompatibility",
      )
    val excludeList = excludes.get()
    if (excludeList.isNotEmpty()) {
      cliArgs.add("-e")
      cliArgs.add(excludeList.joinToString(";"))
    }
    if (oldCpJars.isNotEmpty() || newCpJars.isNotEmpty()) {
      val effectiveOldCp = oldCpJars.ifEmpty { listOf(oldJar) }
      val effectiveNewCp = newCpJars.ifEmpty { listOf(newJar) }
      cliArgs.add("--old-classpath")
      cliArgs.add(effectiveOldCp.joinToString(File.pathSeparator) { it.absolutePath })
      cliArgs.add("--new-classpath")
      cliArgs.add(effectiveNewCp.joinToString(File.pathSeparator) { it.absolutePath })
    }
    if (ignoreMissingClasses.get()) {
      cliArgs.add("--ignore-missing-classes")
    }

    val outputBuffer = ByteArrayOutputStream()
    val result =
      execOperations.javaexec {
        classpath = japicmpClasspath
        mainClass.set("japicmp.JApiCmp")
        args(cliArgs)
        standardOutput = outputBuffer
        errorOutput = outputBuffer
        isIgnoreExitValue = true
      }

    val outputText = outputBuffer.toString(Charsets.UTF_8.name())
    val outReport = reportFile.get().asFile
    outReport.parentFile.mkdirs()
    outReport.writeText(
      "Module: ${modulePath.get()}\n" +
        "Baseline: ${baselineCoordinate.get()} (${baselineArtifactFile.name})\n" +
        "Current: ${currentArtifactFile.name}\n" +
        "ExitCode: ${result.exitValue}\n\n" +
        outputText,
      Charsets.UTF_8,
    )

    if (result.exitValue != 0) {
      throw GradleException(
        "japicmp binary compatibility check failed for ${modulePath.get()} against ${baselineCoordinate.get()}:\n$outputText"
      )
    }
    logger.lifecycle("japicmpCheck PASSED for ${modulePath.get()} against ${baselineCoordinate.get()}")
  }
}

abstract class MetalavaApiBaseTask : DefaultTask() {
  @get:Classpath abstract val metalavaClasspath: ConfigurableFileCollection

  @get:InputFiles
  @get:IgnoreEmptyDirectories
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val sourceDirs: ConfigurableFileCollection

  @get:Classpath abstract val compileClasspath: ConfigurableFileCollection

  @get:Classpath abstract val bootClasspath: ConfigurableFileCollection

  @get:Input @get:Optional abstract val jdkHome: Property<String>

  @get:Input abstract val javaSourceLevel: Property<String>

  @get:Input @get:Optional abstract val kotlinSourceLevel: Property<String>

  @get:Input abstract val hideAnnotations: ListProperty<String>

  @get:Input abstract val signatureFormat: Property<String>

  @get:Input abstract val modulePath: Property<String>

  @get:Inject abstract val execOperations: ExecOperations

  protected fun runMetalava(outputSignatureFile: File) {
    val existingSourceDirs = sourceDirs.files.filter { it.exists() && it.isDirectory }
    if (existingSourceDirs.isEmpty()) {
      throw GradleException("No source directories found for Metalava on ${modulePath.get()}")
    }
    outputSignatureFile.parentFile.mkdirs()

    val fullClasspath =
      (bootClasspath.files + compileClasspath.files).filter { it.exists() }.distinct()

    val cliArgs =
      mutableListOf(
        "--source-path",
        existingSourceDirs.joinToString(File.pathSeparator) { it.absolutePath },
        "--api",
        outputSignatureFile.absolutePath,
        "--format=${signatureFormat.get()}",
        "--java-source",
        javaSourceLevel.get(),
        "--hide",
        "ReferencesHidden",
        "--hide",
        "DeprecationMismatch",
      )
    val ktLevel = kotlinSourceLevel.orNull
    if (!ktLevel.isNullOrBlank()) {
      cliArgs.add("--kotlin-source")
      cliArgs.add(ktLevel)
    }
    val jdk = jdkHome.orNull
    if (!jdk.isNullOrBlank()) {
      cliArgs.add("--jdk-home")
      cliArgs.add(jdk)
    }
    if (fullClasspath.isNotEmpty()) {
      cliArgs.add("--classpath")
      cliArgs.add(fullClasspath.joinToString(File.pathSeparator) { it.absolutePath })
    }
    hideAnnotations.get().forEach { annotation ->
      cliArgs.add("--hide-annotation")
      cliArgs.add(annotation)
    }

    val outputBuffer = ByteArrayOutputStream()
    val result =
      execOperations.javaexec {
        classpath = metalavaClasspath
        mainClass.set("com.android.tools.metalava.Driver")
        args(cliArgs)
        standardOutput = outputBuffer
        errorOutput = outputBuffer
        isIgnoreExitValue = true
      }

    val outputText = outputBuffer.toString(Charsets.UTF_8.name())
    if (result.exitValue != 0 || !outputSignatureFile.isFile) {
      throw GradleException(
        "Metalava failed for ${modulePath.get()} (exit=${result.exitValue}):\n$outputText"
      )
    }
    if (outputText.isNotBlank()) {
      logger.info("Metalava output for ${modulePath.get()}:\n$outputText")
    }
  }
}

abstract class UpdateMetalavaApiTask : MetalavaApiBaseTask() {
  @get:OutputFile abstract val apiFile: RegularFileProperty

  @TaskAction
  fun update() {
    val outFile = apiFile.get().asFile
    runMetalava(outFile)
    logger.lifecycle("Updated API signature file: ${outFile.absolutePath}")
  }
}

/** Verifies a module's Metalava API surface against its checked-in signature file. */
abstract class CheckMetalavaApiTask : MetalavaApiBaseTask() {
  /** Absolute path to the expected signature file so missing-file checks reach [check]. */
  @get:Input abstract val expectedApiPath: Property<String>

  /** Populated only when the signature file exists on disk so Gradle tracks content changes. */
  @get:InputFile
  @get:Optional
  @get:PathSensitive(PathSensitivity.NONE)
  abstract val existingExpectedApiFile: RegularFileProperty

  @get:OutputFile abstract val generatedApiFile: RegularFileProperty

  @TaskAction
  fun check() {
    val expectedFile = File(expectedApiPath.get())
    if (!expectedFile.isFile || expectedFile.length() == 0L) {
      throw GradleException(
        "Missing or empty API signature file ${expectedFile.absolutePath} for ${modulePath.get()}. " +
          "Run ./gradlew updateApi to generate it."
      )
    }
    val actualFile = generatedApiFile.get().asFile
    runMetalava(actualFile)

    val expectedLines = expectedFile.readText(Charsets.UTF_8).replace("\r\n", "\n").lines()
    val actualLines = actualFile.readText(Charsets.UTF_8).replace("\r\n", "\n").lines()
    if (expectedLines != actualLines) {
      val diffSummary = buildLineDiff(expectedLines, actualLines)
      throw GradleException(
        "API signature mismatch for ${modulePath.get()} against ${expectedFile.absolutePath}.\n" +
          "If this API change is intentional, run `./gradlew updateApi`.\n\n$diffSummary"
      )
    }
    logger.lifecycle("checkApi PASSED for ${modulePath.get()}")
  }

  private fun buildLineDiff(expected: List<String>, actual: List<String>): String {
    val expectedSet = expected.toSet()
    val actualSet = actual.toSet()
    val removed = expected.filter { it !in actualSet }
    val added = actual.filter { it !in expectedSet }
    val sb = StringBuilder()
    if (removed.isNotEmpty()) {
      sb.appendLine("Removed / changed lines (present in api/current.txt, missing in current API):")
      removed.take(50).forEach { sb.appendLine("  - $it") }
      if (removed.size > 50) sb.appendLine("  ... (${removed.size - 50} more)")
    }
    if (added.isNotEmpty()) {
      sb.appendLine("Added / changed lines (present in current API, missing in api/current.txt):")
      added.take(50).forEach { sb.appendLine("  + $it") }
      if (added.size > 50) sb.appendLine("  ... (${added.size - 50} more)")
    }
    if (removed.isEmpty() && added.isEmpty()) {
      sb.appendLine("Lines differ in ordering or whitespace.")
    }
    return sb.toString()
  }
}
