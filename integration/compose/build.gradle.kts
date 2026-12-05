import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
  id("glide.android.library")
  id("org.jetbrains.kotlin.plugin.compose")
  id("glide.quality.kotlin")
  id("glide.api.compat")
}

glideApiCompat {
  enableMetalava.set(true)
  metalavaJavaSourceLevel.set("11")
  metalavaKotlinSourceLevel.set("1.9")
  japicmpExcludes.add(
    // GlidePainter is a Kotlin `internal class` (absent from Metalava public API)
    // whose constructor changed in pre-Phase-0 commit 6abfd41; Kotlin compiles
    // `internal` classes as `public` in JVM bytecode, which japicmp flags without
    // Kotlin metadata awareness.
    "com.bumptech.glide.integration.compose.GlidePainter"
  )
}

android {
  namespace = "com.bumptech.glide.integration.compose"

  defaultConfig {
    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  buildFeatures { compose = true }

  buildTypes { getByName("release") { isMinifyEnabled = false } }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }

  testOptions { unitTests { isIncludeAndroidResources = true } }
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_11) } }

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
  if (!name.contains("Test")) {
    compilerOptions.freeCompilerArgs.add("-Xexplicit-api=strict")
  }
}

dependencies {
  api(project(":library"))
  implementation(project(":integration:ktx"))

  implementation(libs.compose.foundation)
  implementation(libs.compose.ui)
  implementation(libs.drawablepainter)
  implementation(libs.androidx.lifecycle.runtime.compose)
  debugImplementation(libs.compose.ui.testmanifest)
  testImplementation(libs.compose.ui.testmanifest)
  testImplementation(libs.compose.ui.testjunit4)
  testImplementation(libs.junit)
  testImplementation(libs.robolectric)
  testImplementation(libs.androidx.appcompat)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.androidx.test.runner)
  testImplementation(libs.androidx.lifecycle.runtime.testing)
  androidTestImplementation(libs.junit)
  androidTestImplementation(libs.compose.ui.testjunit4)
  androidTestImplementation(libs.androidx.espresso)
  androidTestImplementation(libs.androidx.espresso.idling)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.compose.material)
  androidTestImplementation(libs.truth)
  androidTestImplementation(project(":testutil"))
}

apply(from = "${rootProject.projectDir}/scripts/upload.gradle.kts")
