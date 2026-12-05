plugins {
  id("glide.android.library")
  id("glide.api.compat")
  id("glide.dokka")
  id("glide.maven.publish")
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
