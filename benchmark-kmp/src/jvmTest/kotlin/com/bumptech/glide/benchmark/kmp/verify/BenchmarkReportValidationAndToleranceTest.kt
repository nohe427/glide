package com.bumptech.glide.benchmark.kmp.verify

import com.google.common.truth.Truth.assertThat
import com.google.gson.JsonParser
import java.io.File
import java.nio.charset.StandardCharsets
import kotlin.math.abs
import org.junit.Assert.assertThrows
import org.junit.Test

private const val BENCHMARK_PKG = "com.bumptech.glide.benchmark.kmp."

class BenchmarkReportValidationAndToleranceTest {
    @Test
    fun evaluate_modelsBoundedBaselineCiVarianceWithoutMaskingRegressions() {
        val benchmark = "${BENCHMARK_PKG}GifDecoderBenchmark.parseHeader_multiFrame"
        val baseline20PctCi =
            singleBenchmarkReportJson(
                benchmark = benchmark,
                score = 1000.0,
                scoreError = 200.0,
                confidence = "[800.0, 1200.0]",
                percentiles = """{ "0.0": 850.0, "100.0": 1150.0 }""",
                rawData = "[[900.0, 1100.0], [850.0, 1150.0]]",
                allocScore = 1000.0,
            )

        // FULL base=25% + baseline CI=20% => +45% effective limit; +40% passes, +50% fails.
        assertThat(
                evaluateSingle(
                        baseline20PctCi,
                        benchmark,
                        1400.0,
                        1000.0,
                        BenchmarkProfileMode.FULL,
                    )
                    .passed
            )
            .isTrue()
        val ciFail =
            evaluateSingle(baseline20PctCi, benchmark, 1500.0, 1000.0, BenchmarkProfileMode.FULL)
        assertThat(ciFail.passed).isFalse()
        assertThat(ciFail.violations.single()).contains("parseHeader_multiFrame")
    }

    @Test
    fun evaluate_capsBaselineCiMarginAtMaxAllowedBound() {
        val benchmark = "${BENCHMARK_PKG}GifDecoderBenchmark.parseHeader_multiFrame"
        // Extreme baseline scoreError (80%) is capped at maxBaselineCiMarginPct (25% -> 50% total).
        val noisyBaseline =
            singleBenchmarkReportJson(
                benchmark = benchmark,
                score = 1000.0,
                scoreError = 800.0,
                confidence = "[200.0, 1800.0]",
                percentiles = """{ "0.0": 600.0, "100.0": 1400.0 }""",
                rawData = "[[600.0, 1400.0], [700.0, 1300.0]]",
                allocScore = 1000.0,
            )
        assertThat(
                evaluateSingle(noisyBaseline, benchmark, 1450.0, 1000.0, BenchmarkProfileMode.FULL)
                    .passed
            )
            .isTrue()
        val cappedFail =
            evaluateSingle(noisyBaseline, benchmark, 1550.0, 1000.0, BenchmarkProfileMode.FULL)
        assertThat(cappedFail.passed).isFalse()
        assertThat(cappedFail.violations.single()).contains("parseHeader_multiFrame")
    }

    @Test
    fun evaluate_modelsIoLatencyAndCatchesRegressions() {
        val benchmark = "${BENCHMARK_PKG}DiskLruCacheBenchmark.diskCacheGet_hit"
        val diskBaseline = singleBenchmarkReportJson(benchmark, score = 2000.0, allocScore = 240.0)

        // IO_THROUGHPUT latency: +60% passes in SMOKE (<= +65%) but fails in FULL (> +40%).
        assertThat(
                evaluateSingle(diskBaseline, benchmark, 3200.0, 240.0, BenchmarkProfileMode.SMOKE)
                    .passed
            )
            .isTrue()
        assertThat(
                evaluateSingle(diskBaseline, benchmark, 3200.0, 240.0, BenchmarkProfileMode.FULL)
                    .passed
            )
            .isFalse()

        // IO_THROUGHPUT latency: +75% fails in SMOKE (> +65%).
        val diskLatencyFail =
            evaluateSingle(diskBaseline, benchmark, 3500.0, 240.0, BenchmarkProfileMode.SMOKE)
        assertThat(diskLatencyFail.passed).isFalse()
        assertThat(diskLatencyFail.violations.single()).contains("diskCacheGet_hit")
    }

