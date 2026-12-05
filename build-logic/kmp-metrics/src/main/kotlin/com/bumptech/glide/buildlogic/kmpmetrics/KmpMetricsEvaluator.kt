package com.bumptech.glide.buildlogic.kmpmetrics

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonSyntaxException
import java.io.File
import java.nio.charset.StandardCharsets

object KmpMetricsJson {
  val GSON: Gson = GsonBuilder().setPrettyPrinting().create()

  private val REQUIRED_MODULE_METRIC_KEYS =
    listOf(
      "mainFiles",
      "mainJavaFiles",
      "mainKotlinFiles",
      "mainLoc",
      "filesWithAndroidRuntimeImports",
      "androidRuntimeImportCount",
      "androidxAnnotationImportCount",
      "javaIoFiles",
      "javaNioFiles",
      "javaSecurityFiles",
      "javaUtilConcurrentFiles",
      "javaNetFiles",
      "testSourceFiles",
      "unitTestFiles",
      "testMethodCount",
      "robolectricTestFiles",
      "commonMainFiles",
      "commonMainLoc",
      "commonMainPlatformImports",
      "commonTestFiles",
      "commonTestLoc",
      "commonTestPlatformImports",
    )

  sealed class BaselineParseResult {
    data class Valid(val baseline: KmpBaseline) : BaselineParseResult()

    data class Invalid(val error: String, val missing: Boolean = false) : BaselineParseResult()
  }

  fun parseBaseline(file: File): BaselineParseResult {
    if (!file.isFile) {
      return BaselineParseResult.Invalid(
        error =
          "Missing baseline file ${file.absolutePath}. Run ./gradlew :kmpMetricsReport -PupdateKmpBaseline=true to generate it.",
        missing = true,
      )
    }
    val raw = file.readText(StandardCharsets.UTF_8)
    return parseBaselineText(raw)
  }

  fun parseBaselineText(raw: String): BaselineParseResult {
    if (raw.isBlank()) {
      return BaselineParseResult.Invalid("Baseline file kmp-baseline.json is empty.")
    }
    val rootElement: JsonElement =
      try {
        JsonParser().parse(raw)
      } catch (e: JsonSyntaxException) {
        return BaselineParseResult.Invalid("Invalid JSON in kmp-baseline.json: ${e.message}")
      }

    if (!rootElement.isJsonObject) {
      return BaselineParseResult.Invalid("kmp-baseline.json root must be a JSON object.")
    }
    val rootObj = rootElement.asJsonObject

    val schemaVersion =
      rootObj.get("schemaVersion")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
        ?.asInt
        ?: return BaselineParseResult.Invalid(
          "kmp-baseline.json missing numeric 'schemaVersion'."
        )
    if (schemaVersion != KmpMetricsConstants.SCHEMA_VERSION) {
      return BaselineParseResult.Invalid(
        "Unsupported kmp-baseline.json schemaVersion=$schemaVersion (expected ${KmpMetricsConstants.SCHEMA_VERSION})."
      )
    }

    val glideVersion =
      rootObj.get("glideVersion")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
        ?.asString
        ?: return BaselineParseResult.Invalid("kmp-baseline.json missing string 'glideVersion'.")
    val baselineCommit =
      rootObj.get("baselineCommit")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
        ?.asString
        ?: return BaselineParseResult.Invalid("kmp-baseline.json missing string 'baselineCommit'.")

    val modulesObj =
      rootObj.get("modules")?.takeIf { it.isJsonObject }?.asJsonObject
        ?: return BaselineParseResult.Invalid("kmp-baseline.json missing object 'modules'.")
    val kmpModulesObj =
      rootObj.get("kmpModules")?.takeIf { it.isJsonObject }?.asJsonObject
        ?: return BaselineParseResult.Invalid("kmp-baseline.json missing object 'kmpModules'.")

    val modules = linkedMapOf<String, ModuleMetrics>()
    for ((modulePath, _) in KmpMetricsConstants.TRACKED_MODULES) {
      val entry = modulesObj.get(modulePath)
      if (entry == null || !entry.isJsonObject) {
        return BaselineParseResult.Invalid(
          "kmp-baseline.json is missing required tracked module '$modulePath'."
        )
      }
      validateModuleMetricsObject(modulePath, entry.asJsonObject)?.let { err ->
        return BaselineParseResult.Invalid(err)
      }
      modules[modulePath] = GSON.fromJson(entry, ModuleMetrics::class.java)
    }
    for (key in modulesObj.keySet()) {
      if (!modules.containsKey(key)) {
        val entry = modulesObj.get(key)
        if (entry == null || !entry.isJsonObject) {
          return BaselineParseResult.Invalid("kmp-baseline.json modules['$key'] must be an object.")
        }
        validateModuleMetricsObject(key, entry.asJsonObject)?.let { err ->
          return BaselineParseResult.Invalid(err)
        }
        modules[key] = GSON.fromJson(entry, ModuleMetrics::class.java)
      }
    }

    val kmpModules = linkedMapOf<String, ModuleMetrics>()
    for (key in kmpModulesObj.keySet().sorted()) {
      val entry = kmpModulesObj.get(key)
      if (entry == null || !entry.isJsonObject) {
        return BaselineParseResult.Invalid("kmp-baseline.json kmpModules['$key'] must be an object.")
      }
      validateModuleMetricsObject(key, entry.asJsonObject)?.let { err ->
        return BaselineParseResult.Invalid(err)
      }
      kmpModules[key] = GSON.fromJson(entry, ModuleMetrics::class.java)
    }

    return BaselineParseResult.Valid(
      KmpBaseline(
        schemaVersion = schemaVersion,
        glideVersion = glideVersion,
        baselineCommit = baselineCommit,
        modules = modules,
        kmpModules = kmpModules,
      )
    )
  }

