plugins {
  id("glide.android.library")
  id("glide.api.compat")
  id("glide.dokka")
  id("glide.maven.publish")
}

android {
  namespace = "com.bumptech.glide.integration.sqljournaldiskcache"
}

dependencies {
  implementation(project(":library"))
  implementation(libs.errorprone.annotations)

  testImplementation(libs.guava.testlib)
  testImplementation(libs.truth)
  testImplementation(libs.junit)
  testImplementation(libs.mockito.core)
  testImplementation(libs.robolectric)
  testImplementation(libs.androidx.test.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.androidx.test.runner)
}
