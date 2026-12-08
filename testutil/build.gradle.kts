plugins { id("glide.android.library") }

glideBase {
  enableKtfmt.set(false)
}

android {
  namespace = "com.bumptech.glide.testutil"

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }

  testOptions.unitTests.isIncludeAndroidResources = true
}

dependencies {
  implementation(libs.truth)
  implementation(project(":library"))
  api(libs.androidx.annotation)
  api(libs.androidx.core)
  api(libs.androidx.test.core)

  testImplementation(libs.junit)
  testImplementation(libs.robolectric)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.androidx.test.runner)
}

tasks.withType<JavaCompile>().configureEach { exclude("**/google3/**") }
