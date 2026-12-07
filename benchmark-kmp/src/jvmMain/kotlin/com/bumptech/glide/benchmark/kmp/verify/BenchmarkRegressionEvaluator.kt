package com.bumptech.glide.benchmark.kmp.verify

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonSyntaxException
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlin.math.abs

private const val SMOKE_COMPOSE_LATENCY_PCT: Double = 20.0
private const val FULL_COMPOSE_LATENCY_PCT: Double = 15.0

enum class BenchmarkProfileMode(
    val cliName: String,
    val maxLatencyRegressionPct: Double,
    val composePreloadMaxLatencyRegressionPct: Double,
) {
    SMOKE(
        cliName = "smoke",
        maxLatencyRegressionPct = 10.0,
        composePreloadMaxLatencyRegressionPct = SMOKE_COMPOSE_LATENCY_PCT,
    ),
    FULL(
        cliName = "full",
        maxLatencyRegressionPct = 5.0,
        composePreloadMaxLatencyRegressionPct = FULL_COMPOSE_LATENCY_PCT,
    );

    companion object {
        fun parse(raw: String?): BenchmarkProfileMode {
            val normalized = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
            return when (normalized) {
                "",
                "smoke" -> SMOKE
                "full" -> FULL
                else ->
                    throw IllegalArgumentException(
                        "Unsupported benchmarkMode '$raw'. Expected 'smoke' or 'full'."
                    )
            }
        }
    }
}

data class BenchmarkThresholds(
    val hitAllocDeltaMaxBytes: Double = 1.0,
    val composeHitAllocDeltaMaxBytes: Double = DEFAULT_COMPOSE_HIT_ALLOC_MAX_BYTES,
    val throughputAllocRegressionMaxPct: Double = 5.0,
    val preloadAllocRegressionMaxPct: Double = DEFAULT_PRELOAD_ALLOC_MAX_PCT,
    val minLatencyRegressionDeltaNs: Double = DEFAULT_MIN_LATENCY_DELTA_NS,
) {
    init {
        require(hitAllocDeltaMaxBytes > 0.0 && hitAllocDeltaMaxBytes < 16.0) {
            "hitAllocDeltaMaxBytes must be in (0.0, 16.0), got $hitAllocDeltaMaxBytes"
        }
        require(composeHitAllocDeltaMaxBytes >= hitAllocDeltaMaxBytes) {
            "composeHitAllocDeltaMaxBytes must be >= hitAllocDeltaMaxBytes"
        }
        require(throughputAllocRegressionMaxPct >= 0.0) {
            "throughputAllocRegressionMaxPct must be >= 0.0, got $throughputAllocRegressionMaxPct"
        }
        require(preloadAllocRegressionMaxPct >= throughputAllocRegressionMaxPct) {
            "preloadAllocRegressionMaxPct must be >= throughputAllocRegressionMaxPct"
        }
        require(minLatencyRegressionDeltaNs >= 0.0) {
            "minLatencyRegressionDeltaNs must be >= 0.0, got $minLatencyRegressionDeltaNs"
        }
    }

    companion object {
        const val DEFAULT_COMPOSE_HIT_ALLOC_MAX_BYTES: Double = 320.0
        const val DEFAULT_PRELOAD_ALLOC_MAX_PCT: Double = 12.0
        const val DEFAULT_MIN_LATENCY_DELTA_NS: Double = 1.0
    }
}

data class BenchmarkMetricRecord(
    val fullName: String,
    val shortName: String,
    val mode: String,
    val latencyNsPerOp: Double,
    val latencyUnit: String,
    val allocBytesPerOp: Double,
    val allocUnit: String,
)

enum class GateKind(val label: String) {
    HIT_ZERO_ALLOC("hit (0 B/op)"),
    HIT_COMPOSE_BOUNDED("hit (<320 B/op)"),
    PRELOAD_LOOKAHEAD("preload (<=+12%)"),
    THROUGHPUT("throughput"),
}

data class BenchmarkComparisonRow(
    val fullName: String,
    val shortName: String,
    val gateKind: GateKind,
    val baselineLatencyNs: Double,
    val currentLatencyNs: Double,
    val latencyDeltaPct: Double,
    val baselineAllocBytes: Double,
    val currentAllocBytes: Double,
    val allocDeltaBytes: Double,
    val allocDeltaPct: Double?,
    val passed: Boolean,
    val failureReasons: List<String>,
)

