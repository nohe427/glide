package com.bumptech.glide.buildlogic.convention

import com.google.common.truth.Truth.assertThat
import java.io.DataInputStream
import java.io.File
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.regex.Pattern
import java.util.zip.ZipInputStream
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ConventionPluginsTest {

  @get:Rule val tempFolder = TemporaryFolder()

  private fun findRepoRoot(): File {
    var cur: File? = File(".").canonicalFile
    while (cur != null) {
      if (
        File(cur, "settings.gradle.kts").isFile &&
          File(cur, "build.gradle.kts").isFile &&
          File(cur, "build-logic/convention").isDirectory
      ) {
        return cur
      }
      cur = cur.parentFile
    }
    error("Could not locate Glide repository root from ${File(".").canonicalPath}")
  }

  private fun stripComments(src: String): String {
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
        matcher.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(token))
      }
    }
    matcher.appendTail(sb)
    return sb.toString()
  }

  private fun gradleRunner(
    projectDir: File,
    envOverrides: Map<String, String?> = emptyMap(),
    vararg arguments: String,
  ): GradleRunner {
    val env = LinkedHashMap<String, String>(System.getenv())
    env.remove("GITHUB_ACTIONS")
    for ((k, v) in envOverrides) {
      if (v == null) {
        env.remove(k)
      } else {
        env[k] = v
      }
    }
    return GradleRunner.create()
      .withProjectDir(projectDir)
      .withPluginClasspath()
      .withEnvironment(env)
      .withArguments(*arguments)
  }

  private fun setupSyntheticSettings(root: File, vararg includes: String) {
    File(root, "gradle.properties")
      .writeText(
        "android.useAndroidX=true\norg.gradle.jvmargs=-Xmx1024m -XX:MaxMetaspaceSize=512m\n"
      )
    File(root, "settings.gradle.kts")
      .writeText(
        buildString {
          appendLine("pluginManagement {")
          appendLine("  repositories {")
          appendLine("    google()")
          appendLine("    mavenCentral()")
          appendLine("    gradlePluginPortal()")
          appendLine("  }")
          appendLine("}")
          appendLine("dependencyResolutionManagement {")
          appendLine("  repositories {")
          appendLine("    google()")
          appendLine("    mavenCentral()")
          appendLine("  }")
          appendLine("}")
          appendLine("rootProject.name = \"convention-test-fixture\"")
          includes.forEach { inc -> appendLine("include(\"$inc\")") }
        }
      )
    File(root, "build.gradle.kts").writeText("")
  }

  @Test
  fun kmpLibraryPlugin_configuresAndroidTargetWithoutLibraryExtension_andPassesConfigurationCache() {
    val root = tempFolder.newFolder("kmp-fixture")
    setupSyntheticSettings(root, ":kmp-lib")
    val kmpDir = File(root, "kmp-lib").apply { mkdirs() }
    File(kmpDir, "src/commonMain/kotlin/com/bumptech/glide/test/kmp").apply { mkdirs() }.also { dir ->
      File(dir, "SampleKmp.kt")
        .writeText(
          """
          package com.bumptech.glide.test.kmp

          class SampleKmp {
            fun greet(): String = "hello"
          }
          """
            .trimIndent()
        )
    }

    File(kmpDir, "build.gradle.kts")
      .writeText(
        """
        import com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget
        import org.gradle.api.DefaultTask
        import org.gradle.api.plugins.ExtensionAware
        import org.gradle.api.provider.Property
        import org.gradle.api.tasks.Input
        import org.gradle.api.tasks.TaskAction

        plugins {
          id("glide.kmp.library")
        }

        kotlin {
          jvm()
          (this as ExtensionAware).extensions.configure(KotlinMultiplatformAndroidLibraryTarget::class.java) {
            namespace = "com.bumptech.glide.test.kmp"
          }
        }

        abstract class InspectKmpTask : DefaultTask() {
          @get:Input abstract val hasProjectAndroidExtension: Property<Boolean>
          @get:Input abstract val compileSdkVal: Property<Int>
          @get:Input abstract val minSdkVal: Property<Int>
          @get:Input abstract val lintWarningsAsErrors: Property<Boolean>
          @get:Input abstract val lintQuiet: Property<Boolean>
          @get:Input abstract val lintAbortOnError: Property<Boolean>

          @TaskAction
          fun printInfo() {
            println("HAS_PROJECT_ANDROID=" + hasProjectAndroidExtension.get())
            println("COMPILE_SDK=" + compileSdkVal.get())
            println("MIN_SDK=" + minSdkVal.get())
            println("LINT_WARNINGS_AS_ERRORS=" + lintWarningsAsErrors.get())
            println("LINT_QUIET=" + lintQuiet.get())
            println("LINT_ABORT_ON_ERROR=" + lintAbortOnError.get())
          }
        }

        val androidTarget =
          (kotlin as ExtensionAware).extensions.getByType(KotlinMultiplatformAndroidLibraryTarget::class.java)

        tasks.register("inspectKmpConfig", InspectKmpTask::class.java) {
          hasProjectAndroidExtension.set(project.extensions.findByName("android") != null)
          compileSdkVal.set(androidTarget.compileSdk)
          minSdkVal.set(androidTarget.minSdk)
          lintWarningsAsErrors.set(androidTarget.lint.warningsAsErrors)
          lintQuiet.set(androidTarget.lint.quiet)
          lintAbortOnError.set(androidTarget.lint.abortOnError)
        }
        """
          .trimIndent()
      )

    val run1 =
      gradleRunner(root, emptyMap(), ":kmp-lib:inspectKmpConfig", "--configuration-cache", "--console=plain")
        .build()

    assertThat(run1.task(":kmp-lib:inspectKmpConfig")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
    assertThat(run1.output).contains("Configuration cache entry stored.")
    assertThat(run1.output).contains("HAS_PROJECT_ANDROID=false")
    assertThat(run1.output).contains("COMPILE_SDK=37")
    assertThat(run1.output).contains("MIN_SDK=23")
    assertThat(run1.output).contains("LINT_WARNINGS_AS_ERRORS=true")
    assertThat(run1.output).contains("LINT_QUIET=true")
    assertThat(run1.output).contains("LINT_ABORT_ON_ERROR=true")

    val run2 =
      gradleRunner(root, emptyMap(), ":kmp-lib:inspectKmpConfig", "--configuration-cache", "--console=plain")
        .build()

    assertThat(run2.task(":kmp-lib:inspectKmpConfig")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
    assertThat(run2.output).contains("Reusing configuration cache.")
    assertThat(run2.output).contains("HAS_PROJECT_ANDROID=false")
  }

  private fun readClassMajorVersion(bytes: ByteArray): Int {
    DataInputStream(bytes.inputStream()).use { input ->
      val magic = input.readInt()
      check(magic == 0xCAFEBABE.toInt()) {
        "Invalid class file magic: 0x${magic.toString(16)}"
      }
      input.readUnsignedShort() // minor_version
      return input.readUnsignedShort()
    }
  }

  private fun readJarClassMajorVersions(jarFile: File): Map<String, Int> {
    val versions = linkedMapOf<String, Int>()
    ZipInputStream(jarFile.inputStream().buffered()).use { zip ->
      var entry = zip.nextEntry
      while (entry != null) {
        if (!entry.isDirectory && entry.name.endsWith(".class")) {
          versions[entry.name] = readClassMajorVersion(zip.readBytes())
        }
        entry = zip.nextEntry
      }
    }
    return versions
  }

  private fun readDirClassMajorVersions(classesDir: File): Map<String, Int> {
    val versions = linkedMapOf<String, Int>()
    classesDir
      .walkTopDown()
      .filter { it.isFile && it.name.endsWith(".class") }
      .forEach { classFile ->
        val rel = classesDir.toPath().relativize(classFile.toPath()).toString().replace('\\', '/')
        versions[rel] = readClassMajorVersion(classFile.readBytes())
      }
    return versions
  }

  @Test
  fun kmpLibraryPlugin_keepsJvmToolchain21_andEmitsJava11BytecodeForJvmAndAndroid() {
    val root = tempFolder.newFolder("kmp-jvm11-fixture")
    setupSyntheticSettings(root, ":kmp-lib", ":kmp-desktop", ":kmp-consumer")

    val libDir = File(root, "kmp-lib").apply { mkdirs() }
    File(libDir, "src/commonMain/kotlin/com/bumptech/glide/test/kmp").apply { mkdirs() }.also { dir ->
      File(dir, "InlineHelper.kt")
        .writeText(
          """
          package com.bumptech.glide.test.kmp

          class InlineHelper {
            inline fun <T> runInline(block: () -> T): T = block()
          }
          """
            .trimIndent() + "\n"
        )
    }
    File(libDir, "build.gradle.kts")
      .writeText(
        """
        import com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget
        import org.gradle.api.DefaultTask
        import org.gradle.api.plugins.ExtensionAware
        import org.gradle.api.plugins.JavaPluginExtension
        import org.gradle.api.provider.Property
        import org.gradle.api.tasks.Input
        import org.gradle.api.tasks.TaskAction
        import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
        import org.jetbrains.kotlin.gradle.targets.jvm.KotlinJvmTarget
        import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile

        plugins {
          id("glide.kmp.library")
        }

        kotlin {
          jvm()
          (this as ExtensionAware).extensions.configure(KotlinMultiplatformAndroidLibraryTarget::class.java) {
            namespace = "com.bumptech.glide.test.kmp.lib"
          }
        }

        abstract class InspectJvmAlignmentTask : DefaultTask() {
          @get:Input abstract val javaToolchainVersion: Property<Int>
          @get:Input abstract val jvmTaskToolchainVersion: Property<String>
          @get:Input abstract val jvmTargetOption: Property<String>
          @get:Input abstract val androidTargetOption: Property<String>
          @get:Input abstract val compileJvmTaskTarget: Property<String>
          @get:Input abstract val compileTestJvmTaskTarget: Property<String>
          @get:Input abstract val compileAndroidTaskTarget: Property<String>

          @TaskAction
          fun printInfo() {
            println("JAVA_TOOLCHAIN=" + javaToolchainVersion.get())
            println("KOTLIN_TASK_TOOLCHAIN=" + jvmTaskToolchainVersion.get())
            println("JVM_TARGET_OPTION=" + jvmTargetOption.get())
            println("ANDROID_TARGET_OPTION=" + androidTargetOption.get())
            println("COMPILE_JVM_TASK_TARGET=" + compileJvmTaskTarget.get())
            println("COMPILE_TEST_JVM_TASK_TARGET=" + compileTestJvmTaskTarget.get())
            println("COMPILE_ANDROID_TASK_TARGET=" + compileAndroidTaskTarget.get())
          }
        }

        val kotlinExt = extensions.getByType(KotlinMultiplatformExtension::class.java)
        val javaExt = extensions.getByType(JavaPluginExtension::class.java)
        val jvmTargetObj = kotlinExt.targets.withType(KotlinJvmTarget::class.java).single()
        val androidTarget =
          (kotlin as ExtensionAware).extensions.getByType(KotlinMultiplatformAndroidLibraryTarget::class.java)
        val compileJvmTask = tasks.named("compileKotlinJvm", KotlinJvmCompile::class.java)
        val compileTestJvmTask = tasks.named("compileTestKotlinJvm", KotlinJvmCompile::class.java)
        val compileAndroidTask = tasks.named("compileAndroidMain", KotlinJvmCompile::class.java)

        tasks.register("inspectJvmAlignment", InspectJvmAlignmentTask::class.java) {
          javaToolchainVersion.set(javaExt.toolchain.languageVersion.map { it.asInt() })
          jvmTaskToolchainVersion.set(
            compileJvmTask
              .flatMap { it.kotlinJavaToolchainProvider.flatMap { tc -> tc.javaVersion } }
              .map { it.majorVersion }
          )
          jvmTargetOption.set(jvmTargetObj.compilerOptions.jvmTarget.map { it.target })
          androidTargetOption.set(androidTarget.compilerOptions.jvmTarget.map { it.target })
          compileJvmTaskTarget.set(compileJvmTask.flatMap { it.compilerOptions.jvmTarget }.map { it.target })
          compileTestJvmTaskTarget.set(
            compileTestJvmTask.flatMap { it.compilerOptions.jvmTarget }.map { it.target }
          )
          compileAndroidTaskTarget.set(
            compileAndroidTask.flatMap { it.compilerOptions.jvmTarget }.map { it.target }
          )
        }
        """
          .trimIndent() + "\n"
      )

    val desktopDir = File(root, "kmp-desktop").apply { mkdirs() }
    File(desktopDir, "src/commonMain/kotlin/com/bumptech/glide/test/desktop").apply { mkdirs() }.also { dir ->
      File(dir, "DesktopSample.kt")
        .writeText(
          """
          package com.bumptech.glide.test.desktop

          class DesktopSample {
            fun label(): String = "desktop"
          }
          """
            .trimIndent() + "\n"
        )
    }
    File(desktopDir, "build.gradle.kts")
      .writeText(
        """
        import com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget
        import org.gradle.api.plugins.ExtensionAware

        plugins {
          id("glide.kmp.library")
        }

        kotlin {
          jvm("desktop")
          (this as ExtensionAware).extensions.configure(KotlinMultiplatformAndroidLibraryTarget::class.java) {
            namespace = "com.bumptech.glide.test.kmp.desktop"
          }
        }
        """
          .trimIndent() + "\n"
      )

    val consumerDir = File(root, "kmp-consumer").apply { mkdirs() }
    File(consumerDir, "src/commonMain/kotlin/com/bumptech/glide/test/consumer").apply { mkdirs() }.also { dir ->
      File(dir, "InlineConsumer.kt")
        .writeText(
          """
          package com.bumptech.glide.test.consumer

          import com.bumptech.glide.test.kmp.InlineHelper

          class InlineConsumer {
            fun execute(): String = InlineHelper().runInline { "ok" }
          }
          """
            .trimIndent() + "\n"
        )
    }
    File(consumerDir, "build.gradle.kts")
      .writeText(
        """
        import com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget
        import org.gradle.api.plugins.ExtensionAware
        import org.jetbrains.kotlin.gradle.dsl.JvmTarget
        import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile

        plugins {
          id("glide.kmp.library")
        }

        kotlin {
          jvm { compilerOptions { jvmTarget.set(JvmTarget.JVM_11) } }
          (this as ExtensionAware).extensions.configure(KotlinMultiplatformAndroidLibraryTarget::class.java) {
            namespace = "com.bumptech.glide.test.kmp.consumer"
          }
          sourceSets {
            commonMain.dependencies {
              implementation(project(":kmp-lib"))
            }
          }
        }

        tasks.withType<KotlinJvmCompile>().configureEach {
          compilerOptions { jvmTarget.set(JvmTarget.JVM_11) }
        }
        """
          .trimIndent() + "\n"
      )

    val buildArgs =
      arrayOf(
        ":kmp-lib:inspectJvmAlignment",
        ":kmp-lib:jvmJar",
        ":kmp-lib:compileAndroidMain",
        ":kmp-desktop:desktopJar",
        ":kmp-desktop:compileAndroidMain",
        ":kmp-consumer:compileKotlinJvm",
        ":kmp-consumer:compileAndroidMain",
        "--configuration-cache",
        "--console=plain",
      )

    val run1 = gradleRunner(root, emptyMap(), *buildArgs).build()

    assertThat(run1.task(":kmp-lib:inspectJvmAlignment")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
    assertThat(run1.task(":kmp-lib:jvmJar")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
    assertThat(run1.task(":kmp-lib:compileAndroidMain")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
    assertThat(run1.task(":kmp-desktop:desktopJar")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
    assertThat(run1.task(":kmp-desktop:compileAndroidMain")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
    assertThat(run1.task(":kmp-consumer:compileKotlinJvm")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
    assertThat(run1.task(":kmp-consumer:compileAndroidMain")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
    assertThat(run1.output).contains("Configuration cache entry stored.")
    assertThat(run1.output).contains("JAVA_TOOLCHAIN=21")
    assertThat(run1.output).contains("KOTLIN_TASK_TOOLCHAIN=21")
    assertThat(run1.output).contains("JVM_TARGET_OPTION=11")
    assertThat(run1.output).contains("ANDROID_TARGET_OPTION=11")
    assertThat(run1.output).contains("COMPILE_JVM_TASK_TARGET=11")
    assertThat(run1.output).contains("COMPILE_TEST_JVM_TASK_TARGET=11")
    assertThat(run1.output).contains("COMPILE_ANDROID_TASK_TARGET=11")

    val libJvmJar = File(libDir, "build/libs/kmp-lib-jvm.jar")
    assertThat(libJvmJar.isFile).isTrue()
    val libJvmVersions = readJarClassMajorVersions(libJvmJar)
    assertThat(libJvmVersions).isNotEmpty()
    assertThat(libJvmVersions.values.toSet()).containsExactly(55)

    val libAndroidClassesDir = File(libDir, "build/classes/kotlin/android/main")
    val libAndroidVersions = readDirClassMajorVersions(libAndroidClassesDir)
    assertThat(libAndroidVersions).isNotEmpty()
    assertThat(libAndroidVersions.values.toSet()).containsExactly(55)

    val desktopJar = File(desktopDir, "build/libs/kmp-desktop-desktop.jar")
    assertThat(desktopJar.isFile).isTrue()
    val desktopVersions = readJarClassMajorVersions(desktopJar)
    assertThat(desktopVersions).isNotEmpty()
    assertThat(desktopVersions.values.toSet()).containsExactly(55)

    val desktopAndroidClassesDir = File(desktopDir, "build/classes/kotlin/android/main")
    val desktopAndroidVersions = readDirClassMajorVersions(desktopAndroidClassesDir)
    assertThat(desktopAndroidVersions).isNotEmpty()
    assertThat(desktopAndroidVersions.values.toSet()).containsExactly(55)

    val run2 = gradleRunner(root, emptyMap(), *buildArgs).build()

    assertThat(run2.task(":kmp-lib:inspectJvmAlignment")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
    assertThat(run2.output).contains("Reusing configuration cache.")
  }

  @Test
  fun glideBaseExtension_controlsWarningsAsErrors_ktfmt_andGhaTestScaling() {
    val root = tempFolder.newFolder("base-fixture")
    setupSyntheticSettings(root, ":strict-java", ":lenient-java", ":kotlin-mod")

    val strictDir = File(root, "strict-java").apply { mkdirs() }
    File(strictDir, "src/main/java/example").mkdirs()
    File(strictDir, "src/main/java/example/WarnSample.java")
      .writeText(
        """
        package example;
        import java.util.ArrayList;
        import java.util.List;
        public class WarnSample {
          public void rawList() {
            List list = new ArrayList();
          }
        }
        """
          .trimIndent()
      )
    File(strictDir, "build.gradle.kts")
      .writeText(
        """
        import com.bumptech.glide.buildlogic.convention.glideTestJvmMemorySize
        import org.gradle.api.DefaultTask
        import org.gradle.api.provider.Property
        import org.gradle.api.tasks.Input
        import org.gradle.api.tasks.TaskAction
        import org.gradle.api.tasks.testing.Test

        plugins {
          id("glide.java.library")
        }

        abstract class PrintTestSettingsTask : DefaultTask() {
          @get:Input abstract val heap: Property<String>
          @get:Input abstract val forks: Property<Int>
          @get:Input abstract val helperHeap: Property<String>

          @get:Input abstract val launcherVersion: Property<Int>

          @TaskAction
          fun run() {
            println("TEST_HEAP=" + heap.get())
            println("TEST_FORKS=" + forks.get())
            println("HELPER_HEAP=" + helperHeap.get())
            println("TEST_LAUNCHER_VERSION=" + launcherVersion.get())
          }
        }

        val testTask = tasks.named("test", Test::class.java).get()
        val helperHeapProvider = glideTestJvmMemorySize()
        tasks.register("printTestSettings", PrintTestSettingsTask::class.java) {
          heap.set(testTask.maxHeapSize ?: "")
          forks.set(testTask.maxParallelForks)
          helperHeap.set(helperHeapProvider)
          launcherVersion.set(testTask.javaLauncher.map { it.metadata.languageVersion.asInt() })
        }
        """
          .trimIndent()
      )

    val lenientDir = File(root, "lenient-java").apply { mkdirs() }
    File(lenientDir, "src/main/java/example").mkdirs()
    File(lenientDir, "src/main/java/example/WarnSample.java")
      .writeText(
        """
        package example;
        import java.util.ArrayList;
        import java.util.List;
        public class WarnSample {
          public void rawList() {
            List list = new ArrayList();
          }
        }
        """
          .trimIndent()
      )
    File(lenientDir, "build.gradle.kts")
      .writeText(
        """
        plugins {
          id("glide.java.library")
        }

        glideBase {
          warningsAsErrors.set(false)
          enableKtfmt.set(false)
        }
        """
          .trimIndent()
      )

    val kotlinDir = File(root, "kotlin-mod").apply { mkdirs() }
    File(kotlinDir, "src/main/kotlin/example").mkdirs()
    // Intentionally valid but violates ktfmt kotlinLangStyle formatting (extra spaces)
    File(kotlinDir, "src/main/kotlin/example/Sample.kt")
      .writeText("package example\n\nclass Sample {   fun x(   ): Int = 1   }\n")
    File(kotlinDir, "build.gradle.kts")
      .writeText(
        """
        plugins {
          id("glide.kotlin.jvm")
        }
        """
          .trimIndent()
      )

    // 1. Strict Java fails with -Werror on compiler warnings
    val strictFail =
      gradleRunner(root, emptyMap(), ":strict-java:compileJava", "--console=plain").buildAndFail()
    assertThat(strictFail.output).contains("warnings found and -Werror specified")

    // 2. -PDISABLE_ERROR_PRONE switches -Werror -> -nowarn and allows compileJava to pass
    val disableEpPass =
      gradleRunner(
          root,
          emptyMap(),
          ":strict-java:compileJava",
          "-PDISABLE_ERROR_PRONE",
          "--console=plain",
        )
        .build()
    assertThat(disableEpPass.task(":strict-java:compileJava")?.outcome).isEqualTo(TaskOutcome.SUCCESS)

    // 3. Lenient Java (warningsAsErrors = false) succeeds without -Werror / -Xlint:all
    val lenientPass =
      gradleRunner(
          root,
          emptyMap(),
          ":lenient-java:compileJava",
          "--console=plain",
        )
        .build()
    assertThat(lenientPass.task(":lenient-java:compileJava")?.outcome).isEqualTo(TaskOutcome.SUCCESS)

    // 4. ktfmt enabled by default catches formatting violations on :kotlin-mod;
    //    enableKtfmt=false skips ktfmtCheckMain even with unformatted Kotlin sources
    val ktfmtFail =
      gradleRunner(root, emptyMap(), ":kotlin-mod:ktfmtCheck", "--console=plain").buildAndFail()
    assertThat(ktfmtFail.output).contains("Sample.kt")

    File(kotlinDir, "build.gradle.kts")
      .writeText(
        """
        import org.gradle.api.DefaultTask
        import org.gradle.api.provider.Property
        import org.gradle.api.tasks.Input
        import org.gradle.api.tasks.TaskAction
        import org.gradle.api.tasks.testing.Test

        plugins {
          id("glide.kotlin.jvm")
        }

        glideBase {
          enableKtfmt.set(false)
        }

        abstract class PrintLauncherTask : DefaultTask() {
          @get:Input abstract val launcherVersion: Property<Int>
          @TaskAction fun run() { println("KOTLIN_TEST_LAUNCHER=" + launcherVersion.get()) }
        }
        val kotlinTestTask = tasks.named("test", Test::class.java).get()
        tasks.register("printLauncher", PrintLauncherTask::class.java) {
          launcherVersion.set(kotlinTestTask.javaLauncher.map { it.metadata.languageVersion.asInt() })
        }
        """
          .trimIndent()
      )
    val ktfmtSkipped =
      gradleRunner(root, emptyMap(), ":kotlin-mod:ktfmtCheck", ":kotlin-mod:printLauncher", "--console=plain").build()
    assertThat(ktfmtSkipped.task(":kotlin-mod:ktfmtCheckMain")?.outcome)
      .isEqualTo(TaskOutcome.SKIPPED)
    assertThat(ktfmtSkipped.task(":kotlin-mod:ktfmtCheck")?.outcome)
      .isEqualTo(TaskOutcome.UP_TO_DATE)
    assertThat(ktfmtSkipped.output).contains("KOTLIN_TEST_LAUNCHER=21")

    // 5. GITHUB_ACTIONS unset -> 4096M heap; GITHUB_ACTIONS=true -> 2048M heap & maxParallelForks=1
    val localHeapRes =
      gradleRunner(
          root,
          mapOf("GITHUB_ACTIONS" to null),
          ":strict-java:printTestSettings",
          "--console=plain",
        )
        .build()
    assertThat(localHeapRes.output).contains("TEST_HEAP=4096M")
    assertThat(localHeapRes.output).contains("HELPER_HEAP=4096M")
    assertThat(localHeapRes.output).contains("TEST_LAUNCHER_VERSION=21")

    val ghaHeapRes =
      gradleRunner(
          root,
          mapOf("GITHUB_ACTIONS" to "true"),
          ":strict-java:printTestSettings",
          "--console=plain",
        )
        .build()
    assertThat(ghaHeapRes.output).contains("TEST_HEAP=2048M")
    assertThat(ghaHeapRes.output).contains("TEST_FORKS=1")
    assertThat(ghaHeapRes.output).contains("HELPER_HEAP=2048M")
  }

  @Test
  fun conventionPluginsAndRootBuild_containZeroForbiddenPatterns_andZeroGroovyFiles() {
    val repoRoot = findRepoRoot()
    val conventionDir = File(repoRoot, "build-logic/convention/src/main/kotlin")
    assertThat(conventionDir.isDirectory).isTrue()

    val rootBuildFile = File(repoRoot, "build.gradle.kts")
    assertThat(rootBuildFile.isFile).isTrue()
    assertThat(File(repoRoot, "build.gradle").exists()).isFalse()

    val rawRoot = rootBuildFile.readText()
    val beginMarker = "/" + "/ BEGIN verifyBuildHygiene"
    val endMarker = "/" + "/ END verifyBuildHygiene"
    val beginIdx = rawRoot.indexOf(beginMarker)
    val endIdx = rawRoot.indexOf(endMarker)
    assertThat(beginIdx).isAtLeast(0)
    assertThat(endIdx).isGreaterThan(beginIdx)
    val rootWithoutVerify =
      rawRoot.substring(0, beginIdx) + rawRoot.substring(endIdx + endMarker.length)

    val filesToCheck = mutableListOf<Pair<String, String>>()
    filesToCheck.add("build.gradle.kts" to stripComments(rootWithoutVerify))

    Files.walkFileTree(
      conventionDir.toPath(),
      object : SimpleFileVisitor<Path>() {
        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
          val name = file.fileName.toString()
          if (name.endsWith(".gradle.kts") || name.endsWith(".kt")) {
            val rel = repoRoot.toPath().relativize(file).toString().replace('\\', '/')
            filesToCheck.add(rel to stripComments(Files.readString(file)))
          }
          return FileVisitResult.CONTINUE
        }
      },
    )

    val forbiddenSubprojects = "subprojects" + " {"
    val forbiddenAllprojects = "allprojects" + " {"
    val forbiddenExtra = "rootProject." + "extra"
    val forbiddenHasProp = "hasProperty" + "(\"android\")"
    val forbiddenAfterEval = "after" + "Evaluate"
    val forbiddenSysGetenv = "System.getenv" + "(\"GITHUB_ACTIONS\")"

    for ((rel, code) in filesToCheck) {
      com.google.common.truth.Truth.assertWithMessage(rel).that(code).doesNotContain(forbiddenSubprojects)
      com.google.common.truth.Truth.assertWithMessage(rel).that(code).doesNotContain(forbiddenAllprojects)
      com.google.common.truth.Truth.assertWithMessage(rel).that(code).doesNotContain(forbiddenExtra)
      com.google.common.truth.Truth.assertWithMessage(rel).that(code).doesNotContain(forbiddenHasProp)
      com.google.common.truth.Truth.assertWithMessage(rel).that(code).doesNotContain(forbiddenAfterEval)
      com.google.common.truth.Truth.assertWithMessage(rel).that(code).doesNotContain(forbiddenSysGetenv)
      com.google.common.truth.Truth.assertWithMessage(rel).that(code).doesNotContain("se.bjurr.violations")
      com.google.common.truth.Truth.assertWithMessage(rel)
        .that(code)
        .doesNotContain("binary-compatibility-validator")
      com.google.common.truth.Truth.assertWithMessage(rel)
        .that(code)
        .doesNotContain("withGroovyBuilder")
      com.google.common.truth.Truth.assertWithMessage(rel)
        .that(code)
        .doesNotContain("DokkaTaskPartial")
      com.google.common.truth.Truth.assertWithMessage(rel)
        .that(code)
        .doesNotContain("DokkaMultiModuleTask")
    }

    val tomlText = File(repoRoot, "gradle/libs.versions.toml").readText()
    assertThat(tomlText).doesNotContain("se.bjurr.violations")
    assertThat(tomlText).doesNotContain("binary-compatibility-validator")
    assertThat(File(repoRoot, "library/pmd").exists()).isFalse()
    assertThat(File(repoRoot, "scripts/abi-compat.gradle.kts").exists()).isFalse()
    assertThat(File(repoRoot, "scripts/upload.gradle.kts").exists()).isFalse()

    val groovyFiles = mutableListOf<String>()
    val rootPath = repoRoot.toPath()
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
          if (file.fileName.toString().endsWith(".gradle")) {
            groovyFiles.add(rootPath.relativize(file).toString().replace('\\', '/'))
          }
          return FileVisitResult.CONTINUE
        }
      },
    )
    assertThat(groovyFiles).isEmpty()
  }

  @Test
  fun qualityJavaPlugin_enforcesCheckstyleErrorProneAndLazyPmd_withConfigurationCache() {
    val root = tempFolder.newFolder("quality-java-fixture")
    setupSyntheticSettings(root, ":android-lib")
    val repoRoot = findRepoRoot()
    File(repoRoot, "checkstyle.xml").copyTo(File(root, "checkstyle.xml"))
    File(repoRoot, "checkstyle_suppressions.xml").copyTo(File(root, "checkstyle_suppressions.xml"))

    val libDir = File(root, "android-lib").apply { mkdirs() }
    File(libDir, "src/main/java/example").mkdirs()
    File(libDir, "src/main/java/example/CleanSample.java")
      .writeText(
        """
        package example;

        /** Clean Java sample for Checkstyle and PMD verification. */
        public final class CleanSample {
          private CleanSample() {}

          public static int add(int left, int right) {
            return left + right;
          }
        }
        """
          .trimIndent() + "\n"
      )
    File(libDir, "pmd-ruleset.xml")
      .writeText(
        """
        <?xml version="1.0" encoding="UTF-8"?>
        <ruleset name="TestPMD" xmlns="http://pmd.sourceforge.net/ruleset/2.0.0"
                 xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                 xsi:schemaLocation="http://pmd.sourceforge.net/ruleset/2.0.0 http://pmd.sourceforge.net/ruleset_2_0_0.xsd">
          <description>Minimal PMD ruleset</description>
          <rule ref="category/java/bestpractices.xml/UnusedFormalParameter"/>
        </ruleset>
        """
          .trimIndent()
      )
    File(libDir, "build.gradle.kts")
      .writeText(
        """
        plugins {
          id("glide.android.library")
        }

        glideJavaQuality {
          enableErrorProne.set(true)
          enablePmd.set(true)
          pmdRuleSetFile.set(layout.projectDirectory.file("pmd-ruleset.xml"))
        }

        android {
          namespace = "com.bumptech.glide.test.qualityjava"
        }
        """
          .trimIndent()
      )

    val run1 =
      gradleRunner(
          root,
          emptyMap(),
          ":android-lib:checkstyle",
          ":android-lib:pmd",
          "--configuration-cache",
          "--console=plain",
        )
        .build()
    assertThat(run1.task(":android-lib:checkstyle")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
    assertThat(run1.task(":android-lib:pmd")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
    assertThat(run1.output).contains("Configuration cache entry stored.")

    val run2 =
      gradleRunner(
          root,
          emptyMap(),
          ":android-lib:checkstyle",
          ":android-lib:pmd",
          "--configuration-cache",
          "--console=plain",
        )
        .build()
    assertThat(run2.output).contains("Reusing configuration cache.")

    // Introduce a PMD UnusedFormalParameter violation and verify ignoreFailures = false fails the build.
    File(libDir, "src/main/java/example/CleanSample.java")
      .writeText(
        """
        package example;

        /** Sample with an unused private parameter for PMD verification. */
        public final class CleanSample {
          private CleanSample() {}

          private static int unusedParam(int left, int unused) {
            return left;
          }

          public static int call(int value) {
            return unusedParam(value, 0);
          }
        }
        """
          .trimIndent() + "\n"
      )
    val pmdFail =
      gradleRunner(root, emptyMap(), ":android-lib:pmd", "--console=plain").buildAndFail()
    assertThat(pmdFail.task(":android-lib:pmd")?.outcome).isEqualTo(TaskOutcome.FAILED)
  }

  @Test
  fun qualityKotlinPlugin_enforcesWerrorDetektAndKtfmt_withConfigurationCache() {
    val root = tempFolder.newFolder("quality-kotlin-fixture")
    setupSyntheticSettings(root, ":kt-mod")
    val repoRoot = findRepoRoot()
    File(root, "config/detekt").mkdirs()
    File(repoRoot, "config/detekt/detekt.yml").copyTo(File(root, "config/detekt/detekt.yml"))

    val ktDir = File(root, "kt-mod").apply { mkdirs() }
    File(ktDir, "src/main/kotlin/example").mkdirs()
    File(ktDir, "src/main/kotlin/example/Sample.kt")
      .writeText(
        """
        package example

        class Sample(private val prefix: String) {
            fun greet(name: String): String = "${'$'}prefix ${'$'}name"
        }
        """
          .trimIndent() + "\n"
      )
    File(ktDir, "build.gradle.kts")
      .writeText(
        """
        plugins { id("glide.kotlin.jvm") }

        kotlin { jvmToolchain(21) }
        """
          .trimIndent() + "\n"
      )

    val run1 =
      gradleRunner(
          root,
          emptyMap(),
          ":kt-mod:compileKotlin",
          ":kt-mod:detekt",
          ":kt-mod:ktfmtCheck",
          "--configuration-cache",
          "--console=plain",
        )
        .build()
    assertThat(run1.task(":kt-mod:compileKotlin")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
    assertThat(run1.task(":kt-mod:detekt")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
    assertThat(run1.task(":kt-mod:ktfmtCheck")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
    assertThat(run1.output).contains("Configuration cache entry stored.")

    val run2 =
      gradleRunner(
          root,
          emptyMap(),
          ":kt-mod:compileKotlin",
          ":kt-mod:detekt",
          ":kt-mod:ktfmtCheck",
          "--configuration-cache",
          "--console=plain",
        )
        .build()
    assertThat(run2.output).contains("Reusing configuration cache.")

    // Introduce a Kotlin compiler warning (unnecessary safe call) and verify -Werror fails compilation.
    File(ktDir, "src/main/kotlin/example/Sample.kt")
      .writeText(
        """
        package example

        class Sample(private val prefix: String) {
            fun greet(name: String): String = "${'$'}prefix ${'$'}{name?.length}"
        }
        """
          .trimIndent() + "\n"
      )
    val werrorFail =
      gradleRunner(root, emptyMap(), ":kt-mod:compileKotlin", "--console=plain").buildAndFail()
    assertThat(werrorFail.output).contains("warnings found and -Werror specified")
  }

  @Test
  fun qualityKotlinPlugin_executesKtfmtOnAgp9BuiltInKotlinAndroidModule_withConfigurationCache() {
    val root = tempFolder.newFolder("agp9-android-ktfmt-fixture")
    setupSyntheticSettings(root, ":android-kt")
    val repoRoot = findRepoRoot()
    File(root, "config/detekt").mkdirs()
    File(repoRoot, "config/detekt/detekt.yml").copyTo(File(root, "config/detekt/detekt.yml"))

    val androidDir = File(root, "android-kt").apply { mkdirs() }
    File(androidDir, "src/main/java/example").mkdirs()
    File(androidDir, "src/main/kotlin/example").mkdirs()
    File(androidDir, "src/test/java/example").mkdirs()
    File(androidDir, "src/androidTest/java/example").mkdirs()

    val mainSample = File(androidDir, "src/main/java/example/MainSample.kt")
    mainSample.writeText(
      """
      package example

      class MainSample {
        fun value(): Int = 1
      }
      """
        .trimIndent() + "\n"
    )
    File(androidDir, "src/main/kotlin/example/KotlinDirSample.kt")
      .writeText(
        """
        package example

        class KotlinDirSample {
            fun value(): Int = 2
        }
        """
          .trimIndent() + "\n"
      )
    File(androidDir, "src/test/java/example/UnitTestSample.kt")
      .writeText(
        """
        package example

        class UnitTestSample {
            fun value(): Int = 3
        }
        """
          .trimIndent() + "\n"
      )
    val androidTestSample = File(androidDir, "src/androidTest/java/example/AndroidTestSample.kt")
    androidTestSample.writeText(
      """
      package example

      class AndroidTestSample {
        fun value(): Int = 4
      }
      """
        .trimIndent() + "\n"
    )
    val buildFile = File(androidDir, "build.gradle.kts")
    buildFile.writeText(
      """
      plugins {
          id("glide.android.library")
          id("glide.quality.kotlin")
      }

      android { namespace = "com.bumptech.glide.test.androidktfmt" }
      """
        .trimIndent() + "\n"
    )

    val initialFail =
      gradleRunner(
          root,
          emptyMap(),
          ":android-kt:ktfmtCheck",
          "--info",
          "--continue",
          "--console=plain",
        )
        .buildAndFail()
    assertThat(initialFail.task(":android-kt:ktfmtCheckMain")?.outcome)
      .isEqualTo(TaskOutcome.FAILED)
    assertThat(initialFail.task(":android-kt:ktfmtCheckAndroidTest")?.outcome)
      .isEqualTo(TaskOutcome.FAILED)
    assertThat(initialFail.task(":android-kt:ktfmtCheckTest")?.outcome)
      .isEqualTo(TaskOutcome.SUCCESS)
    assertThat(initialFail.task(":android-kt:ktfmtCheckScripts")?.outcome)
      .isEqualTo(TaskOutcome.SUCCESS)
    assertThat(initialFail.output).contains("[ktfmt] Invalid formatting for: ${mainSample.path}")
    assertThat(initialFail.output)
      .contains("[ktfmt] Invalid formatting for: ${androidTestSample.path}")
    assertThat(initialFail.output).contains("KotlinDirSample.kt")
    assertThat(initialFail.output).contains("UnitTestSample.kt")
    assertThat(initialFail.output).contains("build.gradle.kts")

    val formatRun =
      gradleRunner(root, emptyMap(), ":android-kt:ktfmtFormat", "--console=plain").build()
    assertThat(formatRun.task(":android-kt:ktfmtFormatMain")?.outcome)
      .isEqualTo(TaskOutcome.SUCCESS)
    assertThat(formatRun.task(":android-kt:ktfmtFormatAndroidTest")?.outcome)
      .isEqualTo(TaskOutcome.SUCCESS)

    val run1 =
      gradleRunner(
          root,
          emptyMap(),
          ":android-kt:ktfmtCheck",
          "--rerun-tasks",
          "--info",
          "--configuration-cache",
          "--console=plain",
        )
        .build()
    assertThat(run1.task(":android-kt:ktfmtCheckMain")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
    assertThat(run1.task(":android-kt:ktfmtCheckTest")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
    assertThat(run1.task(":android-kt:ktfmtCheckAndroidTest")?.outcome)
      .isEqualTo(TaskOutcome.SUCCESS)
    assertThat(run1.task(":android-kt:ktfmtCheckScripts")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
    assertThat(run1.output).contains("[ktfmt] Valid formatting for: ${mainSample.path}")
    assertThat(run1.output).contains("[ktfmt] Valid formatting for: ${androidTestSample.path}")
    assertThat(run1.output).contains("Configuration cache entry stored.")

    val run2 =
      gradleRunner(
          root,
          emptyMap(),
          ":android-kt:ktfmtCheck",
          "--configuration-cache",
          "--console=plain",
        )
        .build()
    assertThat(run2.output).contains("Reusing configuration cache.")

    // Verify glideBase { enableKtfmt.set(false) } skips the registered Android ktfmt tasks.
    mainSample.writeText(
      """
      package example

      class MainSample {
        fun value(): Int = 1
      }
      """
        .trimIndent() + "\n"
    )
    buildFile.writeText(
      """
      plugins {
          id("glide.android.library")
          id("glide.quality.kotlin")
      }

      glideBase {
          enableKtfmt.set(false)
      }

      android {
          namespace = "com.bumptech.glide.test.androidktfmt"
      }
      """
        .trimIndent() + "\n"
    )
    val disabledRun =
      gradleRunner(
          root,
          emptyMap(),
          ":android-kt:ktfmtCheck",
          "--configuration-cache",
          "--console=plain",
        )
        .build()
    assertThat(disabledRun.task(":android-kt:ktfmtCheckMain")?.outcome)
      .isEqualTo(TaskOutcome.SKIPPED)
    assertThat(disabledRun.task(":android-kt:ktfmtCheckAndroidTest")?.outcome)
      .isEqualTo(TaskOutcome.SKIPPED)
  }

  @Test
  fun qualityKotlinPlugin_wiresDetektToAndroidTestTasks_withConfigurationCache() {
    val root = tempFolder.newFolder("agp9-android-detekt-fixture")
    setupSyntheticSettings(root, ":android-kt")
    val repoRoot = findRepoRoot()
    File(root, "config/detekt").mkdirs()
    File(repoRoot, "config/detekt/detekt.yml").copyTo(File(root, "config/detekt/detekt.yml"))

    val androidDir = File(root, "android-kt").apply { mkdirs() }
    File(androidDir, "src/main/java/example").mkdirs()
    File(androidDir, "src/androidTest/java/example").mkdirs()

    File(androidDir, "src/main/java/example/MainSample.kt")
      .writeText(
        """
        package example

        class MainSample {
            fun value(input: Int): Int = input + 1
        }
        """
          .trimIndent() + "\n"
      )
    val androidTestSample = File(androidDir, "src/androidTest/java/example/AndroidTestSample.kt")
    androidTestSample.writeText(
      """
      package example

      class AndroidTestSample {
          fun emptyHelperForDetekt() {}
      }
      """
        .trimIndent() + "\n"
    )
    File(androidDir, "build.gradle.kts")
      .writeText(
        """
        plugins {
            id("glide.android.library")
            id("glide.quality.kotlin")
        }

        android {
            namespace = "com.bumptech.glide.test.androiddetekt"
        }
        """
          .trimIndent() + "\n"
      )

    val detektFail =
      gradleRunner(root, emptyMap(), ":android-kt:detekt", "--console=plain").buildAndFail()
    assertThat(detektFail.task(":android-kt:detektDebugAndroidTest")?.outcome)
      .isEqualTo(TaskOutcome.FAILED)
    assertThat(detektFail.output).contains("EmptyFunctionBlock")

    androidTestSample.writeText(
      """
      package example

      class AndroidTestSample {
          fun helper(prefix: String, suffix: String): String = "${'$'}prefix-${'$'}suffix"
      }
      """
        .trimIndent() + "\n"
    )

    val run1 =
      gradleRunner(
          root,
          emptyMap(),
          ":android-kt:detekt",
          "--configuration-cache",
          "--console=plain",
        )
        .build()
    assertThat(run1.task(":android-kt:detektDebugAndroidTest")?.outcome)
      .isEqualTo(TaskOutcome.SUCCESS)
    assertThat(run1.task(":android-kt:detekt")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
    assertThat(run1.output).contains("Configuration cache entry stored.")

    val run2 =
      gradleRunner(
          root,
          emptyMap(),
          ":android-kt:detekt",
          "--configuration-cache",
          "--console=plain",
        )
        .build()
    assertThat(run2.output).contains("Reusing configuration cache.")
  }

  @Test
  fun apiCompatPlugin_registersJapicmpMetalavaAndApiCheckTasks_withConfigurationCache() {
    val root = tempFolder.newFolder("api-compat-fixture")
    setupSyntheticSettings(root, ":api-lib")
    File(root, "gradle.properties")
      .appendText("GROUP=com.github.bumptech.glide\nVERSION_NAME=5.0.10\n")

    val apiDir = File(root, "api-lib").apply { mkdirs() }
    File(apiDir, "gradle.properties").writeText("POM_ARTIFACT_ID=annotations\n")
    File(apiDir, "src/main/java/example").mkdirs()
    File(apiDir, "src/main/java/example/PublicApi.java")
      .writeText(
        """
        package example;

        public final class PublicApi {
          public String hello() {
            return "hello";
          }
        }
        """
          .trimIndent() + "\n"
      )
    File(apiDir, "build.gradle.kts")
      .writeText(
        """
        import org.gradle.api.DefaultTask
        import org.gradle.api.provider.ListProperty
        import org.gradle.api.tasks.Input
        import org.gradle.api.tasks.TaskAction

        plugins {
          id("glide.java.library")
          id("glide.api.compat")
        }

        glideApiCompat {
          enableMetalava.set(true)
        }

        abstract class VerifyApiTasksTask : DefaultTask() {
          @get:Input abstract val taskNames: ListProperty<String>

          @TaskAction
          fun printTasks() {
            println("API_TASKS=" + taskNames.get().sorted().joinToString(","))
          }
        }

        tasks.register("verifyApiTasks", VerifyApiTasksTask::class.java) {
          taskNames.set(
            listOf("japicmpCheck", "checkApi", "updateApi", "apiCheck").filter {
              project.tasks.names.contains(it)
            }
          )
        }
        """
          .trimIndent()
      )

    val run1 =
      gradleRunner(
          root,
          emptyMap(),
          ":api-lib:verifyApiTasks",
          "--configuration-cache",
          "--console=plain",
        )
        .build()
    assertThat(run1.task(":api-lib:verifyApiTasks")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
    assertThat(run1.output).contains("API_TASKS=apiCheck,checkApi,japicmpCheck,updateApi")
    assertThat(run1.output).contains("Configuration cache entry stored.")

    val run2 =
      gradleRunner(
          root,
          emptyMap(),
          ":api-lib:verifyApiTasks",
          "--configuration-cache",
          "--console=plain",
        )
        .build()
    assertThat(run2.output).contains("Reusing configuration cache.")
  }

  @Test
  fun legacyGlideModule_isRetired_withZeroConsumersAndZeroEvaluationDependsOn() {
    val repoRoot = findRepoRoot()
    val legacyModulePath = ":" + "glide"
    val legacyProjDouble = "project(" + "\"$legacyModulePath\")"
    val legacyProjSingle = "project(" + "'$legacyModulePath')"
    val legacyTaskPrefix = legacyModulePath + ":"
    val eagerEvalToken = "evaluation" + "DependsOn"

    // 1. glide/ directory must not exist
    assertThat(File(repoRoot, "glide").exists()).isFalse()

    // 2. settings.gradle.kts must not include the retired legacy module (double or single quotes)
    val settingsFile = File(repoRoot, "settings.gradle.kts")
    assertThat(settingsFile.isFile).isTrue()
    val settingsCode = stripComments(settingsFile.readText())
    val includeLegacyPattern =
      Pattern.compile("\\binclude\\(\\s*[\"']" + Pattern.quote(legacyModulePath) + "[\"']\\s*\\)")
    assertThat(includeLegacyPattern.matcher(settingsCode).find()).isFalse()

    // 3. All three migrated test modules must depend on :library and not the retired module
    listOf(
        "annotation/ksp/test/build.gradle.kts",
        "annotation/ksp/integrationtest/build.gradle.kts",
        "annotation/compiler/test/build.gradle.kts",
      )
      .forEach { relPath ->
        val buildFile = File(repoRoot, relPath)
        assertThat(buildFile.isFile).isTrue()
        val raw = buildFile.readText()
        val code = stripComments(raw)
        com.google.common.truth.Truth.assertWithMessage(relPath)
          .that(
            Pattern.compile("\\btestImplementation\\(\\s*project\\(\\s*\":library\"\\s*\\)\\s*\\)")
              .matcher(code)
              .find()
          )
          .isTrue()
        com.google.common.truth.Truth.assertWithMessage(relPath).that(raw).doesNotContain(legacyProjDouble)
        com.google.common.truth.Truth.assertWithMessage(relPath).that(raw).doesNotContain(legacyProjSingle)
        com.google.common.truth.Truth.assertWithMessage(relPath).that(raw).doesNotContain(legacyTaskPrefix)
      }

    // 4. Zero .gradle / .gradle.kts build files across the repo reference legacy module or eager cross-project evaluation
    val rootPath = repoRoot.toPath()
    val scannedBuildFiles = mutableListOf<Path>()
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
          if (fileName.endsWith(".gradle") || fileName.endsWith(".gradle.kts")) {
            scannedBuildFiles.add(file)
          }
          return FileVisitResult.CONTINUE
        }
      },
    )
    assertThat(scannedBuildFiles).isNotEmpty()
    for (file in scannedBuildFiles) {
      val rel = rootPath.relativize(file).toString().replace('\\', '/')
      val content = Files.readString(file)
      com.google.common.truth.Truth.assertWithMessage(rel).that(content).doesNotContain(legacyProjDouble)
      com.google.common.truth.Truth.assertWithMessage(rel).that(content).doesNotContain(legacyProjSingle)
      com.google.common.truth.Truth.assertWithMessage(rel).that(content).doesNotContain(legacyTaskPrefix)
      com.google.common.truth.Truth.assertWithMessage(rel)
        .that(content)
        .doesNotContain(eagerEvalToken)
    }

    // 5. .github/workflows/build.yml must not reference legacy module projects or tasks
    val workflowFile = File(repoRoot, ".github/workflows/build.yml")
    assertThat(workflowFile.isFile).isTrue()
    val workflowText = workflowFile.readText()
    assertThat(workflowText).doesNotContain(legacyProjDouble)
    assertThat(workflowText).doesNotContain(legacyProjSingle)
    assertThat(workflowText).doesNotContain(legacyTaskPrefix)
  }

  @Test
  fun dokkaPlugin_generatesHtmlWithBrandingAssets_underConfigCacheAndIsolatedProjects() {
    val root = tempFolder.newFolder("dokka-fixture")
    setupSyntheticSettings(root, ":doc-java")

    val staticDir = File(root, "static").apply { mkdirs() }
    File(staticDir, "logo-styles.css").writeText("/* test logo styles */\n")
    File(staticDir, "logo-icon.svg").writeText("<svg xmlns=\"http://www.w3.org/2000/svg\"/>\n")
    File(staticDir, "glide_circle_logo.png").writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47))

    File(root, "build.gradle.kts")
      .writeText(
        """
        plugins {
          id("glide.dokka")
        }

        dokka {
          moduleName.set("GlideFixture")
        }

        dependencies {
          dokka(project(":doc-java"))
        }
        """
          .trimIndent()
      )

    val modDir = File(root, "doc-java").apply { mkdirs() }
    File(modDir, "src/main/java/example").mkdirs()
    File(modDir, "src/main/java/example/DocumentedApi.java")
      .writeText(
        """
        package example;

        /** Documented Java API for Dokka v2 verification. */
        public final class DocumentedApi {
          private DocumentedApi() {}

          /** Returns a greeting. */
          public static String hello() {
            return "hello";
          }
        }
        """
          .trimIndent() + "\n"
      )
    File(modDir, "build.gradle.kts")
      .writeText(
        """
        plugins {
          id("glide.java.library")
          id("glide.dokka")
        }
        """
          .trimIndent()
      )

    val run1 =
      gradleRunner(
          root,
          emptyMap(),
          ":dokkaGeneratePublicationHtml",
          "--configuration-cache",
          "-Dorg.gradle.unsafe.isolated-projects=true",
          "--console=plain",
        )
        .build()
    assertThat(run1.task(":dokkaGeneratePublicationHtml")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
    assertThat(run1.output).contains("Configuration cache entry stored.")

    val htmlDir = File(root, "build/dokka/html")
    assertThat(File(htmlDir, "index.html").isFile).isTrue()
    assertThat(File(htmlDir, "styles/logo-styles.css").isFile).isTrue()
    assertThat(File(htmlDir, "images/logo-icon.svg").isFile).isTrue()
    assertThat(File(htmlDir, "images/glide_circle_logo.png").isFile).isTrue()

    val run2 =
      gradleRunner(
          root,
          emptyMap(),
          ":dokkaGeneratePublicationHtml",
          "--configuration-cache",
          "-Dorg.gradle.unsafe.isolated-projects=true",
          "--console=plain",
        )
        .build()
    assertThat(run2.output).contains("Reusing configuration cache.")
  }

  @Test
  fun mavenPublishPlugin_publishesTypedPomSourcesAndJavadoc_underConfigCacheAndIsolatedProjects() {
    val root = tempFolder.newFolder("publish-fixture")
    val localRepo = tempFolder.newFolder("m2-repo")
    setupSyntheticSettings(root, ":java-pub", ":android-pub")
    File(root, "gradle.properties")
      .appendText(
        """
        GROUP=com.github.bumptech.glide
        VERSION_NAME=5.0.10
        POM_URL=https\://github.com/bumptech/glide
        POM_DEVELOPER_ID=falhassen-sona
        POM_DEVELOPER_NAME=Fares Alhassen
        POM_DEVELOPER_EMAIL=falhassen@google.com
        POM_SCM_CONNECTION=scm\:git@github.com\:bumptech/glide.git
        POM_SCM_DEV_CONNECTION=scm\:git@github.com\:bumptech/glide.git
        POM_SCM_URL=https\://github.com/bumptech/glide
        """
          .trimIndent() + "\n"
      )

    val javaDir = File(root, "java-pub").apply { mkdirs() }
    File(javaDir, "gradle.properties")
      .writeText(
        """
        POM_NAME=Sample Java Artifact
        POM_ARTIFACT_ID=sample-java
        POM_DESCRIPTION=A sample Java artifact.
        """
          .trimIndent() + "\n"
      )
    File(javaDir, "src/main/java/example").mkdirs()
    File(javaDir, "src/main/java/example/SampleJava.java")
      .writeText(
        """
        package example;

        /** Sample published Java class. */
        public final class SampleJava {
          public String value() {
            return "ok";
          }
        }
        """
          .trimIndent() + "\n"
      )
    File(javaDir, "build.gradle.kts")
      .writeText(
        """
        plugins {
          id("glide.java.library")
          id("glide.maven.publish")
        }
        """
          .trimIndent()
      )

    val androidDir = File(root, "android-pub").apply { mkdirs() }
    File(androidDir, "gradle.properties")
      .writeText(
        """
        POM_NAME=Sample Android Artifact
        POM_ARTIFACT_ID=sample-android
        POM_DESCRIPTION=A sample Android artifact.
        VERSION_NAME=1.2.3
        """
          .trimIndent() + "\n"
      )
    File(androidDir, "src/main/java/example").mkdirs()
    File(androidDir, "src/main/java/example/SampleAndroid.java")
      .writeText(
        """
        package example;

        /** Sample published Android class. */
        public final class SampleAndroid {
          public String value() {
            return "android";
          }
        }
        """
          .trimIndent() + "\n"
      )
    File(androidDir, "build.gradle.kts")
      .writeText(
        """
        plugins {
          id("glide.android.library")
          id("glide.maven.publish")
        }

        android {
          namespace = "com.bumptech.glide.test.publish"
        }
        """
          .trimIndent()
      )

    val m2Arg = "-Dmaven.repo.local=${localRepo.absolutePath}"
    val blankSigningEnv =
      mapOf(
        "ORG_GRADLE_PROJECT_signingInMemoryKey" to "",
        "ORG_GRADLE_PROJECT_signingInMemoryKeyId" to "",
      )
    val run1 =
      gradleRunner(
          root,
          blankSigningEnv,
          "publishToMavenLocal",
          m2Arg,
          "--configuration-cache",
          "-Dorg.gradle.unsafe.isolated-projects=true",
          "--console=plain",
        )
        .build()
    assertThat(run1.task(":java-pub:publishToMavenLocal")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
    assertThat(run1.task(":android-pub:publishToMavenLocal")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
    assertThat(run1.output).contains("Configuration cache entry stored.")

    val javaArtifactDir = File(localRepo, "com/github/bumptech/glide/sample-java/5.0.10")
    val javaPom = File(javaArtifactDir, "sample-java-5.0.10.pom").readText()
    assertThat(javaPom).contains("<groupId>com.github.bumptech.glide</groupId>")
    assertThat(javaPom).contains("<artifactId>sample-java</artifactId>")
    assertThat(javaPom).contains("<version>5.0.10</version>")
    assertThat(javaPom).contains("<name>Sample Java Artifact</name>")
    assertThat(javaPom).contains("<description>A sample Java artifact.</description>")
    assertThat(javaPom).contains("<name>Simplified BSD License</name>")
    assertThat(javaPom).contains("<name>Apache License, Version 2.0</name>")
    assertThat(javaPom).contains("<id>falhassen-sona</id>")
    assertThat(File(javaArtifactDir, "sample-java-5.0.10-sources.jar").length()).isGreaterThan(0L)
    assertThat(File(javaArtifactDir, "sample-java-5.0.10-javadoc.jar").length()).isGreaterThan(0L)
    assertThat(File(javaArtifactDir, "sample-java-5.0.10.pom.asc").exists()).isFalse()

    val androidArtifactDir = File(localRepo, "com/github/bumptech/glide/sample-android/1.2.3")
    val androidPom = File(androidArtifactDir, "sample-android-1.2.3.pom").readText()
    assertThat(androidPom).contains("<groupId>com.github.bumptech.glide</groupId>")
    assertThat(androidPom).contains("<artifactId>sample-android</artifactId>")
    assertThat(androidPom).contains("<version>1.2.3</version>")
    assertThat(androidPom).contains("<packaging>aar</packaging>")
    assertThat(androidPom).contains("<name>Sample Android Artifact</name>")
    assertThat(File(androidArtifactDir, "sample-android-1.2.3-sources.jar").length()).isGreaterThan(0L)
    assertThat(File(androidArtifactDir, "sample-android-1.2.3-javadoc.jar").length()).isGreaterThan(0L)
    assertThat(File(androidArtifactDir, "sample-android-1.2.3.pom.asc").exists()).isFalse()

    val run2 =
      gradleRunner(
          root,
          blankSigningEnv,
          "publishToMavenLocal",
          m2Arg,
          "--configuration-cache",
          "-Dorg.gradle.unsafe.isolated-projects=true",
          "--console=plain",
        )
        .build()
    assertThat(run2.output).contains("Reusing configuration cache.")
  }
}
