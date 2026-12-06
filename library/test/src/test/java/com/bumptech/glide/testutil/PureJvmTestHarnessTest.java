package com.bumptech.glide.testutil;

import static com.google.common.truth.Truth.assertThat;
import static com.google.common.truth.Truth.assertWithMessage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.junit.Assert.assertThrows;

import com.bumptech.glide.GlideExperiments;
import com.bumptech.glide.GlideExperimentsTestUtil;
import com.bumptech.glide.load.engine.executor.GlideExecutor;
import com.bumptech.glide.load.engine.executor.MockGlideExecutor;
import com.bumptech.glide.util.GlideLogger;
import com.google.common.util.concurrent.MoreExecutors;
import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.Description;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;
import org.junit.runners.model.Statement;

/**
 * Pure-JVM tests for {@link MockGlideExecutor}, {@link GlideLoggerRule}, and the pure-JVM boundary
 * of {@code :testutil}.
 */
@RunWith(JUnit4.class)
public final class PureJvmTestHarnessTest {

  private static final Set<String> PURE_JVM_TESTUTIL_CLASSES =
      Collections.unmodifiableSet(
          new HashSet<>(
              Arrays.asList(
                  "com.bumptech.glide.GlideExperimentsTestUtil",
                  "com.bumptech.glide.testutil.GlideLoggerRule",
                  "com.bumptech.glide.testutil.TestResourceUtil",
                  "com.bumptech.glide.testutil.TestUtil")));

  @After
  public void tearDown() {
    GlideLogger.resetBackend();
  }

  @Test
  public void mockGlideExecutor_newMainThreadExecutor_runsSafelyOnPureJvm() throws Exception {
    GlideExecutor executor = MockGlideExecutor.newMainThreadExecutor();
    AtomicBoolean ran = new AtomicBoolean(false);
    executor.execute(
        new Runnable() {
          @Override
          public void run() {
            ran.set(true);
          }
        });
    assertThat(ran.get()).isTrue();

    Future<String> callableFuture =
        executor.submit(
            new Callable<String>() {
              @Override
              public String call() {
                return "ok";
              }
            });
    assertThat(callableFuture.get()).isEqualTo("ok");

    AtomicBoolean runnableDone = new AtomicBoolean(false);
    Future<Integer> runnableWithResult =
        executor.submit(
            new Runnable() {
              @Override
              public void run() {
                runnableDone.set(true);
              }
            },
            42);
    assertThat(runnableDone.get()).isTrue();
    assertThat(runnableWithResult.get()).isEqualTo(42);

    AtomicBoolean voidRunnableDone = new AtomicBoolean(false);
    Future<?> voidFuture =
        executor.submit(
            new Runnable() {
              @Override
              public void run() {
                voidRunnableDone.set(true);
              }
            });
    assertThat(voidRunnableDone.get()).isTrue();
    assertThat(voidFuture.get()).isNull();
  }

  @Test
  public void mockGlideExecutor_executeAndSubmitFailure_propagatesExceptionsOnPureJvm() {
    GlideExecutor executor = MockGlideExecutor.newMainThreadExecutor();
    final IllegalStateException boom = new IllegalStateException("boom");

    IllegalStateException executeThrown =
        assertThrows(
            IllegalStateException.class,
            () ->
                executor.execute(
                    new Runnable() {
                      @Override
                      public void run() {
                        throw boom;
                      }
                    }));
    assertThat(executeThrown).isSameInstanceAs(boom);

    final Future<Void> failedFuture =
        executor.submit(
            new Callable<Void>() {
              @Override
              public Void call() {
                throw boom;
              }
            });
    ExecutionException submitThrown = assertThrows(ExecutionException.class, failedFuture::get);
    assertThat(submitThrown.getCause()).isSameInstanceAs(boom);
  }