data class BenchmarkEvaluationResult(
    val profileMode: BenchmarkProfileMode,
    val passed: Boolean,
    val rows: List<BenchmarkComparisonRow>,
    val violations: List<String>,
    val markdownSummary: String,
)

object BenchmarkRegressionEvaluator {
    private val ALLOC_METRIC_KEYS = listOf("·gc.alloc.rate.norm", "gc.alloc.rate.norm")

    fun parseJmhReportFile(file: File): Map<String, BenchmarkMetricRecord> {
        require(file.isFile) { "Missing JMH benchmark report JSON: ${file.absolutePath}" }
        return parseJmhReport(file.readText(StandardCharsets.UTF_8), sourceName = file.path)
    }

    fun parseJmhReport(
        jsonText: String,
        sourceName: String = "<json>",
    ): Map<String, BenchmarkMetricRecord> {
        if (jsonText.isBlank()) {
            throw IllegalArgumentException("Empty JMH benchmark report in $sourceName")
        }
        val root: JsonElement =
            try {
                JsonParser().parse(jsonText)
            } catch (e: JsonSyntaxException) {
                throw IllegalArgumentException(
                    "Invalid JSON in JMH benchmark report $sourceName: ${e.message}",
                    e,
                )
            }
        if (!root.isJsonArray) {
            throw IllegalArgumentException("JMH report root must be a JSON array in $sourceName")
        }
        val array = root.asJsonArray
        if (array.size() == 0) {
            throw IllegalArgumentException("JMH report contains 0 benchmark entries in $sourceName")
        }

        val records = linkedMapOf<String, BenchmarkMetricRecord>()
        for (idx in 0 until array.size()) {
            val itemEl = array.get(idx)
            if (!itemEl.isJsonObject) {
                throw IllegalArgumentException(
                    "JMH report entry #$idx is not a JSON object in $sourceName"
                )
            }
            val obj = itemEl.asJsonObject
            val fullName =
                obj.get("benchmark")?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
            if (fullName.isEmpty()) {
                throw IllegalArgumentException(
                    "JMH report entry #$idx is missing 'benchmark' name in $sourceName"
                )
            }
            val mode = obj.get("mode")?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()

            val primaryMetric =
                obj.get("primaryMetric")?.takeIf { it.isJsonObject }?.asJsonObject
                    ?: throw IllegalArgumentException(
                        "Benchmark '$fullName' missing 'primaryMetric' in $sourceName"
                    )
            val latency =
                readFiniteDouble(primaryMetric, "score")
                    ?: throw IllegalArgumentException(
                        "Benchmark '$fullName' missing finite primaryMetric.score in $sourceName"
                    )
            val latencyUnit =
                primaryMetric
                    .get("scoreUnit")
                    ?.takeIf { it.isJsonPrimitive }
                    ?.asString
                    ?.trim()
                    .orEmpty()

            val secondaryMetrics =
                obj.get("secondaryMetrics")?.takeIf { it.isJsonObject }?.asJsonObject
                    ?: throw IllegalArgumentException(
                        "Benchmark '$fullName' missing 'secondaryMetrics' (is -prof gc enabled?) in $sourceName"
                    )
            val allocMetricObj =
                ALLOC_METRIC_KEYS.firstNotNullOfOrNull { key ->
                    secondaryMetrics.get(key)?.takeIf { it.isJsonObject }?.asJsonObject
                }
                    ?: throw IllegalArgumentException(
                        "Benchmark '$fullName' missing gc.alloc.rate.norm in secondaryMetrics in $sourceName"
                    )
            val allocBytes =
                readFiniteDouble(allocMetricObj, "score")
                    ?: throw IllegalArgumentException(
                        "Benchmark '$fullName' missing finite gc.alloc.rate.norm score in $sourceName"
                    )
            val allocUnit =
                allocMetricObj
                    .get("scoreUnit")
                    ?.takeIf { it.isJsonPrimitive }
                    ?.asString
                    ?.trim()
                    .orEmpty()

            records[fullName] =
                BenchmarkMetricRecord(
                    fullName = fullName,
                    shortName = toShortName(fullName),
                    mode = mode,
                    latencyNsPerOp = latency,
                    latencyUnit = latencyUnit,
                    allocBytesPerOp = allocBytes,
                    allocUnit = allocUnit,
                )
        }
        return records
    }

