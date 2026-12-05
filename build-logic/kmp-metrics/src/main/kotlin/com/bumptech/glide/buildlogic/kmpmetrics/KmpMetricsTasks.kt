package com.bumptech.glide.buildlogic.kmpmetrics

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import javax.inject.Inject
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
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

abstract class KmpMetricsReportTask : DefaultTask() {
  @get:Input abstract val trackedModuleDirs: MapProperty<String, String>

  @get:Input abstract val kmpModuleDirs: MapProperty<String, String>

  @get:Input abstract val updateBaseline: Property<Boolean>

  @get:Input abstract val glideVersion: Property<String>

  @get:InputFiles
  @get:IgnoreEmptyDirectories
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val sourceFiles: ConfigurableFileCollection

  @get:Internal abstract val rootProjectDir: DirectoryProperty

  @get:Internal abstract val baselineFile: RegularFileProperty

  @get:OutputFile abstract val reportJsonFile: RegularFileProperty

  @get:OutputFile abstract val reportMdFile: RegularFileProperty

  @get:Inject abstract val execOperations: ExecOperations

  @TaskAction
  fun generateReport() {
    val rootDir = rootProjectDir.get().asFile
    val trackedDirMap = trackedModuleDirs.get()
    val kmpDirMap = kmpModuleDirs.get()

    val scannedTracked = linkedMapOf<String, ModuleScanResult>()
    for ((modulePath, defaultRel) in KmpMetricsConstants.TRACKED_MODULES) {
      val relDir = trackedDirMap[modulePath] ?: defaultRel
      val modDir = File(rootDir, relDir)
      scannedTracked[modulePath] = KmpMetricsScanner.scanModule(rootDir, modulePath, modDir)
    }

    val scannedKmp = linkedMapOf<String, ModuleScanResult>()
    for (modulePath in kmpDirMap.keys.sorted()) {
      val existing = scannedTracked[modulePath]
      if (existing != null) {
        scannedKmp[modulePath] = existing
      } else {
        val relDir = kmpDirMap.getValue(modulePath)
        val modDir = File(rootDir, relDir)
        scannedKmp[modulePath] = KmpMetricsScanner.scanModule(rootDir, modulePath, modDir)
      }
    }

    val trackedMetrics = linkedMapOf<String, ModuleMetrics>()
    scannedTracked.forEach { (k, v) -> trackedMetrics[k] = v.metrics }
    val kmpMetrics = linkedMapOf<String, ModuleMetrics>()
    scannedKmp.forEach { (k, v) -> kmpMetrics[k] = v.metrics }

    val offendersMap = linkedMapOf<String, ModuleOffenders>()
    scannedTracked.forEach { (k, v) -> offendersMap[k] = v.offenders }
    scannedKmp.forEach { (k, v) -> offendersMap.putIfAbsent(k, v.offenders) }

    val targetBaselineFile = baselineFile.get().asFile
    val shouldUpdate = updateBaseline.get()
    val version = glideVersion.get()

    val baselineParseResult: KmpMetricsJson.BaselineParseResult
    val baselineForFormatting: KmpBaseline?
    if (shouldUpdate) {
      val sha = resolveGitShortSha(rootDir)
      val newBaseline =
        KmpBaseline(
          schemaVersion = KmpMetricsConstants.SCHEMA_VERSION,
          glideVersion = version,
          baselineCommit = sha,
          modules = trackedMetrics,
          kmpModules = kmpMetrics,
        )
      targetBaselineFile.parentFile?.mkdirs()
      targetBaselineFile.writeText(KmpMetricsJson.toJson(newBaseline), StandardCharsets.UTF_8)
      baselineParseResult = KmpMetricsJson.BaselineParseResult.Valid(newBaseline)
      baselineForFormatting = newBaseline
      logger.lifecycle(
        "Updated ${targetBaselineFile.name} (glideVersion=$version, baselineCommit=$sha)."
      )
    } else {
      baselineParseResult = KmpMetricsJson.parseBaseline(targetBaselineFile)
      baselineForFormatting =
        (baselineParseResult as? KmpMetricsJson.BaselineParseResult.Valid)?.baseline
    }

    val evaluation =
      KmpMetricsEvaluator.evaluate(
        scannedTracked = scannedTracked,
        scannedKmp = scannedKmp,
        baselineParseResult = baselineParseResult,
      )

    val reminderStrings =
      evaluation.autoRatchetImprovements.map { imp ->
        "${imp.modulePath} ${imp.metricName}: ${imp.baseline} -> ${imp.current} (${imp.deltaDisplay()})"
      }

    val report =
      KmpMetricsReport(
        schemaVersion = KmpMetricsConstants.SCHEMA_VERSION,
        glideVersion = version,
        baselineCommit = evaluation.baselineCommit,
        baselinePresent = evaluation.baselinePresent,
        passed = evaluation.passed,
        modules = trackedMetrics,
        kmpModules = kmpMetrics,
        offenders = offendersMap,
        violations = evaluation.violations,
        autoRatchetReminders = reminderStrings,
      )

    val outJson = reportJsonFile.get().asFile
    outJson.parentFile?.mkdirs()
    outJson.writeText(KmpMetricsJson.toJson(report), StandardCharsets.UTF_8)

    val outMd = reportMdFile.get().asFile
    outMd.parentFile?.mkdirs()
    outMd.writeText(
      KmpMetricsReportFormatter.formatMarkdown(
        report = report,
        baseline = baselineForFormatting,
        evaluation = evaluation,
        baselineUpdated = shouldUpdate,
      ),
      StandardCharsets.UTF_8,
    )

    logger.lifecycle(
      "Wrote KMP metrics report: ${outJson.absolutePath} and ${outMd.absolutePath}"
    )
  }

