import com.bumptech.glide.buildlogic.convention.GlideBaseExtension
import com.bumptech.glide.buildlogic.convention.GlideJavacWarningArgsProvider
import com.bumptech.glide.buildlogic.convention.glideTestJvmMemorySize
import org.gradle.api.file.DuplicatesStrategy
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.tasks.compile.JavaCompile
import org.gradle.api.tasks.javadoc.Javadoc
import org.gradle.api.tasks.testing.Test
import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.gradle.external.javadoc.CoreJavadocOptions
import org.gradle.jvm.tasks.Jar
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JavaToolchainService
import org.jetbrains.dokka.gradle.DokkaTaskPartial

plugins {
  id("glide.quality.java")
}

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

pluginManager.apply("org.jetbrains.dokka")

run {
  val enableDokkaProp = glideBaseExt.enableDokka
  val registerJavaDokkaSourceSetProp = glideBaseExt.registerJavaDokkaSourceSet
  tasks.withType<DokkaTaskPartial>().configureEach {
    val enabled = enableDokkaProp
    onlyIf { enabled.get() }
  }
  pluginManager.withPlugin("java-library") {
    val javaExt = extensions.getByType(JavaPluginExtension::class.java)
    tasks.withType<DokkaTaskPartial>().configureEach {
      if (registerJavaDokkaSourceSetProp.get()) {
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
}
