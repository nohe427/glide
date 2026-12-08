package com.bumptech.glide.benchmark.kmp.verify

import com.google.common.truth.Truth.assertThat
import com.google.gson.JsonParser
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import org.junit.Assert.assertThrows
import org.junit.Test

class BenchmarkRegressionEvaluatorTest {
    private val sampleBaselineJson =
        """
        [
          {
            "benchmark": "com.bumptech.glide.benchmark.kmp.EngineMemoryHitBenchmark.activeResourceHit",
            "mode": "avgt",
            "primaryMetric": { "score": 150.0, "scoreUnit": "ns/op" },
            "secondaryMetrics": { "·gc.alloc.rate.norm": { "score": 48.0, "scoreUnit": "B/op" } }
          },
          {
            "benchmark": "com.bumptech.glide.benchmark.kmp.EngineMemoryHitBenchmark.memoryCacheHit",
            "mode": "avgt",
            "primaryMetric": { "score": 440.0, "scoreUnit": "ns/op" },
            "secondaryMetrics": { "gc.alloc.rate.norm": { "score": 184.0, "scoreUnit": "B/op" } }
          },
          {
            "benchmark": "com.bumptech.glide.benchmark.kmp.LruCacheBenchmark.getHit_1000Entries",
            "mode": "avgt",
            "primaryMetric": { "score": 33.0, "scoreUnit": "ns/op" },
            "secondaryMetrics": { "gc.alloc.rate.norm": { "score": 0.0, "scoreUnit": "B/op" } }
          },
          {
            "benchmark": "com.bumptech.glide.benchmark.kmp.LruArrayPoolBenchmark.getAndPut_byteArray64KB_hit",
            "mode": "avgt",
            "primaryMetric": { "score": 200.0, "scoreUnit": "ns/op" },
            "secondaryMetrics": { "gc.alloc.rate.norm": { "score": 80.0, "scoreUnit": "B/op" } }
          },
          {
            "benchmark": "com.bumptech.glide.benchmark.kmp.SafeKeyGeneratorBenchmark.getSafeKey_cacheHit",
            "mode": "avgt",
            "primaryMetric": { "score": 145.0, "scoreUnit": "ns/op" },
            "secondaryMetrics": { "gc.alloc.rate.norm": { "score": 24.0, "scoreUnit": "B/op" } }
          },
          {
            "benchmark": "com.bumptech.glide.benchmark.kmp.DiskLruCacheBenchmark.diskCachePutAndCommit_64KB",
            "mode": "avgt",
            "primaryMetric": { "score": 165000.0, "scoreUnit": "ns/op" },
            "secondaryMetrics": { "gc.alloc.rate.norm": { "score": 1000.0, "scoreUnit": "B/op" } }
          },
          {
            "benchmark": "com.bumptech.glide.benchmark.kmp.GifDecoderBenchmark.parseHeader_multiFrame",
            "mode": "avgt",
            "primaryMetric": { "score": 22000.0, "scoreUnit": "ns/op" },
            "secondaryMetrics": { "gc.alloc.rate.norm": { "score": 2960.0, "scoreUnit": "B/op" } }
          },
          {
            "benchmark": "com.bumptech.glide.benchmark.kmp.GlideComposeMemoryHitBenchmark.inferredGlideSizeConstraintInference",
            "mode": "avgt",
            "primaryMetric": { "score": 10.0, "scoreUnit": "ns/op" },
            "secondaryMetrics": { "gc.alloc.rate.norm": { "score": 96.0, "scoreUnit": "B/op" } }
          },
          {
            "benchmark": "com.bumptech.glide.benchmark.kmp.GlideComposeMemoryHitBenchmark.inferredGlideSizeZeroConstraints",
            "mode": "avgt",
            "primaryMetric": { "score": 2.0, "scoreUnit": "ns/op" },
            "secondaryMetrics": { "gc.alloc.rate.norm": { "score": 0.0, "scoreUnit": "B/op" } }
          },
          {
            "benchmark": "com.bumptech.glide.benchmark.kmp.GlideComposeMemoryHitBenchmark.glidePainterMemoryCacheHit",
            "mode": "avgt",
            "primaryMetric": { "score": 540.0, "scoreUnit": "ns/op" },
            "secondaryMetrics": { "gc.alloc.rate.norm": { "score": 160.0, "scoreUnit": "B/op" } }
          },
          {
            "benchmark": "com.bumptech.glide.benchmark.kmp.PreloadWindowTrackerBenchmark.slidingWindowScrollStep1000Items",
            "mode": "avgt",
            "primaryMetric": { "score": 2000.0, "scoreUnit": "ns/op" },
            "secondaryMetrics": { "gc.alloc.rate.norm": { "score": 2617.0, "scoreUnit": "B/op" } }
          }
        ]
        """
            .trimIndent()