  private fun validateModuleMetricsObject(modulePath: String, obj: JsonObject): String? {
    for (key in REQUIRED_MODULE_METRIC_KEYS) {
      val el = obj.get(key)
      if (el == null || !el.isJsonPrimitive || !el.asJsonPrimitive.isNumber) {
        return "kmp-baseline.json module '$modulePath' missing numeric field '$key'."
      }
    }
    return null
  }

  fun toJson(value: Any): String = GSON.toJson(value) + "\n"

  fun parseReport(file: File): KmpMetricsReport {
    val raw = file.readText(StandardCharsets.UTF_8)
    return GSON.fromJson(raw, KmpMetricsReport::class.java)
  }
}

object KmpMetricsEvaluator {
  fun evaluate(
    scannedTracked: Map<String, ModuleScanResult>,
    scannedKmp: Map<String, ModuleScanResult>,
    baselineParseResult: KmpMetricsJson.BaselineParseResult,
  ): EvaluationResult {
    val violations = mutableListOf<String>()
    val improvements = mutableListOf<AutoRatchetImprovement>()

    val baseline: KmpBaseline? =
      when (baselineParseResult) {
        is KmpMetricsJson.BaselineParseResult.Valid -> baselineParseResult.baseline
        is KmpMetricsJson.BaselineParseResult.Invalid -> {
          violations.add(baselineParseResult.error)
          null
        }
      }

    // Validate tracked modules
    for ((modulePath, _) in KmpMetricsConstants.TRACKED_MODULES) {
      val scan = scannedTracked[modulePath] ?: ModuleScanResult(modulePath = modulePath)
      val cur = scan.metrics
      val off = scan.offenders

      // Always enforce zero platform imports in commonMain / commonTest even if baseline is invalid.
      if (cur.commonMainPlatformImports != 0) {
        violations.add(
          formatLocationViolation(
            "[commonMain] $modulePath commonMainPlatformImports must be 0, found ${cur.commonMainPlatformImports}",
            off.commonMainPlatform,
          )
        )
      }
      if (cur.commonTestPlatformImports != 0) {
        violations.add(
          formatLocationViolation(
            "[commonTest] $modulePath commonTestPlatformImports must be 0, found ${cur.commonTestPlatformImports}",
            off.commonTestPlatform,
          )
        )
      }

      if (baseline != null) {
        val base = baseline.modules[modulePath]
        if (base == null) {
          violations.add("kmp-baseline.json is missing required tracked module '$modulePath'.")
          continue
        }

        checkLowerIsBetter(
          modulePath = modulePath,
          metricName = "filesWithAndroidRuntimeImports",
          baseline = base.filesWithAndroidRuntimeImports,
          current = cur.filesWithAndroidRuntimeImports,
          locations = off.androidRuntime,
          violations = violations,
          improvements = improvements,
        )
        checkLowerIsBetter(
          modulePath = modulePath,
          metricName = "androidRuntimeImportCount",
          baseline = base.androidRuntimeImportCount,
          current = cur.androidRuntimeImportCount,
          locations = off.androidRuntime,
          violations = violations,
          improvements = improvements,
        )
        checkLowerIsBetter(
          modulePath = modulePath,
          metricName = "javaIoFiles",
          baseline = base.javaIoFiles,
          current = cur.javaIoFiles,
          locations = off.javaIo,
          violations = violations,
          improvements = improvements,
        )
        checkLowerIsBetter(
          modulePath = modulePath,
          metricName = "javaNioFiles",
          baseline = base.javaNioFiles,
          current = cur.javaNioFiles,
          locations = off.javaNio,
          violations = violations,
          improvements = improvements,
        )
        checkLowerIsBetter(
          modulePath = modulePath,
          metricName = "javaSecurityFiles",
          baseline = base.javaSecurityFiles,
          current = cur.javaSecurityFiles,
          locations = off.javaSecurity,
          violations = violations,
          improvements = improvements,
        )
        checkLowerIsBetter(
          modulePath = modulePath,
          metricName = "javaUtilConcurrentFiles",
          baseline = base.javaUtilConcurrentFiles,
          current = cur.javaUtilConcurrentFiles,
          locations = off.javaUtilConcurrent,
          violations = violations,
          improvements = improvements,
        )
        checkLowerIsBetter(
          modulePath = modulePath,
          metricName = "javaNetFiles",
          baseline = base.javaNetFiles,
          current = cur.javaNetFiles,
          locations = off.javaNet,
          violations = violations,
          improvements = improvements,
        )
        checkLowerIsBetter(
          modulePath = modulePath,
          metricName = "robolectricTestFiles",
          baseline = base.robolectricTestFiles,
          current = cur.robolectricTestFiles,
          locations = off.robolectricTests,
          violations = violations,
          improvements = improvements,
        )
        checkHigherIsBetter(
          modulePath = modulePath,
          metricName = "commonMainFiles",
          baseline = base.commonMainFiles,
          current = cur.commonMainFiles,
          violations = violations,
          improvements = improvements,
        )
        checkHigherIsBetter(
          modulePath = modulePath,
          metricName = "commonTestFiles",
          baseline = base.commonTestFiles,
          current = cur.commonTestFiles,
          violations = violations,
          improvements = improvements,
        )
      }
    }

    // Validate auto-discovered KMP modules (and any baseline kmpModules entries)
    val allKmpPaths =
      (scannedKmp.keys + baseline?.kmpModules?.keys.orEmpty())
        .filter { it !in KmpMetricsConstants.TRACKED_MODULE_PATHS }
        .toSortedSet()

    for (modulePath in allKmpPaths) {
      val scan = scannedKmp[modulePath] ?: ModuleScanResult(modulePath = modulePath)
      val cur = scan.metrics
      val off = scan.offenders

      if (cur.commonMainPlatformImports != 0) {
        violations.add(
          formatLocationViolation(
            "[commonMain] $modulePath commonMainPlatformImports must be 0, found ${cur.commonMainPlatformImports}",
            off.commonMainPlatform,
          )
        )
      }
      if (cur.commonTestPlatformImports != 0) {
        violations.add(
          formatLocationViolation(
            "[commonTest] $modulePath commonTestPlatformImports must be 0, found ${cur.commonTestPlatformImports}",
            off.commonTestPlatform,
          )
        )
      }

      val base = baseline?.kmpModules?.get(modulePath)
      if (base != null) {
        checkHigherIsBetter(
          modulePath = modulePath,
          metricName = "commonMainFiles",
          baseline = base.commonMainFiles,
          current = cur.commonMainFiles,
          violations = violations,
          improvements = improvements,
        )
        checkHigherIsBetter(
          modulePath = modulePath,
          metricName = "commonTestFiles",
          baseline = base.commonTestFiles,
          current = cur.commonTestFiles,
          violations = violations,
          improvements = improvements,
        )
      }
    }

    return EvaluationResult(
      passed = violations.isEmpty(),
      baselinePresent = baseline != null,
      baselineCommit = baseline?.baselineCommit ?: "unknown",
      violations = violations,
      autoRatchetImprovements = improvements,
    )
  }

