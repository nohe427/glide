plugins {
  `kotlin-dsl`
}

kotlin {
  jvmToolchain(21)
}

dependencies {
  implementation(files(libs.javaClass.superclass.protectionDomain.codeSource.location))
  implementation(libs.android.gradle)
  implementation(libs.android.kmp.gradle)
  implementation(libs.kotlin.gradle)
  implementation(libs.kotlin.compose.gradle)
  implementation(libs.ksp.gradle.plugin)
  implementation(libs.errorprone.gradle)
  implementation(libs.ktfmt.gradle)
  implementation(libs.detekt.gradle)
  implementation(libs.dokka.gradle)
  implementation(libs.vanniktech)
  implementation(libs.androidx.benchmark.gradle)

  testImplementation(libs.junit)
  testImplementation(libs.truth)
  testImplementation(gradleTestKit())
}