    @Test
    fun evaluate_passesOnMatchingBaselineInSmokeAndFullModes() {
        val smokeResult =
            BenchmarkRegressionEvaluator.evaluateJson(
                baselineJson = sampleBaselineJson,
                candidateJson = sampleBaselineJson,
                profileMode = BenchmarkProfileMode.SMOKE,
            )
        assertThat(smokeResult.passed).isTrue()
        assertThat(smokeResult.violations).isEmpty()
        assertThat(smokeResult.rows).hasSize(11)
        assertThat(smokeResult.markdownSummary).contains("PASSED")

        val fullResult =
            BenchmarkRegressionEvaluator.evaluateJson(
                baselineJson = sampleBaselineJson,
                candidateJson = sampleBaselineJson,
                profileMode = BenchmarkProfileMode.FULL,
            )
        assertThat(fullResult.passed).isTrue()
        assertThat(fullResult.violations).isEmpty()
    }

    @Test
    fun evaluate_failsOnSynthetic64BytesAllocInjectedIntoLruCacheGetHit() {
        val mutated =
            mutateMetric(
                sampleBaselineJson,
                benchmarkSuffix = "LruCacheBenchmark.getHit_1000Entries",
                newAlloc = 64.0,
            )

        val result = evaluateCandidate(mutated, BenchmarkProfileMode.SMOKE)
        assertThat(result.passed).isFalse()
        assertThat(result.violations).hasSize(1)
        assertThat(result.violations.single()).contains("LruCacheBenchmark.getHit_1000Entries")
        assertThat(result.violations.single()).contains("64.000")
    }

    @Test
    fun evaluate_failsWhenLatencyExceedsProfileThreshold() {
        // +30% latency should PASS in smoke (<= +35%) but FAIL in full (> +25%).
        val plus30PctLatency =
            mutateMetric(
                sampleBaselineJson,
                benchmarkSuffix = "EngineMemoryHitBenchmark.activeResourceHit",
                newLatency = 195.0,
            )
        assertThat(evaluateCandidate(plus30PctLatency, BenchmarkProfileMode.SMOKE).passed).isTrue()
        val fullFail = evaluateCandidate(plus30PctLatency, BenchmarkProfileMode.FULL)
        assertThat(fullFail.passed).isFalse()
        assertThat(fullFail.violations.single()).contains("latency regression")

        // +60% latency and +19.8 ns >= 15 ns floor should FAIL in smoke (> +35%).
        val plus60PctLatency =
            mutateMetric(
                sampleBaselineJson,
                benchmarkSuffix = "LruCacheBenchmark.getHit_1000Entries",
                newLatency = 52.8,
            )
        val smokeFail = evaluateCandidate(plus60PctLatency, BenchmarkProfileMode.SMOKE)
        assertThat(smokeFail.passed).isFalse()
        assertThat(smokeFail.violations.single()).contains("latency regression")
    }

    @Test
    fun evaluate_failsOnDiskIoAndThroughputAllocationRegressions() {
        val diskMutated =
            mutateMetric(
                sampleBaselineJson,
                benchmarkSuffix = "DiskLruCacheBenchmark.diskCachePutAndCommit_64KB",
                newAlloc = 1120.0, // +12.0% > +10.0% IO alloc limit and >= 40 B/op EA floor
            )
        val diskFail = evaluateCandidate(diskMutated, BenchmarkProfileMode.SMOKE)
        assertThat(diskFail.passed).isFalse()
        assertThat(diskFail.violations.single()).contains("diskCachePutAndCommit_64KB")

        val gifMutated =
            mutateMetric(
                sampleBaselineJson,
                benchmarkSuffix = "GifDecoderBenchmark.parseHeader_multiFrame",
                newAlloc = 3150.0, // +6.4% > +5.0%
            )
        val gifFail = evaluateCandidate(gifMutated, BenchmarkProfileMode.SMOKE)
        assertThat(gifFail.passed).isFalse()
        assertThat(gifFail.violations.single()).contains("parseHeader_multiFrame")
    }