    fun isZeroAllocHitPath(benchmarkName: String): Boolean {
        val shortName = toShortName(benchmarkName)
        if (shortName.startsWith("EngineMemoryHitBenchmark.")) {
            return true
        }
        if (shortName.startsWith("GlideComposeMemoryHitBenchmark.inferredGlideSize")) {
            return true
        }
        if (shortName.startsWith("LruCacheBenchmark.getHit_")) {
            return true
        }
        if (
            shortName.startsWith("LruArrayPoolBenchmark.getAndPut_") && shortName.endsWith("_hit")
        ) {
            return true
        }
        if (shortName == "SafeKeyGeneratorBenchmark.getSafeKey_cacheHit") {
            return true
        }
        return false
    }

    fun isBoundedComposeHitPath(benchmarkName: String): Boolean =
        toShortName(benchmarkName) == "GlideComposeMemoryHitBenchmark.glidePainterMemoryCacheHit"

    fun isPreloadLookaheadPath(benchmarkName: String): Boolean =
        toShortName(benchmarkName).startsWith("PreloadWindowTrackerBenchmark.")

    fun evaluateFiles(
        baselineFile: File,
        candidateFile: File,
        profileMode: BenchmarkProfileMode,
        thresholds: BenchmarkThresholds = BenchmarkThresholds(),
    ): BenchmarkEvaluationResult {
        val baseline = parseJmhReportFile(baselineFile)
        val candidate = parseJmhReportFile(candidateFile)
        return evaluate(baseline, candidate, profileMode, thresholds)
    }

    fun evaluateJson(
        baselineJson: String,
        candidateJson: String,
        profileMode: BenchmarkProfileMode,
        thresholds: BenchmarkThresholds = BenchmarkThresholds(),
    ): BenchmarkEvaluationResult {
        val baseline = parseJmhReport(baselineJson, sourceName = "baseline")
        val candidate = parseJmhReport(candidateJson, sourceName = "candidate")
        return evaluate(baseline, candidate, profileMode, thresholds)
    }

