package com.bumptech.glide.buildlogic.kmpmetrics

import com.google.common.truth.Truth.assertThat
import java.io.File
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class KmpMetricsPluginTest {

  @get:Rule val tempFolder = TemporaryFolder()

  private fun createFixtureProject(withKmpModule: Boolean = false): File {
    val root = tempFolder.newFolder("glide-fixture")

    val modules =
      mutableListOf(
        "library",
        "library/test",
        "third_party/disklrucache",
        "third_party/gif_decoder",
        "annotation",
        "integration/compose",
        "integration/ktx",
      )
    if (withKmpModule) {
      modules.add("kmp-core")
    }

    File(root, "gradle.properties")
      .writeText("VERSION_NAME=5.0.10\norg.gradle.jvmargs=-Xmx512m -XX:MaxMetaspaceSize=256m\n")

    val settingsContent =
      buildString {
        appendLine("""rootProject.name = "glide-fixture"""")
        modules.forEach { mod ->
          val gradlePath = ":" + mod.replace('/', ':')
          appendLine("""include("$gradlePath")""")
          File(root, mod).mkdirs()
        }
      }
    File(root, "settings.gradle.kts").writeText(settingsContent)

    File(root, "build.gradle.kts")
      .writeText(
        """
        plugins {
          id("glide.kmp.metrics")
        }
        """
          .trimIndent()
      )

    // Populate clean LruCache.java in :library plus a module with android imports to test >=5 drop later
    val libMainDir = File(root, "library/src/main/java/com/bumptech/glide/util")
    libMainDir.mkdirs()
    File(libMainDir, "LruCache.java")
      .writeText(
        """
        package com.bumptech.glide.util;
        import androidx.annotation.NonNull;
        public class LruCache<T> {
          public void put(@NonNull T item) {}
        }
        """
          .trimIndent()
      )

    val libAndroidDir = File(root, "library/src/main/java/com/bumptech/glide/android")
    libAndroidDir.mkdirs()
    File(libAndroidDir, "AndroidHelper.java")
      .writeText(
        """
        package com.bumptech.glide.android;
        import android.os.Looper;
        import android.os.Handler;
        import android.os.Message;
        import android.content.Context;
        import android.graphics.Bitmap;
        public class AndroidHelper {}
        """
          .trimIndent()
      )

    if (withKmpModule) {
      val kmpCommonMain = File(root, "kmp-core/src/commonMain/kotlin/com/bumptech/glide/kmp")
      kmpCommonMain.mkdirs()
      File(kmpCommonMain, "PureModel.kt")
        .writeText(
          """
          package com.bumptech.glide.kmp
          import androidx.annotation.VisibleForTesting
          class PureModel {
            @VisibleForTesting fun value() = 42
          }
          """
            .trimIndent()
        )
    }

    return root
  }

  private fun gradleRunner(
    projectDir: File,
    vararg arguments: String,
    stepSummaryFile: File? = null,
  ): GradleRunner {
    val env =
      LinkedHashMap<String, String>(
        System.getenv().filterKeys { it != "GITHUB_STEP_SUMMARY" }
      )
    if (stepSummaryFile != null) {
      env["GITHUB_STEP_SUMMARY"] = stepSummaryFile.absolutePath
    }
    return GradleRunner.create()
      .withProjectDir(projectDir)
      .withPluginClasspath()
      .withEnvironment(env)
      .withArguments(*arguments)
  }

  @Test
  fun missingBaseline_failsWithActionableMessageAndWritesStepSummary() {
    val root = createFixtureProject(withKmpModule = false)
    val summaryFile = File(tempFolder.newFolder("missing-ci"), "step-summary.md")

    val result =
      gradleRunner(root, ":kmpMetricsCheck", stepSummaryFile = summaryFile).buildAndFail()

    assertThat(result.output).contains("Missing baseline file")
    assertThat(result.output).contains("Run ./gradlew :kmpMetricsReport -PupdateKmpBaseline=true")
    assertThat(summaryFile.isFile).isTrue()
    assertThat(summaryFile.readText()).contains("# KMP Readiness Metrics Report")
    assertThat(summaryFile.readText()).contains("FAILED")
  }

  @Test
  fun configurationCacheReuse_baselinePass_stepSummary_andRegressionFailure() {
    val root = createFixtureProject(withKmpModule = true)
    val summaryFile = File(tempFolder.newFolder("ci"), "step-summary.md")

    // 1. Generate baseline via -PupdateKmpBaseline=true
    val updateResult =
      gradleRunner(root, ":kmpMetricsReport", "-PupdateKmpBaseline=true").build()

    assertThat(updateResult.task(":kmpMetricsReport")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
    val baselineFile = File(root, "kmp-baseline.json")
    assertThat(baselineFile.isFile).isTrue()
    val parsedBaseline = KmpMetricsJson.parseBaseline(baselineFile)
    assertThat(parsedBaseline).isInstanceOf(KmpMetricsJson.BaselineParseResult.Valid::class.java)
    val baseline = (parsedBaseline as KmpMetricsJson.BaselineParseResult.Valid).baseline
    assertThat(baseline.schemaVersion).isEqualTo(1)
    assertThat(baseline.glideVersion).isEqualTo("5.0.10")
    assertThat(baseline.baselineCommit).isEqualTo("unknown")
    assertThat(baseline.modules[":library"]?.androidRuntimeImportCount).isEqualTo(5)
    assertThat(baseline.kmpModules[":kmp-core"]?.commonMainFiles).isEqualTo(1)

    // 2. First CC run
    val ccRun1 =
      gradleRunner(
          root,
          ":kmpMetricsReport",
          ":kmpMetricsCheck",
          "--configuration-cache",
          stepSummaryFile = summaryFile,
        )
        .build()

    assertThat(ccRun1.task(":kmpMetricsReport")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
    assertThat(ccRun1.task(":kmpMetricsCheck")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
    assertThat(ccRun1.output).contains("Configuration cache entry stored.")
    assertThat(summaryFile.readText()).contains("# KMP Readiness Metrics Report")
    assertThat(summaryFile.readText()).contains("PASSED")

    // 3. Second CC run -> must reuse configuration cache!
    val ccRun2 =
      gradleRunner(
          root,
          ":kmpMetricsReport",
          ":kmpMetricsCheck",
          "--configuration-cache",
          stepSummaryFile = summaryFile,
        )
        .build()

    assertThat(ccRun2.task(":kmpMetricsCheck")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
    assertThat(ccRun2.output).contains("Reusing configuration cache.")

    // 4. Improve by >= 5 -> passes AND emits auto-ratchet reminder in report.md
    val helperFile = File(root, "library/src/main/java/com/bumptech/glide/android/AndroidHelper.java")
    val originalHelper = helperFile.readText()
    helperFile.writeText("package com.bumptech.glide.android;\npublic class AndroidHelper {}\n")

    val improvedRun =
      gradleRunner(root, ":kmpMetricsReport", ":kmpMetricsCheck", "--configuration-cache")
        .build()

    assertThat(improvedRun.task(":kmpMetricsCheck")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
    assertThat(improvedRun.output).contains("Reusing configuration cache.")
    val reportMd = File(root, "build/reports/kmp-metrics/report.md").readText()
    assertThat(reportMd).contains("Auto-Ratchet Reminders")
    assertThat(reportMd).contains("./gradlew :kmpMetricsReport -PupdateKmpBaseline=true")

    // Restore helper so baseline matches again
    helperFile.writeText(originalHelper)

    // 5. Inject synthetic android import into pure LruCache.java -> must FAIL with exact file:line & write step summary
    val lruCache = File(root, "library/src/main/java/com/bumptech/glide/util/LruCache.java")
    lruCache.writeText(
      """
      package com.bumptech.glide.util;
      import android.os.Looper;
      import androidx.annotation.NonNull;
      public class LruCache<T> {
        public void put(@NonNull T item) {}
      }
      """
        .trimIndent()
    )

    val summaryBeforeFail = summaryFile.length()
    val failResult =
      gradleRunner(
          root,
          ":kmpMetricsCheck",
          "--configuration-cache",
          stepSummaryFile = summaryFile,
        )
        .buildAndFail()

    assertThat(failResult.output).contains("LruCache.java:2: import android.os.Looper")
    assertThat(failResult.output).contains("androidRuntimeImportCount regressed")
    assertThat(summaryFile.length()).isGreaterThan(summaryBeforeFail)
    assertThat(summaryFile.readText()).contains("FAILED")

    // 6. Clean LruCache, inject inline java.io FQN into commonMain -> must hard FAIL
    lruCache.writeText(
      """
      package com.bumptech.glide.util;
      import androidx.annotation.NonNull;
      public class LruCache<T> {
        public void put(@NonNull T item) {}
      }
      """
        .trimIndent()
    )
    File(root, "kmp-core/src/commonMain/kotlin/com/bumptech/glide/kmp/PureModel.kt")
      .writeText(
        """
        package com.bumptech.glide.kmp
        class PureModel {
          fun bad() = java.io.File("x")
        }
        """
          .trimIndent()
      )

    val commonFailResult =
      gradleRunner(root, ":kmpMetricsCheck").buildAndFail()

    assertThat(commonFailResult.output).contains("commonMainPlatformImports must be 0")
    assertThat(commonFailResult.output).contains("PureModel.kt:3: java.io.File")
  }
}