    @Test
    fun evaluate_enforcesStrictComposeHitPathAllocationGates() {
        val sizeMutated =
            mutateMetric(
                sampleBaselineJson,
                benchmarkSuffix =
                    "GlideComposeMemoryHitBenchmark.inferredGlideSizeConstraintInference",
                newAlloc = 112.0, // +16 B/op >= +1 B/op hit gate
            )
        val sizeFail = evaluateCandidate(sizeMutated, BenchmarkProfileMode.SMOKE)
        assertThat(sizeFail.passed).isFalse()
        assertThat(sizeFail.violations.single()).contains("inferredGlideSizeConstraintInference")

        val painterNoiseOk =
            mutateMetric(
                sampleBaselineJson,
                benchmarkSuffix = "GlideComposeMemoryHitBenchmark.glidePainterMemoryCacheHit",
                newAlloc = 192.0, // +32 B/op < +64 B/op Compose hit EA bound
            )
        val painterNoiseResult = evaluateCandidate(painterNoiseOk, BenchmarkProfileMode.SMOKE)
        assertThat(painterNoiseResult.passed).isTrue()
        assertThat(painterNoiseResult.markdownSummary).contains("hit (<64 B/op)")

        val painterRegressed =
            mutateMetric(
                sampleBaselineJson,
                benchmarkSuffix = "GlideComposeMemoryHitBenchmark.glidePainterMemoryCacheHit",
                newAlloc = 224.0, // +64 B/op >= +64 B/op Compose hit gate
            )
        val painterFail = evaluateCandidate(painterRegressed, BenchmarkProfileMode.SMOKE)
        assertThat(painterFail.passed).isFalse()
        assertThat(painterFail.violations.single()).contains("glidePainterMemoryCacheHit")
    }

    @Test
    fun evaluate_appliesSub100NsAndStandardLatencyFloors() {
        val sub100NsJitterOk =
            mutateMetric(
                sampleBaselineJson,
                benchmarkSuffix = "GlideComposeMemoryHitBenchmark.inferredGlideSizeZeroConstraints",
                newLatency = 14.0, // +12.0 ns < 15.0 ns sub-100ns floor
            )
        assertThat(evaluateCandidate(sub100NsJitterOk, BenchmarkProfileMode.SMOKE).passed).isTrue()
        assertThat(evaluateCandidate(sub100NsJitterOk, BenchmarkProfileMode.FULL).passed).isTrue()

        val sub100NsRegressed =
            mutateMetric(
                sampleBaselineJson,
                benchmarkSuffix = "GlideComposeMemoryHitBenchmark.inferredGlideSizeZeroConstraints",
                newLatency = 18.0, // +16.0 ns >= 15.0 ns floor
            )
        val zeroLatencyFail = evaluateCandidate(sub100NsRegressed, BenchmarkProfileMode.SMOKE)
        assertThat(zeroLatencyFail.passed).isFalse()
        assertThat(zeroLatencyFail.violations.single()).contains("inferredGlideSizeZeroConstraints")
    }

    @Test
    fun evaluate_enforcesPreloadWindowAllocationGates() {
        val preloadNoiseOk =
            mutateMetric(
                sampleBaselineJson,
                benchmarkSuffix = "PreloadWindowTrackerBenchmark.slidingWindowScrollStep1000Items",
                newAlloc = 2980.0, // +13.9% <= +16.0% preload lookahead EA bound
            )
        assertThat(evaluateCandidate(preloadNoiseOk, BenchmarkProfileMode.SMOKE).passed).isTrue()

        val preloadRegressed =
            mutateMetric(
                sampleBaselineJson,
                benchmarkSuffix = "PreloadWindowTrackerBenchmark.slidingWindowScrollStep1000Items",
                newAlloc = 3090.0, // +18.1% > +16.0%
            )
        val preloadFail = evaluateCandidate(preloadRegressed, BenchmarkProfileMode.SMOKE)
        assertThat(preloadFail.passed).isFalse()
        assertThat(preloadFail.violations.single()).contains("slidingWindowScrollStep1000Items")
    }

    @Test
    fun evaluate_enforcesComposePreloadLatencyGatesAcrossSmokeAndFullModes() {
        val scrollSuffix = "PreloadWindowTrackerBenchmark.slidingWindowScrollStep1000Items"
        val bimodalOk = mutateMetric(sampleBaselineJson, scrollSuffix, newLatency = 2600.0)
        assertThat(evaluateCandidate(bimodalOk, BenchmarkProfileMode.SMOKE).passed).isTrue()
        assertThat(evaluateCandidate(bimodalOk, BenchmarkProfileMode.FULL).passed).isTrue()

        val fullFailCandidate = mutateMetric(sampleBaselineJson, scrollSuffix, newLatency = 2800.0)
        assertThat(evaluateCandidate(fullFailCandidate, BenchmarkProfileMode.SMOKE).passed).isTrue()
        val fullFail = evaluateCandidate(fullFailCandidate, BenchmarkProfileMode.FULL)
        assertThat(fullFail.passed).isFalse()
        assertThat(fullFail.violations.single()).contains("slidingWindowScrollStep1000Items")

        val smokeFailCandidate = mutateMetric(sampleBaselineJson, scrollSuffix, newLatency = 3000.0)
        val smokeFail = evaluateCandidate(smokeFailCandidate, BenchmarkProfileMode.SMOKE)
        assertThat(smokeFail.passed).isFalse()
        assertThat(smokeFail.violations.single()).contains("slidingWindowScrollStep1000Items")
    }

