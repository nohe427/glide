plugins {
  id("glide.android.library")
  id("glide.api.compat")
  id("glide.dokka")
  id("glide.maven.publish")
}

android {
  namespace = "com.bumptech.glide.integration.cronet"
}

dependencies {
  implementation(project(":library"))
  api(libs.cronet)
  api(libs.guava)
  implementation(project(":annotation"))
  annotationProcessor(project(":annotation:compiler"))

  api(libs.androidx.annotation)
  api(libs.errorprone.annotations)

  testImplementation(libs.truth)
  testImplementation(libs.junit)
  testImplementation(libs.robolectric)
  testImplementation(libs.mockito.core)
}
