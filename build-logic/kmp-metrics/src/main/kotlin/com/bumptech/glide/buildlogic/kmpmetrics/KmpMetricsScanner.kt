package com.bumptech.glide.buildlogic.kmpmetrics

import java.io.File
import java.nio.charset.StandardCharsets

object KmpMetricsScanner {
  private val PACKAGE_LINE_REGEX = Regex("""^\s*package\b""")
  private val IMPORT_LINE_REGEX = Regex("""^\s*import\b""")
  private val IMPORT_STMT_REGEX =
    Regex(
      """(?:^\s*|;\s*)import\s+(?:static\s+)?([A-Za-z_][A-Za-z0-9_$.]*(?:\.\*)?)(?:\s+as\s+[A-Za-z_][A-Za-z0-9_]*)?\s*;?"""
    )

  private val INLINE_ANDROID_FQN_REGEX =
    Regex(
      """(?<![.\w$])(?:android\.(?:[a-z][A-Za-z0-9_]*\.[A-Za-z0-9_.$]+|(?:R|Manifest)\.[A-Za-z0-9_.$]+)|androidx\.(?!annotation\.)[a-z][A-Za-z0-9_]*\.[A-Za-z0-9_.$]+)"""
    )

  private val COMMON_INLINE_ANDROID_FQN_REGEX =
    Regex(
      """(?<![.\w$])(?:android\.(?:[a-z][A-Za-z0-9_]*\.[A-Za-z0-9_.$]+|(?:R|Manifest)\.[A-Za-z0-9_.$]+)|androidx\.(?!(?:annotation|compose)\.)[a-z][A-Za-z0-9_]*\.[A-Za-z0-9_.$]+)"""
    )

  private val INLINE_JAVA_CATEGORY_REGEX =
    Regex("""(?<![.\w$])java\.(io|nio|security|util\.concurrent|net)\.[A-Za-z0-9_.$]+""")

  private val INLINE_JAVA_ANY_REGEX =
    Regex("""(?<![.\w$])java\.[a-z][A-Za-z0-9_]*\.[A-Za-z0-9_.$]+""")

  private val TEST_ANNOTATION_REGEX = Regex("""@Test\b""")
  private val RUN_WITH_REGEX = Regex("""@(?:org\.junit\.runner\.)?RunWith\s*\(([^)]*)\)""")
  private val ROBOLECTRIC_RUNNER_REGEX = Regex("""\b(?:Robolectric\w*|AndroidJUnit4)\b""")

  data class FileScanInput(
    val relativePath: String,
    val isKotlin: Boolean,
    val sourceSet: SourceSetType,
    val content: String,
  )

  /**
   * Character-by-character lexer that strips line comments, block comments (nested for Kotlin),
   * triple-quoted strings/text blocks, double-quoted strings, and char literals while preserving
   * all newline characters (`\n`) so line numbers remain exact.
   */
  fun stripCommentsAndLiterals(source: String, isKotlin: Boolean): String {
    if (source.isEmpty()) return ""
    val normalized = normalizeLineEndings(source)
    val out = StringBuilder(normalized.length)
    scanCode(
      src = normalized,
      n = normalized.length,
      startIndex = 0,
      isKotlin = isKotlin,
      stopAtBrace = false,
      out = out,
    )
    return out.toString()
  }

  fun countPhysicalLines(source: String): Int {
    if (source.isEmpty()) return 0
    return source.reader().buffered().use { it.readLines().size }
  }