  @Test
  public void mockGlideExecutor_newTestExecutor_delegatesToProvidedExecutor() throws Exception {
    GlideExecutor executor =
        MockGlideExecutor.newTestExecutor(MoreExecutors.newDirectExecutorService());
    Future<String> future =
        executor.submit(
            new Callable<String>() {
              @Override
              public String call() {
                return "delegated";
              }
            });
    assertThat(future.get()).isEqualTo("delegated");
  }

  @Test
  public void glideLoggerRule_enablesLoggingCapturesAllLevelsAndResetsOnCompletion()
      throws Throwable {
    assertThat(GlideLogger.isLoggable("Tag", GlideLogger.VERBOSE)).isFalse();

    final GlideLoggerRule rule = new GlideLoggerRule();
    final Throwable cause = new IllegalStateException("failure");

    rule.apply(
            new Statement() {
              @Override
              public void evaluate() {
                assertThat(GlideLogger.isLoggable("Tag", GlideLogger.VERBOSE)).isTrue();
                assertThat(GlideLogger.isLoggable("Tag", GlideLogger.ERROR)).isTrue();

                GlideLogger.v("T", "v1");
                GlideLogger.v("T", "v2", cause);
                GlideLogger.d("T", "d1");
                GlideLogger.d("T", "d2", cause);
                GlideLogger.i("T", "i1");
                GlideLogger.i("T", "i2", cause);
                GlideLogger.w("T", "w1");
                GlideLogger.w("T", "w2", cause);
                GlideLogger.e("T", "e1");
                GlideLogger.e("T", "e2", cause);
              }
            },
            Description.EMPTY)
        .evaluate();

    assertThat(GlideLogger.isLoggable("Tag", GlideLogger.VERBOSE)).isFalse();

    List<GlideLoggerRule.LogEntry> logs = rule.getLogs();
    assertThat(logs)
        .containsExactly(
            new GlideLoggerRule.LogEntry(GlideLogger.VERBOSE, "T", "v1", null),
            new GlideLoggerRule.LogEntry(GlideLogger.VERBOSE, "T", "v2", cause),
            new GlideLoggerRule.LogEntry(GlideLogger.DEBUG, "T", "d1", null),
            new GlideLoggerRule.LogEntry(GlideLogger.DEBUG, "T", "d2", cause),
            new GlideLoggerRule.LogEntry(GlideLogger.INFO, "T", "i1", null),
            new GlideLoggerRule.LogEntry(GlideLogger.INFO, "T", "i2", cause),
            new GlideLoggerRule.LogEntry(GlideLogger.WARN, "T", "w1", null),
            new GlideLoggerRule.LogEntry(GlideLogger.WARN, "T", "w2", cause),
            new GlideLoggerRule.LogEntry(GlideLogger.ERROR, "T", "e1", null),
            new GlideLoggerRule.LogEntry(GlideLogger.ERROR, "T", "e2", cause))
        .inOrder();

    rule.clearLogs();
    assertThat(rule.getLogs()).isEmpty();
  }

  @Test
  public void glideLoggerRule_respectsMinLevelCaptureToggleAndResetsOnFailure() {
    final GlideLoggerRule warnOnlyRule = new GlideLoggerRule(GlideLogger.WARN);
    assertThat(warnOnlyRule.getMinLevel()).isEqualTo(GlideLogger.WARN);
    assertThat(warnOnlyRule.isCapturingLogs()).isTrue();

    assertThrows(
        IllegalArgumentException.class,
        () ->
            warnOnlyRule
                .apply(
                    new Statement() {
                      @Override
                      public void evaluate() {
                        assertThat(GlideLogger.isLoggable("T", GlideLogger.INFO)).isFalse();
                        assertThat(GlideLogger.isLoggable("T", GlideLogger.WARN)).isTrue();
                        assertThat(GlideLogger.isLoggable("T", GlideLogger.ERROR)).isTrue();
                        GlideLogger.i("T", "ignored");
                        GlideLogger.w("T", "captured");
                        throw new IllegalArgumentException("test failure");
                      }
                    },
                    Description.EMPTY)
                .evaluate());

    assertThat(GlideLogger.isLoggable("T", GlideLogger.WARN)).isFalse();
    assertThat(warnOnlyRule.getLogs())
        .containsExactly(new GlideLoggerRule.LogEntry(GlideLogger.WARN, "T", "captured", null));
  }

