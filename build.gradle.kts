import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.Locale
import java.util.Properties
import java.util.regex.Matcher
import java.util.regex.Pattern
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory
import org.gradle.api.GradleException
import org.gradle.util.GradleVersion

plugins {
  id("glide.base") apply false
  id("glide.dokka")
  id("glide.kmp.metrics")
}

// Kotlin/WasmJs toolchains resolve Node.js, Yarn, and Binaryen from settings.gradle.kts so
// RepositoriesMode.FAIL_ON_PROJECT_REPOS stays enforced across the build.
plugins.withType<org.jetbrains.kotlin.gradle.targets.wasm.nodejs.WasmNodeJsPlugin> {
  extensions.configure<org.jetbrains.kotlin.gradle.targets.wasm.nodejs.WasmNodeJsEnvSpec> {
    downloadBaseUrl.set(null as String?)
  }
}
plugins.withType<org.jetbrains.kotlin.gradle.targets.wasm.yarn.WasmYarnPlugin> {
  extensions.configure<org.jetbrains.kotlin.gradle.targets.wasm.yarn.WasmYarnRootEnvSpec> {
    downloadBaseUrl.set(null as String?)
  }
}
@OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
run {
  plugins.withType<org.jetbrains.kotlin.gradle.targets.wasm.binaryen.BinaryenPlugin> {
    extensions.configure<org.jetbrains.kotlin.gradle.targets.wasm.binaryen.BinaryenEnvSpec> {
      downloadBaseUrl.set(null as String?)
    }
  }
}

dokka {
  moduleName.set("Glide")
}

dependencies {
  dokka(project(":glide-core"))
  dokka(project(":glide-ktor"))
  dokka(project(":glide-compose"))
  dokka(project(":glide-compose-resources"))
  dokka(project(":library"))
  dokka(project(":third_party:disklrucache"))
  dokka(project(":annotation"))
  dokka(project(":annotation:ksp"))
  dokka(project(":mocks"))
  dokka(project(":integration:avif"))
  dokka(project(":integration:compose"))
  dokka(project(":integration:concurrent"))
  dokka(project(":integration:cronet"))
  dokka(project(":integration:ktx"))
  dokka(project(":integration:okhttp"))
  dokka(project(":integration:okhttp3"))
  dokka(project(":integration:okhttp4"))
  dokka(project(":integration:recyclerview"))
  dokka(project(":integration:sqljournaldiskcache"))
  dokka(project(":integration:volley"))
}

private val abiCompatModules =
  listOf(
    ":library",
    ":annotation",
    ":integration:avif",
    ":integration:concurrent",
    ":integration:cronet",
    ":integration:gifencoder",
    ":integration:okhttp",
    ":integration:okhttp3",
    ":integration:okhttp4",
    ":integration:recyclerview",
    ":integration:sqljournaldiskcache",
    ":integration:volley",
    ":third_party:disklrucache",
    ":third_party:gif_decoder",
    ":mocks",
    ":integration:compose",
    ":integration:ktx",
  )

private val metalavaApiModules =
  listOf(
    ":library",
    ":annotation",
    ":integration:ktx",
    ":integration:compose",
  )

tasks.register("japicmpCheck") {
  group = "verification"
  description =
    "Runs japicmp binary ABI compatibility checks for all 17 published runtime/API modules."
  dependsOn(abiCompatModules.map { "$it:japicmpCheck" })
}

tasks.register("checkApi") {
  group = "verification"
  description = "Checks Metalava API signature files against api/current.txt."
  dependsOn(metalavaApiModules.map { "$it:checkApi" })
}

tasks.register("updateApi") {
  group = "verification"
  description = "Updates checked-in Metalava api/current.txt signature files."
  dependsOn(metalavaApiModules.map { "$it:updateApi" })
}

tasks.register("apiCheck") {
  group = "verification"
  description = "Runs all Metalava API signature and japicmp binary ABI compatibility checks."
  dependsOn("checkApi", "japicmpCheck")
}

private val publishableReleaseModules =
  listOf(
    ":glide-core",
    ":glide-ktor",
    ":glide-compose",
    ":glide-compose-resources",
    ":library",
    ":annotation",
    ":annotation:compiler",
    ":annotation:ksp",
    ":third_party:disklrucache",
    ":third_party:gif_decoder",
    ":mocks",
    ":integration:avif",
    ":integration:compose",
    ":integration:concurrent",
    ":integration:cronet",
    ":integration:gifencoder",
    ":integration:ktx",
    ":integration:okhttp",
    ":integration:okhttp3",
    ":integration:okhttp4",
    ":integration:recyclerview",
    ":integration:sqljournaldiskcache",
    ":integration:volley",
  )

tasks.register("publishAllReleaseModulesToMavenCentral") {
  group = "publishing"
  description = "Publishes all 23 release modules (KMP, Android, JVM) to Maven Central."
  dependsOn(publishableReleaseModules.map { "$it:publishToMavenCentral" })
}

tasks.register("publishAllReleaseModulesToMavenLocal") {
  group = "publishing"
  description = "Publishes all 23 release modules (KMP, Android, JVM) to Maven Local for staging and audit."
  dependsOn(publishableReleaseModules.map { "$it:publishToMavenLocal" })
}

if (gradle.includedBuilds.any { it.name == "build-logic" }) {
  tasks.named("kmpMetricsCheck").configure {
    dependsOn(gradle.includedBuild("build-logic").task(":kmp-metrics:test"))
  }
}