  fun scanModule(rootDir: File, modulePath: String, moduleDir: File): ModuleScanResult {
    val inputs = mutableListOf<FileScanInput>()
    val sourceSetDirs =
      listOf(
        SourceSetType.MAIN to File(moduleDir, "src/main"),
        SourceSetType.TEST to File(moduleDir, "src/test"),
        SourceSetType.COMMON_MAIN to File(moduleDir, "src/commonMain"),
        SourceSetType.COMMON_TEST to File(moduleDir, "src/commonTest"),
      )

    for ((sourceSet, dir) in sourceSetDirs) {
      if (!dir.isDirectory) continue
      val files =
        dir
          .walkTopDown()
          .filter { it.isFile && (it.extension == "java" || it.extension == "kt") }
          .toList()
          .sortedBy { normalizePath(rootDir, it) }

      for (file in files) {
        val relPath = normalizePath(rootDir, file)
        val content = file.readText(StandardCharsets.UTF_8)
        inputs.add(
          FileScanInput(
            relativePath = relPath,
            isKotlin = file.extension == "kt",
            sourceSet = sourceSet,
            content = content,
          )
        )
      }
    }

    return scanInputs(modulePath, inputs)
  }

  fun scanInputs(modulePath: String, inputs: List<FileScanInput>): ModuleScanResult {
    var mainFiles = 0
    var mainJavaFiles = 0
    var mainKotlinFiles = 0
    var mainLoc = 0
    var filesWithAndroidRuntimeImports = 0
    var androidRuntimeImportCount = 0
    var androidxAnnotationImportCount = 0
    var javaIoFiles = 0
    var javaNioFiles = 0
    var javaSecurityFiles = 0
    var javaUtilConcurrentFiles = 0
    var javaNetFiles = 0

    var testSourceFiles = 0
    var unitTestFiles = 0
    var testMethodCount = 0
    var robolectricTestFiles = 0

    var commonMainFiles = 0
    var commonMainLoc = 0
    var commonMainPlatformImports = 0
    var commonTestFiles = 0
    var commonTestLoc = 0
    var commonTestPlatformImports = 0

    val androidRuntimeLocations = mutableListOf<String>()
    val javaIoLocations = mutableListOf<String>()
    val javaNioLocations = mutableListOf<String>()
    val javaSecurityLocations = mutableListOf<String>()
    val javaUtilConcurrentLocations = mutableListOf<String>()
    val javaNetLocations = mutableListOf<String>()
    val robolectricTests = mutableListOf<String>()
    val commonMainPlatformLocations = mutableListOf<String>()
    val commonTestPlatformLocations = mutableListOf<String>()

    for (input in inputs.sortedBy { it.relativePath }) {
      val loc = countPhysicalLines(input.content)
      val stripped = stripCommentsAndLiterals(input.content, input.isKotlin)
      val lines = readNormalizedLines(stripped)

      when (input.sourceSet) {
        SourceSetType.MAIN -> {
          mainFiles++
          if (input.isKotlin) mainKotlinFiles++ else mainJavaFiles++
          mainLoc += loc

          var hasAndroidRuntime = false
          var hasJavaIo = false
          var hasJavaNio = false
          var hasJavaSecurity = false
          var hasJavaUtilConcurrent = false
          var hasJavaNet = false

          for (idx in lines.indices) {
            val lineNumber = idx + 1
            val line = lines[idx]

            if (IMPORT_LINE_REGEX.containsMatchIn(line)) {
              for (match in IMPORT_STMT_REGEX.findAll(line)) {
                val symbol = match.groupValues[1]
                when {
                  symbol.startsWith("androidx.annotation.") -> {
                    androidxAnnotationImportCount++
                  }
                  symbol.startsWith("android.") || symbol.startsWith("androidx.") -> {
                    androidRuntimeImportCount++
                    hasAndroidRuntime = true
                    androidRuntimeLocations.add("${input.relativePath}:$lineNumber: import $symbol")
                  }
                }
                if (symbol.startsWith("java.io.")) {
                  hasJavaIo = true
                  javaIoLocations.add("${input.relativePath}:$lineNumber: import $symbol")
                }
                if (symbol.startsWith("java.nio.")) {
                  hasJavaNio = true
                  javaNioLocations.add("${input.relativePath}:$lineNumber: import $symbol")
                }
                if (symbol.startsWith("java.security.")) {
                  hasJavaSecurity = true
                  javaSecurityLocations.add("${input.relativePath}:$lineNumber: import $symbol")
                }
                if (symbol.startsWith("java.util.concurrent.")) {
                  hasJavaUtilConcurrent = true
                  javaUtilConcurrentLocations.add("${input.relativePath}:$lineNumber: import $symbol")
                }
                if (symbol.startsWith("java.net.")) {
                  hasJavaNet = true
                  javaNetLocations.add("${input.relativePath}:$lineNumber: import $symbol")
                }
              }
            } else if (!PACKAGE_LINE_REGEX.containsMatchIn(line)) {
              for (match in INLINE_ANDROID_FQN_REGEX.findAll(line)) {
                androidRuntimeImportCount++
                hasAndroidRuntime = true
                androidRuntimeLocations.add("${input.relativePath}:$lineNumber: ${match.value}")
              }
              for (match in INLINE_JAVA_CATEGORY_REGEX.findAll(line)) {
                when (match.groupValues[1]) {
                  "io" -> {
                    hasJavaIo = true
                    javaIoLocations.add("${input.relativePath}:$lineNumber: ${match.value}")
                  }
                  "nio" -> {
                    hasJavaNio = true
                    javaNioLocations.add("${input.relativePath}:$lineNumber: ${match.value}")
                  }
                  "security" -> {
                    hasJavaSecurity = true
                    javaSecurityLocations.add("${input.relativePath}:$lineNumber: ${match.value}")
                  }
                  "util.concurrent" -> {
                    hasJavaUtilConcurrent = true
                    javaUtilConcurrentLocations.add("${input.relativePath}:$lineNumber: ${match.value}")
                  }
                  "net" -> {
                    hasJavaNet = true
                    javaNetLocations.add("${input.relativePath}:$lineNumber: ${match.value}")
                  }
                }
              }
            }
          }

          if (hasAndroidRuntime) filesWithAndroidRuntimeImports++
          if (hasJavaIo) javaIoFiles++
          if (hasJavaNio) javaNioFiles++
          if (hasJavaSecurity) javaSecurityFiles++
          if (hasJavaUtilConcurrent) javaUtilConcurrentFiles++
          if (hasJavaNet) javaNetFiles++
        }

        SourceSetType.TEST -> {
          testSourceFiles++
          val testCount = TEST_ANNOTATION_REGEX.findAll(stripped).count()
          if (testCount > 0) {
            unitTestFiles++
            testMethodCount += testCount
          }
          var isRobolectric = false
          for (match in RUN_WITH_REGEX.findAll(stripped)) {
            if (ROBOLECTRIC_RUNNER_REGEX.containsMatchIn(match.groupValues[1])) {
              isRobolectric = true
              break
            }
          }
          if (!isRobolectric) {
            for (line in lines) {
              if (IMPORT_LINE_REGEX.containsMatchIn(line)) {
                for (match in IMPORT_STMT_REGEX.findAll(line)) {
                  if (match.groupValues[1].startsWith("org.robolectric.")) {
                    isRobolectric = true
                    break
                  }
                }
              }
              if (isRobolectric) break
            }
          }
          if (isRobolectric) {
            robolectricTestFiles++
            robolectricTests.add(input.relativePath)
          }
        }

        SourceSetType.COMMON_MAIN,
        SourceSetType.COMMON_TEST -> {
          var platformHits = 0
          val locations =
            if (input.sourceSet == SourceSetType.COMMON_MAIN) {
              commonMainFiles++
              commonMainLoc += loc
              commonMainPlatformLocations
            } else {
              commonTestFiles++
              commonTestLoc += loc
              commonTestPlatformLocations
            }

          for (idx in lines.indices) {
            val lineNumber = idx + 1
            val line = lines[idx]

            if (IMPORT_LINE_REGEX.containsMatchIn(line)) {
              for (match in IMPORT_STMT_REGEX.findAll(line)) {
                val symbol = match.groupValues[1]
                if (
                  symbol.startsWith("androidx.annotation.") ||
                    symbol.startsWith("androidx.compose.")
                ) {
                  continue
                }
                if (
                  symbol.startsWith("android.") ||
                    symbol.startsWith("androidx.") ||
                    symbol.startsWith("java.")
                ) {
                  platformHits++
                  locations.add("${input.relativePath}:$lineNumber: import $symbol")
                }
              }
            } else if (!PACKAGE_LINE_REGEX.containsMatchIn(line)) {
              for (match in COMMON_INLINE_ANDROID_FQN_REGEX.findAll(line)) {
                platformHits++
                locations.add("${input.relativePath}:$lineNumber: ${match.value}")
              }
              for (match in INLINE_JAVA_ANY_REGEX.findAll(line)) {
                platformHits++
                locations.add("${input.relativePath}:$lineNumber: ${match.value}")
              }
            }
          }

          if (input.sourceSet == SourceSetType.COMMON_MAIN) {
            commonMainPlatformImports += platformHits
          } else {
            commonTestPlatformImports += platformHits
          }
        }
      }
    }

    return ModuleScanResult(
      modulePath = modulePath,
      metrics =
        ModuleMetrics(
          mainFiles = mainFiles,
          mainJavaFiles = mainJavaFiles,
          mainKotlinFiles = mainKotlinFiles,
          mainLoc = mainLoc,
          filesWithAndroidRuntimeImports = filesWithAndroidRuntimeImports,
          androidRuntimeImportCount = androidRuntimeImportCount,
          androidxAnnotationImportCount = androidxAnnotationImportCount,
          javaIoFiles = javaIoFiles,
          javaNioFiles = javaNioFiles,
          javaSecurityFiles = javaSecurityFiles,
          javaUtilConcurrentFiles = javaUtilConcurrentFiles,
          javaNetFiles = javaNetFiles,
          testSourceFiles = testSourceFiles,
          unitTestFiles = unitTestFiles,
          testMethodCount = testMethodCount,
          robolectricTestFiles = robolectricTestFiles,
          commonMainFiles = commonMainFiles,
          commonMainLoc = commonMainLoc,
          commonMainPlatformImports = commonMainPlatformImports,
          commonTestFiles = commonTestFiles,
          commonTestLoc = commonTestLoc,
          commonTestPlatformImports = commonTestPlatformImports,
        ),
      offenders =
        ModuleOffenders(
          androidRuntime = androidRuntimeLocations,
          javaIo = javaIoLocations,
          javaNio = javaNioLocations,
          javaSecurity = javaSecurityLocations,
          javaUtilConcurrent = javaUtilConcurrentLocations,
          javaNet = javaNetLocations,
          robolectricTests = robolectricTests,
          commonMainPlatform = commonMainPlatformLocations,
          commonTestPlatform = commonTestPlatformLocations,
        ),
    )
  }

