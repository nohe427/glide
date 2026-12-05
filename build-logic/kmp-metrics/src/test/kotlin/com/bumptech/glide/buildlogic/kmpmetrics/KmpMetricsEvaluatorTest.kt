package com.bumptech.glide.buildlogic.kmpmetrics

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class KmpMetricsEvaluatorTest {

  private fun baselineWithDefaults(
    overrides: Map<String, ModuleMetrics> = emptyMap(),
    kmpOverrides: Map<String, ModuleMetrics> = emptyMap(),
  ): KmpBaseline {
    val modules = linkedMapOf<String, ModuleMetrics>()
    for ((path, _) in KmpMetricsConstants.TRACKED_MODULES) {
      modules[path] = overrides[path] ?: ModuleMetrics()
    }
    return KmpBaseline(
      schemaVersion = KmpMetricsConstants.SCHEMA_VERSION,
      glideVersion = "5.0.10",
      baselineCommit = "abc1234",
      modules = modules,
      kmpModules = kmpOverrides,
    )
  }

  private fun scanResultsFromMetrics(
    metricsByModule: Map<String, ModuleMetrics>,
    offendersByModule: Map<String, ModuleOffenders> = emptyMap(),
  ): Map<String, ModuleScanResult> {
    val out = linkedMapOf<String, ModuleScanResult>()
    for ((path, _) in KmpMetricsConstants.TRACKED_MODULES) {
      out[path] =
        ModuleScanResult(
          modulePath = path,
          metrics = metricsByModule[path] ?: ModuleMetrics(),
          offenders = offendersByModule[path] ?: ModuleOffenders(),
        )
    }
    return out
  }

  @Test
  fun evaluate_passesWhenMetricsMatchOrImproveAndEmitsAutoRatchetReminderAtFive() {
    val baseLib =
      ModuleMetrics(
        mainFiles = 315,
        filesWithAndroidRuntimeImports = 200,
        androidRuntimeImportCount = 674,
        javaIoFiles = 96,
        robolectricTestFiles = 9,
      )
    val curLib =
      baseLib.copy(
        filesWithAndroidRuntimeImports = 198,
        androidRuntimeImportCount = 669, // -5 -> triggers reminder!
        javaIoFiles = 92, // -4 -> below threshold 5
      )

    val baseline = baselineWithDefaults(overrides = mapOf(":library" to baseLib))
    val scanned = scanResultsFromMetrics(mapOf(":library" to curLib))

    val eval =
      KmpMetricsEvaluator.evaluate(
        scannedTracked = scanned,
        scannedKmp = emptyMap(),
        baselineParseResult = KmpMetricsJson.BaselineParseResult.Valid(baseline),
      )

    assertThat(eval.passed).isTrue()
    assertThat(eval.violations).isEmpty()
    assertThat(eval.autoRatchetImprovements).hasSize(1)
    assertThat(eval.autoRatchetImprovements.single().modulePath).isEqualTo(":library")
    assertThat(eval.autoRatchetImprovements.single().metricName)
      .isEqualTo("androidRuntimeImportCount")
    assertThat(eval.autoRatchetImprovements.single().improvement).isEqualTo(5)

    val report =
      KmpMetricsReport(
        schemaVersion = 1,
        glideVersion = "5.0.10",
        baselineCommit = "abc1234",
        baselinePresent = true,
        passed = eval.passed,
        modules = scanned.mapValues { it.value.metrics },
        kmpModules = emptyMap(),
      )
    val md = KmpMetricsReportFormatter.formatMarkdown(report, baseline, eval)
    assertThat(md).contains("Auto-Ratchet Reminders")
    assertThat(md).contains(":library")
    assertThat(md).contains("androidRuntimeImportCount")
    assertThat(md).contains("./gradlew :kmpMetricsReport -PupdateKmpBaseline=true")
  }

  @Test
  fun evaluate_failsWithActionableFileLineWhenAndroidOrJavaIoInjectedOrRobolectricOrCommonShrinks() {
    val baseLib = ModuleMetrics(mainFiles = 10, commonMainFiles = 3)
    val curLib =
      baseLib.copy(
        filesWithAndroidRuntimeImports = 1,
        androidRuntimeImportCount = 1,
        javaIoFiles = 1,
        robolectricTestFiles = 1,
        commonMainFiles = 2,
      )
    val offLib =
      ModuleOffenders(
        androidRuntime =
          listOf("library/src/main/java/com/bumptech/glide/util/LruCache.java:5: import android.os.Looper"),
        javaIo =
          listOf("library/src/main/java/com/bumptech/glide/util/LruCache.java:6: import java.io.File"),
        robolectricTests = listOf("library/src/test/java/NewRoboTest.java"),
      )

    val baseline = baselineWithDefaults(overrides = mapOf(":library" to baseLib))
    val scanned =
      scanResultsFromMetrics(
        mapOf(":library" to curLib),
        mapOf(":library" to offLib),
      )

    val eval =
      KmpMetricsEvaluator.evaluate(
        scannedTracked = scanned,
        scannedKmp = emptyMap(),
        baselineParseResult = KmpMetricsJson.BaselineParseResult.Valid(baseline),
      )

    assertThat(eval.passed).isFalse()
    val joined = eval.violations.joinToString("\n")
    assertThat(joined).contains("filesWithAndroidRuntimeImports regressed")
    assertThat(joined).contains("androidRuntimeImportCount regressed")
    assertThat(joined).contains("LruCache.java:5: import android.os.Looper")
    assertThat(joined).contains("javaIoFiles regressed")
    assertThat(joined).contains("LruCache.java:6: import java.io.File")
    assertThat(joined).contains("robolectricTestFiles regressed")
    assertThat(joined).contains("NewRoboTest.java")
    assertThat(joined).contains("commonMainFiles regressed")
  }

  @Test
  fun evaluate_hardFailsOnAnyPlatformImportInCommonMainOrCommonTestForKmpModules() {
    val baseline =
      baselineWithDefaults(
        kmpOverrides = mapOf(":kmp-core" to ModuleMetrics(commonMainFiles = 2, commonTestFiles = 1))
      )
    val scannedTracked = scanResultsFromMetrics(emptyMap())
    val scannedKmp =
      mapOf(
        ":kmp-core" to
          ModuleScanResult(
            modulePath = ":kmp-core",
            metrics =
              ModuleMetrics(
                commonMainFiles = 2,
                commonMainPlatformImports = 1,
                commonTestFiles = 1,
                commonTestPlatformImports = 1,
              ),
            offenders =
              ModuleOffenders(
                commonMainPlatform = listOf("kmp-core/src/commonMain/kotlin/Foo.kt:4: java.io.File"),
                commonTestPlatform = listOf("kmp-core/src/commonTest/kotlin/FooTest.kt:2: import android.os.Looper"),
              ),
          )
      )

    val eval =
      KmpMetricsEvaluator.evaluate(
        scannedTracked = scannedTracked,
        scannedKmp = scannedKmp,
        baselineParseResult = KmpMetricsJson.BaselineParseResult.Valid(baseline),
      )

    assertThat(eval.passed).isFalse()
    val joined = eval.violations.joinToString("\n")
    assertThat(joined).contains("commonMainPlatformImports must be 0")
    assertThat(joined).contains("Foo.kt:4: java.io.File")
    assertThat(joined).contains("commonTestPlatformImports must be 0")
    assertThat(joined).contains("FooTest.kt:2: import android.os.Looper")
  }

  @Test
  fun parseBaselineText_rejectsWrongSchemaOrMissingTrackedModuleOrMissingField() {
    val wrongSchema =
      """{"schemaVersion":2,"glideVersion":"5.0.10","baselineCommit":"abc","modules":{},"kmpModules":{}}"""
    assertThat(KmpMetricsJson.parseBaselineText(wrongSchema))
      .isInstanceOf(KmpMetricsJson.BaselineParseResult.Invalid::class.java)

    val missingModule =
      """{"schemaVersion":1,"glideVersion":"5.0.10","baselineCommit":"abc","modules":{},"kmpModules":{}}"""
    val res = KmpMetricsJson.parseBaselineText(missingModule)
    assertThat(res).isInstanceOf(KmpMetricsJson.BaselineParseResult.Invalid::class.java)
    assertThat((res as KmpMetricsJson.BaselineParseResult.Invalid).error).contains(":library")
  }

  @Test
  fun evaluate_failsOnJavaNioSecurityConcurrentNetRegressionsAndDeletedKmpModule() {
    val baseline =
      baselineWithDefaults(
        overrides = mapOf(":annotation" to ModuleMetrics(mainFiles = 7)),
        kmpOverrides = mapOf(":kmp-core" to ModuleMetrics(commonMainFiles = 2, commonTestFiles = 1)),
      )
    val scanned =
      scanResultsFromMetrics(
        mapOf(
          ":annotation" to
            ModuleMetrics(
              mainFiles = 7,
              javaNioFiles = 1,
              javaSecurityFiles = 1,
              javaUtilConcurrentFiles = 1,
              javaNetFiles = 1,
            )
        ),
        mapOf(
          ":annotation" to
            ModuleOffenders(
              javaNio = listOf("annotation/src/main/java/A.java:2: import java.nio.ByteBuffer"),
              javaSecurity = listOf("annotation/src/main/java/B.java:2: import java.security.MessageDigest"),
              javaUtilConcurrent = listOf("annotation/src/main/java/C.java:2: import java.util.concurrent.Executor"),
              javaNet = listOf("annotation/src/main/java/D.java:2: import java.net.URL"),
            )
        ),
      )

    val eval =
      KmpMetricsEvaluator.evaluate(
        scannedTracked = scanned,
        scannedKmp = emptyMap(), // :kmp-core commonMain/commonTest removed completely
        baselineParseResult = KmpMetricsJson.BaselineParseResult.Valid(baseline),
      )

    assertThat(eval.passed).isFalse()
    val joined = eval.violations.joinToString("\n")
    assertThat(joined).contains("javaNioFiles regressed")
    assertThat(joined).contains("A.java:2: import java.nio.ByteBuffer")
    assertThat(joined).contains("javaSecurityFiles regressed")
    assertThat(joined).contains("B.java:2: import java.security.MessageDigest")
    assertThat(joined).contains("javaUtilConcurrentFiles regressed")
    assertThat(joined).contains("C.java:2: import java.util.concurrent.Executor")
    assertThat(joined).contains("javaNetFiles regressed")
    assertThat(joined).contains("D.java:2: import java.net.URL")
    assertThat(joined).contains(":kmp-core commonMainFiles regressed")
    assertThat(joined).contains(":kmp-core commonTestFiles regressed")
  }
}