    fun evaluate(
        baseline: Map<String, BenchmarkMetricRecord>,
        candidate: Map<String, BenchmarkMetricRecord>,
        profileMode: BenchmarkProfileMode,
        thresholds: BenchmarkThresholds = BenchmarkThresholds(),
    ): BenchmarkEvaluationResult {
        val rows = mutableListOf<BenchmarkComparisonRow>()
        val violations = mutableListOf<String>()

        for ((fullName, base) in baseline) {
            val cur = candidate[fullName]
            if (cur == null) {
                violations.add(
                    "Missing benchmark in candidate report: ${base.shortName} ($fullName)"
                )
                continue
            }

            val gateKind =
                when {
                    isZeroAllocHitPath(fullName) -> GateKind.HIT_ZERO_ALLOC
                    isBoundedComposeHitPath(fullName) -> GateKind.HIT_COMPOSE_BOUNDED
                    isPreloadLookaheadPath(fullName) -> GateKind.PRELOAD_LOOKAHEAD
                    else -> GateKind.THROUGHPUT
                }

            val latencyDeltaPct =
                if (base.latencyNsPerOp > 0.0) {
                    ((cur.latencyNsPerOp - base.latencyNsPerOp) / base.latencyNsPerOp) * 100.0
                } else {
                    0.0
                }
            val allocDeltaBytes = cur.allocBytesPerOp - base.allocBytesPerOp
            val allocDeltaPct =
                if (base.allocBytesPerOp > 0.0) {
                    (allocDeltaBytes / base.allocBytesPerOp) * 100.0
                } else {
                    null
                }

            val rowFailures = mutableListOf<String>()
            when (gateKind) {
                GateKind.HIT_ZERO_ALLOC -> {
                    if (allocDeltaBytes >= thresholds.hitAllocDeltaMaxBytes) {
                        val msg =
                            "${base.shortName}: hit-path allocation regression " +
                                "${formatNum(base.allocBytesPerOp)} -> ${formatNum(cur.allocBytesPerOp)} B/op " +
                                "(+${formatNum(allocDeltaBytes)} B/op >= ${formatNum(thresholds.hitAllocDeltaMaxBytes)} B/op limit)"
                        rowFailures.add(msg)
                        violations.add(msg)
                    }
                }
                GateKind.HIT_COMPOSE_BOUNDED -> {
                    if (allocDeltaBytes >= thresholds.composeHitAllocDeltaMaxBytes) {
                        val msg =
                            "${base.shortName}: Compose hit-path allocation regression " +
                                "${formatNum(base.allocBytesPerOp)} -> ${formatNum(cur.allocBytesPerOp)} B/op " +
                                "(+${formatNum(allocDeltaBytes)} B/op >= ${formatNum(thresholds.composeHitAllocDeltaMaxBytes)} B/op limit)"
                        rowFailures.add(msg)
                        violations.add(msg)
                    }
                }
                GateKind.PRELOAD_LOOKAHEAD -> {
                    val preloadRegressed =
                        isPctAllocRegressed(
                            baselineAllocBytes = base.allocBytesPerOp,
                            allocDeltaBytes = allocDeltaBytes,
                            allocDeltaPct = allocDeltaPct,
                            maxAllocPct = thresholds.preloadAllocRegressionMaxPct,
                            minDeltaBytes = thresholds.hitAllocDeltaMaxBytes,
                        )
                    if (preloadRegressed) {
                        val pctText = allocDeltaPct?.let { formatSignedPct(it) } ?: "N/A"
                        val msg =
                            "${base.shortName}: preload allocation regression " +
                                "${formatNum(base.allocBytesPerOp)} -> " +
                                "${formatNum(cur.allocBytesPerOp)} B/op " +
                                "($pctText > " +
                                "+${formatNum(thresholds.preloadAllocRegressionMaxPct)}%)"
                        rowFailures.add(msg)
                        violations.add(msg)
                    }
                }
                GateKind.THROUGHPUT -> {
                    val throughputAllocRegressed =
                        isPctAllocRegressed(
                            baselineAllocBytes = base.allocBytesPerOp,
                            allocDeltaBytes = allocDeltaBytes,
                            allocDeltaPct = allocDeltaPct,
                            maxAllocPct = thresholds.throughputAllocRegressionMaxPct,
                            minDeltaBytes = thresholds.hitAllocDeltaMaxBytes,
                        )
                    if (throughputAllocRegressed) {
                        val pctText = allocDeltaPct?.let { formatSignedPct(it) } ?: "N/A"
                        val msg =
                            "${base.shortName}: allocation regression " +
                                "${formatNum(base.allocBytesPerOp)} -> ${formatNum(cur.allocBytesPerOp)} B/op " +
                                "($pctText > +${formatNum(thresholds.throughputAllocRegressionMaxPct)}%)"
                        rowFailures.add(msg)
                        violations.add(msg)
                    }
                }
            }

            val maxLatencyPct =
                when (gateKind) {
                    GateKind.HIT_COMPOSE_BOUNDED,
                    GateKind.PRELOAD_LOOKAHEAD -> profileMode.composePreloadMaxLatencyRegressionPct
                    GateKind.HIT_ZERO_ALLOC,
                    GateKind.THROUGHPUT -> profileMode.maxLatencyRegressionPct
                }
            val latencyDeltaNs = cur.latencyNsPerOp - base.latencyNsPerOp
            if (
                latencyDeltaPct > maxLatencyPct &&
                    latencyDeltaNs >= thresholds.minLatencyRegressionDeltaNs
            ) {
                val msg =
                    "${base.shortName}: latency regression " +
                        "${formatNum(base.latencyNsPerOp)} -> " +
                        "${formatNum(cur.latencyNsPerOp)} ns/op " +
                        "(${formatSignedPct(latencyDeltaPct)} > " +
                        "+${formatNum(maxLatencyPct)}% for ${profileMode.cliName})"
                rowFailures.add(msg)
                violations.add(msg)
            }

            rows.add(
                BenchmarkComparisonRow(
                    fullName = fullName,
                    shortName = base.shortName,
                    gateKind = gateKind,
                    baselineLatencyNs = base.latencyNsPerOp,
                    currentLatencyNs = cur.latencyNsPerOp,
                    latencyDeltaPct = latencyDeltaPct,
                    baselineAllocBytes = base.allocBytesPerOp,
                    currentAllocBytes = cur.allocBytesPerOp,
                    allocDeltaBytes = allocDeltaBytes,
                    allocDeltaPct = allocDeltaPct,
                    passed = rowFailures.isEmpty(),
                    failureReasons = rowFailures,
                )
            )
        }

        val markdown = formatMarkdown(profileMode, thresholds, rows, violations)
        return BenchmarkEvaluationResult(
            profileMode = profileMode,
            passed = violations.isEmpty(),
            rows = rows,
            violations = violations,
            markdownSummary = markdown,
        )
    }