  private fun checkLowerIsBetter(
    modulePath: String,
    metricName: String,
    baseline: Int,
    current: Int,
    locations: List<String>,
    violations: MutableList<String>,
    improvements: MutableList<AutoRatchetImprovement>,
  ) {
    if (current > baseline) {
      violations.add(
        formatLocationViolation(
          "[ratchet] $modulePath $metricName regressed: baseline=$baseline, current=$current",
          locations,
        )
      )
    } else if (baseline - current >= KmpMetricsConstants.AUTO_RATCHET_THRESHOLD) {
      improvements.add(
        AutoRatchetImprovement(
          modulePath = modulePath,
          metricName = metricName,
          baseline = baseline,
          current = current,
          improvement = baseline - current,
          lowerIsBetter = true,
        )
      )
    }
  }

  private fun checkHigherIsBetter(
    modulePath: String,
    metricName: String,
    baseline: Int,
    current: Int,
    violations: MutableList<String>,
    improvements: MutableList<AutoRatchetImprovement>,
  ) {
    if (current < baseline) {
      violations.add(
        "[ratchet] $modulePath $metricName regressed: baseline=$baseline, current=$current"
      )
    } else if (current - baseline >= KmpMetricsConstants.AUTO_RATCHET_THRESHOLD) {
      improvements.add(
        AutoRatchetImprovement(
          modulePath = modulePath,
          metricName = metricName,
          baseline = baseline,
          current = current,
          improvement = current - baseline,
          lowerIsBetter = false,
        )
      )
    }
  }

  private fun formatLocationViolation(header: String, locations: List<String>): String {
    if (locations.isEmpty()) return header
    val sb = StringBuilder(header)
    for (loc in locations) {
      sb.append('\n').append("    - ").append(loc)
    }
    return sb.toString()
  }
}
