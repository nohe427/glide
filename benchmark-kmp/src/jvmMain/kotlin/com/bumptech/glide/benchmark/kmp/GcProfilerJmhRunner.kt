@file:OptIn(kotlinx.benchmark.internal.KotlinxBenchmarkRuntimeInternalApi::class)

package com.bumptech.glide.benchmark.kmp

import java.io.File
import java.io.PrintStream
import java.lang.management.ManagementFactory
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.benchmark.BenchmarkProgress
import kotlinx.benchmark.RunnerConfiguration
import kotlinx.benchmark.jvm.JmhOutputFormat
import org.openjdk.jmh.profile.GCProfiler
import org.openjdk.jmh.results.format.ResultFormatFactory
import org.openjdk.jmh.results.format.ResultFormatType
import org.openjdk.jmh.runner.Runner
import org.openjdk.jmh.runner.options.OptionsBuilder
import org.openjdk.jmh.runner.options.TimeValue

/**
 * Custom JMH entry point for `:benchmark-kmp` that mirrors `kotlinx-benchmark`'s
 * `JvmBenchmarkRunnerKt` while enabling JMH's `-prof gc` (`GCProfiler`) so `gc.alloc.rate.norm`
 * metrics are captured in JSON output.
 */
fun main(args: Array<String>) {
    require(args.isNotEmpty()) { "Expected path to kotlinx-benchmark runner configuration file." }
    val config = RunnerConfiguration(File(args[0]).readText())
    val options = OptionsBuilder()
    config.iterations?.let { options.measurementIterations(it) }
    config.warmups?.let { options.warmupIterations(it) }
    config.iterationTime?.let { duration ->
        val unit = config.iterationTimeUnit ?: TimeUnit.SECONDS
        val tv = TimeValue(duration, unit)
        options.warmupTime(tv)
        options.measurementTime(tv)
    }
    config.outputTimeUnit?.let { options.timeUnit(it) }
    config.mode?.let { options.mode(it) }
    config.include.forEach { options.include(it) }
    config.exclude.forEach { options.exclude(it) }
    config.params.forEach { (name, values) -> options.param(name, *values.toTypedArray()) }

    val inputArgs = ManagementFactory.getRuntimeMXBean().inputArguments
    if (inputArgs.any { it.contains("libasyncProfiler") }) {
        options.forks(0)
    } else {
        when (val forksSpec = config.advanced["jvmForks"]) {
            null -> options.forks(1)
            "definedByJmh" -> Unit
            else -> {
                val forks =
                    forksSpec.toIntOrNull()?.takeIf { it >= 0 }
                        ?: throw IllegalArgumentException(
                            "jvmForks: expected a non-negative integer or \"definedByJmh\" string literal"
                        )
                options.forks(forks)
            }
        }
    }

    options.addProfiler(GCProfiler::class.java)
    options.jvmArgsAppend("-Xms512m", "-Xmx1024m", "-XX:+AlwaysPreTouch")

    val formatType = ResultFormatType.valueOf(config.reportFormat.uppercase(Locale.ROOT))
    val progress = BenchmarkProgress.create(config.traceFormat)
    val output = JmhOutputFormat(progress, config.name)
    try {
        val runner = Runner(options.build(), output)
        val results = runner.run()
        val reportFile = File(config.reportFile)
        reportFile.parentFile?.mkdirs()
        PrintStream(reportFile, Charsets.UTF_8.name()).use { stream ->
            ResultFormatFactory.getInstance(formatType, stream).writeOut(results)
        }
        System.getProperty("glide.benchmark.stableReport")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { stablePath ->
                val stableFile = File(stablePath)
                stableFile.parentFile?.mkdirs()
                reportFile.copyTo(stableFile, overwrite = true)
            }
    } catch (e: Exception) {
        e.printStackTrace()
        progress.endBenchmark(
            config.name,
            "",
            BenchmarkProgress.FinishStatus.Failure,
            e.message ?: "<unknown error>",
        )
        throw e
    }
}
