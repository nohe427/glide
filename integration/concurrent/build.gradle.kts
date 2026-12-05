plugins {
  id("glide.android.library")
  id("glide.api.compat")
}

android {
  namespace = "com.bumptech.glide.integration.concurrent"
}

dependencies {
  implementation(project(":library"))
  implementation(libs.guava)

  testImplementation(project(":mocks"))
  testImplementation(project(":testutil"))
  testImplementation(libs.androidx.test.core)
  testImplementation(libs.truth)
  testImplementation(libs.junit)
  testImplementation(libs.robolectric)
}

apply(from = "${rootProject.projectDir}/scripts/upload.gradle.kts")