  @Test
  public void glideLoggerRule_withCaptureDisabled_enablesLoggingWithoutRetainingEntries()
      throws Throwable {
    final GlideLoggerRule noCaptureRule =
        new GlideLoggerRule(GlideLogger.DEBUG, /* captureLogs= */ false);
    assertThat(noCaptureRule.isCapturingLogs()).isFalse();

    noCaptureRule
        .apply(
            new Statement() {
              @Override
              public void evaluate() {
                assertThat(GlideLogger.isLoggable("T", GlideLogger.DEBUG)).isTrue();
                GlideLogger.d("T", "not stored");
              }
            },
            Description.EMPTY)
        .evaluate();

    assertThat(noCaptureRule.getLogs()).isEmpty();
    assertThat(GlideLogger.isLoggable("T", GlideLogger.DEBUG)).isFalse();
  }

  @Test
  public void pureJvmTestUtilHelpers_executeSafelyOnPlainJvm() throws IOException {
    GlideExperiments empty = GlideExperimentsTestUtil.empty();
    assertThat(empty).isNotNull();

    byte[] payload = "glide-pure-jvm".getBytes(StandardCharsets.UTF_8);
    assertThat(TestUtil.isToBytes(new ByteArrayInputStream(payload))).isEqualTo(payload);
    assertThat(TestUtil.isToString(new ByteArrayInputStream(payload))).isEqualTo("glide-pure-jvm");
    TestUtil.assertStreamOf("glide-pure-jvm", new ByteArrayInputStream(payload));

    try (InputStream exifStream =
        TestResourceUtil.openResource(getClass(), "issue387_rotated_jpeg.jpg")) {
      assertThat(exifStream).isNotNull();
      assertThat(TestUtil.isToBytes(exifStream)).isNotEmpty();
    }
    assertThat(TestUtil.resourceToBytes(getClass(), "issue387_rotated_jpeg.jpg")).isNotEmpty();
  }

  @Test
  public void pureJvmTestUtilClasses_haveNoAndroidOrNonAnnotationAndroidxDependencies() {
    JavaClasses imported =
        new ClassFileImporter()
            .importClasses(
                GlideExperimentsTestUtil.class,
                GlideLoggerRule.class,
                GlideLoggerRule.LogEntry.class,
                TestResourceUtil.class,
                TestUtil.class);

    Set<String> presentTopLevel = new HashSet<>();
    for (JavaClass javaClass : imported) {
      String name = javaClass.getName();
      int dollarIdx = name.indexOf('$');
      presentTopLevel.add(dollarIdx >= 0 ? name.substring(0, dollarIdx) : name);
    }
    assertWithMessage("ArchUnit must import all pure-JVM :testutil classes")
        .that(presentTopLevel)
        .containsAtLeastElementsIn(PURE_JVM_TESTUTIL_CLASSES);

    noClasses()
        .should()
        .dependOnClassesThat()
        .resideInAPackage("android..")
        .allowEmptyShould(false)
        .because("Pure-JVM :testutil helpers must not depend on android.* classes.")
        .check(imported);

    noClasses()
        .should()
        .dependOnClassesThat(
            new DescribedPredicate<JavaClass>("reside in androidx.. excluding androidx.annotation..") {
              @Override
              public boolean test(JavaClass input) {
                String pkg = input.getPackageName();
                boolean isAndroidx = pkg.equals("androidx") || pkg.startsWith("androidx.");
                boolean isAnnotation =
                    pkg.equals("androidx.annotation") || pkg.startsWith("androidx.annotation.");
                return isAndroidx && !isAnnotation;
              }
            })
        .allowEmptyShould(false)
        .because("Pure-JVM :testutil helpers must not depend on non-annotation androidx.* classes.")
        .check(imported);
  }
}
