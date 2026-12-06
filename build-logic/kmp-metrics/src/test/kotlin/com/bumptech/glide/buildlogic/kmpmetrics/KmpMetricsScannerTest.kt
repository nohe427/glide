package com.bumptech.glide.buildlogic.kmpmetrics

import com.bumptech.glide.buildlogic.kmpmetrics.KmpMetricsScanner.FileScanInput
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class KmpMetricsScannerTest {

  @Test
  fun stripCommentsAndLiterals_preservesLineNumbersAndIgnoresCommentsStringsChars() {
    val javaSrc =
      """
      package com.example;
      // import android.os.Looper; "unclosed quote in comment
      /*
       * import android.os.Handler;
       * "another quote"
       */
      /** {@link android.graphics.Bitmap} and {@link java.io.File} */
      public class Sample {
        String a = "import android.os.Looper;";
        String b = "/* not a comment */ \"escaped\" android.os.Build.MODEL";
        char c = '"';
        String block = ""${'"'}
          import android.os.Looper;
          android.os.SystemClock.uptimeMillis();
        ""${'"'};
        // real import below on line 17:
        void foo() {
          android.os.SystemClock.uptimeMillis();
        }
      }
      """
        .trimIndent()

    val stripped = KmpMetricsScanner.stripCommentsAndLiterals(javaSrc, isKotlin = false)
    assertThat(KmpMetricsScanner.countPhysicalLines(stripped))
      .isEqualTo(KmpMetricsScanner.countPhysicalLines(javaSrc))
    assertThat(stripped).doesNotContain("Looper")
    assertThat(stripped).doesNotContain("Handler")
    assertThat(stripped).doesNotContain("Bitmap")
    assertThat(stripped).doesNotContain("java.io.File")
    assertThat(stripped).doesNotContain("Build.MODEL")
    assertThat(stripped).contains("android.os.SystemClock.uptimeMillis();")
    val lines = stripped.lines()
    assertThat(lines[17]).contains("android.os.SystemClock.uptimeMillis();")
  }

  @Test
  fun stripCommentsAndLiterals_kotlinNestedCommentsAndBackticksAndTemplates() {
    val ktSrc =
      """
      package com.example
      /* outer /* import android.os.Looper */ still commented android.os.Handler */
      class Sample {
        val raw = ""${'"'}
          /* fake */
          import android.os.Looper
          ${'$'}{android.os.Build.MODEL}
        ""${'"'}
        fun `shouldn't break on apostrophe`() {
          val s = "prefix ${'$'}{foo("/*")} suffix"
          android.os.Trace.endSection()
        }
      }
      """
        .trimIndent()

    val stripped = KmpMetricsScanner.stripCommentsAndLiterals(ktSrc, isKotlin = true)
    assertThat(stripped).doesNotContain("Looper")
    assertThat(stripped).doesNotContain("Handler")
    assertThat(stripped).contains("android.os.Build.MODEL")
    assertThat(stripped).contains("android.os.Trace.endSection()")
  }

  @Test
  fun scanInputs_ignoresFalsePositivesAndCountsRealImportsInlineFqnsAndLineNumbers() {
    val javaContent =
      """
      package com.bumptech.glide.sample;

      // import android.os.Looper;
      /* import android.os.Handler; */
      /** {@link android.graphics.Bitmap} */
      import static android.system.OsConstants.SEEK_SET;
      import android.os.Looper;
      import androidx.annotation.NonNull;
      import androidx.annotation.Nullable;
      import androidx.lifecycle.Lifecycle;
      import org.robolectric.android.Something;
      import com.android.volley.Request;
      import org.aomedia.avif.android.AvifDecoder;
      import rx.android.schedulers.AndroidSchedulers;
      import dagger.android.AndroidInjection;

      public class Sample {
        private final String fake = "import android.os.Looper; android.os.Build.MODEL";
        private final String fake2 = "/* comment */";

        public void run(@NonNull Object obj) {
          long t = android.os.SystemClock.uptimeMillis();
          int id = android.R.id.content;
          String perm = android.Manifest.permission.ACCESS_MEDIA_LOCATION;
          org.robolectric.android.internal.Helper.init();
          com.android.volley.toolbox.Volley.newRequestQueue(null);
          org.aomedia.avif.android.AvifDecoder.version();
          rx.android.plugins.RxAndroidPlugins.getInstance();
          dagger.android.AndroidInjection.inject(this);
        }
      }
      """
        .trimIndent()

    val result =
      KmpMetricsScanner.scanInputs(
        ":library",
        listOf(
          FileScanInput(
            relativePath = "library/src/main/java/com/bumptech/glide/sample/Sample.java",
            isKotlin = false,
            sourceSet = SourceSetType.MAIN,
            content = javaContent,
          )
        ),
      )

    val m = result.metrics
    assertThat(m.mainFiles).isEqualTo(1)
    assertThat(m.mainJavaFiles).isEqualTo(1)
    assertThat(m.mainKotlinFiles).isEqualTo(0)
    assertThat(m.mainLoc).isEqualTo(31)
    assertThat(m.androidxAnnotationImportCount).isEqualTo(2)
    assertThat(m.filesWithAndroidRuntimeImports).isEqualTo(1)
    // 3 imports (static SEEK_SET, android.os.Looper, androidx.lifecycle.Lifecycle)
    // + 3 inline FQNs (SystemClock.uptimeMillis, android.R.id.content, android.Manifest.permission...)
    assertThat(m.androidRuntimeImportCount).isEqualTo(6)
    assertThat(result.offenders.androidRuntime)
      .containsExactly(
        "library/src/main/java/com/bumptech/glide/sample/Sample.java:6: import android.system.OsConstants.SEEK_SET",
        "library/src/main/java/com/bumptech/glide/sample/Sample.java:7: import android.os.Looper",
        "library/src/main/java/com/bumptech/glide/sample/Sample.java:10: import androidx.lifecycle.Lifecycle",
        "library/src/main/java/com/bumptech/glide/sample/Sample.java:22: android.os.SystemClock.uptimeMillis",
        "library/src/main/java/com/bumptech/glide/sample/Sample.java:23: android.R.id.content",
        "library/src/main/java/com/bumptech/glide/sample/Sample.java:24: android.Manifest.permission.ACCESS_MEDIA_LOCATION",
      )
      .inOrder()
  }

  @Test
  fun scanInputs_tracksJavaIoCategoriesAtFileGranularityIncludingInlineFqns() {
    val file1 =
      """
      package com.example;
      import java.io.File;
      import java.io.InputStream;
      import java.nio.ByteBuffer;
      import java.security.MessageDigest;
      import java.net.URL;
      class A {
        void f() {
          java.util.concurrent.Executors.newSingleThreadExecutor();
          java.util.concurrent.TimeUnit unit = null;
        }
      }
      """
        .trimIndent()

    val file2 =
      """
      package com.example;
      /** {@link java.io.File} {@link java.net.URL} */
      class Pure {
        String s = "java.nio.ByteBuffer java.security.MessageDigest";
      }
      """
        .trimIndent()

    val result =
      KmpMetricsScanner.scanInputs(
        ":library",
        listOf(
          FileScanInput("library/src/main/java/A.java", false, SourceSetType.MAIN, file1),
          FileScanInput("library/src/main/java/Pure.java", false, SourceSetType.MAIN, file2),
        ),
      )

    val m = result.metrics
    assertThat(m.mainFiles).isEqualTo(2)
    assertThat(m.javaIoFiles).isEqualTo(1)
    assertThat(m.javaNioFiles).isEqualTo(1)
    assertThat(m.javaSecurityFiles).isEqualTo(1)
    assertThat(m.javaUtilConcurrentFiles).isEqualTo(1)
    assertThat(m.javaNetFiles).isEqualTo(1)
  }

  @Test
  fun scanInputs_classifiesUnitTestsAndRobolectricTestsAccurately() {
    val roboRunnerTest =
      """
      import org.junit.Test;
      import org.junit.runner.RunWith;
      import org.robolectric.RobolectricTestRunner;
      @RunWith(RobolectricTestRunner.class)
      public class ATest {
        @Test public void one() {}
        @Test public void two() {}
      }
      """
        .trimIndent()

    val androidJUnit4KtTest =
      """
      import androidx.test.ext.junit.runners.AndroidJUnit4
      import org.junit.Test
      import org.junit.runner.RunWith
      @RunWith(AndroidJUnit4::class)
      class BKtTest {
        @Test fun works() {}
      }
      """
        .trimIndent()

    val roboImportOnlyShadow =
      """
      import org.robolectric.annotation.Implements;
      @Implements(Object.class)
      public class MyShadow {}
      """
        .trimIndent()

    val pureJUnit4Test =
      """
      import org.junit.Test;
      import org.junit.runner.RunWith;
      import org.junit.runners.JUnit4;
      // @RunWith(RobolectricTestRunner.class)
      @RunWith(JUnit4.class)
      public class PureTest {
        // @Test public void ignoredComment() {}
        String s = "@Test";
        @Test public void realOne() {}
      }
      """
        .trimIndent()

    val result =
      KmpMetricsScanner.scanInputs(
        ":library:test",
        listOf(
          FileScanInput("library/test/src/test/java/ATest.java", false, SourceSetType.TEST, roboRunnerTest),
          FileScanInput("library/test/src/test/java/BKtTest.kt", true, SourceSetType.TEST, androidJUnit4KtTest),
          FileScanInput("library/test/src/test/java/MyShadow.java", false, SourceSetType.TEST, roboImportOnlyShadow),
          FileScanInput("library/test/src/test/java/PureTest.java", false, SourceSetType.TEST, pureJUnit4Test),
        ),
      )

    val m = result.metrics
    assertThat(m.testSourceFiles).isEqualTo(4)
    assertThat(m.unitTestFiles).isEqualTo(3)
    assertThat(m.testMethodCount).isEqualTo(4)
    assertThat(m.robolectricTestFiles).isEqualTo(3)
    assertThat(result.offenders.robolectricTests)
      .containsExactly(
        "library/test/src/test/java/ATest.java",
        "library/test/src/test/java/BKtTest.kt",
        "library/test/src/test/java/MyShadow.java",
      )
  }

  @Test
  fun scanInputs_commonMainAndCommonTestAllowAndroidxAnnotationAndFlagPlatformReferences() {
    val commonMainClean =
      """
      package com.bumptech.glide.kmp
      import androidx.annotation.VisibleForTesting
      class Clean {
        @VisibleForTesting fun ok() = 1
      }
      """
        .trimIndent()

    val commonMainDirty =
      """
      package com.bumptech.glide.kmp
      import android.os.Looper
      import androidx.core.os.TraceCompat
      import java.io.File
      class Dirty {
        val x = java.lang.System.currentTimeMillis()
        val y = android.os.Build.MODEL
      }
      """
        .trimIndent()

    val commonTestDirty =
      """
      package com.bumptech.glide.kmp
      import androidx.annotation.NonNull
      import java.util.ArrayList
      class DirtyTest {
        fun test() {
          val z = androidx.lifecycle.Lifecycle.State.RESUMED
        }
      }
      """
        .trimIndent()

    val result =
      KmpMetricsScanner.scanInputs(
        ":kmp-core",
        listOf(
          FileScanInput("kmp-core/src/commonMain/kotlin/Clean.kt", true, SourceSetType.COMMON_MAIN, commonMainClean),
          FileScanInput("kmp-core/src/commonMain/kotlin/Dirty.kt", true, SourceSetType.COMMON_MAIN, commonMainDirty),
          FileScanInput("kmp-core/src/commonTest/kotlin/DirtyTest.kt", true, SourceSetType.COMMON_TEST, commonTestDirty),
        ),
      )

    val m = result.metrics
    assertThat(m.commonMainFiles).isEqualTo(2)
    assertThat(m.commonMainLoc).isEqualTo(13)
    assertThat(m.commonMainPlatformImports).isEqualTo(5)
    assertThat(result.offenders.commonMainPlatform)
      .containsExactly(
        "kmp-core/src/commonMain/kotlin/Dirty.kt:2: import android.os.Looper",
        "kmp-core/src/commonMain/kotlin/Dirty.kt:3: import androidx.core.os.TraceCompat",
        "kmp-core/src/commonMain/kotlin/Dirty.kt:4: import java.io.File",
        "kmp-core/src/commonMain/kotlin/Dirty.kt:7: android.os.Build.MODEL",
        "kmp-core/src/commonMain/kotlin/Dirty.kt:6: java.lang.System.currentTimeMillis",
      )
    assertThat(m.commonTestFiles).isEqualTo(1)
    assertThat(m.commonTestLoc).isEqualTo(8)
    assertThat(m.commonTestPlatformImports).isEqualTo(2)
    assertThat(result.offenders.commonTestPlatform)
      .containsExactly(
        "kmp-core/src/commonTest/kotlin/DirtyTest.kt:3: import java.util.ArrayList",
        "kmp-core/src/commonTest/kotlin/DirtyTest.kt:6: androidx.lifecycle.Lifecycle.State.RESUMED",
      )
  }

  @Test
  fun scanInputs_commonMainAllowsMultiplatformComposeAndStillFlagsLifecycle() {
    val composeCommonMain =
      """
      package com.bumptech.glide.compose
      import androidx.compose.runtime.Composable
      import androidx.compose.ui.Modifier
      import androidx.compose.ui.graphics.painter.Painter
      @Composable
      fun CleanImage(modifier: Modifier = androidx.compose.ui.Modifier) {}
      """
        .trimIndent()

    val composeCommonWithLifecycle =
      """
      package com.bumptech.glide.compose
      import androidx.compose.runtime.Composable
      import androidx.lifecycle.compose.LocalLifecycleOwner
      @Composable
      fun DirtyImage() {
        val owner = LocalLifecycleOwner.current
      }
      """
        .trimIndent()

    val result =
      KmpMetricsScanner.scanInputs(
        ":glide-compose",
        listOf(
          FileScanInput(
            "glide-compose/src/commonMain/kotlin/CleanImage.kt",
            true,
            SourceSetType.COMMON_MAIN,
            composeCommonMain,
          ),
          FileScanInput(
            "glide-compose/src/commonMain/kotlin/DirtyImage.kt",
            true,
            SourceSetType.COMMON_MAIN,
            composeCommonWithLifecycle,
          ),
        ),
      )

    assertThat(result.metrics.commonMainFiles).isEqualTo(2)
    assertThat(result.metrics.commonMainPlatformImports).isEqualTo(1)
    assertThat(result.offenders.commonMainPlatform)
      .containsExactly(
        "glide-compose/src/commonMain/kotlin/DirtyImage.kt:3: import androidx.lifecycle.compose.LocalLifecycleOwner"
      )
  }

  @Test
  fun countPhysicalLines_matchesBufferedReaderAndHandlesTrailingNewline() {
    assertThat(KmpMetricsScanner.countPhysicalLines("")).isEqualTo(0)
    assertThat(KmpMetricsScanner.countPhysicalLines("one")).isEqualTo(1)
    assertThat(KmpMetricsScanner.countPhysicalLines("one\n")).isEqualTo(1)
    assertThat(KmpMetricsScanner.countPhysicalLines("one\ntwo\n")).isEqualTo(2)
  }
}
