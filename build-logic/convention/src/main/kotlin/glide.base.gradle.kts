import com.bumptech.glide.buildlogic.convention.GlideBaseExtension
import com.bumptech.glide.buildlogic.convention.GlideJavacWarningArgsProvider
import com.bumptech.glide.buildlogic.convention.glideTestJvmMemorySize
import com.ncorti.ktfmt.gradle.KtfmtExtension
import com.ncorti.ktfmt.gradle.tasks.KtfmtBaseTask
import java.io.File
import org.gradle.api.file.DuplicatesStrategy
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.plugins.quality.Checkstyle
import org.gradle.api.plugins.quality.CheckstyleExtension
import org.gradle.api.tasks.compile.JavaCompile
import org.gradle.api.tasks.javadoc.Javadoc
import org.gradle.api.tasks.testing.Test
import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.gradle.external.javadoc.CoreJavadocOptions
import org.gradle.jvm.tasks.Jar
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JavaToolchainService
import org.jetbrains.dokka.gradle.DokkaTaskPartial
import se.bjurr.violations.gradle.plugin.ViolationsTask
import se.bjurr.violations.lib.ViolationsReporterDetailLevel
import se.bjurr.violations.lib.model.SEVERITY

private val glideBaseExt =
  extensions.create("glideBase", GlideBaseExtension::class.java).apply {
    warningsAsErrors.convention(true)
    enableKtfmt.convention(true)
    enableDokka.convention(true)
    registerJavaDokkaSourceSet.convention(false)
  }

private val disableErrorProneProvider =
  providers.gradleProperty("DISABLE_ERROR_PRONE").map { true }.orElse(false)

tasks.withType<JavaCompile>().configureEach {
  options.compilerArgumentProviders.add(
    GlideJavacWarningArgsProvider(glideBaseExt.warningsAsErrors, disableErrorProneProvider)
  )
}

// See http://blog.joda.org/2014/02/turning-off-doclint-in-jdk-8-javadoc.html.
tasks.withType<Javadoc>().configureEach {
  (options as? CoreJavadocOptions)?.addStringOption("Xdoclint:none", "-quiet")
}

private val isGithubActionsProvider =
  providers.environmentVariable("GITHUB_ACTIONS").map { it == "true" }.orElse(false)
private val testHeapSizeProvider = glideTestJvmMemorySize()

tasks.withType<Test>().configureEach {
  if (name.contains("Release")) {
    enabled = false
  }
  // Limit parallel test execution to a single fork on GHA to prevent
  // concurrent memory starvations alongside compiling daemons.
  if (isGithubActionsProvider.get()) {
    maxParallelForks = 1
  }
  maxHeapSize = testHeapSizeProvider.get()
  testLogging {
    exceptionFormat = TestExceptionFormat.FULL
  }
}

pluginManager.withPlugin("jvm-toolchains") {
  val toolchains = extensions.getByType(JavaToolchainService::class.java)
  val java21Launcher =
    toolchains.launcherFor {
      languageVersion.set(JavaLanguageVersion.of(21))
    }
  tasks.withType<Test>().configureEach {
    javaLauncher.set(java21Launcher)
  }
}

// Avoid issues like #2452.
tasks.withType<Jar>().configureEach {
  duplicatesStrategy = DuplicatesStrategy.FAIL
}

pluginManager.apply("checkstyle")

extensions.configure(CheckstyleExtension::class.java) {
  toolVersion = "8.45.1"
  val rootCheckstyleFile = rootProject.file("checkstyle.xml")
  if (rootCheckstyleFile.isFile) {
    configFile = rootCheckstyleFile
  }
  configProperties["checkStyleConfigDir"] = rootProject.layout.projectDirectory.asFile
}

tasks.register<Checkstyle>("checkstyle") {
  source("src")
  include("**/*.java")
  exclude("**/gen/**")
  // Caught by the violations plugin.
  isIgnoreFailures = true
  // empty classpath
  classpath = files()
}

pluginManager.apply("se.bjurr.violations.violations-gradle-plugin")

private val reportsDirPath: String = layout.buildDirectory.dir("reports").get().asFile.absolutePath
tasks.register<ViolationsTask>("violations") {
  setMinSeverity(SEVERITY.INFO)
  setDetailLevel(ViolationsReporterDetailLevel.VERBOSE)
  setMaxViolations(6)
  setDiffMaxViolations(0)

  // Formats are listed here: https://github.com/tomasbjerre/violations-lib
  setViolations(
    listOf(
      listOf("PMD", reportsDirPath, ".*pmd.*\\.xml$", "PMD"),
      listOf("ANDROIDLINT", reportsDirPath, ".*lint-results\\.xml$", "AndroidLint"),
      listOf("CHECKSTYLE", reportsDirPath, ".*checkstyle.*\\.xml$", "Checkstyle"),
    )
  )
  doFirst {
    // Ensure the directory exists to prevent the Violations task from failing if no reports were generated yet.
    File(reportsDirPath).mkdirs()
  }
}

tasks.matching { it.name == "check" }.configureEach {
  dependsOn("checkstyle")
  finalizedBy("violations")
}

pluginManager.apply("com.ncorti.ktfmt.gradle")

extensions.configure(KtfmtExtension::class.java) {
  kotlinLangStyle()
}

private val enableKtfmtProvider = glideBaseExt.enableKtfmt
tasks.withType<KtfmtBaseTask>().configureEach {
  onlyIf { enableKtfmtProvider.get() }
}

pluginManager.apply("org.jetbrains.dokka")

private val enableDokkaProvider = glideBaseExt.enableDokka
private val registerJavaDokkaSourceSetProvider = glideBaseExt.registerJavaDokkaSourceSet
tasks.withType<DokkaTaskPartial>().configureEach {
  onlyIf { enableDokkaProvider.get() }
}
pluginManager.withPlugin("java-library") {
  val javaExt = extensions.getByType(JavaPluginExtension::class.java)
  tasks.withType<DokkaTaskPartial>().configureEach {
    if (registerJavaDokkaSourceSetProvider.get()) {
      dokkaSourceSets {
        if (findByName("main") == null) {
          register("main") {
            sourceRoots.from(javaExt.sourceSets.getByName("main").java.srcDirs)
          }
        }
      }
    }
  }
}
