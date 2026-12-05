package com.bumptech.glide.buildlogic.kmpmetrics

object KmpMetricsConstants {
  const val SCHEMA_VERSION = 1
  const val AUTO_RATCHET_THRESHOLD = 5

  val TRACKED_MODULES: List<Pair<String, String>> =
    listOf(
      ":library" to "library",
      ":library:test" to "library/test",
      ":third_party:disklrucache" to "third_party/disklrucache",
      ":third_party:gif_decoder" to "third_party/gif_decoder",
      ":annotation" to "annotation",
      ":integration:compose" to "integration/compose",
      ":integration:ktx" to "integration/ktx",
    )

  val TRACKED_MODULE_PATHS: Set<String> = TRACKED_MODULES.map { it.first }.toSet()
}

enum class SourceSetType {
  MAIN,
  TEST,
  COMMON_MAIN,
  COMMON_TEST,
}

data class ModuleMetrics(
  val mainFiles: Int = 0,
  val mainJavaFiles: Int = 0,
  val mainKotlinFiles: Int = 0,
  val mainLoc: Int = 0,
  val filesWithAndroidRuntimeImports: Int = 0,
  val androidRuntimeImportCount: Int = 0,
  val androidxAnnotationImportCount: Int = 0,
  val javaIoFiles: Int = 0,
  val javaNioFiles: Int = 0,
  val javaSecurityFiles: Int = 0,
  val javaUtilConcurrentFiles: Int = 0,
  val javaNetFiles: Int = 0,
  val testSourceFiles: Int = 0,
  val unitTestFiles: Int = 0,
  val testMethodCount: Int = 0,
  val robolectricTestFiles: Int = 0,
  val commonMainFiles: Int = 0,
  val commonMainLoc: Int = 0,
  val commonMainPlatformImports: Int = 0,
  val commonTestFiles: Int = 0,
  val commonTestLoc: Int = 0,
  val commonTestPlatformImports: Int = 0,
)

data class ModuleOffenders(
  val androidRuntime: List<String> = emptyList(),
  val javaIo: List<String> = emptyList(),
  val javaNio: List<String> = emptyList(),
  val javaSecurity: List<String> = emptyList(),
  val javaUtilConcurrent: List<String> = emptyList(),
  val javaNet: List<String> = emptyList(),
  val robolectricTests: List<String> = emptyList(),
  val commonMainPlatform: List<String> = emptyList(),
  val commonTestPlatform: List<String> = emptyList(),
)

data class ModuleScanResult(
  val modulePath: String = "",
  val metrics: ModuleMetrics = ModuleMetrics(),
  val offenders: ModuleOffenders = ModuleOffenders(),
)

data class KmpBaseline(
  val schemaVersion: Int = KmpMetricsConstants.SCHEMA_VERSION,
  val glideVersion: String = "unknown",
  val baselineCommit: String = "unknown",
  val modules: Map<String, ModuleMetrics> = emptyMap(),
  val kmpModules: Map<String, ModuleMetrics> = emptyMap(),
)

data class AutoRatchetImprovement(
  val modulePath: String = "",
  val metricName: String = "",
  val baseline: Int = 0,
  val current: Int = 0,
  val improvement: Int = 0,
  val lowerIsBetter: Boolean = true,
) {
  fun deltaDisplay(): String {
    val diff = current - baseline
    return if (diff >= 0) "+$diff" else "$diff"
  }
}

data class EvaluationResult(
  val passed: Boolean = true,
  val baselinePresent: Boolean = false,
  val baselineCommit: String = "unknown",
  val violations: List<String> = emptyList(),
  val autoRatchetImprovements: List<AutoRatchetImprovement> = emptyList(),
)

data class KmpMetricsReport(
  val schemaVersion: Int = KmpMetricsConstants.SCHEMA_VERSION,
  val glideVersion: String = "unknown",
  val baselineCommit: String = "unknown",
  val baselinePresent: Boolean = false,
  val passed: Boolean = true,
  val modules: Map<String, ModuleMetrics> = emptyMap(),
  val kmpModules: Map<String, ModuleMetrics> = emptyMap(),
  val offenders: Map<String, ModuleOffenders> = emptyMap(),
  val violations: List<String> = emptyList(),
  val autoRatchetReminders: List<String> = emptyList(),
)