// BEGIN verifyBuildHygiene
tasks.register("verifyBuildHygiene") {
  val hygieneRootDir: File = layout.projectDirectory.asFile
  val hygieneGradleVersion: String = GradleVersion.current().version
  val configuredPublishableModules: List<String> = publishableReleaseModules
  group = "verification"
  description =
    "Verifies build hygiene invariants across wrapper, version catalog, build scripts, and properties."
  doLast {
    val errors = mutableListOf<String>()
    fun failIf(condition: Boolean, message: String) {
      if (condition) {
        errors.add(message)
      }
    }

    // Strip comments while preserving Groovy/Kotlin string literals.
    fun stripComments(src: String): String {
      val pattern =
        Pattern.compile(
          "\"\"\"[\\s\\S]*?\"\"\"|'''[\\s\\S]*?'''|\"(?:\\\\.|[^\"\\\\\\n])*\"|'(?:\\\\.|[^'\\\\\\n])*'|//[^\\n]*|/\\*[\\s\\S]*?\\*/"
        )
      val matcher = pattern.matcher(src)
      val sb = StringBuffer()
      while (matcher.find()) {
        val token = matcher.group()
        if (token.startsWith("//") || token.startsWith("/*")) {
          matcher.appendReplacement(sb, "")
        } else {
          matcher.appendReplacement(sb, Matcher.quoteReplacement(token))
        }
      }
      matcher.appendTail(sb)
      return sb.toString()
    }

    // Find [headerStart, openBraceIdx, closeBraceIdx] for a brace-balanced block.
    fun findBlockBounds(src: String, headerPattern: Pattern): IntArray? {
      val m = headerPattern.matcher(src)
      if (!m.find()) {
        return null
      }
      val openBraceIdx = m.end() - 1
      var depth = 0
      for (i in openBraceIdx until src.length) {
        val c = src[i]
        if (c == '{') {
          depth++
        } else if (c == '}') {
          depth--
          if (depth == 0) {
            return intArrayOf(m.start(), openBraceIdx, i)
          }
        }
      }
      return null
    }

    fun JsonObject.objOrNull(key: String): JsonObject? =
      get(key)?.takeIf { it.isJsonObject }?.asJsonObject

    fun JsonObject.arrOrNull(key: String): JsonArray? =
      get(key)?.takeIf { it.isJsonArray }?.asJsonArray

    fun JsonObject.strOrNull(key: String): String? =
      get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    fun JsonObject.numOrNull(key: String): Number? =
      get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asNumber

    fun JsonObject.boolOrNull(key: String): Boolean? =
      get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean

    // 1. Gradle wrapper checks
    val wrapperPropsFile = File(hygieneRootDir, "gradle/wrapper/gradle-wrapper.properties")
    val wrapperJarFile = File(hygieneRootDir, "gradle/wrapper/gradle-wrapper.jar")
    val gradlewFile = File(hygieneRootDir, "gradlew")
    val gradlewBatFile = File(hygieneRootDir, "gradlew.bat")

    listOf(wrapperPropsFile, wrapperJarFile, gradlewFile, gradlewBatFile).forEach { f ->
      failIf(!f.isFile || f.length() == 0L, "Missing or empty wrapper file: ${f.path}")
    }
    if (wrapperJarFile.isFile && wrapperJarFile.length() > 0L) {
      ZipFile(wrapperJarFile).use { zf ->
        failIf(
          zf.getEntry("org/gradle/wrapper/GradleWrapperMain.class") == null,
          "gradle-wrapper.jar does not contain GradleWrapperMain.class",
        )
      }
    }
    if (wrapperPropsFile.isFile) {
      val props = Properties()
      wrapperPropsFile.reader(StandardCharsets.UTF_8).use { props.load(it) }
      val distUrl = props.getProperty("distributionUrl")
      failIf(distUrl == null, "gradle-wrapper.properties is missing distributionUrl")
      if (distUrl != null) {
        val distMatcher =
          Pattern.compile("gradle-(\\d+(?:\\.\\d+)*)-(?:bin|all)\\.zip$").matcher(distUrl)
        if (distMatcher.find()) {
          val wrapperVersion = distMatcher.group(1)
          val parsedWrapper = GradleVersion.version(wrapperVersion)
          val maxAllowed = GradleVersion.version("9.8.1")
          failIf(
            parsedWrapper > maxAllowed,
            "Pinned Gradle wrapper version $wrapperVersion exceeds 9.8.1",
          )
          failIf(
            wrapperVersion != hygieneGradleVersion,
            "Pinned Gradle wrapper version $wrapperVersion does not match running Gradle $hygieneGradleVersion",
          )
        } else {
          errors.add("Could not parse Gradle version from distributionUrl: $distUrl")
        }
      }
    }

    // 2. Version catalog (gradle/libs.versions.toml)
    val tomlFile = File(hygieneRootDir, "gradle/libs.versions.toml")
    failIf(!tomlFile.isFile, "Missing gradle/libs.versions.toml")
    if (tomlFile.isFile) {
      val tomlText = tomlFile.readText(StandardCharsets.UTF_8)
      val coroutinesMatcher =
        Pattern.compile("(?m)^\\s*coroutines\\s*=\\s*\"([^\"]+)\"\\s*$").matcher(tomlText)
      if (coroutinesMatcher.find()) {
        val coroutinesVersion = coroutinesMatcher.group(1)
        failIf(
          GradleVersion.version(coroutinesVersion) < GradleVersion.version("1.10.2"),
          "coroutines version $coroutinesVersion must be >= 1.10.2",
        )
      } else {
        errors.add("gradle/libs.versions.toml missing coroutines version")
      }

      val composeAliasMatcher =
        Pattern.compile("(?m)^\\s*kotlin-compose-gradle\\s*=\\s*\\{([^}\\n]*)\\}\\s*$")
          .matcher(tomlText)
      if (composeAliasMatcher.find()) {
        val body = composeAliasMatcher.group(1)
        failIf(
          !Pattern.compile("group\\s*=\\s*\"org\\.jetbrains\\.kotlin\"").matcher(body).find(),
          "kotlin-compose-gradle must specify group = \"org.jetbrains.kotlin\"",
        )
        failIf(
          !Pattern.compile("name\\s*=\\s*\"compose-compiler-gradle-plugin\"").matcher(body).find(),
          "kotlin-compose-gradle must specify name = \"compose-compiler-gradle-plugin\"",
        )
        failIf(
          !Pattern.compile("version\\.ref\\s*=\\s*\"kotlin\"").matcher(body).find(),
          "kotlin-compose-gradle must specify version.ref = \"kotlin\"",
        )
      } else {
        errors.add("gradle/libs.versions.toml missing kotlin-compose-gradle alias")
      }

      failIf(
        tomlText.contains("coroutines-binarycompat-gradle") ||
          tomlText.contains("binary-compatibility-validator"),
        "gradle/libs.versions.toml must not contain obsolete BCV entry (coroutines-binarycompat-gradle / binary-compatibility-validator)",
      )

      listOf(
          "proguard-gradle",
          "kotlin-compiler-extension",
          "kotlin-jdk7",
          "kotlin-stdlib-jdk7",
          "tschuchortdev",
          "se.bjurr.violations",
          "violations-gradle-plugin",
        )
        .forEach { forbidden ->
          failIf(
            tomlText.contains(forbidden),
            "gradle/libs.versions.toml must not contain obsolete entry: $forbidden",
          )
        }
    }

    // 3. Root build.gradle.kts (excluding verifyBuildHygiene task itself) & build-logic/convention/
    val legacyGroovyRoot = File(hygieneRootDir, "build.gradle")
    failIf(legacyGroovyRoot.exists(), "Legacy Groovy root build.gradle must be deleted")
    val rootBuildFile = File(hygieneRootDir, "build.gradle.kts")
    failIf(!rootBuildFile.isFile, "Missing root build.gradle.kts")
    var rootBuildWithoutVerify: String? = null
    if (rootBuildFile.isFile) {
      val rawBuildGradle = rootBuildFile.readText(StandardCharsets.UTF_8)
      val beginMarker = "/" + "/ BEGIN verifyBuildHygiene"
      val endMarker = "/" + "/ END verifyBuildHygiene"
      val beginIdx = rawBuildGradle.indexOf(beginMarker)
      val endIdx = rawBuildGradle.indexOf(endMarker)
      failIf(
        beginIdx < 0 || endIdx < 0 || endIdx <= beginIdx,
        "build.gradle.kts must delimit verifyBuildHygiene with BEGIN/END markers",
      )
      failIf(
        beginIdx >= 0 && rawBuildGradle.indexOf(beginMarker, beginIdx + 1) >= 0,
        "Duplicate BEGIN verifyBuildHygiene marker in build.gradle.kts",
      )
      failIf(
        endIdx >= 0 && rawBuildGradle.indexOf(endMarker, endIdx + 1) >= 0,
        "Duplicate END verifyBuildHygiene marker in build.gradle.kts",
      )
      if (beginIdx >= 0 && endIdx > beginIdx) {
        val excludedSlice = rawBuildGradle.substring(beginIdx, endIdx + endMarker.length)
        failIf(
          !excludedSlice.contains("tasks.register(\"verifyBuildHygiene\")"),
          "Excluded verifyBuildHygiene block does not contain verifyBuildHygiene task",
        )
        rootBuildWithoutVerify =
          rawBuildGradle.substring(0, beginIdx) +
            rawBuildGradle.substring(endIdx + endMarker.length)
      }
    }

    val subprojectsPattern = "subprojects" + " {"
    val allprojectsPattern = "allprojects" + " {"
    val rootExtraPattern = "rootProject." + "extra"
    val hasAndroidPropPattern = "hasProperty" + "(\"android\")"
    val afterEvaluatePattern = "after" + "Evaluate"
    val sysGetenvGhaPattern = "System.getenv" + "(\"GITHUB_ACTIONS\")"

    if (rootBuildWithoutVerify != null) {
      val stripped = rootBuildWithoutVerify!!
      failIf(
        !stripped.contains("id(\"glide.base\")") ||
          !stripped.contains("id(\"glide.dokka\")") ||
          !stripped.contains("id(\"glide.kmp.metrics\")"),
        "Root build.gradle.kts sanity check failed",
      )
      failIf(
        stripped.contains("dokkaHtmlMultiModule") || stripped.contains("DokkaMultiModuleTask"),
        "Root build.gradle.kts must use Dokka v2 (not legacy dokkaHtmlMultiModule)",
      )

      val rootBuildCode = stripComments(stripped)
      failIf(
        Pattern.compile("org\\.jetbrains\\.kotlin\\.plugin\\.compose").matcher(rootBuildCode).find(),
        "Root build.gradle.kts must not reference org.jetbrains.kotlin.plugin.compose coordinates directly",
      )
      failIf(
        Pattern.compile("compose-compiler-gradle-plugin\\s*:").matcher(rootBuildCode).find(),
        "Root build.gradle.kts must not hardcode a version on compose-compiler-gradle-plugin",
      )
      failIf(
        rootBuildCode.contains("2.0.20"),
        "Root build.gradle.kts must not contain hardcoded Compose plugin version 2.0.20 in code",
      )
      failIf(
        Pattern.compile("\\bcoroutines\\.binarycompat\\.gradle\\b").matcher(rootBuildCode).find() ||
          rootBuildCode.contains("coroutines-binarycompat-gradle") ||
          rootBuildCode.contains("binary-compatibility-validator"),
        "Root build.gradle.kts must not reference broken BCV (coroutines.binarycompat.gradle)",
      )
      failIf(
        rootBuildCode.contains("abi-compat.gradle.kts"),
        "Root build.gradle.kts must not apply deleted scripts/abi-compat.gradle.kts",
      )
      failIf(
        rootBuildCode.contains("se.bjurr.violations"),
        "Root build.gradle.kts must not reference obsolete se.bjurr.violations",
      )
      listOf("japicmpCheck", "checkApi", "updateApi", "apiCheck").forEach { reqAbiTask ->
        failIf(
          !Pattern.compile("tasks\\.register\\(\\s*\"$reqAbiTask\"\\s*\\)").matcher(rootBuildCode).find(),
          "Root build.gradle.kts must register aggregate task $reqAbiTask",
        )
      }

      listOf("proguard-gradle", "proguard.gradle", "com.guardsquare").forEach { forbidden ->
        failIf(
          stripped.contains(forbidden),
          "Root build.gradle.kts must not contain $forbidden",
        )
      }
      failIf(
        stripped.contains("isJava8Compatible"),
        "Root build.gradle.kts must not contain obsolete isJava8Compatible() guard",
      )
      failIf(
        rootBuildCode.contains("buildscript {") ||
          rootBuildCode.contains(subprojectsPattern) ||
          rootBuildCode.contains(allprojectsPattern) ||
          rootBuildCode.contains(rootExtraPattern) ||
          rootBuildCode.contains(hasAndroidPropPattern) ||
          Pattern.compile("\\b" + afterEvaluatePattern + "\\b").matcher(rootBuildCode).find(),
        "Root build.gradle.kts must not contain buildscript {}, $subprojectsPattern, $allprojectsPattern, $rootExtraPattern, $hasAndroidPropPattern, or $afterEvaluatePattern",
      )
      failIf(
        rootBuildCode.contains(sysGetenvGhaPattern),
        "Root build.gradle.kts must use providers.environmentVariable(\"GITHUB_ACTIONS\") instead of $sysGetenvGhaPattern",
      )
    }

    val conventionDir = File(hygieneRootDir, "build-logic/convention")
    val conventionBuildFile = File(conventionDir, "build.gradle.kts")
    failIf(!conventionBuildFile.isFile, "Missing build-logic/convention/build.gradle.kts")
    if (conventionBuildFile.isFile) {
      val convBuildCode = stripComments(conventionBuildFile.readText(StandardCharsets.UTF_8))
      failIf(
        !Pattern.compile("\\bimplementation\\(\\s*libs\\.kotlin\\.compose\\.gradle\\s*\\)")
          .matcher(convBuildCode)
          .find(),
        "build-logic/convention/build.gradle.kts must depend on libs.kotlin.compose.gradle",
      )
      failIf(
        !Pattern.compile("\\bimplementation\\(\\s*libs\\.android\\.kmp\\.gradle\\s*\\)")
          .matcher(convBuildCode)
          .find(),
        "build-logic/convention/build.gradle.kts must depend on libs.android.kmp.gradle",
      )
      failIf(
        convBuildCode.contains("libs.violations") || convBuildCode.contains("se.bjurr.violations"),
        "build-logic/convention/build.gradle.kts must not depend on obsolete se.bjurr.violations",
      )
    }

    val requiredConventionScripts =
      listOf(
        "glide.base.gradle.kts",
        "glide.dokka.gradle.kts",
        "glide.maven.publish.gradle.kts",
        "glide.quality.java.gradle.kts",
        "glide.quality.kotlin.gradle.kts",
        "glide.api.compat.gradle.kts",
        "glide.android.library.gradle.kts",
        "glide.android.application.gradle.kts",
        "glide.java.library.gradle.kts",
        "glide.kotlin.jvm.gradle.kts",
        "glide.kmp.library.gradle.kts",
      )
    val crossProjectCallPattern = Pattern.compile("\\bproject\\s*\\(\\s*\"[:a-zA-Z0-9_-]+\"\\s*\\)")
    requiredConventionScripts.forEach { scriptName ->
      val scriptFile = File(conventionDir, "src/main/kotlin/$scriptName")
      failIf(
        !scriptFile.isFile || scriptFile.length() == 0L,
        "Missing or empty convention plugin: build-logic/convention/src/main/kotlin/$scriptName",
      )
      if (scriptFile.isFile) {
        val scriptCode = stripComments(scriptFile.readText(StandardCharsets.UTF_8))
        failIf(
          scriptCode.contains(subprojectsPattern) ||
            scriptCode.contains(allprojectsPattern) ||
            scriptCode.contains(rootExtraPattern) ||
            scriptCode.contains(hasAndroidPropPattern) ||
            Pattern.compile("\\b" + afterEvaluatePattern + "\\b").matcher(scriptCode).find() ||
            scriptCode.contains(sysGetenvGhaPattern) ||
            scriptCode.contains("se.bjurr.violations") ||
            crossProjectCallPattern.matcher(scriptCode).find(),
          "build-logic/convention/src/main/kotlin/$scriptName must not contain forbidden cross-project or eager APIs",
        )
      }
    }

    val glideBaseScriptFile = File(conventionDir, "src/main/kotlin/glide.base.gradle.kts")
    if (glideBaseScriptFile.isFile) {
      val baseCode = stripComments(glideBaseScriptFile.readText(StandardCharsets.UTF_8))
      failIf(
        !Pattern.compile("(?s)tasks\\.withType<Javadoc>\\(\\)\\.configureEach\\s*\\{[^}]*Xdoclint:none")
          .matcher(baseCode)
          .find(),
        "glide.base.gradle.kts must retain Javadoc Xdoclint:none configuration",
      )
      failIf(
        !Pattern.compile("\\bid\\(\\s*\"glide\\.quality\\.java\"\\s*\\)").matcher(baseCode).find(),
        "glide.base.gradle.kts must apply id(\"glide.quality.java\")",
      )
      failIf(
        baseCode.contains("ViolationsTask") || baseCode.contains("se.bjurr.violations"),
        "glide.base.gradle.kts must not reference obsolete se.bjurr.violations / ViolationsTask",
      )
    }

    val glideAndroidLibFile = File(conventionDir, "src/main/kotlin/glide.android.library.gradle.kts")
    if (glideAndroidLibFile.isFile) {
      val libConvCode = stripComments(glideAndroidLibFile.readText(StandardCharsets.UTF_8))
      failIf(
        !libConvCode.contains("\"compile-sdk-version\"") ||
          !libConvCode.contains("\"min-sdk-version\""),
        "glide.android.library.gradle.kts must read compile-sdk-version and min-sdk-version from libs",
      )
      failIf(
        !libConvCode.contains("JavaVersion.VERSION_1_8"),
        "glide.android.library.gradle.kts must default compileOptions to JavaVersion.VERSION_1_8",
      )
    }

    // 4. settings.gradle.kts
    val settingsFile = File(hygieneRootDir, "settings.gradle.kts")
    failIf(!settingsFile.isFile, "Missing settings.gradle.kts")
    val legacyGlideModulePath = ":" + "glide"
    val legacyGlideProjDouble = "project(" + "\"$legacyGlideModulePath\")"
    val legacyGlideProjSingle = "project(" + "'$legacyGlideModulePath')"
    val legacyGlideTaskPrefix = legacyGlideModulePath + ":"
    val eagerEvalPattern = "evaluation" + "DependsOn"
    if (settingsFile.isFile) {
      val settingsText = settingsFile.readText(StandardCharsets.UTF_8)
      val settingsCode = stripComments(settingsText)
      failIf(
        !Pattern.compile("id\\(\\s*\"org\\.gradle\\.toolchains\\.foojay-resolver-convention\"\\s*\\)\\s*version\\s*\"[^\"]+\"")
          .matcher(settingsCode)
          .find(),
        "settings.gradle.kts must configure org.gradle.toolchains.foojay-resolver-convention",
      )
      failIf(
        settingsText.contains("oss.sonatype.org/content/repositories/snapshots") ||
          settingsText.contains("oss.sonatype.org"),
        "settings.gradle.kts must not reference sunset oss.sonatype.org repository",
      )
      failIf(
        Pattern.compile("\\binclude\\(\\s*\":library:pmd\"\\s*\\)").matcher(settingsCode).find(),
        "settings.gradle.kts must not include deleted :library:pmd module",
      )
      failIf(
        Pattern.compile(
            "\\binclude\\(\\s*[\"']" + Pattern.quote(legacyGlideModulePath) + "[\"']\\s*\\)"
          )
          .matcher(settingsCode)
          .find(),
        "settings.gradle.kts must not include retired $legacyGlideModulePath module",
      )
    }
    failIf(
      File(hygieneRootDir, "library/pmd").exists(),
      "Legacy library/pmd directory must be deleted (PMD is inlined into :library)",
    )
    failIf(
      File(hygieneRootDir, "glide").exists(),
      "Legacy glide/ directory must be deleted (legacy $legacyGlideModulePath module is retired)",
    )

    // 5. Zero Groovy .gradle files and no kotlin.jdk7 / kotlin-jdk7 / kotlin-stdlib-jdk7
    val galleryBuildFile = File(hygieneRootDir, "samples/gallery/build.gradle.kts")
    failIf(!galleryBuildFile.isFile, "Missing samples/gallery/build.gradle.kts")
    if (galleryBuildFile.isFile) {
      val galleryText = galleryBuildFile.readText(StandardCharsets.UTF_8)
      failIf(
        !galleryText.contains("id(\"org.jetbrains.kotlin.plugin.compose\")"),
        "samples/gallery/build.gradle.kts must apply org.jetbrains.kotlin.plugin.compose",
      )
    }
    val rootPath = hygieneRootDir.toPath()
    val discoveredBuildFiles = mutableListOf<Path>()
    val leftoverGroovyFiles = mutableListOf<String>()
    Files.walkFileTree(
      rootPath,
      object : SimpleFileVisitor<Path>() {
        override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
          val name = dir.fileName?.toString()
          if (dir != rootPath && (name == ".git" || name == ".gradle" || name == "build")) {
            return FileVisitResult.SKIP_SUBTREE
          }
          return FileVisitResult.CONTINUE
        }

        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
          val fileName = file.fileName.toString()
          if (fileName.endsWith(".gradle")) {
            leftoverGroovyFiles.add(rootPath.relativize(file).toString().replace('\\', '/'))
            discoveredBuildFiles.add(file)
          } else if (fileName.endsWith(".gradle.kts")) {
            discoveredBuildFiles.add(file)
          }
          return FileVisitResult.CONTINUE
        }
      },
    )
    failIf(
      leftoverGroovyFiles.isNotEmpty(),
      "Zero Groovy .gradle files may remain in the repository, found: $leftoverGroovyFiles",
    )
    failIf(discoveredBuildFiles.isEmpty(), "No Gradle build files discovered during hygiene scan")
    discoveredBuildFiles.forEach { file ->
      val rel = rootPath.relativize(file).toString().replace('\\', '/')
      var content = Files.readString(file)
      if (rel == "build.gradle.kts" && rootBuildWithoutVerify != null) {
        content = rootBuildWithoutVerify!!
      }
      listOf("kotlin.jdk7", "kotlin-jdk7", "kotlin-stdlib-jdk7").forEach { forbidden ->
        failIf(content.contains(forbidden), "$rel must not contain deprecated $forbidden")
      }
      listOf(legacyGlideProjDouble, legacyGlideProjSingle, legacyGlideTaskPrefix).forEach {
        forbidden ->
        failIf(
          content.contains(forbidden),
          "$rel must not reference retired legacy module token $forbidden",
        )
      }
      failIf(
        content.contains(eagerEvalPattern),
        "$rel must not contain forbidden $eagerEvalPattern",
      )
    }
    listOf(
        "annotation/ksp/test/build.gradle.kts",
        "annotation/ksp/integrationtest/build.gradle.kts",
        "annotation/compiler/test/build.gradle.kts",
      )
      .forEach { migratedBuildPath ->
        val migratedFile = File(hygieneRootDir, migratedBuildPath)
        failIf(!migratedFile.isFile, "Missing $migratedBuildPath")
        if (migratedFile.isFile) {
          val migratedCode = stripComments(migratedFile.readText(StandardCharsets.UTF_8))
          failIf(
            !Pattern.compile("\\btestImplementation\\(\\s*project\\(\\s*\":library\"\\s*\\)\\s*\\)")
              .matcher(migratedCode)
              .find(),
            "$migratedBuildPath must depend on testImplementation(project(\":library\"))",
          )
        }
      }

    // 6. gradle.properties
    val gradlePropsFile = File(hygieneRootDir, "gradle.properties")
    failIf(!gradlePropsFile.isFile, "Missing gradle.properties")
    if (gradlePropsFile.isFile) {
      val propsText = gradlePropsFile.readText(StandardCharsets.UTF_8)
      failIf(
        propsText.contains("TEST_JVM_MEMORY_SIZE"),
        "gradle.properties must not define duplicate TEST_JVM_MEMORY_SIZE",
      )
      val lines = propsText.lines()
      val disallowIdx = lines.indexOfFirst { it.trim() == "android.disallowKotlinSourceSets=false" }
      failIf(
        disallowIdx < 0,
        "gradle.properties must contain android.disallowKotlinSourceSets=false",
      )
      if (disallowIdx >= 0) {
        var prevIdx = disallowIdx - 1
        while (prevIdx >= 0 && lines[prevIdx].trim().isEmpty()) {
          prevIdx--
        }
        failIf(
          prevIdx < 0 || !lines[prevIdx].trim().startsWith("#") || lines[prevIdx].trim().length <= 1,
          "gradle.properties must have an explanatory comment directly above android.disallowKotlinSourceSets=false",
        )
      }
    }

    // 7. Deleted orphan annotation/compiler/proguard.pro
    val orphanProguard = File(hygieneRootDir, "annotation/compiler/proguard.pro")
    failIf(orphanProguard.exists(), "Orphan annotation/compiler/proguard.pro must be deleted")

    // 8. CI workflows (.github/workflows/build.yml and publish-manual.yml)
    fun stripYamlComments(yaml: String): String {
      val pattern =
        Pattern.compile(
          "'(?:''|[^'])*'|\"(?:\\\\.|[^\"\\\\])*\"|(?:(?<=^)|(?<=\\s))#[^\\n]*"
        )
      val matcher = pattern.matcher(yaml)
      val sb = StringBuffer()
      while (matcher.find()) {
        val token = matcher.group()
        if (token.startsWith("#")) {
          matcher.appendReplacement(sb, "")
        } else {
          matcher.appendReplacement(sb, Matcher.quoteReplacement(token))
        }
      }
      matcher.appendTail(sb)
      return sb.toString()
    }

    fun leadingIndent(line: String): Int {
      var idx = 0
      while (idx < line.length && (line[idx] == ' ' || line[idx] == '\t')) {
        idx++
      }
      return idx
    }

    fun unquoteYamlScalar(raw: String): String {
      val s = raw.trim()
      if (s.length >= 2) {
        if ((s.startsWith("\"") && s.endsWith("\"")) || (s.startsWith("'") && s.endsWith("'"))) {
          return s.substring(1, s.length - 1)
        }
      }
      return s
    }

    fun extractIndentedBlocks(lines: List<String>, headerPattern: Pattern): List<String> {
      val blocks = mutableListOf<String>()
      var i = 0
      while (i < lines.size) {
        val line = lines[i]
        val m = headerPattern.matcher(line)
        if (m.matches()) {
          val baseIndent = leadingIndent(line)
          val blockLines = mutableListOf<String>()
          val inlineSuffix = m.group(1).trim()
          if (inlineSuffix.isNotEmpty()) {
            blockLines.add(inlineSuffix)
          }
          var j = i + 1
          while (j < lines.size) {
            val subLine = lines[j]
            if (subLine.trim().isEmpty()) {
              j++
              continue
            }
            if (leadingIndent(subLine) <= baseIndent) {
              break
            }
            blockLines.add(subLine)
            j++
          }
          blocks.add(blockLines.joinToString("\n"))
          i = j
        } else {
          i++
        }
      }
      return blocks
    }

    fun findMappingChild(
      lines: List<String>,
      keyRegex: Pattern,
    ): Triple<Int, String, List<String>>? {
      val childIndent =
        lines.firstOrNull { it.trim().isNotEmpty() }?.let { leadingIndent(it) } ?: return null
      for (i in lines.indices) {
        val line = lines[i]
        if (line.trim().isEmpty() || leadingIndent(line) != childIndent) {
          continue
        }
        val m = keyRegex.matcher(line.trim())
        if (m.matches()) {
          return Triple(childIndent, m.group(1).trim(), lines.subList(i + 1, lines.size))
        }
      }
      return null
    }

    fun extractPullRequestPaths(wfCode: String): List<String>? {
      val onBlocks =
        extractIndentedBlocks(wfCode.lines(), Pattern.compile("^(?:on|\"on\"|'on')\\s*:(.*)$"))
      if (onBlocks.isEmpty()) {
        return null
      }
      val (onChildIndent, _, afterPrHeader) =
        findMappingChild(
          onBlocks.first().lines(),
          Pattern.compile("^(?:pull_request|\"pull_request\"|'pull_request')\\s*:(.*)$"),
        ) ?: return null
      val prLines = mutableListOf<String>()
      for (sub in afterPrHeader) {
        if (sub.trim().isNotEmpty() && leadingIndent(sub) <= onChildIndent) {
          break
        }
        prLines.add(sub)
      }
      val (prChildIndent, inlineSuffix, afterPathsHeader) =
        findMappingChild(prLines, Pattern.compile("^(?:paths|\"paths\"|'paths')\\s*:(.*)$"))
          ?: return null
      if (inlineSuffix.startsWith("[") && inlineSuffix.endsWith("]")) {
        return inlineSuffix
          .substring(1, inlineSuffix.length - 1)
          .split(",")
          .map { unquoteYamlScalar(it) }
          .filter { it.isNotEmpty() }
      }
      if (inlineSuffix.isNotEmpty()) {
        return emptyList()
      }
      val paths = mutableListOf<String>()
      for (sub in afterPathsHeader) {
        val subTrimmed = sub.trim()
        if (subTrimmed.isEmpty()) {
          continue
        }
        val subIndent = leadingIndent(sub)
        val isSeqItem =
          subTrimmed == "-" || (subTrimmed.startsWith("-") && subTrimmed[1].isWhitespace())
        if (subIndent < prChildIndent || (subIndent == prChildIndent && !isSeqItem)) {
          break
        }
        if (subTrimmed.startsWith("-") && subTrimmed.length > 1 && subTrimmed[1].isWhitespace()) {
          val item = unquoteYamlScalar(subTrimmed.substring(1))
          if (item.isNotEmpty()) {
            paths.add(item)
          }
        }
      }
      return paths
    }

    fun verifyPullRequestPaths(wfName: String, wfCode: String, requiredPaths: List<String>) {
      val prPaths = extractPullRequestPaths(wfCode)
      failIf(prPaths == null, "$wfName must define on.pull_request.paths")
      if (prPaths != null) {
        requiredPaths.forEach { reqPath ->
          failIf(!prPaths.contains(reqPath), "$wfName on.pull_request.paths must include $reqPath")
        }
      }
    }

    fun extractGradlewInvocations(jobBody: String): List<List<String>> {
      val normalized = jobBody.replace(Regex("\\\\\\r?\\n"), " ")
      val gradlewMatcher = Pattern.compile("(?m)\\./gradlew\\b([^\\n]*)").matcher(normalized)
      val invocations = mutableListOf<List<String>>()
      while (gradlewMatcher.find()) {
        val cmdTokens =
          gradlewMatcher.group(1).trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (cmdTokens.isNotEmpty()) {
          invocations.add(cmdTokens)
        }
      }
      return invocations
    }

    fun extractTokens(jobBody: String): List<String> =
      extractGradlewInvocations(jobBody).flatten()

    fun parseWorkflowJobs(wfCode: String): Map<String, List<String>>? {
      val lines = wfCode.lines()
      val jobsLineIdx =
        lines.indexOfFirst { Pattern.compile("^\\s*jobs\\s*:\\s*$").matcher(it).matches() }
      if (jobsLineIdx < 0) {
        return null
      }
      val jobBlocks = linkedMapOf<String, MutableList<String>>()
      var currentJob: String? = null
      var jobIndentLen: Int? = null
      val indentRegex = Pattern.compile("^(\\s*)")
      val firstJobRegex = Pattern.compile("^(\\s+)([A-Za-z0-9_-]+)\\s*:\\s*$")
      val jobHeaderRegex = Pattern.compile("^\\s+([A-Za-z0-9_-]+)\\s*:\\s*$")
      for (i in (jobsLineIdx + 1) until lines.size) {
        val line = lines[i]
        if (line.trim().isEmpty()) {
          currentJob?.let { jobBlocks.getOrPut(it) { mutableListOf() }.add(line) }
          continue
        }
        val indentMatcher = indentRegex.matcher(line)
        val indentLen = if (indentMatcher.find()) indentMatcher.group(1).length else 0
        if (indentLen == 0) {
          break
        }
        if (jobIndentLen == null) {
          val firstJobMatcher = firstJobRegex.matcher(line)
          if (firstJobMatcher.matches()) {
            jobIndentLen = firstJobMatcher.group(1).length
            currentJob = firstJobMatcher.group(2)
            jobBlocks.getOrPut(currentJob) { mutableListOf() }
            continue
          }
        } else if (indentLen == jobIndentLen) {
          val jobHeaderMatcher = jobHeaderRegex.matcher(line)
          if (jobHeaderMatcher.matches()) {
            currentJob = jobHeaderMatcher.group(1)
            jobBlocks.getOrPut(currentJob) { mutableListOf() }
            continue
          }
        }
        currentJob?.let { jobBlocks.getOrPut(it) { mutableListOf() }.add(line) }
      }
      return jobBlocks
    }

    fun runsUnittestDiscoverOnScripts(body: String): Boolean {
      val normalized = body.replace(Regex("\\\\\\r?\\n"), " ")
      return normalized.lines().any { line ->
        val trimmed = line.trim()
        trimmed.contains("unittest discover") &&
          Pattern.compile("(?:^|\\s)-s\\s+[\"']?scripts[\"']?(?:\\s|$)").matcher(trimmed).find() &&
          Pattern.compile("(?:^|\\s)-p\\s+[\"']?test_\\*\\.py[\"']?(?:\\s|$)")
            .matcher(trimmed)
            .find()
      }
    }

    fun verifyDokkaRunsScriptTest(body: String, scriptRel: String) {
      failIf(
        !runsUnittestDiscoverOnScripts(body) && !body.contains(scriptRel),
        ".github/workflows/build.yml job dokka-and-gates must invoke '$scriptRel' or python3 -m unittest discover -s scripts -p 'test_*.py'",
      )
    }

    fun verifyLeastPrivilegePermissions(wfName: String, wfCode: String) {
      val lines = wfCode.lines()
      val jobsIdx =
        lines.indexOfFirst { Pattern.compile("^\\s*jobs\\s*:\\s*$").matcher(it).matches() }
      val topLevelLines = if (jobsIdx >= 0) lines.subList(0, jobsIdx) else lines
      val topLevelPermPattern = Pattern.compile("^permissions\\s*:(.*)$")
      val topLevelPermBlocks = extractIndentedBlocks(topLevelLines, topLevelPermPattern)
      val trailingTopPermBlocks =
        if (jobsIdx >= 0) {
          extractIndentedBlocks(lines.subList(jobsIdx + 1, lines.size), topLevelPermPattern)
        } else {
          emptyList()
        }
      failIf(
        trailingTopPermBlocks.isNotEmpty(),
        "$wfName must declare top-level permissions: before jobs:",
      )
      failIf(
        topLevelPermBlocks.isEmpty(),
        "$wfName must declare an explicit top-level permissions: block (before jobs:) with contents: read",
      )
      failIf(
        topLevelPermBlocks.size > 1,
        "$wfName must declare only one top-level permissions: block",
      )
      topLevelPermBlocks.firstOrNull()?.let { topPermBody ->
        val hasContentsRead =
          Pattern.compile("(?m)(?:^|[{\\s,])contents\\s*:\\s*[\"']?read[\"']?(?:\\s|,|\\}|$)")
            .matcher(topPermBody)
            .find()
        failIf(
          !hasContentsRead,
          "$wfName top-level permissions: block must grant contents: read",
        )
      }

      failIf(
        Pattern.compile("\\b(?:write-all|read-all)\\b").matcher(wfCode).find(),
        "$wfName must not grant broad permissions (write-all or read-all)",
      )
      val allPermBlocks =
        extractIndentedBlocks(lines, Pattern.compile("^\\s*permissions\\s*:(.*)$"))
      allPermBlocks.forEach { permBody ->
        failIf(
          Pattern.compile(":\\s*[\"']?write\\b").matcher(permBody).find(),
          "$wfName must not grant write permissions in permissions: block",
        )
      }
    }

    listOf(
        ".github/workflows/build.yml",
        ".github/workflows/publish-manual.yml",
        ".github/workflows/android-device-tests.yml",
        ".github/workflows/benchmarks-kmp.yml",
        ".github/workflows/kmp-parity.yml",
      )
      .forEach { wfRel ->
        val wfFile = File(hygieneRootDir, wfRel)
        if (wfFile.isFile && wfFile.length() > 0L) {
          verifyLeastPrivilegePermissions(
            wfRel,
            stripYamlComments(wfFile.readText(StandardCharsets.UTF_8)),
          )
        }
      }

    val buildWorkflowFile = File(hygieneRootDir, ".github/workflows/build.yml")
    val publishWorkflowFile = File(hygieneRootDir, ".github/workflows/publish-manual.yml")
    failIf(!buildWorkflowFile.isFile, "Missing .github/workflows/build.yml")
    failIf(!publishWorkflowFile.isFile, "Missing .github/workflows/publish-manual.yml")

    fun verifyJava21Only(wfName: String, wfCode: String): Int {
      val jvMatcher = Pattern.compile("(?m)\\bjava-version\\s*:\\s*([^\\n]+)").matcher(wfCode)
      val versions = mutableListOf<String>()
      while (jvMatcher.find()) {
        var rawVal = jvMatcher.group(1).trim()
        if (
          (rawVal.startsWith("\"") && rawVal.endsWith("\"")) ||
            (rawVal.startsWith("'") && rawVal.endsWith("'"))
        ) {
          rawVal = rawVal.substring(1, rawVal.length - 1)
        }
        versions.add(rawVal)
      }
      failIf(versions.isEmpty(), "$wfName must configure java-version: \"21\"")
      versions.forEach { v ->
        failIf(v == "17", "$wfName must not pin obsolete java-version 17")
        failIf(v != "21", "$wfName must pin java-version \"21\", found \"$v\"")
      }
      return versions.size
    }

    if (publishWorkflowFile.isFile) {
      val publishCode = stripYamlComments(publishWorkflowFile.readText(StandardCharsets.UTF_8))
      verifyJava21Only(".github/workflows/publish-manual.yml", publishCode)
    }

    var buildLintSamplesTokens: List<String>? = null
    var buildLintSamplesBody: String? = null
    var dokkaAndGatesTokens: List<String>? = null
    var dokkaAndGatesBody: String? = null
    if (buildWorkflowFile.isFile) {
      val rawBuildWorkflow = buildWorkflowFile.readText(StandardCharsets.UTF_8)
      listOf(legacyGlideProjDouble, legacyGlideProjSingle, legacyGlideTaskPrefix).forEach {
        forbidden ->
        failIf(
          rawBuildWorkflow.contains(forbidden),
          ".github/workflows/build.yml must not reference retired legacy module token $forbidden",
        )
      }
      val buildCode = stripYamlComments(rawBuildWorkflow)
      val totalJavaVersions = verifyJava21Only(".github/workflows/build.yml", buildCode)
      failIf(
        totalJavaVersions < 7,
        ".github/workflows/build.yml must pin java-version \"21\" across all 7 jobs",
      )

      val buildLines = buildCode.lines()
      val jobsLineIdx = buildLines.indexOfFirst { Pattern.compile("^\\s*jobs\\s*:\\s*$").matcher(it).matches() }
      failIf(jobsLineIdx < 0, ".github/workflows/build.yml must define jobs:")

      fun hasBoundedGradleJvmArgs(yamlSlice: String): Boolean {
        val jvmArgsMatcher =
          Pattern.compile("(?m)^\\s*ORG_GRADLE_JVMARGS\\s*:\\s*([^\\n]+)").matcher(yamlSlice)
        if (!jvmArgsMatcher.find()) {
          return false
        }
        var rawArgs = jvmArgsMatcher.group(1).trim()
        if (
          (rawArgs.startsWith("\"") && rawArgs.endsWith("\"")) ||
            (rawArgs.startsWith("'") && rawArgs.endsWith("'"))
        ) {
          rawArgs = rawArgs.substring(1, rawArgs.length - 1)
        }
        return rawArgs.contains("-Xmx2560M") && rawArgs.contains("-XX:MaxMetaspaceSize=768M")
      }

      if (jobsLineIdx >= 0) {
        val topLevelSlice = buildLines.subList(0, jobsLineIdx).joinToString("\n")
        val topLevelJvmArgs = hasBoundedGradleJvmArgs(topLevelSlice)

        val jobBlocks = parseWorkflowJobs(buildCode).orEmpty()

        val requiredJobs =
          listOf(
            "build-lint-samples",
            "dokka-and-gates",
            "unit-tests-core",
            "unit-tests-integrations",
            "api-abi-check",
            "linux-kmp",
            "apple-kmp",
          )
        requiredJobs.forEach { jobName ->
          failIf(
            !jobBlocks.containsKey(jobName),
            ".github/workflows/build.yml missing required job: $jobName",
          )
          jobBlocks[jobName]?.let { linesList ->
            val jobBody = linesList.joinToString("\n")
            failIf(
              !jobBody.contains("actions/checkout@v7"),
              "build.yml job $jobName must use actions/checkout@v7",
            )
            failIf(
              !jobBody.contains("actions/setup-java@v6"),
              "build.yml job $jobName must use actions/setup-java@v6",
            )
            failIf(
              !jobBody.contains("gradle/actions/setup-gradle@v6"),
              "build.yml job $jobName must use gradle/actions/setup-gradle@v6",
            )
            failIf(
              !Pattern.compile("(?m)\\bdistribution\\s*:\\s*[\"']?zulu[\"']?\\s*$")
                .matcher(jobBody)
                .find(),
              "build.yml job $jobName must set distribution: \"zulu\"",
            )
            verifyJava21Only("build.yml job $jobName", jobBody)
            failIf(
              !topLevelJvmArgs && !hasBoundedGradleJvmArgs(jobBody),
              "build.yml job $jobName must inherit or define ORG_GRADLE_JVMARGS with -Xmx2560M -XX:MaxMetaspaceSize=768M",
            )
          }
        }

        val normalizedBuildCode = buildCode.replace(Regex("\\\\\\r?\\n"), " ")
        val coreSuites =
          listOf(
            ":library:testDebugUnitTest",
            ":library:test:testDebugUnitTest",
            ":compat-java-test:testDebugUnitTest",
            ":third_party:disklrucache:testDebugUnitTest",
            ":third_party:gif_decoder:testDebugUnitTest",
            ":annotation:ksp:test:testDebugUnitTest",
            ":annotation:ksp:integrationtest:testDebugUnitTest",
          )
        val integrationSuites =
          listOf(
            ":integration:avif:testDebugUnitTest",
            ":integration:compose:testDebugUnitTest",
            ":integration:ktx:testDebugUnitTest",
            ":integration:cronet:testDebugUnitTest",
            ":integration:gifencoder:testDebugUnitTest",
            ":integration:concurrent:testDebugUnitTest",
            ":integration:okhttp:testDebugUnitTest",
            ":integration:okhttp3:testDebugUnitTest",
            ":integration:recyclerview:testDebugUnitTest",
            ":integration:volley:testDebugUnitTest",
            ":integration:sqljournaldiskcache:testDebugUnitTest",
          )
        val allSuiteTasks = coreSuites + integrationSuites

        allSuiteTasks.forEach { suite ->
          val excludePattern =
            Pattern.compile(
              "(?:-x|--exclude-task)\\s+[\"']?" + Pattern.quote(suite) + "[\"']?(?=\\s|$)"
            )
          failIf(
            excludePattern.matcher(normalizedBuildCode).find(),
            ".github/workflows/build.yml must not exclude $suite",
          )
        }

        failIf(
          normalizedBuildCode.contains(":library:pmd:violations") ||
            normalizedBuildCode.contains(":library:pmd:pmd") ||
            normalizedBuildCode.contains(":library:violations"),
          ".github/workflows/build.yml must not invoke deleted :library:pmd:pmd or violations tasks",
        )

        jobBlocks["build-lint-samples"]?.let { linesList ->
          val body = linesList.joinToString("\n")
          buildLintSamplesBody = body
          val tokens = extractTokens(body)
          buildLintSamplesTokens = tokens
          listOf(
              "build",
              ":samples:flickr:build",
              ":samples:giphy:build",
              ":samples:contacturi:build",
              ":samples:gallery:build",
              ":samples:imgur:build",
              ":samples:svg:build",
              ":instrumentation:assembleAndroidTest",
              ":integration:compose:assembleAndroidTest",
              ":benchmark:assembleAndroidTest",
              "verifyBuildHygiene",
              "verifyR8ConsumerRules",
              "checkstyle",
              ":library:pmd",
              "detekt",
              "ktfmtCheck",
              "lint",
            )
            .forEach { reqTask ->
              failIf(
                !tokens.contains(reqTask),
                "build.yml job build-lint-samples must invoke $reqTask",
              )
            }
          var excludesUnqualifiedTests = false
          for (idx in 0 until (tokens.size - 1)) {
            if (
              (tokens[idx] == "-x" || tokens[idx] == "--exclude-task") &&
                tokens[idx + 1] == "testDebugUnitTest"
            ) {
              excludesUnqualifiedTests = true
            }
          }
          failIf(
            !excludesUnqualifiedTests,
            "build.yml job build-lint-samples must pass -x testDebugUnitTest",
          )
          failIf(
            tokens.contains("violations"),
            "build.yml job build-lint-samples must not invoke obsolete violations task",
          )
        }

        jobBlocks["dokka-and-gates"]?.let { linesList ->
          val body = linesList.joinToString("\n")
          dokkaAndGatesBody = body
          val tokens = extractTokens(body)
          dokkaAndGatesTokens = tokens
          failIf(
            !Pattern.compile("(?m)\\bruns-on\\s*:\\s*[\"']?ubuntu-latest[\"']?\\s*$")
              .matcher(body)
              .find(),
            "build.yml job dokka-and-gates must run on ubuntu-latest",
          )
          failIf(
            !body.contains("./gradlew --stop"),
            "build.yml job dokka-and-gates must run ./gradlew --stop between heavy phases",
          )
          failIf(
            !tokens.contains("--configuration-cache"),
            "build.yml job dokka-and-gates must pass --configuration-cache",
          )
        }

        jobBlocks["unit-tests-core"]?.let { linesList ->
          val tokens = extractTokens(linesList.joinToString("\n"))
          failIf(
            tokens.contains("-x") || tokens.contains("--exclude-task"),
            "build.yml job unit-tests-core must not exclude tasks",
          )
          coreSuites.forEach { suite ->
            failIf(
              !tokens.contains(suite),
              "build.yml job unit-tests-core must invoke $suite",
            )
          }
        }

        jobBlocks["unit-tests-integrations"]?.let { linesList ->
          val tokens = extractTokens(linesList.joinToString("\n"))
          failIf(
            tokens.contains("-x") || tokens.contains("--exclude-task"),
            "build.yml job unit-tests-integrations must not exclude tasks",
          )
          integrationSuites.forEach { suite ->
            failIf(
              !tokens.contains(suite),
              "build.yml job unit-tests-integrations must invoke $suite",
            )
          }
        }

        jobBlocks["api-abi-check"]?.let { linesList ->
          val tokens = extractTokens(linesList.joinToString("\n"))
          failIf(
            tokens.contains("-x") || tokens.contains("--exclude-task"),
            "build.yml job api-abi-check must not exclude tasks",
          )
          listOf(
              "checkApi",
              "japicmpCheck",
              ":glide-core:checkAbi",
              ":glide-ktor:checkAbi",
              ":glide-compose:checkAbi",
              ":glide-compose-resources:checkAbi",
              "--configuration-cache",
            )
            .forEach { reqTask ->
              failIf(
                !tokens.contains(reqTask),
                "build.yml job api-abi-check must invoke $reqTask",
              )
            }
        }

        jobBlocks["linux-kmp"]?.let { linesList ->
          val body = linesList.joinToString("\n")
          val tokens = extractTokens(body)
          failIf(
            !Pattern.compile("(?m)\\bruns-on\\s*:\\s*[\"']?ubuntu-latest[\"']?\\s*$")
              .matcher(body)
              .find(),
            "build.yml job linux-kmp must run on ubuntu-latest",
          )
          failIf(
            !Pattern.compile("(?m)\\bCHROME_BIN\\s*:\\s*[\"']?/usr/bin/google-chrome[\"']?\\s*$")
              .matcher(body)
              .find(),
            "build.yml job linux-kmp must configure CHROME_BIN: /usr/bin/google-chrome",
          )
          failIf(
            !body.contains("./gradlew --stop"),
            "build.yml job linux-kmp must run ./gradlew --stop between phases",
          )
          failIf(
            tokens.contains(":glide-compose-resources:wasmJsBrowserTest"),
            "build.yml job linux-kmp must not invoke :glide-compose-resources:wasmJsBrowserTest alongside -PenableWasmBrowserTest=true",
          )
          listOf(
              ":glide-core:jvmTest",
              ":glide-core:testAndroidHostTest",
              ":glide-core:wasmJsNodeTest",
              ":glide-core:checkAbi",
              ":glide-core:dokkaGeneratePublicationHtml",
              ":glide-ktor:jvmTest",
              ":glide-ktor:testAndroidHostTest",
              ":glide-ktor:wasmJsNodeTest",
              ":glide-ktor:checkAbi",
              ":glide-ktor:dokkaGeneratePublicationHtml",
              ":glide-compose:jvmTest",
              ":glide-compose:testAndroidHostTest",
              ":glide-compose:wasmJsNodeTest",
              ":glide-compose:wasmJsBrowserTest",
              "-PenableWasmBrowserTest=true",
              ":glide-compose:verifyKmpClasspath",
              ":glide-compose:verifyGlideComposeClasspathIsolation",
              ":glide-compose:verifyComposeStability",
              ":glide-compose:checkAbi",
              ":glide-compose:dokkaGeneratePublicationHtml",
              ":glide-compose-resources:jvmTest",
              ":glide-compose-resources:testAndroidHostTest",
              ":glide-compose-resources:wasmJsNodeTest",
              ":glide-compose-resources:checkAbi",
              ":glide-compose-resources:dokkaGeneratePublicationHtml",
              ":samples:kmp-gallery:shared:jvmTest",
              ":samples:kmp-gallery:shared:testAndroidHostTest",
              ":samples:kmp-gallery:shared:wasmJsBrowserTest",
              ":samples:kmp-gallery:shared:verifyKmpClasspath",
              ":samples:kmp-gallery:androidApp:verifyKmpClasspath",
              ":samples:kmp-gallery:androidApp:assembleDebug",
              ":samples:kmp-gallery:androidApp:assembleBenchmark",
              ":samples:kmp-gallery:androidApp:assembleRelease",
              ":samples:kmp-gallery:wasmJsApp:verifyKmpClasspath",
              ":samples:kmp-gallery:wasmJsApp:wasmJsBrowserTest",
              ":samples:kmp-gallery:wasmJsApp:wasmJsBrowserDistribution",
              ":samples:kmp-flickr:androidApp:testDebugUnitTest",
              ":samples:kmp-svg:shared:jvmTest",
              ":samples:kmp-svg:shared:testAndroidHostTest",
              ":samples:kmp-svg:shared:verifyKmpClasspath",
              ":samples:kmp-svg:androidApp:verifyKmpClasspath",
              ":samples:kmp-svg:androidApp:testDebugUnitTest",
              "--configuration-cache",
            )
            .forEach { reqTask ->
              failIf(
                !tokens.contains(reqTask),
                "build.yml job linux-kmp must invoke $reqTask",
              )
            }
        }

        jobBlocks["apple-kmp"]?.let { linesList ->
          val body = linesList.joinToString("\n")
          val tokens = extractTokens(body)
          failIf(
            !Pattern.compile("(?m)\\bruns-on\\s*:\\s*[\"']?macos-15[\"']?\\s*$")
              .matcher(body)
              .find(),
            "build.yml job apple-kmp must run on macos-15",
          )
          failIf(
            !body.contains("actions/cache@v6") || !body.contains("~/.konan"),
            "build.yml job apple-kmp must cache ~/.konan with actions/cache@v6",
          )
          failIf(
            !body.contains("./gradlew --stop"),
            "build.yml job apple-kmp must run ./gradlew --stop between phases",
          )
          listOf(
              ":glide-core:iosSimulatorArm64Test",
              ":glide-core:macosArm64Test",
              ":glide-core:compileKotlinIosArm64",
              ":glide-core:linkReleaseFrameworkIosArm64",
              ":glide-core:checkAbi",
              ":glide-ktor:iosSimulatorArm64Test",
              ":glide-ktor:macosArm64Test",
              ":glide-ktor:compileKotlinIosArm64",
              ":glide-ktor:checkAbi",
              ":glide-compose:iosSimulatorArm64Test",
              ":glide-compose:macosArm64Test",
              ":glide-compose:compileKotlinIosArm64",
              ":glide-compose:checkAbi",
              ":glide-compose-resources:iosSimulatorArm64Test",
              ":glide-compose-resources:macosArm64Test",
              ":glide-compose-resources:compileKotlinIosArm64",
              ":glide-compose-resources:checkAbi",
              ":samples:kmp-gallery:shared:compileKotlinIosArm64",
              ":samples:kmp-gallery:shared:linkDebugFrameworkIosSimulatorArm64",
              ":samples:kmp-gallery:shared:linkReleaseFrameworkIosArm64",
              ":glide-parity-tests:macosArm64Test",
              ":glide-parity-tests:compileKotlinIosArm64",
              ":glide-parity-tests:compileTestKotlinIosArm64",
              "--configuration-cache",
            )
            .forEach { reqTask ->
              failIf(
                !tokens.contains(reqTask),
                "build.yml job apple-kmp must invoke $reqTask",
              )
            }
          listOf(
              "./scripts/measure_footprint.sh",
              "--ios-xcframework glide-core/build/bin/iosArm64/releaseFramework",
              "--ios-kmp-gallery-xcframework samples/kmp-gallery/shared/build/bin/iosArm64/releaseFramework",
              "--check",
            )
            .forEach { reqToken ->
              failIf(
                !body.contains(reqToken),
                "build.yml job apple-kmp must invoke iOS framework footprint gate token: $reqToken",
              )
            }
        }
      }
    }

    // 9. library/test/build.gradle.kts
    val libTestBuildFile = File(hygieneRootDir, "library/test/build.gradle.kts")
    failIf(!libTestBuildFile.isFile, "Missing library/test/build.gradle.kts")
    if (libTestBuildFile.isFile) {
      val libTestRaw = libTestBuildFile.readText(StandardCharsets.UTF_8)
      failIf(
        libTestRaw.contains("MaxPermSize"),
        "library/test/build.gradle.kts must not contain obsolete MaxPermSize",
      )
      val libTestCode = stripComments(libTestRaw)
      failIf(
        !Pattern.compile("\\bid\\(\\s*\"glide\\.android\\.library\"\\s*\\)").matcher(libTestCode).find(),
        "library/test/build.gradle.kts must apply id(\"glide.android.library\")",
      )
      failIf(
        libTestCode.contains(rootExtraPattern) ||
          Pattern.compile("\\b" + afterEvaluatePattern + "\\b").matcher(libTestCode).find(),
        "library/test/build.gradle.kts must not use $rootExtraPattern or $afterEvaluatePattern",
      )
      failIf(
        // Allow ktfmt's line break after '=' when maxParallelForks exceeds 100 columns.
        !Pattern.compile(
            "maxParallelForks\\s*=[ \\t]*(?:\\n[ \\t]*)?[^\\n;{}]*GITHUB_ACTIONS[^\\n;]*1\\b"
          )
          .matcher(libTestCode)
          .find(),
        "library/test/build.gradle.kts must gate maxParallelForks to 1 on GITHUB_ACTIONS",
      )
      failIf(
        libTestCode.contains(sysGetenvGhaPattern),
        "library/test/build.gradle.kts must use providers.environmentVariable(\"GITHUB_ACTIONS\") instead of $sysGetenvGhaPattern",
      )
    }

    // 10. Robolectric properties across all 8 Robolectric modules
    val robolectricModules =
      listOf(
        "library",
        "library/test",
        "compat-java-test",
        "integration/compose",
        "integration/concurrent",
        "integration/cronet",
        "integration/ktx",
        "integration/sqljournaldiskcache",
      )
    robolectricModules.forEach { mod ->
      val propFile = File(hygieneRootDir, "$mod/src/test/resources/robolectric.properties")
      failIf(!propFile.isFile, "Missing $mod/src/test/resources/robolectric.properties")
      if (propFile.isFile) {
        val rawPropText = propFile.readText(StandardCharsets.UTF_8)
        failIf(
          rawPropText.contains("4.11.1"),
          "$mod/src/test/resources/robolectric.properties must not reference stale Robolectric 4.11.1",
        )
        val rProps = Properties()
        propFile.reader(StandardCharsets.UTF_8).use { rProps.load(it) }
        val sdkStr = rProps.getProperty("sdk")?.trim()
        failIf(
          sdkStr == null || sdkStr.isEmpty(),
          "$mod/src/test/resources/robolectric.properties missing sdk=",
        )
        if (!sdkStr.isNullOrEmpty()) {
          val sdkVal = sdkStr.toIntOrNull()
          if (sdkVal == null) {
            errors.add("$mod/src/test/resources/robolectric.properties has non-integer sdk=$sdkStr")
          } else {
            failIf(
              sdkVal < 1 || sdkVal > 36,
              "$mod/src/test/resources/robolectric.properties sdk=$sdkVal must be in 1..36",
            )
            if (mod == "compat-java-test") {
              failIf(
                sdkVal != 34,
                "$mod/src/test/resources/robolectric.properties must set sdk=34",
              )
            }
          }
        }
        if (mod == "library" || mod == "library/test" || mod == "compat-java-test") {
          val gMode = rProps.getProperty("graphicsMode")?.trim()
          failIf(
            gMode != "NATIVE",
            "$mod/src/test/resources/robolectric.properties must set graphicsMode=NATIVE",
          )
        }
      }
    }

    // 11. KSP compile-testing modules must remain enabled
    listOf(
        "annotation/ksp/test/build.gradle.kts",
        "annotation/ksp/integrationtest/build.gradle.kts",
      )
      .forEach { kspTestBuildPath ->
        val kspTestBuildFile = File(hygieneRootDir, kspTestBuildPath)
        failIf(!kspTestBuildFile.isFile, "Missing $kspTestBuildPath")
        if (kspTestBuildFile.isFile) {
          val kspTestCode = stripComments(kspTestBuildFile.readText(StandardCharsets.UTF_8))
          failIf(
            Pattern.compile("\\benabled\\s*=\\s*false\\b").matcher(kspTestCode).find(),
            "$kspTestBuildPath must not disable test tasks with enabled = false",
          )
        }
      }

    // 12. Integration module cleanup, namespaces, XML validity, and Kotlin target alignment (#27)
    val okhttp4LintFile = File(hygieneRootDir, "integration/okhttp4/lint.xml")
    failIf(!okhttp4LintFile.isFile, "Missing integration/okhttp4/lint.xml")
    if (okhttp4LintFile.isFile) {
      try {
        val dbf = DocumentBuilderFactory.newInstance()
        dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        val doc = okhttp4LintFile.inputStream().use { dbf.newDocumentBuilder().parse(it) }
        failIf(
          doc.documentElement?.tagName != "lint",
          "integration/okhttp4/lint.xml root element must be <lint>",
        )
      } catch (e: Exception) {
        errors.add("integration/okhttp4/lint.xml is not valid XML: ${e.message}")
      }
    }

    val expectedOkhttpNamespaces =
      mapOf(
        "integration/okhttp/build.gradle.kts" to "com.bumptech.glide.integration.okhttp",
        "integration/okhttp3/build.gradle.kts" to "com.bumptech.glide.integration.okhttp3",
        "integration/okhttp4/build.gradle.kts" to "com.bumptech.glide.integration.okhttp4",
      )
    val observedOkhttpNamespaces = mutableSetOf<String>()
    expectedOkhttpNamespaces.forEach { (path, expectedNs) ->
      val f = File(hygieneRootDir, path)
      failIf(!f.isFile, "Missing $path")
      if (f.isFile) {
        val code = stripComments(f.readText(StandardCharsets.UTF_8))
        val m = Pattern.compile("(?m)^\\s*namespace\\s*=\\s*\"([^\"]+)\"").matcher(code)
        val foundNs = mutableListOf<String>()
        while (m.find()) {
          foundNs.add(m.group(1))
        }
        failIf(
          foundNs.size != 1 || foundNs[0] != expectedNs,
          "$path must configure namespace = \"$expectedNs\", found $foundNs",
        )
        observedOkhttpNamespaces.addAll(foundNs)
      }
    }
    failIf(
      observedOkhttpNamespaces.size != 3,
      "OkHttp integration namespaces must all be distinct, found: $observedOkhttpNamespaces",
    )

    val okhttp4PkgDir =
      File(
        hygieneRootDir,
        "integration/okhttp4/src/main/java/com/bumptech/glide/integration/okhttp3",
      )
    failIf(
      !okhttp4PkgDir.isDirectory,
      "Missing integration/okhttp4/src/main/java/com/bumptech/glide/integration/okhttp3 directory",
    )
    if (okhttp4PkgDir.isDirectory) {
      val okhttp4JavaFiles =
        okhttp4PkgDir.listFiles()?.filter { it.isFile && it.name.endsWith(".java") } ?: emptyList()
      failIf(
        okhttp4JavaFiles.isEmpty(),
        "No Java sources found in integration/okhttp4/src/main/java/com/bumptech/glide/integration/okhttp3",
      )
      okhttp4JavaFiles.forEach { jf ->
        val javaCode = stripComments(jf.readText(StandardCharsets.UTF_8))
        failIf(
          !Pattern.compile("(?m)^\\s*package\\s+com\\.bumptech\\.glide\\.integration\\.okhttp3\\s*;")
            .matcher(javaCode)
            .find(),
          "${jf.name} in integration/okhttp4 must preserve package com.bumptech.glide.integration.okhttp3;",
        )
      }
    }

    val okhttp4BuildFile = File(hygieneRootDir, "integration/okhttp4/build.gradle.kts")
    if (okhttp4BuildFile.isFile) {
      val okhttp4Code = stripComments(okhttp4BuildFile.readText(StandardCharsets.UTF_8))
      failIf(
        !Pattern.compile("\\bid\\(\\s*\"glide\\.android\\.library\"\\s*\\)").matcher(okhttp4Code).find(),
        "integration/okhttp4/build.gradle.kts must apply id(\"glide.android.library\")",
      )
      failIf(
        okhttp4Code.contains("okhttp.min.sdk.version"),
        "integration/okhttp4/build.gradle.kts must not reference okhttp.min.sdk.version",
      )
      failIf(
        Pattern.compile("\\bminSdk\\s*=\\s*21\\b").matcher(okhttp4Code).find(),
        "integration/okhttp4/build.gradle.kts must not hardcode minSdk = 21",
      )
    }

    if (tomlFile.isFile) {
      val tomlTextNoComments =
        tomlFile.readText(StandardCharsets.UTF_8).lines().joinToString("\n") { line ->
          line.replaceFirst(Regex("(?m)#.*$"), "")
        }
      failIf(
        tomlTextNoComments.contains("okhttp-min-sdk-version"),
        "gradle/libs.versions.toml must not contain orphaned okhttp-min-sdk-version",
      )
    }

    val composeBuildFile = File(hygieneRootDir, "integration/compose/build.gradle.kts")
    failIf(!composeBuildFile.isFile, "Missing integration/compose/build.gradle.kts")
    if (composeBuildFile.isFile) {
      val composeCode = stripComments(composeBuildFile.readText(StandardCharsets.UTF_8))
      val pluginsBounds = findBlockBounds(composeCode, Pattern.compile("\\bplugins\\s*\\{"))
      failIf(
        pluginsBounds == null,
        "integration/compose/build.gradle.kts must declare a plugins {} block",
      )
      if (pluginsBounds != null) {
        val pluginsBody = composeCode.substring(pluginsBounds[1] + 1, pluginsBounds[2])
        failIf(
          !Pattern.compile("\\bid\\(\\s*\"glide\\.android\\.library\"\\s*\\)").matcher(pluginsBody).find(),
          "integration/compose/build.gradle.kts must apply id(\"glide.android.library\") inside plugins {}",
        )
        failIf(
          !Pattern.compile("\\bid\\(\\s*\"org\\.jetbrains\\.kotlin\\.plugin\\.compose\"\\s*\\)")
            .matcher(pluginsBody)
            .find(),
          "integration/compose/build.gradle.kts must apply id(\"org.jetbrains.kotlin.plugin.compose\") inside plugins {}",
        )
      }
      failIf(
        Pattern.compile("\\bapply\\s*\\(\\s*plugin\\s*=").matcher(composeCode).find(),
        "integration/compose/build.gradle.kts must not apply plugins via apply(plugin = ...)",
      )
      failIf(
        !Pattern.compile("\\bapi\\(\\s*project\\(\\s*\":library\"\\s*\\)\\s*\\)").matcher(composeCode).find(),
        "integration/compose/build.gradle.kts must expose api(project(\":library\"))",
      )
      failIf(
        Pattern.compile("\\bimplementation\\(\\s*project\\(\\s*\":library\"\\s*\\)\\s*\\)").matcher(composeCode).find(),
        "integration/compose/build.gradle.kts must not use implementation(project(\":library\"))",
      )
      failIf(
        composeCode.contains(":integration:recyclerview"),
        "integration/compose/build.gradle.kts must not depend on :integration:recyclerview",
      )
      failIf(
        composeCode.contains("core.ktx") ||
          composeCode.contains("androidx-core") ||
          composeCode.contains("androidx.core"),
        "integration/compose/build.gradle.kts must not depend on androidx.core / core-ktx",
      )
      failIf(
        Pattern.compile("\\bminSdk\\s*=\\s*23\\b").matcher(composeCode).find(),
        "integration/compose/build.gradle.kts must not hardcode minSdk = 23",
      )
    }

    val preloadKtFile =
      File(
        hygieneRootDir,
        "integration/compose/src/main/java/com/bumptech/glide/integration/compose/Preload.kt",
      )
    failIf(!preloadKtFile.isFile, "Missing integration/compose/.../Preload.kt")
    if (preloadKtFile.isFile) {
      val preloadText = preloadKtFile.readText(StandardCharsets.UTF_8)
      failIf(
        preloadText.contains("[com.bumptech.glide.integration.recyclerview.RecyclerViewPreloader]"),
        "Preload.kt must not link [com.bumptech.glide.integration.recyclerview.RecyclerViewPreloader]",
      )
      failIf(
        !preloadText.contains("`RecyclerViewPreloader`"),
        "Preload.kt must reference backticked `RecyclerViewPreloader`",
      )
    }

    val ktxBuildFile = File(hygieneRootDir, "integration/ktx/build.gradle.kts")
    failIf(!ktxBuildFile.isFile, "Missing integration/ktx/build.gradle.kts")
    if (ktxBuildFile.isFile) {
      val ktxCode = stripComments(ktxBuildFile.readText(StandardCharsets.UTF_8))
      failIf(
        !Pattern.compile("\\bid\\(\\s*\"glide\\.android\\.library\"\\s*\\)").matcher(ktxCode).find(),
        "integration/ktx/build.gradle.kts must apply id(\"glide.android.library\")",
      )
      failIf(
        !Pattern.compile("\\bapi\\(\\s*libs\\.coroutines\\.core\\s*\\)").matcher(ktxCode).find(),
        "integration/ktx/build.gradle.kts must expose api(libs.coroutines.core)",
      )
      failIf(
        Pattern.compile("\\bimplementation\\(\\s*libs\\.coroutines\\.core\\s*\\)").matcher(ktxCode).find(),
        "integration/ktx/build.gradle.kts must not use implementation(libs.coroutines.core)",
      )
      failIf(
        ktxCode.contains("core.ktx") ||
          ktxCode.contains("androidx-core") ||
          ktxCode.contains("androidx.core"),
        "integration/ktx/build.gradle.kts must not depend on androidx.core / core-ktx",
      )
      failIf(
        !Pattern.compile("(?m)^\\s*import\\s+org\\.jetbrains\\.kotlin\\.gradle\\.dsl\\.JvmTarget\\b")
          .matcher(ktxCode)
          .find(),
        "integration/ktx/build.gradle.kts must import org.jetbrains.kotlin.gradle.dsl.JvmTarget",
      )
      val ktxKotlinBounds = findBlockBounds(ktxCode, Pattern.compile("\\bkotlin\\s*\\{"))
      failIf(
        ktxKotlinBounds == null,
        "integration/ktx/build.gradle.kts must configure kotlin { compilerOptions { ... } }",
      )
      if (ktxKotlinBounds != null) {
        val ktxKotlinBody = ktxCode.substring(ktxKotlinBounds[1] + 1, ktxKotlinBounds[2])
        val compOptBounds =
          findBlockBounds(ktxKotlinBody, Pattern.compile("\\bcompilerOptions\\s*\\{"))
        failIf(
          compOptBounds == null,
          "integration/ktx/build.gradle.kts kotlin {} block must configure compilerOptions {}",
        )
        if (compOptBounds != null) {
          val compOptBody = ktxKotlinBody.substring(compOptBounds[1] + 1, compOptBounds[2])
          failIf(
            !Pattern.compile("\\bjvmTarget\\.set\\(\\s*JvmTarget\\.JVM_1_8\\s*\\)")
              .matcher(compOptBody)
              .find(),
            "integration/ktx/build.gradle.kts compilerOptions must set jvmTarget.set(JvmTarget.JVM_1_8)",
          )
        }
      }
    }

    val avifBuildFile = File(hygieneRootDir, "integration/avif/build.gradle.kts")
    failIf(!avifBuildFile.isFile, "Missing integration/avif/build.gradle.kts")
    if (avifBuildFile.isFile) {
      val avifCode = stripComments(avifBuildFile.readText(StandardCharsets.UTF_8))
      failIf(
        avifCode.contains("guava"),
        "integration/avif/build.gradle.kts must not depend on guava",
      )
      failIf(
        !Pattern.compile("\\bimplementation\\(\\s*libs\\.androidx\\.annotation\\s*\\)").matcher(avifCode).find(),
        "integration/avif/build.gradle.kts must declare implementation(libs.androidx.annotation)",
      )
    }

    val avifSrcPath = File(hygieneRootDir, "integration/avif/src").toPath()
    failIf(!Files.isDirectory(avifSrcPath), "Missing integration/avif/src directory")
    if (Files.isDirectory(avifSrcPath)) {
      val avifJavaFiles = mutableListOf<Path>()
      Files.walkFileTree(
        avifSrcPath,
        object : SimpleFileVisitor<Path>() {
          override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
            if (file.fileName.toString().endsWith(".java")) {
              avifJavaFiles.add(file)
            }
            return FileVisitResult.CONTINUE
          }
        },
      )
      failIf(avifJavaFiles.isEmpty(), "No Java sources found in integration/avif/src")
      val nullableCheckFiles =
        setOf("AvifByteBufferBitmapDecoder.java", "AvifStreamBitmapDecoder.java")
      val seenNullableCheckFiles = mutableSetOf<String>()
      avifJavaFiles.forEach { javaPath ->
        val rel = rootPath.relativize(javaPath).toString().replace('\\', '/')
        val javaCode = stripComments(Files.readString(javaPath))
        failIf(
          javaCode.contains("javax.annotation"),
          "$rel must not reference javax.annotation",
        )
        val fileName = javaPath.fileName.toString()
        if (nullableCheckFiles.contains(fileName)) {
          seenNullableCheckFiles.add(fileName)
          failIf(
            !Pattern.compile("(?m)^\\s*import\\s+androidx\\.annotation\\.Nullable\\s*;")
              .matcher(javaCode)
              .find(),
            "$rel must import androidx.annotation.Nullable",
          )
        }
      }
      failIf(
        seenNullableCheckFiles.size != nullableCheckFiles.size,
        "Missing expected AVIF decoder files in integration/avif/src: ${nullableCheckFiles - seenNullableCheckFiles}",
      )
    }

    // 13. API / ABI compatibility checks (Metalava + japicmp via glide.api.compat)
    val abiCompatScript = File(hygieneRootDir, "scripts/abi-compat.gradle.kts")
    failIf(
      abiCompatScript.exists(),
      "Legacy scripts/abi-compat.gradle.kts must be deleted (replaced by glide.api.compat)",
    )
    val apiCompatPluginFile = File(conventionDir, "src/main/kotlin/glide.api.compat.gradle.kts")
    if (apiCompatPluginFile.isFile) {
      val apiCompatCode = stripComments(apiCompatPluginFile.readText(StandardCharsets.UTF_8))
      failIf(
        apiCompatCode.contains("binary-compatibility-validator"),
        "glide.api.compat.gradle.kts must not reference standalone binary-compatibility-validator",
      )
    }

    listOf(
        "library/api/current.txt",
        "annotation/api/current.txt",
        "integration/ktx/api/current.txt",
        "integration/compose/api/current.txt",
      )
      .forEach { apiFileRel ->
        val apiFile = File(hygieneRootDir, apiFileRel)
        failIf(
          !apiFile.isFile || apiFile.length() == 0L,
          "Missing or empty Metalava signature file: $apiFileRel",
        )
      }

    listOf(
        "integration/compose/api/compose.api",
        "integration/ktx/api/ktx.api",
      )
      .forEach { staleApiRel ->
        val staleApiFile = File(hygieneRootDir, staleApiRel)
        failIf(
          staleApiFile.exists(),
          "Stale BCV signature file must be removed: $staleApiRel",
        )
      }

    // 14. R8 consumer rules, minified samples, verifyR8ConsumerRules task, and :compat-java-test (#38)
    val libRulesFile = File(hygieneRootDir, "library/proguard-rules.txt")
    failIf(
      !libRulesFile.isFile || libRulesFile.length() == 0L,
      "Missing or empty library/proguard-rules.txt",
    )
    if (libRulesFile.isFile) {
      val rulesText = libRulesFile.readText(StandardCharsets.UTF_8)
      failIf(
        !Pattern.compile("(?s)-keep\\s+public\\s+class\\s+\\*\\s+implements\\s+com\\.bumptech\\.glide\\.module\\.GlideModule\\s*\\{[^}]*<init>\\(\\);[^}]*\\}")
          .matcher(rulesText)
          .find(),
        "library/proguard-rules.txt must keep GlideModule implementations with <init>();",
      )
      failIf(
        !Pattern.compile("(?s)-keep\\s+class\\s+com\\.bumptech\\.glide\\.GeneratedAppGlideModuleImpl\\s*\\{[^}]*public\\s+<init>\\(android\\.content\\.Context\\);[^}]*\\}")
          .matcher(rulesText)
          .find(),
        "library/proguard-rules.txt must keep com.bumptech.glide.GeneratedAppGlideModuleImpl { public <init>(android.content.Context); }",
      )
      failIf(
        !Pattern.compile("(?s)-keep\\s+class\\s+com\\.bumptech\\.glide\\.load\\.data\\.ParcelFileDescriptorRewinder[$]InternalRewinder\\s*\\{[^}]*\\*\\*\\*\\s+rewind\\(\\);[^}]*\\}")
          .matcher(rulesText)
          .find(),
        "library/proguard-rules.txt must keep ParcelFileDescriptorRewinder\$InternalRewinder { *** rewind(); }",
      )
    }

    if (settingsFile.isFile) {
      val settingsCode = stripComments(settingsFile.readText(StandardCharsets.UTF_8))
      failIf(
        !Pattern.compile("\\binclude\\(\\s*\":compat-java-test\"\\s*\\)").matcher(settingsCode).find(),
        "settings.gradle.kts must include(\":compat-java-test\")",
      )
    }

    if (rootBuildWithoutVerify != null) {
      val rootBuildCode = stripComments(rootBuildWithoutVerify!!)
      failIf(
        !Pattern.compile("tasks\\.register\\(\\s*\"verifyR8ConsumerRules\"\\s*\\)")
          .matcher(rootBuildCode)
          .find(),
        "build.gradle.kts must register verifyR8ConsumerRules outside verifyBuildHygiene",
      )
      failIf(
        !rootBuildCode.contains("\":samples:gallery:assembleRelease\"") ||
          !rootBuildCode.contains("\":samples:flickr:assembleRelease\""),
        "verifyR8ConsumerRules in build.gradle.kts must depend on :samples:gallery:assembleRelease and :samples:flickr:assembleRelease",
      )
    }

    if (rootBuildWithoutVerify != null) {
      val rootBuildCode = stripComments(rootBuildWithoutVerify!!)
      failIf(
        rootBuildCode.contains("\":compat-java-test\""),
        "Root build.gradle.kts must not include :compat-java-test in ABI checks",
      )
    }

    val compatBuildFile = File(hygieneRootDir, "compat-java-test/build.gradle.kts")
    failIf(!compatBuildFile.isFile, "Missing compat-java-test/build.gradle.kts")
    if (compatBuildFile.isFile) {
      val compatRaw = compatBuildFile.readText(StandardCharsets.UTF_8)
      val compatCode = stripComments(compatRaw)
      failIf(
        !Pattern.compile("\\bid\\(\\s*\"glide\\.android\\.library\"\\s*\\)").matcher(compatCode).find(),
        "compat-java-test/build.gradle.kts must apply id(\"glide.android.library\")",
      )
      failIf(
        !Pattern.compile("\\benableKtfmt\\.set\\(\\s*false\\s*\\)").matcher(compatCode).find(),
        "compat-java-test/build.gradle.kts must disable ktfmt via glideBase",
      )
      failIf(
        compatCode.contains("glide.dokka") || compatCode.contains("glide.maven.publish"),
        "compat-java-test/build.gradle.kts must not apply glide.dokka or glide.maven.publish",
      )
      failIf(
        compatCode.contains("VERSION_11") ||
          compatCode.contains("VERSION_17") ||
          compatCode.contains("VERSION_21") ||
          compatCode.contains("jetbrains.kotlin") ||
          compatCode.contains("kotlin-stdlib") ||
          compatCode.contains("com.google.devtools.ksp") ||
          compatCode.contains("upload.gradle") ||
          compatCode.contains(rootExtraPattern),
        "compat-java-test/build.gradle.kts must be pure Java 8 with zero Kotlin plugins/deps, no $rootExtraPattern, and no upload.gradle.kts",
      )
      failIf(
        compatCode.contains(sysGetenvGhaPattern),
        "compat-java-test/build.gradle.kts must use providers.environmentVariable(\"GITHUB_ACTIONS\") instead of $sysGetenvGhaPattern",
      )
    }

    val compatSrcDir = File(hygieneRootDir, "compat-java-test/src")
    failIf(!compatSrcDir.isDirectory, "Missing compat-java-test/src directory")
    if (compatSrcDir.isDirectory) {
      val compatKtFiles = mutableListOf<String>()
      val compatMainJavaFiles = mutableListOf<String>()
      val compatTestJavaFiles = mutableListOf<String>()
      Files.walkFileTree(
        compatSrcDir.toPath(),
        object : SimpleFileVisitor<Path>() {
          override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
            val name = file.fileName.toString()
            val rel = compatSrcDir.toPath().relativize(file).toString().replace('\\', '/')
            if (name.endsWith(".kt") || name.endsWith(".kts")) {
              compatKtFiles.add(rel)
            } else if (name.endsWith(".java")) {
              if (rel.startsWith("main/java/")) {
                compatMainJavaFiles.add(rel)
              } else if (rel.startsWith("test/java/")) {
                compatTestJavaFiles.add(rel)
              }
            }
            return FileVisitResult.CONTINUE
          }
        },
      )
      failIf(
        compatKtFiles.isNotEmpty(),
        "compat-java-test/src must contain zero Kotlin files, found: $compatKtFiles",
      )
      failIf(
        compatMainJavaFiles.isEmpty(),
        "compat-java-test/src/main/java must contain Java consumer sources",
      )
      failIf(
        compatTestJavaFiles.isEmpty(),
        "compat-java-test/src/test/java must contain Java unit tests",
      )
    }

    listOf("samples/gallery", "samples/flickr").forEach { sampleDir ->
      val sampleBuild = File(hygieneRootDir, "$sampleDir/build.gradle.kts")
      failIf(!sampleBuild.isFile, "Missing $sampleDir/build.gradle.kts")
      if (sampleBuild.isFile) {
        val sampleCode = stripComments(sampleBuild.readText(StandardCharsets.UTF_8))
        failIf(
          !Pattern.compile("\\bisMinifyEnabled\\s*=\\s*true\\b").matcher(sampleCode).find(),
          "$sampleDir/build.gradle.kts must set isMinifyEnabled = true for release",
        )
        failIf(
          !Pattern.compile("\\bisShrinkResources\\s*=\\s*true\\b").matcher(sampleCode).find(),
          "$sampleDir/build.gradle.kts must set isShrinkResources = true for release",
        )
      }
      val samplePro = File(hygieneRootDir, "$sampleDir/proguard-rules.pro")
      failIf(!samplePro.isFile, "Missing $sampleDir/proguard-rules.pro")
      if (samplePro.isFile) {
        val sampleProText = samplePro.readText(StandardCharsets.UTF_8)
        failIf(
          sampleProText.contains("-dontwarn com.bumptech.glide"),
          "$sampleDir/proguard-rules.pro must not suppress com.bumptech.glide warnings",
        )
      }
    }

    // 15. KMP readiness metrics plugin, baseline, and CI integration (#41)
    val kmpBaselineFile = File(hygieneRootDir, "kmp-baseline.json")
    failIf(
      !kmpBaselineFile.isFile || kmpBaselineFile.length() == 0L,
      "Missing or empty kmp-baseline.json",
    )
    if (kmpBaselineFile.isFile && kmpBaselineFile.length() > 0L) {
      try {
        val parsedEl: JsonElement = JsonParser.parseString(kmpBaselineFile.readText(StandardCharsets.UTF_8))
        failIf(!parsedEl.isJsonObject, "kmp-baseline.json root must be a JSON object")
        if (parsedEl.isJsonObject) {
          val parsedBaseline = parsedEl.asJsonObject
          failIf(
            parsedBaseline.numOrNull("schemaVersion")?.toInt() != 1,
            "kmp-baseline.json must set schemaVersion == 1",
          )
          failIf(
            parsedBaseline.strOrNull("glideVersion").isNullOrBlank(),
            "kmp-baseline.json must set non-empty glideVersion",
          )
          failIf(
            parsedBaseline.strOrNull("baselineCommit").isNullOrBlank(),
            "kmp-baseline.json must set non-empty baselineCommit",
          )
          failIf(
            parsedBaseline.objOrNull("kmpModules") == null,
            "kmp-baseline.json must contain kmpModules object",
          )
          val modulesObj = parsedBaseline.objOrNull("modules")
          failIf(modulesObj == null, "kmp-baseline.json must contain modules object")
          if (modulesObj != null) {
            listOf(
                ":library",
                ":library:test",
                ":third_party:disklrucache",
                ":third_party:gif_decoder",
                ":annotation",
                ":integration:compose",
                ":integration:ktx",
              )
              .forEach { reqMod ->
                failIf(
                  modulesObj.objOrNull(reqMod) == null,
                  "kmp-baseline.json modules missing required entry: $reqMod",
                )
              }
          }
        }
      } catch (e: Exception) {
        errors.add("Failed to parse kmp-baseline.json: ${e.message}")
      }
    }

    listOf(
        "build-logic/settings.gradle.kts",
        "build-logic/kmp-metrics/build.gradle.kts",
        "build-logic/convention/build.gradle.kts",
      )
      .forEach { blPath ->
        val blFile = File(hygieneRootDir, blPath)
        failIf(
          !blFile.isFile || blFile.length() == 0L,
          "Missing or empty build-logic file: $blPath",
        )
      }

    if (settingsFile.isFile) {
      val settingsCode = stripComments(settingsFile.readText(StandardCharsets.UTF_8))
      failIf(
        !Pattern.compile("\\bincludeBuild\\(\\s*\"build-logic\"\\s*\\)").matcher(settingsCode).find(),
        "settings.gradle.kts must includeBuild(\"build-logic\")",
      )
    }

    if (rootBuildWithoutVerify != null) {
      val rootBuildCode = stripComments(rootBuildWithoutVerify!!)
      failIf(
        !Pattern.compile("\\bid\\(\\s*[\"']glide\\.kmp\\.metrics[\"']\\s*\\)")
          .matcher(rootBuildCode)
          .find(),
        "Root build.gradle.kts must apply id(\"glide.kmp.metrics\")",
      )
    }

    buildLintSamplesTokens?.let { tokens ->
      listOf(":kmpMetricsCheck", ":kmp-metrics:test").forEach { reqTask ->
        failIf(
          !tokens.contains(reqTask),
          "build.yml job build-lint-samples must invoke $reqTask",
        )
      }
    }

    dokkaAndGatesTokens?.let { tokens ->
      listOf("-p", "build-logic", ":convention:test").forEach { reqToken ->
        failIf(
          !tokens.contains(reqToken),
          "build.yml job dokka-and-gates must invoke $reqToken",
        )
      }
    }

    dokkaAndGatesBody?.let { body ->
      val invocations = extractGradlewInvocations(body)
      val runsConventionTestInBuildLogic =
        invocations.any { cmdTokens ->
          val hasBuildLogicDir =
            (0 until cmdTokens.size - 1).any { idx ->
              cmdTokens[idx] == "-p" && cmdTokens[idx + 1] == "build-logic"
            }
          val excludesConventionTest =
            (0 until cmdTokens.size - 1).any { idx ->
              (cmdTokens[idx] == "-x" || cmdTokens[idx] == "--exclude-task") &&
                cmdTokens[idx + 1] == ":convention:test"
            }
          hasBuildLogicDir && cmdTokens.contains(":convention:test") && !excludesConventionTest
        }
      failIf(
        !runsConventionTestInBuildLogic,
        "build.yml job dokka-and-gates must run ./gradlew -p build-logic :convention:test",
      )
    }

    // 16. :benchmark-kmp module, baseline-jvm-linux.json, and benchmarks-kmp.yml (#44)
    if (settingsFile.isFile) {
      val settingsCode = stripComments(settingsFile.readText(StandardCharsets.UTF_8))
      failIf(
        !Pattern.compile("\\binclude\\(\\s*\":benchmark-kmp\"\\s*\\)").matcher(settingsCode).find(),
        "settings.gradle.kts must include(\":benchmark-kmp\")",
      )
    }

    if (rootBuildWithoutVerify != null) {
      val rootBuildCode = stripComments(rootBuildWithoutVerify!!)
      failIf(
        rootBuildCode.contains("\":benchmark-kmp\""),
        "Root build.gradle.kts must not include :benchmark-kmp in ABI checks",
      )
    }

    val benchKmpBuildFile = File(hygieneRootDir, "benchmark-kmp/build.gradle.kts")
    failIf(
      !benchKmpBuildFile.isFile || benchKmpBuildFile.length() == 0L,
      "Missing or empty benchmark-kmp/build.gradle.kts",
    )
    if (benchKmpBuildFile.isFile) {
      val benchCode = stripComments(benchKmpBuildFile.readText(StandardCharsets.UTF_8))
      failIf(
        !Pattern.compile("\\bid\\(\\s*\"glide\\.base\"\\s*\\)").matcher(benchCode).find(),
        "benchmark-kmp/build.gradle.kts must apply id(\"glide.base\")",
      )
      failIf(
        benchCode.contains("glide.dokka") || benchCode.contains("glide.maven.publish"),
        "benchmark-kmp/build.gradle.kts must not apply glide.dokka or glide.maven.publish",
      )
      failIf(
        !benchCode.contains("libs.plugins.kotlinx.benchmark"),
        "benchmark-kmp/build.gradle.kts must apply libs.plugins.kotlinx.benchmark",
      )
      failIf(
        !benchCode.contains("verifyBenchmarkRegression"),
        "benchmark-kmp/build.gradle.kts must register verifyBenchmarkRegression",
      )
      failIf(
        !benchCode.contains("\"smoke\"") || !benchCode.contains("\"full\""),
        "benchmark-kmp/build.gradle.kts must configure both smoke and full profiles",
      )
    }

    val benchBaselineFile = File(hygieneRootDir, "benchmark-kmp/baseline-jvm-linux.json")
    failIf(
      !benchBaselineFile.isFile || benchBaselineFile.length() == 0L,
      "Missing or empty benchmark-kmp/baseline-jvm-linux.json",
    )
    if (benchBaselineFile.isFile && benchBaselineFile.length() > 0L) {
      try {
        val parsedEl = JsonParser.parseString(benchBaselineFile.readText(StandardCharsets.UTF_8))
        failIf(
          !parsedEl.isJsonArray || parsedEl.asJsonArray.size() == 0,
          "benchmark-kmp/baseline-jvm-linux.json must be a non-empty JSON array",
        )
        if (parsedEl.isJsonArray && parsedEl.asJsonArray.size() > 0) {
          val seenSuites = mutableSetOf<String>()
          parsedEl.asJsonArray.forEachIndexed { idx, elem ->
            failIf(
              !elem.isJsonObject,
              "benchmark-kmp/baseline-jvm-linux.json entry #$idx must be an object",
            )
            if (elem.isJsonObject) {
              val entry = elem.asJsonObject
              val bName = entry.strOrNull("benchmark")
              failIf(
                bName.isNullOrBlank(),
                "benchmark-kmp/baseline-jvm-linux.json entry #$idx missing benchmark name",
              )
              if (!bName.isNullOrBlank()) {
                seenSuites.add(bName)
              }
              val pm = entry.objOrNull("primaryMetric")
              failIf(
                pm == null || pm.numOrNull("score") == null,
                "benchmark-kmp/baseline-jvm-linux.json '$bName' missing numeric primaryMetric.score",
              )
              val sm = entry.objOrNull("secondaryMetrics")
              val allocMetric =
                sm?.objOrNull("\u00b7gc.alloc.rate.norm") ?: sm?.objOrNull("gc.alloc.rate.norm")
              failIf(
                allocMetric == null || allocMetric.numOrNull("score") == null,
                "benchmark-kmp/baseline-jvm-linux.json '$bName' missing numeric gc.alloc.rate.norm in secondaryMetrics",
              )
            }
          }
          listOf(
              "EngineMemoryHitBenchmark",
              "LruCacheBenchmark",
              "LruArrayPoolBenchmark",
              "SafeKeyGeneratorBenchmark",
              "DiskLruCacheBenchmark",
              "GifDecoderBenchmark",
            )
            .forEach { reqSuite ->
              failIf(
                seenSuites.none { it.contains(".$reqSuite.") },
                "benchmark-kmp/baseline-jvm-linux.json missing benchmark suite: $reqSuite",
              )
            }
        }
      } catch (e: Exception) {
        errors.add("Failed to parse benchmark-kmp/baseline-jvm-linux.json: ${e.message}")
      }
    }

    val benchWorkflowFile = File(hygieneRootDir, ".github/workflows/benchmarks-kmp.yml")
    failIf(
      !benchWorkflowFile.isFile || benchWorkflowFile.length() == 0L,
      "Missing or empty .github/workflows/benchmarks-kmp.yml",
    )
    if (benchWorkflowFile.isFile) {
      val benchWorkflowText = benchWorkflowFile.readText(StandardCharsets.UTF_8)
      val benchWfCode = stripYamlComments(benchWorkflowText)
      failIf(
        !benchWfCode.contains("pull_request:") ||
          !benchWfCode.contains("schedule:") ||
          !benchWfCode.contains("workflow_dispatch:"),
        ".github/workflows/benchmarks-kmp.yml must trigger on pull_request, schedule, and workflow_dispatch",
      )
      verifyPullRequestPaths(
        ".github/workflows/benchmarks-kmp.yml",
        benchWfCode,
        listOf(
          "library/**",
          "third_party/**",
          "annotation/**",
          "benchmark-kmp/**",
          "gradle/**",
          ".github/workflows/benchmarks-kmp.yml",
          "glide-core/**",
          "glide-compose/**",
          "glide-ktor/**",
          "build-logic/**",
          "exifsamples/**",
        ),
      )
      failIf(
        !benchWorkflowText.contains("java-version: \"21\"") ||
          !benchWorkflowText.contains("distribution: \"zulu\""),
        ".github/workflows/benchmarks-kmp.yml must use Zulu JDK 21",
      )
      failIf(
        !benchWorkflowText.contains("-Xmx2560M") ||
          !benchWorkflowText.contains("-XX:MaxMetaspaceSize=768M"),
        ".github/workflows/benchmarks-kmp.yml must configure ORG_GRADLE_JVMARGS with -Xmx2560M -XX:MaxMetaspaceSize=768M",
      )
      listOf(
          ":benchmark-kmp:jvmTest",
          ":benchmark-kmp:smokeJvmBenchmark",
          ":benchmark-kmp:fullJvmBenchmark",
          ":benchmark-kmp:verifyBenchmarkRegression",
        )
        .forEach { reqCmd ->
          failIf(
            !benchWorkflowText.contains(reqCmd),
            ".github/workflows/benchmarks-kmp.yml must invoke $reqCmd",
          )
        }
    }

    // 17. Binary footprint & Configuration Cache build velocity gates (#47)
    val measureScriptFile = File(hygieneRootDir, "scripts/measure_footprint.sh")
    failIf(
      !measureScriptFile.isFile || measureScriptFile.length() == 0L,
      "Missing or empty scripts/measure_footprint.sh",
    )
    if (measureScriptFile.isFile) {
      failIf(
        !Files.isExecutable(measureScriptFile.toPath()),
        "scripts/measure_footprint.sh must be executable",
      )
      val measureText = measureScriptFile.readText(StandardCharsets.UTF_8)
      listOf(
          "apkanalyzer",
          "dex",
          "references",
          "packages",
          "com.bumptech.glide",
          "kotlin",
          "kotlinx",
          "okio",
          "iosArm64Xcframework",
          "wasmJsBundle",
          "diffuse",
          "GITHUB_STEP_SUMMARY",
          "102400",
          "256000",
          "307200",
          "8388608",
          "512000",
        )
        .forEach { reqToken ->
          failIf(
            !measureText.contains(reqToken),
            "scripts/measure_footprint.sh must include $reqToken",
          )
        }
    }

    val ccScriptFile = File(hygieneRootDir, "scripts/verify_config_cache.sh")
    failIf(
      !ccScriptFile.isFile || ccScriptFile.length() == 0L,
      "Missing or empty scripts/verify_config_cache.sh",
    )
    if (ccScriptFile.isFile) {
      failIf(
        !Files.isExecutable(ccScriptFile.toPath()),
        "scripts/verify_config_cache.sh must be executable",
      )
      val ccText = ccScriptFile.readText(StandardCharsets.UTF_8)
      listOf(
          "--configuration-cache",
          "Reusing configuration cache.",
          "Configuration cache entry stored.",
          "configuration-cache",
          "buildVelocity",
          "15.0",
          "requiredHitRatePercent",
          "--enforce-timing",
        )
        .forEach { reqToken ->
          failIf(
            !ccText.contains(reqToken),
            "scripts/verify_config_cache.sh must include $reqToken",
          )
        }
    }

    val footprintTestFile = File(hygieneRootDir, "scripts/test_measure_footprint.py")
    failIf(
      !footprintTestFile.isFile || footprintTestFile.length() == 0L,
      "Missing or empty scripts/test_measure_footprint.py",
    )
    if (footprintTestFile.isFile) {
      failIf(
        !Files.isExecutable(footprintTestFile.toPath()),
        "scripts/test_measure_footprint.py must be executable",
      )
    }

    val footprintBaselineFile = File(hygieneRootDir, "footprint-baseline.json")
    failIf(
      !footprintBaselineFile.isFile || footprintBaselineFile.length() == 0L,
      "Missing or empty footprint-baseline.json",
    )
    if (footprintBaselineFile.isFile && footprintBaselineFile.length() > 0L) {
      try {
        val parsedEl = JsonParser.parseString(footprintBaselineFile.readText(StandardCharsets.UTF_8))
        failIf(!parsedEl.isJsonObject, "footprint-baseline.json root must be a JSON object")
        if (parsedEl.isJsonObject) {
          val parsedFootprint = parsedEl.asJsonObject
          failIf(
            parsedFootprint.numOrNull("schemaVersion")?.toInt() != 1,
            "footprint-baseline.json must set schemaVersion == 1",
          )
          failIf(
            parsedFootprint.strOrNull("glideVersion").isNullOrBlank(),
            "footprint-baseline.json must set non-empty glideVersion",
          )
          failIf(
            parsedFootprint.strOrNull("baselineCommit").isNullOrBlank(),
            "footprint-baseline.json must set non-empty baselineCommit",
          )

          val fpSamples = parsedFootprint.objOrNull("samples")
          failIf(fpSamples == null, "footprint-baseline.json must contain samples object")
          if (fpSamples != null) {
            listOf("gallery", "flickr").forEach { sName ->
              val sObj = fpSamples.objOrNull(sName)
              failIf(sObj == null, "footprint-baseline.json samples missing '$sName'")
              if (sObj != null) {
                listOf("apkSizeBytes", "totalDexSizeBytes", "dexMethodCount", "glideDexSizeBytes")
                  .forEach { k ->
                    val n = sObj.numOrNull(k)?.toLong()
                    failIf(
                      n == null || n <= 0L,
                      "footprint-baseline.json samples.$sName.$k must be > 0",
                    )
                  }
                val kmpSize = sObj.numOrNull("kotlinKmpRuntimeDexSizeBytes")?.toLong()
                failIf(
                  kmpSize == null || kmpSize < 0L,
                  "footprint-baseline.json samples.$sName.kotlinKmpRuntimeDexSizeBytes must be >= 0",
                )
                val bd = sObj.objOrNull("kotlinKmpRuntimeBreakdown")
                failIf(
                  bd == null,
                  "footprint-baseline.json samples.$sName.kotlinKmpRuntimeBreakdown must be an object",
                )
                if (bd != null) {
                  listOf("kotlin", "kotlinx", "okio").forEach { rk ->
                    val rn = bd.numOrNull(rk)?.toLong()
                    failIf(
                      rn == null || rn < 0L,
                      "footprint-baseline.json samples.$sName.kotlinKmpRuntimeBreakdown.$rk must be >= 0",
                    )
                  }
                }
              }
            }
          }

          val fpThresholds = parsedFootprint.objOrNull("thresholds")
          failIf(fpThresholds == null, "footprint-baseline.json must contain thresholds object")
          if (fpThresholds != null) {
            val galleryTh = fpThresholds.objOrNull("gallery")
            val flickrTh = fpThresholds.objOrNull("flickr")
            failIf(
              galleryTh?.numOrNull("maxGlideDexIncreaseBytes")?.toLong() != 102400L,
              "footprint-baseline.json thresholds.gallery.maxGlideDexIncreaseBytes must be 102400",
            )
            failIf(
              galleryTh?.numOrNull("maxGlideDexIncreasePercent")?.toDouble() != 10.0,
              "footprint-baseline.json thresholds.gallery.maxGlideDexIncreasePercent must be 10.0",
            )
            failIf(
              flickrTh?.numOrNull("warnTotalDexIncreaseBytes")?.toLong() != 256000L,
              "footprint-baseline.json thresholds.flickr.warnTotalDexIncreaseBytes must be 256000",
            )
            failIf(
              flickrTh?.numOrNull("maxTotalDexIncreaseBytes")?.toLong() != 307200L,
              "footprint-baseline.json thresholds.flickr.maxTotalDexIncreaseBytes must be 307200",
            )
          }

          val iosHook = parsedFootprint.objOrNull("iosArm64Xcframework")
          failIf(
            iosHook == null ||
              iosHook.boolOrNull("enabled") == null ||
              iosHook.numOrNull("maxStrippedBytes")?.toLong() != 8388608L,
            "footprint-baseline.json iosArm64Xcframework must define enabled boolean and maxStrippedBytes == 8388608",
          )

          val wasmHook = parsedFootprint.objOrNull("wasmJsBundle")
          failIf(
            wasmHook == null ||
              wasmHook.boolOrNull("enabled") == null ||
              wasmHook.numOrNull("targetGzipBytes")?.toLong() != 512000L ||
              wasmHook.numOrNull("maxIncreasePercent")?.toDouble() != 10.0,
            "footprint-baseline.json wasmJsBundle must define enabled boolean, targetGzipBytes == 512000, maxIncreasePercent == 10.0",
          )

          val vel = parsedFootprint.objOrNull("buildVelocity")
          val velTasks = vel?.arrOrNull("tasks")
          val coldSec = vel?.numOrNull("coldBuildSeconds")?.toDouble()
          val warmSec = vel?.numOrNull("warmBuildSeconds")?.toDouble()
          val maxReg = vel?.numOrNull("maxRegressionPercent")?.toDouble()
          val reqHit = vel?.numOrNull("requiredHitRatePercent")?.toInt()
          failIf(
            vel == null ||
              velTasks == null ||
              velTasks.size() == 0 ||
              coldSec == null ||
              coldSec <= 0.0 ||
              warmSec == null ||
              warmSec <= 0.0 ||
              maxReg != 15.0 ||
              reqHit != 100,
            "footprint-baseline.json buildVelocity must define non-empty tasks, positive cold/warm timings, maxRegressionPercent == 15.0, and requiredHitRatePercent == 100",
          )
        }
      } catch (e: Exception) {
        errors.add("Failed to parse footprint-baseline.json: ${e.message}")
      }
    }

    val scriptsDir = File(hygieneRootDir, "scripts")
    val discoveredScriptTests =
      scriptsDir
        .listFiles { file ->
          file.isFile && file.name.startsWith("test_") && file.name.endsWith(".py")
        }
        ?.map { "scripts/${it.name}" }
        ?.sorted()
        .orEmpty()
    failIf(
      !discoveredScriptTests.contains("scripts/test_shell_scripts.py"),
      "Missing scripts/test_shell_scripts.py",
    )
    discoveredScriptTests.forEach { scriptTestRel ->
      val sf = File(hygieneRootDir, scriptTestRel)
      failIf(!sf.isFile || sf.length() == 0L, "Missing or empty $scriptTestRel")
      if (sf.isFile) {
        failIf(!Files.isExecutable(sf.toPath()), "$scriptTestRel must be executable")
      }
    }

    dokkaAndGatesBody?.let { body ->
      verifyDokkaRunsScriptTest(body, "scripts/test_measure_footprint.py")
      discoveredScriptTests.forEach { scriptTestRel ->
        verifyDokkaRunsScriptTest(body, scriptTestRel)
      }
      listOf(
          "scripts/measure_footprint.sh --baseline footprint-baseline.json --check",
          "scripts/verify_config_cache.sh --baseline footprint-baseline.json",
        )
        .forEach { reqCmd ->
          failIf(
            !body.contains(reqCmd),
            ".github/workflows/build.yml job dokka-and-gates must invoke '$reqCmd'",
          )
        }
    }

    // 18. Dokka v2 & typed Maven publishing (P1-4)
    if (tomlFile.isFile) {
      val tomlText = tomlFile.readText(StandardCharsets.UTF_8)
      val dokkaMatcher =
        Pattern.compile("(?m)^\\s*dokka-gradle\\s*=\\s*\"([^\"]+)\"\\s*$").matcher(tomlText)
      if (dokkaMatcher.find()) {
        val dokkaVersion = dokkaMatcher.group(1)
        failIf(
          GradleVersion.version(dokkaVersion) < GradleVersion.version("2.0.0"),
          "dokka-gradle version $dokkaVersion must be >= 2.0.0 (Dokka v2)",
        )
      } else {
        errors.add("gradle/libs.versions.toml missing dokka-gradle version")
      }
      val vanniktechMatcher =
        Pattern.compile("(?m)^\\s*vanniktech\\s*=\\s*\"([^\"]+)\"\\s*$").matcher(tomlText)
      if (vanniktechMatcher.find()) {
        val vanniktechVersion = vanniktechMatcher.group(1)
        failIf(
          GradleVersion.version(vanniktechVersion) < GradleVersion.version("0.37.0"),
          "vanniktech version $vanniktechVersion must be >= 0.37.0",
        )
      } else {
        errors.add("gradle/libs.versions.toml missing vanniktech version")
      }
    }

    failIf(
      File(hygieneRootDir, "scripts/upload.gradle.kts").exists(),
      "Legacy scripts/upload.gradle.kts must be deleted (replaced by glide.maven.publish)",
    )

    val publishPluginFile = File(conventionDir, "src/main/kotlin/glide.maven.publish.gradle.kts")
    if (publishPluginFile.isFile) {
      val publishCode = stripComments(publishPluginFile.readText(StandardCharsets.UTF_8))
      failIf(
        publishCode.contains("withGroovyBuilder"),
        "glide.maven.publish.gradle.kts must not use withGroovyBuilder reflection",
      )
      listOf("KotlinMultiplatform", "AndroidSingleVariantLibrary", "JavaLibrary").forEach { reqType ->
        failIf(
          !publishCode.contains(reqType),
          "glide.maven.publish.gradle.kts must configure typed platform $reqType",
        )
      }
    }

    val dokkaPluginFile = File(conventionDir, "src/main/kotlin/glide.dokka.gradle.kts")
    if (dokkaPluginFile.isFile) {
      val dokkaCode = stripComments(dokkaPluginFile.readText(StandardCharsets.UTF_8))
      failIf(
        dokkaCode.contains("DokkaTaskPartial") || dokkaCode.contains("DokkaMultiModuleTask"),
        "glide.dokka.gradle.kts must not reference legacy Dokka v1 task types",
      )
    }

    val updateJavadocsFile = File(hygieneRootDir, "scripts/update_javadocs.sh")
    if (updateJavadocsFile.isFile) {
      val updateJavadocsText = updateJavadocsFile.readText(StandardCharsets.UTF_8)
      failIf(
        updateJavadocsText.contains("dokkaHtmlMultiModule") ||
          updateJavadocsText.contains("htmlMultiModule"),
        "scripts/update_javadocs.sh must not reference legacy dokkaHtmlMultiModule",
      )
      failIf(
        !updateJavadocsText.contains(":dokkaGeneratePublicationHtml") ||
          !updateJavadocsText.contains("build/dokka/html"),
        "scripts/update_javadocs.sh must invoke :dokkaGeneratePublicationHtml and read build/dokka/html",
      )
    }

    dokkaAndGatesTokens?.let { tokens ->
      failIf(
        !tokens.contains(":dokkaGeneratePublicationHtml"),
        "build.yml job dokka-and-gates must invoke :dokkaGeneratePublicationHtml",
      )
    }

    listOf(
        "library",
        "third_party/gif_decoder",
        "third_party/disklrucache",
        "annotation",
        "annotation/compiler",
        "annotation/ksp",
        "mocks",
        "integration/avif",
        "integration/compose",
        "integration/concurrent",
        "integration/cronet",
        "integration/gifencoder",
        "integration/ktx",
        "integration/okhttp",
        "integration/okhttp3",
        "integration/okhttp4",
        "integration/recyclerview",
        "integration/sqljournaldiskcache",
        "integration/volley",
      )
      .forEach { pubMod ->
        val pubBuildFile = File(hygieneRootDir, "$pubMod/build.gradle.kts")
        failIf(!pubBuildFile.isFile, "Missing published module build file: $pubMod/build.gradle.kts")
        if (pubBuildFile.isFile) {
          val pubCode = stripComments(pubBuildFile.readText(StandardCharsets.UTF_8))
          failIf(
            !Pattern.compile("\\bid\\(\\s*\"glide\\.maven\\.publish\"\\s*\\)").matcher(pubCode).find(),
            "$pubMod/build.gradle.kts must apply id(\"glide.maven.publish\")",
          )
          failIf(
            pubCode.contains("upload.gradle"),
            "$pubMod/build.gradle.kts must not reference deleted scripts/upload.gradle.kts",
          )
        }
      }

    // 19. Android device tests, GMD, BitmapRegressionTester, and instrumentation script (M-4)
    val deviceWorkflowFile = File(hygieneRootDir, ".github/workflows/android-device-tests.yml")
    failIf(
      !deviceWorkflowFile.isFile || deviceWorkflowFile.length() == 0L,
      "Missing or empty .github/workflows/android-device-tests.yml",
    )
    if (deviceWorkflowFile.isFile) {
      val deviceWfCode = stripYamlComments(deviceWorkflowFile.readText(StandardCharsets.UTF_8))
      verifyJava21Only(".github/workflows/android-device-tests.yml", deviceWfCode)
      failIf(
        !Pattern.compile("(?m)\\bdistribution\\s*:\\s*[\"']?zulu[\"']?\\s*$")
          .matcher(deviceWfCode)
          .find(),
        ".github/workflows/android-device-tests.yml must set distribution: \"zulu\"",
      )
      failIf(
        !deviceWfCode.contains("schedule:") || !deviceWfCode.contains("workflow_dispatch:"),
        ".github/workflows/android-device-tests.yml must trigger on schedule and workflow_dispatch",
      )
      failIf(
        !deviceWfCode.contains("-Xmx2560M") || !deviceWfCode.contains("-XX:MaxMetaspaceSize=768M"),
        ".github/workflows/android-device-tests.yml must configure ORG_GRADLE_JVMARGS with -Xmx2560M -XX:MaxMetaspaceSize=768M",
      )
      listOf(
          ":instrumentation:ciNightlyGroupCheck",
          ":integration:compose:ciNightlyGroupCheck",
          ":glide-compose:pixel2Api26Setup",
          ":glide-compose:pixel6Api34Setup",
          ":glide-compose:ciNightlyGroupCheck",
          "glide-compose/build/outputs/androidTest-results/managedDevice/**",
          "glide-compose/build/reports/androidTests/managedDevice/**",
          "android.testoptions.manageddevices.emulator.gpu=swiftshader_indirect",
          "glide_fail_on_missing_golden=true",
        )
        .forEach { reqToken ->
          failIf(
            !deviceWfCode.contains(reqToken),
            ".github/workflows/android-device-tests.yml must include $reqToken",
          )
        }
    }

    val regressionTesterFile =
      File(
        hygieneRootDir,
        "instrumentation/src/androidTest/java/com/bumptech/glide/test/BitmapRegressionTester.java",
      )
    failIf(
      !regressionTesterFile.isFile || regressionTesterFile.length() == 0L,
      "Missing or empty BitmapRegressionTester.java",
    )
    if (regressionTesterFile.isFile) {
      val testerText = regressionTesterFile.readText(StandardCharsets.UTF_8)
      val deprecatedCpuAbi = "Build." + "CPU_ABI"
      failIf(
        testerText.contains(deprecatedCpuAbi),
        "BitmapRegressionTester.java must not use deprecated $deprecatedCpuAbi (use Build.SUPPORTED_ABIS)",
      )
      failIf(
        !testerText.contains("Build.SUPPORTED_ABIS"),
        "BitmapRegressionTester.java must read Build.SUPPORTED_ABIS",
      )
    }

    val runInstrumentationScript = File(hygieneRootDir, "scripts/run_instrumentation_tests.sh")
    failIf(
      !runInstrumentationScript.isFile || runInstrumentationScript.length() == 0L,
      "Missing or empty scripts/run_instrumentation_tests.sh",
    )
    if (runInstrumentationScript.isFile) {
      failIf(
        !Files.isExecutable(runInstrumentationScript.toPath()),
        "scripts/run_instrumentation_tests.sh must be executable",
      )
      val scriptText = runInstrumentationScript.readText(StandardCharsets.UTF_8)
      listOf("Nexus5", "Nexus6", "version=19", "version=22").forEach { obsolete ->
        failIf(
          scriptText.contains(obsolete),
          "scripts/run_instrumentation_tests.sh must not reference obsolete pre-minSdk=23 device token: $obsolete",
        )
      }
      listOf(":integration:compose:assembleDebugAndroidTest", "glide_fail_on_missing_golden=true")
        .forEach { reqToken ->
          failIf(
            !scriptText.contains(reqToken),
            "scripts/run_instrumentation_tests.sh must include $reqToken",
          )
        }
    }

    listOf("instrumentation/build.gradle.kts", "integration/compose/build.gradle.kts").forEach {
      gmdBuildPath ->
      val gmdFile = File(hygieneRootDir, gmdBuildPath)
      failIf(!gmdFile.isFile, "Missing $gmdBuildPath")
      if (gmdFile.isFile) {
        val gmdCode = stripComments(gmdFile.readText(StandardCharsets.UTF_8))
        listOf("localDevices", "pixel2Api26", "pixel6Api34", "ciNightly").forEach { reqToken ->
          failIf(
            !gmdCode.contains(reqToken),
            "$gmdBuildPath must configure GMD $reqToken",
          )
        }
      }
    }

    // 20. Android microbenchmark & macrobenchmark coverage (M-5)
    if (settingsFile.isFile) {
      val settingsCode = stripComments(settingsFile.readText(StandardCharsets.UTF_8))
      failIf(
        !Pattern.compile("\\binclude\\(\\s*\":benchmark-macro\"\\s*\\)").matcher(settingsCode).find(),
        "settings.gradle.kts must include :benchmark-macro",
      )
    }

    val benchmarkMacroBuildFile = File(hygieneRootDir, "benchmark-macro/build.gradle.kts")
    failIf(
      !benchmarkMacroBuildFile.isFile || benchmarkMacroBuildFile.length() == 0L,
      "Missing or empty benchmark-macro/build.gradle.kts",
    )
    if (benchmarkMacroBuildFile.isFile) {
      val macroBuildCode = stripComments(benchmarkMacroBuildFile.readText(StandardCharsets.UTF_8))
      listOf(
          "com.android.test",
          "targetProjectPath = \":samples:gallery\"",
          "android.experimental.self-instrumenting",
          "pixel6Api34",
        )
        .forEach { reqToken ->
          failIf(
            !macroBuildCode.contains(reqToken),
            "benchmark-macro/build.gradle.kts must configure $reqToken",
          )
        }
    }

    listOf(
        "benchmark-macro/src/main/java/com/bumptech/glide/benchmark/macro/GalleryStartupBenchmark.kt",
        "benchmark-macro/src/main/java/com/bumptech/glide/benchmark/macro/GalleryScrollBenchmark.kt",
        "benchmark-macro/benchmark-kpi-thresholds.json",
        "benchmark/src/androidTest/java/com/bumptech/glide/benchmark/BenchmarkMemoryCacheHit.java",
        "benchmark/src/androidTest/java/com/bumptech/glide/benchmark/BenchmarkArrayAndBitmapPool.java",
        "benchmark/src/androidTest/java/com/bumptech/glide/benchmark/BenchmarkGifDecode.java",
        "scripts/verify_android_benchmarks.py",
        "scripts/test_verify_android_benchmarks.py",
      )
      .forEach { reqPath ->
        val f = File(hygieneRootDir, reqPath)
        failIf(!f.isFile || f.length() == 0L, "Missing or empty M-5 deliverable: $reqPath")
      }

    val mediaStoreBenchFile =
      File(
        hygieneRootDir,
        "benchmark/src/androidTest/java/com/bumptech/glide/benchmark/BenchmarkMediaStoreData.java",
      )
    if (mediaStoreBenchFile.isFile) {
      val mediaStoreCode = stripComments(mediaStoreBenchFile.readText(StandardCharsets.UTF_8))
      failIf(
        mediaStoreCode.contains("/media/194"),
        "BenchmarkMediaStoreData.java must not hardcode /media/194 URI",
      )
      failIf(
        mediaStoreCode.contains("ACCESS_MEDIA_LOCATION") &&
          mediaStoreCode.contains("Preconditions.checkState"),
        "BenchmarkMediaStoreData.java must not require ACCESS_MEDIA_LOCATION via Preconditions.checkState",
      )
    }

    val galleryManifestFile = File(hygieneRootDir, "samples/gallery/src/main/AndroidManifest.xml")
    if (galleryManifestFile.isFile) {
      val galleryManifestText = galleryManifestFile.readText(StandardCharsets.UTF_8)
      failIf(
        !galleryManifestText.contains("<profileable") ||
          !galleryManifestText.contains("android:shell=\"true\""),
        "samples/gallery/src/main/AndroidManifest.xml must declare <profileable android:shell=\"true\" .../>",
      )
    }

    if (galleryBuildFile.isFile) {
      val galleryBuildCode = stripComments(galleryBuildFile.readText(StandardCharsets.UTF_8))
      failIf(
        !galleryBuildCode.contains("create(\"benchmark\")") ||
          !galleryBuildCode.contains("isDebuggable = false"),
        "samples/gallery/build.gradle.kts must define benchmark buildType with isDebuggable = false",
      )
    }

    buildLintSamplesTokens?.let { tokens ->
      listOf(":samples:gallery:assembleBenchmark", ":benchmark-macro:assembleBenchmark").forEach {
        reqTask ->
        failIf(
          !tokens.contains(reqTask),
          "build.yml job build-lint-samples must invoke $reqTask",
        )
      }
    }

    dokkaAndGatesBody?.let { body ->
      verifyDokkaRunsScriptTest(body, "scripts/test_verify_android_benchmarks.py")
    }

    // 21. :glide-core Kotlin Multiplatform module scaffold (P2-1)
    if (settingsFile.isFile) {
      val settingsCode = stripComments(settingsFile.readText(StandardCharsets.UTF_8))
      failIf(
        !Pattern.compile("\\binclude\\(\\s*\":glide-core\"\\s*\\)").matcher(settingsCode).find(),
        "settings.gradle.kts must include(\":glide-core\")",
      )
    }

    if (tomlFile.isFile) {
      val tomlText = tomlFile.readText(StandardCharsets.UTF_8)
      failIf(
        !Pattern.compile("(?m)^\\s*okio\\s*=\\s*\"[^\"]+\"\\s*$").matcher(tomlText).find(),
        "gradle/libs.versions.toml must define okio version",
      )
      failIf(
        !tomlText.contains("com.squareup.okio") || !tomlText.contains("okio-fakefilesystem"),
        "gradle/libs.versions.toml must define okio and okio-fakefilesystem libraries",
      )
    }

    if (rootBuildWithoutVerify != null) {
      val rootBuildCode = stripComments(rootBuildWithoutVerify!!)
      failIf(
        !Pattern.compile("\\bdokka\\(\\s*project\\(\\s*\":glide-core\"\\s*\\)\\s*\\)")
          .matcher(rootBuildCode)
          .find(),
        "Root build.gradle.kts must aggregate dokka(project(\":glide-core\"))",
      )
    }

    val glideCoreBuildFile = File(hygieneRootDir, "glide-core/build.gradle.kts")
    failIf(
      !glideCoreBuildFile.isFile || glideCoreBuildFile.length() == 0L,
      "Missing or empty glide-core/build.gradle.kts",
    )
    if (glideCoreBuildFile.isFile) {
      val glideCoreCode = stripComments(glideCoreBuildFile.readText(StandardCharsets.UTF_8))
      listOf(
          "id(\"glide.kmp.library\")",
          "id(\"glide.maven.publish\")",
          "id(\"glide.dokka\")",
          "explicitApi()",
          "abiValidation",
          "namespace = \"com.bumptech.glide.core\"",
          "withHostTest",
          "consumerKeepRules",
          "consumer-proguard-rules.pro",
          "jvm()",
          "iosArm64()",
          "iosSimulatorArm64()",
          "macosArm64()",
          "wasmJs",
          "jvmCommon",
        )
        .forEach { reqToken ->
          failIf(
            !glideCoreCode.contains(reqToken),
            "glide-core/build.gradle.kts must configure $reqToken",
          )
        }
      failIf(
        glideCoreCode.contains("binary-compatibility-validator"),
        "glide-core/build.gradle.kts must not use standalone binary-compatibility-validator",
      )
    }

    val glideCorePropsFile = File(hygieneRootDir, "glide-core/gradle.properties")
    failIf(
      !glideCorePropsFile.isFile || glideCorePropsFile.length() == 0L,
      "Missing or empty glide-core/gradle.properties",
    )
    if (glideCorePropsFile.isFile) {
      val propsText = glideCorePropsFile.readText(StandardCharsets.UTF_8)
      failIf(
        !Pattern.compile("(?m)^\\s*POM_ARTIFACT_ID\\s*=\\s*glide-core\\s*$")
          .matcher(propsText)
          .find(),
        "glide-core/gradle.properties must set POM_ARTIFACT_ID=glide-core",
      )
    }

    val glideCoreConsumerRules = File(hygieneRootDir, "glide-core/consumer-proguard-rules.pro")
    failIf(
      !glideCoreConsumerRules.isFile || glideCoreConsumerRules.length() == 0L,
      "Missing or empty glide-core/consumer-proguard-rules.pro",
    )

    val glideCoreSrcDir = File(hygieneRootDir, "glide-core/src")
    if (glideCoreSrcDir.isDirectory) {
      val forbiddenIdsXml = mutableListOf<String>()
      Files.walkFileTree(
        glideCoreSrcDir.toPath(),
        object : SimpleFileVisitor<Path>() {
          override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
            val rel = glideCoreSrcDir.toPath().relativize(file).toString().replace('\\', '/')
            if (rel.endsWith("/res/values/ids.xml") || rel == "res/values/ids.xml") {
              forbiddenIdsXml.add("glide-core/src/$rel")
            }
            return FileVisitResult.CONTINUE
          }
        },
      )
      failIf(
        forbiddenIdsXml.isNotEmpty(),
        ":glide-core must not define Android res/values/ids.xml (view IDs remain in :library), found: $forbiddenIdsXml",
      )
    }

    listOf(
        "glide-core/api/android/glide-core.api",
        "glide-core/api/jvm/glide-core.api",
        "glide-core/api/glide-core.klib.api",
      )
      .forEach { abiRel ->
        val abiFile = File(hygieneRootDir, abiRel)
        failIf(
          !abiFile.isFile || abiFile.length() == 0L,
          "Missing or empty :glide-core KGP ABI validation dump: $abiRel",
        )
      }

    if (kmpBaselineFile.isFile && kmpBaselineFile.length() > 0L) {
      try {
        val parsedEl = JsonParser.parseString(kmpBaselineFile.readText(StandardCharsets.UTF_8))
        val kmpModsObj = parsedEl.takeIf { it.isJsonObject }?.asJsonObject?.objOrNull("kmpModules")
        failIf(
          kmpModsObj?.objOrNull(":glide-core") == null,
          "kmp-baseline.json kmpModules must record :glide-core",
        )
      } catch (_: Exception) {
        // Parse errors are already reported in section 15.
      }
    }

    // 22. :glide-ktor KMP networking module (P3-1)
    if (settingsFile.isFile) {
      val settingsCode = stripComments(settingsFile.readText(StandardCharsets.UTF_8))
      failIf(
        !Pattern.compile("\\binclude\\(\\s*\":glide-ktor\"\\s*\\)").matcher(settingsCode).find(),
        "settings.gradle.kts must include(\":glide-ktor\")",
      )
    }

    if (tomlFile.isFile) {
      val tomlText = tomlFile.readText(StandardCharsets.UTF_8)
      failIf(
        !Pattern.compile("(?m)^\\s*ktor\\s*=\\s*\"[^\"]+\"\\s*$").matcher(tomlText).find(),
        "gradle/libs.versions.toml must define ktor version",
      )
      failIf(
        !tomlText.contains("ktor-client-core") || !tomlText.contains("ktor-client-mock"),
        "gradle/libs.versions.toml must define ktor-client-core and ktor-client-mock libraries",
      )
    }

    if (rootBuildWithoutVerify != null) {
      val rootBuildCode = stripComments(rootBuildWithoutVerify!!)
      failIf(
        !Pattern.compile("\\bdokka\\(\\s*project\\(\\s*\":glide-ktor\"\\s*\\)\\s*\\)")
          .matcher(rootBuildCode)
          .find(),
        "Root build.gradle.kts must aggregate dokka(project(\":glide-ktor\"))",
      )
    }

    val glideKtorBuildFile = File(hygieneRootDir, "glide-ktor/build.gradle.kts")
    failIf(
      !glideKtorBuildFile.isFile || glideKtorBuildFile.length() == 0L,
      "Missing or empty glide-ktor/build.gradle.kts",
    )
    if (glideKtorBuildFile.isFile) {
      val glideKtorCode = stripComments(glideKtorBuildFile.readText(StandardCharsets.UTF_8))
      listOf(
          "id(\"glide.kmp.library\")",
          "id(\"glide.maven.publish\")",
          "id(\"glide.dokka\")",
          "explicitApi()",
          "abiValidation",
          "namespace = \"com.bumptech.glide.ktor\"",
          "withHostTest",
          "jvm()",
          "iosArm64()",
          "iosSimulatorArm64()",
          "macosArm64()",
          "wasmJs",
          "api(project(\":glide-core\"))",
          "api(libs.ktor.client.core)",
        )
        .forEach { reqToken ->
          failIf(
            !glideKtorCode.contains(reqToken),
            "glide-ktor/build.gradle.kts must configure $reqToken",
          )
        }
      failIf(
        glideKtorCode.contains("binary-compatibility-validator"),
        "glide-ktor/build.gradle.kts must not use standalone binary-compatibility-validator",
      )
      failIf(
        glideKtorCode.contains("project(\":library\")"),
        "glide-ktor/build.gradle.kts must not depend on :library",
      )
      val topLevelLegacyAndroid =
        Pattern.compile("(?m)^android\\s*\\{").matcher(glideKtorCode).find()
      failIf(
        topLevelLegacyAndroid,
        "glide-ktor/build.gradle.kts must not declare a top-level legacy android {} block",
      )
    }

    val glideKtorPropsFile = File(hygieneRootDir, "glide-ktor/gradle.properties")
    failIf(
      !glideKtorPropsFile.isFile || glideKtorPropsFile.length() == 0L,
      "Missing or empty glide-ktor/gradle.properties",
    )
    if (glideKtorPropsFile.isFile) {
      val propsText = glideKtorPropsFile.readText(StandardCharsets.UTF_8)
      failIf(
        !Pattern.compile("(?m)^\\s*POM_ARTIFACT_ID\\s*=\\s*glide-ktor\\s*$")
          .matcher(propsText)
          .find(),
        "glide-ktor/gradle.properties must set POM_ARTIFACT_ID=glide-ktor",
      )
    }

    val glideKtorSrcDir = File(hygieneRootDir, "glide-ktor/src")
    if (glideKtorSrcDir.isDirectory) {
      val forbiddenKtorIdsXml = mutableListOf<String>()
      Files.walkFileTree(
        glideKtorSrcDir.toPath(),
        object : SimpleFileVisitor<Path>() {
          override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
            val rel = glideKtorSrcDir.toPath().relativize(file).toString().replace('\\', '/')
            if (rel.endsWith("/res/values/ids.xml") || rel == "res/values/ids.xml") {
              forbiddenKtorIdsXml.add("glide-ktor/src/$rel")
            }
            return FileVisitResult.CONTINUE
          }
        },
      )
      failIf(
        forbiddenKtorIdsXml.isNotEmpty(),
        ":glide-ktor must not define Android res/values/ids.xml, found: $forbiddenKtorIdsXml",
      )
    }

    listOf(
        "glide-ktor/api/android/glide-ktor.api",
        "glide-ktor/api/jvm/glide-ktor.api",
        "glide-ktor/api/glide-ktor.klib.api",
      )
      .forEach { abiRel ->
        val abiFile = File(hygieneRootDir, abiRel)
        failIf(
          !abiFile.isFile || abiFile.length() == 0L,
          "Missing or empty :glide-ktor KGP ABI validation dump: $abiRel",
        )
      }

    if (kmpBaselineFile.isFile && kmpBaselineFile.length() > 0L) {
      try {
        val parsedEl = JsonParser.parseString(kmpBaselineFile.readText(StandardCharsets.UTF_8))
        val kmpModsObj = parsedEl.takeIf { it.isJsonObject }?.asJsonObject?.objOrNull("kmpModules")
        failIf(
          kmpModsObj?.objOrNull(":glide-ktor") == null,
          "kmp-baseline.json kmpModules must record :glide-ktor",
        )
      } catch (_: Exception) {
        // Parse errors are already reported in section 15.
      }
    }

    // 23. Integration rationalization, OkHttp 4.12 upgrade, deprecations & KMP matrix (P3-2)
    if (tomlFile.isFile) {
      val tomlText = tomlFile.readText(StandardCharsets.UTF_8)
      val okhttp3Matcher =
        Pattern.compile("(?m)^\\s*okhttp3\\s*=\\s*\"([0-9]+)\\.([0-9]+)\\.([0-9]+)[^\"]*\"\\s*$")
          .matcher(tomlText)
      if (!okhttp3Matcher.find()) {
        failIf(true, "gradle/libs.versions.toml must define semantic okhttp3 version >= 4.12.0")
      } else {
        val major = okhttp3Matcher.group(1).toInt()
        val minor = okhttp3Matcher.group(2).toInt()
        val patch = okhttp3Matcher.group(3).toInt()
        val okHttpAtLeast412 =
          major > 4 || (major == 4 && (minor > 12 || (minor == 12 && patch >= 0)))
        failIf(
          !okHttpAtLeast412,
          "gradle/libs.versions.toml okhttp3 version must be >= 4.12.0, found $major.$minor.$patch",
        )
      }
    }

    val okhttp3FetcherTestFile =
      File(
        hygieneRootDir,
        "integration/okhttp3/src/test/java/com/bumptech/glide/integration/okhttp3/OkHttpStreamFetcherTest.java",
      )
    failIf(
      !okhttp3FetcherTestFile.isFile || okhttp3FetcherTestFile.length() == 0L,
      "Missing or empty integration/okhttp3/src/test/java/com/bumptech/glide/integration/okhttp3/OkHttpStreamFetcherTest.java",
    )

    val gallerySampleBuildFile = File(hygieneRootDir, "samples/gallery/build.gradle.kts")
    if (gallerySampleBuildFile.isFile) {
      val gallerySampleCode = stripComments(gallerySampleBuildFile.readText(StandardCharsets.UTF_8))
      failIf(
        gallerySampleCode.contains(":integration:recyclerview"),
        "samples/gallery/build.gradle.kts must not depend on unused :integration:recyclerview",
      )
    }

    val integrationsKmpDoc = File(hygieneRootDir, "docs/integrations-kmp.md")
    failIf(
      !integrationsKmpDoc.isFile || integrationsKmpDoc.length() == 0L,
      "Missing or empty docs/integrations-kmp.md",
    )

    val integrationReadme = File(hygieneRootDir, "integration/README.md")
    failIf(
      !integrationReadme.isFile || integrationReadme.length() == 0L,
      "Missing or empty integration/README.md",
    )
    if (integrationReadme.isFile) {
      val readmeText = integrationReadme.readText(StandardCharsets.UTF_8)
      failIf(
        !readmeText.contains("docs/integrations-kmp.md"),
        "integration/README.md must link to docs/integrations-kmp.md",
      )
    }

    listOf(
        "integration/okhttp4/src/main/java/com/bumptech/glide/integration/okhttp3/OkHttpStreamFetcher.java",
        "integration/okhttp4/src/main/java/com/bumptech/glide/integration/okhttp3/OkHttpUrlLoader.java",
        "integration/okhttp4/src/main/java/com/bumptech/glide/integration/okhttp3/OkHttpLibraryGlideModule.java",
        "integration/okhttp/src/main/java/com/bumptech/glide/integration/okhttp/OkHttpGlideModule.java",
        "integration/okhttp/src/main/java/com/bumptech/glide/integration/okhttp/OkHttpLibraryGlideModule.java",
        "integration/okhttp/src/main/java/com/bumptech/glide/integration/okhttp/OkHttpUrlLoader.java",
        "integration/okhttp/src/main/java/com/bumptech/glide/integration/okhttp/OkHttpStreamFetcher.java",
        "integration/volley/src/main/java/com/bumptech/glide/integration/volley/VolleyGlideModule.java",
        "integration/volley/src/main/java/com/bumptech/glide/integration/volley/VolleyLibraryGlideModule.java",
        "integration/volley/src/main/java/com/bumptech/glide/integration/volley/VolleyUrlLoader.java",
        "integration/volley/src/main/java/com/bumptech/glide/integration/volley/VolleyStreamFetcher.java",
        "integration/gifencoder/src/main/java/com/bumptech/glide/integration/gifencoder/ReEncodingGifResourceEncoder.java",
        "integration/cronet/src/main/java/com/bumptech/glide/integration/cronet/CronetGlideModule.java",
      )
      .forEach { deprecatedRelPath ->
        val deprecatedFile = File(hygieneRootDir, deprecatedRelPath)
        failIf(
          !deprecatedFile.isFile,
          "Missing expected deprecated integration source file: $deprecatedRelPath",
        )
        if (deprecatedFile.isFile) {
          val sourceText = deprecatedFile.readText(StandardCharsets.UTF_8)
          failIf(
            !Pattern.compile("(?m)^\\s*@Deprecated\\b").matcher(sourceText).find(),
            "$deprecatedRelPath must be annotated with @Deprecated",
          )
        }
      }

    // P3-3: Zero split-package files in :integration:ktx under com/bumptech/glide/
    val deletedGlideIntegration =
      File(hygieneRootDir, "integration/ktx/src/main/java/com/bumptech/glide/GlideIntegration.kt")
    failIf(
      deletedGlideIntegration.exists(),
      "Split-package hack integration/ktx/src/main/java/com/bumptech/glide/GlideIntegration.kt must remain deleted",
    )
    val ktxGlidePkgDir = File(hygieneRootDir, "integration/ktx/src/main/java/com/bumptech/glide")
    val ktxAllowedDir = File(ktxGlidePkgDir, "integration/ktx").toPath()
    if (ktxGlidePkgDir.isDirectory) {
      val splitPackageFiles = mutableListOf<String>()
      Files.walkFileTree(
        ktxGlidePkgDir.toPath(),
        object : SimpleFileVisitor<Path>() {
          override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
            if (!file.startsWith(ktxAllowedDir)) {
              splitPackageFiles.add(rootPath.relativize(file).toString().replace('\\', '/'))
            }
            return FileVisitResult.CONTINUE
          }
        },
      )
      failIf(
        splitPackageFiles.isNotEmpty(),
        ":integration:ktx must not contain split-package files outside com.bumptech.glide.integration.ktx, found: $splitPackageFiles",
      )
    }

    // P3-4: Zero accompanist-drawablepainter references; internal GlideDrawablePainter present
    val glideDrawablePainterFile =
      File(
        hygieneRootDir,
        "integration/compose/src/main/java/com/bumptech/glide/integration/compose/GlideDrawablePainter.kt",
      )
    failIf(
      !glideDrawablePainterFile.isFile || glideDrawablePainterFile.length() == 0L,
      "Missing or empty integration/compose/src/main/java/com/bumptech/glide/integration/compose/GlideDrawablePainter.kt",
    )
    if (tomlFile.isFile) {
      val tomlText = tomlFile.readText(StandardCharsets.UTF_8)
      failIf(
        tomlText.contains("accompanist", ignoreCase = true) ||
          tomlText.contains("drawablepainter", ignoreCase = true),
        "gradle/libs.versions.toml must not reference accompanist or drawablepainter",
      )
    }
    if (composeBuildFile.isFile) {
      val composeBuildCode = stripComments(composeBuildFile.readText(StandardCharsets.UTF_8))
      failIf(
        composeBuildCode.contains("accompanist", ignoreCase = true) ||
          composeBuildCode.contains("drawablepainter", ignoreCase = true),
        "integration/compose/build.gradle.kts must not depend on accompanist-drawablepainter",
      )
    }
    val composeSrcDir = File(hygieneRootDir, "integration/compose/src")
    if (composeSrcDir.isDirectory) {
      val accompanistRefs = mutableListOf<String>()
      Files.walkFileTree(
        composeSrcDir.toPath(),
        object : SimpleFileVisitor<Path>() {
          override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
            val fileName = file.fileName.toString()
            if (fileName.endsWith(".kt") || fileName.endsWith(".java")) {
              val text = file.toFile().readText(StandardCharsets.UTF_8)
              if (text.contains("com.google.accompanist", ignoreCase = true)) {
                accompanistRefs.add(rootPath.relativize(file).toString().replace('\\', '/'))
              }
            }
            return FileVisitResult.CONTINUE
          }
        },
      )
      failIf(
        accompanistRefs.isNotEmpty(),
        "integration/compose/src must not reference com.google.accompanist, found in: $accompanistRefs",
      )
    }

    // 24. :glide-compose pure-KMP Compose Multiplatform module (P3-5)
    if (settingsFile.isFile) {
      val settingsCode = stripComments(settingsFile.readText(StandardCharsets.UTF_8))
      failIf(
        !Pattern.compile("\\binclude\\(\\s*\":glide-compose\"\\s*\\)").matcher(settingsCode).find(),
        "settings.gradle.kts must include(\":glide-compose\")",
      )
    }

    if (tomlFile.isFile) {
      val tomlText = tomlFile.readText(StandardCharsets.UTF_8)
      failIf(
        !Pattern.compile("(?m)^\\s*compose-multiplatform\\s*=\\s*\"[^\"]+\"\\s*$")
          .matcher(tomlText)
          .find(),
        "gradle/libs.versions.toml must define compose-multiplatform version",
      )
      listOf(
          "compose-mp-runtime",
          "compose-mp-foundation",
          "compose-mp-ui",
          "compose-mp-animation-core",
        )
        .forEach { alias ->
          failIf(
            !tomlText.contains(alias),
            "gradle/libs.versions.toml must define $alias library",
          )
        }
    }

    if (rootBuildWithoutVerify != null) {
      val rootBuildCode = stripComments(rootBuildWithoutVerify!!)
      failIf(
        !Pattern.compile("\\bdokka\\(\\s*project\\(\\s*\":glide-compose\"\\s*\\)\\s*\\)")
          .matcher(rootBuildCode)
          .find(),
        "Root build.gradle.kts must aggregate dokka(project(\":glide-compose\"))",
      )
    }

    val glideComposeBuildFile = File(hygieneRootDir, "glide-compose/build.gradle.kts")
    failIf(
      !glideComposeBuildFile.isFile || glideComposeBuildFile.length() == 0L,
      "Missing or empty glide-compose/build.gradle.kts",
    )
    if (glideComposeBuildFile.isFile) {
      val glideComposeCode = stripComments(glideComposeBuildFile.readText(StandardCharsets.UTF_8))
      listOf(
          "id(\"glide.kmp.library\")",
          "id(\"org.jetbrains.kotlin.plugin.compose\")",
          "id(\"glide.maven.publish\")",
          "id(\"glide.dokka\")",
          "explicitApi()",
          "abiValidation",
          "JvmTarget.JVM_11",
          "namespace = \"com.bumptech.glide.compose\"",
          "withHostTest",
          "jvm",
          "iosArm64()",
          "iosSimulatorArm64()",
          "macosArm64()",
          "wasmJs",
          "api(project(\":glide-core\"))",
          "verifyKmpClasspath",
        )
        .forEach { reqToken ->
          failIf(
            !glideComposeCode.contains(reqToken),
            "glide-compose/build.gradle.kts must configure $reqToken",
          )
        }
      failIf(
        glideComposeCode.contains("binary-compatibility-validator"),
        "glide-compose/build.gradle.kts must not use standalone binary-compatibility-validator",
      )
      listOf(
          "project(\":library\")",
          "project(\":integration:compose\")",
          "project(\":integration:ktx\")",
          "org.jetbrains.androidx.lifecycle",
        )
        .forEach { forbiddenDep ->
          failIf(
            glideComposeCode.contains(forbiddenDep),
            "glide-compose/build.gradle.kts must not depend on $forbiddenDep",
          )
        }
      val topLevelLegacyAndroid =
        Pattern.compile("(?m)^android\\s*\\{").matcher(glideComposeCode).find()
      failIf(
        topLevelLegacyAndroid,
        "glide-compose/build.gradle.kts must not declare a top-level legacy android {} block",
      )
    }

    val glideComposePropsFile = File(hygieneRootDir, "glide-compose/gradle.properties")
    failIf(
      !glideComposePropsFile.isFile || glideComposePropsFile.length() == 0L,
      "Missing or empty glide-compose/gradle.properties",
    )
    if (glideComposePropsFile.isFile) {
      val propsText = glideComposePropsFile.readText(StandardCharsets.UTF_8)
      failIf(
        !Pattern.compile("(?m)^\\s*POM_ARTIFACT_ID\\s*=\\s*glide-compose\\s*$")
          .matcher(propsText)
          .find(),
        "glide-compose/gradle.properties must set POM_ARTIFACT_ID=glide-compose",
      )
    }

    val glideComposeSrcDir = File(hygieneRootDir, "glide-compose/src")
    if (glideComposeSrcDir.isDirectory) {
      val forbiddenComposeIdsXml = mutableListOf<String>()
      val forbiddenComposeRefs = mutableListOf<String>()
      Files.walkFileTree(
        glideComposeSrcDir.toPath(),
        object : SimpleFileVisitor<Path>() {
          override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
            val rel = glideComposeSrcDir.toPath().relativize(file).toString().replace('\\', '/')
            if (rel.endsWith("/res/values/ids.xml") || rel == "res/values/ids.xml") {
              forbiddenComposeIdsXml.add("glide-compose/src/$rel")
            }
            if (rel.endsWith(".kt") || rel.endsWith(".java")) {
              val text = file.toFile().readText(StandardCharsets.UTF_8)
              if (text.contains("com.google.accompanist", ignoreCase = true)) {
                forbiddenComposeRefs.add("glide-compose/src/$rel")
              }
            }
            return FileVisitResult.CONTINUE
          }
        },
      )
      failIf(
        forbiddenComposeIdsXml.isNotEmpty(),
        ":glide-compose must not define Android res/values/ids.xml, found: $forbiddenComposeIdsXml",
      )
      failIf(
        forbiddenComposeRefs.isNotEmpty(),
        ":glide-compose must not reference com.google.accompanist, found: $forbiddenComposeRefs",
      )
    }

    listOf(
        "glide-compose/api/android/glide-compose.api",
        "glide-compose/api/jvm/glide-compose.api",
        "glide-compose/api/glide-compose.klib.api",
      )
      .forEach { abiRel ->
        val abiFile = File(hygieneRootDir, abiRel)
        failIf(
          !abiFile.isFile || abiFile.length() == 0L,
          "Missing or empty :glide-compose KGP ABI validation dump: $abiRel",
        )
      }

    if (kmpBaselineFile.isFile && kmpBaselineFile.length() > 0L) {
      try {
        val parsedEl = JsonParser.parseString(kmpBaselineFile.readText(StandardCharsets.UTF_8))
        val kmpModsObj = parsedEl.takeIf { it.isJsonObject }?.asJsonObject?.objOrNull("kmpModules")
        failIf(
          kmpModsObj?.objOrNull(":glide-compose") == null,
          "kmp-baseline.json kmpModules must record :glide-compose",
        )
      } catch (_: Exception) {
        // Parse errors are already reported in section 15.
      }
    }

    if (buildWorkflowFile.isFile) {
      val workflowCode = stripYamlComments(buildWorkflowFile.readText(StandardCharsets.UTF_8))
      listOf(
          ":glide-compose:jvmTest",
          ":glide-compose:testAndroidHostTest",
          ":glide-compose:wasmJsNodeTest",
          ":glide-compose:wasmJsBrowserTest",
          ":glide-compose:verifyKmpClasspath",
          ":glide-compose:verifyGlideComposeClasspathIsolation",
          ":glide-compose:verifyComposeStability",
          ":glide-compose:checkAbi",
          ":glide-compose:dokkaGeneratePublicationHtml",
          ":glide-compose:iosSimulatorArm64Test",
          ":glide-compose:macosArm64Test",
          ":glide-compose:compileKotlinIosArm64",
        )
        .forEach { reqTask ->
          failIf(
            !workflowCode.contains(reqTask),
            ".github/workflows/build.yml must run $reqTask",
          )
        }
    }

    val kmpParityWorkflowFile = File(hygieneRootDir, ".github/workflows/kmp-parity.yml")
    failIf(
      !kmpParityWorkflowFile.isFile || kmpParityWorkflowFile.length() == 0L,
      "Missing or empty .github/workflows/kmp-parity.yml",
    )
    if (kmpParityWorkflowFile.isFile) {
      val parityCode = stripYamlComments(kmpParityWorkflowFile.readText(StandardCharsets.UTF_8))
      verifyPullRequestPaths(
        ".github/workflows/kmp-parity.yml",
        parityCode,
        listOf(
          "glide-core/**",
          "glide-ktor/**",
          "glide-compose/**",
          "glide-parity-tests/**",
          "third_party/gif_decoder/**",
          "exifsamples/**",
          "library/test/src/test/resources/**",
          ".github/workflows/kmp-parity.yml",
          "gradle/**",
          "build-logic/**",
        ),
      )
      val parityJobs = parseWorkflowJobs(parityCode)
      failIf(parityJobs == null, ".github/workflows/kmp-parity.yml must define jobs:")
      parityJobs?.let { pJobs ->
        val linuxParityLines = pJobs["parity-linux"]
        failIf(
          linuxParityLines == null,
          ".github/workflows/kmp-parity.yml missing required job: parity-linux",
        )
        linuxParityLines?.let { linesList ->
          val body = linesList.joinToString("\n")
          val tokens = extractTokens(body)
          failIf(
            !Pattern.compile("(?m)\\bruns-on\\s*:\\s*[\"']?ubuntu-latest[\"']?\\s*$")
              .matcher(body)
              .find(),
            "kmp-parity.yml job parity-linux must run on ubuntu-latest",
          )
          listOf(
              ":glide-parity-tests:jvmTest",
              ":glide-parity-tests:testAndroidHostTest",
              ":glide-parity-tests:wasmJsBrowserTest",
              "--configuration-cache",
            )
            .forEach { reqTask ->
              failIf(
                !tokens.contains(reqTask),
                "kmp-parity.yml job parity-linux must invoke $reqTask",
              )
            }
        }

        val appleParityLines = pJobs["parity-apple"]
        failIf(
          appleParityLines == null,
          ".github/workflows/kmp-parity.yml missing required job: parity-apple",
        )
        appleParityLines?.let { linesList ->
          val body = linesList.joinToString("\n")
          val tokens = extractTokens(body)
          failIf(
            !Pattern.compile("(?m)\\bruns-on\\s*:\\s*[\"']?macos-15[\"']?\\s*$")
              .matcher(body)
              .find(),
            "kmp-parity.yml job parity-apple must run on macos-15",
          )
          failIf(
            !body.contains("actions/cache@v6") || !body.contains("~/.konan"),
            "kmp-parity.yml job parity-apple must cache ~/.konan with actions/cache@v6",
          )
          listOf(
              ":glide-parity-tests:iosSimulatorArm64Test",
              ":glide-parity-tests:macosArm64Test",
              ":glide-parity-tests:compileKotlinIosArm64",
              ":glide-parity-tests:compileTestKotlinIosArm64",
              "--configuration-cache",
            )
            .forEach { reqTask ->
              failIf(
                !tokens.contains(reqTask),
                "kmp-parity.yml job parity-apple must invoke $reqTask",
              )
            }
        }
      }
    }

    // 25. Declarative Maven release publishing, atomic macOS workflow & artifact audit (P3-9)
    if (rootBuildWithoutVerify != null) {
      val rootBuildCode = stripComments(rootBuildWithoutVerify!!)
      listOf("publishAllReleaseModulesToMavenCentral", "publishAllReleaseModulesToMavenLocal")
        .forEach { reqPubTask ->
          failIf(
            !Pattern.compile("tasks\\.register\\(\\s*\"$reqPubTask\"\\s*\\)")
              .matcher(rootBuildCode)
              .find(),
            "Root build.gradle.kts must register declarative aggregate task $reqPubTask",
          )
        }
      failIf(
        !rootBuildCode.contains(":publishToMavenCentral") ||
          !rootBuildCode.contains(":publishToMavenLocal"),
        "Root build.gradle.kts publish aggregate tasks must wire :publishToMavenCentral and :publishToMavenLocal",
      )
      failIf(
        rootBuildCode.contains("22 release modules") ||
          !rootBuildCode.contains("23 release modules"),
        "Root build.gradle.kts publishAllReleaseModulesToMaven* descriptions must reference 23 release modules (not 22)",
      )
    }

    val configuredPublishSet = configuredPublishableModules.toSet()
    failIf(
      configuredPublishSet.size != configuredPublishableModules.size,
      "publishableReleaseModules in root build.gradle.kts must not contain duplicate entries",
    )
    failIf(
      configuredPublishableModules.size != 23,
      "publishableReleaseModules in root build.gradle.kts must list exactly 23 release modules, found ${configuredPublishableModules.size}",
    )

    val mavenPublishPluginPattern = Pattern.compile("\\bid\\(\\s*\"glide\\.maven\\.publish\"\\s*\\)")
    val discoveredPublishModules = sortedSetOf<String>()
    discoveredBuildFiles.forEach { file ->
      val rel = rootPath.relativize(file).toString().replace('\\', '/')
      if (
        rel == "build.gradle.kts" ||
          rel.startsWith("build-logic/") ||
          !rel.endsWith("/build.gradle.kts")
      ) {
        return@forEach
      }
      val modCode = stripComments(Files.readString(file))
      if (mavenPublishPluginPattern.matcher(modCode).find()) {
        val modRelDir = rel.removeSuffix("/build.gradle.kts")
        val modPath = ":" + modRelDir.replace('/', ':')
        discoveredPublishModules.add(modPath)

        val modPropsFile = File(hygieneRootDir, "$modRelDir/gradle.properties")
        failIf(
          !modPropsFile.isFile,
          "Publishable module $modPath applying glide.maven.publish is missing $modRelDir/gradle.properties",
        )
        if (modPropsFile.isFile) {
          val modProps = Properties()
          modPropsFile.reader(StandardCharsets.UTF_8).use { modProps.load(it) }
          val artifactId = modProps.getProperty("POM_ARTIFACT_ID")?.trim()
          failIf(
            artifactId.isNullOrEmpty(),
            "Publishable module $modPath must define non-empty POM_ARTIFACT_ID in $modRelDir/gradle.properties",
          )
        }
      }
    }

    val missingFromAggregate = discoveredPublishModules - configuredPublishSet
    val extraInAggregate = configuredPublishSet - discoveredPublishModules
    failIf(
      missingFromAggregate.isNotEmpty(),
      "Modules applying id(\"glide.maven.publish\") missing from publishableReleaseModules: $missingFromAggregate",
    )
    failIf(
      extraInAggregate.isNotEmpty(),
      "Modules in publishableReleaseModules that do not apply id(\"glide.maven.publish\"): $extraInAggregate",
    )
    failIf(
      discoveredPublishModules.size != 23,
      "Expected 23 modules applying id(\"glide.maven.publish\"), found ${discoveredPublishModules.size}: $discoveredPublishModules",
    )

    discoveredPublishModules.forEach { pubMod ->
      val isForbiddenNonPublishable =
        pubMod == legacyGlideModulePath ||
          pubMod.startsWith(":samples:") ||
          pubMod == ":glide-parity-tests" ||
          pubMod == ":benchmark" ||
          pubMod.startsWith(":benchmark-") ||
          pubMod == ":testutil" ||
          pubMod == ":instrumentation" ||
          pubMod == ":compat-java-test" ||
          pubMod == ":library:test" ||
          (pubMod.startsWith(":annotation:") && pubMod.endsWith(":test"))
      failIf(
        isForbiddenNonPublishable,
        "Non-publishable module $pubMod must not apply glide.maven.publish",
      )
    }

    listOf("scripts/audit_maven_publication.py", "scripts/test_audit_maven_publication.py")
      .forEach { scriptRel ->
        val sf = File(hygieneRootDir, scriptRel)
        failIf(!sf.isFile || sf.length() == 0L, "Missing or empty P3-9 script: $scriptRel")
        if (sf.isFile) {
          failIf(!Files.isExecutable(sf.toPath()), "$scriptRel must be executable")
        }
      }

    dokkaAndGatesBody?.let { body ->
      verifyDokkaRunsScriptTest(body, "scripts/test_audit_maven_publication.py")
    }

    if (publishWorkflowFile.isFile) {
      val publishCode = stripYamlComments(publishWorkflowFile.readText(StandardCharsets.UTF_8))
      failIf(
        !Pattern.compile("(?m)\\bruns-on\\s*:\\s*[\"']?macos-15[\"']?\\s*$")
          .matcher(publishCode)
          .find(),
        ".github/workflows/publish-manual.yml must run on macos-15",
      )
      failIf(
        publishCode.contains("ubuntu-latest"),
        ".github/workflows/publish-manual.yml must not use ubuntu-latest (must be single atomic macos-15 job)",
      )
      failIf(
        !Pattern.compile("(?m)\\bdistribution\\s*:\\s*[\"']?zulu[\"']?\\s*$")
          .matcher(publishCode)
          .find(),
        ".github/workflows/publish-manual.yml must configure distribution: \"zulu\"",
      )
      failIf(
        !publishCode.contains("gradle/actions/setup-gradle@v6"),
        ".github/workflows/publish-manual.yml must use gradle/actions/setup-gradle@v6",
      )
      failIf(
        !publishCode.contains("actions/cache@v6") ||
          !publishCode.contains("~/.konan") ||
          !publishCode.contains("gradle/libs.versions.toml"),
        ".github/workflows/publish-manual.yml must cache ~/.konan with actions/cache@v6 keyed by gradle/libs.versions.toml",
      )
      val pubJvmMatcher =
        Pattern.compile("(?m)^\\s*ORG_GRADLE_JVMARGS\\s*:\\s*([^\\n]+)").matcher(publishCode)
      val pubHasBoundedJvm =
        pubJvmMatcher.find() &&
          pubJvmMatcher.group(1).contains("-Xmx2560M") &&
          pubJvmMatcher.group(1).contains("-XX:MaxMetaspaceSize=768M")
      failIf(
        !pubHasBoundedJvm,
        ".github/workflows/publish-manual.yml must set ORG_GRADLE_JVMARGS with -Xmx2560M -XX:MaxMetaspaceSize=768M",
      )
      failIf(
        !Pattern.compile("(?s)\\bdry_run\\s*:(?:(?!\\bautomatic_release\\s*:).)*\\btype\\s*:\\s*boolean\\b(?:(?!\\bautomatic_release\\s*:).)*\\bdefault\\s*:\\s*true\\b")
          .matcher(publishCode)
          .find(),
        ".github/workflows/publish-manual.yml must define workflow_dispatch input dry_run (type: boolean, default: true)",
      )
      failIf(
        !Pattern.compile("(?ms)\\bautomatic_release\\s*:(?:(?!^jobs\\s*:).)*\\btype\\s*:\\s*boolean\\b(?:(?!^jobs\\s*:).)*\\bdefault\\s*:\\s*false\\b")
          .matcher(publishCode)
          .find(),
        ".github/workflows/publish-manual.yml must define workflow_dispatch input automatic_release (type: boolean, default: false)",
      )
      listOf(
          "~/.m2/repository/com/github/bumptech/glide",
          "publishAllReleaseModulesToMavenLocal",
          "publishAllReleaseModulesToMavenCentral",
          "--configuration-cache",
          "scripts/audit_maven_publication.py",
          "--expect-apple",
          "--require-signatures",
          "ORG_GRADLE_PROJECT_signAllPublications",
          "ORG_GRADLE_PROJECT_mavenCentralAutomaticPublishing",
          "MAVEN_CENTRAL_USERNAME",
          "MAVEN_CENTRAL_PASSWORD",
          "MAVEN_SIGNING_KEY_ID",
          "MAVEN_SIGNING_PRIVATE_KEY",
          "MAVEN_SIGNING_PRIVATE_KEY_PASSWORD",
        )
        .forEach { reqToken ->
          failIf(
            !publishCode.contains(reqToken),
            ".github/workflows/publish-manual.yml must include $reqToken",
          )
        }
      failIf(
        Pattern.compile(":[a-zA-Z0-9_:-]+:publishToMavenCentral\\b").matcher(publishCode).find(),
        ".github/workflows/publish-manual.yml must not hardcode per-module :publishToMavenCentral task lists",
      )
      failIf(
        Pattern.compile(":[a-zA-Z0-9_:-]+:publishToMavenLocal\\b").matcher(publishCode).find(),
        ".github/workflows/publish-manual.yml must not hardcode per-module :publishToMavenLocal task lists",
      )
      parseWorkflowJobs(publishCode)?.let { pubJobs ->
        val pubJobNames = pubJobs.keys.toList()
        failIf(
          pubJobNames.size != 1,
          ".github/workflows/publish-manual.yml must define exactly 1 atomic job, found: $pubJobNames",
        )
      }
    }

    // 26. :glide-compose-resources KMP Compose Multiplatform Resources module (#79 / #72)
    if (settingsFile.isFile) {
      val settingsCode = stripComments(settingsFile.readText(StandardCharsets.UTF_8))
      failIf(
        !Pattern.compile("\\binclude\\(\\s*\":glide-compose-resources\"\\s*\\)")
          .matcher(settingsCode)
          .find(),
        "settings.gradle.kts must include(\":glide-compose-resources\")",
      )
    }

    if (tomlFile.isFile) {
      val tomlText = tomlFile.readText(StandardCharsets.UTF_8)
      failIf(
        !tomlText.contains("compose-mp-components-resources"),
        "gradle/libs.versions.toml must define compose-mp-components-resources library",
      )
    }

    if (rootBuildWithoutVerify != null) {
      val rootBuildCode = stripComments(rootBuildWithoutVerify!!)
      failIf(
        !Pattern.compile("\\bdokka\\(\\s*project\\(\\s*\":glide-compose-resources\"\\s*\\)\\s*\\)")
          .matcher(rootBuildCode)
          .find(),
        "Root build.gradle.kts must aggregate dokka(project(\":glide-compose-resources\"))",
      )
    }

    val glideComposeResourcesBuildFile =
      File(hygieneRootDir, "glide-compose-resources/build.gradle.kts")
    failIf(
      !glideComposeResourcesBuildFile.isFile || glideComposeResourcesBuildFile.length() == 0L,
      "Missing or empty glide-compose-resources/build.gradle.kts",
    )
    if (glideComposeResourcesBuildFile.isFile) {
      val gcrCode = stripComments(glideComposeResourcesBuildFile.readText(StandardCharsets.UTF_8))
      listOf(
          "id(\"glide.kmp.library\")",
          "id(\"org.jetbrains.kotlin.plugin.compose\")",
          "alias(libs.plugins.compose.multiplatform)",
          "id(\"glide.maven.publish\")",
          "id(\"glide.dokka\")",
          "explicitApi()",
          "abiValidation",
          "JvmTarget.JVM_11",
          "namespace = \"com.bumptech.glide.compose.resources\"",
          "withHostTest",
          "jvm",
          "iosArm64()",
          "iosSimulatorArm64()",
          "macosArm64()",
          "wasmJs",
          "api(project(\":glide-compose\"))",
          "api(project(\":glide-core\"))",
          "api(libs.compose.mp.components.resources)",
          "generateResClass = never",
        )
        .forEach { reqToken ->
          failIf(
            !gcrCode.contains(reqToken),
            "glide-compose-resources/build.gradle.kts must configure $reqToken",
          )
        }
      failIf(
        gcrCode.contains("binary-compatibility-validator"),
        "glide-compose-resources/build.gradle.kts must not use standalone binary-compatibility-validator",
      )
      listOf(
          "project(\":library\")",
          "project(\":integration:compose\")",
          "project(\":integration:ktx\")",
          "org.jetbrains.androidx.lifecycle",
        )
        .forEach { forbiddenDep ->
          failIf(
            gcrCode.contains(forbiddenDep),
            "glide-compose-resources/build.gradle.kts must not depend on $forbiddenDep",
          )
        }
      val topLevelLegacyAndroid = Pattern.compile("(?m)^android\\s*\\{").matcher(gcrCode).find()
      failIf(
        topLevelLegacyAndroid,
        "glide-compose-resources/build.gradle.kts must not declare a top-level legacy android {} block",
      )
    }

    val glideComposeResourcesPropsFile =
      File(hygieneRootDir, "glide-compose-resources/gradle.properties")
    failIf(
      !glideComposeResourcesPropsFile.isFile || glideComposeResourcesPropsFile.length() == 0L,
      "Missing or empty glide-compose-resources/gradle.properties",
    )
    if (glideComposeResourcesPropsFile.isFile) {
      val propsText = glideComposeResourcesPropsFile.readText(StandardCharsets.UTF_8)
      failIf(
        !Pattern.compile("(?m)^\\s*POM_ARTIFACT_ID\\s*=\\s*glide-compose-resources\\s*$")
          .matcher(propsText)
          .find(),
        "glide-compose-resources/gradle.properties must set POM_ARTIFACT_ID=glide-compose-resources",
      )
    }

    val glideComposeResourcesSrcDir = File(hygieneRootDir, "glide-compose-resources/src")
    if (glideComposeResourcesSrcDir.isDirectory) {
      val forbiddenGcrIdsXml = mutableListOf<String>()
      val forbiddenGcrRefs = mutableListOf<String>()
      Files.walkFileTree(
        glideComposeResourcesSrcDir.toPath(),
        object : SimpleFileVisitor<Path>() {
          override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
            val rel =
              glideComposeResourcesSrcDir.toPath().relativize(file).toString().replace('\\', '/')
            if (rel.endsWith("/res/values/ids.xml") || rel == "res/values/ids.xml") {
              forbiddenGcrIdsXml.add("glide-compose-resources/src/$rel")
            }
            if (rel.endsWith(".kt") || rel.endsWith(".java")) {
              val text = file.toFile().readText(StandardCharsets.UTF_8)
              if (text.contains("com.google.accompanist", ignoreCase = true)) {
                forbiddenGcrRefs.add("glide-compose-resources/src/$rel")
              }
            }
            return FileVisitResult.CONTINUE
          }
        },
      )
      failIf(
        forbiddenGcrIdsXml.isNotEmpty(),
        ":glide-compose-resources must not define Android res/values/ids.xml, found: $forbiddenGcrIdsXml",
      )
      failIf(
        forbiddenGcrRefs.isNotEmpty(),
        ":glide-compose-resources must not reference com.google.accompanist, found: $forbiddenGcrRefs",
      )
    }

    listOf(
        "glide-compose-resources/api/android/glide-compose-resources.api",
        "glide-compose-resources/api/jvm/glide-compose-resources.api",
        "glide-compose-resources/api/glide-compose-resources.klib.api",
      )
      .forEach { abiRel ->
        val abiFile = File(hygieneRootDir, abiRel)
        failIf(
          !abiFile.isFile || abiFile.length() == 0L,
          "Missing or empty :glide-compose-resources KGP ABI validation dump: $abiRel",
        )
      }

    if (kmpBaselineFile.isFile && kmpBaselineFile.length() > 0L) {
      try {
        val parsedEl = JsonParser.parseString(kmpBaselineFile.readText(StandardCharsets.UTF_8))
        val kmpModsObj = parsedEl.takeIf { it.isJsonObject }?.asJsonObject?.objOrNull("kmpModules")
        failIf(
          kmpModsObj?.objOrNull(":glide-compose-resources") == null,
          "kmp-baseline.json kmpModules must record :glide-compose-resources",
        )
      } catch (_: Exception) {
        // Parse errors are already reported in section 15.
      }
    }

    if (errors.isNotEmpty()) {
      throw GradleException("Build hygiene check failed:\n - " + errors.joinToString("\n - "))
    }
    logger.lifecycle("verifyBuildHygiene passed all checks.")
  }
}
// END verifyBuildHygiene

