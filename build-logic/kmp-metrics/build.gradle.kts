plugins {
  `java-gradle-plugin`
  id("org.jetbrains.kotlin.jvm") version libs.versions.kotlin.get()
}

kotlin {
  jvmToolchain(21)
}

gradlePlugin {
  plugins {
    create("kmpMetrics") {
      id = "glide.kmp.metrics"
      implementationClass = "com.bumptech.glide.buildlogic.kmpmetrics.KmpMetricsPlugin"
    }
  }
}

dependencies {
  implementation(libs.gson)
  testImplementation(libs.junit)
  testImplementation(libs.truth)
  testImplementation(gradleTestKit())
}
