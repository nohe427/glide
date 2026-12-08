import com.android.build.api.variant.LibraryAndroidComponentsExtension
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.compile.JavaCompile
import org.gradle.api.tasks.testing.Test
import org.gradle.api.tasks.util.PatternFilterable
import org.gradle.process.CommandLineArgumentProvider

plugins {
  id("glide.android.library")
}

glideBase {
  enableKtfmt.set(false)
}

android {
  namespace = "com.bumptech.glide.annotation.compiler.test"

  lint {
    targetSdk = libs.versions.target.sdk.version.get().toInt()
  }

  testOptions {
    targetSdk = libs.versions.target.sdk.version.get().toInt()
    unitTests {
      all { testTask ->
        testTask.maxParallelForks =
          if (providers.environmentVariable("GITHUB_ACTIONS").orNull == "true") 1 else 2
      }
    }
  }

  sourceSets {
    getByName("test") {
      (resources as PatternFilterable).setExcludes(emptyList())
    }
  }
}

tasks.matching { it.name == "lint" || it.name == "compileReleaseJavaWithJavac" }.configureEach {
  enabled = false
}

val sdkBootClasspath =
  extensions.getByType(LibraryAndroidComponentsExtension::class.java).sdkComponents.bootClasspath

// This special test only submodule exists because adding the :library dependency seems to break
// the annotation processor dependency chain for the internal sample apps. It's also somewhat
// easier to parse as a separate module given the existing complexity here and in the compiler
// build.gradle.kts file.
dependencies {
  testImplementation(project(":library"))
  testImplementation(project(":annotation:compiler"))
  testImplementation(libs.junit)
  testImplementation(libs.javapoet)
  testImplementation(libs.findbugs.jsr305)
  // Using 0.10 of compile-testing is required for Android Studio to function, but not for the
  // gradle build. Not yet clear why, but it looks like some kind of version conflict between
  // javapoet, guava and/or truth.
  // noinspection GradleDependency
  testImplementation("com.google.testing.compile:compile-testing:0.10") {
    // We don't use this and including it requires us to list it separatel which would be
    // confusing.
    exclude(group = "com.google.auto.value", module = "auto-value")
  }
  testImplementation(libs.androidx.annotation)
  testImplementation(libs.androidx.fragment)
  testCompileOnly(files(sdkBootClasspath))

  testAnnotationProcessor(project(":annotation:compiler"))
  testAnnotationProcessor(libs.autoservice)
}

class RegenerateTestResourcesArgumentProvider(
  @get:Input val shouldRegenerate: Boolean,
  @get:Input val projectDirPath: String,
) : CommandLineArgumentProvider {
  override fun asArguments(): Iterable<String> =
    if (shouldRegenerate) {
      listOf("-Dcom.bumptech.glide.annotation.compiler.test.regenerate.path=$projectDirPath")
    } else {
      emptyList()
    }
}

val isRegenerateRequested =
  gradle.startParameter.taskNames.any {
    it == "regenerateTestResources" || it.endsWith(":regenerateTestResources")
  }
val compilerTestProjectDirPath = layout.projectDirectory.asFile.absolutePath

// AGP sets -bootclasspath to android.jar for Java 8 compilation, hiding JDK javax.tools needed
// by compile-testing. Clear bootstrapClasspath on unit test JavaCompile tasks after AGP configures
// them while keeping android.jar via testCompileOnly so both javax.tools and Android APIs resolve.
afterEvaluate {
  tasks.withType<JavaCompile>().matching { it.name.contains("UnitTest") }.configureEach {
    options.bootstrapClasspath = null
  }
}

tasks.withType<Test>().configureEach {
  jvmArgs("--add-exports=jdk.compiler/com.sun.tools.javac.api=ALL-UNNAMED")
  jvmArgumentProviders.add(
    RegenerateTestResourcesArgumentProvider(isRegenerateRequested, compilerTestProjectDirPath)
  )
}

tasks.register("regenerateTestResources") {
  group = "Verification"
  description =
    "Regenerates all test resource files under annotation/compiler/test/src/test/resources that are compared against the current output to detect regressions"
  finalizedBy("testDebugUnitTest")
  doFirst {
    logger.lifecycle("Regenerating test resources....")
  }
  doLast {
    logger.lifecycle("Finished regenerating test resources")
  }
}
