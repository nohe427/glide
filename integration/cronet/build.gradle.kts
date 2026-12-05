plugins {
  id("glide.android.library")
  id("glide.api.compat")
}

android {
  namespace = "com.bumptech.glide.integration.cronet"
}

dependencies {
  implementation(project(":library"))
  implementation(libs.cronet)
  implementation(libs.guava)
  implementation(project(":annotation"))
  annotationProcessor(project(":annotation:compiler"))

  api(libs.androidx.annotation)
  api(libs.errorprone.annotations)

  testImplementation(libs.truth)
  testImplementation(libs.junit)
  testImplementation(libs.robolectric)
  testImplementation(libs.mockito.core)
}

apply(from = "${rootProject.projectDir}/scripts/upload.gradle.kts")