  private fun normalizePath(rootDir: File, file: File): String {
    return try {
      rootDir.toPath().toAbsolutePath().normalize().relativize(file.toPath().toAbsolutePath().normalize())
        .toString()
        .replace('\\', '/')
    } catch (_: IllegalArgumentException) {
      file.invariantSeparatorsPath
    }
  }

  private fun normalizeLineEndings(source: String): String {
    if (!source.contains('\r')) return source
    return source.replace("\r\n", "\n").replace('\r', '\n')
  }

  private fun readNormalizedLines(text: String): List<String> {
    if (text.isEmpty()) return emptyList()
    return text.reader().buffered().use { it.readLines() }
  }

  private fun scanCode(
    src: String,
    n: Int,
    startIndex: Int,
    isKotlin: Boolean,
    stopAtBrace: Boolean,
    out: StringBuilder,
  ): Int {
    var i = startIndex
    var braceDepth = 0

    while (i < n) {
      val c = src[i]

      // 1. Line comment: // ...
      if (c == '/' && i + 1 < n && src[i + 1] == '/') {
        out.append("  ")
        i += 2
        while (i < n && src[i] != '\n') {
          out.append(' ')
          i++
        }
        continue
      }

      // 2. Block comment: /* ... */ (supports nesting when isKotlin == true)
      if (c == '/' && i + 1 < n && src[i + 1] == '*') {
        out.append("  ")
        i += 2
        var depth = 1
        while (i < n && depth > 0) {
          val bc = src[i]
          if (bc == '\n') {
            out.append('\n')
            i++
          } else if (isKotlin && bc == '/' && i + 1 < n && src[i + 1] == '*') {
            out.append("  ")
            depth++
            i += 2
          } else if (bc == '*' && i + 1 < n && src[i + 1] == '/') {
            out.append("  ")
            depth--
            i += 2
          } else {
            out.append(' ')
            i++
          }
        }
        continue
      }

      // 3. Triple-quoted string / Java text block: """ ... """
      if (c == '"' && i + 2 < n && src[i + 1] == '"' && src[i + 2] == '"') {
        i += 3
        out.append("\"\"")
        while (i < n) {
          if (src[i] == '"' && i + 2 < n && src[i + 1] == '"' && src[i + 2] == '"') {
            i += 3
            if (isKotlin) {
              while (i < n && src[i] == '"') {
                i++
              }
            }
            break
          } else if (!isKotlin && src[i] == '\\' && i + 1 < n) {
            if (src[i + 1] == '\n') {
              out.append('\n')
            }
            i += 2
          } else if (isKotlin && src[i] == '$' && i + 1 < n && src[i + 1] == '{') {
            out.append(' ')
            i = scanCode(src, n, i + 2, isKotlin = true, stopAtBrace = true, out = out)
            out.append(' ')
          } else if (src[i] == '\n') {
            out.append('\n')
            i++
          } else {
            i++
          }
        }
        continue
      }

      // 4. Double-quoted string literal: "..."
      if (c == '"') {
        i++
        out.append("\"\"")
        while (i < n) {
          val sc = src[i]
          if (sc == '\\' && i + 1 < n) {
            if (src[i + 1] == '\n') {
              out.append('\n')
            }
            i += 2
          } else if (sc == '"') {
            i++
            break
          } else if (sc == '\n') {
            out.append('\n')
            i++
            break
          } else if (isKotlin && sc == '$' && i + 1 < n && src[i + 1] == '{') {
            out.append(' ')
            i = scanCode(src, n, i + 2, isKotlin = true, stopAtBrace = true, out = out)
            out.append(' ')
          } else {
            i++
          }
        }
        continue
      }

      // 5. Char literal: '...'
      if (c == '\'') {
        i++
        out.append("''")
        while (i < n) {
          val cc = src[i]
          if (cc == '\\' && i + 1 < n) {
            if (src[i + 1] == '\n') {
              out.append('\n')
            }
            i += 2
          } else if (cc == '\'') {
            i++
            break
          } else if (cc == '\n') {
            out.append('\n')
            i++
            break
          } else {
            i++
          }
        }
        continue
      }

      // 6. Kotlin backtick-escaped identifier: `...`
      if (isKotlin && c == '`') {
        out.append('`')
        i++
        while (i < n && src[i] != '\n') {
          val kc = src[i++]
          out.append(kc)
          if (kc == '`') break
        }
        continue
      }

      // 7. Brace tracking inside Kotlin string templates ${...}
      if (stopAtBrace) {
        if (c == '{') {
          braceDepth++
          out.append(c)
          i++
          continue
        } else if (c == '}') {
          if (braceDepth == 0) {
            return i + 1
          }
          braceDepth--
          out.append(c)
          i++
          continue
        }
      }

      out.append(c)
      i++
    }

    return i
  }
}