    private fun formatMarkdown(
        profileMode: BenchmarkProfileMode,
        thresholds: BenchmarkThresholds,
        rows: List<BenchmarkComparisonRow>,
        violations: List<String>,
    ): String = buildString {
        val statusLabel = if (violations.isEmpty()) "PASSED" else "FAILED"
        appendLine("## `:benchmark-kmp` Benchmark Regression Check ($statusLabel)")
        appendLine()
        appendLine(
            "- Profile mode: `${profileMode.cliName}` " +
                "(latency limit `<= +${formatNum(profileMode.maxLatencyRegressionPct)}%`, " +
                "compose/preload latency limit " +
                "`<= +${formatNum(profileMode.composePreloadMaxLatencyRegressionPct)}%` " +
                "with `>= +${formatNum(thresholds.minLatencyRegressionDeltaNs)} ns/op` floor, " +
                "hit-path alloc delta `< +${formatNum(thresholds.hitAllocDeltaMaxBytes)} B/op`, " +
                "compose hit-path alloc delta " +
                "`< +${formatNum(thresholds.composeHitAllocDeltaMaxBytes)} B/op`, " +
                "preload alloc limit " +
                "`<= +${formatNum(thresholds.preloadAllocRegressionMaxPct)}%`, " +
                "throughput alloc limit `<= +${formatNum(thresholds.throughputAllocRegressionMaxPct)}%`)"
        )
        appendLine()
        appendLine(
            "| Benchmark | Gate | Baseline ns/op | Current ns/op | Latency Δ | Baseline B/op | Current B/op | Alloc Δ | Status |"
        )
        appendLine("| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | :---: |")
        for (row in rows) {
            val allocDeltaText =
                if (
                    row.gateKind == GateKind.HIT_ZERO_ALLOC ||
                        row.gateKind == GateKind.HIT_COMPOSE_BOUNDED
                ) {
                    "${formatSignedBytes(row.allocDeltaBytes)} B/op"
                } else {
                    val pctSuffix = row.allocDeltaPct?.let { " (${formatSignedPct(it)})" }.orEmpty()
                    "${formatSignedBytes(row.allocDeltaBytes)} B/op$pctSuffix"
                }
            val rowStatus = if (row.passed) "PASS" else "FAIL"
            appendLine(
                "| `${row.shortName}` | ${row.gateKind.label} | " +
                    "${formatNum(row.baselineLatencyNs)} | ${formatNum(row.currentLatencyNs)} | " +
                    "${formatSignedPct(row.latencyDeltaPct)} | " +
                    "${formatNum(row.baselineAllocBytes)} | ${formatNum(row.currentAllocBytes)} | " +
                    "$allocDeltaText | $rowStatus |"
            )
        }
        if (violations.isNotEmpty()) {
            appendLine()
            appendLine("### Violations")
            violations.forEach { v -> appendLine("- $v") }
        }
    }

    private fun isPctAllocRegressed(
        baselineAllocBytes: Double,
        allocDeltaBytes: Double,
        allocDeltaPct: Double?,
        maxAllocPct: Double,
        minDeltaBytes: Double,
    ): Boolean =
        if (baselineAllocBytes >= 1.0) {
            val pct = allocDeltaPct ?: 0.0
            pct > maxAllocPct && allocDeltaBytes >= minDeltaBytes
        } else {
            allocDeltaBytes >= minDeltaBytes
        }

    private fun toShortName(fullName: String): String {
        val parts = fullName.split('.')
        return if (parts.size >= 2) {
            "${parts[parts.size - 2]}.${parts[parts.size - 1]}"
        } else {
            fullName
        }
    }

    private fun readFiniteDouble(obj: JsonObject, memberName: String): Double? {
        val el = obj.get(memberName) ?: return null
        if (!el.isJsonPrimitive || !el.asJsonPrimitive.isNumber) {
            return null
        }
        val v = el.asDouble
        return if (v.isNaN() || v.isInfinite()) null else v
    }

    private fun formatNum(value: Double): String = String.format(Locale.ROOT, "%.3f", value)

    private fun formatSignedPct(value: Double): String {
        val normalized = if (abs(value) < 0.0005) 0.0 else value
        val sign = if (normalized >= 0.0) "+" else ""
        return String.format(Locale.ROOT, "%s%.2f%%", sign, normalized)
    }

    private fun formatSignedBytes(value: Double): String {
        val normalized = if (abs(value) < 0.0005) 0.0 else value
        val sign = if (normalized >= 0.0) "+" else ""
        return String.format(Locale.ROOT, "%s%.3f", sign, normalized)
    }
}
