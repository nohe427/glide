plugins { id("glide.android.library") }

glideBase {
  enableDokka.set(false)
  enableKtfmt.set(false)
}

android {
  namespace = "com.bumptech.glide.testutil"

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
}

dependencies {
  implementation(libs.truth)
  implementation(project(":library"))
  api(libs.androidx.annotation)
  api(libs.androidx.core)
  api(libs.androidx.test.core)
}

tasks.withType<JavaCompile>().configureEach { exclude("**/google3/**") }
