package com.bumptech.glide.buildlogic.kmpmetrics

object KmpMetricsReportFormatter {
  fun formatMarkdown(
    report: KmpMetricsReport,
    baseline: KmpBaseline?,
    evaluation: EvaluationResult,
    baselineUpdated: Boolean = false,
  ): String {
    val sb = StringBuilder()
    sb.appendLine("# KMP Readiness Metrics Report")
    sb.appendLine()
    val statusText =
      when {
        !evaluation.passed -> "FAILED (${evaluation.violations.size} violation(s))"
        baselineUpdated -> "PASSED (baseline updated)"
        else -> "PASSED"
      }
    sb.appendLine("- **Status:** $statusText")
    sb.appendLine("- **Glide Version:** `${report.glideVersion}`")
    sb.appendLine("- **Baseline Commit:** `${report.baselineCommit}`")
    sb.appendLine("- **Baseline Present:** `${report.baselinePresent}`")
    sb.appendLine()

    sb.appendLine("## Tracked Modules")
    sb.appendLine()
    sb.appendLine(
      "| Module | Main Files (J/K) | Main LOC | Android Files | Android Imports | AndroidX Ann | java.io | java.nio | java.security | j.u.concurrent | java.net | Tests (Unit/Methods) | Robolectric | commonMain (Files/LOC/Plat) | commonTest (Files/LOC/Plat) |"
    )
    sb.appendLine(
      "| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |"
    )

    var totalMainFiles = 0
    var totalMainJava = 0
    var totalMainKotlin = 0
    var totalMainLoc = 0
    var totalAndroidFiles = 0
    var totalAndroidImports = 0
    var totalAndroidxAnn = 0
    var totalJavaIo = 0
    var totalJavaNio = 0
    var totalJavaSec = 0
    var totalJavaConc = 0
    var totalJavaNet = 0
    var totalTestFiles = 0
    var totalUnitTests = 0
    var totalTestMethods = 0
    var totalRobolectric = 0
    var totalCommonMainFiles = 0
    var totalCommonMainLoc = 0
    var totalCommonMainPlat = 0
    var totalCommonTestFiles = 0
    var totalCommonTestLoc = 0
    var totalCommonTestPlat = 0

    for ((modulePath, _) in KmpMetricsConstants.TRACKED_MODULES) {
      val cur = report.modules[modulePath] ?: ModuleMetrics()
      val base = baseline?.modules?.get(modulePath)

      totalMainFiles += cur.mainFiles
      totalMainJava += cur.mainJavaFiles
      totalMainKotlin += cur.mainKotlinFiles
      totalMainLoc += cur.mainLoc
      totalAndroidFiles += cur.filesWithAndroidRuntimeImports
      totalAndroidImports += cur.androidRuntimeImportCount
      totalAndroidxAnn += cur.androidxAnnotationImportCount
      totalJavaIo += cur.javaIoFiles
      totalJavaNio += cur.javaNioFiles
      totalJavaSec += cur.javaSecurityFiles
      totalJavaConc += cur.javaUtilConcurrentFiles
      totalJavaNet += cur.javaNetFiles
      totalTestFiles += cur.testSourceFiles
      totalUnitTests += cur.unitTestFiles
      totalTestMethods += cur.testMethodCount
      totalRobolectric += cur.robolectricTestFiles
      totalCommonMainFiles += cur.commonMainFiles
      totalCommonMainLoc += cur.commonMainLoc
      totalCommonMainPlat += cur.commonMainPlatformImports
      totalCommonTestFiles += cur.commonTestFiles
      totalCommonTestLoc += cur.commonTestLoc
      totalCommonTestPlat += cur.commonTestPlatformImports

      sb.append("| `").append(modulePath).append("`")
      sb.append(" | ${cur.mainFiles} (${cur.mainJavaFiles}/${cur.mainKotlinFiles})")
      sb.append(" | ${cur.mainLoc}")
      sb.append(" | ${formatWithDelta(cur.filesWithAndroidRuntimeImports, base?.filesWithAndroidRuntimeImports)}")
      sb.append(" | ${formatWithDelta(cur.androidRuntimeImportCount, base?.androidRuntimeImportCount)}")
      sb.append(" | ${cur.androidxAnnotationImportCount}")
      sb.append(" | ${formatWithDelta(cur.javaIoFiles, base?.javaIoFiles)}")
      sb.append(" | ${formatWithDelta(cur.javaNioFiles, base?.javaNioFiles)}")
      sb.append(" | ${formatWithDelta(cur.javaSecurityFiles, base?.javaSecurityFiles)}")
      sb.append(" | ${formatWithDelta(cur.javaUtilConcurrentFiles, base?.javaUtilConcurrentFiles)}")
      sb.append(" | ${formatWithDelta(cur.javaNetFiles, base?.javaNetFiles)}")
      sb.append(" | ${cur.testSourceFiles} (${cur.unitTestFiles}/${cur.testMethodCount})")
      sb.append(" | ${formatWithDelta(cur.robolectricTestFiles, base?.robolectricTestFiles)}")
      sb.append(
        " | ${formatWithDelta(cur.commonMainFiles, base?.commonMainFiles)}/${cur.commonMainLoc}/${cur.commonMainPlatformImports}"
      )
      sb.append(
        " | ${formatWithDelta(cur.commonTestFiles, base?.commonTestFiles)}/${cur.commonTestLoc}/${cur.commonTestPlatformImports} |"
      )
      sb.appendLine()
    }

    sb.append("| **Total** | **$totalMainFiles ($totalMainJava/$totalMainKotlin)** | **$totalMainLoc**")
    sb.append(" | **$totalAndroidFiles** | **$totalAndroidImports** | **$totalAndroidxAnn**")
    sb.append(" | **$totalJavaIo** | **$totalJavaNio** | **$totalJavaSec** | **$totalJavaConc** | **$totalJavaNet**")
    sb.append(" | **$totalTestFiles ($totalUnitTests/$totalTestMethods)** | **$totalRobolectric**")
    sb.append(" | **$totalCommonMainFiles/$totalCommonMainLoc/$totalCommonMainPlat**")
    sb.appendLine(" | **$totalCommonTestFiles/$totalCommonTestLoc/$totalCommonTestPlat** |")
    sb.appendLine()

    sb.appendLine("## Auto-Discovered KMP Modules (`commonMain` / `commonTest`)")
    sb.appendLine()
    if (report.kmpModules.isEmpty()) {
      sb.appendLine("_None discovered (`kmpModules` is `{}`)._")
    } else {
      sb.appendLine(
        "| Module | commonMain Files | commonMain LOC | commonMain Platform Imports | commonTest Files | commonTest LOC | commonTest Platform Imports |"
      )
      sb.appendLine("| --- | ---: | ---: | ---: | ---: | ---: | ---: |")
      for ((modulePath, cur) in report.kmpModules.toSortedMap()) {
        val base = baseline?.kmpModules?.get(modulePath)
        sb.append("| `").append(modulePath).append("`")
        sb.append(" | ${formatWithDelta(cur.commonMainFiles, base?.commonMainFiles)}")
        sb.append(" | ${cur.commonMainLoc}")
        sb.append(" | ${cur.commonMainPlatformImports}")
        sb.append(" | ${formatWithDelta(cur.commonTestFiles, base?.commonTestFiles)}")
        sb.append(" | ${cur.commonTestLoc}")
        sb.appendLine(" | ${cur.commonTestPlatformImports} |")
      }
    }
    sb.appendLine()

    if (evaluation.autoRatchetImprovements.isNotEmpty()) {
      sb.appendLine("## Auto-Ratchet Reminders")
      sb.appendLine()
      sb.appendLine(
        "The following ratcheted metrics improved by >= ${KmpMetricsConstants.AUTO_RATCHET_THRESHOLD} compared to `kmp-baseline.json`:"
      )
      for (imp in evaluation.autoRatchetImprovements) {
        sb.appendLine(
          "- `${imp.modulePath}` `${imp.metricName}`: ${imp.baseline} -> ${imp.current} (${imp.deltaDisplay()})"
        )
      }
      sb.appendLine()
      sb.appendLine(
        "Run `./gradlew :kmpMetricsReport -PupdateKmpBaseline=true` to tighten `kmp-baseline.json`."
      )
      sb.appendLine()
    }

    if (evaluation.violations.isNotEmpty()) {
      sb.appendLine("## Violations")
      sb.appendLine()
      for (violation in evaluation.violations) {
        sb.appendLine("- $violation")
      }
      sb.appendLine()
    }

    return sb.toString()
  }

  private fun formatWithDelta(current: Int, baseline: Int?): String {
    if (baseline == null || current == baseline) return current.toString()
    val diff = current - baseline
    val sign = if (diff > 0) "+$diff" else "$diff"
    return "$current ($sign)"
  }
}