  private fun resolveGitShortSha(rootDir: File): String {
    if (!File(rootDir, ".git").exists()) {
      return "unknown"
    }
    val stdout = ByteArrayOutputStream()
    val result =
      execOperations.exec { spec ->
        spec.workingDir(rootDir)
        spec.commandLine("git", "rev-parse", "--short", "HEAD")
        spec.standardOutput = stdout
        spec.errorOutput = ByteArrayOutputStream()
        spec.isIgnoreExitValue = true
      }
    if (result.exitValue != 0) {
      return "unknown"
    }
    val sha = stdout.toString(StandardCharsets.UTF_8.name()).trim()
    return sha.ifEmpty { "unknown" }
  }
}

abstract class KmpMetricsCheckTask : DefaultTask() {
  @get:InputFile
  @get:PathSensitive(PathSensitivity.NONE)
  abstract val reportJsonFile: RegularFileProperty

  @get:InputFile
  @get:PathSensitive(PathSensitivity.NONE)
  abstract val reportMdFile: RegularFileProperty

  @get:Internal abstract val baselineFile: RegularFileProperty

  @get:Input @get:Optional abstract val githubStepSummaryPath: Property<String>

  @get:OutputFile abstract val checkResultFile: RegularFileProperty

  @TaskAction
  fun checkRatchet() {
    val reportMd = reportMdFile.get().asFile.readText(StandardCharsets.UTF_8)
    val summaryPath = githubStepSummaryPath.orNull?.trim()
    if (!summaryPath.isNullOrEmpty()) {
      val summaryFile = File(summaryPath)
      summaryFile.parentFile?.mkdirs()
      val needsLeadingNewline =
        summaryFile.isFile &&
          summaryFile.length() > 0L &&
          !summaryFile.readText(StandardCharsets.UTF_8).endsWith("\n")
      val toAppend = if (needsLeadingNewline) "\n$reportMd" else reportMd
      summaryFile.appendText(toAppend, StandardCharsets.UTF_8)
    }

    val report = KmpMetricsJson.parseReport(reportJsonFile.get().asFile)
    val baseFile = baselineFile.get().asFile
    val baselineParseResult = KmpMetricsJson.parseBaseline(baseFile)

    val scannedTracked = linkedMapOf<String, ModuleScanResult>()
    for ((modulePath, _) in KmpMetricsConstants.TRACKED_MODULES) {
      val metrics = report.modules[modulePath] ?: ModuleMetrics()
      val offenders = report.offenders[modulePath] ?: ModuleOffenders()
      scannedTracked[modulePath] =
        ModuleScanResult(modulePath = modulePath, metrics = metrics, offenders = offenders)
    }

    val scannedKmp = linkedMapOf<String, ModuleScanResult>()
    for (modulePath in report.kmpModules.keys.sorted()) {
      val metrics = report.kmpModules.getValue(modulePath)
      val offenders = report.offenders[modulePath] ?: ModuleOffenders()
      scannedKmp[modulePath] =
        ModuleScanResult(modulePath = modulePath, metrics = metrics, offenders = offenders)
    }

    val evaluation =
      KmpMetricsEvaluator.evaluate(
        scannedTracked = scannedTracked,
        scannedKmp = scannedKmp,
        baselineParseResult = baselineParseResult,
      )

    if (evaluation.autoRatchetImprovements.isNotEmpty()) {
      val reminderMsg =
        buildString {
          appendLine("KMP metrics auto-ratchet reminder (>= ${KmpMetricsConstants.AUTO_RATCHET_THRESHOLD} improvement):")
          evaluation.autoRatchetImprovements.forEach { imp ->
            appendLine(
              "  - ${imp.modulePath} ${imp.metricName}: ${imp.baseline} -> ${imp.current} (${imp.deltaDisplay()})"
            )
          }
          append("Run ./gradlew :kmpMetricsReport -PupdateKmpBaseline=true to tighten kmp-baseline.json.")
        }
      logger.lifecycle(reminderMsg)
    }

    val outResult = checkResultFile.get().asFile
    outResult.parentFile?.mkdirs()

    if (!evaluation.passed) {
      outResult.writeText(
        "FAILED\n" + evaluation.violations.joinToString("\n"),
        StandardCharsets.UTF_8,
      )
      throw GradleException(
        "KMP metrics ratchet check failed with ${evaluation.violations.size} violation(s):\n" +
          evaluation.violations.joinToString("\n") { " * $it" }
      )
    }

    outResult.writeText(
      "PASSED\nbaselineCommit=${evaluation.baselineCommit}\nglideVersion=${report.glideVersion}\n",
      StandardCharsets.UTF_8,
    )
    logger.lifecycle(
      "kmpMetricsCheck PASSED (glideVersion=${report.glideVersion}, baselineCommit=${evaluation.baselineCommit})."
    )
  }
}