    @Test
    fun evaluate_modelsIoC2EaAllocSlackAndCatchesRegressions() {
        val benchmark = "${BENCHMARK_PKG}DiskLruCacheBenchmark.diskCacheGet_hit"
        val diskBaseline = singleBenchmarkReportJson(benchmark, score = 2000.0, allocScore = 240.0)

        // C2-EA alloc slack (< 40 B/op) passes, while >= 40 B/op & > +10% fails.
        assertThat(
                evaluateSingle(diskBaseline, benchmark, 2000.0, 272.0, BenchmarkProfileMode.SMOKE)
                    .passed
            )
            .isTrue()

        val diskAllocFail =
            evaluateSingle(diskBaseline, benchmark, 2000.0, 288.0, BenchmarkProfileMode.SMOKE)
        assertThat(diskAllocFail.passed).isFalse()
        assertThat(diskAllocFail.violations.single()).contains("I/O allocation regression")
    }

    @Test
    fun evaluate_filtersSubObjectGcNoiseOnZeroAllocThroughputWhileCatchingRealObjects() {
        val lzwBench = "${BENCHMARK_PKG}GifDecoderBenchmark.decodeFrames_lzwPipeline"
        val lzwBaseline = singleBenchmarkReportJson(lzwBench, score = 90000.0, allocScore = 0.60)
        assertThat(
                evaluateSingle(lzwBaseline, lzwBench, 90000.0, 6.50, BenchmarkProfileMode.SMOKE)
                    .passed
            )
            .isTrue()

        val lzwFail =
            evaluateSingle(lzwBaseline, lzwBench, 90000.0, 17.0, BenchmarkProfileMode.SMOKE)
        assertThat(lzwFail.passed).isFalse()
        assertThat(lzwFail.violations.single()).contains("decodeFrames_lzwPipeline")

        val shaBench = "${BENCHMARK_PKG}SafeKeyGeneratorBenchmark.getSafeKey_cacheMiss_sha256"
        val shaBaseline = singleBenchmarkReportJson(shaBench, score = 215.0, allocScore = 184.0)
        val shaFail =
            evaluateSingle(shaBaseline, shaBench, 215.0, 208.0, BenchmarkProfileMode.SMOKE)
        assertThat(shaFail.passed).isFalse()
        assertThat(shaFail.violations.single()).contains("getSafeKey_cacheMiss_sha256")
    }

    @Test
    fun parseJmhReport_rejectsScoreInflatedAboveRawDataMean() {
        // Reproduces #275: primaryMetric.score inflated (+84.2%) above rawData mean (53.99).
        val inflatedPrimaryScore =
            singleBenchmarkReportJson(
                benchmark = "${BENCHMARK_PKG}EngineMemoryHitBenchmark.activeResourceHit",
                score = 99.4639,
                scoreError = 2.793,
                confidence = "[51.198, 56.784]",
                percentiles = """{ "0.0": 51.0, "100.0": 58.089 }""",
                rawData = "[[53.0, 54.0, 55.0], [52.0, 54.0, 56.0]]",
                allocScore = 48.0,
                allocRawData = "[[48.0, 48.0, 48.0], [48.0, 48.0, 48.0]]",
            )
        val primaryError =
            assertThrows(IllegalArgumentException::class.java) {
                BenchmarkRegressionEvaluator.parseJmhReport(inflatedPrimaryScore)
            }
        assertThat(primaryError).hasMessageThat().contains("disagrees with rawData mean")

        val inflatedAllocScore =
            singleBenchmarkReportJson(
                benchmark = "${BENCHMARK_PKG}DiskLruCacheBenchmark.diskCacheGet_hit",
                score = 2000.0,
                rawData = "[[1900.0, 2100.0]]",
                allocScore = 258.0,
                allocRawData = "[[240.0, 240.0]]",
            )
        val allocError =
            assertThrows(IllegalArgumentException::class.java) {
                BenchmarkRegressionEvaluator.parseJmhReport(inflatedAllocScore)
            }
        assertThat(allocError).hasMessageThat().contains("gc.alloc.rate.norm.score")
    }

    @Test
    fun parseJmhReport_rejectsScoreOutsideConfidenceOrPercentileBounds() {
        val benchmark = "${BENCHMARK_PKG}EngineMemoryHitBenchmark.activeResourceHit"
        val outsideConfidence =
            singleBenchmarkReportJson(
                benchmark = benchmark,
                score = 99.0,
                confidence = "[50.0, 60.0]",
                allocScore = 48.0,
            )
        val confError =
            assertThrows(IllegalArgumentException::class.java) {
                BenchmarkRegressionEvaluator.parseJmhReport(outsideConfidence)
            }
        assertThat(confError).hasMessageThat().contains("scoreConfidence")

        val outsidePercentile =
            singleBenchmarkReportJson(
                benchmark = benchmark,
                score = 99.0,
                percentiles = """{ "0.0": 45.0, "100.0": 62.0 }""",
                allocScore = 48.0,
            )
        val pctError =
            assertThrows(IllegalArgumentException::class.java) {
                BenchmarkRegressionEvaluator.parseJmhReport(outsidePercentile)
            }
        assertThat(pctError).hasMessageThat().contains("percentile range")
    }

