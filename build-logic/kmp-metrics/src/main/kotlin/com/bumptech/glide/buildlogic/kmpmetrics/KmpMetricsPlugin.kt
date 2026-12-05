package com.bumptech.glide.buildlogic.kmpmetrics

import java.io.File
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.file.FileTree

class KmpMetricsPlugin : Plugin<Project> {
  override fun apply(project: Project) {
    val rootDirFile = project.layout.projectDirectory.asFile

    val trackedDirs = linkedMapOf<String, String>()
    for ((modulePath, defaultRelDir) in KmpMetricsConstants.TRACKED_MODULES) {
      val resolvedDir = project.findProject(modulePath)?.projectDir ?: File(rootDirFile, defaultRelDir)
      trackedDirs[modulePath] = relativize(rootDirFile, resolvedDir, defaultRelDir)
    }

    val kmpDirs = linkedMapOf<String, String>()
    for (sub in project.subprojects.sortedBy { it.path }) {
      val subDir = sub.projectDir
      val hasCommonMain = File(subDir, "src/commonMain").isDirectory
      val hasCommonTest = File(subDir, "src/commonTest").isDirectory
      if (hasCommonMain || hasCommonTest) {
        kmpDirs[sub.path] = relativize(rootDirFile, subDir, sub.path.trimStart(':').replace(':', '/'))
      }
    }

    val allRelDirs = (trackedDirs.values + kmpDirs.values).distinct()
    val sourceTrees = mutableListOf<FileTree>()
    for (relDir in allRelDirs) {
      val modDir = File(rootDirFile, relDir)
      if (modDir.isDirectory) {
        sourceTrees.add(
          project.fileTree(modDir) { spec ->
            spec.include(
              "src/main/**/*.java",
              "src/main/**/*.kt",
              "src/test/**/*.java",
              "src/test/**/*.kt",
              "src/commonMain/**/*.java",
              "src/commonMain/**/*.kt",
              "src/commonTest/**/*.java",
              "src/commonTest/**/*.kt",
            )
          }
        )
      }
    }

    val updateBaselineProvider =
      project.providers
        .gradleProperty("updateKmpBaseline")
        .map { it.isBlank() || it.equals("true", ignoreCase = true) }
        .orElse(false)

    val glideVersionProvider =
      project.providers.gradleProperty("VERSION_NAME").orElse("unknown")

    val baselineFileProvider = project.layout.projectDirectory.file("kmp-baseline.json")

    val reportTask =
      project.tasks.register("kmpMetricsReport", KmpMetricsReportTask::class.java) { task ->
        task.group = "verification"
        task.description =
          "Scans Glide modules for KMP readiness metrics and writes report.json and report.md."
        task.trackedModuleDirs.set(trackedDirs)
        task.kmpModuleDirs.set(kmpDirs)
        task.updateBaseline.set(updateBaselineProvider)
        task.glideVersion.set(glideVersionProvider)
        task.sourceFiles.from(sourceTrees)
        task.rootProjectDir.set(project.layout.projectDirectory)
        task.baselineFile.set(baselineFileProvider)
        task.reportJsonFile.set(
          project.layout.buildDirectory.file("reports/kmp-metrics/report.json")
        )
        task.reportMdFile.set(
          project.layout.buildDirectory.file("reports/kmp-metrics/report.md")
        )
        task.outputs.upToDateWhen { false }
      }

    project.tasks.register("kmpMetricsCheck", KmpMetricsCheckTask::class.java) { task ->
      task.group = "verification"
      task.description =
        "Checks KMP readiness metrics against kmp-baseline.json and enforces zero platform imports in commonMain/commonTest."
      task.dependsOn(reportTask)
      task.reportJsonFile.set(reportTask.flatMap { it.reportJsonFile })
      task.reportMdFile.set(reportTask.flatMap { it.reportMdFile })
      task.baselineFile.set(baselineFileProvider)
      task.githubStepSummaryPath.set(
        project.providers.environmentVariable("GITHUB_STEP_SUMMARY")
      )
      task.checkResultFile.set(
        project.layout.buildDirectory.file("reports/kmp-metrics/check-result.txt")
      )
      task.outputs.upToDateWhen { false }
    }
  }

  private fun relativize(rootDir: File, targetDir: File, fallback: String): String {
    return try {
      val rel =
        rootDir
          .toPath()
          .toAbsolutePath()
          .normalize()
          .relativize(targetDir.toPath().toAbsolutePath().normalize())
          .toString()
          .replace('\\', '/')
      rel.ifEmpty { "." }
    } catch (_: IllegalArgumentException) {
      fallback
    }
  }
}
