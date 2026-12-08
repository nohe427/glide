plugins {
  id("glide.android.library")
  id("androidx.benchmark")
}

glideBase {
  enableKtfmt.set(false)
}

glideJavaQuality {
  enableErrorProne.set(true)
  errorProneDisabledChecks.addAll(
    "ObjectToString",
    "UnnecessaryAnonymousClass",
  )
}

android {
  namespace = "com.bumptech.glide.benchmark"

  defaultConfig {
    testInstrumentationRunner = "androidx.benchmark.junit4.AndroidBenchmarkRunner"
    multiDexEnabled = true
  }

  buildTypes {
    getByName("debug") {
      isMinifyEnabled = true
      proguardFiles(
        getDefaultProguardFile("proguard-android-optimize.txt"),
        "benchmark-proguard-rules.pro",
      )
    }
  }

  testOptions.unitTests.isIncludeAndroidResources = true
}

tasks.withType<Test>().configureEach {
  if (name == "testReleaseUnitTest") {
    enabled = true
  }
}

dependencies {
  implementation(libs.androidx.multidex)
  implementation(project(":library"))
  implementation(project(":testutil"))
  implementation(libs.androidx.benchmark.junit)
  implementation(libs.androidx.test.core)
  implementation(libs.guava)
  implementation(libs.junit)

  androidTestImplementation(libs.androidx.test.runner)
  androidTestImplementation(libs.androidx.junit)
  androidTestAnnotationProcessor(libs.errorprone.core)

  testImplementation(libs.junit)
  testImplementation(libs.truth)
  testImplementation(libs.robolectric)
  testImplementation(libs.mockito.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.androidx.test.runner)
}
