package com.bumptech.glide.benchmark.kmp.verify

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonSyntaxException
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlin.math.abs

private const val SMOKE_LATENCY_PCT: Double = 35.0
private const val SMOKE_COMPOSE_LATENCY_PCT: Double = 45.0
private const val SMOKE_IO_LATENCY_PCT: Double = 65.0

private const val FULL_LATENCY_PCT: Double = 25.0
private const val FULL_COMPOSE_LATENCY_PCT: Double = 35.0
private const val FULL_IO_LATENCY_PCT: Double = 40.0

private const val SUB_100NS_THRESHOLD_NS: Double = 100.0
private const val PERCENT_SCALE: Double = 100.0
private const val SCORE_CONSISTENCY_ABS_EPS: Double = 1e-6
private const val SCORE_CONSISTENCY_REL_TOL: Double = 1e-4

enum class BenchmarkProfileMode(
    val cliName: String,
    val maxLatencyRegressionPct: Double,
    val composePreloadMaxLatencyRegressionPct: Double,
    val ioMaxLatencyRegressionPct: Double,
) {
    SMOKE(
        cliName = "smoke",
        maxLatencyRegressionPct = SMOKE_LATENCY_PCT,
        composePreloadMaxLatencyRegressionPct = SMOKE_COMPOSE_LATENCY_PCT,
        ioMaxLatencyRegressionPct = SMOKE_IO_LATENCY_PCT,
    ),
    FULL(
        cliName = "full",
        maxLatencyRegressionPct = FULL_LATENCY_PCT,
        composePreloadMaxLatencyRegressionPct = FULL_COMPOSE_LATENCY_PCT,
        ioMaxLatencyRegressionPct = FULL_IO_LATENCY_PCT,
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

/**
 * Explicit regression and noise/variance tolerances applied by [BenchmarkRegressionEvaluator]
 * instead of inflating baseline scores inside JSON reports.
 */
data class BenchmarkThresholds(
    val hitAllocDeltaMaxBytes: Double = 1.0,
    val composeHitAllocDeltaMaxBytes: Double = DEFAULT_COMPOSE_HIT_ALLOC_MAX_BYTES,
    val throughputAllocRegressionMaxPct: Double = DEFAULT_THROUGHPUT_ALLOC_MAX_PCT,
    val throughputMinAllocDeltaBytes: Double = DEFAULT_THROUGHPUT_MIN_ALLOC_DELTA_BYTES,
    val ioAllocRegressionMaxPct: Double = DEFAULT_IO_ALLOC_MAX_PCT,
    val ioAllocEaSlackBytes: Double = DEFAULT_IO_ALLOC_EA_SLACK_BYTES,
    val preloadAllocRegressionMaxPct: Double = DEFAULT_PRELOAD_ALLOC_MAX_PCT,
    val minLatencyRegressionDeltaNs: Double = DEFAULT_MIN_LATENCY_DELTA_NS,
    val sub100NsLatencyFloorNs: Double = DEFAULT_SUB_100NS_LATENCY_FLOOR_NS,
    val maxBaselineCiMarginPct: Double = DEFAULT_MAX_BASELINE_CI_MARGIN_PCT,
) {
    init {
        require(hitAllocDeltaMaxBytes > 0.0 && hitAllocDeltaMaxBytes < HIT_ALLOC_UPPER_BOUND) {
            "hitAllocDeltaMaxBytes must be in (0.0, 16.0), got $hitAllocDeltaMaxBytes"
        }
        require(composeHitAllocDeltaMaxBytes >= hitAllocDeltaMaxBytes) {
            "composeHitAllocDeltaMaxBytes must be >= hitAllocDeltaMaxBytes"
        }
        require(throughputAllocRegressionMaxPct >= 0.0) {
            "throughputAllocRegressionMaxPct must be >= 0.0, got $throughputAllocRegressionMaxPct"
        }
        require(throughputMinAllocDeltaBytes >= hitAllocDeltaMaxBytes) {
            "throughputMinAllocDeltaBytes must be >= hitAllocDeltaMaxBytes"
        }
        require(ioAllocRegressionMaxPct >= throughputAllocRegressionMaxPct) {
            "ioAllocRegressionMaxPct must be >= throughputAllocRegressionMaxPct"
        }
        require(ioAllocEaSlackBytes >= throughputMinAllocDeltaBytes) {
            "ioAllocEaSlackBytes must be >= throughputMinAllocDeltaBytes"
        }
        require(preloadAllocRegressionMaxPct >= throughputAllocRegressionMaxPct) {
            "preloadAllocRegressionMaxPct must be >= throughputAllocRegressionMaxPct"
        }
        require(minLatencyRegressionDeltaNs >= 0.0) {
            "minLatencyRegressionDeltaNs must be >= 0.0, got $minLatencyRegressionDeltaNs"
        }
        require(sub100NsLatencyFloorNs >= minLatencyRegressionDeltaNs) {
            "sub100NsLatencyFloorNs must be >= minLatencyRegressionDeltaNs"
        }
        require(maxBaselineCiMarginPct >= 0.0) {
            "maxBaselineCiMarginPct must be >= 0.0, got $maxBaselineCiMarginPct"
        }
    }

    companion object {
        private const val HIT_ALLOC_UPPER_BOUND: Double = 16.0
        const val DEFAULT_COMPOSE_HIT_ALLOC_MAX_BYTES: Double = 64.0
        const val DEFAULT_THROUGHPUT_ALLOC_MAX_PCT: Double = 5.0
        const val DEFAULT_THROUGHPUT_MIN_ALLOC_DELTA_BYTES: Double = 16.0
        const val DEFAULT_IO_ALLOC_MAX_PCT: Double = 10.0
        const val DEFAULT_IO_ALLOC_EA_SLACK_BYTES: Double = 40.0
        const val DEFAULT_PRELOAD_ALLOC_MAX_PCT: Double = 16.0
        const val DEFAULT_MIN_LATENCY_DELTA_NS: Double = 1.0
        const val DEFAULT_SUB_100NS_LATENCY_FLOOR_NS: Double = 15.0
        const val DEFAULT_MAX_BASELINE_CI_MARGIN_PCT: Double = 25.0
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
    val latencyErrorNs: Double = 0.0,
    val allocErrorBytes: Double = 0.0,
)

enum class GateKind(val label: String) {
    HIT_ZERO_ALLOC("hit (0 B/op)"),
    HIT_COMPOSE_BOUNDED("hit (<64 B/op)"),
    PRELOAD_LOOKAHEAD("preload (<=+16%)"),
    IO_THROUGHPUT("io throughput"),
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

private data class ParsedMetric(val score: Double, val unit: String, val error: Double)

private object JmhMetricValidator {
    fun validate(
        metricObj: JsonObject,
        score: Double,
        metricLabel: String,
        fullName: String,
        sourceName: String,
    ) {
        val rawDataEl = metricObj.get("rawData")
        if (rawDataEl != null && !rawDataEl.isJsonNull) {
            require(rawDataEl.isJsonArray) {
                "Benchmark '$fullName' $metricLabel.rawData must be a 2D array in $sourceName"
            }
            val rawValues = flattenRawData(rawDataEl.asJsonArray, metricLabel, fullName, sourceName)
            val rawMean = rawValues.average()
            require(abs(score - rawMean) <= consistencyTolerance(rawMean)) {
                "Benchmark '$fullName' $metricLabel.score ($score) disagrees " +
                    "with rawData mean ($rawMean) in $sourceName"
            }
        }
        val confidenceEl = metricObj.get("scoreConfidence")
        if (confidenceEl != null && !confidenceEl.isJsonNull) {
            validateScoreConfidence(confidenceEl, score, metricLabel, fullName, sourceName)
        }
        val percentilesEl = metricObj.get("scorePercentiles")
        if (percentilesEl != null && !percentilesEl.isJsonNull) {
            validateScorePercentiles(percentilesEl, score, metricLabel, fullName, sourceName)
        }
    }

    private fun flattenRawData(
        outer: JsonArray,
        metricLabel: String,
        fullName: String,
        sourceName: String,
    ): List<Double> {
        val values = mutableListOf<Double>()
        for (forkIdx in 0 until outer.size()) {
            val forkEl = outer.get(forkIdx)
            require(forkEl.isJsonArray) {
                "Benchmark '$fullName' $metricLabel.rawData[$forkIdx] " +
                    "is not an array in $sourceName"
            }
            val forkArr = forkEl.asJsonArray
            for (iterIdx in 0 until forkArr.size()) {
                val v =
                    asFiniteDouble(forkArr.get(iterIdx))
                        ?: throw IllegalArgumentException(
                            "Benchmark '$fullName' $metricLabel.rawData[$forkIdx][$iterIdx] " +
                                "is not finite in $sourceName"
                        )
                values.add(v)
            }
        }
        require(values.isNotEmpty()) {
            "Benchmark '$fullName' $metricLabel.rawData is empty in $sourceName"
        }
        return values
    }

    private fun validateScoreConfidence(
        confidenceEl: JsonElement,
        score: Double,
        metricLabel: String,
        fullName: String,
        sourceName: String,
    ) {
        require(confidenceEl.isJsonArray && confidenceEl.asJsonArray.size() == 2) {
            "Benchmark '$fullName' $metricLabel.scoreConfidence " +
                "must be a 2-element array in $sourceName"
        }
        val arr = confidenceEl.asJsonArray
        val lo = asFiniteDouble(arr.get(0))
        val hi = asFiniteDouble(arr.get(1))
        if (lo != null && hi != null) {
            val tol = maxOf(consistencyTolerance(lo), consistencyTolerance(hi))
            require(score >= lo - tol && score <= hi + tol) {
                "Benchmark '$fullName' $metricLabel.score ($score) lies outside " +
                    "scoreConfidence [$lo, $hi] in $sourceName"
            }
        }
    }

    private fun validateScorePercentiles(
        percentilesEl: JsonElement,
        score: Double,
        metricLabel: String,
        fullName: String,
        sourceName: String,
    ) {
        require(percentilesEl.isJsonObject) {
            "Benchmark '$fullName' $metricLabel.scorePercentiles " +
                "must be a JSON object in $sourceName"
        }
        val pctObj = percentilesEl.asJsonObject
        val p0 = readFiniteDouble(pctObj, "0.0")
        val p100 = readFiniteDouble(pctObj, "100.0")
        if (p0 != null && p100 != null) {
            val tol = maxOf(consistencyTolerance(p0), consistencyTolerance(p100))
            require(score >= p0 - tol && score <= p100 + tol) {
                "Benchmark '$fullName' $metricLabel.score ($score) lies outside " +
                    "percentile range [$p0, $p100] in $sourceName"
            }
        }
    }

    private fun consistencyTolerance(reference: Double): Double =
        maxOf(SCORE_CONSISTENCY_ABS_EPS, abs(reference) * SCORE_CONSISTENCY_REL_TOL)

    fun readFiniteDouble(obj: JsonObject, memberName: String): Double? =
        obj.get(memberName)?.let(::asFiniteDouble)

    private fun asFiniteDouble(el: JsonElement): Double? {
        if (!el.isJsonPrimitive || !el.asJsonPrimitive.isNumber) {
            return null
        }
        val v = el.asDouble
        return if (v.isNaN() || v.isInfinite()) null else v
    }
}

private object JmhReportParser {
    private val ALLOC_METRIC_KEYS = listOf("·gc.alloc.rate.norm", "gc.alloc.rate.norm")

    fun parse(jsonText: String, sourceName: String): Map<String, BenchmarkMetricRecord> {
        require(jsonText.isNotBlank()) { "Empty JMH benchmark report in $sourceName" }
        val root: JsonElement =
            try {
                JsonParser().parse(jsonText)
            } catch (e: JsonSyntaxException) {
                throw IllegalArgumentException(
                    "Invalid JSON in JMH benchmark report $sourceName: ${e.message}",
                    e,
                )
            }
        require(root.isJsonArray) { "JMH report root must be a JSON array in $sourceName" }
        val array = root.asJsonArray
        require(array.size() > 0) { "JMH report contains 0 benchmark entries in $sourceName" }

        val records = linkedMapOf<String, BenchmarkMetricRecord>()
        for (idx in 0 until array.size()) {
            val record = parseEntry(array.get(idx), idx, sourceName)
            records[record.fullName] = record
        }
        return records
    }

    private fun parseEntry(
        itemEl: JsonElement,
        idx: Int,
        sourceName: String,
    ): BenchmarkMetricRecord {
        require(itemEl.isJsonObject) {
            "JMH report entry #$idx is not a JSON object in $sourceName"
        }
        val obj = itemEl.asJsonObject
        val fullName = readStringOrEmpty(obj, "benchmark")
        require(fullName.isNotEmpty()) {
            "JMH report entry #$idx is missing 'benchmark' name in $sourceName"
        }
        val mode = readStringOrEmpty(obj, "mode")
        val primaryMetric =
            requireNotNull(obj.get("primaryMetric")?.takeIf { it.isJsonObject }?.asJsonObject) {
                "Benchmark '$fullName' missing 'primaryMetric' in $sourceName"
            }
        val latency = parseValidatedMetric(primaryMetric, "primaryMetric", fullName, sourceName)

        val secondaryMetrics =
            requireNotNull(obj.get("secondaryMetrics")?.takeIf { it.isJsonObject }?.asJsonObject) {
                "Benchmark '$fullName' missing 'secondaryMetrics' " +
                    "(is -prof gc enabled?) in $sourceName"
            }
        val allocMetricObj =
            requireNotNull(
                ALLOC_METRIC_KEYS.firstNotNullOfOrNull { key ->
                    secondaryMetrics.get(key)?.takeIf { it.isJsonObject }?.asJsonObject
                }
            ) {
                "Benchmark '$fullName' missing gc.alloc.rate.norm " +
                    "in secondaryMetrics in $sourceName"
            }
        val alloc = parseValidatedMetric(allocMetricObj, "gc.alloc.rate.norm", fullName, sourceName)

        return BenchmarkMetricRecord(
            fullName = fullName,
            shortName = toShortName(fullName),
            mode = mode,
            latencyNsPerOp = latency.score,
            latencyUnit = latency.unit,
            allocBytesPerOp = alloc.score,
            allocUnit = alloc.unit,
            latencyErrorNs = latency.error,
            allocErrorBytes = alloc.error,
        )
    }

    private fun parseValidatedMetric(
        metricObj: JsonObject,
        metricLabel: String,
        fullName: String,
        sourceName: String,
    ): ParsedMetric {
        val score =
            requireNotNull(JmhMetricValidator.readFiniteDouble(metricObj, "score")) {
                "Benchmark '$fullName' missing finite $metricLabel score in $sourceName"
            }
        JmhMetricValidator.validate(metricObj, score, metricLabel, fullName, sourceName)
        return ParsedMetric(
            score = score,
            unit = readStringOrEmpty(metricObj, "scoreUnit"),
            error =
                JmhMetricValidator.readFiniteDouble(metricObj, "scoreError")?.takeIf { it >= 0.0 }
                    ?: 0.0,
        )
    }

    private fun readStringOrEmpty(obj: JsonObject, memberName: String): String =
        obj.get(memberName)?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()

    fun toShortName(fullName: String): String {
        val parts = fullName.split('.')
        return if (parts.size >= 2) {
            "${parts[parts.size - 2]}.${parts[parts.size - 1]}"
        } else {
            fullName
        }
    }
}

object BenchmarkRegressionEvaluator {
    fun parseJmhReportFile(file: File): Map<String, BenchmarkMetricRecord> {
        require(file.isFile) { "Missing JMH benchmark report JSON: ${file.absolutePath}" }
        return parseJmhReport(file.readText(StandardCharsets.UTF_8), sourceName = file.path)
    }

    fun parseJmhReport(
        jsonText: String,
        sourceName: String = "<json>",
    ): Map<String, BenchmarkMetricRecord> = JmhReportParser.parse(jsonText, sourceName)

    fun isZeroAllocHitPath(benchmarkName: String): Boolean {
        val shortName = JmhReportParser.toShortName(benchmarkName)
        return shortName.startsWith("EngineMemoryHitBenchmark.") ||
            shortName.startsWith("GlideComposeMemoryHitBenchmark.inferredGlideSize") ||
            shortName.startsWith("LruCacheBenchmark.getHit_") ||
            (shortName.startsWith("LruArrayPoolBenchmark.getAndPut_") &&
                shortName.endsWith("_hit")) ||
            shortName == "SafeKeyGeneratorBenchmark.getSafeKey_cacheHit"
    }

    fun isBoundedComposeHitPath(benchmarkName: String): Boolean =
        JmhReportParser.toShortName(benchmarkName) ==
            "GlideComposeMemoryHitBenchmark.glidePainterMemoryCacheHit"

    fun isPreloadLookaheadPath(benchmarkName: String): Boolean =
        JmhReportParser.toShortName(benchmarkName).startsWith("PreloadWindowTrackerBenchmark.")

    fun isIoThroughputPath(benchmarkName: String): Boolean =
        JmhReportParser.toShortName(benchmarkName).startsWith("DiskLruCacheBenchmark.")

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
            val row = evaluateRow(fullName, base, cur, profileMode, thresholds)
            rows.add(row)
            violations.addAll(row.failureReasons)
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

    private fun evaluateRow(
        fullName: String,
        base: BenchmarkMetricRecord,
        cur: BenchmarkMetricRecord,
        profileMode: BenchmarkProfileMode,
        thresholds: BenchmarkThresholds,
    ): BenchmarkComparisonRow {
        val gateKind = classifyGateKind(fullName)
        val latencyDeltaPct =
            if (base.latencyNsPerOp > 0.0) {
                ((cur.latencyNsPerOp - base.latencyNsPerOp) / base.latencyNsPerOp) * PERCENT_SCALE
            } else {
                0.0
            }
        val allocDeltaBytes = cur.allocBytesPerOp - base.allocBytesPerOp
        val allocDeltaPct =
            if (base.allocBytesPerOp > 0.0) {
                (allocDeltaBytes / base.allocBytesPerOp) * PERCENT_SCALE
            } else {
                null
            }

        val rowFailures = mutableListOf<String>()
        checkAllocationGate(
            gateKind = gateKind,
            base = base,
            cur = cur,
            allocDeltaBytes = allocDeltaBytes,
            allocDeltaPct = allocDeltaPct,
            thresholds = thresholds,
            rowFailures = rowFailures,
        )
        checkLatencyGate(
            gateKind = gateKind,
            base = base,
            cur = cur,
            latencyDeltaPct = latencyDeltaPct,
            profileMode = profileMode,
            thresholds = thresholds,
            rowFailures = rowFailures,
        )

        return BenchmarkComparisonRow(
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
    }

    private fun classifyGateKind(fullName: String): GateKind =
        when {
            isZeroAllocHitPath(fullName) -> GateKind.HIT_ZERO_ALLOC
            isBoundedComposeHitPath(fullName) -> GateKind.HIT_COMPOSE_BOUNDED
            isPreloadLookaheadPath(fullName) -> GateKind.PRELOAD_LOOKAHEAD
            isIoThroughputPath(fullName) -> GateKind.IO_THROUGHPUT
            else -> GateKind.THROUGHPUT
        }

    private fun checkAllocationGate(
        gateKind: GateKind,
        base: BenchmarkMetricRecord,
        cur: BenchmarkMetricRecord,
        allocDeltaBytes: Double,
        allocDeltaPct: Double?,
        thresholds: BenchmarkThresholds,
        rowFailures: MutableList<String>,
    ) {
        when (gateKind) {
            GateKind.HIT_ZERO_ALLOC -> {
                if (allocDeltaBytes >= thresholds.hitAllocDeltaMaxBytes) {
                    rowFailures.add(
                        "${base.shortName}: hit-path allocation regression " +
                            "${formatNum(base.allocBytesPerOp)} -> " +
                            "${formatNum(cur.allocBytesPerOp)} B/op " +
                            "(+${formatNum(allocDeltaBytes)} B/op >= " +
                            "${formatNum(thresholds.hitAllocDeltaMaxBytes)} B/op limit)"
                    )
                }
            }
            GateKind.HIT_COMPOSE_BOUNDED -> {
                if (allocDeltaBytes >= thresholds.composeHitAllocDeltaMaxBytes) {
                    rowFailures.add(
                        "${base.shortName}: Compose hit-path allocation regression " +
                            "${formatNum(base.allocBytesPerOp)} -> " +
                            "${formatNum(cur.allocBytesPerOp)} B/op " +
                            "(+${formatNum(allocDeltaBytes)} B/op >= " +
                            "${formatNum(thresholds.composeHitAllocDeltaMaxBytes)} B/op limit)"
                    )
                }
            }
            GateKind.PRELOAD_LOOKAHEAD,
            GateKind.IO_THROUGHPUT,
            GateKind.THROUGHPUT ->
                checkPctAllocationGate(
                    gateKind,
                    base,
                    cur,
                    allocDeltaBytes,
                    allocDeltaPct,
                    thresholds,
                    rowFailures,
                )
        }
    }

    private fun checkPctAllocationGate(
        gateKind: GateKind,
        base: BenchmarkMetricRecord,
        cur: BenchmarkMetricRecord,
        allocDeltaBytes: Double,
        allocDeltaPct: Double?,
        thresholds: BenchmarkThresholds,
        rowFailures: MutableList<String>,
    ) {
        val label: String
        val maxAllocPct: Double
        val zeroMinDeltaBytes: Double
        val nonzeroMinDeltaBytes: Double
        when (gateKind) {
            GateKind.PRELOAD_LOOKAHEAD -> {
                label = "preload allocation regression"
                maxAllocPct = thresholds.preloadAllocRegressionMaxPct
                zeroMinDeltaBytes = thresholds.hitAllocDeltaMaxBytes
                nonzeroMinDeltaBytes = thresholds.hitAllocDeltaMaxBytes
            }
            GateKind.IO_THROUGHPUT -> {
                label = "I/O allocation regression"
                maxAllocPct = thresholds.ioAllocRegressionMaxPct
                zeroMinDeltaBytes = thresholds.throughputMinAllocDeltaBytes
                nonzeroMinDeltaBytes = thresholds.ioAllocEaSlackBytes
            }
            else -> {
                label = "allocation regression"
                maxAllocPct = thresholds.throughputAllocRegressionMaxPct
                zeroMinDeltaBytes = thresholds.throughputMinAllocDeltaBytes
                nonzeroMinDeltaBytes = thresholds.throughputMinAllocDeltaBytes
            }
        }
        if (
            isPctAllocRegressed(
                baselineAllocBytes = base.allocBytesPerOp,
                allocDeltaBytes = allocDeltaBytes,
                allocDeltaPct = allocDeltaPct,
                maxAllocPct = maxAllocPct,
                zeroAllocMinDeltaBytes = zeroMinDeltaBytes,
                nonzeroAllocMinDeltaBytes = nonzeroMinDeltaBytes,
            )
        ) {
            val pctText = allocDeltaPct?.let(::formatSignedPct) ?: "N/A"
            rowFailures.add(
                "${base.shortName}: $label " +
                    "${formatNum(base.allocBytesPerOp)} -> " +
                    "${formatNum(cur.allocBytesPerOp)} B/op " +
                    "($pctText > +${formatNum(maxAllocPct)}%)"
            )
        }
    }

    private fun checkLatencyGate(
        gateKind: GateKind,
        base: BenchmarkMetricRecord,
        cur: BenchmarkMetricRecord,
        latencyDeltaPct: Double,
        profileMode: BenchmarkProfileMode,
        thresholds: BenchmarkThresholds,
        rowFailures: MutableList<String>,
    ) {
        val baseMaxLatencyPct =
            when (gateKind) {
                GateKind.HIT_COMPOSE_BOUNDED,
                GateKind.PRELOAD_LOOKAHEAD -> profileMode.composePreloadMaxLatencyRegressionPct
                GateKind.IO_THROUGHPUT -> profileMode.ioMaxLatencyRegressionPct
                GateKind.HIT_ZERO_ALLOC,
                GateKind.THROUGHPUT -> profileMode.maxLatencyRegressionPct
            }
        val baselineCiMarginPct =
            if (base.latencyNsPerOp > 0.0 && base.latencyErrorNs > 0.0) {
                minOf(
                    thresholds.maxBaselineCiMarginPct,
                    (base.latencyErrorNs / base.latencyNsPerOp) * PERCENT_SCALE,
                )
            } else {
                0.0
            }
        val effectiveMaxLatencyPct = baseMaxLatencyPct + baselineCiMarginPct
        val latencyFloorNs =
            if (base.latencyNsPerOp < SUB_100NS_THRESHOLD_NS) {
                maxOf(thresholds.minLatencyRegressionDeltaNs, thresholds.sub100NsLatencyFloorNs)
            } else {
                thresholds.minLatencyRegressionDeltaNs
            }
        val latencyDeltaNs = cur.latencyNsPerOp - base.latencyNsPerOp
        if (latencyDeltaPct > effectiveMaxLatencyPct && latencyDeltaNs >= latencyFloorNs) {
            rowFailures.add(
                "${base.shortName}: latency regression " +
                    "${formatNum(base.latencyNsPerOp)} -> " +
                    "${formatNum(cur.latencyNsPerOp)} ns/op " +
                    "(${formatSignedPct(latencyDeltaPct)} > " +
                    "+${formatNum(effectiveMaxLatencyPct)}% for ${profileMode.cliName}, " +
                    "base=+${formatNum(baseMaxLatencyPct)}% + " +
                    "ci=+${formatNum(baselineCiMarginPct)}%, " +
                    "floor=${formatNum(latencyFloorNs)} ns/op)"
            )
        }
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
                "`<= +${formatNum(profileMode.composePreloadMaxLatencyRegressionPct)}%`, " +
                "I/O latency limit `<= +${formatNum(profileMode.ioMaxLatencyRegressionPct)}%`, " +
                "bounded baseline CI margin " +
                "`<= +${formatNum(thresholds.maxBaselineCiMarginPct)}%`, " +
                "floors `>= +${formatNum(thresholds.minLatencyRegressionDeltaNs)} ns/op` " +
                "and `>= +${formatNum(thresholds.sub100NsLatencyFloorNs)} ns/op` " +
                "for `<100 ns/op`, " +
                "hit-path alloc delta `< +${formatNum(thresholds.hitAllocDeltaMaxBytes)} B/op`, " +
                "compose hit-path alloc delta " +
                "`< +${formatNum(thresholds.composeHitAllocDeltaMaxBytes)} B/op`, " +
                "preload alloc limit " +
                "`<= +${formatNum(thresholds.preloadAllocRegressionMaxPct)}%`, " +
                "throughput alloc limit " +
                "`<= +${formatNum(thresholds.throughputAllocRegressionMaxPct)}%` " +
                "with `${formatNum(thresholds.throughputMinAllocDeltaBytes)} B/op` " +
                "min-object floor, " +
                "I/O alloc limit `<= +${formatNum(thresholds.ioAllocRegressionMaxPct)}%` " +
                "with `${formatNum(thresholds.ioAllocEaSlackBytes)} B/op` C2-EA floor)"
        )
        appendLine()
        appendLine(
            "| Benchmark | Gate | Baseline ns/op | Current ns/op | Latency Δ | " +
                "Baseline B/op | Current B/op | Alloc Δ | Status |"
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
        zeroAllocMinDeltaBytes: Double,
        nonzeroAllocMinDeltaBytes: Double = zeroAllocMinDeltaBytes,
    ): Boolean =
        if (baselineAllocBytes >= zeroAllocMinDeltaBytes) {
            val pct = allocDeltaPct ?: 0.0
            pct > maxAllocPct && allocDeltaBytes >= nonzeroAllocMinDeltaBytes
        } else {
            allocDeltaBytes >= zeroAllocMinDeltaBytes
        }

    private fun formatNum(value: Double): String = String.format(Locale.ROOT, "%.3f", value)

    private fun formatSignedPct(value: Double): String {
        val normalized = if (abs(value) < HALF_THOUSANDTH) 0.0 else value
        val sign = if (normalized >= 0.0) "+" else ""
        return String.format(Locale.ROOT, "%s%.2f%%", sign, normalized)
    }

    private fun formatSignedBytes(value: Double): String {
        val normalized = if (abs(value) < HALF_THOUSANDTH) 0.0 else value
        val sign = if (normalized >= 0.0) "+" else ""
        return String.format(Locale.ROOT, "%s%.3f", sign, normalized)
    }

    private const val HALF_THOUSANDTH: Double = 0.0005
}
