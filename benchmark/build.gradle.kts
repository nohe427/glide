plugins {
  id("glide.android.library")
  id("androidx.benchmark")
}

glideBase {
  enableDokka.set(false)
  enableKtfmt.set(false)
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
}

dependencies {
  implementation(libs.androidx.multidex)

  androidTestImplementation(libs.androidx.test.runner)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.junit)

  androidTestImplementation(project(":library"))
  androidTestImplementation(project(":testutil"))
  androidTestImplementation(libs.androidx.benchmark.junit)
  androidTestImplementation(libs.guava)
}