    @Test
    fun checkedInBaselineJson_hasZeroScoreVsRawDataDriftAndValidStats() {
        val baselineFile =
            listOf(File("baseline-jvm-linux.json"), File("benchmark-kmp/baseline-jvm-linux.json"))
                .firstOrNull { it.isFile }
        assertThat(baselineFile).isNotNull()

        val parsed = BenchmarkRegressionEvaluator.parseJmhReportFile(baselineFile!!)
        assertThat(parsed).hasSize(18)

        val arr = JsonParser().parse(baselineFile.readText(StandardCharsets.UTF_8)).asJsonArray
        assertThat(arr.size()).isEqualTo(18)
        for (el in arr) {
            val obj = el.asJsonObject
            val pm = obj.getAsJsonObject("primaryMetric")
            val rawValues =
                pm.getAsJsonArray("rawData").flatMap { fork ->
                    fork.asJsonArray.map { it.asDouble }
                }
            assertThat(rawValues.size).isAtLeast(20)
            val rawMean = rawValues.average()
            val score = pm.get("score").asDouble
            assertThat(abs(score - rawMean) / rawMean).isLessThan(1e-9)

            val ci = pm.getAsJsonArray("scoreConfidence")
            assertThat(score).isAtLeast(ci.get(0).asDouble)
            assertThat(score).isAtMost(ci.get(1).asDouble)

            val pct = pm.getAsJsonObject("scorePercentiles")
            assertThat(score).isAtLeast(pct.get("0.0").asDouble)
            assertThat(score).isAtMost(pct.get("100.0").asDouble)

            val secondary = obj.getAsJsonObject("secondaryMetrics")
            val allocKey =
                listOf("·gc.alloc.rate.norm", "gc.alloc.rate.norm").first { secondary.has(it) }
            val allocObj = secondary.getAsJsonObject(allocKey)
            val allocRaw =
                allocObj.getAsJsonArray("rawData").flatMap { fork ->
                    fork.asJsonArray.map { it.asDouble }
                }
            assertThat(allocRaw.size).isAtLeast(20)
            val allocRawMean = allocRaw.average()
            val allocScore = allocObj.get("score").asDouble
            val allocRelDiff =
                if (allocRawMean > 0.0) abs(allocScore - allocRawMean) / allocRawMean else 0.0
            assertThat(allocRelDiff).isLessThan(1e-9)
        }
    }

    private fun evaluateSingle(
        baselineJson: String,
        benchmark: String,
        candidateLatency: Double,
        candidateAlloc: Double,
        mode: BenchmarkProfileMode,
    ): BenchmarkEvaluationResult =
        BenchmarkRegressionEvaluator.evaluateJson(
            baselineJson = baselineJson,
            candidateJson = singleBenchmarkReportJson(benchmark, candidateLatency, candidateAlloc),
            profileMode = mode,
        )

    private fun singleBenchmarkReportJson(
        benchmark: String,
        score: Double,
        allocScore: Double,
        scoreError: Double? = null,
        confidence: String? = null,
        percentiles: String? = null,
        rawData: String? = null,
        allocRawData: String? = null,
    ): String {
        val primaryFields = buildList {
            add(""""score": $score""")
            if (scoreError != null) add(""""scoreError": $scoreError""")
            if (confidence != null) add(""""scoreConfidence": $confidence""")
            if (percentiles != null) add(""""scorePercentiles": $percentiles""")
            add(""""scoreUnit": "ns/op"""")
            if (rawData != null) add(""""rawData": $rawData""")
        }
        val allocFields = buildList {
            add(""""score": $allocScore""")
            add(""""scoreUnit": "B/op"""")
            if (allocRawData != null) add(""""rawData": $allocRawData""")
        }
        return """
        [
          {
            "benchmark": "$benchmark",
            "mode": "avgt",
            "primaryMetric": { ${primaryFields.joinToString(", ")} },
            "secondaryMetrics": { "·gc.alloc.rate.norm": { ${allocFields.joinToString(", ")} } }
          }
        ]
        """
            .trimIndent()
    }
}