tasks.register("verifyR8ConsumerRules") {
  val r8RootDir: File = layout.projectDirectory.asFile
  group = "verification"
  description =
    "Verifies R8 full-mode consumer rules in :samples:gallery (KSP), :samples:flickr (APT), :samples:kmp-gallery:androidApp release APKs, and :glide-compose AAR."
  dependsOn(
    ":samples:gallery:assembleRelease",
    ":samples:flickr:assembleRelease",
    ":samples:kmp-gallery:androidApp:assembleRelease",
    ":glide-compose:bundleAndroidMainAar",
  )
  doLast {
    val isWindows =
      System.getProperty("os.name").lowercase(Locale.ROOT).contains("windows")
    val exeName = if (isWindows) "apkanalyzer.bat" else "apkanalyzer"
    val sdkCandidates = mutableListOf<File>()
    listOf(System.getenv("ANDROID_HOME"), System.getenv("ANDROID_SDK_ROOT")).forEach { envVal ->
      if (!envVal.isNullOrBlank()) {
        sdkCandidates.add(File(envVal.trim()))
      }
    }
    val localPropsFile = File(r8RootDir, "local.properties")
    if (localPropsFile.isFile) {
      val localProps = Properties()
      localPropsFile.reader(StandardCharsets.UTF_8).use { localProps.load(it) }
      val sdkDirProp = localProps.getProperty("sdk.dir")
      if (!sdkDirProp.isNullOrBlank()) {
        sdkCandidates.add(File(sdkDirProp.trim()))
      }
    }
    sdkCandidates.add(File("/opt/android-sdk"))

    var apkanalyzerExe: File? = null
    for (sdkRoot in sdkCandidates) {
      if (!sdkRoot.isDirectory) {
        continue
      }
      val latestExe = File(sdkRoot, "cmdline-tools/latest/bin/$exeName")
      if (latestExe.isFile && latestExe.canExecute()) {
        apkanalyzerExe = latestExe
        break
      }
      val cmdlineToolsDir = File(sdkRoot, "cmdline-tools")
      if (cmdlineToolsDir.isDirectory) {
        val versionDirs =
          cmdlineToolsDir
            .listFiles()
            ?.filter { it.isDirectory && it.name != "latest" }
            ?.sortedWith { a, b ->
              val pa = a.name.split('.').map { it.toIntOrNull() ?: -1 }
              val pb = b.name.split('.').map { it.toIntOrNull() ?: -1 }
              val maxLen = maxOf(pa.size, pb.size)
              var cmp = 0
              for (i in 0 until maxLen) {
                val va = if (i < pa.size) pa[i] else 0
                val vb = if (i < pb.size) pb[i] else 0
                if (va != vb) {
                  cmp = vb.compareTo(va)
                  break
                }
              }
              if (cmp != 0) cmp else b.name.compareTo(a.name)
            } ?: emptyList()
        for (vDir in versionDirs) {
          val candidate = File(vDir, "bin/$exeName")
          if (candidate.isFile && candidate.canExecute()) {
            apkanalyzerExe = candidate
            break
          }
        }
      }
      if (apkanalyzerExe != null) {
        break
      }
      val legacyExe = File(sdkRoot, "tools/bin/$exeName")
      if (legacyExe.isFile && legacyExe.canExecute()) {
        apkanalyzerExe = legacyExe
        break
      }
    }
    if (apkanalyzerExe == null) {
      val pathEnv = System.getenv("PATH") ?: ""
      for (entry in pathEnv.split(Pattern.quote(File.pathSeparator).toRegex())) {
        if (entry.isNotBlank()) {
          val candidate = File(entry.trim(), exeName)
          if (candidate.isFile && candidate.canExecute()) {
            apkanalyzerExe = candidate
            break
          }
        }
      }
    }
    val resolvedApkanalyzer =
      apkanalyzerExe
        ?: throw GradleException(
          "Could not locate $exeName via ANDROID_HOME, ANDROID_SDK_ROOT, local.properties sdk.dir, /opt/android-sdk, or PATH."
        )

    data class CmdResult(val exitCode: Int, val output: String, val cmd: String)

    fun runApkanalyzer(cmdArgs: List<String>): CmdResult {
      val cmd = listOf(resolvedApkanalyzer.absolutePath) + cmdArgs
      val pb = ProcessBuilder(cmd)
      pb.redirectErrorStream(true)
      val proc = pb.start()
      val output = proc.inputStream.bufferedReader(StandardCharsets.UTF_8).readText()
      val exitCode = proc.waitFor()
      return CmdResult(exitCode, output, cmd.joinToString(" "))
    }

    fun findReleaseApk(apkDir: File): File {
      if (!apkDir.isDirectory) {
        throw GradleException("Missing release APK directory: ${apkDir.path}")
      }
      val allApks = apkDir.listFiles()?.filter { it.isFile && it.name.endsWith(".apk") } ?: emptyList()
      val signedApks = allApks.filter { !it.name.endsWith("-unsigned.apk") }
      val candidateApks = signedApks.ifEmpty { allApks }
      if (candidateApks.size != 1) {
        throw GradleException(
          "Expected exactly 1 release APK in ${apkDir.path}, found: ${candidateApks.map { it.name }}"
        )
      }
      return candidateApks[0]
    }

    fun hasDefinedClass(pkgLines: List<String>, fqcn: String): Boolean {
      val classPattern =
        Pattern.compile("^C\\s+\\S+\\s+\\d+\\s+\\d+\\s+\\d+\\s+" + Pattern.quote(fqcn) + "$")
      return pkgLines.any { classPattern.matcher(it.trim()).matches() }
    }

    fun assertNoMissingGlideRules(missingRulesFile: File) {
      if (missingRulesFile.isFile) {
        val glideMissing =
          missingRulesFile.readLines(StandardCharsets.UTF_8).filter {
            it.contains("com.bumptech.glide")
          }
        if (glideMissing.isNotEmpty()) {
          throw GradleException(
            "${missingRulesFile.path} reported missing rules for com.bumptech.glide:\n" +
              glideMissing.joinToString("\n")
          )
        }
      }
    }

    val samplesToVerify =
      listOf(
        "gallery" to "com.bumptech.glide.samples.gallery.GalleryModule",
        "flickr" to "com.bumptech.glide.samples.flickr.FlickrGlideModule",
      )

    samplesToVerify.forEach { (sampleName, moduleClass) ->
      val apkFile = findReleaseApk(File(r8RootDir, "samples/$sampleName/build/outputs/apk/release"))

      // Inspect DEX without passing mapping.txt to verify un-obfuscated runtime symbols.
      val packagesResult =
        runApkanalyzer(listOf("dex", "packages", "--defined-only", apkFile.absolutePath))
      if (packagesResult.exitCode != 0) {
        throw GradleException(
          "Command failed (${packagesResult.exitCode}): ${packagesResult.cmd}\n${packagesResult.output}"
        )
      }
      val pkgLines = packagesResult.output.lines()
      listOf(
          "com.bumptech.glide.GeneratedAppGlideModuleImpl",
          moduleClass,
          "com.bumptech.glide.load.data.ParcelFileDescriptorRewinder\$InternalRewinder",
          "com.bumptech.glide.load.ImageHeaderParser\$ImageType",
        )
        .forEach { expectedClass ->
          if (!hasDefinedClass(pkgLines, expectedClass)) {
            throw GradleException(
              "Expected un-obfuscated class '$expectedClass' missing from ${apkFile.name} (apkanalyzer dex packages --defined-only)"
            )
          }
        }

      val ctorCodeResult =
        runApkanalyzer(
          listOf(
            "dex",
            "code",
            "--class",
            "com.bumptech.glide.GeneratedAppGlideModuleImpl",
            "--method",
            "<init>(Landroid/content/Context;)V",
            apkFile.absolutePath,
          )
        )
      if (
        ctorCodeResult.exitCode != 0 ||
          ctorCodeResult.output.trim().isEmpty() ||
          !ctorCodeResult.output.contains(".method")
      ) {
        throw GradleException(
          "Missing or empty bytecode for GeneratedAppGlideModuleImpl.<init>(Landroid/content/Context;)V in ${apkFile.name} (exit=${ctorCodeResult.exitCode}):\n${ctorCodeResult.output}"
        )
      }

      val mappingFile = File(r8RootDir, "samples/$sampleName/build/outputs/mapping/release/mapping.txt")
      if (!mappingFile.isFile || mappingFile.length() == 0L) {
        throw GradleException("Missing or empty R8 mapping file: ${mappingFile.path}")
      }
      var hasIdentityMapping = false
      mappingFile.forEachLine(StandardCharsets.UTF_8) { line ->
        if (
          line.trim() ==
            "com.bumptech.glide.GeneratedAppGlideModuleImpl -> com.bumptech.glide.GeneratedAppGlideModuleImpl:"
        ) {
          hasIdentityMapping = true
        }
      }
      if (!hasIdentityMapping) {
        throw GradleException(
          "${mappingFile.path} does not confirm identity mapping for com.bumptech.glide.GeneratedAppGlideModuleImpl"
        )
      }

      assertNoMissingGlideRules(
        File(r8RootDir, "samples/$sampleName/build/outputs/mapping/release/missing_rules.txt")
      )
    }

    // Verify :glide-compose AAR bundles consumer-rules.pro as proguard.txt without broad keeps.
    val composeConsumerRulesFile = File(r8RootDir, "glide-compose/consumer-rules.pro")
    if (!composeConsumerRulesFile.isFile) {
      throw GradleException("Missing :glide-compose consumer rules file: ${composeConsumerRulesFile.path}")
    }
    val composeAarFile = File(r8RootDir, "glide-compose/build/outputs/aar/glide-compose.aar")
    if (!composeAarFile.isFile) {
      throw GradleException("Missing :glide-compose AAR artifact: ${composeAarFile.path}")
    }
    val bundledProguardText =
      java.util.zip.ZipFile(composeAarFile).use { zip ->
        val entry =
          zip.getEntry("proguard.txt")
            ?: throw GradleException("${composeAarFile.path} does not bundle proguard.txt")
        zip.getInputStream(entry).bufferedReader(StandardCharsets.UTF_8).readText()
      }
    if (bundledProguardText.isBlank()) {
      throw GradleException("Bundled proguard.txt in ${composeAarFile.path} is blank")
    }
    val sourceConsumerRulesText = composeConsumerRulesFile.readText(StandardCharsets.UTF_8)
    if (bundledProguardText != sourceConsumerRulesText) {
      throw GradleException(
        "Bundled proguard.txt in ${composeAarFile.path} does not match ${composeConsumerRulesFile.path}"
      )
    }
    val broadRuleRegex = Regex("""^-(?:keep\w*|dontwarn)\b.*com\.bumptech\.glide\.\*""")
    bundledProguardText
      .lines()
      .map { it.substringBefore('#').trim() }
      .filter { it.isNotEmpty() }
      .forEach { directive ->
        if (broadRuleRegex.containsMatchIn(directive)) {
          throw GradleException(
            "Broad wildcard keep/dontwarn rule is forbidden in ${composeConsumerRulesFile.path}: $directive"
          )
        }
      }

    // Verify :samples:kmp-gallery:androidApp R8 full-mode shrinking, obfuscation, and clean outputs.
    val kmpApkFile =
      findReleaseApk(File(r8RootDir, "samples/kmp-gallery/androidApp/build/outputs/apk/release"))
    val kmpR8MappingDir =
      File(r8RootDir, "samples/kmp-gallery/androidApp/build/outputs/mapping/release")
    assertNoMissingGlideRules(File(kmpR8MappingDir, "missing_rules.txt"))

    val kmpConfigFile = File(kmpR8MappingDir, "configuration.txt")
    if (!kmpConfigFile.isFile) {
      throw GradleException("Missing R8 merged configuration file: ${kmpConfigFile.path}")
    }
    val kmpConfigText = kmpConfigFile.readText(StandardCharsets.UTF_8)
    if (!kmpConfigText.contains("# Consumer ProGuard / R8 keep rules for :glide-compose")) {
      throw GradleException(
        "${kmpConfigFile.path} does not include merged :glide-compose consumer rules"
      )
    }

    val kmpMappingFile = File(kmpR8MappingDir, "mapping.txt")
    if (!kmpMappingFile.isFile || kmpMappingFile.length() == 0L) {
      throw GradleException("Missing or empty R8 mapping file: ${kmpMappingFile.path}")
    }
    val expectedKmpClasses =
      listOf(
        "com.bumptech.glide.compose.GlidePainter",
        "com.bumptech.glide.compose.CrossFadePainter",
        "com.bumptech.glide.compose.SizeObservingModifierElement",
        "com.bumptech.glide.core.GlideCore",
        "com.bumptech.glide.ktor.KtorFetcher",
        "com.bumptech.glide.compose.resources.DrawableResourceKey",
      )
    val kmpClassMappings = mutableMapOf<String, String>()
    kmpMappingFile.forEachLine(StandardCharsets.UTF_8) { rawLine ->
      val line = rawLine.trim()
      if (!line.startsWith("#") && line.endsWith(":")) {
        val arrowIdx = line.indexOf(" -> ")
        if (arrowIdx > 0) {
          val origClass = line.substring(0, arrowIdx)
          if (origClass in expectedKmpClasses) {
            val mappedClass = line.substring(arrowIdx + 4, line.length - 1)
            kmpClassMappings[origClass] = mappedClass
          }
        }
      }
    }
    expectedKmpClasses.forEach { expectedClass ->
      val mapped =
        kmpClassMappings[expectedClass]
          ?: throw GradleException(
            "${kmpMappingFile.path} is missing expected KMP Glide class '$expectedClass'"
          )
      if (mapped == expectedClass) {
        throw GradleException(
          "${kmpMappingFile.path} left '$expectedClass' un-obfuscated (identity mapping unexpected under R8 full mode)"
        )
      }
    }

    val kmpUsageFile = File(kmpR8MappingDir, "usage.txt")
    if (!kmpUsageFile.isFile || kmpUsageFile.length() == 0L) {
      throw GradleException("Missing or empty R8 usage file: ${kmpUsageFile.path}")
    }
    val prunedComposeClassRegex = Regex("""^com\.bumptech\.glide\.compose\.[A-Za-z0-9_$]+$""")
    val prunedCoreClassRegex = Regex("""^com\.bumptech\.glide\.core\.[A-Za-z0-9_$]+$""")
    var hasPrunedComposeClass = false
    var hasPrunedCoreClass = false
    kmpUsageFile.forEachLine(StandardCharsets.UTF_8) { rawLine ->
      val line = rawLine.trim()
      if (prunedComposeClassRegex.matches(line)) {
        hasPrunedComposeClass = true
      }
      if (prunedCoreClassRegex.matches(line)) {
        hasPrunedCoreClass = true
      }
    }
    if (!hasPrunedComposeClass || !hasPrunedCoreClass) {
      throw GradleException(
        "${kmpUsageFile.path} did not confirm tree-shaking of unused :glide-compose / :glide-core classes " +
          "(composePruned=$hasPrunedComposeClass, corePruned=$hasPrunedCoreClass)"
      )
    }

    val kmpUnmappedPkgResult =
      runApkanalyzer(listOf("dex", "packages", "--defined-only", kmpApkFile.absolutePath))
    if (kmpUnmappedPkgResult.exitCode != 0) {
      throw GradleException(
        "Command failed (${kmpUnmappedPkgResult.exitCode}): ${kmpUnmappedPkgResult.cmd}\n${kmpUnmappedPkgResult.output}"
      )
    }
    val kmpUnmappedLines = kmpUnmappedPkgResult.output.lines()
    if (!hasDefinedClass(kmpUnmappedLines, "com.bumptech.glide.samples.kmpgallery.android.MainActivity")) {
      throw GradleException(
        "Expected launcher class MainActivity missing from ${kmpApkFile.name} (apkanalyzer dex packages --defined-only)"
      )
    }
    listOf(
        "com.bumptech.glide.compose.GlidePainter",
        "com.bumptech.glide.core.GlideCore",
        "com.bumptech.glide.GeneratedAppGlideModuleImpl",
        "com.bumptech.glide.Glide",
      )
      .forEach { forbiddenUnmapped ->
        if (hasDefinedClass(kmpUnmappedLines, forbiddenUnmapped)) {
          throw GradleException(
            "Unexpected un-obfuscated or legacy class '$forbiddenUnmapped' found in ${kmpApkFile.name}"
          )
        }
      }

    val kmpMappedPkgResult =
      runApkanalyzer(
        listOf(
          "dex",
          "packages",
          "--defined-only",
          "--proguard-mappings",
          kmpMappingFile.absolutePath,
          kmpApkFile.absolutePath,
        )
      )
    if (kmpMappedPkgResult.exitCode != 0) {
      throw GradleException(
        "Command failed (${kmpMappedPkgResult.exitCode}): ${kmpMappedPkgResult.cmd}\n${kmpMappedPkgResult.output}"
      )
    }
    val kmpMappedLines = kmpMappedPkgResult.output.lines()
    expectedKmpClasses.forEach { expectedClass ->
      if (!hasDefinedClass(kmpMappedLines, expectedClass)) {
        throw GradleException(
          "Expected de-obfuscated KMP Glide class '$expectedClass' missing from ${kmpApkFile.name} " +
            "(apkanalyzer dex packages --proguard-mappings)"
        )
      }
    }

    logger.lifecycle(
      "verifyR8ConsumerRules passed for :samples:gallery, :samples:flickr, :samples:kmp-gallery:androidApp, and :glide-compose AAR using ${resolvedApkanalyzer.absolutePath}."
    )
  }
}