    @Test
    fun parseJmhReport_throwsIfGcAllocMetricMissing() {
        val missingSecondary =
            """
            [
              {
                "benchmark": "com.bumptech.glide.benchmark.kmp.LruCacheBenchmark.getHit_1000Entries",
                "mode": "avgt",
                "primaryMetric": { "score": 33.0, "scoreUnit": "ns/op" },
                "secondaryMetrics": {}
              }
            ]
            """
                .trimIndent()
        assertThrows(IllegalArgumentException::class.java) {
            BenchmarkRegressionEvaluator.parseJmhReport(missingSecondary)
        }
    }

    @Test
    fun cliResolveCandidateResultFile_resolvesRootRelativeAndTimestampFallback() {
        val tmpRoot = Files.createTempDirectory("glide-bench-cli-test-").toFile()
        try {
            val moduleDir = File(tmpRoot, "benchmark-kmp").apply { mkdirs() }
            val reportsDir = File(moduleDir, "build/reports/benchmarks")
            val stableFile =
                File(reportsDir, "smoke/jvm/jvm.json").apply {
                    parentFile.mkdirs()
                    writeText("[]", StandardCharsets.UTF_8)
                }

            val resolvedExplicit =
                BenchmarkRegressionCli.resolveCandidateResultFile(
                    explicitResult = "benchmark-kmp/build/reports/benchmarks/smoke/jvm/jvm.json",
                    mode = "smoke",
                    reportsDir = reportsDir,
                    rootDir = tmpRoot,
                    projectDir = moduleDir,
                )
            assertThat(resolvedExplicit.canonicalPath).isEqualTo(stableFile.canonicalPath)

            val resolvedDefault =
                BenchmarkRegressionCli.resolveCandidateResultFile(
                    explicitResult = null,
                    mode = "smoke",
                    reportsDir = reportsDir,
                    rootDir = tmpRoot,
                    projectDir = moduleDir,
                )
            assertThat(resolvedDefault.canonicalPath).isEqualTo(stableFile.canonicalPath)

            stableFile.delete()
            val older =
                File(reportsDir, "smoke/2026-01-01/jvm.json").apply {
                    parentFile.mkdirs()
                    writeText("[]", StandardCharsets.UTF_8)
                    setLastModified(1_000L)
                }
            val newer =
                File(reportsDir, "smoke/2026-01-02/jvm.json").apply {
                    parentFile.mkdirs()
                    writeText("[]", StandardCharsets.UTF_8)
                    setLastModified(2_000L)
                }
            val resolvedFallback =
                BenchmarkRegressionCli.resolveCandidateResultFile(
                    explicitResult = null,
                    mode = "smoke",
                    reportsDir = reportsDir,
                    rootDir = tmpRoot,
                    projectDir = moduleDir,
                )
            assertThat(resolvedFallback.canonicalPath).isEqualTo(newer.canonicalPath)
            assertThat(older.exists()).isTrue()
        } finally {
            tmpRoot.deleteRecursively()
        }
    }

    private fun evaluateCandidate(
        candidateJson: String,
        mode: BenchmarkProfileMode,
    ): BenchmarkEvaluationResult =
        BenchmarkRegressionEvaluator.evaluateJson(
            baselineJson = sampleBaselineJson,
            candidateJson = candidateJson,
            profileMode = mode,
        )

    private fun mutateMetric(
        json: String,
        benchmarkSuffix: String,
        newLatency: Double? = null,
        newAlloc: Double? = null,
    ): String {
        val arr = JsonParser().parse(json).asJsonArray
        for (el in arr) {
            val obj = el.asJsonObject
            if (obj.get("benchmark").asString.endsWith(benchmarkSuffix)) {
                if (newLatency != null) {
                    obj.getAsJsonObject("primaryMetric").addProperty("score", newLatency)
                }
                if (newAlloc != null) {
                    val secondary = obj.getAsJsonObject("secondaryMetrics")
                    val key =
                        listOf("·gc.alloc.rate.norm", "gc.alloc.rate.norm").first {
                            secondary.has(it)
                        }
                    secondary.getAsJsonObject(key).addProperty("score", newAlloc)
                }
            }
        }
        return arr.toString()
    }
}
