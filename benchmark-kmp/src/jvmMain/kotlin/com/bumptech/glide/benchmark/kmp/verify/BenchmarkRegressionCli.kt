package com.bumptech.glide.benchmark.kmp.verify

import java.io.File
import java.nio.charset.StandardCharsets
import kotlin.system.exitProcess

/**
 * CLI entry point invoked by `:benchmark-kmp:verifyBenchmarkRegression`. Resolves baseline and
 * candidate report paths, runs [BenchmarkRegressionEvaluator], writes the Markdown report, and
 * optionally appends to `$GITHUB_STEP_SUMMARY`.
 */
object BenchmarkRegressionCli {
    @JvmStatic
    fun main(args: Array<String>) {
        val parsed = parseArgs(args)
        val baselineFile = File(requireArg(parsed, "baseline"))
        val profileMode = BenchmarkProfileMode.parse(parsed["mode"])
        val reportsDir = File(requireArg(parsed, "reports-dir"))
        val rootDir = File(requireArg(parsed, "root-dir"))
        val projectDir = File(requireArg(parsed, "project-dir"))
        val reportOutFile = parsed["report-out"]?.let(::File)
        val stepSummaryPath = parsed["step-summary"]?.trim()?.takeIf { it.isNotEmpty() }
        val explicitResult = parsed["result"]?.trim()?.takeIf { it.isNotEmpty() }

        val candidateFile =
            resolveCandidateResultFile(
                explicitResult = explicitResult,
                mode = profileMode.cliName,
                reportsDir = reportsDir,
                rootDir = rootDir,
                projectDir = projectDir,
            )

        val result =
            BenchmarkRegressionEvaluator.evaluateFiles(
                baselineFile = baselineFile,
                candidateFile = candidateFile,
                profileMode = profileMode,
            )

        println(result.markdownSummary)

        if (reportOutFile != null) {
            reportOutFile.parentFile?.mkdirs()
            reportOutFile.writeText(result.markdownSummary, StandardCharsets.UTF_8)
        }

        if (stepSummaryPath != null) {
            appendStepSummary(File(stepSummaryPath), result.markdownSummary)
        }

        if (!result.passed) {
            System.err.println(
                "Benchmark regression check FAILED with ${result.violations.size} violation(s):\n" +
                    result.violations.joinToString("\n") { " * $it" }
            )
            exitProcess(1)
        }
    }

    internal fun resolveCandidateResultFile(
        explicitResult: String?,
        mode: String,
        reportsDir: File,
        rootDir: File,
        projectDir: File,
    ): File {
        if (explicitResult != null) {
            val rawFile = File(explicitResult)
            if (rawFile.isAbsolute) {
                return rawFile
            }
            val rootCandidate = File(rootDir, explicitResult)
            if (rootCandidate.exists()) {
                return rootCandidate
            }
            val projectCandidate = File(projectDir, explicitResult)
            if (projectCandidate.exists()) {
                return projectCandidate
            }
            return rootCandidate
        }

        val stableCandidate = File(reportsDir, "$mode/jvm/jvm.json")
        if (stableCandidate.isFile) {
            return stableCandidate
        }

        val modeDir = File(reportsDir, mode)
        val newestTimestamped =
            if (modeDir.isDirectory) {
                modeDir
                    .walkTopDown()
                    .filter { it.isFile && it.name == "jvm.json" }
                    .maxByOrNull { it.lastModified() }
            } else {
                null
            }
        return newestTimestamped ?: stableCandidate
    }

    private fun appendStepSummary(summaryFile: File, markdown: String) {
        summaryFile.parentFile?.mkdirs()
        val needsLeadingNewline =
            summaryFile.isFile &&
                summaryFile.length() > 0L &&
                !summaryFile.readText(StandardCharsets.UTF_8).endsWith("\n")
        val content = if (needsLeadingNewline) "\n$markdown" else markdown
        summaryFile.appendText(content, StandardCharsets.UTF_8)
    }

    private fun parseArgs(args: Array<String>): Map<String, String> {
        val map = linkedMapOf<String, String>()
        var i = 0
        while (i < args.size) {
            val key = args[i]
            require(key.startsWith("--")) { "Unexpected CLI argument: $key" }
            require(i + 1 < args.size) { "Missing value for CLI option $key" }
            map[key.removePrefix("--")] = args[i + 1]
            i += 2
        }
        return map
    }

    private fun requireArg(map: Map<String, String>, key: String): String =
        map[key]?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("Missing required CLI option --$key")
}
